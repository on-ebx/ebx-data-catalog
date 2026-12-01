package com.on.ebx.catalog.ebx.trigger;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.ebx.CatalogLocales;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.DQAutomation;
import com.on.ebx.catalog.ebx.DQEngine;
import com.on.ebx.catalog.ebx.DQEvaluation;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.AfterDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality (2026-11-25), declared on {@code /root/DQRuleOccurrence}.
 * <ol>
 * <li>Before create: the asset from the column, the dimension from the rule type, a name, NOT_RUN.</li>
 * <li>Before create and before modify (second review of #18): a condition (XPath) rule is created, or has its type or condition
 * changed, by a catalog administrator only. Its condition is free text that can read any field of the table, and the scheduled
 * task runs every rule with the rights of the system: without this, a steward could have it evaluate a condition on data they may
 * not read and learn the count.</li>
 * <li>Before modify (2026-12-01): a rule moved to another column follows it to that column's asset, unless the asset is given too.</li>
 * <li>After modify: a score typed by hand (manual or external method, the run date untouched) is recorded as a run and
 * rolled up; disabling a rule, changing its criticality, its column or its asset rolls the scores up again, those of the column
 * and asset it LEFT included (before, the column it left kept counting it).</li>
 * <li>After delete: the column and the asset lose the rule from their score.</li>
 * </ol>
 * The roll-ups go through {@link DQAutomation#rollup}: one batch of the module that changes many rules (a template saved, a column
 * that loses its term) rolls up once at its end instead of once per rule.
 */
public final class DQRuleOccurrenceTrigger extends TableTrigger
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
		final String column = (String) v.getValue(DQRuleOccurrence.COLUMN);
		final Adaptation dataset = pContext.getTable().getContainerAdaptation();
		final Adaptation col = column == null ? null : CatalogRecords.byKey(dataset, CatalogPaths.COLUMN, column);
		if (col != null && v.getValue(DQRuleOccurrence.ASSET) == null)
		{
			v.setValue(col.getString(CatalogPaths.Column.ASSET), DQRuleOccurrence.ASSET);
		}
		final String type = (String) v.getValue(DQRuleOccurrence.RULE_TYPE);
		DQRuleOccurrenceTrigger.conditionRuleNeedsAdministrator(type, pContext.getSession());
		if (v.getValue(DQRuleOccurrence.DIMENSION) == null)
		{
			v.setValue(DQEvaluation.defaultDimension(type), DQRuleOccurrence.DIMENSION);
		}
		if (v.getValue(DQRuleOccurrence.NAME) == null)
		{
			// the name is stored: written in the deployment's language, from the bundles (it was the type's code, or the word "Rule")
			v.setValue(DQAutomation.ruleName(type, col == null ? null : col.getString(CatalogPaths.Column.NAME)), DQRuleOccurrence.NAME);
		}
		if (v.getValue(DQRuleOccurrence.STATUS) == null)
		{
			v.setValue("NOT_RUN", DQRuleOccurrence.STATUS);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final ValueChange column = pContext.getChanges().getChange(DQRuleOccurrence.COLUMN);
		if (column != null && column.getValueAfter() != null && pContext.getChanges().getChange(DQRuleOccurrence.ASSET) == null)
		{
			// a rule moved to a column of another asset: its asset is that column's
			final Adaptation col = CatalogRecords.byKey(pContext.getTable().getContainerAdaptation(), CatalogPaths.COLUMN, String.valueOf(column.getValueAfter()));
			final String asset = col == null ? null : col.getString(CatalogPaths.Column.ASSET);
			if (asset != null && !asset.equals(pContext.getAdaptationOccurrence().getString(DQRuleOccurrence.ASSET)))
			{
				pContext.getOccurrenceContextForUpdate().setValue(asset, DQRuleOccurrence.ASSET);
			}
		}
		if (pContext.getChanges().getChange(DQRuleOccurrence.RULE_TYPE) == null && pContext.getChanges().getChange(DQRuleOccurrence.EXPRESSION) == null)
		{
			return; // a run, a score, the enabled flag: not a change of what the rule evaluates
		}
		DQRuleOccurrenceTrigger.conditionRuleNeedsAdministrator((String) pContext.getOccurrenceContextForUpdate().getValue(DQRuleOccurrence.RULE_TYPE), pContext.getSession());
	}

	/** Refuses a condition (XPath) rule written by anybody but a catalog administrator (the system user counts as one). */
	static void conditionRuleNeedsAdministrator(final String pType, final com.orchestranetworks.service.Session pSession) throws OperationException
	{
		if ("XPATH_PREDICATE".equals(pType) && !com.on.ebx.catalog.ebx.CatalogRights.has(pSession, com.on.ebx.catalog.ebx.CatalogRights.Right.ADMINISTER))
		{
			throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.dqRule.condition"));
		}
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final Adaptation occ = pContext.getAdaptationOccurrence();
		final Adaptation dataset = occ.getContainer();
		final boolean scoreTyped = pContext.getChanges().getChange(DQRuleOccurrence.SCORE) != null
			&& pContext.getChanges().getChange(DQRuleOccurrence.LAST_RUN_AT) == null;
		final String method = occ.getString(DQRuleOccurrence.METHOD);
		if (scoreTyped && ("MANUAL".equals(method) || "EXTERNAL".equals(method)) && occ.get(DQRuleOccurrence.SCORE) != null)
		{
			final BigDecimal total = (BigDecimal) occ.get(DQRuleOccurrence.TOTAL_ROWS), failed = (BigDecimal) occ.get(DQRuleOccurrence.FAILED_ROWS);
			DQEngine.recordExternal(pContext.getProcedureContext(), dataset, occ, (BigDecimal) occ.get(DQRuleOccurrence.SCORE),
				total == null ? null : Long.valueOf(total.longValue()), failed == null ? null : Long.valueOf(failed.longValue()),
				// the message of the run is stored: the deployment's language, from the bundles
				"MANUAL".equals(method) ? CatalogLocales.text("dq.run.enteredBy", DQRuleOccurrenceTrigger.user(pContext.getSession()))
					: occ.getString(DQRuleOccurrence.EXTERNAL_PROVIDER) == null ? CatalogLocales.text("dq.run.reportedByTool")
						: CatalogLocales.text("dq.run.reportedBy", occ.getString(DQRuleOccurrence.EXTERNAL_PROVIDER)));
			return;
		}
		final ValueChange column = pContext.getChanges().getChange(DQRuleOccurrence.COLUMN), asset = pContext.getChanges().getChange(DQRuleOccurrence.ASSET);
		if (pContext.getChanges().getChange(DQRuleOccurrence.ENABLED) != null || pContext.getChanges().getChange(DQRuleOccurrence.CRITICALITY) != null || column != null
			|| asset != null)
		{
			// where the rule is now, and where it was: the column and the asset it left lose it from their score
			final Set<String> columns = new LinkedHashSet<String>(), assets = new LinkedHashSet<String>();
			DQRuleOccurrenceTrigger.add(columns, occ.getString(DQRuleOccurrence.COLUMN));
			DQRuleOccurrenceTrigger.add(assets, occ.getString(DQRuleOccurrence.ASSET));
			DQRuleOccurrenceTrigger.add(columns, column == null ? null : column.getValueBefore());
			DQRuleOccurrenceTrigger.add(assets, asset == null ? null : asset.getValueBefore());
			if (column != null && column.getValueBefore() != null)
			{
				// the asset of the column it left, whatever the rule's own asset field said
				final Adaptation left = CatalogRecords.byKey(dataset, CatalogPaths.COLUMN, String.valueOf(column.getValueBefore()));
				DQRuleOccurrenceTrigger.add(assets, left == null ? null : left.getString(CatalogPaths.Column.ASSET));
			}
			DQAutomation.rollup(pContext.getProcedureContext(), dataset, columns, assets);
		}
	}

	private static void add(final Set<String> pKeys, final Object pKey)
	{
		if (pKey != null && !String.valueOf(pKey).isEmpty())
		{
			pKeys.add(String.valueOf(pKey));
		}
	}

	private static String user(final com.orchestranetworks.service.Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? "?" : pSession.getUserReference().getUserId();
	}

	@Override
	public void handleAfterDelete(final AfterDeleteOccurrenceContext pContext) throws OperationException
	{
		if (this.off())
		{
			return;
		}
		final String column = (String) pContext.getOccurrenceContext().getValue(DQRuleOccurrence.COLUMN);
		final String asset = (String) pContext.getOccurrenceContext().getValue(DQRuleOccurrence.ASSET);
		final Adaptation dataset = pContext.getTable().getContainerAdaptation();
		final Set<String> columns = new LinkedHashSet<String>(), assets = new LinkedHashSet<String>();
		DQRuleOccurrenceTrigger.add(columns, column);
		DQRuleOccurrenceTrigger.add(assets, asset);
		DQAutomation.rollup(pContext.getProcedureContext(), dataset, columns, assets);
	}
}
