package com.on.ebx.catalog.ebx;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Audit X3-08 (1.4.1): the bounds with which this module reads JSON, written down in one place and published by {@code GET /rest/v1/status}.
 * <p>
 * Two layers. The module's own, set by properties ({@link OpenLineageLimits}): a body is read at most one byte past its size bound (MCP 1 MB,
 * OpenLineage 16 MB), then its nesting is counted by streaming (64 levels) before any tree is built. Under them, the read constraints that
 * Jackson applies by itself since 2.15 (nesting 1000, string 20,000,000 characters, number 1000 characters, name 50,000 characters): the module
 * keeps Jackson's DEFAULTS and does not set any, on purpose. No legitimate input of the module can carry a 20-million-character string: the MCP body
 * stops at 1 MB, the OpenLineage body at 16 MB (a string longer than Jackson's bound needs a body over 20 MB, so the body bound is reached first;
 * only an operator who raises {@code ebx.catalog.openlineage.maxBodyBytes} past 20 MB can meet the string bound, and then gets a plain 400), and
 * the JSON the module re-reads from its own tables is cut well before (100 KB for policies and bulk requests, 1 MB for run snapshots). Because the
 * defaults are kept, nothing here needs to run before the first {@code ObjectMapper} is created.
 * <p>
 * Every reader of an external JSON text catches {@code IOException} or {@code Exception}; a {@code StreamConstraintsException} is an
 * {@code IOException}, so a document over a Jackson bound is a 400 / JSON-RPC parse error, never a 500 or a {@code StackOverflowError}.
 */
public final class JsonReadBounds
{
	private JsonReadBounds()
	{
	}

	/** The Jackson read constraints a plain {@code new ObjectMapper()} of this module gets (the same defaults every reader of the module uses). */
	public static StreamReadConstraints jackson()
	{
		final JsonFactory factory = new ObjectMapper().getFactory();
		return factory.streamReadConstraints();
	}

	/** The version of the jackson-core that is loaded. */
	public static String jacksonVersion()
	{
		return com.fasterxml.jackson.core.json.PackageVersion.VERSION.toString();
	}

	/** {@code {jackson {version, maxNestingDepth, maxStringLength, maxNumberLength, maxNameLength, maxDocumentLength}, mcp {...}, openlineage {...}}}. */
	public static ObjectNode describe()
	{
		final ObjectMapper mapper = new ObjectMapper();
		final ObjectNode out = mapper.createObjectNode();
		final StreamReadConstraints constraints = JsonReadBounds.jackson();
		final ObjectNode jackson = out.putObject("jackson");
		jackson.put("version", JsonReadBounds.jacksonVersion());
		jackson.put("choice", "Jackson defaults, none set by the module");
		jackson.put("maxNestingDepth", constraints.getMaxNestingDepth());
		jackson.put("maxStringLength", constraints.getMaxStringLength());
		jackson.put("maxNumberLength", constraints.getMaxNumberLength());
		jackson.put("maxNameLength", constraints.getMaxNameLength());
		jackson.put("maxDocumentLength", constraints.getMaxDocumentLength());
		final ObjectNode mcp = out.putObject("mcp");
		mcp.put("maxBodyBytes", OpenLineageLimits.maxMcpBodyBytes());
		mcp.put("maxBatch", OpenLineageLimits.maxMcpBatch());
		mcp.put("maxJsonDepth", OpenLineageLimits.maxJsonDepth());
		final ObjectNode lineage = out.putObject("openlineage");
		lineage.put("maxBodyBytes", OpenLineageLimits.maxBodyBytes());
		lineage.put("maxEvents", OpenLineageLimits.maxEvents());
		lineage.put("maxFieldsPerEvent", OpenLineageLimits.maxFieldsPerEvent());
		lineage.put("maxJsonDepth", OpenLineageLimits.maxJsonDepth());
		// true when a body can be long enough to hold a string over Jackson's bound: then Jackson's refusal, not the body bound, is the first to speak
		lineage.put("stringBoundReachable", OpenLineageLimits.maxBodyBytes() > constraints.getMaxStringLength());
		mcp.put("stringBoundReachable", OpenLineageLimits.maxMcpBodyBytes() > constraints.getMaxStringLength());
		return out;
	}
}
