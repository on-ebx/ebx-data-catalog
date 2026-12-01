package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.core.CatalogPaths.AutomationRule;
import com.on.ebx.catalog.ebx.ModuleWrites;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Session;

/**
 * 2026-12-01, declared on {@code /root/AutomationRule}: remembers who last changed a rule BY HAND. A push a rule prepares is not
 * approved by the person who wrote the rule ({@code MetadataPushes.ruleAuthors}); EBX's own "last user" of the record cannot say who
 * that is, because the module counts each firing on the rule in the session of whoever fired it (seen on an instance: the person who
 * classified a column became the "last user" of the rule).
 */
public final class AutomationRuleTrigger extends TableTrigger
{
	/** Every trigger of the model carries this switch (the generator writes it). */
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
		if ("true".equalsIgnoreCase(this.enabled) && !ModuleWrites.active() && AutomationRuleTrigger.has(pContext.getOccurrenceContextForUpdate().getNode()))
		{
			pContext.getOccurrenceContextForUpdate().setValue(AutomationRuleTrigger.user(pContext.getSession()), AutomationRule.EDITED_BY);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if ("true".equalsIgnoreCase(this.enabled) && !ModuleWrites.active() && AutomationRuleTrigger.has(pContext.getOccurrenceContextForUpdate().getNode()))
		{
			pContext.getOccurrenceContextForUpdate().setValue(AutomationRuleTrigger.user(pContext.getSession()), AutomationRule.EDITED_BY);
		}
	}

	private static boolean has(final com.orchestranetworks.schema.SchemaNode pRecordNode)
	{
		return pRecordNode != null && pRecordNode.getNode(AutomationRule.EDITED_BY) != null;
	}

	private static String user(final Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId();
	}
}
