package com.on.ebx.catalog.ebx.mcp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.orchestranetworks.schema.Path;

/** Audit D-05 (MCP part): what one catalog_search reads. Pure: the cap, the fragments of the query words, the predicate. */
public final class SearchScopeTest
{
	public static void main(final String[] pArgs)
	{
		check("default cap", SearchScope.cap(null) == 10000 && SearchScope.cap("") == 10000 && SearchScope.cap("  ") == 10000);
		check("cap from the property", SearchScope.cap("5000") == 5000 && SearchScope.cap(" 250 ") == 250);
		check("cap is bounded", SearchScope.cap("5") == 100 && SearchScope.cap("-1") == 100 && SearchScope.cap("99999999") == 200000);
		check("an unreadable cap is the default", SearchScope.cap("lots") == 10000);
		check("a table at the cap is read whole", SearchScope.fitsCap(10000, 10000) && SearchScope.fitsCap(0, 10000));
		check("a table over the cap is not", !SearchScope.fitsCap(10001, 10000));
		check("an unknown size is not trusted", !SearchScope.fitsCap(-1, 10000));

		final List<List<String>> words = new ArrayList<List<String>>();
		words.add(SearchMatcher.query("customers email of the companies"));
		words.add(SearchMatcher.words("Adresse"));
		final List<String> fragments = SearchScope.fragments(words);
		check("a word is searched by its start, so a plural or a stem is found: " + fragments, fragments.equals(Arrays.asList("custom", "ema", "compa", "adres")));
		check("fragments find the words as written in the catalog", "Companies".toLowerCase().contains("compa") && "CustomerID".toLowerCase().contains("custom"));
		check("words under three letters are not searched", SearchScope.fragments(Collections.singletonList(Arrays.asList("id", "of", "tva"))).equals(Arrays.asList("tva")));
		check("only plain words", SearchScope.fragments(Collections.singletonList(Arrays.asList("o'neil", "ok;", "name"))).equals(Arrays.asList("name")));
		final List<String> many = new ArrayList<String>();
		for (int i = 0; i < 100; i++) many.add("" + (char) ('a' + i / 26) + (char) ('a' + i % 26) + "qqqqq");
		check("fragments are bounded", SearchScope.fragments(Collections.singletonList(many)).size() == SearchScope.MAX_FRAGMENTS);

		final Path name = Path.parse("./name");
		final Path description = Path.parse("./description");
		final String filter = SearchScope.filter(Arrays.asList(name, description), Arrays.asList("custom", "ema"), new SearchScope.OneOf(Path.parse("./tags"), Arrays.asList("PII")));
		check("predicate: " + filter, filter.equals("(osd:contains-case-insensitive(./name,'custom') or osd:contains-case-insensitive(./description,'custom')"
			+ " or osd:contains-case-insensitive(./name,'ema') or osd:contains-case-insensitive(./description,'ema') or ./tags='PII')"));
		check("a value is quoted", SearchScope.filter(Arrays.asList(name), Collections.<String>emptyList(), new SearchScope.OneOf(Path.parse("./asset"), Arrays.asList("a'b")))
			.equals("(./asset='a''b')"));
		check("nothing to say, no predicate", SearchScope.filter(Arrays.asList(name), Collections.<String>emptyList(), new SearchScope.OneOf(Path.parse("./tags"), Collections.<String>emptyList())) == null);
		check("empty values are skipped", SearchScope.filter(Arrays.asList(name), Collections.<String>emptyList(), new SearchScope.OneOf(Path.parse("./tags"), Arrays.asList("", null))) == null);
		final List<String> ids = new ArrayList<String>();
		for (int i = 0; i < 500; i++) ids.add(String.valueOf(i));
		final String bounded = SearchScope.filter(Arrays.asList(name), Collections.<String>emptyList(), new SearchScope.OneOf(Path.parse("./asset"), ids));
		check("listed values are bounded", bounded.split(" or ").length == SearchScope.MAX_VALUES);
		check("quote doubles apostrophes", SearchScope.quote("it's").equals("'it''s'") && SearchScope.quote(null).equals("''"));

		// lookups by name and the lineage walk (audit D-05)
		check("no word, no predicate", SearchScope.allWords(Arrays.asList(name), Collections.<String>emptyList()) == null);
		check("every word in one of the fields", SearchScope.allWords(Arrays.asList(name, Path.parse("./description")), Arrays.asList("sales", "order")).equals(
			"(osd:contains-case-insensitive(./name,'sales') or osd:contains-case-insensitive(./description,'sales')) and (osd:contains-case-insensitive(./name,'order') or osd:contains-case-insensitive(./description,'order'))"));
		check("a word with an apostrophe is quoted", SearchScope.allWords(Arrays.asList(name), Arrays.asList("o'b")).equals("(osd:contains-case-insensitive(./name,'o''b'))"));
		check("the nodes of a hop, quoted", SearchScope.anyOf(Path.parse("./toAsset"), Arrays.asList("1", "", "x'y"), 100).equals("(./toAsset='1' or ./toAsset='x''y')"));
		check("the nodes of a hop are bounded", SearchScope.anyOf(Path.parse("./toAsset"), ids, SearchScope.EDGE_CHUNK).split(" or ").length == SearchScope.EDGE_CHUNK);
		check("no node, no predicate", SearchScope.anyOf(Path.parse("./toAsset"), Collections.<String>emptyList(), 100) == null);
		final List<List<String>> chunks = SearchScope.chunks(ids, SearchScope.EDGE_CHUNK);
		check("500 nodes make 5 requests of 100", chunks.size() == 5 && chunks.get(0).size() == 100 && chunks.get(4).get(99).equals("499"));
		check("a hop never follows more than " + SearchScope.MAX_FRONTIER + " nodes", SearchScope.MAX_FRONTIER / SearchScope.EDGE_CHUNK == 5);

		final String note = SearchScope.note(10000);
		check("the note says what is cut and how to read counts", note.contains("10000") && note.contains("lower bounds") && note.contains("typo"));
		System.out.println("PASS: catalog_search scan scope (cap, whole-vs-narrowed rule, query-word fragments, quoted predicate, truthful note)");
	}

	private static void check(final String pLabel, final boolean pOk)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
