package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Gone columns (2026-10-17). A scan only upserts: a column the source no longer has stays in {@code /root/Column} with its
 * old {@code lastSeen}, and the MDM Factory, which reads the catalog columns to plan a landing table, turned the stale
 * column of a CSV first scanned with the wrong separator into an empty landing field.
 * <p>
 * The rule, all of it in {@link #decide}: the scan flow stamps {@code Column.lastSeen} with the scan's own time for the
 * columns the scan returns, and writes on the asset {@code columnsComplete} (this scan re-read ALL its columns: no error,
 * no truncation) and {@code columnsScannedAt}. When a scan of a source ends OK, {@link #sweep} marks
 * {@code Column.goneSince} (and the existing lifecycle status {@code DELETED}, which every reader already skips) on the columns of each complete asset whose {@code lastSeen} is older than that scan. Nothing is
 * deleted (glossary term, tags, meaning, lineage stay); an asset without the flag is never touched; a column a later scan
 * returns again loses the mark ({@code ColumnTrigger}). Consumers skip a column when {@link #isGone} says so.
 */
public final class ColumnPresence
{
	private ColumnPresence()
	{
	}

	/** What to do with one column row. */
	public enum Action
	{
		NONE, MARK, CLEAR
	}

	/**
	 * The decision for one column of an asset (pure). {@code pScannedAt} is the asset's {@code columnsScannedAt}; a column is
	 * "returned" by that scan when its {@code lastSeen} is not older. A column without any {@code lastSeen} is left alone.
	 * A mark is only ever set on a complete asset, but a returned column loses its mark whatever the flag says.
	 */
	public static Action decide(final boolean pComplete, final Date pScannedAt, final Date pLastSeen, final Date pGoneSince)
	{
		if (pScannedAt == null || pLastSeen == null)
		{
			return Action.NONE;
		}
		final boolean returned = !pLastSeen.before(pScannedAt);
		if (returned)
		{
			return pGoneSince == null ? Action.NONE : Action.CLEAR;
		}
		return pComplete && pGoneSince == null ? Action.MARK : Action.NONE;
	}

	/** Only a scan that ended OK is trusted to have returned every column it could (PARTIAL may hold field errors). Pure. */
	public static boolean trustedScan(final String pScanStatus)
	{
		return "OK".equals(pScanStatus);
	}

	/**
	 * A column written by a scan after it was marked gone is back (pure): used by the column trigger, whatever the order in
	 * which the scan flow writes the asset and its columns.
	 */
	public static boolean cameBack(final Date pGoneSince, final Date pNewLastSeen)
	{
		return pGoneSince != null && pNewLastSeen != null && pNewLastSeen.after(pGoneSince);
	}

	/** True when a consumer must not offer the column (it carries the gone mark). */
	public static boolean isGone(final Adaptation pColumn)
	{
		return pColumn != null && pColumn.get(CatalogPaths.Column.GONE_SINCE) != null;
	}

	/**
	 * After the scan of {@code pSourceId} ended with {@code pScanStatus}: marks the gone columns of its complete assets.
	 * Returns the number of rows written (marks and clears). Does nothing for a scan that did not end OK.
	 */
	public static int sweep(final ProcedureContext pContext, final Adaptation pDataset, final String pSourceId, final String pScanStatus) throws OperationException
	{
		if (!ColumnPresence.trustedScan(pScanStatus) || pDataset == null || pSourceId == null)
		{
			return 0;
		}
		final AdaptationTable assets = pDataset.getTable(CatalogPaths.ASSET);
		final AdaptationTable columns = pDataset.getTable(CatalogPaths.COLUMN);
		if (assets.getTableOccurrenceRootNode().getNode(CatalogPaths.Asset.COLUMNS_COMPLETE) == null
			|| columns.getTableOccurrenceRootNode().getNode(CatalogPaths.Column.GONE_SINCE) == null)
		{
			return 0; // a model from before the gone columns
		}
		final List<Adaptation> complete = new ArrayList<Adaptation>();
		final Request assetRequest = assets.createRequest();
		assetRequest.setXPathFilter("./source=" + ColumnPresence.q(pSourceId) + " and ./columnsComplete=true");
		final RequestResult assetRows = assetRequest.execute();
		try
		{
			for (Adaptation a = assetRows.nextAdaptation(); a != null; a = assetRows.nextAdaptation())
			{
				if (a.get(CatalogPaths.Asset.COLUMNS_SCANNED_AT) != null)
				{
					complete.add(a);
				}
			}
		}
		finally
		{
			assetRows.close();
		}
		int written = 0;
		for (final Adaptation asset : complete)
		{
			final Date scannedAt = (Date) asset.get(CatalogPaths.Asset.COLUMNS_SCANNED_AT);
			final List<Adaptation> touched = new ArrayList<Adaptation>();
			final List<Action> actions = new ArrayList<Action>();
			final Request request = columns.createRequest();
			request.setXPathFilter("./asset=" + ColumnPresence.q(asset.getOccurrencePrimaryKey().format()));
			final RequestResult rows = request.execute();
			try
			{
				for (Adaptation c = rows.nextAdaptation(); c != null; c = rows.nextAdaptation())
				{
					final Action action = ColumnPresence.decide(true, scannedAt, (Date) c.get(CatalogPaths.Column.LAST_SEEN), (Date) c.get(CatalogPaths.Column.GONE_SINCE));
					if (action != Action.NONE)
					{
						touched.add(c);
						actions.add(action);
					}
				}
			}
			finally
			{
				rows.close();
			}
			for (int i = 0; i < touched.size(); i++)
			{
				final ValueContextForUpdate update = pContext.getContext(touched.get(i).getAdaptationName());
				final boolean mark = actions.get(i) == Action.MARK;
				update.setValue(mark ? scannedAt : null, CatalogPaths.Column.GONE_SINCE);
				// status DELETED ("Deleted at source") is what every reader already skips (describe_asset, the data contract,
				// the MDM Factory's CatalogReader); a column that comes back is ACTIVE again (the scan writes ACTIVE on every pass)
				update.setValue(mark ? "DELETED" : "ACTIVE", CatalogPaths.Column.STATUS);
				pContext.doModifyContent(touched.get(i), update);
				written++;
			}
		}
		return written;
	}

	private static String q(final String pValue)
	{
		return "'" + pValue.replace("'", "''") + "'";
	}
}
