package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths.StructureChange;
import com.on.ebx.catalog.ebx.ModuleWrites;
import com.on.ebx.catalog.ebx.StructureChanges;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.AfterDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-12-03, planned structures: declared on {@code /root/StructureChange}. A change is always created as a draft prepared by whoever
 * creates it; its status, decision and delivery change only through the module's Approve, Reject and Mark as delivered actions; a
 * change of its title, source or reason by hand makes the editor its author and sends it back to draft (the rule of
 * {@link MetadataPushTrigger}). Deleting a change deletes its rows (EBX would leave them pointing to nothing).
 */
public final class StructureChangeTrigger extends TableTrigger
{
	private static final Path[] WORKFLOW_FIELDS = { StructureChange.STATUS, StructureChange.APPROVED_BY, StructureChange.APPROVED_AT, StructureChange.DELIVERED_BY,
		StructureChange.DELIVERED_AT, StructureChange.PREPARED_BY, StructureChange.PREPARED_AT };

	private static final Path[] CONTENT_FIELDS = { StructureChange.TITLE, StructureChange.SOURCE, StructureChange.REASON };

	/** The id of a deleted change, taken from the deleted record's XPath ({@code /root/StructureChange[./id=7]}); null when not found. */
	static String idOf(final String pXPath)
	{
		if (pXPath == null)
		{
			return null;
		}
		final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\./id\\s*=\\s*['\"]?(\\d+)").matcher(pXPath);
		return m.find() ? m.group(1) : null;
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

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
		v.setValue("DRAFT", StructureChange.STATUS);
		v.setValue(null, StructureChange.APPROVED_BY);
		v.setValue(null, StructureChange.APPROVED_AT);
		v.setValue(null, StructureChange.DELIVERED_BY);
		v.setValue(null, StructureChange.DELIVERED_AT);
		v.setValue(new Date(), StructureChange.PREPARED_AT);
		if (!ModuleWrites.active() || v.getValue(StructureChange.PREPARED_BY) == null)
		{
			v.setValue(StructureChanges.user(pContext.getSession()), StructureChange.PREPARED_BY);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled) || ModuleWrites.active())
		{
			return;
		}
		for (final Path p : StructureChangeTrigger.WORKFLOW_FIELDS)
		{
			if (pContext.getChanges().getChange(p) != null)
			{
				throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.structureChange.workflow"));
			}
		}
		boolean content = false;
		for (final Path p : StructureChangeTrigger.CONTENT_FIELDS)
		{
			content |= pContext.getChanges().getChange(p) != null;
		}
		if (!content)
		{
			return;
		}
		final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
		v.setValue("DRAFT", StructureChange.STATUS);
		v.setValue(null, StructureChange.APPROVED_BY);
		v.setValue(null, StructureChange.APPROVED_AT);
		v.setValue(null, StructureChange.DELIVERED_BY);
		v.setValue(null, StructureChange.DELIVERED_AT);
		v.setValue(StructureChanges.user(pContext.getSession()), StructureChange.PREPARED_BY);
		v.setValue(new Date(), StructureChange.PREPARED_AT);
	}

	@Override
	public void handleBeforeDelete(final BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		// the rows go in handleAfterDelete, which has a procedure context
	}

	@Override
	public void handleAfterDelete(final AfterDeleteOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final String id = StructureChangeTrigger.idOf(pContext.getDeletedRecordXPathExpression());
		if (id != null)
		{
			StructureChanges.deleteRows(pContext.getProcedureContext(), pContext.getTable().getContainerAdaptation(), id);
		}
	}
}
