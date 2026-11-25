package com.on.ebx.catalog.rest;

import com.fasterxml.jackson.databind.JsonNode;

/** Offline: the JSON-RPC protocol of the catalog MCP endpoint (no EBX session needed for these methods). */
public final class CatalogMcpEndpointTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final JsonNode init = CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree(
			"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}"), null, null);
		check("2025-03-26".equals(init.path("result").path("protocolVersion").asText()), "echoes the client's protocol version");
		check("data-catalog".equals(init.path("result").path("serverInfo").path("name").asText()), "server name");
		check(com.on.ebx.catalog.core.CatalogVersion.current().version().equals(init.path("result").path("serverInfo").path("version").asText()),
			"serverInfo.version is the version of the build (audit D-16), no longer a literal");
		check(init.path("result").path("capabilities").has("tools"), "tools capability");
		// audit D-09: tools/list shows only the tools the caller's catalog right covers
		final JsonNode none = CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"), null, null);
		check(none.path("result").path("tools").isArray() && none.path("result").path("tools").size() == 0, "no right: an empty tool list, not an error");
		final JsonNode list = CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"), null,
			com.on.ebx.catalog.ebx.CatalogRights.Right.CONSUME);
		check(list.path("result").path("tools").size() == 7, "seven tools listed to a consumer");
		for (final JsonNode t : list.path("result").path("tools"))
		{
			check(t.path("annotations").path("readOnlyHint").asBoolean(false), "read-only: " + t.path("name").asText());
			check("object".equals(t.path("inputSchema").path("type").asText()), "schema: " + t.path("name").asText());
		}
		check(CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"), null, null) == null,
			"no answer to a notification");
		final JsonNode unknown = CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree(
			"{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"drop_everything\"}}"), null, com.on.ebx.catalog.ebx.CatalogRights.Right.ADMINISTER);
		check(unknown.path("error").path("code").asInt() == -32602, "unknown tool refused before any EBX access");
		check(CatalogMcpEndpoint.dispatch(CatalogMcpEndpoint.MAPPER.readTree("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"x\"}"), null, null)
			.path("error").path("code").asInt() == -32601, "unknown method");
		check(new CatalogMcpEndpoint(null).get().getStatus() == 405 && "POST,OPTIONS".equals(new CatalogMcpEndpoint(null).delete().getHeaderString("Allow")),
			"GET/DELETE answer 405 + Allow, so clients fall back to request/response");
		// audit D2-05: a batch over the bound answers a coded JSON-RPC error naming the bound and the property, in the caller's language
		check(com.on.ebx.catalog.ebx.OpenLineageLimits.checkBatch(21, 20) != null && com.on.ebx.catalog.ebx.OpenLineageLimits.checkBatch(20, 20) == null, "21 messages refused, 20 pass");
		final jakarta.ws.rs.core.Response refused = CatalogMcpEndpoint.refused(com.on.ebx.catalog.ebx.OpenLineageLimits.checkBatch(21, 20), java.util.Locale.FRENCH);
		final JsonNode answer = CatalogMcpEndpoint.MAPPER.readTree(String.valueOf(refused.getEntity()));
		check(refused.getStatus() == 400 && answer.path("error").path("code").asInt() == -32600
			&& com.on.ebx.catalog.ebx.OpenLineageLimits.CODE_MCP_BATCH.equals(answer.path("error").path("data").path("code").asText()), "a batch of 21: JSON-RPC error with the code");
		final String text = answer.path("error").path("message").asText();
		check(text.contains(com.on.ebx.catalog.ebx.OpenLineageLimits.PROP_MCP_BATCH) && text.contains("20") && text.contains("lot"), "French message with bound and property: " + text);
		check(CatalogMcpEndpoint.MAPPER.readTree(String.valueOf(CatalogMcpEndpoint.refused(com.on.ebx.catalog.ebx.OpenLineageLimits.checkBatch(21, 20),
			java.util.Locale.ENGLISH).getEntity())).path("error").path("message").asText().contains("batch"), "English message");
		System.out.println("PASS: catalog MCP endpoint protocol (initialize, tools/list filtered by the catalog right, notifications, errors, 405 probes)");
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
