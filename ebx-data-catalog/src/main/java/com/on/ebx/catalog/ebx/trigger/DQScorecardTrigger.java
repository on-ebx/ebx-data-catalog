package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.ebx.DQEngine;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;

/** Data quality round 2 (2026-11-26), declared on {@code /root/DQScorecard}: a scorecard is scored as soon as it is saved. */
public final class DQScorecardTrigger extends TableTrigger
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

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to check
	}

	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if ("true".equalsIgnoreCase(this.enabled))
		{
			DQEngine.scoreScorecard(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if ("true".equalsIgnoreCase(this.enabled) && pContext.getChanges().getChange(com.on.ebx.catalog.core.CatalogPaths.Column.DQ_UPDATED_AT) == null)
		{
			DQEngine.scoreScorecard(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}
}
