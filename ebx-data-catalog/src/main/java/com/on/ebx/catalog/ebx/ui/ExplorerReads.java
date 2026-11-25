package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.adaptation.RequestSortCriteria;
import com.on.ebx.catalog.ebx.FieldAccess;
import com.orchestranetworks.permissions.QueryPermissionException;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;

/**
 * Audit D-05 / D-06: the bounded reads of the explorers, the marketplace, the home and the wizard. A screen reads a page of a
 * table through a predicate the engine evaluates, counts through the engine instead of materialising rows, and reads the
 * rows that belong to the page (the columns of the assets shown) in a few requests, never a whole table.
 */
final class ExplorerReads
{
	private ExplorerReads()
	{
	}

	/** Rows of one page and what the engine counts for the same filter (-1 when it could not say). */
	static final class Page
	{
		final List<Adaptation> rows;
		final long total;

		Page(final List<Adaptation> pRows, final long pTotal)
		{
			this.rows = pRows;
			this.total = pTotal;
		}
	}

	/**
	 * Audit D-09: a request on the table read under the session of whoever the screen shows it to, so that EBX leaves out the
	 * records their permissions hide; the one way the catalog's screens read a table. A null session (a module task, never a
	 * screen) reads everything.
	 */
	static Request of(final AdaptationTable pTable, final Session pSession)
	{
		return ExplorerReads.request(pTable, null, pSession);
	}

	private static Request request(final AdaptationTable pTable, final String pFilter, final Session pSession)
	{
		final Request request = pTable.createRequest();
		if (pSession != null) request.setSession(pSession);
		if (pFilter != null && !pFilter.isEmpty()) request.setXPathFilter(pFilter);
		return request;
	}

	/** The first {@code pLimit} rows of a table for a filter, in the given order (the primary key when {@code pSort} is null), with the engine's count. */
	static Page page(final AdaptationTable pTable, final String pFilter, final RequestSortCriteria pSort, final int pLimit, final Session pSession)
	{
		final Request request = ExplorerReads.request(pTable, pFilter, pSession);
		if (pSort != null) request.setSortCriteria(pSort);
		else request.setOrderByPrimaryKey();
		final List<Adaptation> rows = new ArrayList<Adaptation>();
		long total = -1;
		final RequestResult result;
		try
		{
			result = request.execute();
		}
		catch (final QueryPermissionException denied)
		{
			// a filter or a sort on a field EBX hides from the reader: nothing is shown rather than a failure (fail closed)
			return new Page(rows, 0);
		}
		try
		{
			try
			{
				total = result.getSize();
			}
			catch (final RuntimeException unknown)
			{
				total = -1;
			}
			for (Adaptation r = result.nextAdaptation(); r != null && rows.size() < pLimit; r = result.nextAdaptation()) rows.add(r);
		}
		finally
		{
			result.close();
		}
		return new Page(rows, total);
	}

	/** Rows the engine counts for a filter, without reading them; -1 when it cannot say. */
	static long size(final AdaptationTable pTable, final String pFilter, final Session pSession)
	{
		try
		{
			final RequestResult result = ExplorerReads.request(pTable, pFilter, pSession).execute();
			try
			{
				return result.getSize();
			}
			finally
			{
				result.close();
			}
		}
		catch (final RuntimeException unknown)
		{
			return -1;
		}
	}

	/**
	 * The predicate of a server-side search on assets: the words in the text of an asset, or in the name of one of its columns (the
	 * assets owning the first {@code pMaxIds} such columns). Null without words.
	 */
	static String assetSearch(final com.onwbp.adaptation.Adaptation pDataset, final List<String> pWords, final int pMaxIds, final Session pSession)
	{
		if (pWords.isEmpty()) return null;
		// rule of 2026-10-14: only the fields the reader may see are searched (a hidden one would also make EBX refuse the request)
		final FieldAccess access = FieldAccess.forSession(pSession);
		final String text = ListWindow.contains(access.visible(pDataset, com.on.ebx.catalog.core.CatalogPaths.ASSET, ExplorerReads.ASSET_SEARCHED), pWords);
		final java.util.Set<String> owners = ExplorerReads.columnOwners(pDataset, pWords, pMaxIds, pSession);
		if (text == null && owners.isEmpty()) return "osd:is-null(" + com.on.ebx.catalog.core.CatalogPaths.Asset.ASSET_KEY.format() + ")"; // no searchable field: nothing matches
		return ListWindow.or(text, ListWindow.anyOf(com.on.ebx.catalog.core.CatalogPaths.Asset.ASSET_KEY, owners));
	}

	/**
	 * The assets owning one of the first {@code pMaxIds} columns whose name or business name holds the words, among the fields of
	 * the columns the reader may see; a column found only through a field hidden on it (record-dependent rule) does not count.
	 */
	static java.util.Set<String> columnOwners(final com.onwbp.adaptation.Adaptation pDataset, final List<String> pWords, final int pMaxIds, final Session pSession)
	{
		final java.util.Set<String> owners = new java.util.LinkedHashSet<String>();
		if (pWords.isEmpty() || pDataset.getSchemaNode().getNode(com.on.ebx.catalog.core.CatalogPaths.COLUMN) == null) return owners;
		final FieldAccess access = FieldAccess.forSession(pSession);
		if (access.tableHidden(pDataset, com.on.ebx.catalog.core.CatalogPaths.COLUMN) || access.hidden(pDataset, com.on.ebx.catalog.core.CatalogPaths.COLUMN, com.on.ebx.catalog.core.CatalogPaths.Column.ASSET)) return owners;
		final List<Path> columnFields = access.visible(pDataset, com.on.ebx.catalog.core.CatalogPaths.COLUMN, ExplorerReads.COLUMN_SEARCHED);
		final String filter = ListWindow.contains(columnFields, pWords);
		if (filter == null) return owners;
		final Page columns = ExplorerReads.page(pDataset.getTable(com.on.ebx.catalog.core.CatalogPaths.COLUMN), filter, null, pMaxIds, pSession);
		for (final Adaptation c : columns.rows)
		{
			if (!ExplorerReads.matchesVisible(access, c, columnFields, pWords)) continue;
			final String owner = FormHtml.str(c, com.on.ebx.catalog.core.CatalogPaths.Column.ASSET);
			if (owner != null && !access.hidden(c, com.on.ebx.catalog.core.CatalogPaths.Column.ASSET)) owners.add(owner);
		}
		return owners;
	}

	/**
	 * The rows of a page found by a server search, re-checked against the fields hidden on each of them: a row stays when the
	 * words are in its visible fields, or when its key is among {@code pAlso} (found through another table). Without words, every row.
	 */
	static List<Adaptation> recheck(final List<Adaptation> pRows, final List<Path> pFields, final List<String> pWords, final java.util.Set<String> pAlso, final Session pSession)
	{
		if (pWords == null || pWords.isEmpty()) return pRows;
		final FieldAccess access = FieldAccess.forSession(pSession);
		final List<Path> fields = pRows.isEmpty() ? pFields : access.visible(pRows.get(0).getContainer(), pRows.get(0).getContainerTable().getTablePath(), pFields);
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final Adaptation r : pRows)
			if (pAlso != null && pAlso.contains(r.getOccurrencePrimaryKey().format()) || ExplorerReads.matchesVisible(access, r, fields, pWords)) out.add(r);
		return out;
	}

	/** The fields of an asset the explorers' server search reads. */
	static final List<Path> ASSET_SEARCHED = java.util.Arrays.asList(com.on.ebx.catalog.core.CatalogPaths.Asset.QUALIFIED_NAME, com.on.ebx.catalog.core.CatalogPaths.Asset.BUSINESS_NAME,
		com.on.ebx.catalog.core.CatalogPaths.Asset.DESCRIPTION, com.on.ebx.catalog.core.CatalogPaths.Asset.SCHEMA_NAME);
	static final List<Path> COLUMN_SEARCHED = java.util.Arrays.asList(com.on.ebx.catalog.core.CatalogPaths.Column.NAME, com.on.ebx.catalog.core.CatalogPaths.Column.BUSINESS_NAME);

	/**
	 * Whether a record the engine found for {@code pWords} over {@code pFields} still matches when the fields hidden on THIS
	 * record are left out. The engine applies the field rules at the dataset level only (Javadoc of Request.setSession); this
	 * re-check covers the record-dependent ones, field by field, within the request's budget ({@link FieldAccess}). A record
	 * whose searched fields are all visible is accepted as the engine found it (no re-evaluation, same semantics).
	 */
	static boolean matchesVisible(final FieldAccess pAccess, final Adaptation pRecord, final List<Path> pFields, final List<String> pWords)
	{
		if (pAccess == null || !pAccess.active() || pWords == null || pWords.isEmpty()) return true;
		final List<Path> visible = pAccess.visible(pRecord, pFields);
		if (visible.size() == pFields.size()) return true;
		for (final String word : pWords)
		{
			boolean found = false;
			for (final Path field : visible)
			{
				final Object value = pRecord.get(field);
				if (value != null && ExplorerReads.plain(String.valueOf(value)).contains(word))
				{
					found = true;
					break;
				}
			}
			if (!found) return false;
		}
		return true;
	}

	/** The text as the search words are written (accents removed, lower case). */
	static String plain(final String pText)
	{
		return java.text.Normalizer.normalize(pText, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(java.util.Locale.ENGLISH);
	}

	/**
	 * The keys a server search finds in a table: the engine's predicate over the fields the reader may see in the dataset, each
	 * candidate re-checked against the fields hidden on it ({@link #matchesVisible}). Words with no visible field find nothing.
	 */
	static java.util.Set<String> searchKeys(final AdaptationTable pTable, final List<Path> pFields, final List<String> pWords, final String pExtra, final Session pSession)
	{
		final java.util.Set<String> out = new java.util.LinkedHashSet<String>();
		final FieldAccess access = FieldAccess.forSession(pSession);
		final List<Path> fields = access.visible(pTable.getContainerAdaptation(), pTable.getTablePath(), pFields);
		final String filter = ListWindow.contains(fields, pWords);
		if (filter == null) return out;
		final RequestResult result;
		try
		{
			result = ExplorerReads.request(pTable, ListWindow.and(filter, pExtra), pSession).execute();
		}
		catch (final QueryPermissionException denied)
		{
			return out;
		}
		try
		{
			for (Adaptation r = result.nextAdaptation(); r != null; r = result.nextAdaptation())
				if (ExplorerReads.matchesVisible(access, r, fields, pWords)) out.add(r.getOccurrencePrimaryKey().format());
		}
		finally
		{
			result.close();
		}
		return out;
	}

	/**
	 * The rows of a table whose {@code pField} is one of {@code pValues}, read in requests of {@link ListWindow#CHUNK} values and
	 * stopped at {@code pMaxRows}; {@code pCut[0]} is set when rows were left. A numeric key is written as a number, a foreign key quoted.
	 */
	static List<Adaptation> whereIn(final AdaptationTable pTable, final Path pField, final boolean pNumeric, final Collection<String> pValues, final String pExtra, final int pMaxRows,
		final boolean[] pCut, final Session pSession)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final List<String> chunk : ListWindow.chunks(pValues, ListWindow.CHUNK))
		{
			final String in = pNumeric ? ListWindow.anyOfNumbers(pField, chunk) : ListWindow.anyOf(pField, chunk);
			if (in == null) continue;
			final Request request = ExplorerReads.request(pTable, ListWindow.and(in, pExtra), pSession);
			final RequestResult result;
			try
			{
				result = request.execute();
			}
			catch (final QueryPermissionException denied)
			{
				return out; // the key field (or the extra filter) is hidden from the reader: nothing to join on
			}
			try
			{
				for (Adaptation r = result.nextAdaptation(); r != null; r = result.nextAdaptation())
				{
					if (out.size() >= pMaxRows)
					{
						if (pCut != null) pCut[0] = true;
						return out;
					}
					out.add(r);
				}
			}
			finally
			{
				result.close();
			}
		}
		return out;
	}

	/**
	 * The records of a table whose key field is one of {@code pKeys}, by primary key (one request per {@link ListWindow#CHUNK}
	 * keys, never a lookup per key): what a page needs of a reference table (the labels of the values it shows).
	 */
	static java.util.Map<String, Adaptation> byKey(final AdaptationTable pTable, final Path pKeyField, final Collection<String> pKeys, final Session pSession)
	{
		final java.util.Map<String, Adaptation> out = new java.util.LinkedHashMap<String, Adaptation>();
		if (pKeys == null || pKeys.isEmpty()) return out;
		for (final Adaptation r : ExplorerReads.whereIn(pTable, pKeyField, false, pKeys, null, Integer.MAX_VALUE, null, pSession)) out.put(r.getOccurrencePrimaryKey().format(), r);
		return out;
	}

	/** The records of {@code pKeys} in that order (a key the reader may not read, or gone, is left out). */
	static List<Adaptation> inOrder(final AdaptationTable pTable, final Path pKeyField, final List<String> pKeys, final Session pSession)
	{
		final java.util.Map<String, Adaptation> byKey = ExplorerReads.byKey(pTable, pKeyField, pKeys, pSession);
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final String key : pKeys)
		{
			final Adaptation r = byKey.get(key);
			if (r != null) out.add(r);
		}
		return out;
	}

	/**
	 * The fields an XPath filter reads ({@code ./asset}, {@code ./status}, {@code ./a/b}), in order of appearance, without
	 * duplicates; text inside quotes is skipped. Pure.
	 */
	static List<Path> fieldsOf(final String pFilter)
	{
		final java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
		if (pFilter != null)
		{
			final StringBuilder outside = new StringBuilder();
			boolean quoted = false;
			for (int i = 0; i < pFilter.length(); i++)
			{
				final char c = pFilter.charAt(i);
				if (c == '\'') quoted = !quoted; // '' inside a literal toggles twice: still inside
				else if (!quoted) outside.append(c);
				else outside.append(' ');
			}
			final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\./([A-Za-z_][\\w]*(?:/[A-Za-z_][\\w]*)*)").matcher(outside);
			while (m.find())
				seen.add("./" + m.group(1));
		}
		final List<Path> out = new ArrayList<Path>();
		for (final String p : seen)
			out.add(Path.parse(p));
		return out;
	}

	/** Whether no field of {@code pFields} is hidden from the reader on this record (the record then truly meets the filter for them). */
	static boolean conditionVisible(final FieldAccess pAccess, final Adaptation pRecord, final List<Path> pFields)
	{
		if (pAccess == null || !pAccess.active()) return true;
		for (final Path field : pFields)
			if (pRecord.getSchemaNode().getNode(field) != null && pAccess.hidden(pRecord, field)) return false;
		return true;
	}

	/** Records read at most to count exactly in {@link #exactCount}; past it, the engine's count (logged once). */
	static final int EXACT_COUNT_MAX = 5000;
	private static volatile boolean exactCountLogged;

	/**
	 * Second pass of 2026-10-14: what the reader may count for a filter, as EBX's own screens would: -1 when the table or a field
	 * the filter reads is hidden in the dataset (the figure is not shown), else the rows found under their session minus those
	 * on which a field of the filter is hidden by a record-dependent rule (which the engine's count ignores, Javadoc of
	 * Request.setSession). At most {@link #EXACT_COUNT_MAX} rows are read; beyond, the engine's count, logged once.
	 */
	static long exactCount(final AdaptationTable pTable, final String pFilter, final Session pSession)
	{
		final FieldAccess access = FieldAccess.forSession(pSession);
		if (!access.active()) return ExplorerReads.size(pTable, pFilter, pSession);
		final Adaptation dataset = pTable.getContainerAdaptation();
		final List<Path> fields = ExplorerReads.fieldsOf(pFilter);
		if (access.tableHidden(dataset, pTable.getTablePath()) || access.anyHidden(dataset, pTable.getTablePath(), fields.toArray(new Path[0]))) return -1;
		final Page page = ExplorerReads.page(pTable, pFilter, null, ExplorerReads.EXACT_COUNT_MAX + 1, pSession);
		if (page.rows.size() > ExplorerReads.EXACT_COUNT_MAX)
		{
			if (!ExplorerReads.exactCountLogged)
			{
				ExplorerReads.exactCountLogged = true;
				com.orchestranetworks.service.LoggingCategory.getKernel().info("[data-catalog] a record-form figure on " + pTable.getTablePath().format() + " counts more than "
					+ ExplorerReads.EXACT_COUNT_MAX + " records: it is the engine's count, which applies record-dependent field rules at the dataset level. Logged once.");
			}
			return page.total;
		}
		long n = 0;
		for (final Adaptation r : page.rows)
			if (ExplorerReads.conditionVisible(access, r, fields)) n++;
		return n;
	}

	/** The primary keys of the rows of a filter, streamed (no record kept); at most {@code pMax}. */
	static java.util.Set<String> keys(final AdaptationTable pTable, final String pFilter, final int pMax, final Session pSession)
	{
		final java.util.Set<String> out = new java.util.LinkedHashSet<String>();
		final RequestResult result;
		try
		{
			result = ExplorerReads.request(pTable, pFilter, pSession).execute();
		}
		catch (final QueryPermissionException denied)
		{
			return out;
		}
		try
		{
			for (Adaptation r = result.nextAdaptation(); r != null && out.size() < pMax; r = result.nextAdaptation()) out.add(r.getOccurrencePrimaryKey().format());
		}
		finally
		{
			result.close();
		}
		return out;
	}
}
