package com.on.ebx.catalog.rest;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.ebx.OpenLineageLimits;
import com.orchestranetworks.rest.inject.SessionContext;
import com.orchestranetworks.service.Session;

import jakarta.ws.rs.core.Response;

/**
 * Audit X3-08: a JSON document nested past the bound, or carrying a string past Jackson's bound, presented to a real entry of the module (the catalog's
 * MCP endpoint, the body of POST /openlineage) is refused cleanly: a 400 with a code, never a 500, never a StackOverflowError. Offline: the MCP
 * endpoint is called through its real {@code handle} method with a stand-in session context; the OpenLineage body through the method the route calls.
 */
public final class JsonBodyBoundsTest
{
	private static final ObjectMapper MAPPER = new ObjectMapper();

	public static void main(final String[] pArgs) throws Exception
	{
		final CatalogMcpEndpoint endpoint = new CatalogMcpEndpoint(JsonBodyBoundsTest.context());

		// 1. the module's own depth bound (64): a message nested 65 levels is refused with CAT-JSON-TOO-DEEP, by both entries
		final String deep65 = JsonBodyBoundsTest.nested(65);
		final Response mcp65 = JsonBodyBoundsTest.mcp(endpoint, deep65);
		check(mcp65.getStatus() == 400 && code(mcp65).equals(OpenLineageLimits.CODE_DEPTH), "MCP: 65 levels refused with CAT-JSON-TOO-DEEP: " + mcp65.getEntity());
		final Response lineage65 = JsonBodyBoundsTest.lineage(deep65);
		check(lineage65 != null && lineage65.getStatus() == 400 && code(lineage65).equals(OpenLineageLimits.CODE_DEPTH), "OpenLineage: 65 levels refused with CAT-JSON-TOO-DEEP");
		check(JsonBodyBoundsTest.mcpRead("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}") == null, "an ordinary message passes the read");
		check(JsonBodyBoundsTest.lineageRead("{\"events\":[{\"eventType\":\"COMPLETE\"}]}") == null, "an ordinary OpenLineage body passes the read");

		// 2. an operator who raised the bound over Jackson's own (1000): Jackson's refusal is turned into the same coded answer, no StackOverflowError
		System.setProperty(OpenLineageLimits.PROP_DEPTH, "100000");
		try
		{
			for (final int levels : new int[] { 1001, 5000, 60000 })
			{
				final String body = JsonBodyBoundsTest.nested(levels);
				final Response mcp = JsonBodyBoundsTest.mcp(endpoint, body);
				check(mcp.getStatus() == 400 && code(mcp).equals(OpenLineageLimits.CODE_DEPTH), "MCP: " + levels + " levels, bound raised to 100000: coded 400, got " + mcp.getStatus() + " " + mcp.getEntity());
				check(MAPPER.readTree(String.valueOf(mcp.getEntity())).path("error").path("data").path("limit").asInt() == 1000, "the answer names Jackson's bound (1000) as the limit");
				final Response lineage = JsonBodyBoundsTest.lineage(body);
				check(lineage != null && lineage.getStatus() == 400 && code(lineage).equals(OpenLineageLimits.CODE_DEPTH), "OpenLineage: " + levels + " levels: coded 400");
			}
			// 1000 levels is Jackson's last accepted depth: parsed, the module's own bound being raised
			check(JsonBodyBoundsTest.mcpRead(JsonBodyBoundsTest.nested(1000)) == null, "1000 levels pass when the module's bound is raised to 100000");
		}
		finally
		{
			System.clearProperty(OpenLineageLimits.PROP_DEPTH);
		}

		// 3. a string past Jackson's 20,000,000-character bound, with the body bounds raised so that it can arrive: a 400 parse error, not a 500
		System.setProperty(OpenLineageLimits.PROP_MCP_BODY, "60000000");
		System.setProperty(OpenLineageLimits.PROP_BODY, "60000000");
		try
		{
			final char[] filler = new char[21000000];
			Arrays.fill(filler, 'a');
			final String text = new String(filler);
			final Response mcp = JsonBodyBoundsTest.mcp(endpoint, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + text + "\"}");
			check(mcp.getStatus() == 400 && String.valueOf(mcp.getEntity()).contains("-32700"), "MCP: a 21-million-character string: JSON-RPC parse error, 400: " + mcp.getStatus());
			final Response lineage = JsonBodyBoundsTest.lineage("{\"events\":[{\"x\":\"" + text + "\"}]}");
			check(lineage != null && lineage.getStatus() == 400 && !String.valueOf(lineage.getEntity()).contains(OpenLineageLimits.CODE_BODY),
				"OpenLineage: a 21-million-character string: 400 from the parse, got " + (lineage == null ? "accepted" : String.valueOf(lineage.getStatus())));
		}
		finally
		{
			System.clearProperty(OpenLineageLimits.PROP_MCP_BODY);
			System.clearProperty(OpenLineageLimits.PROP_BODY);
		}

		// 4. the default size bounds still come first: a 1 MB + 1 body is refused unread by size (413), not parsed
		final Response big = JsonBodyBoundsTest.mcp(endpoint, new String(new char[1048577]).replace('\0', ' '));
		check(big.getStatus() == 413, "MCP: over the body bound: 413");

		// 5. not JSON at all stays a 400 (parse error), an empty body an invalid request
		final Response garbage = JsonBodyBoundsTest.mcp(endpoint, "{not json");
		check(garbage.getStatus() == 400 && String.valueOf(garbage.getEntity()).contains("-32700"), "MCP: not JSON: parse error");
		final Response empty = JsonBodyBoundsTest.mcp(endpoint, "");
		check(empty.getStatus() == 400 && String.valueOf(empty.getEntity()).contains("-32600"), "MCP: empty body: invalid request");
		System.out.println("PASS: JSON bodies over the bounds (depth 65 / 1001 / 5000 / 60000, a 21-million-character string) are refused with a 400 and a code on the MCP endpoint and on the OpenLineage body, never a 500 or a StackOverflowError");
	}

	private static String nested(final int pLevels)
	{
		final StringBuilder sb = new StringBuilder(pLevels * 2);
		for (int i = 0; i < pLevels; i++) sb.append('[');
		for (int i = 0; i < pLevels; i++) sb.append(']');
		return sb.toString();
	}

	private static Response mcp(final CatalogMcpEndpoint pEndpoint, final String pBody) throws Exception
	{
		final byte[] bytes = pBody.getBytes(StandardCharsets.UTF_8);
		return pEndpoint.handle(String.valueOf(bytes.length), new ByteArrayInputStream(bytes));
	}

	private static Response mcpRead(final String pBody) throws Exception
	{
		return CatalogMcpEndpoint.readRequest(null, new ByteArrayInputStream(pBody.getBytes(StandardCharsets.UTF_8)), Locale.ENGLISH, new JsonNode[1]);
	}

	private static Response lineage(final String pBody)
	{
		return JsonBodyBoundsTest.lineageRead(pBody);
	}

	private static Response lineageRead(final String pBody)
	{
		final InputStream in = new ByteArrayInputStream(pBody.getBytes(StandardCharsets.UTF_8));
		return CatalogResource.readBody(null, in, Locale.ENGLISH, new JsonNode[1], new int[1]);
	}

	/** The code of a refusal: the JSON-RPC data.code of the MCP answer, the code of the REST answer. */
	private static String code(final Response pResponse) throws Exception
	{
		final JsonNode answer = MAPPER.readTree(String.valueOf(pResponse.getEntity()));
		return answer.has("error") && answer.path("error").isObject() ? answer.path("error").path("data").path("code").asText("") : answer.path("code").asText("");
	}

	/** A session context that is authenticated and knows nothing else: the bodies are refused before anything else of it is asked. */
	private static SessionContext context()
	{
		final Session session = (Session) Proxy.newProxyInstance(Session.class.getClassLoader(), new Class<?>[] { Session.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				throw new UnsupportedOperationException("the session is not asked before the body is read: " + pMethod.getName());
			}
		});
		return (SessionContext) Proxy.newProxyInstance(SessionContext.class.getClassLoader(), new Class<?>[] { SessionContext.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				if ("getSessionOrNull".equals(pMethod.getName()) || "getSession".equals(pMethod.getName())) return session;
				if ("getLocale".equals(pMethod.getName())) return Locale.ENGLISH;
				throw new UnsupportedOperationException(pMethod.getName());
			}
		});
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
