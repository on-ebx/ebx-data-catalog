package com.on.ebx.catalog.ebx.trigger;

import java.util.HashMap;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.StructureChange;
import com.on.ebx.catalog.core.CatalogPaths.StructureChangeItem;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.ModuleWrites;
import com.on.ebx.catalog.ebx.StructureChanges;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.instance.ValueContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-12-03, planned structures: declared on {@code /root/StructureChangeItem}. A row of an approved or delivered change cannot be
 * created, changed or deleted by hand (reject it first, or plan a new change); a row changed by hand in a draft or rejected change
 * makes the editor the change's author and sends it back to draft, so that what another steward approves is never their own work.
 * Names are trimmed; a New table row names no column.
 */
public final class StructureChangeItemTrigger extends TableTrigger
{
	private static final Path[] NAMES = { StructureChangeItem.SCHEMA_NAME, StructureChangeItem.TABLE_NAME, StructureChangeItem.COLUMN_NAME,
		StructureChangeItem.REFERENCED_TABLE, StructureChangeItem.REFERENCED_COLUMN, StructureChangeItem.NATIVE_TYPE };

	/** The change of a row being deleted, from its "before" hook to its "after" one (same thread), by the row's XPath. */
	private static final ThreadLocal<Map<String, String>> DELETING = new ThreadLocal<Map<String, String>>();

	/** Pure: true when rows of a change in this status may be changed by hand. */
	static boolean editable(final String pStatus)
	{
		return pStatus == null || "DRAFT".equals(pStatus) || "REJECTED".equals(pStatus);
	}

	private String enabled = "true";

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to check
	}

	private boolean off()
	{
		return !"true".equalsIgnoreCase(this.enabled) || ModuleWrites.active();
	}

	private static Adaptation change(final Adaptation pDataset, final ValueContext pRow)
	{
		return StructureChangeItemTrigger.change(pDataset, pRow.getValue(StructureChangeItem.CHANGE));
	}

	private static Adaptation change(final Adaptation pDataset, final Adaptation pRow)
	{
		return StructureChangeItemTrigger.change(pDataset, pRow.get(StructureChangeItem.CHANGE));
	}

	private static Adaptation change(final Adaptation pDataset, final Object pKey)
	{
		return pKey == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.STRUCTURE_CHANGE, String.valueOf(pKey));
	}

	private static void refuseUnlessEditable(final Adaptation pChange) throws OperationException
	{
		if (pChange != null && !StructureChangeItemTrigger.editable(pChange.getString(StructureChange.STATUS)))
		{
			throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.structureChange.locked",
				pChange.getOccurrencePrimaryKey().format()));
		}
	}

	private static void tidy(final ValueContextForUpdate pRow)
	{
		for (final Path p : StructureChangeItemTrigger.NAMES)
		{
			final Object v = pRow.getValue(p);
			if (v instanceof String)
			{
				final String t = ((String) v).trim();
				pRow.setValue(t.isEmpty() ? null : t, p);
			}
		}
		if ("ADD_TABLE".equals(pRow.getValue(StructureChangeItem.OPERATION)))
		{
			pRow.setValue(null, StructureChangeItem.COLUMN_NAME);
		}
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		StructureChangeItemTrigger.refuseUnlessEditable(StructureChangeItemTrigger.change(pContext.getTable().getContainerAdaptation(), row));
		StructureChangeItemTrigger.tidy(row);
	}

	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final Adaptation change = StructureChangeItemTrigger.change(pContext.getTable().getContainerAdaptation(), pContext.getAdaptationOccurrence());
		if (change != null)
		{
			StructureChanges.backToDraft(pContext.getProcedureContext(), change, StructureChanges.user(pContext.getSession()));
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final Adaptation dataset = pContext.getTable().getContainerAdaptation();
		// the change it belonged to and the one it moves to must both be open
		StructureChangeItemTrigger.refuseUnlessEditable(StructureChangeItemTrigger.change(dataset, pContext.getAdaptationOccurrence()));
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		StructureChangeItemTrigger.refuseUnlessEditable(StructureChangeItemTrigger.change(dataset, row));
		StructureChangeItemTrigger.tidy(row);
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final Adaptation change = StructureChangeItemTrigger.change(pContext.getTable().getContainerAdaptation(), pContext.getAdaptationOccurrence());
		if (change != null)
		{
			StructureChanges.backToDraft(pContext.getProcedureContext(), change, StructureChanges.user(pContext.getSession()));
		}
	}

	@Override
	public void handleBeforeDelete(final BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final Adaptation row = pContext.getAdaptationOccurrence();
		final Adaptation change = StructureChangeItemTrigger.change(pContext.getTable().getContainerAdaptation(), row);
		StructureChangeItemTrigger.refuseUnlessEditable(change);
		if (change != null)
		{
			Map<String, String> m = StructureChangeItemTrigger.DELETING.get();
			if (m == null)
			{
				m = new HashMap<String, String>();
				StructureChangeItemTrigger.DELETING.set(m);
			}
			m.put(row.toXPathExpression(), change.getOccurrencePrimaryKey().format());
		}
	}

	@Override
	public void handleAfterDelete(final AfterDeleteOccurrenceContext pContext) throws OperationException
	{
		final Map<String, String> m = StructureChangeItemTrigger.DELETING.get();
		String changeId = m == null ? null : m.remove(pContext.getDeletedRecordXPathExpression());
		if (changeId == null && m != null && m.size() == 1)
		{
			// the two XPath spellings differ: one row deleted at a time, take it
			changeId = m.remove(m.keySet().iterator().next());
		}
		if (m != null && m.isEmpty())
		{
			StructureChangeItemTrigger.DELETING.remove();
		}
		if (this.off() || changeId == null)
		{
			return;
		}
		final Adaptation change = CatalogRecords.byKey(pContext.getTable().getContainerAdaptation(), CatalogPaths.STRUCTURE_CHANGE, changeId);
		if (change != null)
		{
			StructureChanges.backToDraft(pContext.getProcedureContext(), change, StructureChanges.user(pContext.getSession()));
		}
	}
}
