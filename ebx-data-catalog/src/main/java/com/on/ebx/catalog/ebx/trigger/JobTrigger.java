package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Freshness;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;

/**
 * Declared on {@code /root/Job}. When the last run of a job becomes {@code COMPLETE} (a Power BI
 * refresh imported by the jobs flow, an OpenLineage event), the assets that run reloaded get their
 * last refresh ({@link Freshness#jobCompleted}). A failure here is logged, never blocks the import
 * of the job.
 */
public final class JobTrigger extends TableTrigger
{
	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		this.refresh(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (pContext.getChanges().getChange(CatalogPaths.Job.LAST_RUN_AT) != null || pContext.getChanges().getChange(CatalogPaths.Job.LAST_RUN_STATUS) != null
			|| pContext.getChanges().getChange(CatalogPaths.Job.ASSET) != null)
		{
			this.refresh(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	void refresh(final ProcedureContext pContext, final Adaptation pJob)
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		try
		{
			Freshness.jobCompleted(pContext, pJob);
		}
		catch (final Exception ex)
		{
			LoggingCategory.getKernel().warn("[data-catalog] job " + pJob.getOccurrencePrimaryKey().format() + ": last refresh of its assets not set: "
				+ (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
		}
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
