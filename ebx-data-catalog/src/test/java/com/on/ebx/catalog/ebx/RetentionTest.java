package com.on.ebx.catalog.ebx;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** Audit D-08: nothing is deleted unless an age is set; what a table may lose is decided on values, not on a predicate. */
public final class RetentionTest
{
	private static final long DAY = 86400000L;

	public static void main(final String[] args)
	{
		final Date now = new Date();

		// off by default, whatever else is set
		final Properties off = new Properties();
		check(!new Retention.Policy(off).isEnabled(), "no property: nothing is purged");
		off.setProperty("ebx.catalog.retention.days", "0");
		check(!new Retention.Policy(off).isEnabled(), "days = 0: nothing is purged");
		off.setProperty("ebx.catalog.retention.days", "");
		check(!new Retention.Policy(off).isEnabled(), "blank: nothing is purged");
		off.setProperty("ebx.catalog.retention.batchSize", "10");
		off.setProperty("ebx.catalog.retention.keepProfileSnapshots", "5");
		check(!new Retention.Policy(off).isEnabled(), "tuning properties alone do not turn it on");
		final Properties junk = new Properties();
		junk.setProperty("ebx.catalog.retention.days", "abc");
		check(!new Retention.Policy(junk).isEnabled(), "an unreadable general age keeps everything");
		junk.setProperty("ebx.catalog.retention.days", "-5");
		check(!new Retention.Policy(junk).isEnabled(), "a negative general age keeps everything");

		// general age: five tables, TagSuggestion is not one of them
		final Properties general = new Properties();
		general.setProperty("ebx.catalog.retention.days", "180");
		final Retention.Policy policy = new Retention.Policy(general);
		check(policy.isEnabled() && policy.targets.size() == 5, "the general age turns on the five tables, got " + policy.targets.size());
		final Map<String, Retention.Target> byName = new HashMap<String, Retention.Target>();
		for (final Retention.Target t : policy.targets)
		{
			byName.put(t.name, t);
			check(t.days == 180, t.name + " takes the general age");
		}
		check(!byName.containsKey("TagSuggestion"), "TagSuggestion is never purged");
		check(policy.keepSnapshots == 90 && !policy.keepRaised, "default snapshots kept per column: 90");
		check(policy.intervalMinutes == 360 && policy.batchSize == 500 && policy.maxRowsPerPass == 50000, "default pacing");

		// per-table overrides
		general.setProperty("ebx.catalog.retention.alertDays", "30");
		general.setProperty("ebx.catalog.retention.runDays", "0");
		general.setProperty("ebx.catalog.retention.columnSampleDays", "x");
		final Retention.Policy mixed = new Retention.Policy(general);
		final Map<String, Retention.Target> m = new HashMap<String, Retention.Target>();
		for (final Retention.Target t : mixed.targets) m.put(t.name, t);
		check(m.get("Alert").days == 30, "a table age overrides the general one");
		check(!m.containsKey("Run"), "0 keeps that table for ever");
		check(!m.containsKey("ColumnSample") && mixed.unreadable.size() == 1, "an unreadable table age keeps that table and is reported: " + mixed.unreadable);
		check(m.get("ProfileSnapshot").days == 180 && m.size() == 3, "the others keep the general age");

		// a table age alone turns that table on
		final Properties only = new Properties();
		only.setProperty("ebx.catalog.retention.termSuggestionDays", "14");
		final Retention.Policy single = new Retention.Policy(only);
		check(single.targets.size() == 1 && "TermSuggestion".equals(single.targets.get(0).name) && single.targets.get(0).days == 14, "one table switched on by its own age");

		// snapshots kept per column have a floor
		final Properties low = new Properties();
		low.setProperty("ebx.catalog.retention.days", "10");
		low.setProperty("ebx.catalog.retention.keepProfileSnapshots", "3");
		final Retention.Policy floor = new Retention.Policy(low);
		check(floor.keepSnapshots == 30 && floor.keepRaised, "fewer than 30 snapshots per column is raised to 30");
		low.setProperty("ebx.catalog.retention.keepProfileSnapshots", "200");
		check(new Retention.Policy(low).keepSnapshots == 200, "more is honoured");

		// batches
		final Properties paced = new Properties();
		paced.setProperty("ebx.catalog.retention.days", "1");
		paced.setProperty("ebx.catalog.retention.batchSize", "100");
		paced.setProperty("ebx.catalog.retention.maxRowsPerPass", "250");
		final Retention.Policy p = new Retention.Policy(paced);
		check(p.nextBatch(0, -1) == 100 && p.nextBatch(100, 100) == 100 && p.nextBatch(200, 100) == 50, "batches are bounded by the pass limit");
		check(p.nextBatch(250, 50) == 0 && p.nextBatch(100, 40) == 0, "a short batch or a spent pass ends the table");
		paced.setProperty("ebx.catalog.retention.batchSize", "999999");
		check(new Retention.Policy(paced).batchSize == Retention.MAX_BATCH_SIZE, "the batch size is capped");

		// what a row needs to go
		final Date old = new Date(now.getTime() - 200 * DAY), recent = new Date(now.getTime() - 10 * DAY);
		final Retention.Target run = byName.get("Run");
		check(run.mayDelete(old, "COMPLETE", null, now) && run.mayDelete(old, "FAIL", null, now) && run.mayDelete(old, "ABORT", null, now), "an old finished run goes");
		check(!run.mayDelete(old, "RUNNING", null, now) && !run.mayDelete(old, "OTHER", null, now) && !run.mayDelete(old, null, null, now), "a running or unknown run never goes");
		check(!run.mayDelete(recent, "COMPLETE", null, now) && !run.mayDelete(null, "COMPLETE", null, now), "a recent run, or one with no end date, stays");
		final Retention.Target alert = byName.get("Alert");
		check(alert.mayDelete(old, "ACKNOWLEDGED", "DRIFT", now), "an old acknowledged alert goes");
		check(!alert.mayDelete(old, "ACKNOWLEDGED", "SLA", now), "an SLA alert never goes (the sweep reads the latest)");
		for (final String open : new String[] { "NEW", "DISPATCHED", "SENT", "FAILED" })
		{
			check(!alert.mayDelete(old, open, "DRIFT", now), "an alert " + open + " is open work and stays");
		}
		final Retention.Target term = byName.get("TermSuggestion");
		check(term.mayDelete(old, "SUPERSEDED", null, now), "an old superseded term suggestion goes");
		for (final String kept : new String[] { "PENDING", "ACCEPTED", "REJECTED" })
		{
			check(!term.mayDelete(old, kept, null, now), "a " + kept + " term suggestion is read and stays");
		}
		final Retention.Target sample = byName.get("ColumnSample");
		check(sample.mayDelete(old, "true", null, now) && !sample.mayDelete(old, "false", null, now) && !sample.mayDelete(old, null, null, now), "only a processed sample goes");

		// snapshots: rank and age together
		check(!Retention.snapshotMayGo(90, old, now, 180, 90), "the 90th of 90 kept stays whatever its age");
		check(Retention.snapshotMayGo(91, old, now, 180, 90), "beyond the newest 90 and old: goes");
		check(!Retention.snapshotMayGo(91, recent, now, 180, 90), "beyond the newest 90 but recent: stays");
		check(!Retention.snapshotMayGo(500, null, now, 180, 90), "no date: stays");
		check(!Retention.snapshotMayGo(1, old, now, 180, 90), "the newest is never deleted, however old");

		// predicates select only what the Java check would also accept
		final String predicate = run.predicate(now);
		check(predicate.startsWith("date-less-than(./endedAt,'") && predicate.contains("(./status='COMPLETE' or ./status='FAIL' or ./status='ABORT')"), "run predicate: " + predicate);
		check(alert.predicate(now).contains("./status='ACKNOWLEDGED' and not(./kind='SLA')"), "alert predicate: " + alert.predicate(now));
		System.out.println("PASS: RetentionTest (off by default, per-table ages, floor of 30 snapshots per column, open and read rows never deleted)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
