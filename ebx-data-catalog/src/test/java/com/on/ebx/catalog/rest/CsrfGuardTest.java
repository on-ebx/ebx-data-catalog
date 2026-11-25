package com.on.ebx.catalog.rest;

/**
 * Audit D-12: the decision of {@link CsrfGuard}, with the requests the module really receives — its own screens,
 * the approval page, ebx-connectors, ebx-mdm-factory, an MCP client — and the forged ones. Pure: no container.
 */
public final class CsrfGuardTest
{
	private static final String HOST = "ebx.example.com:8443";

	public static void main(final String[] pArgs)
	{
		for (final String method : new String[] { "GET", "HEAD", "OPTIONS", null })
		{
			check(method + " is not checked", refusal(method, "v1/ports/3/publish", null, null, "https://evil.example", null, null, HOST) == null);
		}
		for (final String method : new String[] { "POST", "put", "PATCH", "DELETE" })
		{
			check(method + " without any proof is refused", refusal(method, "v1/ports/3/publish", null, null, null, null, null, HOST) != null);
		}

		// ------------------------------------------------------------------ the module's own screens (same-origin fetch)
		check("a screen's fetch names this server in Origin", refusal("POST", "v1/ports/3/publish", null, null, "https://ebx.example.com:8443", null, "same-origin", HOST) == null);
		check("a screen's fetch with X-Requested-With passes behind a proxy that rewrites Host",
			refusal("POST", "v1/products/C360/usage/draft", null, "XMLHttpRequest", "https://ebx.example.com", null, "same-origin", "tomcat-1:8080") == null);
		check("default https port: Origin without a port, Host without a port", CsrfGuard.sameHost("https://ebx.example.com", "ebx.example.com", null));
		check("default https port: Host with 443", CsrfGuard.sameHost("https://ebx.example.com", "ebx.example.com:443", null));
		check("default http port", CsrfGuard.sameHost("http://localhost", "localhost:80", null));
		check("explicit port", CsrfGuard.sameHost("http://localhost:8080", "LOCALHOST:8080", null));
		check("another port is another origin", !CsrfGuard.sameHost("http://localhost:3000", "localhost:8080", null));
		check("a host that only starts the same is another origin", !CsrfGuard.sameHost("https://ebx.example.com.evil.example", "ebx.example.com", null));
		check("the host a proxy forwards counts", CsrfGuard.sameHost("https://ebx.example.com", "tomcat-1:8080", "ebx.example.com, proxy-2"));
		check("an older browser names this server in Referer only",
			refusal("POST", "v1/tagging/reviews", null, null, null, "http://localhost:8080/ebx-ui/ui/x?y=1", null, "localhost:8080") == null);

		// ------------------------------------------------------------------ forged from another site
		check("a form of another site is refused", refusal("POST", "v1/tagging/reviews", null, null, "https://evil.example", null, "cross-site", HOST) != null);
		check("a sandboxed or referrer-less page (Origin: null) is refused", refusal("POST", "v1/tagging/reviews", null, null, "null", null, null, HOST) != null);
		check("a foreign Referer is refused", refusal("POST", "v1/tagging/reviews", null, null, null, "https://evil.example/page", null, HOST) != null);
		check("cached Basic credentials replayed from another site are refused",
			refusal("POST", "v1/openlineage", "Basic YTpi", null, "https://evil.example", null, "cross-site", HOST) != null);
		check("a browser request without Origin is not taken for the server-side lineage call",
			CsrfGuard.refusal("POST", "v1/openlineage", null, null, null, null, "cross-site", HOST, null, true) != null);
		check("the on-behalf decision is authenticated: no exemption", refusal("POST", "v1/approvals/requests/7/decision", null, null, "null", null, null, HOST) != null);

		// ------------------------------------------------------------------ programs
		check("ebx-connectors, dbt, curl: Authorization and no origin", refusal("POST", "v1/openlineage", "Basic YTpi", null, null, null, null, "localhost:8080") == null);
		check("an MCP client ends its session with DELETE and Authorization", refusal("DELETE", "mcp", "Basic YTpi", null, null, null, null, "localhost:8080") == null);
		// audit D2-15: a cookie alone is not proof that the request was not forged; programs say so with X-Requested-With or Authorization
		check("a program sending X-Requested-With: ebx-catalog-client is accepted with the cookie alone",
			refusal("POST", "/v1/openlineage", null, "ebx-catalog-client", null, null, null, "localhost:8080") == null);
		check("cookie only, no header at all: refused once the tolerance is over",
			CsrfGuard.refusal("POST", "/v1/openlineage", null, null, null, null, null, "localhost:8080", null, false) != null);
		check("... and the refusal says what to send", CsrfGuard.R_OPEN_LINEAGE.equals(CsrfGuard.refusal("POST", "/v1/openlineage", null, null, null, null, null, "localhost:8080", null, false)));
		check("cookie only, with Sec-Fetch-Site: refused even during the tolerance (a browser)",
			CsrfGuard.refusal("POST", "/v1/openlineage", null, null, null, null, "cross-site", "localhost:8080", null, true) != null);
		check("during the tolerance, ebx-mdm-factory of today (cookie only, from the server) is still accepted and flagged as legacy",
			CsrfGuard.refusal("POST", "/v1/openlineage", null, null, null, null, null, "localhost:8080", null, true) == null
				&& CsrfGuard.legacyUse("POST", "/v1/openlineage", null, null, null, null, null));
		check("X-Requested-With and Authorization are not legacy uses",
			!CsrfGuard.legacyUse("POST", "v1/openlineage", null, "x", null, null, null) && !CsrfGuard.legacyUse("POST", "v1/openlineage", "Basic YTpi", null, null, null, null));
		final long now = java.time.LocalDate.parse("2026-11-15").atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
		// audit D3-12: closed by default, whatever the date; open only when the property names a date that is not past
		check("no property: closed on a fresh installation", !CsrfGuard.legacyAllowed(null, now));
		check("blank property: closed", !CsrfGuard.legacyAllowed("  ", now));
		check("an explicit date opens it", CsrfGuard.legacyAllowed("2026-12-31", now));
		check("and it closes after that date", !CsrfGuard.legacyAllowed("2026-12-31", java.time.LocalDate.parse("2027-01-01").atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()));
		System.clearProperty(CsrfGuard.PROP_LEGACY_UNTIL);
		check("status: closed, no date, by default", Boolean.FALSE.equals(CsrfGuard.toleranceState().get("open")) && CsrfGuard.toleranceState().get("until") == null);
		System.setProperty(CsrfGuard.PROP_LEGACY_UNTIL, "2999-01-01");
		check("status: open until the date the property gives", Boolean.TRUE.equals(CsrfGuard.toleranceState().get("open")) && "2999-01-01".equals(CsrfGuard.toleranceState().get("until")));
		System.setProperty(CsrfGuard.PROP_LEGACY_UNTIL, "never");
		check("status: never is closed", Boolean.FALSE.equals(CsrfGuard.toleranceState().get("open")) && CsrfGuard.toleranceState().get("until") == null);
		System.clearProperty(CsrfGuard.PROP_LEGACY_UNTIL);
		check("the end date itself is inclusive", CsrfGuard.legacyAllowed("2026-11-15", now + 23L * 3600L * 1000L) && !CsrfGuard.legacyAllowed("2026-11-14", now));
		check("never closes it at once", !CsrfGuard.legacyAllowed("never", now));
		check("a mistyped date closes it (fails closed)", !CsrfGuard.legacyAllowed("31/12/2026", now));
		check("the refusal is answered in the caller's language", CsrfGuard.locale("fr-FR,fr;q=0.9,en;q=0.8").getLanguage().equals("fr") && CsrfGuard.locale(null).getLanguage().equals("en"));
		check("the same bare request on another route is refused", refusal("POST", "v1/tagging/llm", null, null, null, null, null, "localhost:8080") != null);

		// ------------------------------------------------------------------ the anonymous approval link
		check("the approval form posts with Origin: null (its page forbids the referrer)",
			refusal("POST", "v1/approvals/eyJhbGciOi.abc-_", null, null, "null", null, "same-origin", HOST) == null);
		check("with a leading slash too", refusal("POST", "/v1/approvals/token", null, null, "null", null, null, HOST) == null);
		System.out.println("PASS: CSRF guard (own screens, approval link, programs with Authorization, the factory's server-side call; forged requests refused)");
	}

	private static String refusal(final String pMethod, final String pPath, final String pAuthorization, final String pRequestedWith, final String pOrigin,
		final String pReferer, final String pFetchSite, final String pHost)
	{
		return CsrfGuard.refusal(pMethod, pPath, pAuthorization, pRequestedWith, pOrigin, pReferer, pFetchSite, pHost, null, false);
	}

	private static void check(final String pWhat, final boolean pOk)
	{
		if (!pOk)
		{
			throw new AssertionError(pWhat);
		}
	}
}
