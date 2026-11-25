package com.on.ebx.catalog.ebx;

import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.ebx.scheduler.PortSlaTask;

/**
 * Lot 26 (2026-09-21): the pure decision behind {@code PortSlaTask} —
 * {@link PortSla#decide} and the once-per-breach dedup rule {@link PortSla#alreadyAlerted} — exercised
 * with plain values, no repository, no {@code Adaptation} fake needed.
 */
public final class PortSlaTest
{
	public static void main(final String[] args) throws Exception
	{
		final Date now = new Date(1_000_000_000_000L);
		final Date fiveMinAgo = new Date(now.getTime() - 5L * 60_000L);
		final Date fiftyFiveMinAgo = new Date(now.getTime() - 55L * 60_000L); // due before late, lead 10% of 60 -> threshold 54min
		final Date sixtyFiveMinAgo = new Date(now.getTime() - 65L * 60_000L); // late (max 60)

		// ------------------------------------------------------------------ not concerned
		check(!decision(PortSla.decide("NATIVE", "ACTIVE", true, null, Integer.valueOf(60), null, null, null, now, 10, 60)),
			"a NATIVE port is never concerned, even without a publication");
		check(!decision(PortSla.decide("TABLE", "PROPOSED", true, sixtyFiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60)),
			"a non-ACTIVE port is never concerned");
		check(!decision(PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, null, null, null, null, now, 10, 60)),
			"no maxLagMinutes configured: not concerned");
		check(!decision(PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(0), null, null, null, now, 10, 60)),
			"maxLagMinutes 0: not concerned");
		check(!decision(PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(-5), null, null, null, now, 10, 60)),
			"a negative maxLagMinutes: not concerned");

		// ------------------------------------------------------------------ on time, well within the lead
		PortSla.Decision d = PortSla.decide("TABLE", "ACTIVE", true, fiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60);
		check(!d.publish && !d.alert, "on time and well within the lead: nothing to do");

		// ------------------------------------------------------------------ due before late (the lead)
		// max 60, lead 10% -> due at age >= 54min; 55min is due but not yet LATE (> 60 required)
		d = PortSla.decide("TABLE", "ACTIVE", true, fiftyFiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60);
		check(d.publish, "due (past the lead threshold) even though not yet late: publish");
		check(!d.alert, "due but not late: no alert yet (alert only fires once actually late)");

		// ------------------------------------------------------------------ late
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60);
		check(d.publish, "late: also due, so publish (autoPublish on, publishable, no retry gap)");
		check(d.alert && "WARNING".equals(d.severity), "late, publishable, last run fine: WARNING alert");

		// ------------------------------------------------------------------ never run
		d = PortSla.decide("TABLE", "ACTIVE", true, null, Integer.valueOf(60), null, null, null, now, 10, 60);
		check(d.publish, "never run is NEVER_RUN, i.e. late: due, so publish");
		check(d.alert && "WARNING".equals(d.severity), "never run: alert too");

		// ------------------------------------------------------------------ opt-out: alert without publish
		d = PortSla.decide("TABLE", "ACTIVE", false, sixtyFiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60);
		check(!d.publish, "autoPublish off: never publish");
		check(d.alert, "autoPublish off does not suppress the alert: the port is still late");

		// ------------------------------------------------------------------ retry gap
		final Date fiveMinutesAgoLaunch = new Date(now.getTime() - 5L * 60_000L); // last auto-launch 5 min ago, retry 60
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), fiveMinutesAgoLaunch, null, null, now, 10, 60);
		check(!d.publish, "within the retry gap since the last automatic launch: do not publish again");
		check(d.alert, "the retry gap does not suppress the alert");
		final Date sixtyOneMinutesAgoLaunch = new Date(now.getTime() - 61L * 60_000L);
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), sixtyOneMinutesAgoLaunch, null, null, now, 10, 60);
		check(d.publish, "past the retry gap: publish again");
		final Date exactlyAtRetry = new Date(now.getTime() - 60L * 60_000L);
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), exactlyAtRetry, null, null, now, 10, 60);
		check(d.publish, "exactly at the retry gap: publish (>=, not >)");

		// ------------------------------------------------------------------ retryMinutes floor
		final Date twoMinutesAgoLaunch = new Date(now.getTime() - 2L * 60_000L);
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), twoMinutesAgoLaunch, null, null, now, 10, 1);
		check(!d.publish, "retryMinutes below the floor (5) is clamped up, so a 2-minute-old launch (< 5) still blocks a retry even though the caller asked for retryMinutes=1");

		// ------------------------------------------------------------------ unpublishable -> CRITICAL alert, no publish
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, "OK", "This port has no target schema configured.", now,
			10, 60);
		check(!d.publish, "a port with a blocking problem is never published");
		check(d.alert && "CRITICAL".equals(d.severity), "a blocking problem escalates the alert to CRITICAL");
		check(d.reason != null && d.reason.contains("This port has no target schema configured."), "the reason names the blocking problem");

		// ------------------------------------------------------------------ failed last run -> CRITICAL
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, "ERROR", null, now, 10, 60);
		check(d.alert && "CRITICAL".equals(d.severity), "the last run having ERRORed escalates the alert to CRITICAL, even though this port is otherwise publishable");
		check(d.publish, "a failed last run does not by itself block a fresh automatic publish");
		// OK and DRY_RUN are not failures
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, "OK", null, now, 10, 60);
		check("WARNING".equals(d.severity), "lastStatus OK is not a failure: WARNING");
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, "DRY_RUN", null, now, 10, 60);
		check("WARNING".equals(d.severity), "lastStatus DRY_RUN is not a failure: WARNING");
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, "", null, now, 10, 60);
		check("WARNING".equals(d.severity), "an empty lastStatus is not a failure: WARNING");
		d = PortSla.decide("TABLE", "ACTIVE", true, sixtyFiveMinAgo, Integer.valueOf(60), null, null, null, now, 10, 60);
		check("WARNING".equals(d.severity), "no lastStatus at all is not a failure: WARNING");

		// ------------------------------------------------------------------ leadPercent clamped to 0..90
		// max 60, lead clamped to 90 -> threshold 6min: an age of 10min is already due even though far from late
		d = PortSla.decide("TABLE", "ACTIVE", true, new Date(now.getTime() - 10L * 60_000L), Integer.valueOf(60), null, null, null, now, 500, 60);
		check(d.publish, "an over-large leadPercent is clamped to 90, not left unbounded");
		// lead clamped to 0 -> threshold = maxLag itself, i.e. only late counts as due
		d = PortSla.decide("TABLE", "ACTIVE", true, fiftyFiveMinAgo, Integer.valueOf(60), null, null, null, now, -20, 60);
		check(!d.publish, "a negative leadPercent is clamped to 0: due only once actually late");

		// ------------------------------------------------------------------ dedup (once per breach)
		final Date publishedAt = new Date(now.getTime() - 100L * 60_000L);
		final Integer lag = Integer.valueOf(60); // the breach started 40 minutes ago
		final Date breachStart = new Date(publishedAt.getTime() + 60L * 60_000L);
		check(!PortSla.alreadyAlerted(null, publishedAt, lag), "no SLA alert raised yet: not already alerted");
		check(!PortSla.alreadyAlerted(null, null, lag), "never published, no SLA alert yet either: not already alerted");
		check(!PortSla.alreadyAlerted(new Date(publishedAt.getTime() - 60_000L), publishedAt, lag), "an SLA alert older than the last publication belongs to a previous breach");
		// seen live: the task launches a publication then raises the alert 0.3 s after that publication's cut-off
		check(!PortSla.alreadyAlerted(new Date(publishedAt.getTime() + 336L), publishedAt, lag),
			"an SLA alert raised right after the last publication, before the next breach started, does not hide that next breach");
		check(PortSla.alreadyAlerted(breachStart, publishedAt, lag), "an SLA alert raised when the breach started covers it");
		check(PortSla.alreadyAlerted(new Date(breachStart.getTime() + 60_000L), publishedAt, lag), "an SLA alert raised during the breach covers it");
		check(PortSla.alreadyAlerted(new Date(publishedAt.getTime() + 60_000L), null, lag), "never published: any existing SLA alert already covers it");

		System.out.println("PASS: PortSla decision (not concerned, due-before-late lead, late, never run, opt-out, retry gap, "
			+ "unpublishable/failed-run CRITICAL escalation) and the once-per-breach dedup rule");

		// ------------------------------------------------------------------ audit D2-11: one read of the SLA alerts per sweep
		final int[] reads = new int[1];
		final PortSlaTask.LatestAlerts latest = new PortSlaTask.LatestAlerts(new PortSlaTask.AlertSource()
		{
			@Override
			public Map<String, Date> mostRecentByPort()
			{
				reads[0]++;
				final Map<String, Date> m = new HashMap<String, Date>();
				m.put("port-1", now);
				return m;
			}
		});
		for (int i = 0; i < 200; i++)
		{
			latest.mostRecent("port-" + i);
		}
		check(reads[0] == 1, "a sweep over 200 ports reads the SLA alerts once, not once per port (reads: " + reads[0] + ")");
		check(now.equals(latest.mostRecent("port-1")) && latest.mostRecent("port-2") == null, "the single read answers each port");

		// the review sweep: pending suggestions' columns are read per chunk of keys, quoted
		final Set<String> keys = new LinkedHashSet<String>();
		for (int i = 0; i < 250; i++)
		{
			keys.add("c" + i);
		}
		keys.add("it's");
		check(TagReviews.columnKeyPredicates(keys, 100).size() == 3, "251 pending columns: 3 requests, not 251 lookups");
		check(TagReviews.columnKeyPredicates(keys, 100).get(2).contains("'it''s'"), "keys are quoted");
		check(TagReviews.columnKeyPredicates(new LinkedHashSet<String>(), 100).isEmpty(), "no pending suggestion: no request");

		// ------------------------------------------------------------------ audit D2-12: stored as a code, rendered in the reader's language
		final String title = CatalogAlerts.code("alert.sla.title.late", "P1");
		check(CatalogAlerts.isCoded(title), "the title is stored as a code");
		check("Output port P1 is late".equals(CatalogAlerts.render(title, Locale.ENGLISH)), "title in English: " + CatalogAlerts.render(title, Locale.ENGLISH));
		check("Le port de sortie P1 est en retard".equals(CatalogAlerts.render(title, Locale.FRENCH)), "title in French: " + CatalogAlerts.render(title, Locale.FRENCH));
		final String message = PortSlaTask.messageLines("Sales", "SALES", "P1", sixtyFiveMinAgo, Integer.valueOf(60), now, null, null, false, null);
		check(message.length() < 4000, "the coded message fits the column");
		final String en = CatalogAlerts.render(message, Locale.ENGLISH);
		final String fr = CatalogAlerts.render(message, Locale.FRENCH);
		check(en.contains("Sales (SALES), output port P1.") && en.contains("1 hour(s) ago") && en.contains("Maximum lag: 60 minute(s)")
			&& en.contains("No automatic publication was launched."), "message in English: " + en);
		check(fr.contains("port de sortie P1.") && fr.contains("il y a 1 heure(s)") && fr.contains("D\u00e9lai maximal : 60 minute(s)")
			&& fr.contains("Aucune publication automatique n'a \u00e9t\u00e9 lanc\u00e9e."), "message in French: " + fr);
		check(CatalogAlerts.render(PortSlaTask.messageLines(null, null, "P1", null, Integer.valueOf(60), now, "no\"quote'", null, true, null), Locale.FRENCH)
			.contains("Jamais publi\u00e9"), "a never-published port renders in French");
		// an alert stored as plain text by an earlier build is shown as it is
		final String old = "Output port P9 is late. Maximum lag: 60 minute(s).";
		check(old.equals(CatalogAlerts.render(old, Locale.FRENCH)) && old.equals(CatalogAlerts.render(old, Locale.ENGLISH)), "an old text alert renders as stored");
		check(CatalogAlerts.render(null, Locale.FRENCH) == null, "null stays null");
		check(!CatalogAlerts.isCoded(old), "a plain text is not mistaken for a code");
	}

	private static boolean decision(final PortSla.Decision pDecision)
	{
		return pDecision.publish || pDecision.alert;
	}

	static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
