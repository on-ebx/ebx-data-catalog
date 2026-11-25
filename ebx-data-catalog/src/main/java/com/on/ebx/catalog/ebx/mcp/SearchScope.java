package com.on.ebx.catalog.ebx.mcp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.orchestranetworks.schema.Path;

/**
 * Audit D-05 (MCP part): how much of the catalog one {@code catalog_search} reads. Pure, no EBX type but {@link Path}.
 * <p>
 * A catalog that fits the scan cap is read whole, exactly as before: nothing about the answer changes. A larger one is read
 * through a predicate built from the words of the query (what the engine can narrow on: a fragment of each word in the name,
 * the description, the tags), capped at the same number of rows; the answer then says it is not exhaustive. A match the
 * predicate cannot express (a typo, an accent, a word written as two) is only found through a second, bounded read of the
 * first rows, which runs when the narrowed read found fewer hits than were asked for.
 */
final class SearchScope
{
	private SearchScope()
	{
	}

	/** JVM property: rows of one table that a single search reads (default 10,000). */
	static final String CAP_PROPERTY = "ebx.catalog.mcp.searchScanRows";
	static final int DEFAULT_CAP = 10000;
	static final int MIN_CAP = 100;
	static final int MAX_CAP = 200000;
	/** Fragments in one predicate: the words of the query and of the glossary terms it names stay far below this. */
	static final int MAX_FRAGMENTS = 30;
	/** Foreign keys or codes listed in one predicate. */
	static final int MAX_VALUES = 100;

	/** The cap from the property value: default 10,000, never under 100 nor over 200,000; an unreadable value is the default. Pure. */
	static int cap(final String pProperty)
	{
		try
		{
			final int value = pProperty == null || pProperty.trim().isEmpty() ? SearchScope.DEFAULT_CAP : Integer.parseInt(pProperty.trim());
			return Math.max(SearchScope.MIN_CAP, Math.min(SearchScope.MAX_CAP, value));
		}
		catch (final NumberFormatException ex)
		{
			return SearchScope.DEFAULT_CAP;
		}
	}

	/** True when a table of this size is read whole (the unknown size, -1, is not). */
	static boolean fitsCap(final long pTableSize, final int pCap)
	{
		return pTableSize >= 0 && pTableSize <= pCap;
	}

	/**
	 * What of each word the engine looks for in a text: the word itself up to four letters, else the word without its last two
	 * (customers is stemmed to customer, companies to company, so "compan" is found in "Companies"; a prefix typed by the user
	 * is found in the full word). Words under three letters are not searched. Deduplicated, in order, at most {@link #MAX_FRAGMENTS}.
	 */
	static List<String> fragments(final Collection<List<String>> pWordLists)
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final List<String> words : pWordLists)
		{
			for (final String word : words)
			{
				if (word == null || word.length() < 3 || !word.matches("[a-z0-9]+")) continue;
				out.add(word.length() <= 4 ? word : word.substring(0, word.length() - 2));
				if (out.size() >= SearchScope.MAX_FRAGMENTS) return new ArrayList<String>(out);
			}
		}
		return new ArrayList<String>(out);
	}

	/** A field and the values of which one is enough: {@code ./tags='X'} reads "one of the tags is X" on a multi-valued field. */
	static final class OneOf
	{
		final Path field;
		final Collection<String> values;

		OneOf(final Path pField, final Collection<String> pValues)
		{
			this.field = pField;
			this.values = pValues;
		}
	}

	/**
	 * The predicate that narrows a table to the rows that may match: one of the fragments in one of the text fields, or one of the
	 * listed values in one of the listed fields (the tags, the table of a column, the glossary term of a column). Null when nothing
	 * can be said (the caller then reads the table within the cap, unfiltered). Pure; every value is quoted.
	 */
	static String filter(final List<Path> pTextFields, final List<String> pFragments, final OneOf... pEqualities)
	{
		final List<String> clauses = new ArrayList<String>();
		for (final String fragment : pFragments)
		{
			for (final Path field : pTextFields)
			{
				clauses.add("osd:contains-case-insensitive(" + field.format() + "," + SearchScope.quote(fragment) + ")");
			}
		}
		for (final OneOf equality : pEqualities)
		{
			int n = 0;
			for (final String value : equality.values)
			{
				if (value == null || value.isEmpty()) continue;
				if (n++ >= SearchScope.MAX_VALUES) break;
				clauses.add(equality.field.format() + "=" + SearchScope.quote(value));
			}
		}
		if (clauses.isEmpty()) return null;
		final StringBuilder sb = new StringBuilder("(");
		for (int i = 0; i < clauses.size(); i++)
		{
			sb.append(i == 0 ? "" : " or ").append(clauses.get(i));
		}
		return sb.append(')').toString();
	}

	/**
	 * Every word in at least one of the fields ({@code (a or b) and (a or b)}), matched as a fragment whatever the case. Null without
	 * words or fields. Pure; every value is quoted. Used to narrow a lookup by name (audit D-05, MCP lookups).
	 */
	static String allWords(final List<Path> pFields, final List<String> pWords)
	{
		if (pWords.isEmpty() || pFields.isEmpty()) return null;
		final StringBuilder sb = new StringBuilder();
		for (final String word : pWords)
		{
			if (sb.length() > 0) sb.append(" and ");
			sb.append('(');
			for (int i = 0; i < pFields.size(); i++)
			{
				sb.append(i == 0 ? "" : " or ").append("osd:contains-case-insensitive(").append(pFields.get(i).format()).append(',').append(SearchScope.quote(word)).append(')');
			}
			sb.append(')');
		}
		return sb.toString();
	}

	/** {@code (./f='1' or ./f='2')}: at most {@code pMax} of the values, quoted; null for none. Pure. */
	static String anyOf(final Path pField, final Collection<String> pValues, final int pMax)
	{
		final StringBuilder sb = new StringBuilder();
		int n = 0;
		for (final String value : pValues)
		{
			if (value == null || value.isEmpty()) continue;
			if (n++ >= pMax) break;
			sb.append(sb.length() == 0 ? "(" : " or ").append(pField.format()).append('=').append(SearchScope.quote(value));
		}
		return sb.length() == 0 ? null : sb.append(')').toString();
	}

	/** Values of the lists of {@link #MAX_VALUES}-sized chunks of a collection, order kept; for a request per chunk. Pure. */
	static List<List<String>> chunks(final Collection<String> pValues, final int pSize)
	{
		final List<List<String>> out = new ArrayList<List<String>>();
		List<String> current = null;
		for (final String value : new LinkedHashSet<String>(pValues))
		{
			if (value == null || value.isEmpty()) continue;
			if (current == null || current.size() >= pSize)
			{
				current = new ArrayList<String>();
				out.add(current);
			}
			current.add(value);
		}
		return out;
	}

	/** Edges one hop reads at most, and nodes one hop follows at most: a lineage of a very connected table is cut and the answer says so. */
	static final int MAX_EDGES_PER_HOP = 5000;
	static final int MAX_FRONTIER = 500;
	static final int EDGE_CHUNK = 100;

	/** An XPath string literal: apostrophes doubled, the way the module quotes every value it puts in a predicate. */
	static String quote(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	/** What the answer says when it is not exhaustive. */
	static String note(final int pCap)
	{
		return "One search reads at most " + pCap + " rows of a table and this catalog has more: the rows read are those that contain the words of the query (assets, columns) "
			+ "or the first ones (glossary terms, tags, products), so a match written very differently (a typo, an accent, a word written as two) may be missing and counts "
			+ "such as moreAssets are lower bounds. Use more specific words.";
	}
}
