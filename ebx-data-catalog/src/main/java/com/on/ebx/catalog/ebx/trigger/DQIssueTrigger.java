package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQIssue;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.DQOperations;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality round 2 (2026-11-26), declared on {@code /root/DQIssue}: a ticket raised by hand gets its asset, column, score,
 * assignee and due date from its rule, and its title and priority when it has none; resolving it stamps the date.
 */
public final class DQIssueTrigger extends TableTrigger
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
		final String occKey = (String) v.getValue(DQIssue.OCCURRENCE);
		final Adaptation dataset = pContext.getTable().getContainerAdaptation();
		final Adaptation occ = occKey == null ? null : CatalogRecords.byKey(dataset, CatalogPaths.DQ_RULE_OCCURRENCE, occKey);
		if (occ == null)
		{
			return;
		}
		final Adaptation asset = CatalogRecords.byKey(dataset, CatalogPaths.ASSET, occ.getString(CatalogPaths.DQRuleOccurrence.ASSET));
		if (v.getValue(DQIssue.ASSET) == null)
		{
			v.setValue(occ.getString(CatalogPaths.DQRuleOccurrence.ASSET), DQIssue.ASSET);
		}
		if (v.getValue(DQIssue.COLUMN) == null)
		{
			v.setValue(occ.getString(CatalogPaths.DQRuleOccurrence.COLUMN), DQIssue.COLUMN);
		}
		if (v.getValue(DQIssue.ASSIGNEE) == null)
		{
			v.setValue(DQOperations.assigneeOf(dataset, occ, asset), DQIssue.ASSIGNEE);
		}
		if (v.getValue(DQIssue.SCORE_AT_OPEN) == null)
		{
			v.setValue(occ.get(CatalogPaths.DQRuleOccurrence.SCORE), DQIssue.SCORE_AT_OPEN);
			v.setValue(occ.get(CatalogPaths.DQRuleOccurrence.SCORE), DQIssue.LATEST_SCORE);
			v.setValue(occ.get(CatalogPaths.DQRuleOccurrence.FAILED_ROWS), DQIssue.FAILED_AT_OPEN);
		}
		if (v.getValue(DQIssue.OPENED_AT) == null)
		{
			v.setValue(new Date(), DQIssue.OPENED_AT);
		}
		if (v.getValue(DQIssue.OPENED_BY) == null && pContext.getSession() != null)
		{
			v.setValue(pContext.getSession().getUserReference().getUserId(), DQIssue.OPENED_BY);
		}
		if (v.getValue(DQIssue.DUE_DATE) == null)
		{
			final java.util.Calendar due = java.util.Calendar.getInstance();
			due.add(java.util.Calendar.DAY_OF_MONTH, Math.max(1, DQOperations.settings(dataset).dueDays));
			v.setValue(due.getTime(), DQIssue.DUE_DATE);
		}
		// 2026-12-01: a priority given by a person is kept, P3 included. Before, P3 (the default of the field) was replaced by the
		// priority of the rule, so nobody could raise a P3 ticket on a critical rule, and the P1 it became blocked the pipeline gate.
		// The rule gives the priority only when the ticket has none (the tickets the module opens set their own).
		if (v.getValue(DQIssue.PRIORITY) == null)
		{
			v.setValue(DQOperations.priorityOf(occ.getString(CatalogPaths.DQRuleOccurrence.CRITICALITY)), DQIssue.PRIORITY);
		}
		if (v.getValue(DQIssue.TITLE) == null)
		{
			v.setValue(occ.getString(CatalogPaths.DQRuleOccurrence.NAME), DQIssue.TITLE);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final ValueChange status = pContext.getChanges().getChange(DQIssue.STATUS);
		if (status != null)
		{
			final Object after = status.getValueAfter();
			final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
			if ("RESOLVED".equals(after) || "WONT_FIX".equals(after))
			{
				v.setValue(new Date(), DQIssue.RESOLVED_AT);
			}
			else
			{
				v.setValue(null, DQIssue.RESOLVED_AT);
			}
		}
	}
}
