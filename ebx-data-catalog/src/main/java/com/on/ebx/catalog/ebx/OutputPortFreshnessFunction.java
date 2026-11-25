package com.on.ebx.catalog.ebx;

import java.util.Date;

import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.ValueFunction;
import com.orchestranetworks.schema.ValueFunctionContext;

/**
 * {@code OutputPort.freshness}: {@code NOT_APPLICABLE} for a NATIVE port, {@code NEVER_RUN} without a
 * {@code lastPublishedAt}, {@code LATE} when {@code maxLagMinutes} is set and exceeded, else {@code ON_TIME}.
 * See {@link OutputPorts#freshness} for the pure function this delegates to.
 */
public final class OutputPortFreshnessFunction implements ValueFunction
{
	@Override
	public void setup(final ValueFunctionContext pContext)
	{
		// no dependency declaration available on ValueFunctionContext
	}

	@Override
	public Object getValue(final Adaptation pPort)
	{
		return OutputPorts.freshness(pPort, new Date());
	}
}
