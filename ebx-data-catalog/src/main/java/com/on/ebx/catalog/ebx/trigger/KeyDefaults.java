package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Before a row is created, its natural primary key when the writer left it empty (audit D-07): a user filling the EBX
 * form, a REST client, another module. Every writer of the module sets the key itself; this is the safety net, and it
 * builds the key with the same {@link CatalogKeys} formulas, so that the row lands where a scan would put it.
 * <ul>
 * <li>Asset: {@code assetKey} from {@code source} and {@code qualifiedName};</li>
 * <li>Column: {@code columnKey} from {@code asset} (which holds the asset key) and {@code name};</li>
 * <li>LineageEdge: {@code edgeKey} from the four ends;</li>
 * <li>ProfileSnapshot: {@code column} from {@code columnKey} (or the reverse), {@code profileDate} from {@code profiledAt},
 * {@code asset} from the column, and {@code profiledAt} when missing (UX-004, {@link com.on.ebx.catalog.ebx.ProfileDates#fillProfiledAt});</li>
 * <li>Alert: {@code alertKey} = kind|subject|creation instant: an alert written by hand is its own event.</li>
 * </ul>
 * A key the writer set is never touched.
 */
public final class KeyDefaults
{
	private KeyDefaults()
	{
	}

	public static void fill(final BeforeCreateOccurrenceContext pContext)
	{
		if (pContext.getTable() == null)
		{
			return;
		}
		final Path table = pContext.getTable().getTablePath();
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		if (table.equals(CatalogPaths.ASSET))
		{
			KeyDefaults.setIfEmpty(row, CatalogPaths.Asset.ASSET_KEY,
				CatalogKeys.assetKey(KeyDefaults.text(row, CatalogPaths.Asset.SOURCE), KeyDefaults.text(row, CatalogPaths.Asset.QUALIFIED_NAME)));
		}
		else if (table.equals(CatalogPaths.COLUMN))
		{
			KeyDefaults.setIfEmpty(row, CatalogPaths.Column.COLUMN_KEY,
				CatalogKeys.columnKey(KeyDefaults.text(row, CatalogPaths.Column.ASSET), KeyDefaults.text(row, CatalogPaths.Column.NAME)));
		}
		else if (table.equals(CatalogPaths.LINEAGE_EDGE))
		{
			KeyDefaults.setIfEmpty(row, CatalogPaths.LineageEdge.EDGE_KEY,
				CatalogKeys.edgeKey(KeyDefaults.text(row, CatalogPaths.LineageEdge.FROM_ASSET), KeyDefaults.text(row, CatalogPaths.LineageEdge.FROM_COLUMN),
					KeyDefaults.text(row, CatalogPaths.LineageEdge.TO_ASSET), KeyDefaults.text(row, CatalogPaths.LineageEdge.TO_COLUMN)));
		}
		else if (table.equals(CatalogPaths.PROFILE_SNAPSHOT))
		{
			KeyDefaults.snapshot(pContext.getTable().getContainerAdaptation(), row);
		}
		else if (table.equals(CatalogPaths.ALERT))
		{
			String subject = KeyDefaults.text(row, CatalogPaths.Alert.COLUMN);
			if (subject == null) subject = KeyDefaults.text(row, CatalogPaths.Alert.ASSET);
			if (subject == null) subject = KeyDefaults.text(row, CatalogPaths.Alert.OUTPUT_PORT);
			final Object created = row.getValue(CatalogPaths.Alert.CREATED_AT);
			KeyDefaults.setIfEmpty(row, CatalogPaths.Alert.ALERT_KEY,
				CatalogKeys.alertKey(KeyDefaults.text(row, CatalogPaths.Alert.KIND), subject, CatalogKeys.instant(created instanceof Date ? (Date) created : new Date())));
		}
	}

	private static void snapshot(final Adaptation pDataset, final ValueContextForUpdate pRow)
	{
		String column = KeyDefaults.text(pRow, CatalogPaths.ProfileSnapshot.COLUMN);
		final String columnKey = KeyDefaults.text(pRow, CatalogPaths.ProfileSnapshot.COLUMN_KEY);
		if (column == null && columnKey != null && CatalogRecords.column(pDataset, columnKey) != null)
		{
			pRow.setValue(columnKey, CatalogPaths.ProfileSnapshot.COLUMN);
			column = columnKey;
		}
		if (column != null && columnKey == null)
		{
			pRow.setValue(column, CatalogPaths.ProfileSnapshot.COLUMN_KEY);
		}
		if (pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILE_DATE) == null && pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILED_AT) instanceof Date)
		{
			pRow.setValue(CatalogRecords.dayOf((Date) pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILED_AT)), CatalogPaths.ProfileSnapshot.PROFILE_DATE);
		}
		// UX-004: figures always come with their time (a writer that left it out, a value refused as a field error)
		if (!(pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILED_AT) instanceof Date))
		{
			final Object day = pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILE_DATE);
			pRow.setValue(com.on.ebx.catalog.ebx.ProfileDates.fillProfiledAt(null, day instanceof Date ? (Date) day : null, new Date()), CatalogPaths.ProfileSnapshot.PROFILED_AT);
			if (day == null)
			{
				pRow.setValue(CatalogRecords.dayOf((Date) pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILED_AT)), CatalogPaths.ProfileSnapshot.PROFILE_DATE);
			}
		}
		if (column != null && KeyDefaults.text(pRow, CatalogPaths.ProfileSnapshot.ASSET) == null)
		{
			final Adaptation owner = CatalogRecords.column(pDataset, column);
			if (owner != null) pRow.setValue(owner.getString(CatalogPaths.Column.ASSET), CatalogPaths.ProfileSnapshot.ASSET);
		}
	}

	private static void setIfEmpty(final ValueContextForUpdate pRow, final Path pField, final String pValue)
	{
		if (pValue != null && KeyDefaults.text(pRow, pField) == null)
		{
			pRow.setValue(pValue, pField);
		}
	}

	private static String text(final ValueContextForUpdate pRow, final Path pField)
	{
		final Object value = pRow.getValue(pField);
		final String text = value == null ? null : String.valueOf(value);
		return text == null || text.isEmpty() ? null : text;
	}
}
