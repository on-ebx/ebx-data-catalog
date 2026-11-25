package com.on.ebx.catalog.ebx;

/**
 * Audit D2-04: the per-build probe of record-dependent field rules answers like the exact evaluation, wherever a rule exists in
 * the part of the table it samples, and asks EBX far less where none does.
 */
public final class FieldRuleProbeTest
{
	public static void main(final String[] args)
	{
		// simulated rules over 10,000 records: none, one that hides every 50th record (found at once), one that hides an early record
		final int n = 10000;
		check(FieldRuleProbe.configuredSample() == 0, "the default is exact evaluation");
		final int sample = 200; // the acceleration, enabled explicitly
		for (final int rule : new int[] { 0, 1, 2 })
		{
			final FieldRuleProbe probe = new FieldRuleProbe(sample);
			for (int i = 0; i < n; i++)
			{
				final int record = i;
				final boolean direct = FieldRuleProbeTest.rule(rule, record);
				final boolean probed = probe.hidden("T|f" + rule, new FieldRuleProbe.Evaluator()
				{
					@Override
					public boolean hidden()
					{
						return FieldRuleProbeTest.rule(rule, record);
					}
				});
				check(direct == probed, "rule " + rule + " record " + i + ": probe " + probed + ", direct " + direct);
			}
			if (rule == 0) check(probe.exactCount() < n / 20 && probe.skippedCount() > n * 9 / 10, "no rule: EBX asked " + probe.exactCount() + " times of " + n);
			else check(probe.skippedCount() <= sample, "a rule found: exact from then on, skipped " + probe.skippedCount());
		}
		// sample 0 = the former behaviour, every record evaluated
		final FieldRuleProbe off = new FieldRuleProbe(0);
		for (int i = 0; i < 1000; i++)
		{
			final int record = i;
			off.hidden("T|g", new FieldRuleProbe.Evaluator()
			{
				@Override
				public boolean hidden()
				{
					return false;
				}
			});
		}
		check(off.exactCount() == 1000 && off.skippedCount() == 0, "sample 0 asks for every record");
		// two fields of one table are measured apart
		final FieldRuleProbe two = new FieldRuleProbe(5);
		for (int i = 0; i < 20; i++)
			two.hidden("T|a", new FieldRuleProbe.Evaluator()
			{
				@Override
				public boolean hidden()
				{
					return false;
				}
			});
		check(two.hidden("T|b", new FieldRuleProbe.Evaluator()
		{
			@Override
			public boolean hidden()
			{
				return true;
			}
		}), "a field's first record is always asked");
		System.out.println("FieldRuleProbeTest OK");
	}

	/** rule 0: nothing hidden; 1: every 50th record hidden; 2: record 3 hidden. */
	private static boolean rule(final int pRule, final int pRecord)
	{
		return pRule == 1 ? pRecord % 50 == 7 : pRule == 2 && pRecord == 3;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
