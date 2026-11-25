package com.on.ebx.catalog.rest;

import java.util.Locale;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.ApprovalAttempts;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.ExternalApprovals;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.Stewardship;
import com.on.ebx.catalog.ebx.ui.Messages;
import com.on.ebx.catalog.ebx.ui.ThemeTokens;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.rest.annotation.AnonymousAccessEnabled;
import com.orchestranetworks.rest.inject.SessionContext;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.directory.DirectoryHandler;
import com.orchestranetworks.ui.perspective.PerspectiveHandler;

/**
 * {@code /ebx-data-catalog/rest/v1/approvals} (lot 17):
 * <ul>
 * <li>{@code GET /<token>} — anonymous: the approval page of an access request for a data owner without
 * EBX access (request, reason, approve / refuse form). Never changes anything.</li>
 * <li>{@code POST /<token>} — anonymous, form {@code decision=APPROVED|REJECTED&comment=…}: takes the
 * owner's answer and resumes the request's workflow. The token is checked by {@link ExternalApprovals}.</li>
 * <li>{@code POST /requests/<id>/decision} — authenticated, JSON {@code {"decision":"APPROVED","comment":"…"}}:
 * a holder of the catalog right STEWARD who is also a member of the governance profile (or an administrator) answers on the owner's behalf while the request
 * waits on its link.</li>
 * <li>{@code GET /requests/<id>/link} — authenticated, same people: the link of a request waiting on it,
 * rebuilt on demand to be sent to the owner (the alert never carries it, audit D-11).</li>
 * </ul>
 */
@Path("/v1/approvals")
public final class ApprovalResource
{
	static final ObjectMapper MAPPER = new ObjectMapper();
	static final String HTML = "text/html;charset=UTF-8";

	final SessionContext sessionContext;
	/** Injected by the container per request (field injection keeps the one-argument constructor the route tests rely on); null outside it. */
	@Context
	HttpHeaders headers;

	public ApprovalResource(@Context final SessionContext pSessionContext)
	{
		this.sessionContext = pSessionContext;
	}

	@GET
	@Path("/{token}")
	@Produces(ApprovalResource.HTML)
	@AnonymousAccessEnabled
	public Response page(@PathParam("token") final String pToken)
	{
		final Locale locale = this.sessionContext.getLocale();
		final Repository repository = this.sessionContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		final String theme = ApprovalResource.theme(repository);
		final Response limited = this.limited(pToken, locale, theme);
		if (limited != null)
		{
			return limited;
		}
		final ExternalApprovals.Verified verified = ExternalApprovals.verify(dataset, pToken, Stewardship.settings(dataset));
		if (verified.error != null)
		{
			this.failed(pToken, verified.error);
			return ApprovalResource.html(410, ApprovalResource.message(locale, verified.error), theme);
		}
		return ApprovalResource.html(200, ApprovalResource.form(dataset, verified.request, locale), theme);
	}

	@POST
	@Path("/{token}")
	@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
	@Produces(ApprovalResource.HTML)
	@AnonymousAccessEnabled
	public Response answer(@PathParam("token") final String pToken, @FormParam("decision") final String pDecision, @FormParam("comment") final String pComment)
	{
		final Locale locale = this.sessionContext.getLocale();
		final Repository repository = this.sessionContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		final String theme = ApprovalResource.theme(repository);
		final Response limited = this.limited(pToken, locale, theme);
		if (limited != null)
		{
			return limited;
		}
		final ExternalApprovals.Verified verified = ExternalApprovals.verify(dataset, pToken, Stewardship.settings(dataset));
		if (verified.error != null)
		{
			this.failed(pToken, verified.error);
			return ApprovalResource.html(410, ApprovalResource.message(locale, verified.error), theme);
		}
		final Session session = Stewardship.systemSession();
		if (session == null || !("APPROVED".equals(pDecision) || "REJECTED".equals(pDecision)))
		{
			return ApprovalResource.html(400, ApprovalResource.message(locale, "BAD_REQUEST"), theme);
		}
		if (ExternalApprovals.commentProblem(pDecision, pComment) != null)
		{
			// nothing was consumed: the owner goes back to the page and writes the reason
			return ApprovalResource.html(400, ApprovalResource.message(locale, "COMMENT_REQUIRED"), theme);
		}
		final String error = ExternalApprovals.decide(repository, session, dataset, verified.request, pDecision,
			verified.request.getString(CatalogPaths.AccessRequest.APPROVER), pComment == null ? null : pComment.trim());
		if (error != null)
		{
			return ApprovalResource.html(409, ApprovalResource.message(locale, "FAILED"), theme);
		}
		return ApprovalResource.html(200, ApprovalResource.message(locale, pDecision), theme);
	}

	/**
	 * Audit D2-07: 429 for an address, a request number or a page that has failed too often (see {@link ApprovalAttempts}), answered before
	 * the token is looked at. The address is the first of {@code X-Forwarded-For} (the reverse proxy's view of the caller), else "direct":
	 * a caller can vary that header, which is why a request number and the page as a whole are counted too.
	 */
	private Response limited(final String pToken, final Locale pLocale, final String pTheme)
	{
		if (!ApprovalAttempts.pageBlocked(this.address(), ExternalApprovals.requestIdOf(pToken)))
		{
			return null;
		}
		return Response.fromResponse(ApprovalResource.html(429, ApprovalResource.message(pLocale, "RATE_LIMITED"), pTheme))
			.header("Retry-After", String.valueOf(ApprovalAttempts.WINDOW_MS / 1000L)).build();
	}

	/** Counts a link that did not verify; an expired but correctly signed link is the owner's, not a forger's. */
	private void failed(final String pToken, final String pError)
	{
		if (!"EXPIRED".equals(pError))
		{
			ApprovalAttempts.pageFailure(this.address(), ExternalApprovals.requestIdOf(pToken));
		}
	}

	private String address()
	{
		final String forwarded = this.headers == null ? null : this.headers.getHeaderString("X-Forwarded-For");
		if (forwarded != null && !forwarded.trim().isEmpty())
		{
			final String first = forwarded.split(",")[0].trim();
			return first.length() > 64 ? first.substring(0, 64) : first;
		}
		return "direct";
	}

	@POST
	@Path("/requests/{id}/decision")
	@Consumes(MediaType.WILDCARD)
	@Produces(MediaType.APPLICATION_JSON)
	public Response onBehalf(@PathParam("id") final String pId, final String pBody)
	{
		final Response denied = ApprovalResource.rightRefusal(this.sessionContext.getSessionOrNull(), "POST /v1/approvals/requests/{id}/decision");
		if (denied != null)
		{
			return denied;
		}
		final Session session = this.sessionContext.getSession();
		final Repository repository = this.sessionContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		if (dataset == null || pId == null || !pId.trim().matches("[0-9]{1,18}"))
		{
			return ApprovalResource.json(404, ApprovalResource.text(this.sessionContext.getLocale(), "approval.unknownRequest"));
		}
		final String refusal = ApprovalResource.governanceRefusal(repository, session, Stewardship.settings(dataset), this.sessionContext.getLocale());
		if (refusal != null)
		{
			return ApprovalResource.json(403, refusal);
		}
		final JsonNode body;
		try
		{
			body = ApprovalResource.MAPPER.readTree(pBody == null || pBody.trim().isEmpty() ? "{}" : pBody);
		}
		catch (final Exception ex)
		{
			return ApprovalResource.json(400, ApprovalResource.text(this.sessionContext.getLocale(), "approval.bodyNotJson"));
		}
		final Adaptation request = dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId.trim()));
		// rule of 2026-10-14: an id sent by the caller is acted on only when EBX lets them read that request (else: as unknown)
		if (request == null || !com.on.ebx.catalog.ebx.FieldAccess.of(session).readable(request))
		{
			return ApprovalResource.json(404, ApprovalResource.text(this.sessionContext.getLocale(), "approval.unknownRequest"));
		}
		final String decision = body.path("decision").asText("").trim().toUpperCase(Locale.ENGLISH);
		final String comment = ExternalApprovals.commentProblem(decision, body.path("comment").asText(""));
		if (comment != null)
		{
			return ApprovalResource.json(400, comment);
		}
		final String error = ExternalApprovals.decide(repository, session, dataset, request, decision, session.getUserReference().getUserId(),
			body.path("comment").asText(""));
		if (error != null)
		{
			return ApprovalResource.json(409, error);
		}
		final ObjectNode out = ApprovalResource.MAPPER.createObjectNode();
		out.put("request", pId.trim());
		out.put("decision", decision);
		out.put("decidedBy", session.getUserReference().getUserId());
		return Response.ok(out.toString()).build();
	}

	@GET
	@Path("/requests/{id}/link")
	@Produces(MediaType.APPLICATION_JSON)
	public Response link(@PathParam("id") final String pId)
	{
		final Response denied = ApprovalResource.rightRefusal(this.sessionContext.getSessionOrNull(), "GET /v1/approvals/requests/{id}/link");
		if (denied != null)
		{
			return denied;
		}
		final Session session = this.sessionContext.getSession();
		final Repository repository = this.sessionContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		if (dataset == null || pId == null || !pId.trim().matches("[0-9]{1,18}"))
		{
			return ApprovalResource.json(404, ApprovalResource.text(this.sessionContext.getLocale(), "approval.unknownRequest"));
		}
		final Stewardship.Settings settings = Stewardship.settings(dataset);
		final String refusal = ApprovalResource.governanceRefusal(repository, session, settings, this.sessionContext.getLocale());
		if (refusal != null)
		{
			return ApprovalResource.json(403, refusal);
		}
		Adaptation request;
		try
		{
			request = dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId.trim()));
		}
		catch (final RuntimeException ex)
		{
			// an id the key type cannot hold (12 digits for an xs:int key) is an unknown request, not a server error
			request = null;
		}
		if (request == null || !com.on.ebx.catalog.ebx.FieldAccess.of(session).readable(request))
		{
			// found by the integration suite (audit D-17): an unknown id used to reach linkFor(null) and answer 500;
			// rule of 2026-10-14: a request the caller may not read answers the same
			return ApprovalResource.json(404, ApprovalResource.text(this.sessionContext.getLocale(), "approval.unknownRequest"));
		}
		final String url = ExternalApprovals.linkFor(request, settings);
		if (url == null)
		{
			return ApprovalResource.json(404, ApprovalResource.text(this.sessionContext.getLocale(), "approval.noLink"));
		}
		final ObjectNode out = ApprovalResource.MAPPER.createObjectNode();
		out.put("request", pId.trim());
		out.put("url", url);
		out.put("expiresAt", String.valueOf(request.getDate(CatalogPaths.AccessRequest.EXTERNAL_LINK_EXPIRES_AT)));
		return Response.ok(out.toString()).header("Cache-Control", "no-store").build();
	}

	/** Audit D-09: the 403 for a caller without the catalog right of the route ({@link CatalogRights#route}), null when it holds it. */
	static Response rightRefusal(final Session pSession, final String pRoute)
	{
		final CatalogRights.Right needed = CatalogRights.route(pRoute);
		if (needed == null || CatalogRights.has(pSession, needed))
		{
			return null;
		}
		CatalogRights.logDenied(pSession, "REST " + pRoute, needed);
		return ApprovalResource.json(403, CatalogRights.refusal("this route (" + pRoute + ")", needed));
	}

	/** Why this session may not act for the approvers, null when it may: a member of the governance profile or an administrator. */
	static String governanceRefusal(final Repository pRepository, final Session pSession, final Stewardship.Settings pSettings, final Locale pLocale)
	{
		final DirectoryHandler directory = DirectoryHandler.getInstance(pRepository);
		if (!directory.isProfileIncluded(pSession.getUserReference(), pSettings.fallback())
			&& !directory.isUserInRole(pSession.getUserReference(), Profile.ADMINISTRATOR))
		{
			return ApprovalResource.text(pLocale, "approval.governanceOnly", pSettings.fallbackProfile);
		}
		return null;
	}

	// ------------------------------------------------------------------ pages

	/** Audit D2-12: a text of the page or of a refusal, from the bundles, in the caller's language. */
	static String text(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return Messages.get(Messages.class, pLocale, pKey, pArgs);
	}

	static Response json(final int pStatus, final String pMessage)
	{
		final ObjectNode out = ApprovalResource.MAPPER.createObjectNode();
		out.put("error", pMessage);
		return Response.status(pStatus).type(MediaType.APPLICATION_JSON).entity(out.toString()).build();
	}

	/**
	 * Audit D-26: the data owner opens this page from a mail, outside any perspective: the colours of the default
	 * (advanced) perspective, read with the module's system session; none when they cannot be read.
	 */
	static String theme(final Repository pRepository)
	{
		try
		{
			final Session session = Stewardship.systemSession();
			if (pRepository == null || session == null)
			{
				return "";
			}
			return ThemeTokens.style(PerspectiveHandler.newInstance(pRepository, session).getAdvancedPerspective());
		}
		catch (final RuntimeException ex)
		{
			return "";
		}
	}

	static Response html(final int pStatus, final String pBody)
	{
		return ApprovalResource.html(pStatus, pBody, "");
	}

	/** The page, with {@code pTheme} (a {@link ThemeTokens#style} block, or empty) after the module's own style. */
	static Response html(final int pStatus, final String pBody, final String pTheme)
	{
		final String page = "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
			+ "<meta name=\"robots\" content=\"noindex\"><title>ON EBX Data catalog</title><style>"
			+ "body{margin:0;font:15px/1.5 -apple-system,'Segoe UI',Roboto,sans-serif;background:#f4f6f8;color:#1d2733}"
			+ "main{max-width:620px;margin:40px auto;background:#fff;border-radius:10px;box-shadow:0 1px 3px rgba(0,0,0,.12);padding:28px 32px}"
			+ "h1{font-size:20px;margin:0 0 6px}.brand{color:var(--ebx-main-ink,#0e6f8f);font-weight:600;font-size:13px;text-transform:uppercase;letter-spacing:.04em}"
			+ "dl{display:grid;grid-template-columns:140px 1fr;gap:6px 12px;margin:18px 0}dt{color:#5b6875}dd{margin:0}"
			+ "textarea{width:100%;box-sizing:border-box;min-height:80px;font:inherit;padding:8px;border:1px solid #c7d0d9;border-radius:6px}"
			+ ".actions{display:flex;gap:10px;margin-top:14px}button{font:inherit;font-weight:600;border:0;border-radius:6px;padding:10px 18px;cursor:pointer}"
			+ ".ok{background:var(--ebx-button,#0e6f8f);color:var(--ebx-button-text,#fff)}.no{background:#e9edf1;color:#9b1c1c}.note{color:#5b6875;font-size:13px;margin-top:18px}"
			+ "</style>" + (pTheme == null ? "" : pTheme) + "</head><body><main><div class=\"brand\">ON EBX Data catalog</div>" + pBody + "</main></body></html>";
		return Response.status(pStatus).type(ApprovalResource.HTML).entity(page)
			.header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer").header("X-Frame-Options", "DENY")
			.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'").build();
	}

	static String form(final Adaptation pDataset, final Adaptation pRequest, final Locale pLocale)
	{
		final Adaptation asset = AccessRequests.asset(pRequest);
		final String product = pRequest.getString(CatalogPaths.AccessRequest.DATA_PRODUCT);
		final Adaptation productRecord = product == null ? null : pDataset.getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(product));
		final Object days = pRequest.get(CatalogPaths.AccessRequest.DURATION_DAYS);
		final StringBuilder sb = new StringBuilder();
		sb.append("<h1>").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.title", pRequest.getOccurrencePrimaryKey().format()))).append("</h1>");
		sb.append("<p>").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.intro", People.name(pDataset, pRequest.getString(CatalogPaths.AccessRequest.APPROVER)))))
			.append("</p><dl>");
		ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.requester"), pRequest.getString(CatalogPaths.AccessRequest.REQUESTER));
		if (productRecord != null) ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.product"), productRecord.getString(CatalogPaths.DataProduct.NAME));
		if (asset != null) ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.asset"), asset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
		ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.purpose"), pRequest.getString(CatalogPaths.AccessRequest.PURPOSE));
		ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.duration"), ApprovalResource.text(pLocale, "approval.days", days == null ? "90" : String.valueOf(days)));
		ApprovalResource.row(sb, ApprovalResource.text(pLocale, "approval.reason"), pRequest.getString(CatalogPaths.AccessRequest.REASON));
		sb.append("</dl><form method=\"post\"><label for=\"comment\">").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.comment")))
			.append("</label><textarea id=\"comment\" name=\"comment\" maxlength=\"2000\"></textarea><div class=\"actions\">")
			.append("<button class=\"ok\" name=\"decision\" value=\"APPROVED\">").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.approve"))).append("</button>")
			.append("<button class=\"no\" name=\"decision\" value=\"REJECTED\">").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.refuse"))).append("</button></div></form>")
			.append("<p class=\"note\">").append(ApprovalResource.esc(ApprovalResource.text(pLocale, "approval.note"))).append("</p>");
		return sb.toString();
	}

	static void row(final StringBuilder pOut, final String pLabel, final String pValue)
	{
		pOut.append("<dt>").append(ApprovalResource.esc(pLabel)).append("</dt><dd>").append(ApprovalResource.esc(pValue == null || pValue.trim().isEmpty() ? "-" : pValue)).append("</dd>");
	}

	/** The page of an outcome: its title and text are the bundle keys {@code approval.<kind>.title} / {@code .text} (INVALID for any kind not listed). */
	static String message(final Locale pLocale, final String pKind)
	{
		final String kind = "APPROVED".equals(pKind) || "REJECTED".equals(pKind) || "EXPIRED".equals(pKind) || "COMMENT_REQUIRED".equals(pKind)
			|| "BAD_REQUEST".equals(pKind) || "FAILED".equals(pKind) || "RATE_LIMITED".equals(pKind) ? pKind : "INVALID";
		return "<h1>" + ApprovalResource.esc(ApprovalResource.text(pLocale, "approval." + kind + ".title")) + "</h1><p>"
			+ ApprovalResource.esc(ApprovalResource.text(pLocale, "approval." + kind + ".text")) + "</p>";
	}

	static String esc(final String pText)
	{
		if (pText == null) return "";
		return pText.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
	}
}
