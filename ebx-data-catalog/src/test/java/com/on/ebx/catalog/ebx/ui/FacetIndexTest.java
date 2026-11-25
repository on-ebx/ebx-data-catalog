package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Audit D-05 at volume: the server side of a faceted page whose result is larger than the page. Counts cover the whole
 * result (faceted: a value counts the rows passing every OTHER facet), the order is the page script's, paging is by offset,
 * and the answer the page reads is well-formed JSON.
 */
public final class FacetIndexTest
{
	public static void main(final String[] args)
	{
		final List<FacetIndex.Row> rows = new ArrayList<FacetIndex.Row>();
		// 10,000 rows: source S0..S4 (row i -> S(i%5)), kind TABLE for even rows else VIEW, flags "drift" every third row, "lowTrust" every seventh
		for (int i = 0; i < 10000; i++)
		{
			final StringBuilder flags = new StringBuilder();
			if (i % 3 == 0) flags.append(" drift");
			if (i % 7 == 0) flags.append(" lowTrust");
			rows.add(new FacetIndex.Row("k" + i, "S" + (i % 5), String.format("name%05d", Integer.valueOf(i)), new String[][] { { "S" + (i % 5) }, { i % 2 == 0 ? "TABLE" : "VIEW" }, FacetIndex.words(flags.toString()) },
				new long[] { i % 100, i }));
		}
		final FacetIndex index = new FacetIndex(Arrays.asList("source", "kind", "flags"), Arrays.asList("trust", "recent"), rows);
		check(index.size() == 10000, "every row indexed");

		// no selection: counts over all 10,000 rows, not a window
		FacetIndex.Result all = index.query(null, null, null, FacetIndex.NAME, 0);
		check(all.rows.size() == 10000, "no filter: every row");
		check(all.counts.get("source").get("S0").intValue() == 2000 && all.counts.get("kind").get("TABLE").intValue() == 5000, "counts cover the whole table: " + all.counts);
		check(all.counts.get("flags").get("drift").intValue() == 3334 && all.counts.get("flags").get("lowTrust").intValue() == 1429, "multi-valued facet counted per value");
		check(all.groups.get("S3").intValue() == 2000, "group counts");
		check(all.rows.get(0).key.equals("k0") && all.rows.get(9999).key.equals("k9999"), "name order A to Z by default");

		// one facet: its own values are counted without it (OR inside a facet), the other facets with it
		final Map<String, Set<String>> sel = new LinkedHashMap<String, Set<String>>();
		sel.put("source", new HashSet<String>(Arrays.asList("S0", "S1")));
		FacetIndex.Result r = index.query(sel, null, null, FacetIndex.NAME, 0);
		check(r.rows.size() == 4000, "S0 or S1: 4,000 rows");
		check(r.counts.get("source").get("S2").intValue() == 2000, "a facet's own counts ignore its own selection: " + r.counts.get("source"));
		check(r.counts.get("kind").get("TABLE").intValue() == 2000, "the other facets count within the selection: " + r.counts.get("kind"));
		// two facets: AND between them
		sel.put("kind", new HashSet<String>(Collections.singleton("VIEW")));
		r = index.query(sel, null, null, FacetIndex.NAME, 0);
		check(r.rows.size() == 2000, "(S0 or S1) and VIEW: 2,000 rows, got " + r.rows.size());
		check(r.counts.get("source").get("S3").intValue() == 1000 && r.counts.get("kind").get("TABLE").intValue() == 2000, "faceted counts with two active facets: " + r.counts);
		check(r.groups.size() == 2 && r.groups.get("S1").intValue() == 1000 && r.groups.get("S0").intValue() == 1000 && !r.groups.containsKey("S2"), "groups of the result only: " + r.groups);

		// favorites: a facet given at query time
		final Set<String> favorites = new HashSet<String>(Arrays.asList("k1", "k2", "k3"));
		final Map<String, Set<String>> fav = new LinkedHashMap<String, Set<String>>();
		fav.put(FacetIndex.FAV, new HashSet<String>(Collections.singleton("1")));
		r = index.query(fav, null, favorites, FacetIndex.NAME, 0);
		check(r.rows.size() == 3 && all.counts.get(FacetIndex.FAV).isEmpty() && index.query(null, null, favorites, FacetIndex.NAME, 0).counts.get(FacetIndex.FAV).get("1").intValue() == 3, "favorite facet");

		// the server search narrows to a set of keys
		r = index.query(null, new LinkedHashSet<String>(Arrays.asList("k10", "k11", "k12", "nope")), null, FacetIndex.NAME, 0);
		check(r.rows.size() == 3 && r.counts.get("source").get("S0").intValue() == 1, "search keys restrict rows and counts");

		// numeric sorts: highest first by default, then by name; explicit direction
		r = index.query(null, null, null, "trust", 0);
		check(r.rows.get(0).numbers[0] == 99 && r.rows.get(0).key.equals("k99"), "trust highest first, ties by name: " + r.rows.get(0).key);
		r = index.query(null, null, null, "trust", 1);
		check(r.rows.get(0).numbers[0] == 0 && r.rows.get(0).key.equals("k0"), "trust ascending");
		r = index.query(null, null, null, FacetIndex.NAME, -1);
		check(r.rows.get(0).key.equals("k9999"), "names Z to A");
		r = index.query(null, null, null, "unknown", 0);
		check(r.rows.get(0).key.equals("k0"), "an unknown sort is the name");

		// paging by offset
		all = index.query(null, null, null, FacetIndex.NAME, 0);
		check(all.page(0, 300).size() == 300 && all.page(300, 300).get(0).key.equals("k300") && all.page(9900, 300).size() == 100 && all.page(20000, 300).isEmpty() && all.page(-5, 2).get(0).key.equals("k0"), "pages");

		// the selection posted by the page: URI-encoded, unknown filters dropped
		final Map<String, Set<String>> parsed = index.parse("source=S0|S%7C1;kind=VIEW;evil=x;fav=1;flags=");
		check(parsed.keySet().equals(new LinkedHashSet<String>(Arrays.asList("source", "kind", "fav"))) && parsed.get("source").contains("S|1") && parsed.get("source").contains("S0"), "parse: " + parsed);
		check(index.parse(null).isEmpty() && index.parse("%E0%A4%A=x").isEmpty() && index.parse("source=a+b").get("source").contains("a+b"), "parse is tolerant");

		// distinct values, most frequent first
		check(new ArrayList<String>(index.values("kind").keySet()).equals(Arrays.asList("TABLE", "VIEW")) && index.values("nope").isEmpty(), "values");

		// the JSON the page reads
		final String head = FacetedPage.answerHead(index.query(sel, null, null, FacetIndex.NAME, 0), 0, 300);
		check(head.startsWith("{\"total\":2000,\"offset\":0,\"count\":300,\"counts\":{") && head.endsWith("}\n") && head.indexOf('\n') == head.length() - 1, "answer head: " + head);
		check(FacetIndex.json("a\"b<c>\\d\n").equals("\"a\\\"b\\u003cc\\u003e\\\\d\\u000a\""), "json escapes: " + FacetIndex.json("a\"b<c>\\d\n"));
		check(FacetedPage.answerError("x\"y").equals("{\"error\":\"x\\\"y\"}\n"), "error answer");
		final Map<String, Set<String>> init = new LinkedHashMap<String, Set<String>>();
		init.put("source", new LinkedHashSet<String>(Collections.singleton("S'0")));
		final String json = FacetedPage.serverInit(all, 300, init);
		check(json.startsWith("{\"total\":10000,\"loaded\":300,\"counts\":") && json.endsWith(",\"sel\":{\"source\":[\"S'0\"]}}"), "init: " + json.substring(json.length() - 60));

		// the posted state
		final FacetedPage.Ask ask = new FacetedPage.Ask("  Customer  E-mail ", "source=S0", "trust", "-1", "600", "1");
		check(ask.query.equals("customer e mail") && ask.dir == -1 && ask.offset == 600 && ask.countsOnly, "ask");
		final FacetedPage.Ask bad = new FacetedPage.Ask(null, null, null, "x", "-3", null);
		check(bad.query.isEmpty() && bad.selection.isEmpty() && bad.dir == 0 && bad.offset == 0 && !bad.countsOnly, "ask defaults");

		// speed: 100,000 rows, a query with two facets well under a second
		final List<FacetIndex.Row> big = new ArrayList<FacetIndex.Row>();
		for (int i = 0; i < 100000; i++) big.add(new FacetIndex.Row("k" + i, "S" + (i % 50), "n" + i, new String[][] { { "S" + (i % 50) }, { i % 2 == 0 ? "TABLE" : "VIEW" }, {} }, new long[] { i % 100, i }));
		final FacetIndex large = new FacetIndex(Arrays.asList("source", "kind", "flags"), Arrays.asList("trust", "recent"), big);
		final long start = System.currentTimeMillis();
		final FacetIndex.Result q = large.query(index.parse("source=S1|S2;kind=TABLE"), null, null, "trust", 0);
		final long ms = System.currentTimeMillis() - start;
		check(q.rows.size() == 2000 && ms < 1500, "100,000 rows queried in " + ms + " ms");
		System.out.println("PASS: facet index (whole-result counts, order, paging, parse, JSON; 100k rows in " + ms + " ms)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
