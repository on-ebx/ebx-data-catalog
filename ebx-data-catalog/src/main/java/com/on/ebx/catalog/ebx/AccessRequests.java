package com.on.ebx.catalog.ebx;

import java.util.Calendar;
import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.ValueContextForUpdate;

/** Shared logic of the access request life cycle: derived fields and the source behind a request. */
public final class AccessRequests
{
	private AccessRequests()
	{
	}

	/** Grant / revoke mapping labels, per source (created by {@link CatalogFlows}). */
	public static String grantLabel(final String pSourceId)
	{
		return "Catalog access grant: " + pSourceId;
	}

	public static String revokeLabel(final String pSourceId)
	{
		return "Catalog access revoke: " + pSourceId;
	}

	/**
	 * What an account to grant may be made of. The account is written as is into the grant and revoke statements
	 * of the source ({@code GRANT SELECT ON ${asset} TO ${user}}), run with the connector's own rights: letters,
	 * digits, underscore and dollar cannot end the statement, open a quote or start a comment. The same expression
	 * is the pattern facet of the field in the model ({@code tools/build_xsd.py}).
	 */
	public static final java.util.regex.Pattern DB_USER_PATTERN = java.util.regex.Pattern.compile("[A-Za-z0-9_$]+");
	static final int DB_USER_MAX = 120;

	/** True for an account the grant statement can take: {@link #DB_USER_PATTERN}, 120 characters at most. */
	public static boolean validDbUser(final String pAccount)
	{
		return pAccount != null && pAccount.length() <= AccessRequests.DB_USER_MAX && AccessRequests.DB_USER_PATTERN.matcher(pAccount).matches();
	}

	/** Why the account cannot be stored, null when it can (an empty account is allowed: the trigger then derives it). */
	public static String dbUserProblem(final String pAccount)
	{
		if (pAccount == null || pAccount.isEmpty() || AccessRequests.validDbUser(pAccount))
		{
			return null;
		}
		return "The account to grant can only hold letters, digits, _ and $ (120 at most): it is written as is into the grant statement of the source.";
	}

	/** Bundle keys of the refusals ({@code Messages_*.properties}): the callers format them in the user's language. */
	public static final String R_REQUESTER_ONLY_ADMIN = "access.refusal.requesterOnlyAdmin";
	public static final String R_REQUESTER_UNKNOWN = "access.refusal.requesterUnknown";
	public static final String R_DURATION = "access.refusal.duration";

	/**
	 * Why this session may not file a request for {@code pRequester}, as a bundle key; null when it may: a user files their own
	 * requests; only an administrator (or the system user: a workflow, an import) names someone else.
	 */
	public static String requesterProblem(final String pRequester, final String pSessionUser, final boolean pPrivileged)
	{
		if (pPrivileged || pRequester == null || pRequester.trim().isEmpty() || pRequester.trim().equals(pSessionUser == null ? "" : pSessionUser.trim()))
		{
			return null;
		}
		return AccessRequests.R_REQUESTER_ONLY_ADMIN;
	}

	/**
	 * Audit D2-17: as {@link #requesterProblem(String, String, boolean)}, and the person an administrator names must exist in the EBX
	 * directory ({@code DirectoryHandler.isUserDefined}): a typing slip used to open an access for an orphan account. The signed-in user
	 * exists by definition and is not checked; {@code pDirectoryKnows} is read only for another name, so the caller may pass a lazy answer.
	 *
	 * @param pDirectoryKnows whether the directory defines the requester (ignored when the requester is the signed-in user or empty)
	 */
	public static String requesterProblem(final String pRequester, final String pSessionUser, final boolean pPrivileged, final boolean pDirectoryKnows)
	{
		final String problem = AccessRequests.requesterProblem(pRequester, pSessionUser, pPrivileged);
		if (problem != null)
		{
			return problem;
		}
		final boolean other = pRequester != null && !pRequester.trim().isEmpty() && !pRequester.trim().equals(pSessionUser == null ? "" : pSessionUser.trim());
		return other && !pDirectoryKnows ? AccessRequests.R_REQUESTER_UNKNOWN : null;
	}

	/** True when the EBX directory defines this login (public API {@code DirectoryHandler.isUserDefined}). */
	public static boolean directoryKnows(final String pLogin)
	{
		if (pLogin == null || pLogin.trim().isEmpty())
		{
			return false;
		}
		final com.orchestranetworks.instance.Repository repository = com.orchestranetworks.instance.Repository.getDefault();
		return com.orchestranetworks.service.directory.DirectoryHandler.getInstance(repository)
			.isUserDefined(com.orchestranetworks.service.UserReference.forUser(pLogin.trim()));
	}

	/** JVM property (restart): the longest access an administrator-less request may ask for, in days. */
	public static final String PROP_MAX_DURATION_DAYS = "ebx.catalog.access.maxDurationDays";
	public static final int DEFAULT_MAX_DURATION_DAYS = 730;
	/** Whatever the setting says: a date computed from more is outside any plausible access, and {@code Calendar} overflows past it. */
	static final int ABSOLUTE_MAX_DURATION_DAYS = 3650;

	/** The longest duration accepted: {@link #PROP_MAX_DURATION_DAYS}, default {@link #DEFAULT_MAX_DURATION_DAYS}, never above 3650. */
	public static int maxDurationDays()
	{
		try
		{
			final String value = System.getProperty(AccessRequests.PROP_MAX_DURATION_DAYS);
			final int parsed = value == null || value.trim().isEmpty() ? AccessRequests.DEFAULT_MAX_DURATION_DAYS : Integer.parseInt(value.trim());
			return parsed < 1 ? AccessRequests.DEFAULT_MAX_DURATION_DAYS : Math.min(parsed, AccessRequests.ABSOLUTE_MAX_DURATION_DAYS);
		}
		catch (final NumberFormatException ex)
		{
			return AccessRequests.DEFAULT_MAX_DURATION_DAYS;
		}
	}

	/**
	 * Audit D2-08: the bundle key of the refusal for a duration outside 1..{@code pMax} days, null when it is allowed. The
	 * field's {@code max} in the form is only HTML; the date of revocation is computed from this value, so the server holds the bound.
	 * Pure. A null duration is allowed (the grant takes 90 days).
	 */
	public static String durationProblem(final Long pDays, final int pMax)
	{
		if (pDays == null)
		{
			return null;
		}
		return pDays.longValue() < 1L || pDays.longValue() > pMax ? AccessRequests.R_DURATION : null;
	}

	/**
	 * Audit D-09 (tables): what a consumer may NOT set when filing a request (the decision and the life of the request are the
	 * workflow's). An administrator (or the system user) may, e.g. to import requests decided elsewhere.
	 */
	public static final com.orchestranetworks.schema.Path[] DECISION_FIELDS = { CatalogPaths.AccessRequest.DECIDED_BY, CatalogPaths.AccessRequest.DECIDED_AT,
		CatalogPaths.AccessRequest.DECISION_COMMENT, CatalogPaths.AccessRequest.APPROVER, CatalogPaths.AccessRequest.APPROVAL_ROUTE,
		CatalogPaths.AccessRequest.ON_BEHALF_OF, CatalogPaths.AccessRequest.EXTERNAL_LINK_EXPIRES_AT, CatalogPaths.AccessRequest.EXTERNAL_RESUME_ID,
		CatalogPaths.AccessRequest.GRANTED_AT, CatalogPaths.AccessRequest.REVOKE_AT, CatalogPaths.AccessRequest.REVOKED_AT, CatalogPaths.AccessRequest.GRANT_RUN_ID,
		CatalogPaths.AccessRequest.WORKFLOW_INSTANCE, CatalogPaths.AccessRequest.REVOCATION_LAUNCHED_AT };

	/**
	 * Why a request may not be created this way, null when it may: whoever is not a catalog administrator files a request
	 * that waits for its decision (status empty or PENDING, no decision field set). Pure.
	 *
	 * @param pDecisionField the first decision field given a value, null when none
	 */
	public static String creationProblem(final String pStatus, final String pDecisionField, final boolean pPrivileged)
	{
		if (pPrivileged)
		{
			return null;
		}
		if (pStatus != null && !pStatus.trim().isEmpty() && !"PENDING".equals(pStatus.trim()))
		{
			return "An access request is filed PENDING: its status (" + pStatus.trim() + ") is set by its approval workflow, or by a catalog administrator (right ADMINISTER).";
		}
		if (pDecisionField != null)
		{
			return "An access request is filed without its decision: " + pDecisionField + " is set by its approval workflow, or by a catalog administrator (right ADMINISTER).";
		}
		return null;
	}

	/** The user to record as "filed by": the session's, when a person (not the system user) files for someone else; else null. */
	public static String filedBy(final String pRequester, final String pSessionUser, final boolean pSystemUser)
	{
		if (pSystemUser || pSessionUser == null || pSessionUser.trim().isEmpty() || pRequester == null || pRequester.trim().equals(pSessionUser.trim()))
		{
			return null;
		}
		return pSessionUser.trim();
	}

	/** Default account name from a requester ("marie.martin@corp.example" → MARIE_MARTIN). */
	public static String defaultDbUser(final String pRequester)
	{
		if (pRequester == null)
		{
			return null;
		}
		String local = pRequester.trim();
		final int at = local.indexOf('@');
		if (at > 0)
		{
			local = local.substring(0, at);
		}
		local = local.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "").toUpperCase(java.util.Locale.ENGLISH);
		return local.isEmpty() ? null : local;
	}

	/** The asset of a request: its own, else the first asset of its data product. */
	public static Adaptation asset(final Adaptation pRequest)
	{
		final Adaptation dataset = pRequest.getContainer();
		final String assetId = pRequest.getString(CatalogPaths.AccessRequest.ASSET);
		if (assetId != null)
		{
			return dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId));
		}
		final String productId = pRequest.getString(CatalogPaths.AccessRequest.DATA_PRODUCT);
		if (productId == null)
		{
			return null;
		}
		final Adaptation product = dataset.getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(productId));
		if (product == null)
		{
			return null;
		}
		final java.util.List<?> assets = (java.util.List<?>) product.get(CatalogPaths.DataProduct.ASSETS);
		if (assets == null || assets.isEmpty())
		{
			return null;
		}
		return dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(String.valueOf(assets.get(0))));
	}

	/**
	 * The source a grant runs against: the target platform of the request's output port when one is
	 * named (lot 25 — access on a port is access to the whole product on that channel, not to a member
	 * asset's own source), otherwise the current behaviour (the source of the request's asset).
	 */
	public static Adaptation source(final Adaptation pRequest)
	{
		final Adaptation dataset = pRequest.getContainer();
		final String portId = pRequest.getString(CatalogPaths.AccessRequest.OUTPUT_PORT);
		if (portId != null)
		{
			final Adaptation port = dataset.getTable(CatalogPaths.OUTPUT_PORT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(portId));
			final String targetSourceId = port == null ? null : port.getString(CatalogPaths.OutputPort.TARGET_SOURCE);
			if (targetSourceId != null)
			{
				return dataset.getTable(CatalogPaths.SOURCE).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(targetSourceId));
			}
		}
		final Adaptation asset = AccessRequests.asset(pRequest);
		if (asset == null)
		{
			return null;
		}
		return dataset.getTable(CatalogPaths.SOURCE).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(asset.getString(CatalogPaths.Asset.SOURCE)));
	}

	/** Label of the request for work items and alerts. */
	public static String label(final Adaptation pRequest)
	{
		final Adaptation asset = AccessRequests.asset(pRequest);
		return pRequest.getString(CatalogPaths.AccessRequest.REQUESTER) + " → "
			+ (asset == null ? "?" : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
	}

	/**
	 * Applies a status transition on a request context: the timestamps and the actor that go with
	 * it (decidedAt/decidedBy for APPROVED and REJECTED, grantedAt + revokeAt for GRANTED,
	 * revokedAt for REVOKED and EXPIRED).
	 */
	public static void transition(final ValueContextForUpdate pRow, final String pStatus, final String pUser, final String pComment)
	{
		final Date now = new Date();
		pRow.setValue(pStatus, CatalogPaths.AccessRequest.STATUS);
		if ("APPROVED".equals(pStatus) || "REJECTED".equals(pStatus))
		{
			pRow.setValue(now, CatalogPaths.AccessRequest.DECIDED_AT);
			if (pUser != null) pRow.setValue(pUser, CatalogPaths.AccessRequest.DECIDED_BY);
			if (pComment != null && !pComment.trim().isEmpty()) pRow.setValue(pComment.trim(), CatalogPaths.AccessRequest.DECISION_COMMENT);
		}
		else if ("GRANTED".equals(pStatus))
		{
			pRow.setValue(now, CatalogPaths.AccessRequest.GRANTED_AT);
			final Object days = pRow.getValue(CatalogPaths.AccessRequest.DURATION_DAYS);
			final Calendar c = Calendar.getInstance();
			c.setTime(now);
			c.add(Calendar.DAY_OF_MONTH, days instanceof Number && ((Number) days).intValue() > 0 ? Math.min(((Number) days).intValue(), AccessRequests.ABSOLUTE_MAX_DURATION_DAYS) : 90);
			pRow.setValue(c.getTime(), CatalogPaths.AccessRequest.REVOKE_AT);
		}
		else if ("REVOKED".equals(pStatus) || "EXPIRED".equals(pStatus))
		{
			pRow.setValue(now, CatalogPaths.AccessRequest.REVOKED_AT);
		}
		else if ("FAILED".equals(pStatus) && pComment != null && !pComment.trim().isEmpty())
		{
			pRow.setValue(pComment.trim(), CatalogPaths.AccessRequest.DECISION_COMMENT);
		}
	}

	/** Status of a request whose approval workflow could not be launched: nobody was asked to decide. */
	public static final String NOT_ROUTED = "NOT_ROUTED";
	static final int COMMENT_MAX = 2000;

	/** What the record says of a request that could not be routed (written into its decision comment). Pure. */
	public static String notRoutedComment(final String pPublication, final String pOrigin, final String pError)
	{
		final String text = "Not routed: the approval workflow '" + pPublication + "'" + (pOrigin == null || pOrigin.trim().isEmpty() ? "" : " (" + pOrigin.trim() + ")")
			+ " could not be launched, so nobody was asked to decide. Once it is published, set the status back to 'Pending approval' to route this request. Cause: "
			+ (pError == null || pError.trim().isEmpty() ? "unknown" : pError.trim());
		return text.length() <= AccessRequests.COMMENT_MAX ? text : text.substring(0, AccessRequests.COMMENT_MAX - 1) + "\u2026";
	}

	/** Default delay before the expiry task launches again the revocation of a request that is still granted: one day. */
	public static final int DEFAULT_REVOCATION_RETRY_MINUTES = 24 * 60;
	/** The retry delay is never allowed under this, so that a 0 or negative setting cannot relaunch at every run. */
	public static final int MIN_REVOCATION_RETRY_MINUTES = 5;

	/**
	 * Whether the expiry task launches the revocation of a GRANTED request now: its revocation date is past, and
	 * no revocation was launched for it within the retry delay (the workflow may still be running, or have
	 * failed: launching one more at every run would pile instances up). Pure.
	 */
	public static boolean revocationDue(final Date pRevokeAt, final Date pLaunchedAt, final Date pNow, final int pRetryMinutes)
	{
		if (pRevokeAt == null || pNow == null || !pRevokeAt.before(pNow))
		{
			return false;
		}
		if (pLaunchedAt == null)
		{
			return true;
		}
		final long retryMs = Math.max(AccessRequests.MIN_REVOCATION_RETRY_MINUTES, pRetryMinutes) * 60000L;
		return pNow.getTime() - pLaunchedAt.getTime() >= retryMs;
	}

	/** GRANTED requests whose revocation date is past. */
	public static java.util.List<Adaptation> expired(final Adaptation pDataset)
	{
		final java.util.List<Adaptation> out = new java.util.ArrayList<Adaptation>();
		final Request request = pDataset.getTable(CatalogPaths.ACCESS_REQUEST).createRequest();
		request.setXPathFilter("./status='GRANTED'");
		final RequestResult rows = request.execute();
		try
		{
			final Date now = new Date();
			for (Adaptation r = rows.nextAdaptation(); r != null; r = rows.nextAdaptation())
			{
				final Date revokeAt = (Date) r.get(CatalogPaths.AccessRequest.REVOKE_AT);
				if (revokeAt != null && revokeAt.before(now))
				{
					out.add(r);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}
}
