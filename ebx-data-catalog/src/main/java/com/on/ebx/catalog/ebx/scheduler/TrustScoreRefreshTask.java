package com.on.ebx.catalog.ebx.scheduler;

import com.on.ebx.catalog.ebx.TrustScoreStore;
import com.orchestranetworks.scheduler.ScheduledExecutionContext;
import com.orchestranetworks.scheduler.ScheduledTask;
import com.orchestranetworks.scheduler.ScheduledTaskInterruption;
import com.orchestranetworks.service.OperationException;

/**
 * Scheduled task (Administration → Task scheduler, class name below, no declaration in {@code module.xml}). Audit D2-03: stores the
 * trust score of the assets and products that have none (right after the upgrade that added the field) and recomputes those older
 * than {@code maxAgeHours} (the score compares dates with the clock, and a change of an asset's own fields has no trigger of its
 * own). Bounded: at most {@code limit} assets per run; the answer says when more were waiting, the next run continues. Scheduled
 * daily and once after the upgrade; see docs/OPERATIONS.md.
 */
public final class TrustScoreRefreshTask extends ScheduledTask
{
	private String maxAgeHours = "24";
	private String limit = String.valueOf(TrustScoreStore.defaultLimit());

	@Override
	public void execute(final ScheduledExecutionContext pContext) throws OperationException, ScheduledTaskInterruption
	{
		final long ageMs = TrustScoreRefreshTask.number(this.maxAgeHours, 24L) * 3600000L;
		final int max = (int) TrustScoreRefreshTask.number(this.limit, TrustScoreStore.defaultLimit());
		final TrustScoreStore.Result result = TrustScoreStore.refresh(pContext.getRepository(), pContext.getSession(), ageMs, max);
		pContext.addExecutionInformation("Trust scores stored: " + result.assetsDone + " asset(s), " + result.productsDone + " product(s)"
			+ (result.truncated ? "; more assets are waiting (limit " + max + " per run): the next run continues" : ""));
	}

	private static long number(final String pValue, final long pDefault)
	{
		try
		{
			final long v = Long.parseLong(pValue == null ? "" : pValue.trim());
			return v < 1 ? pDefault : v;
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	public String getMaxAgeHours()
	{
		return this.maxAgeHours;
	}

	public void setMaxAgeHours(final String pMaxAgeHours)
	{
		this.maxAgeHours = pMaxAgeHours;
	}

	public String getLimit()
	{
		return this.limit;
	}

	public void setLimit(final String pLimit)
	{
		this.limit = pLimit;
	}
}
