package com.on.ebx.catalog.ebx.ui;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The server side of a faceted screen whose result does not fit on the page: one compact row per record (its facet values,
 * its group, its sort keys), filtered, counted and sorted in memory, so that the counts of every facet cover the WHOLE
 * result, not the cards on the page, and the page asks for the next cards by offset. Pure (no EBX type), tested offline
 * (FacetIndexTest); the screens build it from one streaming read per table and keep it in {@link IndexCache}.
 * <p>
 * Counting is the classic faceted one, the same as the page script's: a row counts for the value of a facet when it passes
 * every OTHER active facet; values inside a facet combine with OR, facets with AND. The favorites ({@link #FAV}) are a facet
 * whose values are given at query time (they change without the indexed tables changing).
 */
final class FacetIndex
{
	/** The favorite facet: value {@code 1} for the keys of the set passed to {@link #query}. */
	static final String FAV = "fav";
	/** The sort on the name (A to Z first); every other sort is one of the numeric keys of the index (highest first). */
	static final String NAME = "name";

	/** One record: its key, its group on the page, its lower-case name, one set of values per facet and one number per sort. */
	static final class Row
	{
		final String key;
		final String group;
		final String name;
		final String[][] values;
		final long[] numbers;

		Row(final String pKey, final String pGroup, final String pName, final String[][] pValues, final long[] pNumbers)
		{
			this.key = pKey;
			this.group = pGroup == null ? "" : pGroup;
			this.name = pName == null ? "" : pName;
			this.values = pValues;
			this.numbers = pNumbers;
		}
	}

	/** What a query answers: the matching rows in the order asked, the counts of every facet value and of every group. */
	static final class Result
	{
		final List<Row> rows;
		final Map<String, Map<String, Integer>> counts;
		final Map<String, Integer> groups;

		Result(final List<Row> pRows, final Map<String, Map<String, Integer>> pCounts, final Map<String, Integer> pGroups)
		{
			this.rows = pRows;
			this.counts = pCounts;
			this.groups = pGroups;
		}

		/** The rows from {@code pOffset}, at most {@code pLimit}. */
		List<Row> page(final int pOffset, final int pLimit)
		{
			final int from = Math.max(0, Math.min(pOffset, this.rows.size()));
			return this.rows.subList(from, Math.min(this.rows.size(), from + Math.max(0, pLimit)));
		}
	}

	/**
	 * Second pass of 2026-10-14: what one row loses for one reader because EBX hides fields of ITS record from them (a
	 * record-dependent rule the dataset-level index cannot see): whole facets (no value), single values of a facet (a flag),
	 * sorts (read as 0, the value of an empty field), and a name or a group to use instead (null: keep). Pure.
	 */
	static final class RowMask
	{
		final Set<String> facets = new LinkedHashSet<String>();
		final Map<String, Set<String>> values = new LinkedHashMap<String, Set<String>>();
		final Set<String> sorts = new LinkedHashSet<String>();
		String name;
		String group;

		RowMask facet(final String pFacet)
		{
			this.facets.add(pFacet);
			return this;
		}

		RowMask value(final String pFacet, final String pValue)
		{
			if (!this.values.containsKey(pFacet)) this.values.put(pFacet, new LinkedHashSet<String>());
			this.values.get(pFacet).add(pValue);
			return this;
		}

		RowMask sort(final String pSort)
		{
			this.sorts.add(pSort);
			return this;
		}

		boolean isEmpty()
		{
			return this.facets.isEmpty() && this.values.isEmpty() && this.sorts.isEmpty() && this.name == null && this.group == null;
		}
	}

	/** The row as the reader may see it: {@code pMask} applied (null: the row itself). Pure. */
	Row masked(final Row pRow, final RowMask pMask)
	{
		if (pMask == null || pMask.isEmpty()) return pRow;
		final String[][] values = new String[pRow.values.length][];
		for (int f = 0; f < values.length; f++)
		{
			final String facet = f < this.filters.size() ? this.filters.get(f) : null;
			if (facet != null && pMask.facets.contains(facet))
			{
				values[f] = new String[0];
				continue;
			}
			final Set<String> drop = facet == null ? null : pMask.values.get(facet);
			if (drop == null || drop.isEmpty())
			{
				values[f] = pRow.values[f];
				continue;
			}
			final List<String> kept = new ArrayList<String>();
			for (final String v : pRow.values[f])
				if (!drop.contains(v)) kept.add(v);
			values[f] = kept.toArray(new String[0]);
		}
		final long[] numbers = pRow.numbers.clone();
		for (int i = 0; i < numbers.length && i < this.sorts.size(); i++)
			if (pMask.sorts.contains(this.sorts.get(i))) numbers[i] = 0;
		return new Row(pRow.key, pMask.group != null ? pMask.group : pRow.group, pMask.name != null ? pMask.name : pRow.name, values, numbers);
	}

	/**
	 * This index as one reader sees it: every row with a mask replaced by its masked copy (the others shared). Null or empty
	 * masks: this index itself. Pure.
	 */
	FacetIndex masked(final Map<String, RowMask> pMasks)
	{
		if (pMasks == null || pMasks.isEmpty()) return this;
		final List<Row> out = new ArrayList<Row>(this.rows.size());
		for (final Row r : this.rows)
			out.add(this.masked(r, pMasks.get(r.key)));
		return new FacetIndex(this.filters, this.sorts, out);
	}

	final List<String> filters;
	final List<String> sorts;
	final List<Row> rows;

	/**
	 * @param pFilters the facets, in the order of {@link Row#values} ({@link #FAV} excluded: it is always there)
	 * @param pSorts the numeric sorts, in the order of {@link Row#numbers}
	 */
	FacetIndex(final List<String> pFilters, final List<String> pSorts, final List<Row> pRows)
	{
		this.filters = Collections.unmodifiableList(new ArrayList<String>(pFilters));
		this.sorts = Collections.unmodifiableList(new ArrayList<String>(pSorts));
		this.rows = Collections.unmodifiableList(new ArrayList<Row>(pRows));
	}

	int size()
	{
		return this.rows.size();
	}

	/** Every distinct value of a facet with its number of rows (no filter applied), most frequent first. */
	Map<String, Integer> values(final String pFilter)
	{
		return this.values(pFilter, null);
	}

	/** The same over the rows of {@code pKeys} only (null: every row): the records the reader may read now. */
	Map<String, Integer> values(final String pFilter, final Set<String> pKeys)
	{
		final int f = this.filters.indexOf(pFilter);
		final Map<String, Integer> counts = new HashMap<String, Integer>();
		if (f < 0) return counts;
		for (final Row r : this.rows)
			if (pKeys == null || pKeys.contains(r.key)) for (final String v : r.values[f])
				FacetIndex.bump(counts, v);
		return FacetIndex.byCount(counts);
	}

	/**
	 * The selection posted by the page: {@code filter=value|value;filter=value}, each filter and value URI-encoded
	 * ({@code encodeURIComponent}). Unknown filters and empty values are dropped; at most 200 values per filter.
	 */
	Map<String, Set<String>> parse(final String pSelection)
	{
		final Map<String, Set<String>> out = new LinkedHashMap<String, Set<String>>();
		if (pSelection == null || pSelection.isEmpty() || pSelection.length() > 20000) return out;
		for (final String part : pSelection.split(";"))
		{
			final int eq = part.indexOf('=');
			if (eq <= 0) continue;
			final String filter = FacetIndex.decode(part.substring(0, eq));
			if (!FacetIndex.FAV.equals(filter) && !this.filters.contains(filter)) continue;
			final Set<String> values = new LinkedHashSet<String>();
			for (final String v : part.substring(eq + 1).split("\\|"))
			{
				final String value = FacetIndex.decode(v);
				if (!value.isEmpty() && values.size() < 200) values.add(value);
			}
			if (!values.isEmpty()) out.put(filter, values);
		}
		return out;
	}

	static String decode(final String pText)
	{
		try
		{
			return URLDecoder.decode(pText.replace("+", "%2B"), "UTF-8");
		}
		catch (final UnsupportedEncodingException | IllegalArgumentException ex)
		{
			return "";
		}
	}

	/**
	 * The rows of {@code pKeys} (every row when null) that pass the selection, sorted by {@code pSort} in direction {@code pDir}
	 * ({@code 1} ascending, {@code -1} descending; {@code 0}: the natural one, names A to Z and figures highest first), with
	 * the faceted counts.
	 */
	Result query(final Map<String, Set<String>> pSelection, final Collection<String> pKeys, final Set<String> pFavorites, final String pSort, final int pDir)
	{
		final Set<String> keys = pKeys == null ? null : pKeys instanceof Set ? (Set<String>) pKeys : new java.util.HashSet<String>(pKeys);
		final Set<String> favorites = pFavorites == null ? Collections.<String>emptySet() : pFavorites;
		final int n = this.filters.size();
		// the active facets, as indexes (n = the favorite facet)
		final List<Integer> active = new ArrayList<Integer>();
		final List<Set<String>> wanted = new ArrayList<Set<String>>();
		for (int f = 0; f <= n; f++)
		{
			final Set<String> want = pSelection == null ? null : pSelection.get(f == n ? FacetIndex.FAV : this.filters.get(f));
			if (want != null && !want.isEmpty())
			{
				active.add(Integer.valueOf(f));
				wanted.add(want);
			}
		}
		final List<Map<String, Integer>> counts = new ArrayList<Map<String, Integer>>();
		for (int f = 0; f <= n; f++)
			counts.add(new HashMap<String, Integer>());
		final Map<String, Integer> groups = new HashMap<String, Integer>();
		final List<Row> matched = new ArrayList<Row>();
		final String[] fav = { "1" }, none = {};
		for (final Row r : this.rows)
		{
			if (keys != null && !keys.contains(r.key)) continue;
			int failed = 0, failedFacet = -1;
			for (int i = 0; i < active.size(); i++)
			{
				final int f = active.get(i).intValue();
				final String[] values = f == n ? (favorites.contains(r.key) ? fav : none) : r.values[f];
				boolean hit = false;
				for (final String v : values)
				{
					if (wanted.get(i).contains(v))
					{
						hit = true;
						break;
					}
				}
				if (!hit)
				{
					failed++;
					failedFacet = f;
					if (failed > 1) break;
				}
			}
			if (failed > 1) continue;
			for (int f = 0; f <= n; f++)
			{
				if (failed == 1 && f != failedFacet) continue;
				for (final String v : f == n ? (favorites.contains(r.key) ? fav : none) : r.values[f])
					FacetIndex.bump(counts.get(f), v);
			}
			if (failed == 0)
			{
				matched.add(r);
				FacetIndex.bump(groups, r.group);
			}
		}
		Collections.sort(matched, this.comparator(pSort, pDir));
		final Map<String, Map<String, Integer>> byFilter = new LinkedHashMap<String, Map<String, Integer>>();
		for (int f = 0; f < n; f++)
			byFilter.put(this.filters.get(f), counts.get(f));
		byFilter.put(FacetIndex.FAV, counts.get(n));
		return new Result(matched, byFilter, groups);
	}

	/** The order of the page script: names compared as strings, figures as numbers, then the name and the key. */
	Comparator<Row> comparator(final String pSort, final int pDir)
	{
		final int s = pSort == null ? -1 : this.sorts.indexOf(pSort);
		final int dir = pDir != 0 ? (pDir > 0 ? 1 : -1) : s < 0 ? 1 : -1;
		return new Comparator<Row>()
		{
			@Override
			public int compare(final Row a, final Row b)
			{
				int c = s < 0 ? a.name.compareTo(b.name) : Long.compare(a.numbers[s], b.numbers[s]);
				if (c != 0) return dir * c;
				c = a.name.compareTo(b.name);
				return c != 0 ? c : a.key.compareTo(b.key);
			}
		};
	}

	static void bump(final Map<String, Integer> pCounts, final String pKey)
	{
		if (pKey == null) return;
		final Integer n = pCounts.get(pKey);
		pCounts.put(pKey, Integer.valueOf(n == null ? 1 : n.intValue() + 1));
	}

	/** The map ordered by count (highest first), then by value. */
	static Map<String, Integer> byCount(final Map<String, Integer> pCounts)
	{
		final List<Map.Entry<String, Integer>> entries = new ArrayList<Map.Entry<String, Integer>>(pCounts.entrySet());
		Collections.sort(entries, new Comparator<Map.Entry<String, Integer>>()
		{
			@Override
			public int compare(final Map.Entry<String, Integer> a, final Map.Entry<String, Integer> b)
			{
				final int c = b.getValue().compareTo(a.getValue());
				return c != 0 ? c : a.getKey().compareTo(b.getKey());
			}
		});
		final Map<String, Integer> out = new LinkedHashMap<String, Integer>();
		for (final Map.Entry<String, Integer> e : entries)
			out.put(e.getKey(), e.getValue());
		return out;
	}

	/** The values of a row for a multi-valued facet: the distinct non-empty words of {@code pText}. */
	static String[] words(final String pText)
	{
		if (pText == null || pText.trim().isEmpty()) return new String[0];
		return new LinkedHashSet<String>(Arrays.asList(pText.trim().split("\\s+"))).toArray(new String[0]);
	}

	/** One value, or none when empty. */
	static String[] one(final String pValue)
	{
		return pValue == null || pValue.isEmpty() ? new String[0] : new String[] { pValue };
	}

	// ------------------------------------------------------------------ JSON answer

	/** {@code "counts":{...},"groups":{...}} of a result, as JSON members (no braces around). Pure. */
	static String countsJson(final Result pResult)
	{
		final StringBuilder sb = new StringBuilder("\"counts\":{");
		boolean first = true;
		for (final Map.Entry<String, Map<String, Integer>> f : pResult.counts.entrySet())
		{
			sb.append(first ? "" : ",").append(FacetIndex.json(f.getKey())).append(':');
			FacetIndex.appendMap(sb, new TreeMap<String, Integer>(f.getValue()));
			first = false;
		}
		sb.append("},\"groups\":");
		FacetIndex.appendMap(sb, new TreeMap<String, Integer>(pResult.groups));
		return sb.toString();
	}

	private static void appendMap(final StringBuilder pOut, final Map<String, Integer> pMap)
	{
		pOut.append('{');
		boolean first = true;
		for (final Map.Entry<String, Integer> e : pMap.entrySet())
		{
			pOut.append(first ? "" : ",").append(FacetIndex.json(e.getKey())).append(':').append(e.getValue().intValue());
			first = false;
		}
		pOut.append('}');
	}

	/** A JSON string literal that is also safe inside an HTML attribute once escaped and inside a script (no raw {@code <}). Pure. */
	static String json(final String pText)
	{
		final StringBuilder sb = new StringBuilder("\"");
		final String text = pText == null ? "" : pText;
		for (int i = 0; i < text.length(); i++)
		{
			final char c = text.charAt(i);
			if (c == '"' || c == '\\') sb.append('\\').append(c);
			else if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == ' ' || c == ' ') sb.append(String.format("\\u%04x", Integer.valueOf(c)));
			else sb.append(c);
		}
		return sb.append('"').toString();
	}
}
