package com.on.ebx.catalog.ebx.trigger;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.OutputPortAudit;
import com.on.ebx.catalog.ebx.OutputPorts;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Declared on {@code /root/OutputPort} (audit D-19 and D-20). It refuses a cap of rows per table the publisher
 * could not honour, stamps who created the port or changed what it publishes ({@code lastChangedBy/At}, set from the
 * session of the save), and puts back a hand edit of the stamps the module writes itself: the launch stamp is only
 * written by {@link OutputPorts#launchPublication}.
 */
public final class OutputPortTrigger extends TableTrigger
{
	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		OutputPortTrigger.checkCap(row);
		row.setValue(OutputPortTrigger.actor(pContext.getSession()), CatalogPaths.OutputPort.LAST_CHANGED_BY);
		row.setValue(new Date(), CatalogPaths.OutputPort.LAST_CHANGED_AT);
		if (!OutputPortAudit.stamping())
		{
			row.setValue(null, CatalogPaths.OutputPort.LAST_LAUNCHED_BY);
			row.setValue(null, CatalogPaths.OutputPort.LAST_LAUNCHED_AT);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		final Adaptation before = pContext.getAdaptationOccurrence();
		OutputPortTrigger.checkCap(row);
		final List<String> changed = new ArrayList<String>();
		for (final Path path : OutputPortAudit.definitionPaths())
		{
			if (pContext.getChanges().getChange(path) != null) changed.add(path.format());
		}
		if (OutputPortAudit.definitionChanged(changed))
		{
			row.setValue(OutputPortTrigger.actor(pContext.getSession()), CatalogPaths.OutputPort.LAST_CHANGED_BY);
			row.setValue(new Date(), CatalogPaths.OutputPort.LAST_CHANGED_AT);
		}
		else
		{
			OutputPortTrigger.putBack(pContext, row, before, CatalogPaths.OutputPort.LAST_CHANGED_BY, CatalogPaths.OutputPort.LAST_CHANGED_AT);
		}
		if (!OutputPortAudit.stamping())
		{
			OutputPortTrigger.putBack(pContext, row, before, CatalogPaths.OutputPort.LAST_LAUNCHED_BY, CatalogPaths.OutputPort.LAST_LAUNCHED_AT);
		}
	}

	private static void putBack(final BeforeModifyOccurrenceContext pContext, final ValueContextForUpdate pRow, final Adaptation pBefore, final Path... pPaths)
	{
		for (final Path path : pPaths)
		{
			if (pContext.getChanges().getChange(path) != null) pRow.setValue(pBefore.get(path), path);
		}
	}

	private static void checkCap(final ValueContextForUpdate pRow) throws OperationException
	{
		final Object cap = pRow.getValue(CatalogPaths.OutputPort.MAX_RECORDS);
		final String problem = OutputPorts.maxRecordsProblem(cap instanceof Number ? Integer.valueOf(((Number) cap).intValue()) : null);
		if (problem != null)
		{
			throw OperationException.createError(problem);
		}
	}

	private static String actor(final Session pSession)
	{
		return OutputPortAudit.actor(pSession.isSystemUser(), pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId());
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
