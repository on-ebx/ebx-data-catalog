package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Audit X3-08: the bounds with which the module reads JSON are Jackson's defaults plus its own byte, batch and depth bounds, they are published by
 * GET /status, and no reader of the module has loosened them. Argument: CatalogStatus.java (the status must carry the block).
 */
public final class JsonReadBoundsTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final StreamReadConstraints defaults = StreamReadConstraints.defaults();
		final StreamReadConstraints used = JsonReadBounds.jackson();
		check(used.getMaxNestingDepth() == 1000 && used.getMaxStringLength() == 20000000 && used.getMaxNumberLength() == 1000 && used.getMaxNameLength() == 50000,
			"Jackson's default bounds are the ones the module documents (1000 / 20,000,000 / 1000 / 50,000)");
		// every mapper the module reads external JSON with carries those defaults: none was loosened or tightened
		final ObjectMapper[] mappers = { ConnectorsContractClient.MAPPER, LlmTagging.MAPPER, OpenLineageImporter.MAPPER, BulkGovernance.JSON, RunLineageSnapshots.JSON,
			GlossaryMatching.MAPPER,
			com.on.ebx.catalog.core.PromotionJson.MAPPER };
		for (final ObjectMapper mapper : mappers)
		{
			final StreamReadConstraints c = mapper.getFactory().streamReadConstraints();
			check(c.getMaxNestingDepth() == defaults.getMaxNestingDepth() && c.getMaxStringLength() == defaults.getMaxStringLength()
				&& c.getMaxNumberLength() == defaults.getMaxNumberLength() && c.getMaxNameLength() == defaults.getMaxNameLength(), "a mapper of the module keeps Jackson's defaults");
		}
		final ObjectNode described = JsonReadBounds.describe();
		check(described.path("jackson").path("maxStringLength").asInt() == 20000000 && described.path("jackson").path("maxNestingDepth").asInt() == 1000, "published Jackson bounds");
		check(described.path("jackson").path("version").asText().equals(JsonReadBounds.jacksonVersion()), "published Jackson version");
		check(described.path("mcp").path("maxBodyBytes").asLong() == 1048576L && described.path("mcp").path("maxBatch").asInt() == 20 && described.path("mcp").path("maxJsonDepth").asInt() == 64,
			"published MCP bounds");
		check(described.path("openlineage").path("maxBodyBytes").asLong() == 16777216L && described.path("openlineage").path("maxJsonDepth").asInt() == 64
			&& described.path("openlineage").path("maxEvents").asInt() == 500, "published OpenLineage bounds");
		// the reasoning of the choice: with the default bodies a string over Jackson's bound cannot arrive
		check(!described.path("mcp").path("stringBoundReachable").asBoolean(true) && !described.path("openlineage").path("stringBoundReachable").asBoolean(true),
			"with the default body bounds a 20-million-character string cannot be sent");
		System.setProperty(OpenLineageLimits.PROP_BODY, "50000000");
		try
		{
			check(JsonReadBounds.describe().path("openlineage").path("stringBoundReachable").asBoolean(false), "an operator who raises the body bound over 20 MB is told that Jackson's bound can speak first");
		}
		finally
		{
			System.clearProperty(OpenLineageLimits.PROP_BODY);
		}
		check(pArgs.length == 1, "CatalogStatus.java is the argument");
		final String status = new String(Files.readAllBytes(new File(pArgs[0] + "/com/on/ebx/catalog/ebx/CatalogStatus.java").toPath()), StandardCharsets.UTF_8);
		check(status.contains("\"jsonReadLimits\"") && status.contains("JsonReadBounds.describe()"), "GET /status carries jsonReadLimits");
		System.out.println("PASS: JSON read bounds (Jackson defaults kept and published, module bounds published, no mapper loosened, /status carries them)");
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
