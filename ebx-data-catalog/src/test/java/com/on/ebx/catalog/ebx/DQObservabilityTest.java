package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

/** Data quality round 2 (2026-11-26): the maths of data observability (expected range, usual update interval, staleness). */
public final class DQObservabilityTest
{
	public static void main(final String[] pArgs)
	{
		// not enough history: no range
		ok(DQObservability.band(nums(100, 101, 99), BigDecimal.valueOf(3), 5) == null, "learning below the minimum history");
		// stable history: at least 5% around the median
		final BigDecimal[] b = DQObservability.band(nums(1000, 1002, 998, 1001, 999, 1000), BigDecimal.valueOf(3), 5);
		ok(b != null && b[0].intValue() == 950 && b[1].intValue() == 1050, "5% floor around 1000: " + Arrays.toString(b));
		// noisy history: median ± 3 MAD × 1.4826
		final BigDecimal[] n = DQObservability.band(nums(100, 120, 80, 110, 90, 100, 130), BigDecimal.valueOf(3), 5);
		ok(n != null && n[0].intValue() <= 56 && n[1].intValue() >= 144, "noisy band: " + Arrays.toString(n));
		// a wider band after "expected"
		final BigDecimal[] w = DQObservability.band(nums(100, 120, 80, 110, 90, 100, 130), BigDecimal.valueOf(4.5), 5);
		ok(w[1].compareTo(n[1]) > 0, "a wider band after an answer");
		// usual interval: every 5 minutes
		final long t0 = 1800000000000L;
		final List<Date> runs = new ArrayList<Date>();
		for (int i = 0; i < 10; i++)
		{
			runs.add(new Date(t0 + i * 300000L));
		}
		final BigDecimal every = DQObservability.expectedIntervalHours(runs);
		ok(every.subtract(new BigDecimal("0.0833")).abs().compareTo(new BigDecimal("0.001")) < 0, "every 5 minutes: " + every);
		ok("5 minutes".equals(DQObservability.hours(every)), "said as 5 minutes");
		ok(DQObservability.expectedIntervalHours(runs.subList(0, 2)) == null, "two updates teach nothing");
		// stale: 41 days after a 5-minute feed; not stale 7 minutes after
		final Date last = runs.get(9);
		ok(DQObservability.stale(last, every, new Date(last.getTime() + 41L * 86400000L)), "41 days late is stale");
		ok(!DQObservability.stale(last, every, new Date(last.getTime() + 7L * 60000L)), "7 minutes is not");
		// a daily feed: 30 hours is fine, 3 days is stale
		ok(!DQObservability.stale(last, BigDecimal.valueOf(24), new Date(last.getTime() + 30L * 3600000L)), "30 hours on a daily feed");
		ok(DQObservability.stale(last, BigDecimal.valueOf(24), new Date(last.getTime() + 72L * 3600000L)), "3 days on a daily feed");
		// 2026-12-01: a pause older than the watch is not alerted; a pause that starts under the watch is
		final Date firstDay = new Date(last.getTime() + 30L * 86400000L), noLastUpdate = null;
		ok(DQObservability.lateBeforeWatch(true, last, every, null, null, 2d), "first look: whatever is late was late before the watch");
		ok(!DQObservability.lateBeforeWatch(true, noLastUpdate, every, null, null, 2d), "no last update, nothing to say");
		ok(DQObservability.lateBeforeWatch(false, last, every, firstDay, last, 2d), "same pause as at the first look, already late then");
		ok(!DQObservability.lateBeforeWatch(false, new Date(last.getTime() + 40L * 86400000L), every, firstDay, last, 2d), "the data moved since the first look: a new pause");
		ok(!DQObservability.lateBeforeWatch(false, last, BigDecimal.valueOf(24), new Date(last.getTime() + 3600000L), last, 2d), "fresh at the first look: the pause started under the watch");
		ok(!DQObservability.lateBeforeWatch(false, last, every, null, null, 2d), "observed before without a last update: alert");
		ok(!DQObservability.stale(last, BigDecimal.valueOf(24), new Date(last.getTime() + 72L * 3600000L), 3.5d), "tolerance after answers");
		// 2026-12-01: a level that changes for good. Without a confirmed reading the old readings keep the old range for ever (each new
		// day is an anomaly, and an anomaly is left out of the history); the reading a steward confirmed starts the history again.
		final List<BigDecimal> rows = nums(46, 45, 44, 43, 42, 41, 300000, 300000, 300000, 300000, 300000, 300000);
		final List<Boolean> anomalies = flags(false, false, false, false, false, false, false, true, true, true, true, true);
		final List<Boolean> none = flags(false, false, false, false, false, false, false, false, false, false, false, false);
		final List<Boolean> past = flags(true, true, true, true, true, true, true, true, true, true, true, false);
		final BigDecimal[] stuck = DQObservability.band(DQObservability.history(rows, anomalies, none, past), BigDecimal.valueOf(4.5), 5);
		ok(stuck != null && stuck[1].intValue() < 100, "no confirmed reading: the range stays the old one, as measured on an instance");
		final List<Boolean> confirmed = flags(false, false, false, false, false, false, true, false, false, false, false, false);
		final List<BigDecimal> since = DQObservability.history(rows, none, confirmed, past);
		ok(since.size() == 5 && since.get(0).intValue() == 300000, "history starts again at the confirmed reading");
		final BigDecimal[] relearned = DQObservability.band(since, BigDecimal.valueOf(4.5), 5);
		ok(relearned != null && relearned[0].intValue() <= 300000 && relearned[1].intValue() >= 300000, "the new level is the expected one");
		ok(DQObservability.band(DQObservability.history(rows.subList(0, 9), none.subList(0, 9), confirmed.subList(0, 9), past.subList(0, 9)), BigDecimal.valueOf(3), 5) == null,
			"two readings since the confirmed one: learning, no range, so no alert");
		final List<Boolean> today = flags(false, false, false, false, false, false, false, false, false, false, false, true);
		ok(DQObservability.history(rows, none, today, past).isEmpty(), "confirmed today: nothing before it counts");
		System.out.println("PASS: DQObservabilityTest (learning, 5% floor, median ± MAD band, wider band after answers, usual interval, staleness and tolerance)");
	}

	private static List<BigDecimal> nums(final int... pValues)
	{
		final List<BigDecimal> out = new ArrayList<BigDecimal>();
		for (final int v : pValues)
		{
			out.add(BigDecimal.valueOf(v));
		}
		return out;
	}

	private static List<Boolean> flags(final boolean... pValues)
	{
		final List<Boolean> out = new ArrayList<Boolean>();
		for (final boolean v : pValues)
		{
			out.add(Boolean.valueOf(v));
		}
		return out;
	}

	private static void ok(final boolean pCondition, final String pWhat)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhat);
		}
	}
}
