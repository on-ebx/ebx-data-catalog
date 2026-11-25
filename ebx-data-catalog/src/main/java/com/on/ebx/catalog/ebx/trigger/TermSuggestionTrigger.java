package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Declared on {@code /root/TermSuggestion}:
 * <ul>
 * <li>ACCEPTED links the column to the term ({@link ColumnTrigger} then gives it the term's tags and
 * settles its other suggestions);</li>
 * <li>REJECTED on an ACCEPTED suggestion unlinks the column when it still has that term;</li>
 * <li>ACCEPTED, REJECTED and SUPERSEDED get the decision time and user.</li>
 * </ul>
 */
public final class TermSuggestionTrigger extends TableTrigger
{
	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.TermSuggestion.STATUS);
		if (change == null)
		{
			return;
		}
		final String status = String.valueOf(change.getValueAfter());
		if (("ACCEPTED".equals(status) || "REJECTED".equals(status) || "SUPERSEDED".equals(status)) && !status.equals(change.getValueBefore()))
		{
			pContext.getOccurrenceContextForUpdate().setValue(new Date(), CatalogPaths.TermSuggestion.DECIDED_AT);
			pContext.getOccurrenceContextForUpdate().setValue(pContext.getSession().getUserReference().getUserId(), CatalogPaths.TermSuggestion.DECIDED_BY);
		}
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.TermSuggestion.STATUS);
		if (!"true".equalsIgnoreCase(this.enabled) || change == null)
		{
			return;
		}
		final String before = String.valueOf(change.getValueBefore());
		final String after = String.valueOf(change.getValueAfter());
		final boolean accept = "ACCEPTED".equals(after);
		final boolean takeBack = "REJECTED".equals(after) && "ACCEPTED".equals(before);
		if (!accept && !takeBack)
		{
			return;
		}
		final Adaptation suggestion = pContext.getAdaptationOccurrence();
		final Adaptation dataset = suggestion.getContainer();
		final String term = suggestion.getString(CatalogPaths.TermSuggestion.TERM);
		final Adaptation column = dataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(suggestion.getString(CatalogPaths.TermSuggestion.COLUMN)));
		if (column == null || term == null)
		{
			return;
		}
		final String current = column.getString(CatalogPaths.Column.GLOSSARY_TERM);
		if (accept ? term.equals(current) : !term.equals(current))
		{
			return; // already linked (the column form set it first), or linked to another term since
		}
		final ValueContextForUpdate update = pContext.getProcedureContext().getContext(column.getAdaptationName());
		update.setValue(accept ? term : null, CatalogPaths.Column.GLOSSARY_TERM);
		pContext.getProcedureContext().doModifyContent(column, update);
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterModify(pContext));
	}
}
