package com.on.ebx.catalog.ebx.scheduler;

import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.ebx.CatalogInstaller;
import com.on.ebx.catalog.ebx.CatalogLocales;
import com.on.ebx.catalog.ebx.DQEngine;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.scheduler.ScheduledExecutionContext;
import com.orchestranetworks.scheduler.ScheduledTask;
import com.orchestranetworks.scheduler.ScheduledTaskInterruption;
import com.orchestranetworks.service.OperationException;

/**
 * Data quality (2026-11-25). Scheduled task (Administration → Task scheduler, class name below): runs the data quality
 * rules that are due by their frequency (daily, weekly, monthly; "after every scan" rules too when {@code includeOnScan} is
 * true), at most {@code limit} per run; the next run continues. Schedule it hourly or daily; see docs/OPERATIONS.md.
 * <p>
 * Second review of #18 (2026-12-01): the execution report is read from the bundles ({@code dq.task.*}) in the deployment's language,
 * since a scheduled run has no reader when it writes it.
 */
public final class DQRunTask extends ScheduledTask
{
	private String limit = "500";
	private String includeOnScan = "false";

	@Override
	public void execute(final ScheduledExecutionContext pContext) throws OperationException, ScheduledTaskInterruption
	{
		final Adaptation dataset = CatalogInstaller.dataset(pContext.getRepository());
		if (dataset == null)
		{
			pContext.addExecutionInformation(CatalogLocales.text("dq.task.noDataset"));
			return;
		}
		int max;
		try
		{
			max = Math.max(1, Integer.parseInt(this.limit.trim()));
		}
		catch (final RuntimeException ex)
		{
			max = 500;
		}
		final List<String> due = DQEngine.due(dataset, new Date(), max, "true".equalsIgnoreCase(this.includeOnScan));
		int ok = 0, failed = 0;
		// 2026-11-30: the rules of one table share one read of it
		final List<DQEngine.Measure> measures = DQEngine.runBatch(pContext.getRepository(), pContext.getSession(), due);
		for (int i = 0; i < due.size(); i++)
		{
			final DQEngine.Measure m = measures.get(i);
			if (m != null && !m.error)
			{
				ok++;
			}
			else
			{
				failed++;
				if (m != null && m.message != null)
				{
					pContext.addExecutionInformation(CatalogLocales.text("dq.task.rule", due.get(i), m.message));
				}
			}
		}
		pContext.addExecutionInformation((failed == 0 ? CatalogLocales.text("dq.task.run", Integer.valueOf(ok))
			: CatalogLocales.text("dq.task.runFailed", Integer.valueOf(ok), Integer.valueOf(failed)))
			+ (due.size() >= max ? " " + CatalogLocales.text("dq.task.more", Integer.valueOf(max)) : ""));
		// data observability: every asset once a day (volume and freshness)
		int observed = 0, anomalies = 0;
		for (final String asset : com.on.ebx.catalog.ebx.DQObservability.dueToday(dataset, 1000))
		{
			try
			{
				final com.on.ebx.catalog.ebx.DQObservability.Result r = com.on.ebx.catalog.ebx.DQObservability.observeNow(pContext.getRepository(), pContext.getSession(), asset);
				observed++;
				if (r != null && "ANOMALY".equals(r.status))
				{
					anomalies++;
				}
			}
			catch (final OperationException | RuntimeException ex)
			{
				pContext.addExecutionInformation(CatalogLocales.text("dq.task.notObserved", asset, String.valueOf(ex.getMessage())));
			}
		}
		if (observed > 0)
		{
			pContext.addExecutionInformation(CatalogLocales.text("dq.task.observed", Integer.valueOf(observed), Integer.valueOf(anomalies)));
		}
	}

	public String getLimit()
	{
		return this.limit;
	}

	public void setLimit(final String pLimit)
	{
		this.limit = pLimit;
	}

	public String getIncludeOnScan()
	{
		return this.includeOnScan;
	}

	public void setIncludeOnScan(final String pIncludeOnScan)
	{
		this.includeOnScan = pIncludeOnScan;
	}
}
