package com.on.ebx.catalog.ebx;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.WaitTaskResumeMessage;
import com.orchestranetworks.workflow.WaitTaskResumeResult;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Signed approval links for data owners without EBX access (lot 17, opt-in in GovernanceSettings).
 * <p>
 * The waiting step of {@code CatalogAccessRequest} ({@code ExternalApprovalWaitTask}) records its resume
 * id and an expiry on the request and sends the owner an alert with a link
 * {@code <publicBaseUrl>/ebx-data-catalog/rest/v1/approvals/<token>}. The token is
 * {@code base64url(requestId:expiry).base64url(HMAC-SHA256(secret, requestId|resumeId|approver|expiry))}:
 * it names nothing secret, cannot be forged without the secret, dies with the expiry, and is single use
 * because the resume id it is signed with is erased when the answer is taken. The link opens a page
 * (GET never changes anything, so mail scanners that prefetch links do no harm); the answer is a POST.
 * The link is a bearer secret: whoever holds it can answer, hence the settings' warning about the channel.
 * <p>
 * Nothing that is a token is stored: the link is recomputed from the secret and the fields of the request
 * (HMAC), so a table or an alert row never holds anything that can be replayed. For the same reason the link
 * is not written into the alert (a chat channel and the {@code Alert} table are read by more people than the
 * owner): the alert names the request, and the governance team reads the link back on demand
 * ({@link #linkFor}) to send it to the owner themselves. Turning approval links off in the governance settings
 * refuses every link already issued, since {@link #verify} requires the setting.
 */
public final class ExternalApprovals
{
	private ExternalApprovals()
	{
	}

	public static final String PATH = com.on.ebx.catalog.core.ContextPaths.catalog() + "rest/v1/approvals/";

	/** Records the waiting step on the request and sends the link to the approver. */
	public static void open(final Repository pRepository, final Session pSession, final String pRequestId, final String pResumeId) throws OperationException
	{
		final Adaptation dataset = People.dataset(pRepository);
		final Adaptation request = dataset == null || pRequestId == null ? null
			: dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pRequestId.trim()));
		if (request == null)
		{
			throw OperationException.createError("Access request " + pRequestId + " not found");
		}
		final Stewardship.Settings settings = Stewardship.settings(dataset);
		final Stewardship.Responsible responsible = Stewardship.forAccessRequest(pRepository, dataset, request);
		if (settings.linkSecret.isEmpty() || responsible.person == null || responsible.email().isEmpty())
		{
			throw OperationException.createError("Access request " + pRequestId + ": no approval link possible (secret, approver or e-mail missing)");
		}
		final long expires = System.currentTimeMillis() / 1000L + settings.linkValidityDays * 86400L;
		final String id = pRequestId.trim();
		final String until = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date(expires * 1000L));
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final ValueContextForUpdate row = pContext.getContext(request.getAdaptationName());
				row.setValue(pResumeId, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID);
				row.setValue(new Date(expires * 1000L), CatalogPaths.AccessRequest.EXTERNAL_LINK_EXPIRES_AT);
				row.setValue(responsible.code, CatalogPaths.AccessRequest.APPROVER);
				row.setValue(Stewardship.EXTERNAL_LINK, CatalogPaths.AccessRequest.APPROVAL_ROUTE);
				pContext.doModifyContent(request, row);
				Stewardship.notifyByAlert(pContext, dataset, responsible, AccessRequests.asset(request),
					"request " + id + "|" + responsible.code + "|" + Stewardship.EXTERNAL_LINK + "|" + pResumeId, "Access request #" + id + " needs your decision",
					ExternalApprovals.alertMessage(Stewardship.describeRequest(dataset, request), id, settings.fallbackProfile, until));
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Access request " + id + ": approval link not sent: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
	}

	/**
	 * The text of the alert that announces an approval link. It never carries the link: the alert row and the chat
	 * channel it is posted to are read by people who must not be able to answer in the owner's place.
	 */
	static String alertMessage(final String pDescription, final String pRequestId, final String pGovernanceProfile, final String pUntil)
	{
		return pDescription + "\n\nThis request waits for your decision (request #" + pRequestId + " in the ON EBX Data catalog, valid until " + pUntil
			+ "). Your personal approval link, which needs no ON EBX login, is sent to you by the data governance team (" + pGovernanceProfile + ").";
	}

	/** The link for a pending request, rebuilt from the secret and the request; null when none is usable (setting off, answered, no secret). */
	public static String linkFor(final Adaptation pRequest, final Stewardship.Settings pSettings)
	{
		if (pRequest == null || !pSettings.externalLinks || pSettings.linkSecret.isEmpty() || !"PENDING".equals(pRequest.getString(CatalogPaths.AccessRequest.STATUS)))
		{
			return null;
		}
		final String resumeId = People.read(pRequest, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID);
		final String approver = People.read(pRequest, CatalogPaths.AccessRequest.APPROVER);
		final Date expires = pRequest.getDate(CatalogPaths.AccessRequest.EXTERNAL_LINK_EXPIRES_AT);
		if (resumeId == null || approver == null || expires == null)
		{
			return null;
		}
		return pSettings.publicBaseUrl + ExternalApprovals.PATH
			+ ExternalApprovals.token(pSettings.linkSecret, pRequest.getOccurrencePrimaryKey().format(), resumeId, approver, expires.getTime() / 1000L);
	}

	/** Why a refusal cannot be taken, null when the answer is complete: the page says "required to refuse", so the server holds to it. */
	public static String commentProblem(final String pDecision, final String pComment)
	{
		if ("REJECTED".equals(pDecision) && (pComment == null || pComment.trim().isEmpty()))
		{
			return "A comment is required to refuse a request";
		}
		return null;
	}

	/** A message that carried an approval link, with the link taken out ({@link #scrubIssuedLinks}). */
	public static String redactLinks(final String pMessage)
	{
		return pMessage == null ? null : pMessage.replaceAll("\\S*" + java.util.regex.Pattern.quote(ExternalApprovals.PATH) + "\\S+", "[approval link removed]");
	}

	public static String token(final String pSecret, final String pRequestId, final String pResumeId, final String pApprover, final long pExpires)
	{
		final Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
		return b64.encodeToString((pRequestId + ":" + pExpires).getBytes(StandardCharsets.UTF_8)) + "."
			+ b64.encodeToString(ExternalApprovals.hmac(pSecret, pRequestId + "|" + pResumeId + "|" + pApprover + "|" + pExpires)) + "."
			+ b64.encodeToString(ExternalApprovals.hmac(pSecret, "pre|" + pRequestId + "|" + pExpires));
	}

	/**
	 * Audit D2-07: the part of the signature that needs nothing from the repository. The full signature covers the resume id and the approver,
	 * which only the request row holds, so a token could only be refused after a read; this third segment signs the request number and the
	 * expiry alone, so a forged token is refused before any read. Pure. (A link issued before this version has two segments and is refused:
	 * links are rebuilt on demand from {@link #linkFor}, nothing stores them.)
	 */
	static boolean preVerified(final String pToken, final String pSecret)
	{
		if (pSecret == null || pSecret.isEmpty() || ExternalApprovals.requestIdOf(pToken) == null)
		{
			return false;
		}
		final String[] parts = pToken.split("\\.", -1);
		if (parts.length != 3)
		{
			return false;
		}
		try
		{
			final String payload = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
			final String requestId = payload.substring(0, payload.lastIndexOf(':'));
			final long expires = Long.parseLong(payload.substring(payload.lastIndexOf(':') + 1));
			final String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(ExternalApprovals.hmac(pSecret, "pre|" + requestId + "|" + expires));
			return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), parts[2].getBytes(StandardCharsets.UTF_8));
		}
		catch (final RuntimeException ex)
		{
			return false;
		}
	}

	static byte[] hmac(final String pSecret, final String pData)
	{
		try
		{
			final Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(pSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return mac.doFinal(pData.getBytes(StandardCharsets.UTF_8));
		}
		catch (final Exception ex)
		{
			throw new IllegalStateException("HmacSHA256 unavailable", ex);
		}
	}

	/** Outcome of a token check: the request when the link is usable, else a reason (INVALID, EXPIRED). */
	public static final class Verified
	{
		public final Adaptation request;
		public final String error;

		Verified(final Adaptation pRequest, final String pError)
		{
			this.request = pRequest;
			this.error = pError;
		}
	}

	/**
	 * Checks a token against the request it names. Anything wrong — malformed, unknown request, already
	 * answered (resume id erased), not pending, approval links switched off, bad signature — is INVALID without
	 * saying which, so a guessed token learns nothing; EXPIRED is only told for a correctly signed token.
	 */
	public static Verified verify(final Adaptation pDataset, final String pToken, final Stewardship.Settings pSettings)
	{
		if (pDataset == null)
		{
			return new Verified(null, "INVALID");
		}
		return ExternalApprovals.verify(pToken, pSettings.externalLinks, pSettings.linkSecret, new RequestLoader()
		{
			@Override
			public Adaptation load(final String pRequestId)
			{
				return pDataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pRequestId));
			}
		});
	}

	/** Reads the request a token names; called only for a token whose signature on the request number and expiry is right (audit D2-07). */
	interface RequestLoader
	{
		Adaptation load(String pRequestId);
	}

	/** Audit D2-07: the checks that need no read come first, so a forged token costs a hash, not a repository read. */
	static Verified verify(final String pToken, final boolean pLinksEnabled, final String pSecret, final RequestLoader pLoader)
	{
		final Verified invalid = new Verified(null, "INVALID");
		if (!pLinksEnabled || !ExternalApprovals.preVerified(pToken, pSecret))
		{
			return invalid;
		}
		final Adaptation request = pLoader.load(ExternalApprovals.requestIdOf(pToken));
		final String resumeId = request == null ? null : People.read(request, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID);
		final String approver = request == null ? null : People.read(request, CatalogPaths.AccessRequest.APPROVER);
		final boolean pending = request != null && "PENDING".equals(request.getString(CatalogPaths.AccessRequest.STATUS));
		final String error = ExternalApprovals.judge(pToken, pLinksEnabled, pSecret, resumeId, approver, pending, System.currentTimeMillis() / 1000L);
		return error != null && !"EXPIRED".equals(error) ? invalid : new Verified(request, error);
	}

	/** The request number a token names, null when the token is malformed (bounded, digits only). */
	public static String requestIdOf(final String pToken)
	{
		if (pToken == null || pToken.length() > 400)
		{
			return null;
		}
		final int dot = pToken.indexOf('.');
		if (dot <= 0)
		{
			return null;
		}
		try
		{
			final String payload = new String(Base64.getUrlDecoder().decode(pToken.substring(0, dot)), StandardCharsets.UTF_8);
			final int colon = payload.lastIndexOf(':');
			final String requestId = payload.substring(0, colon);
			Long.parseLong(payload.substring(colon + 1));
			return requestId.matches("[0-9]{1,18}") ? requestId : null;
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/**
	 * The decision on a token, once the request it names was read: null when the link is usable, EXPIRED for a
	 * correctly signed link past its expiry, else INVALID. Pure, so the rules are tested without a repository.
	 * The signature is compared in constant time; links are refused outright when the setting is off, whatever
	 * their signature says, which is what makes the switch revoke the links already sent.
	 */
	static String judge(final String pToken, final boolean pLinksEnabled, final String pSecret, final String pResumeId, final String pApprover,
		final boolean pPending, final long pNowSeconds)
	{
		final String requestId = ExternalApprovals.requestIdOf(pToken);
		if (!pLinksEnabled || pSecret == null || pSecret.isEmpty() || requestId == null || pResumeId == null || pApprover == null || !pPending)
		{
			return "INVALID";
		}
		final String payload = new String(Base64.getUrlDecoder().decode(pToken.substring(0, pToken.indexOf('.'))), StandardCharsets.UTF_8);
		final long expires = Long.parseLong(payload.substring(payload.lastIndexOf(':') + 1));
		final byte[] expected = ExternalApprovals.token(pSecret, requestId, pResumeId, pApprover, expires).getBytes(StandardCharsets.UTF_8);
		if (!MessageDigest.isEqual(expected, pToken.getBytes(StandardCharsets.UTF_8)))
		{
			return "INVALID";
		}
		return pNowSeconds > expires ? "EXPIRED" : null;
	}

	/**
	 * Takes the answer for a request waiting on its link: erases the resume id (single use), then resumes
	 * the waiting step with {@code decision}, {@code decidedBy} and {@code comment}. The resume id is put back
	 * when the engine refuses, so the owner or the governance team can answer again. Returns null on
	 * success, else the reason.
	 */
	public static String decide(final Repository pRepository, final Session pSession, final Adaptation pDataset, final Adaptation pRequest,
		final String pDecision, final String pDecidedBy, final String pComment)
	{
		// audit D2-07: one answer at a time FOR A REQUEST (the erase-then-resume sequence must not interleave), never for all of them: a
		// workflow that is slow to resume used to hold every other decision, the stewards' included
		final String id = pRequest.getOccurrencePrimaryKey().format();
		final Object gate = ExternalApprovals.acquire(id);
		try
		{
			synchronized (gate)
			{
				return ExternalApprovals.decideLocked(pRepository, pSession, pDataset, pRequest, pDecision, pDecidedBy, pComment);
			}
		}
		finally
		{
			ExternalApprovals.release(id);
		}
	}

	private static final class Gate
	{
		int users;
	}

	private static final Map<String, Gate> GATES = new HashMap<String, Gate>();

	/** The lock of one request, counted so that it leaves the map when its last user is done (the map never grows). */
	static Object acquire(final String pRequestId)
	{
		synchronized (ExternalApprovals.GATES)
		{
			Gate gate = ExternalApprovals.GATES.get(pRequestId);
			if (gate == null)
			{
				gate = new Gate();
				ExternalApprovals.GATES.put(pRequestId, gate);
			}
			gate.users++;
			return gate;
		}
	}

	static void release(final String pRequestId)
	{
		synchronized (ExternalApprovals.GATES)
		{
			final Gate gate = ExternalApprovals.GATES.get(pRequestId);
			if (gate != null && --gate.users <= 0)
			{
				ExternalApprovals.GATES.remove(pRequestId);
			}
		}
	}

	static int gatesHeld()
	{
		synchronized (ExternalApprovals.GATES)
		{
			return ExternalApprovals.GATES.size();
		}
	}

	private static String decideLocked(final Repository pRepository, final Session pSession, final Adaptation pDataset, final Adaptation pRequest,
		final String pDecision, final String pDecidedBy, final String pComment)
	{
		if (!"APPROVED".equals(pDecision) && !"REJECTED".equals(pDecision))
		{
			return "The decision is APPROVED or REJECTED";
		}
		final String missingComment = ExternalApprovals.commentProblem(pDecision, pComment);
		if (missingComment != null)
		{
			return missingComment;
		}
		final Adaptation request = pDataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(pRequest.getOccurrencePrimaryKey());
		final String resumeId = request == null ? null : People.read(request, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID);
		if (resumeId == null || !"PENDING".equals(request.getString(CatalogPaths.AccessRequest.STATUS)))
		{
			return "The request is not waiting for an answer through its approval link";
		}
		final String failure = ExternalApprovals.setResumeId(pSession, pDataset, request, null);
		if (failure != null)
		{
			return failure;
		}
		final Map<String, String> answer = new HashMap<String, String>();
		answer.put("decision", pDecision);
		answer.put("decidedBy", pDecidedBy == null ? "" : pDecidedBy);
		answer.put("comment", pComment == null ? "" : pComment.length() > 2000 ? pComment.substring(0, 2000) : pComment);
		final WaitTaskResumeMessage message = new WaitTaskResumeMessage(resumeId);
		message.setOutputParameters(answer);
		String error;
		try
		{
			final WaitTaskResumeResult resumed = WorkflowEngine.getFromRepository(pRepository, pSession).resumeWaitTask(message);
			error = resumed.hasFailed() ? "The workflow refused the answer: " + resumed.getErrorReason() : null;
		}
		catch (final Exception ex)
		{
			error = "The workflow refused the answer: " + (ex.getMessage() == null ? ex.toString() : ex.getMessage());
		}
		if (error != null)
		{
			final Adaptation again = pDataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(pRequest.getOccurrencePrimaryKey());
			if (again != null) ExternalApprovals.setResumeId(pSession, pDataset, again, resumeId);
		}
		return error;
	}

	/**
	 * Takes the approval links out of the messages of the alerts earlier versions wrote ({@code ACCESS} alerts
	 * whose text holds one). Idempotent; returns the number of alerts rewritten. A link already posted to a chat
	 * channel stays there: rotate the link secret to refuse it.
	 */
	public static int scrubIssuedLinks(final Session pSession, final Adaptation pDataset, final com.orchestranetworks.service.LoggingCategory pLog)
	{
		if (pDataset == null || pDataset.getSchemaNode().getNode(CatalogPaths.ALERT) == null)
		{
			return 0;
		}
		final java.util.List<Adaptation> dirty = new java.util.ArrayList<Adaptation>();
		final com.onwbp.adaptation.RequestResult rows = pDataset.getTable(CatalogPaths.ALERT).createRequestResult(
			"./kind='ACCESS' and contains(./message,'rest/v1/approvals/')");
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null; row = rows.nextAdaptation())
			{
				dirty.add(row);
			}
		}
		finally
		{
			rows.close();
		}
		if (dirty.isEmpty())
		{
			return 0;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final Adaptation alert : dirty)
				{
					final ValueContextForUpdate row = pContext.getContext(alert.getAdaptationName());
					row.setValue(ExternalApprovals.redactLinks(alert.getString(CatalogPaths.Alert.MESSAGE)), CatalogPaths.Alert.MESSAGE);
					pContext.doModifyContent(alert, row);
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] approval links left in " + dirty.size() + " alert(s): " + result.getExceptionFullMessage(Locale.ENGLISH));
			return 0;
		}
		pLog.info("[data-catalog] approval links removed from " + dirty.size() + " access alert(s)");
		return dirty.size();
	}

	static String setResumeId(final Session pSession, final Adaptation pDataset, final Adaptation pRequest, final String pResumeId)
	{
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final ValueContextForUpdate row = pContext.getContext(pRequest.getAdaptationName());
				row.setValue(pResumeId, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID);
				pContext.doModifyContent(pRequest, row);
			}
		});
		return result.hasFailed() ? "Recording the answer failed: " + result.getExceptionFullMessage(Locale.ENGLISH) : null;
	}
}
