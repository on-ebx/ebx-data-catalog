package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * The columns a lineage event names before any scan has described them: {@link OpenLineageImporter}
 * creates them so that a column-level edge has two ends. Once the table has been scanned, a placeholder
 * the scan did not confirm and that no active edge uses any more is a phantom (for instance a field of a
 * child table that an older declaration put on its parent table); it is removed together with the
 * retired edges that pointed at it. A placeholder of a table never scanned is all the catalog knows of
 * that column and is kept.
 */
public final class ColumnPlaceholders
{
	/** The description the importer gives the assets and columns it creates. */
	public static final String DESCRIPTION = "Discovered from OpenLineage events; not scanned yet.";

	/** The startup sweep runs once per server start (the installer runs again on REST calls). */
	static final AtomicBoolean SWEPT = new AtomicBoolean(false);

	private ColumnPlaceholders()
	{
	}

	/** True for a column created by a lineage event and never profiled since. */
	public static boolean isPlaceholder(final Adaptation pColumn)
	{
		return ColumnPlaceholders.DESCRIPTION.equals(pColumn.getString(CatalogPaths.Column.DESCRIPTION)) && pColumn.get(CatalogPaths.Column.LAST_PROFILED_AT) == null;
	}

	/** True when at least one of the columns came from a scan, i.e. the table itself has been scanned. */
	public static boolean anyScanned(final Collection<Adaptation> pColumns)
	{
		for (final Adaptation c : pColumns)
		{
			if (!ColumnPlaceholders.isPlaceholder(c)) return true;
		}
		return false;
	}

	/**
	 * Deletes the phantom placeholders of these assets and the inactive edges that point at them;
	 * returns how many columns were deleted.
	 */
	static int prune(final ProcedureContext pContext, final Adaptation pDataset, final Collection<String> pAssetIds, final List<String> pDetails) throws Exception
	{
		int pruned = 0;
		for (final String assetId : pAssetIds)
		{
			final List<Adaptation> columns = ColumnPlaceholders.rows(pDataset, CatalogPaths.COLUMN, "./asset=" + ColumnPlaceholders.q(assetId));
			if (!ColumnPlaceholders.anyScanned(columns))
			{
				continue;
			}
			int here = 0;
			for (final Adaptation column : columns)
			{
				if (!ColumnPlaceholders.isPlaceholder(column)) continue;
				final String key = ColumnPlaceholders.q(column.getOccurrencePrimaryKey().format());
				final String anyEdge = "(./fromColumn=" + key + " or ./toColumn=" + key + ")";
				if (ColumnPlaceholders.exists(pDataset, CatalogPaths.LINEAGE_EDGE, anyEdge + " and ./active=true")
					|| ColumnPlaceholders.exists(pDataset, CatalogPaths.PROFILE_SNAPSHOT, "./column=" + key)
					|| ColumnPlaceholders.exists(pDataset, CatalogPaths.TAG_SUGGESTION, "./column=" + key)
					|| ColumnPlaceholders.exists(pDataset, CatalogPaths.COLUMN_SAMPLE, "./column=" + key)
					|| ColumnPlaceholders.exists(pDataset, CatalogPaths.ALERT, "./column=" + key))
				{
					continue;
				}
				for (final Adaptation edge : ColumnPlaceholders.rows(pDataset, CatalogPaths.LINEAGE_EDGE, anyEdge))
				{
					pContext.doDelete(edge.getAdaptationName(), false);
				}
				pContext.doDelete(column.getAdaptationName(), false);
				here++;
			}
			if (here > 0 && pDetails != null)
			{
				pDetails.add(here + " lineage placeholder column(s) of asset " + assetId + " removed: not found by the scan and no longer used");
			}
			pruned += here;
		}
		return pruned;
	}

	/** Once per server start: removes the phantoms left by earlier imports. */
	public static void sweepOnce(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (!ColumnPlaceholders.SWEPT.compareAndSet(false, true))
		{
			return;
		}
		final Set<String> assets = new LinkedHashSet<String>();
		for (final Adaptation c : ColumnPlaceholders.rows(pDataset, CatalogPaths.COLUMN,
			"./description=" + ColumnPlaceholders.q(ColumnPlaceholders.DESCRIPTION) + " and osd:is-null(./lastProfiledAt)"))
		{
			final String asset = c.getString(Path.parse("./asset"));
			if (asset != null) assets.add(asset);
		}
		if (assets.isEmpty())
		{
			return;
		}
		final int[] count = new int[1];
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				count[0] = ColumnPlaceholders.prune(pContext, pDataset, assets, null);
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] lineage placeholder sweep failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
		}
		else if (count[0] > 0)
		{
			pLog.info("[data-catalog] lineage placeholder sweep: " + count[0] + " column(s) removed (not found by the scan of their table, no longer used by an active edge)");
		}
	}

	static List<Adaptation> rows(final Adaptation pDataset, final Path pTable, final String pFilter)
	{
		final Request request = pDataset.getTable(pTable).createRequest();
		request.setXPathFilter(pFilter);
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation r = result.nextAdaptation(); r != null; r = result.nextAdaptation())
			{
				out.add(r);
			}
		}
		finally
		{
			result.close();
		}
		return out;
	}

	static boolean exists(final Adaptation pDataset, final Path pTable, final String pFilter)
	{
		final Request request = pDataset.getTable(pTable).createRequest();
		request.setXPathFilter(pFilter);
		final RequestResult result = request.execute();
		try
		{
			return result.nextAdaptation() != null;
		}
		finally
		{
			result.close();
		}
	}

	static String q(final String pValue)
	{
		return "'" + pValue.replace("'", "''") + "'";
	}
}
