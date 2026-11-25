package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Gone columns (2026-10-17): a complete scan that no longer returns a column marks it gone, an incomplete one never does,
 * a column that comes back loses the mark, and a lineage event no longer pretends a column was scanned (the live defect:
 * all 14 columns of FIDELITEMEMBRES carried the same lastSeen, the stale merged-separator column included).
 */
public final class ColumnPresenceTest
{
	public static void main(final String[] args) throws Exception
	{
		final SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
		final Date first = f.parse("2026-10-17 11:35:29");
		final Date second = f.parse("2026-10-17 11:36:44");
		final Date mark = f.parse("2026-10-17 11:40:00");

		// the second scan returned the 13 real columns (lastSeen = its time) and not the merged one (still the first scan's time)
		check(ColumnPresence.decide(true, second, second, null) == ColumnPresence.Action.NONE, "a returned column stays as it is");
		check(ColumnPresence.decide(true, second, first, null) == ColumnPresence.Action.MARK, "a complete asset: the column the scan did not return is marked");

		// an asset without the flag is never marked (schemaFilter, columnsMax, error, truncated, empty file)
		check(ColumnPresence.decide(false, second, first, null) == ColumnPresence.Action.NONE, "no flag: never marked");

		// already marked: nothing more to write
		check(ColumnPresence.decide(true, second, first, mark) == ColumnPresence.Action.NONE, "already gone: left alone");

		// a column that comes back
		check(ColumnPresence.decide(true, mark, mark, second) == ColumnPresence.Action.CLEAR, "returned by a later scan: the mark is cleared");
		check(ColumnPresence.decide(false, mark, mark, second) == ColumnPresence.Action.CLEAR, "a returned column loses its mark whatever the flag");
		check(ColumnPresence.cameBack(second, mark), "lastSeen past the mark: back");
		check(!ColumnPresence.cameBack(second, second), "lastSeen equal to the mark: not back (the mark's own scan)");
		check(!ColumnPresence.cameBack(null, mark), "never marked: nothing to clear");
		check(!ColumnPresence.cameBack(second, null), "no new lastSeen: nothing to clear");

		// missing information never marks
		check(ColumnPresence.decide(true, null, first, null) == ColumnPresence.Action.NONE, "no scan time: nothing");
		check(ColumnPresence.decide(true, second, null, null) == ColumnPresence.Action.NONE, "a column never seen is not judged");

		// only a scan that ended OK is trusted
		check(ColumnPresence.trustedScan("OK"), "OK is trusted");
		check(!ColumnPresence.trustedScan("PARTIAL") && !ColumnPresence.trustedScan("ERROR") && !ColumnPresence.trustedScan("NEVER") && !ColumnPresence.trustedScan(null),
			"PARTIAL, ERROR, NEVER, unknown: never");

		System.out.println("PASS: ColumnPresenceTest (mark on complete asset, flag required, come-back clears, trusted scan)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
