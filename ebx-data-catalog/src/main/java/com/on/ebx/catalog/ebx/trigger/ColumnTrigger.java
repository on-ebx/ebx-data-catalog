package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogAlerts;
import com.on.ebx.catalog.ebx.GlossaryLinks;
import com.on.ebx.catalog.ebx.Lineage;
import com.on.ebx.catalog.ebx.TrustScoreStore;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;

/**
 * Declared on {@code /root/Column}. When a scan writes a different {@code dataType}, the previous
 * type and the change time are kept on the row, and an impact alert names every downstream column
 * and asset (from the lineage) with its owner. Nothing happens on the routine {@code lastSeen}
 * update of a scan. A change of the column's glossary term brings the term's tags and moves the
 * product fields published from the column ({@link GlossaryLinks}).
 */
public final class ColumnTrigger extends TableTrigger
{
	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		CustomAttributeValueTrigger.beforeModify(pContext);
		// (2026-10-17) a scan that returns again a column marked gone (its lastSeen moves past the mark) clears the mark
		final ValueChange seen = pContext.getChanges().getChange(CatalogPaths.Column.LAST_SEEN);
		if (seen != null && seen.getValueAfter() instanceof Date
			&& com.on.ebx.catalog.ebx.ColumnPresence.cameBack((Date) pContext.getAdaptationOccurrence().get(CatalogPaths.Column.GONE_SINCE), (Date) seen.getValueAfter())
			&& pContext.getChanges().getChange(CatalogPaths.Column.GONE_SINCE) == null)
		{
			pContext.getOccurrenceContextForUpdate().setValue(null, CatalogPaths.Column.GONE_SINCE);
			if ("DELETED".equals(pContext.getAdaptationOccurrence().getString(CatalogPaths.Column.STATUS)) && pContext.getChanges().getChange(CatalogPaths.Column.STATUS) == null)
			{
				pContext.getOccurrenceContextForUpdate().setValue("ACTIVE", CatalogPaths.Column.STATUS);
			}
		}
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.Column.DATA_TYPE);
		if (!"true".equalsIgnoreCase(this.enabled) || change == null || change.getValueBefore() == null || change.getValueAfter() == null
			|| change.getValueBefore().equals(change.getValueAfter()))
		{
			return;
		}
		pContext.getOccurrenceContextForUpdate().setValue(change.getValueBefore(), CatalogPaths.Column.PREVIOUS_DATA_TYPE);
		pContext.getOccurrenceContextForUpdate().setValue(new Date(), CatalogPaths.Column.DATA_TYPE_CHANGED_AT);
	}

	@Override
	public void handleBeforeCreate(final com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		// audit D-07: a column created without its natural key gets it here
		KeyDefaults.fill(pContext);
		CustomAttributeValueTrigger.beforeCreate(pContext);
	}
	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		final Adaptation column = pContext.getAdaptationOccurrence();
		final String term = column.getString(CatalogPaths.Column.GLOSSARY_TERM);
		if ("true".equalsIgnoreCase(this.enabled) && term != null)
		{
			GlossaryLinks.termChanged(pContext.getProcedureContext(), column.getContainer(), column, null, term);
		}
		// data quality: the automated rule templates of the term (or of its classification tags) apply to the new column
		if ("true".equalsIgnoreCase(this.enabled) && (term != null || column.get(CatalogPaths.Column.TAGS) instanceof java.util.List))
		{
			com.on.ebx.catalog.ebx.DQAutomation.columnClassified(pContext.getProcedureContext(), column.getContainer(), column, true);
		}
		// audit D2-03: a new column moves its asset's stored trust score
		if ("true".equalsIgnoreCase(this.enabled))
		{
			TrustScoreStore.columnChanged(pContext.getProcedureContext(), column.getContainer(), column, true, java.util.Collections.<com.orchestranetworks.schema.Path>emptyList());
		}
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		// audit D2-03: a change of a field the trust score reads recomputes the stored score of the asset (the routine scan dates do not)
		if ("true".equalsIgnoreCase(this.enabled))
		{
			final Adaptation changed = pContext.getAdaptationOccurrence();
			TrustScoreStore.columnChanged(pContext.getProcedureContext(), changed.getContainer(), changed, false, TrustScoreStore.changedScoreFields(pContext.getChanges()));
		}
		final ValueChange termChange = pContext.getChanges().getChange(CatalogPaths.Column.GLOSSARY_TERM);
		boolean termChanged = false;
		if ("true".equalsIgnoreCase(this.enabled) && termChange != null)
		{
			final Object before = termChange.getValueBefore(), after = termChange.getValueAfter();
			if (before == null ? after != null : !before.equals(after))
			{
				termChanged = true;
				final Adaptation column = pContext.getAdaptationOccurrence();
				GlossaryLinks.termChanged(pContext.getProcedureContext(), column.getContainer(), column, before == null ? null : String.valueOf(before),
					after == null ? null : String.valueOf(after));
			}
		}
		// data quality: the automated rule templates of the column's term and tags apply to it, and the rule of a template it no longer
		// qualifies for is switched off. 2026-12-01: on a change of tags too. A tag normally arrives after the column was created (its
		// suggestion is accepted), and until now only a new column or a change of term brought the rules "by classification".
		if ("true".equalsIgnoreCase(this.enabled) && (termChanged || pContext.getChanges().getChange(CatalogPaths.Column.TAGS) != null))
		{
			final Adaptation column = pContext.getAdaptationOccurrence();
			com.on.ebx.catalog.ebx.DQAutomation.columnClassified(pContext.getProcedureContext(), column.getContainer(), column, false);
		}
		// active metadata (2026-11-27): a column classified or given a term fires the stewards' automation rules
		if ("true".equalsIgnoreCase(this.enabled))
		{
			final ValueChange sensChange = pContext.getChanges().getChange(CatalogPaths.Column.SENSITIVITY);
			final Adaptation col = pContext.getAdaptationOccurrence();
			final Adaptation colAsset = com.on.ebx.catalog.ebx.CatalogRecords.byKey(col.getContainer(), CatalogPaths.ASSET, col.getString(CatalogPaths.Column.ASSET));
			if (sensChange != null && sensChange.getValueAfter() != null && !sensChange.getValueAfter().equals(sensChange.getValueBefore()))
			{
				com.on.ebx.catalog.ebx.Automation.fire(pContext.getProcedureContext(), col.getContainer(),
					com.on.ebx.catalog.ebx.Automation.Event.of("COLUMN_CLASSIFIED", colAsset).column(col));
			}
			if (termChange != null && termChange.getValueAfter() != null && !termChange.getValueAfter().equals(termChange.getValueBefore()))
			{
				com.on.ebx.catalog.ebx.Automation.fire(pContext.getProcedureContext(), col.getContainer(),
					com.on.ebx.catalog.ebx.Automation.Event.of("COLUMN_TERM_LINKED", colAsset).column(col));
			}
		}
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.Column.DATA_TYPE);
		if (!"true".equalsIgnoreCase(this.enabled) || change == null || change.getValueBefore() == null || change.getValueAfter() == null
			|| change.getValueBefore().equals(change.getValueAfter()))
		{
			return;
		}
		final Adaptation column = pContext.getAdaptationOccurrence();
		final Adaptation dataset = column.getContainer();
		final Adaptation asset = dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(
			PrimaryKey.parseString(column.getString(CatalogPaths.Column.ASSET)));
		final String columnLabel = (asset == null ? "?" : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME)) + "." + column.getString(CatalogPaths.Column.NAME);
		final List<Lineage.Impact> impacts = Lineage.downstreamOfColumn(dataset, column);
		if (impacts.isEmpty() && asset != null)
		{
			impacts.addAll(Lineage.downstreamOfAssetTableLevel(dataset, asset));
		}
		final StringBuilder message = new StringBuilder();
		message.append("Column ").append(columnLabel).append(" changed from ").append(change.getValueBefore()).append(" to ")
			.append(change.getValueAfter());
		final String nativeType = column.getString(CatalogPaths.Column.NATIVE_TYPE);
		if (nativeType != null)
		{
			message.append(" (").append(nativeType).append(')');
		}
		message.append('.');
		if (impacts.isEmpty())
		{
			message.append("\nNo downstream dependency is recorded in the catalog.");
		}
		else
		{
			message.append("\nDownstream, may break:\n").append(Lineage.describe(impacts));
		}
		// audit D-07: one alert per column, change of type and day (a scan replayed the same day sees the same change)
		CatalogAlerts.create(pContext.getProcedureContext(), dataset, "TYPE_CHANGE", impacts.isEmpty() ? "WARNING" : "CRITICAL", asset, column,
			change.getValueBefore() + ">" + change.getValueAfter() + "|" + com.on.ebx.catalog.core.CatalogKeys.day(new Date()),
			"Type change on " + columnLabel + ": " + change.getValueBefore() + " → " + change.getValueAfter(), message.toString(),
			Lineage.recipients(impacts));
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterCreate(pContext));
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterModify(pContext));
	}

	/** Audit D-09 (tables): a steward modifies some fields of a column, only ADMINISTER deletes one. */
	@Override
	public void handleBeforeDelete(final com.orchestranetworks.schema.trigger.BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.CatalogTableRights.refuseDelete(pContext.getSession(), pContext.getTable().getTablePath());
	}
}
