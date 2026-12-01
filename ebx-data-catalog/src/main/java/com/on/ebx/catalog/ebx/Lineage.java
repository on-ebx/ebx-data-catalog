package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;

/**
 * Downstream impact of columns or assets, read from the active {@code LineageEdge} rows: transitive,
 * breadth-first (an impact carries its shortest distance), bounded depth, one request per batch of
 * frontier keys rather than one per visited node. Used by the alert triggers to name what breaks and
 * who owns it, and by the Lineage tab of the asset record (with a limit).
 */
public final class Lineage
{
	private Lineage()
	{
	}

	/** One impacted target: the asset (always) and the column (when the edge is column-level). */
	public static final class Impact
	{
		public final Adaptation asset;
		public final Adaptation column;
		public final int depth;

		Impact(final Adaptation pAsset, final Adaptation pColumn, final int pDepth)
		{
			this.asset = pAsset;
			this.column = pColumn;
			this.depth = pDepth;
		}

		public String label()
		{
			// second pass of 2026-10-14: inside a screen, a name EBX hides from the reader is not written (outside, the mails of the alerts)
			final FieldAccess access = FieldAccess.current();
			final Object asset = access == null ? this.asset.get(CatalogPaths.Asset.QUALIFIED_NAME) : access.value(this.asset, CatalogPaths.Asset.QUALIFIED_NAME);
			final Object column = this.column == null ? null : access == null ? this.column.get(CatalogPaths.Column.NAME) : access.value(this.column, CatalogPaths.Column.NAME);
			final String a = asset == null ? "?" : String.valueOf(asset);
			return this.column == null ? a : a + "." + (column == null ? "?" : String.valueOf(column));
		}
	}

	public static final int MAX_DEPTH = 4;
	/**
	 * Impacts collected by a walk that runs inside a transaction (the type-change and drift alerts of a scan):
	 * the same bound as the Lineage tab of an asset, so that a hub column feeding thousands of assets cannot
	 * hold the scan's transaction while the walk reads them all.
	 */
	public static final int MAX_IMPACTS = 500;
	/** Set once the cut has been logged (read by the test). */
	static final AtomicBoolean WARNED_CUT = new AtomicBoolean();
	/** Frontier keys per XPath request: {@code (./fromColumn='1' or ./fromColumn='2' ...)}. */
	static final int BATCH = 40;

	/** Everything fed, directly or transitively, by the column (column-level edges), up to {@link #MAX_DEPTH} levels and {@link #MAX_IMPACTS} impacts. */
	public static List<Impact> downstreamOfColumn(final Adaptation pDataset, final Adaptation pColumn)
	{
		return Lineage.bounded(Lineage.downstream(pDataset, Collections.singletonList(pColumn), Collections.<Adaptation> emptyList(), Lineage.MAX_IMPACTS));
	}

	/** What the asset feeds through table-level edges only (a column change with no column-level lineage of its own), within the same bounds. */
	public static List<Impact> downstreamOfAssetTableLevel(final Adaptation pDataset, final Adaptation pAsset)
	{
		return Lineage.bounded(Lineage.downstream(pDataset, Collections.<Adaptation> emptyList(), Collections.singletonList(pAsset), Lineage.MAX_IMPACTS));
	}

	/** The walk's result, after saying once per JVM that it reached {@link #MAX_IMPACTS} and may be incomplete. */
	static List<Impact> bounded(final List<Impact> pImpacts)
	{
		if (pImpacts.size() >= Lineage.MAX_IMPACTS && Lineage.WARNED_CUT.compareAndSet(false, true))
		{
			try
			{
				com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] a downstream lineage walk of an alert reached " + Lineage.MAX_IMPACTS
					+ " impacts (depth at most " + Lineage.MAX_DEPTH + ") and stopped: the alert lists only those and its recipients are the owners of those assets."
					+ " Logged once per JVM.");
			}
			catch (final RuntimeException | LinkageError ex)
			{
				// no kernel log outside EBX
			}
		}
		return pImpacts;
	}

	public static List<Impact> downstreamOfAsset(final Adaptation pDataset, final Adaptation pAsset)
	{
		// 2026-11-26: a change to an asset reaches whatever its columns feed too; most lineage is column to column
		// (Companies: 67 downstream edges, none at table level), so starting from the asset alone found nothing
		final List<Adaptation> columns = new ArrayList<Adaptation>();
		final com.onwbp.adaptation.Request q = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		q.setXPathFilter("./asset='" + pAsset.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		final com.onwbp.adaptation.RequestResult r = q.execute();
		try
		{
			for (Adaptation c; (c = r.nextAdaptation()) != null;)
			{
				columns.add(c);
			}
		}
		finally
		{
			r.close();
		}
		return Lineage.bounded(Lineage.downstream(pDataset, columns, Collections.singletonList(pAsset), Lineage.MAX_IMPACTS));
	}

	/**
	 * Everything fed by the given columns (column-level edges) and assets (asset-level edges), level by
	 * level up to {@link #MAX_DEPTH}; the start points themselves are never listed. Stops once
	 * {@code pLimit} impacts are collected: a result of that size may be incomplete.
	 */
	public static List<Impact> downstream(final Adaptation pDataset, final List<Adaptation> pColumns, final List<Adaptation> pAssets, final int pLimit)
	{
		return Lineage.downstream(pDataset, pColumns, pAssets, pLimit, null);
	}

	/**
	 * Second pass of 2026-10-14: the same walk as {@code pReader} may follow it, for a screen: the edges are read under their
	 * session (record rules), an edge whose target field is hidden on it is not followed, and the walk neither lists nor goes
	 * through an asset or a column they may not read (so that no impact is reached through a hidden record). A null reader
	 * walks everything (the alerts raised by a scan, inside its transaction).
	 */
	public static List<Impact> downstream(final Adaptation pDataset, final List<Adaptation> pColumns, final List<Adaptation> pAssets, final int pLimit,
		final com.orchestranetworks.service.Session pReader)
	{
		final FieldAccess reader = pReader == null ? null : FieldAccess.of(pReader);
		final List<Impact> out = new ArrayList<Impact>();
		final Set<String> seen = new LinkedHashSet<String>();
		final Map<String, Adaptation> cache = new HashMap<String, Adaptation>();
		List<String> columnIds = new ArrayList<String>();
		List<String> assetIds = new ArrayList<String>();
		for (final Adaptation column : pColumns)
		{
			final String id = column.getOccurrencePrimaryKey().format();
			seen.add(column.getString(CatalogPaths.Column.ASSET) + "." + id);
			columnIds.add(id);
		}
		for (final Adaptation asset : pAssets)
		{
			final String id = asset.getOccurrencePrimaryKey().format();
			seen.add(id + ".");
			assetIds.add(id);
		}
		for (int depth = 1; depth <= Lineage.MAX_DEPTH && (!columnIds.isEmpty() || !assetIds.isEmpty()); depth++)
		{
			final List<String> nextColumns = new ArrayList<String>();
			final List<String> nextAssets = new ArrayList<String>();
			for (int i = 0; i < columnIds.size(); i += Lineage.BATCH)
			{
				if (!Lineage.expand(pDataset, "./fromColumn", columnIds.subList(i, Math.min(columnIds.size(), i + Lineage.BATCH)), "", depth, pLimit, out, seen,
					nextColumns, nextAssets, cache, reader))
				{
					return out;
				}
			}
			for (int i = 0; i < assetIds.size(); i += Lineage.BATCH)
			{
				if (!Lineage.expand(pDataset, "./fromAsset", assetIds.subList(i, Math.min(assetIds.size(), i + Lineage.BATCH)), " and osd:is-null(./fromColumn)", depth,
					pLimit, out, seen, nextColumns, nextAssets, cache, reader))
				{
					return out;
				}
			}
			columnIds = nextColumns;
			assetIds = nextAssets;
		}
		return out;
	}

	/** Follows the active edges leaving one batch of frontier keys; false once {@code pLimit} impacts are collected. */
	static boolean expand(final Adaptation pDataset, final String pField, final List<String> pKeys, final String pExtraFilter, final int pDepth, final int pLimit,
		final List<Impact> pOut, final Set<String> pSeen, final List<String> pNextColumns, final List<String> pNextAssets, final Map<String, Adaptation> pCache)
	{
		return Lineage.expand(pDataset, pField, pKeys, pExtraFilter, pDepth, pLimit, pOut, pSeen, pNextColumns, pNextAssets, pCache, null);
	}

	static boolean expand(final Adaptation pDataset, final String pField, final List<String> pKeys, final String pExtraFilter, final int pDepth, final int pLimit,
		final List<Impact> pOut, final Set<String> pSeen, final List<String> pNextColumns, final List<String> pNextAssets, final Map<String, Adaptation> pCache,
		final FieldAccess pReader)
	{
		final StringBuilder filter = new StringBuilder("(");
		for (final String key : pKeys)
		{
			if (filter.length() > 1)
			{
				filter.append(" or ");
			}
			filter.append(pField).append("='").append(key.replace("'", "''")).append('\'');
		}
		filter.append(')').append(pExtraFilter).append(" and ./active=true");
		final Request request = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		if (pReader != null && pReader.active()) request.setSession(pReader.session());
		request.setXPathFilter(filter.toString());
		final RequestResult rows;
		try
		{
			rows = request.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return true; // a field of the walk's filter is hidden from the reader: nothing to follow
		}
		try
		{
			for (Adaptation edge = rows.nextAdaptation(); edge != null; edge = rows.nextAdaptation())
			{
				if (pReader != null && (pReader.hidden(edge, CatalogPaths.LineageEdge.TO_ASSET) || pReader.hidden(edge, CatalogPaths.LineageEdge.TO_COLUMN)))
				{
					continue; // the target of this edge is hidden from the reader on the edge itself
				}
				final String toAsset = edge.getString(CatalogPaths.LineageEdge.TO_ASSET);
				final String toColumn = edge.getString(CatalogPaths.LineageEdge.TO_COLUMN);
				if (toAsset == null || !pSeen.add(toAsset + "." + (toColumn == null ? "" : toColumn)))
				{
					continue;
				}
				final Adaptation asset = Lineage.lookup(pDataset.getTable(CatalogPaths.ASSET), toAsset, pCache);
				if (asset == null || pReader != null && !pReader.readable(asset))
				{
					continue;
				}
				final Adaptation column = toColumn == null ? null : Lineage.lookup(pDataset.getTable(CatalogPaths.COLUMN), toColumn, pCache);
				if (column != null && pReader != null && !pReader.readable(column))
				{
					continue; // neither listed nor walked through
				}
				pOut.add(new Impact(asset, column, pDepth));
				if (column != null)
				{
					pNextColumns.add(toColumn);
				}
				else
				{
					pNextAssets.add(toAsset);
				}
				if (pOut.size() >= pLimit)
				{
					return false;
				}
			}
		}
		finally
		{
			rows.close();
		}
		return true;
	}

	static Adaptation lookup(final AdaptationTable pTable, final String pId, final Map<String, Adaptation> pCache)
	{
		final String key = pTable.getTablePath().format() + "|" + pId;
		if (!pCache.containsKey(key))
		{
			pCache.put(key, pTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId)));
		}
		return pCache.get(key);
	}

	/**
	 * Owner, steward and technical expert of the impacted assets, de-duplicated, comma-separated; empty when
	 * none is set. Each is given by the e-mail of its Person (lot 17), else by its code.
	 */
	public static String recipients(final List<Impact> pImpacts)
	{
		final Set<String> people = new LinkedHashSet<String>();
		final People.Cache directory = pImpacts.isEmpty() ? null : new People.Cache(pImpacts.get(0).asset.getContainer());
		for (final Impact impact : pImpacts)
		{
			for (final com.orchestranetworks.schema.Path path : new com.orchestranetworks.schema.Path[] { CatalogPaths.Asset.OWNER,
				CatalogPaths.Asset.STEWARD, CatalogPaths.Asset.TECHNICAL_EXPERT })
			{
				final String person = impact.asset.getString(path);
				if (person != null && !person.trim().isEmpty())
				{
					people.add(directory.contact(person).trim());
				}
			}
		}
		final StringBuilder sb = new StringBuilder();
		for (final String person : people)
		{
			sb.append(sb.length() > 0 ? ", " : "").append(person);
		}
		return sb.toString();
	}

	/** Bullet list of the impacts with their owner, for an alert message. */
	public static String describe(final List<Impact> pImpacts)
	{
		final StringBuilder sb = new StringBuilder();
		final People.Cache directory = pImpacts.isEmpty() ? null : new People.Cache(pImpacts.get(0).asset.getContainer());
		for (final Impact impact : pImpacts)
		{
			final String owner = impact.asset.getString(CatalogPaths.Asset.OWNER);
			sb.append(sb.length() > 0 ? "\n" : "").append("• ").append(impact.label());
			if (owner != null && !owner.trim().isEmpty())
			{
				sb.append(" (owner: ").append(directory.name(owner).trim()).append(')');
			}
			if (impact.depth > 1)
			{
				sb.append(" — indirect, ").append(impact.depth).append(" hops");
			}
		}
		if (pImpacts.size() >= Lineage.MAX_IMPACTS)
		{
			sb.append("\n• … the list stops at ").append(Lineage.MAX_IMPACTS).append(" impacts: more may depend on it");
		}
		return sb.toString();
	}
}
