package com.on.ebx.catalog.ebx.ui;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.DataProduct;
import com.on.ebx.catalog.core.CatalogPaths.OutputPort;
import com.on.ebx.catalog.core.CatalogPaths.Source;
import com.on.ebx.catalog.ebx.FieldAccess;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;

/**
 * Rule of 2026-10-14, "no leak through a condition": what every health flag and every sort of the explorers reads. A flag or a
 * sort that reads a field EBX hides from the reader is dropped entirely for that reader (pill, facet value, card chip, KPI,
 * server sort), not computed from an empty value. The table of dependencies is the only place that knows it; the explorers
 * and {@link CatalogFacts} ask it.
 */
final class ExplorerRights
{
	/** One dependency: a flag or sort name, and the fields of one table it reads. */
	static final class Dep
	{
		final String name;
		final Path table;
		final Path[] fields;

		Dep(final String pName, final Path pTable, final Path... pFields)
		{
			this.name = pName;
			this.table = pTable;
			this.fields = pFields;
		}
	}

	static final List<Dep> ASSET_FLAGS = Arrays.asList(new Dep("drift", CatalogPaths.COLUMN, Column.ASSET, Column.DRIFT_FLAG),
		new Dep("unclassified", CatalogPaths.ASSET, Asset.TAGS, Asset.SENSITIVITY), new Dep("unclassified", CatalogPaths.COLUMN, Column.ASSET, Column.TAGS),
		new Dep("undocumented", CatalogPaths.ASSET, Asset.DESCRIPTION, Asset.OWNER),
		new Dep("notProfiled", CatalogPaths.COLUMN, Column.ASSET, Column.LAST_PROFILED_AT, Column.LAST_NULL_RATE, Column.LAST_DISTINCT_COUNT),
		new Dep("lowTrust", CatalogPaths.ASSET, Asset.TRUST_SCORE), new Dep("noDomain", CatalogPaths.ASSET, Asset.DOMAIN));

	static final List<Dep> ASSET_SORTS = Arrays.asList(new Dep("trust", CatalogPaths.ASSET, Asset.TRUST_SCORE), new Dep("columns", CatalogPaths.COLUMN, Column.ASSET),
		new Dep("rows", CatalogPaths.ASSET, Asset.ROW_COUNT), new Dep("recent", CatalogPaths.ASSET, Asset.LAST_SEEN), new Dep("popularity", CatalogPaths.ASSET, Asset.QUERY_COUNT_30D));

	static final List<Dep> SOURCE_SORTS = Arrays.asList(new Dep("assets", CatalogPaths.ASSET, Asset.SOURCE), new Dep("recentScan", CatalogPaths.SOURCE, Source.LAST_SCAN_AT));

	static final List<Dep> PRODUCT_FLAGS = Arrays.asList(
		new Dep("portLate", CatalogPaths.OUTPUT_PORT, OutputPort.DATA_PRODUCT, OutputPort.STATUS, OutputPort.KIND, OutputPort.LAST_PUBLISHED_AT, OutputPort.MAX_LAG_MINUTES),
		new Dep("requests", CatalogPaths.ACCESS_REQUEST, CatalogPaths.AccessRequest.DATA_PRODUCT, CatalogPaths.AccessRequest.STATUS),
		new Dep("noPort", CatalogPaths.OUTPUT_PORT, OutputPort.DATA_PRODUCT, OutputPort.STATUS, OutputPort.KIND), new Dep("noAssets", CatalogPaths.DATA_PRODUCT, DataProduct.ASSETS),
		new Dep("noOwner", CatalogPaths.DATA_PRODUCT, DataProduct.OWNER), new Dep("noDescription", CatalogPaths.DATA_PRODUCT, DataProduct.DESCRIPTION),
		new Dep("noDomain", CatalogPaths.DATA_PRODUCT, DataProduct.DOMAIN), new Dep("lowTrust", CatalogPaths.DATA_PRODUCT, DataProduct.TRUST_SCORE, DataProduct.ASSETS));

	/** "attention" is made of these flags: it disappears with any of them. */
	static final List<String> ATTENTION = Arrays.asList("portLate", "requests", "noAssets", "noOwner", "lowTrust");

	static final List<Dep> PRODUCT_SORTS = Arrays.asList(new Dep("trust", CatalogPaths.DATA_PRODUCT, DataProduct.TRUST_SCORE), new Dep("assets", CatalogPaths.DATA_PRODUCT, DataProduct.ASSETS),
		new Dep("ports", CatalogPaths.OUTPUT_PORT, OutputPort.DATA_PRODUCT), new Dep("recent", CatalogPaths.DATA_PRODUCT, DataProduct.LAST_REFRESHED_AT));

	private ExplorerRights()
	{
	}

	/**
	 * Second pass of 2026-10-14: which part of an explorer's index row each field of the record's own table feeds (facets, flags,
	 * sorts, name, group), so that a field EBX hides on ONE record ({@link IndexCache#recordMasks}) is left out of that row in
	 * the counts and sorts exactly as the card leaves it out. Figures drawn from another table (columns per asset, products of
	 * an asset, assets per source) are not masked here: they follow the reader's visible records of that table instead
	 * ({@link IndexCache#visibleToken}).
	 */
	static final class MaskSpec
	{
		final Path table;
		final Map<String, Path[]> facets = new LinkedHashMap<String, Path[]>();
		final Map<String, Path[]> sorts = new LinkedHashMap<String, Path[]>();
		final List<Path> names;
		final Path group;
		final String groupFallback;
		final String flagsFacet;
		final List<Dep> flags;

		MaskSpec(final Path pTable, final List<Path> pNames, final Path pGroup, final String pGroupFallback, final String pFlagsFacet, final List<Dep> pFlags)
		{
			this.table = pTable;
			this.names = pNames;
			this.group = pGroup;
			this.groupFallback = pGroupFallback;
			this.flagsFacet = pFlagsFacet;
			this.flags = pFlags;
		}

		MaskSpec facet(final String pFacet, final Path... pFields)
		{
			this.facets.put(pFacet, pFields);
			return this;
		}

		MaskSpec sort(final String pSort, final Path... pFields)
		{
			this.sorts.put(pSort, pFields);
			return this;
		}

		/** Every field of the record's table the row reads (what is asked per record). */
		List<Path> fields()
		{
			final Set<Path> out = new LinkedHashSet<Path>();
			for (final Path[] f : this.facets.values())
				out.addAll(Arrays.asList(f));
			for (final Path[] f : this.sorts.values())
				out.addAll(Arrays.asList(f));
			out.addAll(this.names);
			if (this.group != null) out.add(this.group);
			if (this.flags != null) for (final Dep dep : this.flags)
				if (dep.table.equals(this.table)) out.addAll(Arrays.asList(dep.fields));
			return new java.util.ArrayList<Path>(out);
		}

		/**
		 * The mask of a row whose fields {@code pHidden} are hidden on its record; {@code pValue} reads a visible field of that
		 * record (for the name the card then shows). Pure.
		 */
		FacetIndex.RowMask mask(final Set<Path> pHidden, final java.util.function.Function<Path, String> pValue)
		{
			final FacetIndex.RowMask mask = new FacetIndex.RowMask();
			if (pHidden == null || pHidden.isEmpty()) return mask;
			for (final Map.Entry<String, Path[]> f : this.facets.entrySet())
				if (ExplorerRights.any(f.getValue(), pHidden)) mask.facet(f.getKey());
			for (final Map.Entry<String, Path[]> f : this.sorts.entrySet())
				if (ExplorerRights.any(f.getValue(), pHidden)) mask.sort(f.getKey());
			if (this.flags != null) for (final String flag : ExplorerRights.flagsHiddenBy(this.flags, this.table, pHidden))
				mask.value(this.flagsFacet, flag);
			if (ExplorerRights.any(this.names.toArray(new Path[0]), pHidden))
			{
				String name = "";
				for (final Path p : this.names)
				{
					if (pHidden.contains(p)) continue;
					final String v = pValue == null ? null : pValue.apply(p);
					if (v != null && !v.trim().isEmpty())
					{
						name = v;
						break;
					}
				}
				mask.name = name.toLowerCase(java.util.Locale.ENGLISH);
			}
			if (this.group != null && pHidden.contains(this.group)) mask.group = this.groupFallback;
			return mask;
		}

		/** {@link #mask(Set, java.util.function.Function)} on a record (reads the visible name fields). */
		FacetIndex.RowMask mask(final Adaptation pRecord, final Set<Path> pHidden)
		{
			return this.mask(pHidden, p -> {
				final Object v = pRecord.getSchemaNode().getNode(p) == null ? null : pRecord.get(p);
				return v == null ? null : String.valueOf(v);
			});
		}
	}

	static boolean any(final Path[] pFields, final Set<Path> pHidden)
	{
		for (final Path p : pFields)
			if (pHidden.contains(p)) return true;
		return false;
	}

	/** The flags whose dependencies on {@code pTable} read one of {@code pHidden} (and "attention" with any of its parts). Pure. */
	static Set<String> flagsHiddenBy(final List<Dep> pDeps, final Path pTable, final Set<Path> pHidden)
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final Dep dep : pDeps)
			if (dep.table.equals(pTable) && ExplorerRights.any(dep.fields, pHidden)) out.add(dep.name);
		if (pDeps == ExplorerRights.PRODUCT_FLAGS)
		{
			for (final String part : ExplorerRights.ATTENTION)
			{
				if (out.contains(part))
				{
					out.add("attention");
					break;
				}
			}
		}
		return out;
	}

	static final MaskSpec ASSET_MASK = new MaskSpec(CatalogPaths.ASSET, Arrays.asList(Asset.BUSINESS_NAME, Asset.QUALIFIED_NAME), Asset.SOURCE, "none", "flags", ExplorerRights.ASSET_FLAGS)
		.facet("source", Asset.SOURCE).facet("kind", Asset.KIND).facet("domain", Asset.DOMAIN).facet("sensitivity", Asset.SENSITIVITY).facet("status", Asset.STATUS)
		.sort("trust", Asset.TRUST_SCORE).sort("rows", Asset.ROW_COUNT).sort("recent", Asset.LAST_SEEN).sort("popularity", Asset.QUERY_COUNT_30D);

	static final MaskSpec SOURCE_MASK = new MaskSpec(CatalogPaths.SOURCE, Arrays.asList(Source.LABEL, Source.ID), Source.PLATFORM, "OTHER", null, null)
		.facet("platform", Source.PLATFORM).facet("environment", Source.ENVIRONMENT).facet("state", Source.ACTIVE).facet("scan", Source.LAST_SCAN_STATUS)
		.sort("recentScan", Source.LAST_SCAN_AT);

	static final MaskSpec PRODUCT_MASK = new MaskSpec(CatalogPaths.DATA_PRODUCT, Arrays.asList(DataProduct.NAME, DataProduct.CODE), DataProduct.DOMAIN, "none", "flags", ExplorerRights.PRODUCT_FLAGS)
		.facet("status", DataProduct.STATUS).facet("domain", DataProduct.DOMAIN).facet("owner", DataProduct.OWNER)
		.sort("trust", DataProduct.TRUST_SCORE).sort("assets", DataProduct.ASSETS).sort("recent", DataProduct.LAST_REFRESHED_AT);

	/**
	 * The names whose dependencies the reader cannot read: a table hidden, a field hidden in the dataset, or (when
	 * {@code pRecord} is given) a field of the record's own table hidden on that record.
	 */
	static Set<String> hidden(final FieldAccess pAccess, final Adaptation pDataset, final List<Dep> pDeps, final Adaptation pRecord)
	{
		final Set<String> out = new LinkedHashSet<String>();
		if (pAccess == null || !pAccess.active()) return out;
		for (final Dep dep : pDeps)
		{
			if (out.contains(dep.name)) continue;
			boolean hidden = pAccess.tableHidden(pDataset, dep.table) || pAccess.anyHidden(pDataset, dep.table, dep.fields);
			if (!hidden && pRecord != null && pRecord.isTableOccurrence() && dep.table.equals(pRecord.getContainerTable().getTablePath()))
			{
				for (final Path field : dep.fields)
				{
					if (pAccess.hidden(pRecord, field))
					{
						hidden = true;
						break;
					}
				}
			}
			if (hidden) out.add(dep.name);
		}
		if (pDeps == ExplorerRights.PRODUCT_FLAGS)
		{
			for (final String part : ExplorerRights.ATTENTION)
			{
				if (out.contains(part))
				{
					out.add("attention");
					break;
				}
			}
		}
		return out;
	}

	/** The flags of a space-separated list the reader may see. Pure. */
	static String strip(final String pFlags, final Set<String> pHidden)
	{
		if (pFlags == null || pFlags.isEmpty() || pHidden.isEmpty()) return pFlags == null ? "" : pFlags;
		final StringBuilder sb = new StringBuilder();
		for (final String flag : pFlags.trim().split("\\s+"))
			if (!flag.isEmpty() && !pHidden.contains(flag)) sb.append(sb.length() == 0 ? "" : " ").append(flag);
		return sb.toString();
	}

	/** The values of a pill row whose keys are not hidden. Pure. */
	static Map<String, String> without(final Map<String, String> pValues, final Set<String> pHidden)
	{
		final Map<String, String> out = new LinkedHashMap<String, String>();
		for (final Map.Entry<String, String> e : pValues.entrySet())
			if (!pHidden.contains(e.getKey())) out.put(e.getKey(), e.getValue());
		return out;
	}
}
