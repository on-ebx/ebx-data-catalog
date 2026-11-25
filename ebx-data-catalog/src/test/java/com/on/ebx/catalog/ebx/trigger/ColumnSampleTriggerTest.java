package com.on.ebx.catalog.ebx.trigger;

/** Audit D2-02 (a): a disabled ColumnSampleTrigger must still blank the raw values; it only skips the classification. */
public final class ColumnSampleTriggerTest
{
	public static void main(final String[] args)
	{
		check(ColumnSampleTrigger.plan("false", "a@b.c\nd@e.f") == ColumnSampleTrigger.Plan.DISCARD, "disabled with raw values: discard them");
		check(ColumnSampleTrigger.plan("FALSE", "x") == ColumnSampleTrigger.Plan.DISCARD, "any value other than true is disabled");
		check(ColumnSampleTrigger.plan(null, "x") == ColumnSampleTrigger.Plan.DISCARD, "no parameter value: not enabled, discard");
		check(ColumnSampleTrigger.plan("true", "a@b.c") == ColumnSampleTrigger.Plan.CLASSIFY, "enabled: classify then blank");
		check(ColumnSampleTrigger.plan("True", "a@b.c") == ColumnSampleTrigger.Plan.CLASSIFY, "case does not matter");
		check(ColumnSampleTrigger.plan("false", null) == ColumnSampleTrigger.Plan.NOTHING, "nothing sampled: nothing to do");
		check(ColumnSampleTrigger.plan("false", "  \n") == ColumnSampleTrigger.Plan.NOTHING, "already blank: nothing to do");
		check(ColumnSampleTrigger.plan("true", "") == ColumnSampleTrigger.Plan.NOTHING, "empty: nothing to do");
		System.out.println("PASS: ColumnSampleTriggerTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
