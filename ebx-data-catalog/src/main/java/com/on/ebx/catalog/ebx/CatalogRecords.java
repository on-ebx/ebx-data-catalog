package com.on.ebx.catalog.ebx;

import java.util.Calendar;
import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;

/**
 * Lookups by primary key of the catalog tables with a natural key (audit D-07). Only the primary key is indexed on EBX
 * 6.3: these are the reads that cost nothing whatever the size of the table. Every key is built by EBX from the values
 * ({@link AdaptationTable#computePrimaryKey}), never by joining or splitting strings.
 */
public final class CatalogRecords
{
	private CatalogRecords()
	{
	}

	/**
	 * The row of a single-field key, or null (blank key, unknown table, no row, a text that is not a key of the table). The key is given
	 * as a text. 2026-12-01 (seen on a running instance before the merge of #18): the tables added since have an automatic integer key
	 * (rule occurrences, saved searches...) and {@link AdaptationTable#computePrimaryKey} refuses a text for such a field ("not of the
	 * expected Java type: java.lang.Integer"), so no rule could be run. The text is now converted to the type of the key field first.
	 */
	public static Adaptation byKey(final Adaptation pDataset, final Path pTable, final String pKey)
	{
		if (pDataset == null || pKey == null || pKey.isEmpty())
		{
			return null;
		}
		final AdaptationTable table = pDataset.getTable(pTable);
		if (table == null)
		{
			return null;
		}
		Object value = pKey;
		final SchemaNode[] key = table.getTableNode().getTablePrimaryKeyNodes();
		final SchemaNode node = key == null || key.length != 1 ? null : key[0];
		if (node != null && !String.class.equals(node.getOccurrencesJavaClass()))
		{
			try
			{
				value = node.parseXsString(pKey.trim());
			}
			catch (final RuntimeException notAKey)
			{
				return null;
			}
		}
		return table.lookupAdaptationByPrimaryKey(table.computePrimaryKey(new Object[] { value }));
	}

	public static Adaptation asset(final Adaptation pDataset, final String pAssetKey)
	{
		return CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, pAssetKey);
	}

	public static Adaptation column(final Adaptation pDataset, final String pColumnKey)
	{
		return CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pColumnKey);
	}

	public static Adaptation edge(final Adaptation pDataset, final String pEdgeKey)
	{
		return CatalogRecords.byKey(pDataset, CatalogPaths.LINEAGE_EDGE, pEdgeKey);
	}

	public static Adaptation alert(final Adaptation pDataset, final String pAlertKey)
	{
		return CatalogRecords.byKey(pDataset, CatalogPaths.ALERT, pAlertKey);
	}

	/** The key of a snapshot: the column, and the profile date reduced to its day. */
	public static PrimaryKey profileSnapshotKey(final AdaptationTable pSnapshots, final String pColumnKey, final Date pProfileDate)
	{
		return pSnapshots.computePrimaryKey(new Object[] { pColumnKey, CatalogRecords.dayOf(pProfileDate) });
	}

	/** The snapshot of a column for one day, or null. */
	public static Adaptation profileSnapshot(final AdaptationTable pSnapshots, final String pColumnKey, final Date pProfileDate)
	{
		if (pColumnKey == null || pColumnKey.isEmpty() || pProfileDate == null)
		{
			return null;
		}
		return pSnapshots.lookupAdaptationByPrimaryKey(CatalogRecords.profileSnapshotKey(pSnapshots, pColumnKey, pProfileDate));
	}

	/** The suggestion of a tag on a column (one row per column and tag, whatever its status), or null. */
	public static Adaptation tagSuggestion(final Adaptation pDataset, final String pColumnKey, final String pTagCode)
	{
		if (pDataset == null || pColumnKey == null || pColumnKey.isEmpty() || pTagCode == null || pTagCode.isEmpty())
		{
			return null;
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
		return table.lookupAdaptationByPrimaryKey(table.computePrimaryKey(new Object[] { pColumnKey, pTagCode }));
	}

	/** Midnight of the day, in the server's time zone (an {@code xs:date} value). */
	public static Date dayOf(final Date pDate)
	{
		if (pDate == null)
		{
			return null;
		}
		final Calendar c = Calendar.getInstance();
		c.setTime(pDate);
		c.set(Calendar.HOUR_OF_DAY, 0);
		c.set(Calendar.MINUTE, 0);
		c.set(Calendar.SECOND, 0);
		c.set(Calendar.MILLISECOND, 0);
		return c.getTime();
	}
}
