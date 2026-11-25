package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.Date;

import com.on.ebx.catalog.ebx.trigger.ProfileSnapshotTrigger;

/** Audit D-07: the drift check reads a bounded window of a column's history, not all of it. */
public final class ProfileSnapshotHistoryTest
{
	public static void main(final String[] args) throws Exception
	{
		final Date day = new SimpleDateFormat("yyyy-MM-dd").parse("2026-10-06");
		check(ProfileSnapshotTrigger.historyDays() == 400, "default window: 400 days");
		check("./column='12' and date-less-than(./profileDate,'2026-10-06') and date-greater-than(./profileDate,'2025-09-01')".equals(ProfileSnapshotTrigger.historyFilter("12", day, 400)),
			"window of 400 days: " + ProfileSnapshotTrigger.historyFilter("12", day, 400));
		check("./column='12' and date-less-than(./profileDate,'2026-10-06')".equals(ProfileSnapshotTrigger.historyFilter("12", day, 0)), "0 = the whole history, the old predicate");
		check(ProfileSnapshotTrigger.historyFilter("a'b", day, 0).startsWith("./column='a''b' and "), "a quote in the column key is doubled");
		System.setProperty("ebx.catalog.drift.historyDays", "30");
		check(ProfileSnapshotTrigger.historyDays() == 30, "set by property");
		System.setProperty("ebx.catalog.drift.historyDays", "abc");
		check(ProfileSnapshotTrigger.historyDays() == 400, "unreadable: default");
		System.setProperty("ebx.catalog.drift.historyDays", "-3");
		check(ProfileSnapshotTrigger.historyDays() == 0, "negative: no bound");
		System.clearProperty("ebx.catalog.drift.historyDays");
		System.out.println("PASS: ProfileSnapshotHistoryTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
