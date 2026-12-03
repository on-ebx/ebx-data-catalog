package com.on.ebx.catalog.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The text side of the promotion contract (ebx-connectors' docs/PROMOTION.md): the envelope, the answers, the canonical form and
 * its SHA-256, the business keys of several fields, the action a check announces, and the dataspace mapping of asset keys.
 */
public final class PromotionJsonTest
{
	private PromotionJsonTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		PromotionJsonTest.envelope();
		PromotionJsonTest.canonicalAndHash();
		PromotionJsonTest.keys();
		PromotionJsonTest.actions();
		PromotionJsonTest.dataspaces();
		PromotionJsonTest.namedDataspaces();
		System.out.println("PASS: promotion text side (envelope, answers, canonical JSON and SHA-256, keys, actions, dataspace mapping, dataspaces named)");
	}

	private static void envelope() throws Exception
	{
		final PromotionJson.Request r = PromotionJson.request("{\"method\":\" inventory \"}");
		check("inventory".equals(r.method) && r.params.size() == 0, "method trimmed, params default to an empty object");
		check(PromotionJson.request("{\"method\":\"export\",\"params\":{\"items\":[]}}").params.path("items").isArray(), "params read");
		for (final String bad : new String[] { null, "", "  ", "not json", "[1]", "{}", "{\"method\":\"\"}", "{\"method\":3}", "{\"method\":\"x\",\"params\":[]}" })
		{
			try
			{
				PromotionJson.request(bad);
				throw new AssertionError("refused: " + bad);
			}
			catch (final PromotionJson.Failure ex)
			{
				check(PromotionJson.INVALID_REQUEST.equals(ex.type()) && ex.getMessage() != null && !ex.getMessage().isEmpty(), "INVALID_REQUEST for " + bad);
			}
		}
		System.setProperty(PromotionJson.PROP_MAX_REQUEST, "20");
		try
		{
			PromotionJson.request("{\"method\":\"inventory\",\"params\":{}}");
			throw new AssertionError("a request over the bound is refused");
		}
		catch (final PromotionJson.Failure ex)
		{
			check(ex.getMessage().contains(PromotionJson.PROP_MAX_REQUEST), "the refusal names the property: " + ex.getMessage());
		}
		finally
		{
			System.clearProperty(PromotionJson.PROP_MAX_REQUEST);
		}
		final ObjectNode error = PromotionJson.error(PromotionJson.FORBIDDEN, "no right");
		check("FORBIDDEN".equals(error.path("error").path("type").asText()) && "no right".equals(error.path("error").path("message").asText()) && error.size() == 1,
			"error shape: " + error);
		final ObjectNode result = PromotionJson.result(PromotionJson.MAPPER.createObjectNode().put("a", 1));
		check(result.size() == 1 && result.path("result").path("a").asInt() == 1, "result shape: " + result);
		check(PromotionJson.write(result).equals("{\"result\":{\"a\":1}}"), "written as JSON text");
	}

	private static void canonicalAndHash() throws Exception
	{
		final JsonNode a = PromotionJson.MAPPER.readTree("{\"b\":\"x\",\"a\":[\"2\",\"1\"],\"c\":{\"z\":null,\"y\":\"q\\\"t\\n\"}}");
		final JsonNode b = PromotionJson.MAPPER.readTree("{\"c\":{\"y\":\"q\\\"t\\n\",\"z\":null},\"a\":[\"2\",\"1\"],\"b\":\"x\"}");
		check(PromotionJson.canonical(a).equals("{\"a\":[\"2\",\"1\"],\"b\":\"x\",\"c\":{\"y\":\"q\\\"t\\n\",\"z\":null}}"), "sorted keys, arrays in order: "
			+ PromotionJson.canonical(a));
		check(PromotionJson.hash(a).equals(PromotionJson.hash(b)), "same data in another key order: same hash");
		check(!PromotionJson.hash(a).equals(PromotionJson.hash(PromotionJson.MAPPER.readTree("{\"a\":[\"1\",\"2\"],\"b\":\"x\",\"c\":{\"y\":\"q\\\"t\\n\",\"z\":null}}"))),
			"the order of a list counts");
		// SHA-256 of the text {} (known value)
		check("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a".equals(PromotionJson.hash(PromotionJson.MAPPER.createObjectNode())), "SHA-256 hex of {}");
		check(PromotionJson.hash(a).matches("[0-9a-f]{64}"), "64 lower-case hex characters");
		check(PromotionJson.canonical(PromotionJson.MAPPER.readTree("{\"é\":\"\\u0001\"}")).equals("{\"é\":\"\\u0001\"}"), "control characters escaped, others kept");
	}

	private static void keys()
	{
		check("CODE".equals(PromotionJson.key(Collections.singletonList("CODE"))), "a single field is its value as it is");
		check("A|B".equals(PromotionJson.key(Arrays.asList("A", "B"))), "two fields joined by |");
		check("A\\|B|C".equals(PromotionJson.key(Arrays.asList("A|B", "C"))) && !PromotionJson.key(Arrays.asList("A|B", "C")).equals(PromotionJson.key(Arrays.asList("A", "B|C"))),
			"a | inside a value is escaped: two rows never share a key by the way it is written");
		check("x||".equals(PromotionJson.key(Arrays.asList("x", null, ""))), "empty parts stay empty");
		check("a\\\\|b".equals(PromotionJson.key(Arrays.asList("a\\", "b"))), "a backslash is escaped too");
	}

	private static void actions()
	{
		check("created".equals(PromotionModel.action(false, false, true)) && "created".equals(PromotionModel.action(false, true, false)), "missing: created");
		check("unchanged".equals(PromotionModel.action(true, true, true)) && "unchanged".equals(PromotionModel.action(true, true, false)), "same hash: unchanged");
		check("kept".equals(PromotionModel.action(true, false, true)), "different, keepExisting: kept");
		check("updated".equals(PromotionModel.action(true, false, false)), "different: updated");
	}

	private static void dataspaces()
	{
		final Map<String, String> map = new HashMap<String, String>();
		map.put("Companies", "CompaniesProd");
		map.put("Same", "");
		check("EBX_TEST:CompaniesProd/Companies/root/Companies".equals(PromotionModel.mapDataspace("EBX_TEST:Companies/Companies/root/Companies", map)), "asset key mapped");
		check("EBX_TEST:CompaniesProd/Companies/root/Companies.name".equals(PromotionModel.mapDataspace("EBX_TEST:Companies/Companies/root/Companies.name", map)), "column key mapped");
		check("EBX_TEST:Same/D/root/T".equals(PromotionModel.mapDataspace("EBX_TEST:Same/D/root/T", map)), "an empty target leaves the key");
		check("DEMO_H2:SALES.CUSTOMER".equals(PromotionModel.mapDataspace("DEMO_H2:SALES.CUSTOMER", map)), "a key without a dataspace is left");
		check("EBX_TEST:Other/D/root/T".equals(PromotionModel.mapDataspace("EBX_TEST:Other/D/root/T", map)), "a dataspace not mapped is left");
		check(PromotionModel.mapDataspace(null, map) == null && "x".equals(PromotionModel.mapDataspace("x", null)), "null-safe");
		check("Companies".equals(PromotionModel.dataspaceOf("EBX_TEST:Companies/Companies/root/Companies")) && PromotionModel.dataspaceOf("DEMO_H2:SALES.T") == null
			&& PromotionModel.dataspaceOf(null) == null, "the dataspace a key names");
	}

	/** The dataspaces a section names, as written in the file, each with whether it exists on the target. */
	private static void namedDataspaces() throws Exception
	{
		final JsonNode items = PromotionJson.MAPPER.readTree("["
			+ "{\"kind\":\"dqRule\",\"data\":{\"column\":\"EBX_TEST:Companies/Companies/root/Companies.name\","
			+ "\"secondaryColumn\":\"EBX_TEST:Geographies/Geographies/root/Country.Alpha2Code\"}},"
			+ "{\"kind\":\"dataProduct\",\"data\":{\"assets\":[\"EBX_TEST:Zeta/D/root/T\",\"DEMO_H2:SALES.T\",\"EBX_TEST:Companies/Companies/root/Companies\"]}},"
			+ "{\"kind\":\"outputPort\",\"data\":{\"dataProduct\":\"P\",\"fields\":[{\"sourceColumn\":\"EBX_TEST:Alpha/D/root/T.c\"},{\"glossaryTerm\":\"Zz/not/a/key\"}]}},"
			+ "{\"kind\":\"glossaryTerm\",\"data\":{\"code\":\"X:Item/ref\",\"domain\":\"Y:Item/ref\"}},"
			+ "{\"kind\":\"noSuchKind\",\"data\":{\"assets\":[\"EBX_TEST:Ghost/D/root/T\"]}},"
			+ "{\"kind\":\"dqScorecard\"}]");
		final java.util.function.Predicate<String> exists = new java.util.function.Predicate<String>()
		{
			@Override
			public boolean test(final String pName)
			{
				return "Companies".equals(pName) || "Geographies".equals(pName);
			}
		};
		final JsonNode named = PromotionJson.dataspaces(items, exists);
		check(named.isArray() && named.size() == 4, "four dataspaces, distinct: " + named);
		final String[] names = { "Alpha", "Companies", "Geographies", "Zeta" };
		final boolean[] there = { false, true, true, false };
		for (int i = 0; i < names.length; i++)
		{
			check(names[i].equals(named.get(i).path("name").asText(null)), "sorted, as written in the file: " + named);
			check(named.get(i).path("exists").isBoolean() && named.get(i).path("exists").asBoolean() == there[i], "exists read on the target: " + named);
		}
		// options.dataspaces would change Companies into CompaniesProd: the list still names Companies, the name the file uses
		final Map<String, String> map = new HashMap<String, String>();
		map.put("Companies", "CompaniesProd");
		check("EBX_TEST:CompaniesProd/Companies/root/Companies".equals(PromotionModel.mapDataspace("EBX_TEST:Companies/Companies/root/Companies", map))
			&& "Companies".equals(named.get(1).path("name").asText()), "a name the options change is listed under its file name");
		// nothing named: no EBX key, an unknown kind, a key of another source, no items at all
		check(PromotionJson.dataspaces(PromotionJson.MAPPER.readTree("[{\"kind\":\"dataProduct\",\"data\":{\"assets\":[\"DEMO_H2:SALES.T\"]}},"
			+ "{\"kind\":\"tag\",\"data\":{\"code\":\"PII\"}}]"), exists).size() == 0, "empty when the section names no dataspace");
		check(PromotionJson.dataspaces(null, exists).size() == 0 && PromotionJson.dataspaces(PromotionJson.MAPPER.createArrayNode(), null).size() == 0,
			"empty for no items");
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
