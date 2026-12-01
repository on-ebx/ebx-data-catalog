package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.core.CatalogPaths.DQRuleTemplate;
import com.on.ebx.catalog.ebx.DQAutomation;
import com.on.ebx.catalog.ebx.DQEvaluation;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality (2026-11-25), declared on {@code /root/DQRuleTemplate}: an approved template with automation on is
 * applied to the columns of its glossary terms on save, and the occurrences it created follow its later edits (
 * rule automation on business terms).
 */
public final class DQRuleTemplateTrigger extends TableTrigger
{
	private String enabled = "true";

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	private boolean off()
	{
		return !"true".equalsIgnoreCase(this.enabled);
	}

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to check
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
		if (v.getValue(DQRuleTemplate.DIMENSION) == null)
		{
			v.setValue(DQEvaluation.defaultDimension((String) v.getValue(DQRuleTemplate.RULE_TYPE)), DQRuleTemplate.DIMENSION);
		}
	}

	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		DQAutomation.applyTemplate(pContext.getProcedureContext(), pContext.getAdaptationOccurrence().getContainer(), pContext.getAdaptationOccurrence());
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		DQAutomation.applyTemplate(pContext.getProcedureContext(), pContext.getAdaptationOccurrence().getContainer(), pContext.getAdaptationOccurrence(),
			pContext.getChanges().getChange(DQRuleTemplate.STATUS) != null);
	}
}
