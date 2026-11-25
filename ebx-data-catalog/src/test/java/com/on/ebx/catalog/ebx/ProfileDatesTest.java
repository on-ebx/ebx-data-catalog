package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * UX-004: the figures of a profile always come with their date, and the screens say how they were obtained. Before,
 * a snapshot written without {@code profiledAt} copied its figures on the column with a null date ("Last profiled:
 * never" next to null rates and history).
 */
public final class ProfileDatesTest
{
	public static void main(final String[] args) throws Exception
	{
		final SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm");
		final Date now = f.parse("2026-10-07 14:30");
		final Date today = f.parse("2026-10-07 00:00");
		final Date earlier = f.parse("2026-10-03 00:00");
		final Date taken = f.parse("2026-10-03 09:15");

		// provenance
		check(ProfileDates.provenance("FULL_SCAN", null, Long.valueOf(10)) == ProfileDates.Provenance.EXACT, "a full scan is exact");
		check(ProfileDates.provenance("SAMPLE", Long.valueOf(251), Long.valueOf(251)) == ProfileDates.Provenance.SAMPLED, "every record read: sampled");
		check(ProfileDates.provenance("SAMPLE", Long.valueOf(500), Long.valueOf(251)) == ProfileDates.Provenance.SAMPLED, "more read than counted: sampled");
		check(ProfileDates.provenance("SAMPLE", Integer.valueOf(100), Long.valueOf(251)) == ProfileDates.Provenance.ESTIMATED, "part read: estimated");
		check(ProfileDates.provenance("SAMPLE", null, null) == ProfileDates.Provenance.SAMPLED, "no counts: same rule as the banner (not fewer than the rows)");
		check(ProfileDates.provenance(null, null, null) == ProfileDates.Provenance.UNKNOWN, "no method recorded: unknown");
		check(ProfileDates.provenance("OTHER", null, null) == ProfileDates.Provenance.UNKNOWN, "an unknown method: unknown");

		// a snapshot without profiledAt gets one
		check(ProfileDates.fillProfiledAt(taken, earlier, now) == taken, "a given time is kept");
		check(ProfileDates.fillProfiledAt(null, today, now).equals(now), "today's snapshot: the creation moment");
		check(ProfileDates.fillProfiledAt(null, null, now).equals(now), "no day: the creation moment");
		check(ProfileDates.fillProfiledAt(null, taken, now).equals(earlier), "an earlier day: the start of that day, not today");

		// what the column records
		check(ProfileDates.measuredAt(taken, earlier) == taken, "profiledAt first");
		check(ProfileDates.measuredAt(null, earlier) == earlier, "else the profile date");
		check(ProfileDates.measuredAt(null, null) == null, "else nothing (the trigger then keeps the column's date)");

		// figures count as a profile
		check(ProfileDates.hasFigures(null, java.math.BigDecimal.ZERO, null), "a null rate of 0 is a figure");
		check(ProfileDates.hasFigures(null, null, java.math.BigDecimal.TEN), "a distinct count");
		check(ProfileDates.hasFigures(taken, null, null), "a date");
		check(!ProfileDates.hasFigures(null, null, null), "nothing: not profiled");
		System.out.println("PASS: ProfileDatesTest (provenance, missing profiling time, column date, figures without a date)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
