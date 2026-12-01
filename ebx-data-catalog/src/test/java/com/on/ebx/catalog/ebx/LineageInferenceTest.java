package com.on.ebx.catalog.ebx;

/** 2026-11-26: inferred lineage name matching and type families; identifier and literal quoting of the policy scripts. */
public final class LineageInferenceTest
{
	public static void main(final String[] pArgs)
	{
		eq("legalentityidentifier", LineageInference.normalize("Identification/LegalEntityIdentifier"), "path and case");
		eq("legalentityidentifier", LineageInference.normalize("LEGAL_ENTITY_IDENTIFIER"), "underscores");
		eq("societe", LineageInference.normalize("addresses[].Société"), "accents and nesting");
		ok(LineageInference.compatible("VARCHAR(20)", "STRING"), "text and text");
		ok(!LineageInference.compatible("DATE", "STRING"), "date and text");
		ok(LineageInference.compatible(null, "INTEGER"), "unknown type matches");
		ok(LineageInference.GENERIC.contains("name") && LineageInference.GENERIC.contains("id"), "generic names are not matched alone");
		ok(LineageInference.GENERIC.contains("street") && LineageInference.GENERIC.contains("city") && LineageInference.GENERIC.contains("parent"), "address parts are not matched alone");
		eq("\"PUBLIC\".\"COMPANIES\"", PolicyAsCode.snowflakeName("PUBLIC.COMPANIES"), "Snowflake name");
		eq("`mdm`.`companies`", PolicyAsCode.databricksName("mdm.companies"), "Databricks name");
		eq("\"a\"\"b\"", PolicyAsCode.quote("a\"b", '"'), "quote doubled");
		eq("'O''Brien'", PolicyAsCode.literal("O'Brien"), "literal escaped");
		ok(PolicyAsCode.masked("RESTRICTED") && !PolicyAsCode.masked("INTERNAL"), "masked levels");
		// 2026-12-01: keys go into the request filters quoted
		eq("'SRC:Bob''s export'", LineageInference.quote("SRC:Bob's export"), "an apostrophe in a key is doubled");
		eq("''", LineageInference.quote(null), "no key");
		// names that can be matched, and the index of them (one read of the Column table, kept while the table does not change)
		ok(LineageInference.matchable("legalentityidentifier") && !LineageInference.matchable("id") && !LineageInference.matchable("lei") && !LineageInference.matchable("city")
			&& !LineageInference.matchable(null), "long enough and not generic");
		final java.util.Date stamp = new java.util.Date(1000L);
		final LineageInference.NameIndex index = new LineageInference.NameIndex("BDataCatalog/DataCatalog", stamp, 5000L);
		index.add("A:T1.LEGAL_ENTITY_ID", "A:T1", "LEGAL_ENTITY_ID", "VARCHAR");
		index.add("B:T2.legalEntityId", "B:T2", "Identification/legalEntityId", "STRING");
		index.add("B:T2.other", "B:T2", "legal entity id", "STRING");
		index.add("C:T3.id", "C:T3", "id", "INT");
		index.add("C:T3.city", "C:T3", "City", "STRING");
		index.add(null, "C:T3", "legalEntityId", "STRING");
		ok(index.byName.size() == 1 && index.byName.get("legalentityid").size() == 3, "indexed by normalised name, generic and short names left out: " + index.byName.keySet());
		ok(index.others("legalentityid", "B:T2").size() == 1 && "A:T1.LEGAL_ENTITY_ID".equals(index.others("legalentityid", "B:T2").get(0).key), "the columns of the other assets");
		ok(index.others("legalentityid", "Z").size() == 3 && index.others("nothing", "Z").isEmpty(), "every asset but the one asked for");
		ok(index.byName.get("legalentityid").get(1).asset == index.byName.get("legalentityid").get(2).asset, "an asset key is kept once");
		ok(index.valid("BDataCatalog/DataCatalog", new java.util.Date(1000L), 6000L), "reused while the Column table has not changed");
		ok(!index.valid("BDataCatalog/DataCatalog", new java.util.Date(2000L), 6000L), "rebuilt when the table changed");
		ok(!index.valid("BOther/DataCatalog", stamp, 6000L), "rebuilt for another dataset");
		ok(!index.valid("BDataCatalog/DataCatalog", stamp, 5000L + LineageInference.NAMES_MAX_AGE_MS), "rebuilt after ten minutes");
		// a name is evidence when few assets share it, or when one of them already exchanges data with this asset
		final java.util.Set<String> few = new java.util.HashSet<String>(java.util.Arrays.asList("A", "B", "C")), many = new java.util.HashSet<String>(java.util.Arrays.asList("A", "B", "C", "D"));
		ok(LineageInference.distinctive(few, java.util.Collections.<String> emptySet()) && !LineageInference.distinctive(many, java.util.Collections.<String> emptySet())
			&& LineageInference.distinctive(many, java.util.Collections.singleton("D")), "few assets, or a known partner");
		ok(LineageInference.assetsOf(index.byName.get("legalentityid")).size() == 2, "the assets of a list of columns");
		System.out.println("PASS: LineageInferenceTest (name normalisation, type families, generic names, the index of names, quoted keys, SQL identifiers and literals)");
	}

	private static void eq(final String a, final String b, final String what)
	{
		if (!a.equals(b))
		{
			throw new AssertionError(what + ": expected " + a + ", got " + b);
		}
	}

	private static void ok(final boolean c, final String what)
	{
		if (!c)
		{
			throw new AssertionError(what);
		}
	}
}
