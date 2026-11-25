package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogFlows;
import com.on.ebx.catalog.ebx.ColumnPresence;
import com.on.ebx.catalog.ebx.ModuleWrites;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;

/**
 * Declared on {@code /root/Source}: creating a source creates its ebx-connectors flows (scan,
 * profile, sample, access, platform) for the connector it names, so that a scan can run right away.
 * Changing the connector, the schema filter or the grant statements afterwards creates what is
 * missing and re-aligns the {@code schemas} input of the existing flows. Never blocks the write — a
 * missing connector is logged and reported, not refused.
 */
public final class SourceTrigger extends TableTrigger
{
	private static final Path[] WATCHED = { CatalogPaths.Source.CONNECTOR, CatalogPaths.Source.SCHEMA_FILTER,
		CatalogPaths.Source.GRANT_SQL, CatalogPaths.Source.REVOKE_SQL };

	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		CatalogFlows.ensure(pContext.getAdaptationOccurrence().getHome().getRepository(), pContext.getSession(),
			pContext.getAdaptationOccurrence(), LoggingCategory.getKernel());
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		// (2026-10-17) the end of a scan (Connectors writes lastScanAt/lastScanStatus once the whole run is done): the columns of
		// the complete assets that scan no longer returned are marked gone (ColumnPresence); only a scan that ended OK counts
		if (pContext.getChanges().getChange(CatalogPaths.Source.LAST_SCAN_AT) != null)
		{
			final com.onwbp.adaptation.Adaptation source = pContext.getAdaptationOccurrence();
			ModuleWrites.privileged(pContext.getProcedureContext(), () -> ColumnPresence.sweep(pContext.getProcedureContext(), source.getContainer(),
				source.getString(CatalogPaths.Source.ID), source.getString(CatalogPaths.Source.LAST_SCAN_STATUS)));
		}
		boolean relevant = false;
		for (final Path path : SourceTrigger.WATCHED)
		{
			relevant |= pContext.getChanges().getChange(path) != null;
		}
		if (!relevant)
		{
			return;
		}
		CatalogFlows.ensure(pContext.getAdaptationOccurrence().getHome().getRepository(), pContext.getSession(),
			pContext.getAdaptationOccurrence(), LoggingCategory.getKernel());
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}
}
