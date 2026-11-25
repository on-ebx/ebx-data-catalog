package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.List;

/** Audit D-31: the walk done inside a scan's transaction is bounded, and a cut is logged once. */
public final class LineageBoundTest
{
	public static void main(final String[] args)
	{
		check(Lineage.MAX_IMPACTS == 500 && Lineage.MAX_IMPACTS < Integer.MAX_VALUE, "the in-transaction walk has a finite bound of 500, like the Lineage tab");
		check(Lineage.MAX_DEPTH == 4, "and the depth bound stays");
		Lineage.WARNED_CUT.set(false);
		final List<Lineage.Impact> few = Arrays.asList(new Lineage.Impact[Lineage.MAX_IMPACTS - 1]);
		check(Lineage.bounded(few) == few, "a short result is returned as it is");
		check(!Lineage.WARNED_CUT.get(), "and says nothing");
		final List<Lineage.Impact> full = Arrays.asList(new Lineage.Impact[Lineage.MAX_IMPACTS]);
		check(Lineage.bounded(full) == full, "a result at the bound is returned as it is");
		check(Lineage.WARNED_CUT.get(), "and the cut is logged");
		check(Lineage.bounded(full) == full, "a second cut does not fail (logged once)");
		System.out.println("PASS: LineageBoundTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
