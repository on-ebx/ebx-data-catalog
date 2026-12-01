package com.on.ebx.catalog.ebx;

import java.util.Date;

/** Second review of #18: the gate answers every call and writes only when the answer is new or old enough. */
public final class PipelineGateRecordTest
{
	public static void main(final String[] pArgs)
	{
		final Date now = new Date(1800000000000L);
		final Date oneMinuteAgo = new Date(now.getTime() - 60000L), twentyMinutesAgo = new Date(now.getTime() - 20L * 60000L);
		check(PipelineGate.records(null, null, null, "PASS", "WARN", now, 15), "nothing recorded yet: written");
		check(!PipelineGate.records("PASS", "WARN", oneMinuteAgo, "PASS", "WARN", now, 15), "the same answer a minute later: not written");
		check(PipelineGate.records("PASS", "WARN", oneMinuteAgo, "BLOCK", "WARN", now, 15), "the verdict changed: written at once");
		check(PipelineGate.records("PASS", "WARN", oneMinuteAgo, "PASS", "BLOCK", now, 15), "the mode changed: written at once");
		check(PipelineGate.records("PASS", "WARN", twentyMinutesAgo, "PASS", "WARN", now, 15), "the same answer after the delay: written");
		check(PipelineGate.records("PASS", "WARN", oneMinuteAgo, "PASS", "WARN", now, 0), "delay 0: every call written, as before");
		check(!PipelineGate.records(null, null, oneMinuteAgo, null, null, now, 15), "two answers without a verdict are the same answer");
		System.out.println("PASS: PipelineGateRecordTest (a repeated identical answer is not written again within the delay)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
