package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The in-memory side of the OpenLineage import (audit D-07): what the importer used to ask EBX with one predicate per
 * lookup ({@code ./qualifiedName='X' and ./source='S'}, {@code ./asset='1' and ./name='Y'}...), answered from a map
 * filled by one read per scope. Only the primary key is indexed on 6.3, so each of those predicates was a scan.
 * <p>
 * No EBX type here, so that the matching can be compared with the predicates it replaces on random data
 * ({@code OpenLineageIndexTest}). The rule kept exactly: a name is tried as written, then upper-cased, then lower-cased
 * (English rules), and the first row of the table in table order that equals the candidate (and, when a group is given,
 * belongs to it) wins; a hit on an earlier candidate hides every later one.
 */
final class OpenLineageIndex
{
	private OpenLineageIndex()
	{
	}

	/** The spellings the importer tries for a dataset or field name, in order. */
	static String[] caseVariants(final String pName)
	{
		return new String[] { pName, pName.toUpperCase(Locale.ENGLISH), pName.toLowerCase(Locale.ENGLISH) };
	}

	/** Key of a lookup made of several fields: a character no identifier or name carries. */
	static String compose(final String... pParts)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String part : pParts)
		{
			sb.append(part == null ? "" : part).append('\u0001');
		}
		return sb.toString();
	}

	/**
	 * What the importer's old {@code for (candidate : variants) first(table, "./name=candidate [and ./group=g]")} loop returned:
	 * the primary key of the first row matching the first spelling that matches at all, or null. A row that
	 * {@code pExists} no longer resolves (deleted since the read) is dropped from the scope and the search goes on.
	 */
	static String find(final Rows pRows, final String pName, final String pGroup, final java.util.function.Predicate<String> pExists)
	{
		for (final String candidate : OpenLineageIndex.caseVariants(pName))
		{
			for (String pk = pRows.first(candidate, pGroup); pk != null; pk = pRows.first(candidate, pGroup))
			{
				if (pExists.test(pk))
				{
					return pk;
				}
				pRows.remove(candidate, pk);
			}
		}
		return null;
	}

	/** One row of a scope: its primary key and the group (source, ...) it belongs to. */
	private static final class Entry
	{
		final String pk;
		final String group;

		Entry(final String pPk, final String pGroup)
		{
			this.pk = pPk;
			this.group = pGroup;
		}
	}

	/** Rows of one scope by key, in the order they were added (table order, then creation order). */
	static final class Rows
	{
		private final Map<String, List<Entry>> byKey = new HashMap<String, List<Entry>>();

		void add(final String pKey, final String pGroup, final String pPk)
		{
			List<Entry> list = this.byKey.get(pKey);
			if (list == null)
			{
				list = new ArrayList<Entry>(1);
				this.byKey.put(pKey, list);
			}
			for (final Entry e : list)
			{
				if (e.pk.equals(pPk))
				{
					return;
				}
			}
			list.add(new Entry(pPk, pGroup));
		}

		/** The first row whose key equals {@code pKey} and, when {@code pGroup} is not null, whose group equals it. */
		String first(final String pKey, final String pGroup)
		{
			final List<Entry> list = this.byKey.get(pKey);
			if (list != null)
			{
				for (final Entry e : list)
				{
					if (pGroup == null || pGroup.equals(e.group))
					{
						return e.pk;
					}
				}
			}
			return null;
		}

		/** Forgets a row that EBX no longer has (deleted by someone else since the read). */
		void remove(final String pKey, final String pPk)
		{
			final List<Entry> list = this.byKey.get(pKey);
			if (list != null)
			{
				for (int i = 0; i < list.size(); i++)
				{
					if (list.get(i).pk.equals(pPk))
					{
						list.remove(i);
						return;
					}
				}
			}
		}

		void clear()
		{
			this.byKey.clear();
		}

		int size()
		{
			int n = 0;
			for (final List<Entry> list : this.byKey.values())
			{
				n += list.size();
			}
			return n;
		}
	}
}
