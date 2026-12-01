package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 2026-11-29 dq9: search query language, term recommendations, value patterns. */
public final class SearchAndPatternsTest
{
	public static void main(final String[] pArgs)
	{
		final List<String> warnings = new ArrayList<String>();
		final List<CatalogSearch.Clause> c = CatalogSearch.parse("customer \"legal entity\" kind:table -tag:PII trust>=70 updated>2026-11-01 attr.region=EU type:view foo:bar", warnings);
		eq("[customer, \"legal entity\", kind:table, -tag:PII, trust>=70, updated>2026-11-01, attr.region=EU, kind:view, foo:bar]", c.toString(), "clauses parsed");
		ok(c.get(3).not && "tag".equals(c.get(3).field), "a leading minus is NOT");
		ok(c.get(1).phrase && c.get(1).field == null, "a quoted phrase is free text");
		ok(c.get(8).field == null && warnings.size() == 1 && warnings.get(0).contains("foo"), "an unknown field is searched as words, with a warning");
		ok(CatalogSearch.compare(85, ">=", "70") && !CatalogSearch.compare(65, ">=", "70") && CatalogSearch.compare(70, ":", "70"), "numbers compare");
		ok(CatalogSearch.compareDate(new java.util.GregorianCalendar(2026, 10, 5).getTime(), ">", "2026-11-01"), "dates compare by day");
		eq("societe", CatalogSearch.fold("  Société "), "accents and case folded");

		// 2026-12-01, operators: != is the negation of the clause on every field (it was read as ':' on the fields that are not numbers)
		final List<String> w = new ArrayList<String>();
		eq("[-kind:table, -sensitivity:public, -domain:Finance, -tag:PII, -name:\"old copy\", -certified:yes, -dq:bad, -term:Company, -attr.region=EU]",
			CatalogSearch.parse("kind!=table sensitivity!=public domain!=Finance tag!=PII name!=\"old copy\" certified!=yes dq!=bad term!=Company attr.region!=EU", w).toString(),
			"!= negates the clause");
		ok(w.isEmpty(), "!= needs no warning: " + w);
		eq("[kind:table, -trust=70, -rows=0, -updated=2026-11-01]", CatalogSearch.parse("-kind!=table trust!=70 rows!=0 updated!=2026-11-01", w).toString(),
			"a double negation is the clause; on a number or a date != is 'not equal', also for an asset without a value");
		// > and < compare numbers and dates only: elsewhere they are read as ':' and the answer says so
		final List<String> order = new ArrayList<String>();
		eq("[kind:table, owner:smith, dq:bad, trust>=70, rows<1000, dq>80, updated<=2026-11-30, attr.size>10]",
			CatalogSearch.parse("kind>table owner<=smith dq>bad trust>=70 rows<1000 dq>80 updated<=2026-11-30 attr.size>10", order).toString(), "an operator a field does not have is read as ':'");
		ok(order.size() == 3 && order.get(0).contains("kind>table") && order.get(0).contains("kind:table") && order.get(1).contains("owner<=smith") && order.get(2).contains("dq>bad"),
			"one warning for each of them, naming what was typed and how it was read: " + order);
		final List<String> french = new ArrayList<String>();
		CatalogSearch.parse("kind>table foo:bar a OR b", french, java.util.Locale.FRENCH);
		ok(french.size() == 3 && french.get(0).contains("ne compare que des nombres et des dates") && french.get(1).contains("inconnu") && french.get(2).contains("OR ne fait pas partie"),
			"the warnings come from the bundles, in the reader's language: " + french);
		// OR is not part of the language: the word is ignored (it was searched as the word "or"), said once
		final List<String> or = new ArrayList<String>();
		eq("[customer, supplier, or, \"OR\", partner]", CatalogSearch.parse("customer OR supplier or \"OR\" OR partner", or).toString(), "OR alone is dropped; the word in lower case or in quotes is a word");
		ok(or.size() == 1 && or.get(0).startsWith("OR is not part of the query language"), "one warning for OR: " + or);
		eq("[a, b]", CatalogSearch.parse("a AND b", or).toString(), "AND is implied");
		// a quality status: "not run" is also "no status yet"
		ok(CatalogSearch.statusIs("NOT_RUN", "not run") && CatalogSearch.statusIs(null, "not_run") && CatalogSearch.statusIs("", "not run"), "never scored is not run");
		ok(CatalogSearch.statusIs("BAD", "bad") && !CatalogSearch.statusIs(null, "bad") && !CatalogSearch.statusIs("GOOD", "not_run"), "the other statuses are compared as stored");
		// certified now: the flag, and an end date that is not past
		final java.util.Date today = new java.util.Date(), yesterday = new java.util.Date(today.getTime() - 86400000L), tomorrow = new java.util.Date(today.getTime() + 86400000L);
		ok(CatalogSearch.certified(Boolean.TRUE, null, today) && CatalogSearch.certified(Boolean.TRUE, tomorrow, today) && !CatalogSearch.certified(Boolean.TRUE, yesterday, today)
			&& !CatalogSearch.certified(null, tomorrow, today) && !CatalogSearch.certified(Boolean.FALSE, null, today), "certified now");
		// a custom attribute: ':' contains, '=' equals, numbers and dates compare
		ok(CatalogSearch.attribute("{\"region\":\"EU-West\"}", "region", ":", "eu") && !CatalogSearch.attribute("{\"region\":\"EU-West\"}", "region", "=", "eu")
			&& CatalogSearch.attribute("{\"Size\":{\"value\":12}}", "size", ">", "10") && !CatalogSearch.attribute(null, "region", ":", "eu")
			&& !CatalogSearch.attribute("not json", "region", ":", "eu"), "custom attributes");

		eq("AAA-9999-aa", CatalogCuration.pattern("FRA-2026-ab"), "pattern of a value");
		final Map<String, Integer> counts = new HashMap<String, Integer>();
		counts.put("FR", 3);
		counts.put("DE", 3);
		counts.put("US", 9);
		eq("US\t9\nDE\t3", CatalogCuration.top(counts, 2), "most frequent first, ties by value");
		eq("40", SearchViews.plain(new java.math.BigDecimal("4E+1")).toString(), "a trust score prints as 40, not 4E+1");
		eq("97.15", SearchViews.plain(97.15).toString(), "two decimals kept");
		final com.fasterxml.jackson.databind.node.ObjectNode n = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
		SearchViews.putNumber(n, "t", new java.math.BigDecimal("40.00"));
		eq("{\"t\":40}", n.toString(), "JSON prints 40");
		// the labels of the codes an answer shows come from the bundles, in the reader's language
		eq("Materialized view", SearchViews.codeLabel(java.util.Locale.ENGLISH, SearchViews.KIND, "MATERIALIZED_VIEW"), "a kind in English");
		eq("Vue mat\u00e9rialis\u00e9e", SearchViews.codeLabel(java.util.Locale.FRENCH, SearchViews.KIND, "MATERIALIZED_VIEW"), "a kind in French");
		eq("Confidentiel", SearchViews.codeLabel(java.util.Locale.FRENCH, SearchViews.SENSITIVITY, "CONFIDENTIAL"), "a classification in French");
		eq("Non ex\u00e9cut\u00e9e", SearchViews.codeLabel(java.util.Locale.FRENCH, SearchViews.DQ_STATUS, "NOT_RUN"), "a quality status in French");
		eq("Could not run", SearchViews.codeLabel(java.util.Locale.ENGLISH, SearchViews.DQ_STATUS, "ERROR"), "a quality status in English");
		for (final String kind : new String[] { "TABLE", "VIEW", "MATERIALIZED_VIEW", "TOPIC", "FILE", "DASHBOARD", "REPORT", "MODEL", "SEMANTIC_MODEL", "DATAFLOW", "API", "OTHER" })
		{
			ok(SearchViews.codeLabel(java.util.Locale.FRENCH, SearchViews.KIND, kind) != null, "every kind of the model has its label: " + kind);
		}
		ok(SearchViews.codeLabel(java.util.Locale.ENGLISH, SearchViews.KIND, "SOMETHING_NEW") == null, "a code the bundles do not know has no label there (the model's label, then the code, are used)");
		// the link of a result: the address the catalog's screens write, with a predicate EBX accepts (./key, not /key)
		eq("./assetKey='SRC:PUBLIC.O''BRIEN'", SearchViews.predicate(new String[] { "/assetKey" }, new Object[] { "SRC:PUBLIC.O'BRIEN" }), "a text key, its apostrophe doubled");
		eq("./id=12", SearchViews.predicate(new String[] { "/id" }, new Object[] { Integer.valueOf(12) }), "a number key is not quoted");
		eq("./id='0012'", SearchViews.predicate(new String[] { "./id" }, new Object[] { "0012" }), "a text key made of digits stays a text");
		eq("./column='c1' and date-equal(./profileDate,'2026-10-06')",
			SearchViews.predicate(new String[] { "/column", "/profileDate" }, new Object[] { "c1", new java.util.GregorianCalendar(2026, 9, 6).getTime() }), "two keys, one a date");
		eq("/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Asset?workspaceDisplay=record%3A.%2FassetKey%3D%27SRC%3AA%20B%27",
			SearchViews.url("/ebx-ui/", "BDataCatalog", "DataCatalog", "/root/Asset", "./assetKey='SRC:A B'"), "the address of a record");
		// a saved search is usable by its owner, and by everybody when shared
		ok(SearchViews.usable("ana", false, "ana") && SearchViews.usable("ana", true, "bob") && !SearchViews.usable("ana", false, "bob") && !SearchViews.usable("ana", false, null)
			&& !SearchViews.usable(null, false, "bob"), "own or shared");
		System.out.println("PASS: SearchAndPatternsTest (search language and its operators, warnings from the bundles, code labels, record links, value patterns; term suggestions are GlossaryMatching)");
	}

	private static void eq(final String a, final String b, final String what)
	{
		if (!a.equals(b))
		{
			throw new AssertionError(what + ": expected " + a + ", got " + b);
		}
	}

	private static void ok(final boolean b, final String what)
	{
		if (!b)
		{
			throw new AssertionError(what);
		}
	}
}
