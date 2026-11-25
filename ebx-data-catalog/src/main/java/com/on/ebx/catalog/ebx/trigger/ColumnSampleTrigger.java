package com.on.ebx.catalog.ebx.trigger;

import java.util.ArrayList;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Tagging;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Declared on {@code /root/ColumnSample}: as soon as the sample flow writes (or rewrites) the
 * sampled values of a column, they are classified ({@link Tagging}) and then blanked — the row
 * keeps only the size, the date and a summary.
 */
public final class ColumnSampleTrigger extends TableTrigger
{
	/** Summary of a sample whose values were discarded without being classified (the trigger parameter {@code enabled} is false). */
	static final String DISABLED_SUMMARY = "values discarded: sample classification is disabled";

	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		this.process(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (pContext.getChanges().getChange(CatalogPaths.ColumnSample.VALUES) != null)
		{
			this.process(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	/** What to do with a sample row: nothing (no values), blank the values without classifying (trigger disabled), or classify then blank. */
	enum Plan
	{
		NOTHING, DISCARD, CLASSIFY
	}

	/** Pure: the decision of {@link #process}; raw values are never left in the row, whatever the {@code enabled} parameter says (audit D2-02 a). */
	static Plan plan(final String pEnabled, final String pRawValues)
	{
		if (pRawValues == null || pRawValues.trim().isEmpty())
		{
			return Plan.NOTHING;
		}
		return "true".equalsIgnoreCase(pEnabled) ? Plan.CLASSIFY : Plan.DISCARD;
	}

	private void process(final ProcedureContext pContext, final Adaptation pSample) throws OperationException
	{
		final String raw = pSample.getString(CatalogPaths.ColumnSample.VALUES);
		final Plan plan = ColumnSampleTrigger.plan(this.enabled, raw);
		if (plan == Plan.NOTHING)
		{
			return; // already blanked, or nothing sampled
		}
		if (plan == Plan.DISCARD)
		{
			// audit D2-02 (a): disabled means "do not classify", never "keep the raw values": they are blanked all the same
			final ValueContextForUpdate discard = pContext.getContext(pSample.getAdaptationName());
			discard.setValue(null, CatalogPaths.ColumnSample.VALUES);
			discard.setValue(ColumnSampleTrigger.DISABLED_SUMMARY, CatalogPaths.ColumnSample.SUMMARY);
			pContext.doModifyContent(pSample, discard);
			return;
		}
		final Adaptation dataset = pSample.getContainer();
		final String columnId = pSample.getString(CatalogPaths.ColumnSample.COLUMN);
		final Adaptation column = columnId == null ? null : dataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
		String summary;
		if (column == null)
		{
			summary = "column not found in the catalog (scan the source first)";
		}
		else
		{
			final List<String> values = new ArrayList<String>();
			for (final String line : raw.split("\n")) values.add(line);
			summary = Tagging.classify(pContext, dataset, column, values);
		}
		final ValueContextForUpdate update = pContext.getContext(pSample.getAdaptationName());
		update.setValue(null, CatalogPaths.ColumnSample.VALUES);
		update.setValue(Boolean.TRUE, CatalogPaths.ColumnSample.PROCESSED);
		update.setValue(summary.length() > 1000 ? summary.substring(0, 999) : summary, CatalogPaths.ColumnSample.SUMMARY);
		pContext.doModifyContent(pSample, update);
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
}
