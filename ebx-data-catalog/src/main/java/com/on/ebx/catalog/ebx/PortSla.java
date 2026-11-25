package com.on.ebx.catalog.ebx;

import java.util.Date;

/**
 * Lot 26 (2026-09-21): the pure decision behind {@code PortSlaTask} — whether an
 * output port should be republished and/or alerted on, at one point in time. No EBX type appears here
 * (no {@code Adaptation}, no repository): the task reads the plain values off the port and this class
 * only reasons about them, so {@code PortSlaTest} exercises every branch without a live instance.
 * <p>
 * {@code late} reuses {@link OutputPorts#freshness(String, Date, Integer, Date)} rather than
 * duplicating its rules. {@code due} adds a lead: a port becomes due for a proactive publication once
 * its age reaches {@code maxLagMinutes * (100 - leadPercent) / 100}, before it is actually late.
 */
public final class PortSla
{
	private PortSla()
	{
	}

	/** Default lead (percent of the max lag) before a port is due for a proactive republish. */
	public static final int DEFAULT_LEAD_PERCENT = 10;
	/** Default minimum gap (minutes) between two automatic launches of the same port. */
	public static final int DEFAULT_RETRY_MINUTES = 60;
	/** {@code retryMinutes} is never allowed under this, so a misconfigured 0 or negative value cannot cause a launch storm. */
	public static final int MIN_RETRY_MINUTES = 5;

	public static final class Decision
	{
		public final boolean publish;
		public final boolean alert;
		/** {@code WARNING} or {@code CRITICAL}; null when {@link #alert} is false. */
		public final String severity;
		/** One English sentence stating the facts (age, maximum, what was done), for the execution report. */
		public final String reason;

		Decision(final boolean pPublish, final boolean pAlert, final String pSeverity, final String pReason)
		{
			this.publish = pPublish;
			this.alert = pAlert;
			this.severity = pSeverity;
			this.reason = pReason;
		}
	}

	/**
	 * @param kind NATIVE never republishes (nothing to publish) and never alerts (EBX itself is always current).
	 * @param status only an ACTIVE port is swept.
	 * @param autoPublish whether this port opted into automatic republishing.
	 * @param lastPublishedAt last successful publication cut-off, or null when the port was never published.
	 * @param maxLagMinutes the port's configured maximum lag; null or &lt;= 0 means freshness is not checked.
	 * @param slaLaunchedAt when the task itself last launched a publication for this port (null: never).
	 * @param lastStatus the port's {@code lastStatus} ({@code OK|ERROR|DRY_RUN|TRUNCATED}, or empty/null; a TRUNCATED run is not clean either: it counts as failed for the severity of a late alert).
	 * @param problem why the port cannot be published ({@code OutputPorts.problem}), or null when it can.
	 * @param now the instant the sweep runs at.
	 * @param leadPercent percent of the max lag to trigger a proactive publish before the port is actually late; clamped to 0..90.
	 * @param retryMinutes minimum gap between two automatic launches of the same port; never less than {@link #MIN_RETRY_MINUTES}.
	 */
	public static Decision decide(final String kind, final String status, final boolean autoPublish, final Date lastPublishedAt,
		final Integer maxLagMinutes, final Date slaLaunchedAt, final String lastStatus, final String problem, final Date now, final int leadPercent,
		final int retryMinutes)
	{
		if ("NATIVE".equals(kind))
		{
			return new Decision(false, false, null, "NATIVE port: EBX itself, nothing to publish, not checked.");
		}
		if (!"ACTIVE".equals(status))
		{
			return new Decision(false, false, null, "Port status is " + (status == null ? "unset" : status) + ", not ACTIVE: not checked.");
		}
		if (maxLagMinutes == null || maxLagMinutes.intValue() <= 0)
		{
			return new Decision(false, false, null, "No maximum lag configured: freshness is not checked for this port.");
		}

		final Date effectiveNow = now == null ? new Date() : now;
		final int lead = Math.max(0, Math.min(90, leadPercent));
		final int retry = Math.max(PortSla.MIN_RETRY_MINUTES, retryMinutes);

		final String freshness = OutputPorts.freshness(kind, lastPublishedAt, maxLagMinutes, effectiveNow);
		final boolean late = "LATE".equals(freshness) || "NEVER_RUN".equals(freshness);
		final long maxLagMs = maxLagMinutes.longValue() * 60000L;
		final long thresholdMs = maxLagMs * (100 - lead) / 100;
		final long ageMs = lastPublishedAt == null ? Long.MAX_VALUE : effectiveNow.getTime() - lastPublishedAt.getTime();
		final boolean due = late || ageMs >= thresholdMs;

		final boolean canPublish = problem == null;
		final boolean retryOk = slaLaunchedAt == null || effectiveNow.getTime() - slaLaunchedAt.getTime() >= retry * 60000L;
		final boolean publish = autoPublish && due && canPublish && retryOk;

		final boolean alert = late;
		String severity = null;
		if (alert)
		{
			final boolean lastRunFailed = lastStatus != null && !lastStatus.trim().isEmpty() && !"OK".equals(lastStatus) && !"DRY_RUN".equals(lastStatus);
			severity = !canPublish || lastRunFailed ? "CRITICAL" : "WARNING";
		}

		final String reason = PortSla.reason(lastPublishedAt, maxLagMinutes, ageMs, due, publish, autoPublish, canPublish, problem, retryOk, alert, severity);
		return new Decision(publish, alert, severity, reason);
	}

	private static String reason(final Date pLastPublishedAt, final Integer pMaxLagMinutes, final long pAgeMs, final boolean pDue,
		final boolean pPublish, final boolean pAutoPublish, final boolean pCanPublish, final String pProblem, final boolean pRetryOk, final boolean pAlert,
		final String pSeverity)
	{
		final StringBuilder r = new StringBuilder();
		if (pLastPublishedAt == null)
		{
			r.append("Never published (maximum lag ").append(pMaxLagMinutes).append(" minute(s)).");
		}
		else
		{
			r.append("Age ").append(pAgeMs / 60000L).append(" minute(s) (maximum ").append(pMaxLagMinutes).append(").");
		}
		if (!pDue)
		{
			r.append(" Within the lead time: nothing to do.");
		}
		else if (pPublish)
		{
			r.append(" Automatic publication due.");
		}
		else if (!pAutoPublish)
		{
			r.append(" Automatic publication is off (autoPublish=false).");
		}
		else if (!pCanPublish)
		{
			r.append(" Cannot be published: ").append(pProblem);
		}
		else if (!pRetryOk)
		{
			r.append(" An automatic publication was already launched recently: waiting out the retry gap.");
		}
		if (pAlert)
		{
			r.append(' ').append(pSeverity).append(" alert due (raised once per breach).");
		}
		return r.toString();
	}

	/**
	 * Once-per-breach rule: a new SLA alert for a port is skipped when one already covers the current
	 * breach — an existing SLA alert of this port created once the breach had started, that is at or
	 * after {@code lastPublishedAt + maxLagMinutes}; for a port never published, any SLA alert of this
	 * port at all. {@code mostRecentSlaAlertAt} is the {@code createdAt} of the most recent {@code SLA}
	 * alert of the port (null: none yet); checking only that one is equivalent to checking them all. A
	 * publication re-arms the alert: it moves the start of the next breach past every existing alert.
	 * The reference is the start of the breach, not {@code lastPublishedAt} itself: the task raises the
	 * alert right after launching a publication whose cut-off is that same second, so an alert "later
	 * than the last publication" would hide the next breach of the port (seen live).
	 */
	public static boolean alreadyAlerted(final Date mostRecentSlaAlertAt, final Date lastPublishedAt, final Integer maxLagMinutes)
	{
		if (mostRecentSlaAlertAt == null)
		{
			return false;
		}
		if (lastPublishedAt == null)
		{
			return true;
		}
		final long lagMs = maxLagMinutes == null ? 0L : Math.max(0L, maxLagMinutes.longValue()) * 60000L;
		return mostRecentSlaAlertAt.getTime() >= lastPublishedAt.getTime() + lagMs;
	}
}
