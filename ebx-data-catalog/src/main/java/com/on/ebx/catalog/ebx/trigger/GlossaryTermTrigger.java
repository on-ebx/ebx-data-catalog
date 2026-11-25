package com.on.ebx.catalog.ebx.trigger;

import java.util.ArrayList;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.GlossaryLinks;
import com.on.ebx.catalog.ebx.GlossaryMatching;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;

/**
 * Declared on {@code /root/GlossaryTerm}:
 * <ul>
 * <li>a change of the tags the term carries reaches every column linked to it ({@link GlossaryLinks});</li>
 * <li>a new term, or a change of its label, synonyms, tags or status, suggests it on the columns without a
 * term that match it ({@link GlossaryMatching}, rules only, in the same transaction). A DEPRECATED term is
 * never suggested.</li>
 * </ul>
 */
public final class GlossaryTermTrigger extends TableTrigger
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

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final Adaptation term = pContext.getAdaptationOccurrence();
		// a new term may share a tag with an existing one: the suggestions that tag alone made are withdrawn
		GlossaryMatching.revisitTagSuggestions(pContext.getProcedureContext(), term.getContainer());
		if (!"DEPRECATED".equals(term.getString(CatalogPaths.GlossaryTerm.STATUS)))
		{
			GlossaryMatching.sweep(pContext.getProcedureContext(), term.getContainer(), null, term.getString(CatalogPaths.GlossaryTerm.CODE), new GlossaryMatching.Report());
		}
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final Adaptation term = pContext.getAdaptationOccurrence();
		final Adaptation dataset = term.getContainer();
		final String code = term.getString(CatalogPaths.GlossaryTerm.CODE);
		final ValueChange tags = term.getSchemaNode().getNode(CatalogPaths.GlossaryTerm.TAGS) == null ? null : pContext.getChanges().getChange(CatalogPaths.GlossaryTerm.TAGS);
		if (tags != null)
		{
			final List<String> before = GlossaryTermTrigger.list(tags.getValueBefore());
			final List<String> after = GlossaryTermTrigger.list(tags.getValueAfter());
			final List<String> added = new ArrayList<String>(after);
			added.removeAll(before);
			final List<String> removed = new ArrayList<String>(before);
			removed.removeAll(after);
			GlossaryLinks.termTagsChanged(pContext.getProcedureContext(), dataset, code, added, removed);
			GlossaryMatching.revisitTagSuggestions(pContext.getProcedureContext(), dataset);
		}
		final boolean matchingChanged = tags != null || pContext.getChanges().getChange(CatalogPaths.GlossaryTerm.LABEL) != null
			|| pContext.getChanges().getChange(CatalogPaths.GlossaryTerm.SYNONYMS) != null || pContext.getChanges().getChange(CatalogPaths.GlossaryTerm.STATUS) != null;
		if (matchingChanged && !"DEPRECATED".equals(term.getString(CatalogPaths.GlossaryTerm.STATUS)))
		{
			GlossaryMatching.sweep(pContext.getProcedureContext(), dataset, null, code, new GlossaryMatching.Report());
		}
	}

	static List<String> list(final Object pValue)
	{
		final List<String> out = new ArrayList<String>();
		if (pValue instanceof List)
		{
			for (final Object o : (List<?>) pValue)
			{
				if (o != null) out.add(String.valueOf(o));
			}
		}
		return out;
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
