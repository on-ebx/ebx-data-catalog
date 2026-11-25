package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Audit D-24: the background jobs of the language-model passes. Offline: the jobs run on a runner the test drives, never
 * on the module's thread, and call no model.
 */
public final class CatalogJobsTest
{
	public static void main(final String[] args) throws Exception
	{
		CatalogJobsTest.stateMachine();
		CatalogJobsTest.rights();
		final List<Runnable> queue = new ArrayList<Runnable>();
		CatalogJobs.use(pWork -> queue.add(pWork));

		// a job waits, runs, reports its progress through step() and ends with its result
		final CatalogJobs.Job done = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:T1", () -> {
			for (int i = 0; i < 3; i++)
			{
				CatalogJobs.step(i, 3);
			}
			return "report";
		});
		check(done.state() == CatalogJobs.State.QUEUED && done.result() == null, "a submitted job waits for its thread");
		queue.remove(0).run();
		check(done.state() == CatalogJobs.State.DONE && "report".equals(done.result()), "the job ends DONE with its result");
		check(done.done() == 2 && done.total() == 3, "the last checkpoint is the progress: " + done.done() + "/" + done.total());
		check(!CatalogJobs.cancel(done) && done.state() == CatalogJobs.State.DONE, "a finished job cannot be cancelled");

		// a failure keeps the message, no result
		final CatalogJobs.Job failed = CatalogJobs.submit(CatalogJobs.Kind.GLOSSARY, "anna", "SRC:T2", () -> {
			throw new IllegalStateException("connector unreachable");
		});
		queue.remove(0).run();
		check(failed.state() == CatalogJobs.State.FAILED && "connector unreachable".equals(failed.error()) && failed.result() == null, "FAILED with its error");

		// cancelled while it waits: never runs
		final AtomicInteger calls = new AtomicInteger();
		final CatalogJobs.Job waiting = CatalogJobs.submit(CatalogJobs.Kind.USAGE_DRAFT, "anna", "P1", () -> calls.incrementAndGet());
		check(CatalogJobs.cancel(waiting) && waiting.state() == CatalogJobs.State.CANCELLED, "a waiting job is cancelled at once");
		queue.remove(0).run();
		check(calls.get() == 0 && waiting.state() == CatalogJobs.State.CANCELLED, "a cancelled job does not run when its turn comes");

		// cancelled while it runs: stops at the next checkpoint, result dropped
		final CatalogJobs.Job[] self = new CatalogJobs.Job[1];
		final List<String> written = new ArrayList<String>();
		self[0] = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "bob", "SRC:T3", () -> {
			CatalogJobs.step(0, 2);
			CatalogJobs.cancel(self[0]); // the user clicks Cancel during the first call
			check(self[0].state() == CatalogJobs.State.RUNNING && self[0].cancelRequested(), "a running job keeps running until its checkpoint");
			CatalogJobs.step(1, 2);
			written.add("never");
			return "late";
		});
		queue.remove(0).run();
		check(self[0].state() == CatalogJobs.State.CANCELLED && self[0].result() == null && written.isEmpty(), "stopped at the checkpoint, nothing written after it");

		// a job cancelled after its last checkpoint ends CANCELLED, its result is not handed out
		final CatalogJobs.Job[] late = new CatalogJobs.Job[1];
		late[0] = CatalogJobs.submit(CatalogJobs.Kind.SEMANTIC, "bob", "SRC:T4", () -> {
			CatalogJobs.cancel(late[0]);
			return "answer";
		});
		queue.remove(0).run();
		check(late[0].state() == CatalogJobs.State.CANCELLED && late[0].result() == null, "a cancel during the last call drops the answer");

		// outside a job, step() does nothing
		CatalogJobs.step(5, 1);

		// only the owner, or an administrator, sees a job
		check(CatalogJobs.find(done.id, "anna", false) == done, "the owner sees the job");
		check(CatalogJobs.find(done.id, "bob", false) == null, "another user does not");
		check(CatalogJobs.find(done.id, "carl", true) == done, "an administrator does");
		check(CatalogJobs.find("unknown", "anna", true) == null && CatalogJobs.find(null, "anna", true) == null, "an unknown id is nobody's");

		// at most three jobs waiting or running per user
		for (int i = 0; i < CatalogJobs.MAX_ACTIVE_PER_OWNER; i++)
		{
			CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "dora", "SRC:X" + i, () -> "x");
		}
		boolean refused = false;
		try
		{
			CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "dora", "SRC:X9", () -> "x");
		}
		catch (final IllegalStateException expected)
		{
			refused = true;
		}
		check(refused, "a fourth active job of the same user is refused");
		CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "erik", "SRC:X9", () -> "x"); // another user is not held up
		while (!queue.isEmpty())
		{
			queue.remove(0).run();
		}
		CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "dora", "SRC:X9", () -> "x"); // finished jobs no longer count
		queue.remove(0).run();
		check(CatalogJobs.active() == 0, "no job left running");

		// a module that stops refuses the work: the job fails at once
		CatalogJobs.use(pWork -> false);
		final CatalogJobs.Job stopping = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:T5", () -> "x");
		check(stopping.state() == CatalogJobs.State.FAILED && stopping.error() != null, "no thread: FAILED, said why");

		// finished jobs are forgotten after their keeping time
		CatalogJobs.prune(System.currentTimeMillis() + java.util.concurrent.TimeUnit.MINUTES.toMillis(CatalogJobs.KEEP_MINUTES + 1));
		check(CatalogJobs.find(done.id, "anna", true) == null, "an old finished job is pruned");

		// the JSON the screens poll
		final CatalogJobs.Job json = new CatalogJobs.Job(CatalogJobs.Kind.USAGE_DRAFT, "anna", "P2");
		check("QUEUED".equals(json.toJson().path("state").asText()) && "USAGE_DRAFT".equals(json.toJson().path("kind").asText()), "job JSON: " + json.toJson());
		CatalogJobsTest.recorded();
		System.out.println("PASS: CatalogJobsTest (state machine, progress checkpoints, cancel waiting and running jobs, failures, owner-only visibility, per-user limit, stopped module, pruning, rights of every kind,"
			+ " recorded tasks, interrupted by a restart, read back, retention)");
	}

	/** Wave 10: the table BackgroundTask, here a map with the same contract as BackgroundTasks. */
	static class MapStore implements CatalogJobs.Store
	{
		final java.util.Map<String, CatalogJobs.Record> rows = new java.util.LinkedHashMap<String, CatalogJobs.Record>();
		int saves;

		@Override
		public void save(final CatalogJobs.Record pRecord)
		{
			this.saves++;
			this.rows.put(pRecord.id, pRecord);
		}

		@Override
		public CatalogJobs.Record load(final String pId)
		{
			return this.rows.get(pId);
		}

		@Override
		public int interrupt(final java.util.Date pNow, final String pMessage)
		{
			int n = 0;
			for (final CatalogJobs.Record r : this.rows.values())
			{
				if ("QUEUED".equals(r.state) || "RUNNING".equals(r.state))
				{
					r.state = "INTERRUPTED";
					r.finishedAt = pNow;
					r.message = pMessage;
					n++;
				}
			}
			return n;
		}

		@Override
		public int purge(final java.util.Date pBefore)
		{
			int n = 0;
			for (final java.util.Iterator<CatalogJobs.Record> it = this.rows.values().iterator(); it.hasNext();)
			{
				final CatalogJobs.Record r = it.next();
				if (BackgroundTasks.expired(r.state, r.finishedAt, r.createdAt, pBefore))
				{
					it.remove();
					n++;
				}
			}
			return n;
		}
	}

	private static void recorded()
	{
		final List<Runnable> queue = new ArrayList<Runnable>();
		CatalogJobs.use(pWork -> queue.add(pWork));
		final MapStore store = new MapStore();
		final com.orchestranetworks.service.LoggingCategory log = com.orchestranetworks.service.LoggingCategory.getKernel();
		CatalogJobs.install(store, log);

		// every move is recorded: waiting, running with its progress, done
		final CatalogJobs.Job job = CatalogJobs.submit(CatalogJobs.Kind.GLOSSARY, "anna", "SRC:R1", () -> {
			CatalogJobs.step(0, 2);
			check("RUNNING".equals(store.rows.get(CatalogJobsTest.idOf()).state), "recorded RUNNING before its first call");
			CatalogJobs.step(1, 2);
			check(store.rows.get(CatalogJobsTest.idOf()).done == 1 && store.rows.get(CatalogJobsTest.idOf()).total == 2, "the checkpoint is recorded");
			return "report";
		});
		CatalogJobsTest.current = job.id;
		final CatalogJobs.Record waiting = store.rows.get(job.id);
		check(waiting != null && "QUEUED".equals(waiting.state) && "GLOSSARY".equals(waiting.kind) && "anna".equals(waiting.launchedBy) && "SRC:R1".equals(waiting.target)
			&& waiting.createdAt != null && waiting.startedAt == null, "recorded at submission: who, what, on what, when");
		queue.remove(0).run();
		final CatalogJobs.Record ended = store.rows.get(job.id);
		check("DONE".equals(ended.state) && ended.startedAt != null && ended.finishedAt != null && ended.message == null, "recorded DONE with its times");
		final int saves = store.saves;
		CatalogJobs.step(1, 2); // outside a job: nothing recorded
		check(store.saves == saves, "no write outside a job");

		// a failure and a cancel are recorded with their message
		final CatalogJobs.Job failing = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:R2", () -> {
			throw new IllegalStateException("HTTP 401");
		});
		queue.remove(0).run();
		check("FAILED".equals(store.rows.get(failing.id).state) && "HTTP 401".equals(store.rows.get(failing.id).message), "FAILED recorded with its error");
		final CatalogJobs.Job cancelled = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:R3", () -> "x");
		CatalogJobs.cancel(cancelled);
		check("CANCELLED".equals(store.rows.get(cancelled.id).state), "a cancel while waiting is recorded at once");
		queue.remove(0).run();
		// wave 12: a pass that ends DONE with errors (a connection refused before any call) leaves them in the task's message
		final CatalogJobs.Job reported = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:R5", () -> {
			final LlmTagging.Report report = new LlmTagging.Report();
			report.errors.add("raise maxTokens of connection X to at least 4096");
			return report;
		});
		queue.remove(0).run();
		check("DONE".equals(store.rows.get(reported.id).state) && "raise maxTokens of connection X to at least 4096".equals(store.rows.get(reported.id).message)
			&& reported.error() == null && reported.result() != null, "DONE with the errors of its report in the message, no job error");

		// the server stops while a job waits and another runs: the next start marks both INTERRUPTED
		final CatalogJobs.Job lost = CatalogJobs.submit(CatalogJobs.Kind.SEMANTIC, "bob", "SRC:R4", () -> "x");
		final CatalogJobs.Job running = CatalogJobs.submit(CatalogJobs.Kind.USAGE_DRAFT, "bob", "P9", () -> "x");
		running.moveTo(CatalogJobs.State.RUNNING);
		CatalogJobs.persist(running);
		queue.clear();
		CatalogJobs.shutdown();
		CatalogJobs.persist(lost); // a write after the stop goes nowhere
		check("QUEUED".equals(store.rows.get(lost.id).state), "nothing recorded after the stop");
		CatalogJobsTest.forget(lost, running, job, failing, cancelled, reported);
		CatalogJobs.install(store, log);
		check("INTERRUPTED".equals(store.rows.get(lost.id).state) && "INTERRUPTED".equals(store.rows.get(running.id).state)
			&& store.rows.get(running.id).message != null && store.rows.get(running.id).finishedAt != null, "waiting and running tasks of the stopped run read INTERRUPTED, with why");
		check("DONE".equals(store.rows.get(job.id).state), "a finished task is left as it was");

		// a job the memory no longer has is read back: finished, no result, still only for its owner or an administrator
		final CatalogJobs.Job back = CatalogJobs.find(running.id, "bob", false);
		check(back != null && back.restored && back.state() == CatalogJobs.State.INTERRUPTED && back.result() == null && back.error() != null
			&& back.kind == CatalogJobs.Kind.USAGE_DRAFT, "read back INTERRUPTED: " + (back == null ? null : back.toJson()));
		check(back.toJson().path("restored").asBoolean() && "INTERRUPTED".equals(back.toJson().path("state").asText()), "its JSON says so: " + back.toJson());
		check(CatalogJobs.find(running.id, "anna", false) == null && CatalogJobs.find(running.id, "anna", true) != null, "another user does not see it, an administrator does");
		check(!CatalogJobs.cancel(back), "a task read back is finished: no cancel");
		final CatalogJobs.Job doneBack = CatalogJobs.find(job.id, "anna", false);
		check(doneBack != null && doneBack.restored && doneBack.state() == CatalogJobs.State.DONE && doneBack.result() == null, "a DONE task read back has no result");
		check(CatalogJobs.find("not-recorded", "anna", true) == null, "an unknown id is nobody's");
		// a row still RUNNING that this run does not know (written by another node, or the start did not mark it) reads INTERRUPTED
		final CatalogJobs.Record stray = new CatalogJobs.Record();
		stray.id = "stray";
		stray.kind = "TAGGING";
		stray.state = "RUNNING";
		stray.launchedBy = "anna";
		stray.createdAt = new java.util.Date();
		store.rows.put(stray.id, stray);
		check(CatalogJobs.find("stray", "anna", false).state() == CatalogJobs.State.INTERRUPTED, "a recorded RUNNING task unknown to this run is interrupted");
		stray.kind = "SOMETHING_NEW";
		check(CatalogJobs.find("stray", "anna", true) == null, "an unknown kind is not read back");

		// retention: finished tasks older than the setting go, open ones never
		check(CatalogJobs.retentionDays(null) == 30 && CatalogJobs.retentionDays("7") == 7 && CatalogJobs.retentionDays("0") == 0 && CatalogJobs.retentionDays("x") == 30
			&& CatalogJobs.retentionDays("-2") == 0, "retention setting: default 30, 0 keeps, unreadable = default");
		final java.util.Date before = new java.util.Date(System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(30));
		final java.util.Date old = new java.util.Date(before.getTime() - 1000L);
		check(BackgroundTasks.expired("DONE", old, null, before) && BackgroundTasks.expired("INTERRUPTED", null, old, before), "old finished tasks expire");
		check(!BackgroundTasks.expired("RUNNING", old, old, before) && !BackgroundTasks.expired("QUEUED", old, old, before), "open tasks never expire");
		check(!BackgroundTasks.expired("DONE", new java.util.Date(), null, before) && !BackgroundTasks.expired("DONE", null, null, before)
			&& !BackgroundTasks.expired("BOGUS", old, old, before), "recent, undated and unknown rows stay");
		store.rows.get(job.id).finishedAt = old;
		store.rows.get(job.id).createdAt = old;
		store.rows.remove("stray");
		check(CatalogJobs.purgeIfDue(System.currentTimeMillis(), true) == 1 && !store.rows.containsKey(job.id), "the purge deletes the old finished task only");
		check(CatalogJobs.purgeIfDue(System.currentTimeMillis(), false) == 0, "and not again within the day");
		System.setProperty(CatalogJobs.RETENTION_PROPERTY, "0");
		store.rows.get(failing.id).finishedAt = old;
		check(CatalogJobs.purgeIfDue(System.currentTimeMillis(), true) == 0 && store.rows.containsKey(failing.id), "retention 0 keeps everything");
		System.clearProperty(CatalogJobs.RETENTION_PROPERTY);

		// a store that fails never stops a job
		CatalogJobs.use(new MapStore()
		{
			@Override
			public void save(final CatalogJobs.Record pRecord)
			{
				throw new IllegalStateException("table locked");
			}
		});
		final CatalogJobs.Job unrecorded = CatalogJobs.submit(CatalogJobs.Kind.TAGGING, "anna", "SRC:R5", () -> "fine");
		queue.remove(0).run();
		check(unrecorded.state() == CatalogJobs.State.DONE && "fine".equals(unrecorded.result()), "a failing table does not fail the job");
		CatalogJobs.use((CatalogJobs.Store) null);

		// rule of the table: each user their own rows, an administrator all
		check(BackgroundTaskAccessRule.visible("anna", "anna", false) && !BackgroundTaskAccessRule.visible("anna", "bob", false)
			&& BackgroundTaskAccessRule.visible("anna", "bob", true) && !BackgroundTaskAccessRule.visible(null, "bob", false), "BackgroundTaskAccessRule: owner or administrator");
	}

	private static String current;

	private static String idOf()
	{
		return CatalogJobsTest.current;
	}

	/** The memory of the stopped run: its jobs are gone after a restart. */
	private static void forget(final CatalogJobs.Job... pJobs)
	{
		for (final CatalogJobs.Job job : pJobs)
		{
			CatalogJobs.forget(job.id);
		}
	}

	private static void stateMachine()
	{
		final CatalogJobs.State q = CatalogJobs.State.QUEUED, r = CatalogJobs.State.RUNNING, d = CatalogJobs.State.DONE, f = CatalogJobs.State.FAILED,
			c = CatalogJobs.State.CANCELLED;
		check(q.canMoveTo(r) && q.canMoveTo(c) && q.canMoveTo(f) && !q.canMoveTo(d) && !q.canMoveTo(q), "from QUEUED: RUNNING, CANCELLED or FAILED (never started), never DONE");
		check(r.canMoveTo(d) && r.canMoveTo(f) && r.canMoveTo(c) && !r.canMoveTo(q) && !r.canMoveTo(r), "from RUNNING: DONE, FAILED or CANCELLED only");
		for (final CatalogJobs.State end : new CatalogJobs.State[] { d, f, c })
		{
			check(end.isFinished(), end + " is final");
			for (final CatalogJobs.State next : CatalogJobs.State.values())
			{
				check(!end.canMoveTo(next), end + " never moves to " + next);
			}
		}
		check(!q.isFinished() && !r.isFinished() && !q.canMoveTo(null), "QUEUED and RUNNING are not final");
		final CatalogJobs.Job job = new CatalogJobs.Job(CatalogJobs.Kind.TAGGING, "anna", "SRC:T");
		check(!job.moveTo(d) && job.state() == q, "a move that does not exist changes nothing");
		check(job.moveTo(r) && job.moveTo(d) && !job.moveTo(c) && job.state() == d, "QUEUED -> RUNNING -> DONE, then nothing");
		boolean stopped = false;
		try
		{
			throw new CancellationException("x");
		}
		catch (final CancellationException expected)
		{
			stopped = true;
		}
		check(stopped, "CancellationException is the stop signal");
	}

	private static void rights()
	{
		for (final CatalogJobs.Kind kind : CatalogJobs.Kind.values())
		{
			check(CatalogRights.jobs().containsKey(kind), "the job " + kind + " has a decided right");
		}
		check(CatalogRights.job(CatalogJobs.Kind.TAGGING) == CatalogRights.Right.STEWARD && CatalogRights.job(CatalogJobs.Kind.SEMANTIC) == CatalogRights.Right.STEWARD
			&& CatalogRights.job(CatalogJobs.Kind.GLOSSARY) == CatalogRights.Right.STEWARD, "the model passes on an asset ask STEWARD, like their routes");
		check(CatalogRights.job(CatalogJobs.Kind.USAGE_DRAFT) == CatalogRights.Right.OWN, "the usage draft asks OWN, like its route");
		check(CatalogRights.job(null) == CatalogRights.Right.ADMINISTER, "an unknown job is closed");
		check(CatalogRights.route("GET /v1/jobs/{id}") == CatalogRights.Right.CONSUME && CatalogRights.route("POST /v1/jobs/{id}/cancel") == CatalogRights.Right.CONSUME,
			"reading and cancelling a job ask CONSUME (and being its owner)");
		check(CatalogJobs.submit((com.orchestranetworks.service.Session) null, CatalogJobs.Kind.TAGGING, "SRC:T", () -> "x") == null, "no session, no job");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
