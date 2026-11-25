package com.on.ebx.catalog.ebx;

import java.util.HashMap;
import java.util.Map;

/**
 * D2-04: decides, during ONE index build, whether a field of a table has a record-dependent access rule, so that the build asks
 * EBX for every record only where one exists. The public API cannot list the rules of a node, so the answer is measured: the
 * first {@link #sample} records of a (table, field) are evaluated exactly, then one record in {@link #STRIDE}; the first record
 * found hidden marks the field "per record" and every later record of the build is evaluated exactly. A field whose rule never
 * hid a record in the sample is answered visible without asking EBX (its dataset-level answer is already "visible" when this is
 * called). Bound, stated: a rule that hides only records the sample and the stride miss is not seen by the BUILD; the cards drawn
 * re-check each record they show ({@link FieldAccess#hidden}), and {@code -Debx.catalog.fieldRuleSample=0} turns the probe off
 * (every record evaluated, the former behaviour). One instance per build, not shared between threads.
 */
public final class FieldRuleProbe
{
	/** After the sample, one record in this many is still evaluated exactly. */
	public static final int STRIDE = 64;
	/** Default 0: every record evaluated exactly (permissions are never approximated by default). Size of the exact sample of a (table, field) in a build when an administrator enables the acceleration with JVM property {@code ebx.catalog.fieldRuleSample}=N. */
	public static final int DEFAULT_SAMPLE = 0;

	/** The exact answer of EBX for one record. */
	public interface Evaluator
	{
		boolean hidden();
	}

	private static final class State
	{
		int seen;
		boolean perRecord;
	}

	private final int sample;
	private final Map<String, State> states = new HashMap<String, State>();
	private int exact;
	private int skipped;

	public FieldRuleProbe(final int pSample)
	{
		this.sample = Math.max(0, pSample);
	}

	/** The sample size from {@code ebx.catalog.fieldRuleSample}. */
	public static int configuredSample()
	{
		final String v = System.getProperty("ebx.catalog.fieldRuleSample");
		if (v == null || v.trim().isEmpty()) return FieldRuleProbe.DEFAULT_SAMPLE;
		try
		{
			return Math.max(0, Integer.parseInt(v.trim()));
		}
		catch (final NumberFormatException bad)
		{
			return FieldRuleProbe.DEFAULT_SAMPLE;
		}
	}

	/** Whether the field is hidden on the record: exact, or (once the sample found no record-dependent rule) visible without asking. */
	public boolean hidden(final String pRuleKey, final Evaluator pEvaluator)
	{
		if (this.sample == 0) return this.ask(pEvaluator);
		State s = this.states.get(pRuleKey);
		if (s == null) this.states.put(pRuleKey, s = new State());
		s.seen++;
		if (s.perRecord || s.seen <= this.sample || s.seen % FieldRuleProbe.STRIDE == 0)
		{
			final boolean hidden = this.ask(pEvaluator);
			if (hidden) s.perRecord = true;
			return hidden;
		}
		this.skipped++;
		return false;
	}

	private boolean ask(final Evaluator pEvaluator)
	{
		this.exact++;
		return pEvaluator.hidden();
	}

	/** Evaluations asked of EBX, and records answered without asking, since the creation. */
	public int exactCount()
	{
		return this.exact;
	}

	public int skippedCount()
	{
		return this.skipped;
	}
}
