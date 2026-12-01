package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * Deletes, by age, the rows the catalog accumulates about its own activity and that nothing reads once they are old.
 * <p>
 * <b>Off unless asked for.</b> Nothing is deleted while {@code ebx.catalog.retention.days} is unset or 0 and no
 * per-table age is set: how long history is kept is a decision of whoever operates the instance.
 * <p>
 * When it is on, the purge is one daemon task of the module (started at repository startup, stopped with it by
 * {@link CatalogModuleRegistration}), never work done on the thread of a user or a scan. A pass goes through the
 * tables below in turn, reads what may go (bounded per table and per pass), and deletes it a bounded batch per
 * transaction, pausing between batches; a backlog of millions of rows is absorbed over several passes.
 * <p>
 * Tables, and why each is safe to purge by age:
 * <ul>
 * <li>{@code ProfileSnapshot}: daily figures of a column. Only the snapshots <i>beyond the newest N of each column</i>
 * ({@code keepProfileSnapshots}, default 90, never below 30) <i>and</i> older than the age are deleted. The newest ones are
 * what the drift check (it compares a snapshot with the 7 before it), the sparkline of the column (30) and the evidence of
 * an alert (30) read, whatever their age: a column profiled rarely keeps its last N snapshots for ever.</li>
 * <li>{@code Run}, finished ones only ({@code COMPLETE}, {@code FAIL}, {@code ABORT}, by {@code endedAt}), and only when no
 * {@code LineageEdge} still names it as its last run: a {@code RUNNING} run is never deleted, and an edge's pointer never
 * dangles. The run's lineage snapshot is a column of the same row. A job's own "last run" figures are copied on the job and
 * do not depend on older runs.</li>
 * <li>{@code Alert}, acknowledged ones only (by {@code acknowledgedAt}) and never an {@code SLA} alert: the port SLA sweep reads
 * the most recent one of a port to raise a breach once. An alert that is new, dispatched, sent or failed is open work.</li>
 * <li>{@code TermSuggestion}, {@code SUPERSEDED} ones only: replaced by another term, they are read by nothing (a pending,
 * accepted or rejected suggestion is read by the reviews and by the "already rejected" memory of the matching).</li>
 * <li>{@code ColumnSample}, processed ones only: the values were blanked once the classification had read them; what is left is
 * a summary.</li>
 * <li>{@code AssetAuditLog}, by {@code changedAt}: the change log of the main asset fields, one row per created or changed
 * asset. No screen reads it; an administrator reads the table. Nothing refers to a row of it.</li>
 * <li>{@code DQIssue}, closed tickets only, and only when no {@code Alert} still names the ticket ({@code Alert.dqIssue}): an alert
 * that is still open keeps its ticket, as an edge keeps its run.</li>
 * <li>{@code AutomationRun}, by {@code firedAt}: the automation log, one row per firing of a rule, read by nothing once it is old.</li>
 * <li>{@code Alert} of kind {@code AUTOMATION}, by {@code createdAt}, acknowledged or not ({@code automationAlertDays}): the
 * notification of one firing of a rule. It has a new key at every firing, so nothing reads an old one to raise the next.</li>
 * </ul>
 * <b>Two groups of tables, two general ages.</b> {@code ebx.catalog.retention.days} is the general age of the five tables the
 * purge has always covered (ProfileSnapshot, Run, Alert, TermSuggestion, ColumnSample). The tables of data quality and of the
 * catalog's own activity (DQRuleRun, DQScoreSnapshot, AssetVolumeSnapshot, DQIssue, PipelineGateCheck, AssetView, AssetAuditLog,
 * AutomationRun and the AUTOMATION alerts) came later: an instance that had set the general age before must not start deleting its
 * closed tickets and its quality history at an upgrade. They take {@code ebx.catalog.retention.activityDays}, or their own
 * per-table age, and nothing else: unset, they are kept for ever.
 * Deliberately left alone: {@code TagSuggestion}. Every status of it is read: pending is an open review, accepted and applied
 * are the classification in place shown by the review, rejected is the memory that stops the same tag being proposed again at
 * a similar confidence. Deleting any would change a classification or an open review.
 */
public final class Retention
{
	/** The general age, in days; unset or 0 keeps every table that has no age of its own. */
	static final String DAYS_PROPERTY = "ebx.catalog.retention.days";
	/** Per-table ages ({@code <prefix>profileSnapshotDays}...): default the general one of its group; 0 keeps that table for ever; a set value turns that table on alone. */
	static final String PREFIX = "ebx.catalog.retention.";
	/** The general age of the data quality and activity tables (see the class comment); unset or 0 keeps each of them that has no age of its own. */
	static final String ACTIVITY_DAYS_PROPERTY = Retention.PREFIX + "activityDays";
	/** Snapshots kept per column whatever their age. */
	static final String KEEP_SNAPSHOTS_PROPERTY = Retention.PREFIX + "keepProfileSnapshots";

	static final int DEFAULT_KEEP_SNAPSHOTS = 90;
	/** The longest history a screen draws (30), so that no picture ever loses a point to the purge. */
	static final int MIN_KEEP_SNAPSHOTS = 30;
	static final int DEFAULT_INTERVAL_MINUTES = 360;
	static final int DEFAULT_BATCH_SIZE = 500;
	static final int MAX_BATCH_SIZE = 5000;
	static final int DEFAULT_MAX_ROWS_PER_PASS = 50000;
	/** The first pass waits for the repository to be done starting. */
	static final int FIRST_PASS_DELAY_MINUTES = 10;
	static final long PAUSE_BETWEEN_BATCHES_MS = 100L;

	static final List<String> CLOSED_ISSUE_STATUSES = Collections.unmodifiableList(java.util.Arrays.asList("RESOLVED", "WONT_FIX"));
	static final List<String> FINISHED_RUN_STATUSES = Collections.unmodifiableList(java.util.Arrays.asList("COMPLETE", "FAIL", "ABORT"));

	static final BackgroundWork WORK = new BackgroundWork("data-catalog-retention");

	/** Set once EBX has refused the age predicate: the passes then read the table sorted by date instead. */
	private static volatile boolean predicateRefused;

	private Retention()
	{
	}

	/** One table to purge: which rows are candidates, and from which age. */
	static final class Target
	{
		final String name;
		final Path table;
		final Path dateField;
		/** XPath restriction on top of the age; null when every old row is a candidate. */
		final String restriction;
		/** Field re-checked in Java on each row before it is deleted; null when none. */
		final Path statusField;
		/** The values {@link #statusField} must have; a row without a value is never deleted. */
		final List<String> statuses;
		/** Rows whose {@link #excludeField} has this value are never deleted; null field when none. */
		final Path excludeField;
		final String excludeValue;
		/** True for the history tables: the rank of the row among the rows of its group (newest first) decides, not only its age. */
		final boolean ranked;
		/** The fields that make a group of ranked rows (the column of a profile snapshot, the rule of a run...). */
		Path[] groupFields;
		/** A row that a row of {@link #refTable} still names in {@link #refField} is kept (a run named by an edge, a ticket named by an alert); null when nothing refers to the table. */
		Path refTable;
		Path refField;
		final int days;

		Target(final String pName, final Path pTable, final Path pDateField, final String pRestriction, final Path pStatusField, final List<String> pStatuses,
			final Path pExcludeField, final String pExcludeValue, final boolean pRanked, final int pDays)
		{
			this.name = pName;
			this.table = pTable;
			this.dateField = pDateField;
			this.restriction = pRestriction;
			this.statusField = pStatusField;
			this.statuses = pStatuses;
			this.excludeField = pExcludeField;
			this.excludeValue = pExcludeValue;
			this.ranked = pRanked;
			this.days = pDays;
		}

		Target withDays(final int pDays)
		{
			return new Target(this.name, this.table, this.dateField, this.restriction, this.statusField, this.statuses, this.excludeField, this.excludeValue, this.ranked,
				pDays).groupedBy(this.groupFields).keptWhileNamedBy(this.refTable, this.refField);
		}

		/** The rows of this table that a row of {@code pTable} names in {@code pField} are never deleted. */
		Target keptWhileNamedBy(final Path pTable, final Path pField)
		{
			this.refTable = pTable;
			this.refField = pField;
			return this;
		}

		Target groupedBy(final Path... pFields)
		{
			this.groupFields = pFields;
			return this;
		}

		Date limit(final Date pNow)
		{
			return new Date(pNow.getTime() - this.days * 86400000L);
		}

		/** The rows of this table a pass may delete, as an XPath predicate. */
		String predicate(final Date pNow)
		{
			final String age = "date-less-than(" + this.dateField.format() + ",'" + Retention.dateTime(this.limit(pNow)) + "')";
			return this.restriction == null ? age : age + " and (" + this.restriction + ")";
		}

		/**
		 * The same rule, decided on the values of one row. The predicate selects; this decides: a row is deleted only if both
		 * agree, so that no reading of the predicate by EBX can ever delete a row that is too young, still open or still running.
		 */
		boolean mayDelete(final Date pRowDate, final String pRowStatus, final String pRowExcluded, final Date pNow)
		{
			if (pRowDate == null || !pRowDate.before(this.limit(pNow)))
			{
				return false;
			}
			if (this.excludeField != null && this.excludeValue.equals(pRowExcluded))
			{
				return false;
			}
			if (this.statusField == null)
			{
				return true;
			}
			return pRowStatus != null && this.statuses.contains(pRowStatus);
		}
	}

	/**
	 * A snapshot goes when it is not among the newest {@code pKeep} of its column (rank 1 = newest) and is older than the age.
	 * The two conditions together: an old snapshot of a column with few snapshots stays, a recent one never goes.
	 */
	static boolean snapshotMayGo(final int pRank, final Date pProfileDate, final Date pNow, final int pDays, final int pKeep)
	{
		return pRank > pKeep && pProfileDate != null && pProfileDate.before(new Date(pNow.getTime() - pDays * 86400000L));
	}

	/** What a pass does, read from the JVM properties; no EBX type is needed, so that it can be decided and tested on its own. */
	static final class Policy
	{
		final int days;
		/** The general age of the data quality and activity tables; 0 when unset. */
		final int activityDays;
		final int intervalMinutes;
		final int batchSize;
		final int maxRowsPerPass;
		final int keepSnapshots;
		/** True when the configured number of snapshots to keep was below the floor and was raised. */
		final boolean keepRaised;
		final List<Target> targets = new ArrayList<Target>();
		/** Per-table ages that were set to something unreadable; their tables are kept, and the startup log says so. */
		final List<String> unreadable = new ArrayList<String>();
		/** The tables no age applies to: kept for ever, and named in the startup log. */
		final List<String> kept = new ArrayList<String>();

		Policy(final Properties pProperties)
		{
			this.days = Policy.intOf(pProperties, Retention.DAYS_PROPERTY, 0, 0);
			this.activityDays = Policy.intOf(pProperties, Retention.ACTIVITY_DAYS_PROPERTY, 0, 0);
			this.intervalMinutes = Math.max(1, Policy.intOf(pProperties, Retention.PREFIX + "intervalMinutes", Retention.DEFAULT_INTERVAL_MINUTES, Retention.DEFAULT_INTERVAL_MINUTES));
			this.batchSize = Math.min(Retention.MAX_BATCH_SIZE,
				Math.max(1, Policy.intOf(pProperties, Retention.PREFIX + "batchSize", Retention.DEFAULT_BATCH_SIZE, Retention.DEFAULT_BATCH_SIZE)));
			this.maxRowsPerPass = Math.max(this.batchSize,
				Policy.intOf(pProperties, Retention.PREFIX + "maxRowsPerPass", Retention.DEFAULT_MAX_ROWS_PER_PASS, Retention.DEFAULT_MAX_ROWS_PER_PASS));
			final int keep = Policy.intOf(pProperties, Retention.KEEP_SNAPSHOTS_PROPERTY, Retention.DEFAULT_KEEP_SNAPSHOTS, Retention.DEFAULT_KEEP_SNAPSHOTS);
			this.keepRaised = keep < Retention.MIN_KEEP_SNAPSHOTS;
			this.keepSnapshots = Math.max(Retention.MIN_KEEP_SNAPSHOTS, keep);
			this.add(pProperties, "profileSnapshotDays", this.days, new Target("ProfileSnapshot", CatalogPaths.PROFILE_SNAPSHOT, CatalogPaths.ProfileSnapshot.PROFILE_DATE, null, null, null,
				null, null, true, 0).groupedBy(CatalogPaths.ProfileSnapshot.COLUMN));
			this.add(pProperties, "runDays", this.days, new Target("Run", CatalogPaths.RUN, CatalogPaths.Run.ENDED_AT, Policy.anyOf("./status", Retention.FINISHED_RUN_STATUSES),
				CatalogPaths.Run.STATUS, Retention.FINISHED_RUN_STATUSES, null, null, false, 0).keptWhileNamedBy(CatalogPaths.LINEAGE_EDGE, CatalogPaths.LineageEdge.RUN));
			this.add(pProperties, "alertDays", this.days, new Target("Alert", CatalogPaths.ALERT, CatalogPaths.Alert.ACKNOWLEDGED_AT, "./status='ACKNOWLEDGED' and not(./kind='SLA')",
				CatalogPaths.Alert.STATUS, Collections.singletonList("ACKNOWLEDGED"), CatalogPaths.Alert.KIND, "SLA", false, 0));
			this.add(pProperties, "termSuggestionDays", this.days, new Target("TermSuggestion", CatalogPaths.TERM_SUGGESTION, CatalogPaths.TermSuggestion.SUGGESTED_AT,
				"./status='SUPERSEDED'", CatalogPaths.TermSuggestion.STATUS, Collections.singletonList("SUPERSEDED"), null, null, false, 0));
			this.add(pProperties, "columnSampleDays", this.days, new Target("ColumnSample", CatalogPaths.COLUMN_SAMPLE, CatalogPaths.ColumnSample.SAMPLED_AT, "./processed=true",
				CatalogPaths.ColumnSample.PROCESSED, Collections.singletonList("true"), null, null, false, 0));
			// 2026-11-30: the data quality history and the page-view log. The history tables keep the newest N rows of
			// each rule, scope or asset whatever their age (keepProfileSnapshots, never below 30): sparklines, trends and the volume
			// band read them. 2026-12-01: these tables take the activity age (or their own), never the general one: see the class comment.
			this.add(pProperties, "dqRuleRunDays", this.activityDays, new Target("DQRuleRun", CatalogPaths.DQ_RULE_RUN, CatalogPaths.DQRuleRun.EXECUTED_AT, null, null, null, null, null,
				true, 0).groupedBy(CatalogPaths.DQRuleRun.OCCURRENCE));
			this.add(pProperties, "dqScoreSnapshotDays", this.activityDays, new Target("DQScoreSnapshot", CatalogPaths.DQ_SCORE_SNAPSHOT, CatalogPaths.DQScoreSnapshot.DAY, null, null,
				null, null, null, true, 0).groupedBy(CatalogPaths.DQScoreSnapshot.SCOPE, CatalogPaths.DQScoreSnapshot.SCOPE_KEY));
			this.add(pProperties, "assetVolumeSnapshotDays", this.activityDays, new Target("AssetVolumeSnapshot", CatalogPaths.ASSET_VOLUME_SNAPSHOT, CatalogPaths.AssetVolumeSnapshot.DAY,
				null, null, null, null, null, true, 0).groupedBy(CatalogPaths.AssetVolumeSnapshot.ASSET));
			// closed tickets only (resolved or accepted), by the date they were closed; an open ticket is never deleted, nor one an alert still names
			this.add(pProperties, "dqIssueDays", this.activityDays, new Target("DQIssue", CatalogPaths.DQ_ISSUE, CatalogPaths.DQIssue.RESOLVED_AT,
				Policy.anyOf("./status", Retention.CLOSED_ISSUE_STATUSES), CatalogPaths.DQIssue.STATUS, Retention.CLOSED_ISSUE_STATUSES, null, null, false, 0)
					.keptWhileNamedBy(CatalogPaths.ALERT, CatalogPaths.Alert.DQ_ISSUE));
			this.add(pProperties, "pipelineGateCheckDays", this.activityDays, new Target("PipelineGateCheck", CatalogPaths.PIPELINE_GATE_CHECK, CatalogPaths.PipelineGateCheck.CHECKED_AT,
				null, null, null, null, null, false, 0));
			this.add(pProperties, "assetViewDays", this.activityDays, new Target("AssetView", CatalogPaths.ASSET_VIEW, CatalogPaths.AssetView.VIEWED_AT, null, null, null, null, null, false, 0));
			// second review of #16: the asset change log grows by one row per created or changed asset and nothing rereads an old row
			this.add(pProperties, "assetAuditLogDays", this.activityDays, new Target("AssetAuditLog", CatalogPaths.ASSET_AUDIT_LOG, CatalogPaths.AssetAuditLog.CHANGED_AT, null, null, null,
				null, null, false, 0));
			// 2026-12-01: the automation log (one row per firing of a rule) and the notification of each firing (an alert with a key of its
			// own, so never found again by a later firing), acknowledged or not
			this.add(pProperties, "automationRunDays", this.activityDays, new Target("AutomationRun", CatalogPaths.AUTOMATION_RUN, CatalogPaths.AutomationRun.FIRED_AT, null, null, null,
				null, null, false, 0));
			this.add(pProperties, "automationAlertDays", this.activityDays, new Target("AutomationAlert", CatalogPaths.ALERT, CatalogPaths.Alert.CREATED_AT, "./kind='AUTOMATION'",
				CatalogPaths.Alert.KIND, Collections.singletonList("AUTOMATION"), null, null, false, 0));
		}

		/** {@code pGroupDays}: the general age of the table's group ({@link #days} or {@link #activityDays}), its age when it has none of its own. */
		private void add(final Properties pProperties, final String pKey, final int pGroupDays, final Target pTemplate)
		{
			final String raw = pProperties.getProperty(Retention.PREFIX + pKey);
			// An age that cannot be read keeps the table: a typing mistake must not delete at the general age what its author meant to keep longer.
			final int tableDays = Policy.intOf(pProperties, Retention.PREFIX + pKey, pGroupDays, 0);
			if (tableDays == 0 && raw != null && !raw.trim().isEmpty() && !"0".equals(raw.trim()))
			{
				this.unreadable.add(Retention.PREFIX + pKey + "=" + raw.trim());
			}
			if (tableDays > 0)
			{
				this.targets.add(pTemplate.withDays(tableDays));
			}
			else
			{
				this.kept.add(pTemplate.name);
			}
		}

		boolean isEnabled()
		{
			return !this.targets.isEmpty();
		}

		/**
		 * The size of the next batch of a table within one pass, 0 when the pass is done with that table: either the previous batch
		 * came back short (nothing old is left) or the pass has deleted as much as it may.
		 *
		 * @param pDeletedSoFar rows of that table already deleted by this pass
		 * @param pLastBatch size of the batch just deleted, -1 before the first one
		 */
		int nextBatch(final int pDeletedSoFar, final int pLastBatch)
		{
			if (pLastBatch >= 0 && pLastBatch < this.batchSize)
			{
				return 0;
			}
			return Math.max(0, Math.min(this.batchSize, this.maxRowsPerPass - pDeletedSoFar));
		}

		String describe()
		{
			final StringBuilder sb = new StringBuilder();
			for (final Target target : this.targets)
			{
				sb.append(sb.length() > 0 ? ", " : "").append(target.name).append(" after ").append(target.days).append(" day(s)");
			}
			return sb + "; ProfileSnapshot keeps the newest " + this.keepSnapshots + " of each column" + (this.keepRaised ? " (raised to the floor of " + Retention.MIN_KEEP_SNAPSHOTS + ")" : "")
				+ "; every " + this.intervalMinutes + " min, " + this.batchSize + " rows per transaction, at most " + this.maxRowsPerPass + " rows per table and per pass"
				+ (this.kept.isEmpty() ? "" : "; kept for ever (no age applies): " + this.kept)
				+ (this.unreadable.isEmpty() ? "" : "; NOT purged because their age cannot be read: " + this.unreadable);
		}

		private static String anyOf(final String pField, final List<String> pValues)
		{
			final StringBuilder sb = new StringBuilder();
			for (final String value : pValues)
			{
				sb.append(sb.length() > 0 ? " or " : "").append(pField).append("='").append(value).append('\'');
			}
			return sb.toString();
		}

		/** {@code pDefault} when the property is not set, {@code pUnreadable} when it is set to something that is not a number; never negative. */
		private static int intOf(final Properties pProperties, final String pName, final int pDefault, final int pUnreadable)
		{
			final String raw = pProperties.getProperty(pName);
			if (raw == null || raw.trim().isEmpty())
			{
				return pDefault;
			}
			try
			{
				return Math.max(0, Integer.parseInt(raw.trim()));
			}
			catch (final NumberFormatException ex)
			{
				return pUnreadable;
			}
		}
	}

	/** The dateTime literal of an XPath predicate, in the JVM's time zone like the values EBX stores. */
	static String dateTime(final Date pDate)
	{
		return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS").format(pDate);
	}

	// ------------------------------------------------------------------ lifecycle

	/** Repository shutdown or module unregistration: the waiting pass is dropped, the running one interrupted. True when the thread ended within the wait. */
	public static boolean shutdown(final long pWaitMs)
	{
		return Retention.WORK.stop(pWaitMs);
	}

	/** Repository startup: starts the purge task when retention is asked for, and says in the log what it will do; starts nothing otherwise. */
	public static void install(final Repository pRepository, final Session pSession)
	{
		final Policy policy = new Policy(System.getProperties());
		if (!policy.isEnabled())
		{
			LoggingCategory.getKernel().info("[data-catalog] retention is off (" + Retention.DAYS_PROPERTY + " and " + Retention.ACTIVITY_DAYS_PROPERTY
				+ " unset or 0, no table age set): kept for ever: " + policy.kept + (policy.unreadable.isEmpty() ? "" : "; ages that cannot be read, so not applied: " + policy.unreadable));
			return;
		}
		LoggingCategory.getKernel().info("[data-catalog] retention: " + policy.describe());
		Retention.WORK.start();
		Retention.WORK.schedule(new Pass(pRepository, pSession), Math.min(Retention.FIRST_PASS_DELAY_MINUTES, policy.intervalMinutes), TimeUnit.MINUTES);
	}

	/** True when an age is set by JVM property, so that the purge task runs (read now, the way the startup read it). */
	public static boolean enabled()
	{
		return new Policy(System.getProperties()).isEnabled();
	}

	/** One pass, then the next one is scheduled; nothing more once the module has stopped. */
	static final class Pass implements Runnable
	{
		final Repository repository;
		final Session session;

		Pass(final Repository pRepository, final Session pSession)
		{
			this.repository = pRepository;
			this.session = pSession;
		}

		@Override
		public void run()
		{
			int interval = Retention.DEFAULT_INTERVAL_MINUTES;
			try
			{
				interval = new Policy(System.getProperties()).intervalMinutes;
				Retention.pass(this.repository, this.session);
			}
			catch (final Throwable ex)
			{
				// an exception must not end the periodic task for good
				try
				{
					LoggingCategory.getKernel().warn("[data-catalog] retention pass failed: " + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
				}
				catch (final RuntimeException ignored)
				{
					// the log itself is shutting down
				}
				if (ex instanceof VirtualMachineError)
				{
					throw (VirtualMachineError) ex;
				}
			}
			if (!Thread.currentThread().isInterrupted())
			{
				Retention.WORK.schedule(this, interval, TimeUnit.MINUTES);
			}
		}
	}

	/** One pass over every table; the ages are read again, so that a table can be switched off without a restart. */
	static void pass(final Repository pRepository, final Session pSession)
	{
		final Policy policy = new Policy(System.getProperties());
		if (!policy.isEnabled())
		{
			return;
		}
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null)
		{
			return;
		}
		final Date now = new Date();
		final StringBuilder done = new StringBuilder();
		for (final Target target : policy.targets)
		{
			if (Thread.currentThread().isInterrupted())
			{
				return;
			}
			int deleted = 0;
			try
			{
				deleted = Retention.purge(pSession, dataset, policy, target, now);
			}
			catch (final RuntimeException ex)
			{
				// one table that cannot be read must not keep the others from being purged
				LoggingCategory.getKernel().warn("[data-catalog] retention: " + target.name + " skipped: " + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			}
			if (deleted > 0)
			{
				done.append(done.length() > 0 ? ", " : "").append(deleted).append(' ').append(target.name);
			}
		}
		if (done.length() > 0)
		{
			LoggingCategory.getKernel().info("[data-catalog] retention: deleted " + done);
		}
	}

	// ------------------------------------------------------------------ purge

	/** Deletes what one table holds beyond its age, batch after batch; returns how many rows went. */
	private static int purge(final Session pSession, final Adaptation pDataset, final Policy pPolicy, final Target pTarget, final Date pNow)
	{
		if (pDataset.getSchemaNode().getNode(pTarget.table) == null)
		{
			return 0;
		}
		final AdaptationTable table = pDataset.getTable(pTarget.table);
		// Read first, outside any procedure, once per pass, then delete in procedures that read nothing: a request on a table
		// inside the transaction that modifies it forces an index refresh at every batch.
		final List<AdaptationName> doomed = pTarget.ranked ? Retention.selectSnapshots(table, pTarget, pNow, pPolicy)
			: Retention.select(pDataset, table, pTarget, pNow, pPolicy.maxRowsPerPass);
		int deleted = 0;
		int last = -1;
		for (int size = pPolicy.nextBatch(deleted, last); size > 0 && deleted < doomed.size() && !Thread.currentThread().isInterrupted(); size = pPolicy.nextBatch(deleted, last))
		{
			final List<AdaptationName> batch = doomed.subList(deleted, Math.min(doomed.size(), deleted + size));
			final ProgrammaticService service = ProgrammaticService.createForSession(pSession, pDataset.getHome());
			service.setSessionTrackingInfo("data-catalog:retention:" + pTarget.name);
			final ProcedureResult result = service.execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					for (final AdaptationName row : batch)
					{
						pContext.doDelete(row, false);
					}
				}
			});
			if (result.hasFailed())
			{
				// the same rows would be selected and refused again: leave this table until the next pass
				LoggingCategory.getKernel().warn("[data-catalog] retention: deleting " + pTarget.name + " rows failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
				break;
			}
			deleted += batch.size();
			last = batch.size();
			try
			{
				Thread.sleep(Retention.PAUSE_BETWEEN_BATCHES_MS);
			}
			catch (final InterruptedException ex)
			{
				Thread.currentThread().interrupt();
				break;
			}
		}
		return deleted;
	}

	/** The profile snapshots beyond the newest N of their column and older than the age, at most {@code maxRowsPerPass}. */
	private static List<AdaptationName> selectSnapshots(final AdaptationTable pTable, final Target pTarget, final Date pNow, final Policy pPolicy)
	{
		final List<AdaptationName> doomed = new ArrayList<AdaptationName>();
		final Request request = pTable.createRequest();
		final RequestSortCriteria sort = new RequestSortCriteria();
		for (final Path g : pTarget.groupFields)
		{
			sort.add(g, true);
		}
		request.setSortCriteria(sort.add(pTarget.dateField, false));
		final RequestResult rows = request.execute();
		try
		{
			String column = null;
			int rank = 0;
			for (Adaptation row = rows.nextAdaptation(); row != null && doomed.size() < pPolicy.maxRowsPerPass; row = rows.nextAdaptation())
			{
				final String key = Retention.groupKey(row, pTarget.groupFields);
				if (key == null)
				{
					// a row that names no group (no column, no rule...) cannot be ranked: left alone
					continue;
				}
				if (!key.equals(column))
				{
					column = key;
					rank = 0;
				}
				rank++;
				if (Retention.snapshotMayGo(rank, Retention.dateOf(row.get(pTarget.dateField)), pNow, pTarget.days, pPolicy.keepSnapshots))
				{
					doomed.add(row.getAdaptationName());
				}
			}
		}
		finally
		{
			rows.close();
		}
		return doomed;
	}

	/** The group of a ranked row; null when one of its fields is empty. */
	static String groupKey(final Adaptation pRow, final Path[] pFields)
	{
		final StringBuilder b = new StringBuilder();
		for (final Path f : pFields)
		{
			final Object v = pRow.get(f);
			if (v == null || String.valueOf(v).isEmpty())
			{
				return null;
			}
			b.append(String.valueOf(v).length()).append(':').append(v).append('|');
		}
		return b.toString();
	}

	/** A date or dateTime value (a day field reads as a Date too). */
	static Date dateOf(final Object pValue)
	{
		return pValue instanceof Date ? (Date) pValue : null;
	}

	/** At most {@code pMax} rows of the table that the target allows to delete. */
	private static List<AdaptationName> select(final Adaptation pDataset, final AdaptationTable pTable, final Target pTarget, final Date pNow, final int pMax)
	{
		final Set<String> skip = pTarget.refTable != null ? Retention.named(pDataset, pTarget.refTable, pTarget.refField) : Collections.<String> emptySet();
		if (!Retention.predicateRefused)
		{
			try
			{
				final Request request = pTable.createRequest();
				request.setXPathFilter(pTarget.predicate(pNow));
				return Retention.collect(request, pTarget, pNow, pMax, false, skip);
			}
			catch (final RuntimeException ex)
			{
				Retention.predicateRefused = true;
				LoggingCategory.getKernel().warn("[data-catalog] retention: EBX refused the age predicate (" + ex.getMessage()
					+ "); the tables are read sorted by date instead, which costs a sort of each table at every pass");
			}
		}
		// Oldest first, stopping at the first row that is not old enough.
		final Request request = pTable.createRequest();
		if (pTarget.restriction != null)
		{
			request.setXPathFilter(pTarget.restriction);
		}
		request.setSortCriteria(new RequestSortCriteria().add(pTarget.dateField, true));
		return Retention.collect(request, pTarget, pNow, pMax, true, skip);
	}

	private static List<AdaptationName> collect(final Request pRequest, final Target pTarget, final Date pNow, final int pMax, final boolean pSortedByDate, final Set<String> pSkip)
	{
		final List<AdaptationName> doomed = new ArrayList<AdaptationName>();
		final RequestResult rows = pRequest.execute();
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null && doomed.size() < pMax; row = rows.nextAdaptation())
			{
				final Date date = row.getDate(pTarget.dateField);
				final Object status = pTarget.statusField == null ? null : row.get(pTarget.statusField);
				final Object excluded = pTarget.excludeField == null ? null : row.get(pTarget.excludeField);
				if (pTarget.mayDelete(date, status == null ? null : String.valueOf(status), excluded == null ? null : String.valueOf(excluded), pNow))
				{
					if (!pSkip.contains(row.getOccurrencePrimaryKey().format()))
					{
						doomed.add(row.getAdaptationName());
					}
				}
				else if (pSortedByDate && (date == null || !date.before(pTarget.limit(pNow))))
				{
					break;
				}
			}
		}
		finally
		{
			rows.close();
		}
		return doomed;
	}

	/** The keys that the rows of {@code pTable} name in {@code pField} (the runs an edge names as its last run, the tickets an alert names); one read of the rows that name one. */
	private static Set<String> named(final Adaptation pDataset, final Path pTable, final Path pField)
	{
		final Set<String> keys = new HashSet<String>();
		final com.orchestranetworks.schema.SchemaNode table = pDataset.getSchemaNode().getNode(pTable);
		if (table == null || table.getTableOccurrenceRootNode().getNode(pField) == null)
		{
			return keys; // a model without that table or field: nothing names anything
		}
		final Request request = pDataset.getTable(pTable).createRequest();
		request.setXPathFilter("osd:is-not-null(" + pField.format() + ")");
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null; row = rows.nextAdaptation())
			{
				final String key = row.getString(pField);
				if (key != null)
				{
					keys.add(key);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return keys;
	}
}
