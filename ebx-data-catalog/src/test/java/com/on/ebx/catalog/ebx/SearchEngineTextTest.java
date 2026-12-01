package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/**
 * 2026-12-01: free words, {@code name:} and {@code description:} are given to the full-text index, one {@code osd:search(field,'*run*')}
 * per run of letters and digits. What is pure is checked here.
 */
public final class SearchEngineTextTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		// the runs of a value: what a star can surround
		eq("[finance, monthly, revenue]", CatalogSearch.runs("FINANCE.Monthly_revenue"), "a dot and an underscore cut a run (the index keeps them inside a word: a star covers it)");
		eq("[qualite, des, donnees]", CatalogSearch.runs("Qualit\u00e9 des donn\u00e9es"), "folded like the text they are looked for in");
		eq("[brien]", CatalogSearch.runs("O'Brien"), "an apostrophe cuts, a run of one character is dropped");
		eq("[]", CatalogSearch.runs("c++"), "nothing to give to the index");
		eq("[]", CatalogSearch.runs("a"), "one character narrows nothing");
		eq("[]", CatalogSearch.runs(null), "no value");
		eq("[orders, 2026]", CatalogSearch.runs("orders-2026"), "digits are a run");
		eq("[t1000]", CatalogSearch.runs("T1000"), "letters and digits together");
		eq("[ab]", CatalogSearch.runs("ab AB \u00e0b"), "the same run once");
		ok(CatalogSearch.runs("one two three four five six seven eight").size() == CatalogSearch.MAX_RUNS, "a bounded number of runs: the others are left to the Java check");
		for (final String run : CatalogSearch.runs("it's \"quoted\" (x) * ? \\ a:b"))
		{
			ok(run.matches("[\\p{L}\\p{N}]+"), "a run holds letters and digits only, so it needs no quoting in a filter: " + run);
		}
		// what the index holds as part of one word
		ok(CatalogSearch.indexed("revenue") && CatalogSearch.indexed("t1000") && CatalogSearch.indexed("stra\u00dfe") && CatalogSearch.indexed("\u00f8rsted")
			&& CatalogSearch.indexed("\u03b1\u03b2") && CatalogSearch.indexed("\u0434\u0430"), "Latin, Greek, Cyrillic and digits");
		ok(!CatalogSearch.indexed("\u6771\u4eac") && !CatalogSearch.indexed("ab\u6771") && !CatalogSearch.indexed("\u05d0\u05d1") && !CatalogSearch.indexed(""),
			"another script is left to the Java check (ideographs are indexed one by one)");
		// the filter of one run
		eq("osd:search(./physicalName,'*revenue*') or osd:search(./description,'*revenue*')", CatalogSearch.searchAny(Arrays.asList("./physicalName", "./description"), "revenue"),
			"a star on both sides: inside a word, as the Java check does");
		eq("", CatalogSearch.searchAny(Collections.<String> emptyList(), "revenue"), "no field the reader may see");
		// the switches
		ok(CatalogSearch.engineText(), "on by default");
		System.setProperty(CatalogSearch.PROP_ENGINE_TEXT, "false");
		ok(!CatalogSearch.engineText(), "an operator can leave the text to the Java check");
		System.clearProperty(CatalogSearch.PROP_ENGINE_TEXT);
		ok(CatalogSearch.MAX_COLUMN_ASSETS >= 1000, "the assets read by key after the request");

		final File main = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main");
		final String source = new String(Files.readAllBytes(new File(main, "java/com/on/ebx/catalog/ebx/CatalogSearch.java").toPath()), StandardCharsets.UTF_8);
		final String search = between(source, "private static Result search(", "/** One asset the reader may see");
		ok(search.contains("index.laterByColumn ? new HashSet<String>(index.columnsByAsset.keySet()) : null") && search.contains("later.remove(a.getOccurrencePrimaryKey().format())")
			&& search.contains("new TreeSet<String>(later)") && search.contains("CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, key)"),
			"the assets a word can only reach through a column are read by key after the request, once each, in key order");
		ok(count(search, "CatalogSearch.consider(") == 2, "both readings go through the same check");
		final String consider = between(source, "private static void consider(", "/** The codes a clause compares exactly");
		ok(consider.contains("getAdaptationAccessPermission(pAsset).isHidden()") && consider.contains("CatalogSearch.matches(pAsset, pClauses, pIndex)"),
			"the permission of the reader and the Java check stay the final word on every asset");
		final String text = between(source, "String textFilter(final Clause pClause)", "The filter of a clause on a reference");
		ok(text.contains("if (!CatalogSearch.indexed(run))") && text.contains("if (this.usable(CatalogPaths.ASSET, p))") && text.contains("if (keys == null)"),
			"no filter for a script the index cuts differently or a reference table too large; only fields the reader may see are named");
		ok(!text.contains("pClause.value.replace(") && !text.contains("+ pClause.value"), "the value itself never enters the filter: its runs do");
		final String filters = between(source, "List<String> assetFilters(final List<Clause> pClauses)", "String textFilter(final Clause pClause)");
		ok(filters.contains("this.columnsByAsset.size() <= CatalogSearch.MAX_COLUMN_ASSETS") && filters.contains("this.laterByColumn = freeText && !this.columnsByAsset.isEmpty()"),
			"a free word is given to the index only when the assets to read by key are few");
		ok(filters.contains("TrustScoreStore.ASSET_STORED.format() + (order ? c.op : \"=\") + number") && filters.contains("this.usable(CatalogPaths.ASSET, CatalogPaths.Asset.TRUST_SCORE)"),
			"trust is compared on its stored field, when the reader may see the score");
		ok(filters.contains("if (c.value == null || c.not)"), "a negated word is left to the Java check");
		System.out.println("PASS: SearchEngineTextTest (runs of letters and digits, scripts, one osd:search per field, assets reached through a column read by key)");
	}

	private static String between(final String pText, final String pFrom, final String pTo)
	{
		final int from = pText.indexOf(pFrom), to = pText.indexOf(pTo, Math.max(0, from));
		if (from < 0 || to < 0)
		{
			throw new AssertionError("not found: " + pFrom + " ... " + pTo);
		}
		return pText.substring(from, to);
	}

	private static int count(final String pText, final String pWhat)
	{
		int n = 0;
		for (int at = pText.indexOf(pWhat); at >= 0; at = pText.indexOf(pWhat, at + 1))
		{
			n++;
		}
		return n;
	}

	private static void eq(final String pExpected, final Object pActual, final String pWhat)
	{
		if (!pExpected.equals(String.valueOf(pActual)))
		{
			throw new AssertionError(pWhat + ": expected " + pExpected + ", got " + pActual);
		}
	}

	private static void ok(final boolean pCondition, final String pWhat)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhat);
		}
	}
}
