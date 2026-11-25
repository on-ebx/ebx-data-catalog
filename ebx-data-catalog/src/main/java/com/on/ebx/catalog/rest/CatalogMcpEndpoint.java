package com.on.ebx.catalog.rest;

import java.io.InputStream;
import java.util.Locale;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogVersion;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.OpenLineageLimits;
import com.on.ebx.catalog.ebx.mcp.CatalogMcpTools;
import com.orchestranetworks.rest.inject.SessionContext;
import com.orchestranetworks.service.Session;

/**
 * The catalog's MCP endpoint (2026-09-30), {@code POST /ebx-data-catalog/rest/mcp}: MCP over streamable
 * HTTP (JSON-RPC 2.0, one JSON answer per request, no server-sent events), authenticated like any EBX
 * REST call (Basic, token, session), serving the read-only tools of {@link CatalogMcpTools}. A custom
 * module cannot register a native EBX MCP server (only core and add-on modules may), hence this endpoint,
 * modelled on ebx-connectors' one. Disabled with {@code -Debx.catalog.mcp=false}.
 */
@Path("/mcp")
@Produces(MediaType.APPLICATION_JSON)
public final class CatalogMcpEndpoint
{
	public static final String PROTOCOL_VERSION = "2025-06-18";
	static final ObjectMapper MAPPER = new ObjectMapper();
	private final SessionContext sessionContext;

	public CatalogMcpEndpoint(@Context final SessionContext pSessionContext)
	{
		this.sessionContext = pSessionContext;
	}

	static boolean enabled()
	{
		return !"false".equalsIgnoreCase(System.getProperty("ebx.catalog.mcp", "true").trim());
	}

	/**
	 * Streamable HTTP without server-sent events: a client probing {@code GET} (to open a stream) or
	 * {@code DELETE} (to end a session) must get {@code 405} with {@code Allow: POST, OPTIONS} to fall back to
	 * plain request/response; any other answer makes Claude Code drop the connection silently (CLAUDE.md §1).
	 */
	@GET
	@Produces(MediaType.WILDCARD)
	public Response get()
	{
		return CatalogMcpEndpoint.methodNotAllowed();
	}

	@DELETE
	@Produces(MediaType.WILDCARD)
	public Response delete()
	{
		return CatalogMcpEndpoint.methodNotAllowed();
	}

	@jakarta.ws.rs.OPTIONS
	@Produces(MediaType.WILDCARD)
	public Response options()
	{
		return Response.ok().header("Allow", "POST,OPTIONS").build();
	}

	static Response methodNotAllowed()
	{
		return CatalogMcpEndpoint.enabled() ? Response.status(405).header("Allow", "POST,OPTIONS").build() : Response.status(404).build();
	}

	@POST
	@Consumes({ MediaType.APPLICATION_JSON, MediaType.WILDCARD })
	public Response handle(@HeaderParam("Content-Length") final String pContentLength, final InputStream pBody)
	{
		if (!CatalogMcpEndpoint.enabled())
		{
			return Response.status(404).build();
		}
		// audit D2-05: authentication first, then a body read at most one byte past its bound
		final Session session = this.sessionContext.getSessionOrNull();
		if (session == null)
		{
			return Response.status(401).header("WWW-Authenticate", "Basic realm=\"EBX\"").entity("{\"error\":\"Authentication required\"}").build();
		}
		final Locale bodyLocale = this.sessionContext.getLocale() == null ? Locale.ENGLISH : this.sessionContext.getLocale();
		final JsonNode[] parsed = new JsonNode[1];
		final Response unreadable = CatalogMcpEndpoint.readRequest(pContentLength, pBody, bodyLocale, parsed);
		if (unreadable != null)
		{
			return unreadable;
		}
		final JsonNode request = parsed[0];
		final OpenLineageLimits.Violation batch = request.isArray() ? OpenLineageLimits.checkBatch(request.size(), OpenLineageLimits.maxMcpBatch()) : null;
		if (batch != null)
		{
			return CatalogMcpEndpoint.refused(batch, bodyLocale);
		}
		final Locale locale = this.sessionContext.getLocale() == null ? Locale.ENGLISH : this.sessionContext.getLocale();
		final CatalogMcpTools tools = new CatalogMcpTools(session, this.sessionContext.getRepository(), locale);
		// audit D-09: what the caller may call is decided once per request; tools/list shows nothing else
		final CatalogRights.Right granted = CatalogRights.granted(session);
		if (request.isArray())
		{
			final ArrayNode answers = CatalogMcpEndpoint.MAPPER.createArrayNode();
			for (final JsonNode one : request)
			{
				final JsonNode answer = CatalogMcpEndpoint.dispatch(one, tools, granted);
				if (answer != null) answers.add(answer);
			}
			return answers.size() == 0 ? Response.status(202).build() : Response.ok(answers.toString()).build();
		}
		final JsonNode answer = CatalogMcpEndpoint.dispatch(request, tools, granted);
		return answer == null ? Response.status(202).build() : Response.ok(answer.toString()).build();
	}

	/**
	 * Audit D2-05, X3-08: the JSON-RPC message of a POST, read at most one byte past its bound, its nesting counted by streaming, then parsed. Returns the
	 * answer to send (413 too large, 400 nested past the bound, 400 parse error or invalid request: a Jackson read constraint is an IOException like any
	 * other parse error, so there is never a 500 or a StackOverflowError), or null with the message in {@code pParsed[0]}.
	 */
	static Response readRequest(final String pContentLength, final InputStream pBody, final Locale pLocale, final JsonNode[] pParsed)
	{
		final long maxBody = OpenLineageLimits.maxMcpBodyBytes();
		final OpenLineageLimits.Violation declared = OpenLineageLimits.declaredLength(pContentLength, maxBody, OpenLineageLimits.PROP_MCP_BODY);
		if (declared != null)
		{
			return CatalogMcpEndpoint.refused(declared, pLocale);
		}
		final byte[] raw;
		try
		{
			raw = OpenLineageLimits.readBounded(pBody, maxBody, OpenLineageLimits.PROP_MCP_BODY);
		}
		catch (final OpenLineageLimits.TooLarge ex)
		{
			return CatalogMcpEndpoint.refused(ex.violation, pLocale);
		}
		catch (final java.io.IOException ex)
		{
			return Response.status(400).entity(CatalogMcpEndpoint.error(null, -32700, "Parse error: " + ex.getMessage()).toString()).build();
		}
		final OpenLineageLimits.Violation deep = OpenLineageLimits.checkDepth(raw, OpenLineageLimits.maxJsonDepth());
		if (deep != null)
		{
			return CatalogMcpEndpoint.refused(deep, pLocale);
		}
		final JsonNode request;
		try
		{
			request = raw.length == 0 ? null : CatalogMcpEndpoint.MAPPER.readTree(raw);
		}
		catch (final Exception ex)
		{
			return Response.status(400).entity(CatalogMcpEndpoint.error(null, -32700, "Parse error: " + ex.getMessage()).toString()).build();
		}
		if (request == null || request.isMissingNode())
		{
			return Response.status(400).entity(CatalogMcpEndpoint.error(null, -32600, "Invalid request").toString()).build();
		}
		pParsed[0] = request;
		return null;
	}

	/** Audit D2-05: the JSON-RPC error of a call over a bound: its HTTP status, code, bound and property, in the caller's language. */
	static Response refused(final OpenLineageLimits.Violation pViolation, final Locale pLocale)
	{
		final ObjectNode out = CatalogMcpEndpoint.error(null, -32600, "[" + pViolation.code + "] " + com.on.ebx.catalog.ebx.ui.Messages.get(
			com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pViolation.messageKey, String.valueOf(pViolation.limit), pViolation.property));
		final ObjectNode data = out.with("error").putObject("data");
		data.put("code", pViolation.code);
		data.put("property", pViolation.property);
		data.put("limit", pViolation.limit);
		return Response.status(pViolation.status).entity(out.toString()).build();
	}

	/**
	 * One JSON-RPC message; null for a notification (no answer). {@code pGranted} is the caller's widest catalog right
	 * ({@link CatalogRights#granted}): tools/list lists only the tools it covers (none without a right), and a call of
	 * another tool is refused by the tool itself.
	 */
	static JsonNode dispatch(final JsonNode pMessage, final CatalogMcpTools pTools, final CatalogRights.Right pGranted)
	{
		final JsonNode id = pMessage.get("id");
		final String method = pMessage.path("method").asText("");
		final JsonNode params = pMessage.has("params") ? pMessage.get("params") : CatalogMcpEndpoint.MAPPER.createObjectNode();
		if (method.startsWith("notifications/"))
		{
			return null;
		}
		if ("initialize".equals(method))
		{
			final ObjectNode result = CatalogMcpEndpoint.MAPPER.createObjectNode();
			final JsonNode wanted = params.get("protocolVersion");
			result.put("protocolVersion", wanted == null || wanted.isNull() ? CatalogMcpEndpoint.PROTOCOL_VERSION : wanted.asText());
			result.putObject("capabilities").putObject("tools").put("listChanged", false);
			final ObjectNode info = result.putObject("serverInfo");
			info.put("name", CatalogMcpTools.SERVER_NAME);
			info.put("title", "ON EBX data catalog");
			info.put("version", CatalogVersion.current().version());
			result.put("instructions", CatalogMcpTools.SERVER_DESCRIPTION + " Start with " + CatalogMcpTools.T_SEARCH + ".");
			return CatalogMcpEndpoint.result(id, result);
		}
		if ("ping".equals(method))
		{
			return CatalogMcpEndpoint.result(id, CatalogMcpEndpoint.MAPPER.createObjectNode());
		}
		if ("tools/list".equals(method))
		{
			final ObjectNode result = CatalogMcpEndpoint.MAPPER.createObjectNode();
			final ArrayNode tools = result.putArray("tools");
			for (final CatalogMcpTools.Tool tool : CatalogMcpTools.CATALOG)
			{
				if (pGranted != null && pGranted.covers(CatalogRights.tool(tool.name)))
				{
					tools.add(CatalogMcpEndpoint.toolJson(tool));
				}
			}
			return CatalogMcpEndpoint.result(id, result);
		}
		if ("tools/call".equals(method))
		{
			final String name = params.path("name").asText("");
			if (CatalogMcpTools.tool(name) == null)
			{
				return CatalogMcpEndpoint.error(id, -32602, "Unknown tool: " + name);
			}
			final ObjectNode data = pTools.invoke(name, params.get("arguments"));
			final ObjectNode result = CatalogMcpEndpoint.MAPPER.createObjectNode();
			final ObjectNode text = result.putArray("content").addObject();
			text.put("type", "text");
			text.put("text", data.toString());
			result.set("structuredContent", data);
			result.put("isError", data.has("error"));
			return CatalogMcpEndpoint.result(id, result);
		}
		if ("resources/list".equals(method) || "prompts/list".equals(method))
		{
			final ObjectNode result = CatalogMcpEndpoint.MAPPER.createObjectNode();
			result.putArray("resources/list".equals(method) ? "resources" : "prompts");
			return CatalogMcpEndpoint.result(id, result);
		}
		return CatalogMcpEndpoint.error(id, -32601, "Method not found: " + method);
	}

	static ObjectNode toolJson(final CatalogMcpTools.Tool pTool)
	{
		final ObjectNode t = CatalogMcpEndpoint.MAPPER.createObjectNode();
		t.put("name", pTool.name);
		t.put("title", pTool.title);
		t.put("description", pTool.description);
		final ObjectNode schema = t.putObject("inputSchema");
		schema.put("type", "object");
		final ObjectNode properties = schema.putObject("properties");
		final ArrayNode required = schema.putArray("required");
		for (final CatalogMcpTools.Param param : pTool.params)
		{
			final ObjectNode p = properties.putObject(param.name);
			p.put("type", param.type);
			p.put("description", param.description);
			if (param.required) required.add(param.name);
		}
		if (required.size() == 0) schema.remove("required");
		final ObjectNode annotations = t.putObject("annotations");
		annotations.put("readOnlyHint", true);
		annotations.put("destructiveHint", false);
		annotations.put("idempotentHint", true);
		annotations.put("openWorldHint", false);
		return t;
	}

	static ObjectNode result(final JsonNode pId, final JsonNode pResult)
	{
		final ObjectNode out = CatalogMcpEndpoint.MAPPER.createObjectNode();
		out.put("jsonrpc", "2.0");
		out.set("id", pId == null ? NullNode.getInstance() : pId);
		out.set("result", pResult);
		return out;
	}

	static ObjectNode error(final JsonNode pId, final int pCode, final String pMessage)
	{
		final ObjectNode out = CatalogMcpEndpoint.MAPPER.createObjectNode();
		out.put("jsonrpc", "2.0");
		out.set("id", pId == null ? NullNode.getInstance() : pId);
		final ObjectNode error = out.putObject("error");
		error.put("code", pCode);
		error.put("message", pMessage);
		return out;
	}
}
