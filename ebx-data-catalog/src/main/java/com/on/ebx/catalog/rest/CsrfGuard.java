package com.on.ebx.catalog.rest;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

/**
 * Cross-site request forgery guard of the catalog's REST API. EBX accepts its session cookie on these routes
 * and most of them take only path and query parameters, so a page of another site could make the browser of a
 * signed-in user post one (publish a port, open the tag reviews, decide an access request). A state-changing
 * request (POST, PUT, PATCH, DELETE) is therefore accepted only when something shows it was not forged:
 * <ul>
 * <li>an {@code X-Requested-With} header: a page of another site cannot add it without a CORS pre-flight, which
 * EBX does not grant. The module's own screens send it;</li>
 * <li>an {@code Origin} (failing that, a {@code Referer}) naming the host and port the request was sent to: the
 * browser sets them, a page cannot;</li>
 * <li>an {@code Authorization} header on a request that names no origin: a program (ebx-connectors, a dbt or
 * Airflow emitter, an MCP client), not a browser. With an origin of another site it is refused all the same,
 * because a browser replays the Basic credentials it has cached for this server on cross-site requests too.</li>
 * </ul>
 * Two routes are let through on purpose: the approval link ({@code POST /v1/approvals/<token>}), which is
 * anonymous (the token in its address is the authority, no session can be ridden) and whose page forbids the
 * referrer, so its form names no origin; and, for a limited time, {@code POST /v1/openlineage} when the request carries
 * none of the headers a browser adds to a POST ({@code Origin}, {@code Referer}, {@code Sec-Fetch-Site}) and no
 * {@code Authorization} nor {@code X-Requested-With} either (audit D2-15): ebx-mdm-factory used to declare its lineage there
 * from the server with the caller's session token as a cookie and nothing else. That tolerance ends on the date of
 * {@code -Debx.catalog.csrf.openlineageCookieOnlyUntil} ({@code yyyy-MM-dd}, absent by default, which means closed ({@code never} says the
 * same); audit D3-12) and each use is logged, the startup says when it is open and {@code /rest/v1/status} reports it. A program must send {@code X-Requested-With: ebx-catalog-client} or an
 * {@code Authorization} header.
 * Safe methods (GET, HEAD, OPTIONS) are not affected.
 */
@Provider
public final class CsrfGuard implements ContainerRequestFilter
{
	private static final Pattern APPROVAL_LINK = Pattern.compile("(^|.*/)v1/approvals/[^/]+/?$");
	private static final Pattern OPEN_LINEAGE = Pattern.compile("(^|.*/)v1/openlineage/?$");

	/** Audit D2-15: JVM property that ends the cookie-only tolerance of {@code POST /v1/openlineage} (a {@code yyyy-MM-dd} date; absent or {@code never}: closed). */
	public static final String PROP_LEGACY_UNTIL = "ebx.catalog.csrf.openlineageCookieOnlyUntil";
	/** Audit D3-12: CLOSED by default; the tolerance exists only where the property names an end date. */
	public static final String LEGACY_UNTIL_DEFAULT = "never";

	/** Bundle keys of the refusals ({@code Messages_*.properties}). */
	static final String R_ORIGIN = "rest.csrf.origin";
	static final String R_REFERER = "rest.csrf.referer";
	static final String R_NEEDS = "rest.csrf.needs";
	static final String R_OPEN_LINEAGE = "rest.csrf.openlineage";

	@Override
	public void filter(final ContainerRequestContext pContext)
	{
		final boolean legacy = CsrfGuard.legacyAllowed(System.getProperty(CsrfGuard.PROP_LEGACY_UNTIL), System.currentTimeMillis());
		final String refusal = CsrfGuard.refusal(pContext.getMethod(), pContext.getUriInfo().getPath(), pContext.getHeaderString("Authorization"),
			pContext.getHeaderString("X-Requested-With"), pContext.getHeaderString("Origin"), pContext.getHeaderString("Referer"),
			pContext.getHeaderString("Sec-Fetch-Site"), pContext.getHeaderString("Host"), pContext.getHeaderString("X-Forwarded-Host"), legacy);
		if (refusal != null)
		{
			// audit D2-12: the refusal is a bundle key; the answer is in the caller's language (Accept-Language)
			final String text = com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class,
				CsrfGuard.locale(pContext.getHeaderString("Accept-Language")), refusal);
			pContext.abortWith(Response.status(Response.Status.FORBIDDEN).type(MediaType.APPLICATION_JSON)
				.entity("{\"code\":\"CAT-CSRF\",\"error\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}").build());
		}
		else if (CsrfGuard.legacyUse(pContext.getMethod(), pContext.getUriInfo().getPath(), pContext.getHeaderString("Authorization"),
			pContext.getHeaderString("X-Requested-With"), pContext.getHeaderString("Origin"), pContext.getHeaderString("Referer"), pContext.getHeaderString("Sec-Fetch-Site")))
		{
			CsrfGuard.warnLegacy();
		}
	}

	/** The first language of an {@code Accept-Language} header (English when absent or unreadable). */
	static Locale locale(final String pHeader)
	{
		if (!CsrfGuard.present(pHeader))
		{
			return Locale.ENGLISH;
		}
		final String first = pHeader.split(",")[0].split(";")[0].trim();
		return first.isEmpty() || "*".equals(first) ? Locale.ENGLISH : Locale.forLanguageTag(first);
	}

	private static void warnLegacy()
	{
		try
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] POST /openlineage accepted with a session cookie only (no Authorization, no X-Requested-With): "
				+ "tolerated until " + CsrfGuard.untilOf(System.getProperty(CsrfGuard.PROP_LEGACY_UNTIL)) + "; the sender must add X-Requested-With: ebx-catalog-client");
		}
		catch (final RuntimeException ex)
		{
			// no log (offline tests, shutdown): the request itself was handled
		}
		catch (final LinkageError ex)
		{
			// same
		}
	}

	/**
	 * Audit D2-15: whether the cookie-only tolerance of {@code POST /v1/openlineage} is still open: the property is a
	 * {@code yyyy-MM-dd} date (inclusive, UTC); absent, {@code never} or anything unreadable closes it. Pure.
	 */
	static boolean legacyAllowed(final String pUntil, final long pNowMillis)
	{
		final String until = CsrfGuard.untilOf(pUntil);
		try
		{
			final long endOfDay = java.time.LocalDate.parse(until).plusDays(1L).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
			return pNowMillis < endOfDay;
		}
		catch (final java.time.format.DateTimeParseException never)
		{
			return false; // "never", "off" or a mistyped date: closed
		}
	}

	/** Audit D3-12, for {@code /status}: {@code {open, until?}}; open only when the property holds a readable date that is not past. */
	public static java.util.Map<String, Object> toleranceState()
	{
		final String value = System.getProperty(CsrfGuard.PROP_LEGACY_UNTIL);
		final java.util.Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
		out.put("open", CsrfGuard.legacyAllowed(value, System.currentTimeMillis()));
		out.put("until", CsrfGuard.present(value) && !"never".equalsIgnoreCase(value.trim()) ? value.trim() : null);
		out.put("property", CsrfGuard.PROP_LEGACY_UNTIL);
		return out;
	}

	/** Audit D3-12: one WARN at startup when the tolerance is open, with its end date and what to change. */
	public static void logStartup(final com.orchestranetworks.service.LoggingCategory pLog)
	{
		final String value = System.getProperty(CsrfGuard.PROP_LEGACY_UNTIL);
		if (CsrfGuard.legacyAllowed(value, System.currentTimeMillis()))
		{
			pLog.warn("[data-catalog] POST /openlineage accepts a session cookie alone (no Authorization, no X-Requested-With) until " + value.trim()
				+ " because -D" + CsrfGuard.PROP_LEGACY_UNTIL + " is set; remove the property once ebx-mdm-factory 1.3.0 or later sends X-Requested-With.");
		}
	}

	private static String untilOf(final String pUntil)
	{
		return CsrfGuard.present(pUntil) ? pUntil.trim() : CsrfGuard.LEGACY_UNTIL_DEFAULT;
	}

	/** True for the one request the tolerance lets through: {@code POST /v1/openlineage} with none of the five headers that tell a program or a browser. Pure. */
	static boolean legacyUse(final String pMethod, final String pPath, final String pAuthorization, final String pRequestedWith, final String pOrigin,
		final String pReferer, final String pFetchSite)
	{
		final String path = pPath == null ? "" : pPath.trim().replaceFirst("^/+", "");
		return pMethod != null && "POST".equalsIgnoreCase(pMethod) && CsrfGuard.OPEN_LINEAGE.matcher(path).matches() && !CsrfGuard.present(pAuthorization)
			&& !CsrfGuard.present(pRequestedWith) && !CsrfGuard.present(pOrigin) && !CsrfGuard.present(pReferer) && !CsrfGuard.present(pFetchSite);
	}

	/** Pure: POST, PUT, PATCH and DELETE are checked. */
	static boolean mustCheck(final String pMethod)
	{
		final String method = pMethod == null ? "" : pMethod.toUpperCase(Locale.ROOT);
		return "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method);
	}

	/**
	 * The bundle key of the reason the request is refused, null when it is accepted. Pure.
	 *
	 * @param pPath the path of the request inside the REST application ({@code v1/openlineage})
	 * @param pHost the {@code Host} header: the host and port the request was sent to
	 * @param pForwardedHost the {@code X-Forwarded-Host} header of a reverse proxy that rewrites {@code Host}
	 * @param pLegacyOpenLineage whether the cookie-only tolerance of {@code POST /v1/openlineage} is open ({@link #legacyAllowed})
	 */
	static String refusal(final String pMethod, final String pPath, final String pAuthorization, final String pRequestedWith, final String pOrigin,
		final String pReferer, final String pFetchSite, final String pHost, final String pForwardedHost, final boolean pLegacyOpenLineage)
	{
		if (!CsrfGuard.mustCheck(pMethod))
		{
			return null;
		}
		final String path = pPath == null ? "" : pPath.trim().replaceFirst("^/+", "");
		if (CsrfGuard.APPROVAL_LINK.matcher(path).matches() || CsrfGuard.present(pRequestedWith))
		{
			return null;
		}
		if (CsrfGuard.present(pOrigin))
		{
			return CsrfGuard.sameHost(pOrigin, pHost, pForwardedHost) ? null : CsrfGuard.R_ORIGIN;
		}
		if (CsrfGuard.present(pAuthorization))
		{
			return null;
		}
		if (CsrfGuard.present(pReferer))
		{
			return CsrfGuard.sameHost(pReferer, pHost, pForwardedHost) ? null : CsrfGuard.R_REFERER;
		}
		if (!CsrfGuard.present(pFetchSite) && CsrfGuard.OPEN_LINEAGE.matcher(path).matches())
		{
			return pLegacyOpenLineage ? null : CsrfGuard.R_OPEN_LINEAGE;
		}
		return CsrfGuard.R_NEEDS;
	}

	/**
	 * True when {@code pUrl} (an Origin or a Referer) names one of the hosts the request was sent to, port
	 * included. A {@code Host} without a port stands for the default port of the URL's scheme.
	 */
	static boolean sameHost(final String pUrl, final String pHost, final String pForwardedHost)
	{
		final URI url;
		try
		{
			url = URI.create(pUrl.trim());
		}
		catch (final RuntimeException malformed)
		{
			return false;
		}
		final String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
		if (url.getHost() == null || !("http".equals(scheme) || "https".equals(scheme)))
		{
			return false; // "null" (a sandboxed or referrer-less page), a file, an extension
		}
		final int defaultPort = "https".equals(scheme) ? 443 : 80;
		final int port = url.getPort() < 0 ? defaultPort : url.getPort();
		for (final String own : new String[] { pHost, CsrfGuard.first(pForwardedHost) })
		{
			if (!CsrfGuard.present(own))
			{
				continue;
			}
			try
			{
				final URI target = URI.create("http://" + own.trim());
				final int targetPort = target.getPort() < 0 ? defaultPort : target.getPort();
				if (target.getHost() != null && target.getHost().equalsIgnoreCase(url.getHost()) && targetPort == port)
				{
					return true;
				}
			}
			catch (final RuntimeException malformed)
			{
				// not a host: try the next one
			}
		}
		return false;
	}

	/** The first value of a comma-separated header (the host the client addressed, before the proxies). */
	private static String first(final String pValue)
	{
		if (pValue == null)
		{
			return null;
		}
		final int comma = pValue.indexOf(',');
		return comma < 0 ? pValue : pValue.substring(0, comma);
	}

	private static boolean present(final String pValue)
	{
		return pValue != null && !pValue.trim().isEmpty();
	}
}
