package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Session;

/**
 * Audit D-24: the language-model passes (tagging, semantic and glossary proposals, the usage draft of a product) run as
 * background jobs instead of holding the HTTP request for minutes (each model call may wait up to the read timeout,
 * 120 s by default). A screen submits the job at the click, after its own checks (the catalog right of the job, the
 * record rules of the asset or product), keeps the job's id and polls its state; the REST routes take {@code async=true}
 * and answer {@code 202} with the job, read at {@code GET /v1/jobs/{id}} and cancelled at {@code POST /v1/jobs/{id}/cancel}.
 * <p>
 * The jobs run one after the other on the module's language-model thread ({@link LlmTagging#WORK}, the one the automatic
 * pass already uses, stopped with the repository): never more than one model call at a time from the module. A job is
 * {@link State#QUEUED}, then {@link State#RUNNING}, then {@link State#DONE}, {@link State#FAILED} or
 * {@link State#CANCELLED}; nothing else. A cancel of a queued job ends it at once; a running one stops at its next
 * checkpoint ({@link #step}, between two model calls, and before anything is written), its result discarded. A job's
 * result lives in memory only, and finished jobs are kept there {@value #KEEP_MINUTES} minutes; a user has at most
 * {@value #MAX_ACTIVE_PER_OWNER} jobs waiting or running.
 * <p>
 * Wave 10 (D-24 follow-up): every job is also recorded in the table {@code BackgroundTask} of the catalog dataset (state,
 * kind, target, who launched it, when it was launched, started and finished, its progress, its error), written by the
 * module with all privileges at each move and checkpoint ({@link Store}). At startup the tasks still waiting or running
 * when the server stopped become {@link State#INTERRUPTED} with a message ({@link #install}); a screen or the REST route
 * that asks for a job the memory no longer has reads it there. Finished tasks are deleted after
 * {@code -Debx.catalog.jobs.retentionDays} days (default {@value #DEFAULT_RETENTION_DAYS}; 0 keeps them). Recording never
 * stops a job: a write that fails is logged and the job goes on.
 */
public final class CatalogJobs
{
	/**
	 * Where a job stands. Only the moves of {@link #canMoveTo} exist; {@link #INTERRUPTED} is never reached in memory: it is
	 * what a task recorded as waiting or running reads after a restart.
	 */
	public enum State
	{
		QUEUED, RUNNING, DONE, FAILED, CANCELLED, INTERRUPTED;

		public boolean isFinished()
		{
			return this == DONE || this == FAILED || this == CANCELLED || this == INTERRUPTED;
		}

		/** The state of that name, null when there is none. */
		static State named(final String pName)
		{
			for (final State state : State.values())
			{
				if (state.name().equals(pName)) return state;
			}
			return null;
		}

		/** QUEUED -> RUNNING, CANCELLED or FAILED (never started: the module stops); RUNNING -> DONE, FAILED or CANCELLED; a finished job moves no more. */
		public boolean canMoveTo(final State pNext)
		{
			if (pNext == null)
			{
				return false;
			}
			switch (this)
			{
				case QUEUED:
					return pNext == RUNNING || pNext == CANCELLED || pNext == FAILED;
				case RUNNING:
					return pNext == DONE || pNext == FAILED || pNext == CANCELLED;
				default:
					return false;
			}
		}
	}

	/** What a job does, and the catalog right it asks (declared with the other entry points in {@link CatalogRights#jobs()}). */
	public enum Kind
	{
		/** the tag proposals of one asset (tag review, {@code POST /tagging/llm}) */
		TAGGING,
		/** the business meanings and glossary links of one asset (tag review) */
		SEMANTIC,
		/** the glossary term proposals of one asset ({@code POST /glossary/suggestions?llm=true}) */
		GLOSSARY,
		/** the usage questions and limits of a data product (product form, {@code POST /products/{code}/usage/draft}) */
		USAGE_DRAFT;

		/** The kind of that name, null when there is none. */
		static Kind named(final String pName)
		{
			for (final Kind kind : Kind.values())
			{
				if (kind.name().equals(pName)) return kind;
			}
			return null;
		}
	}

	/** Runs a job's work; the default is the language-model thread of the module. Tests use their own. */
	public interface Runner
	{
		/** False when the work cannot be accepted (the module is stopping). */
		boolean run(Runnable pWork);
	}

	static final int KEEP_MINUTES = 30;
	/** Days a finished task stays in the table {@code BackgroundTask}; {@code -Debx.catalog.jobs.retentionDays}, 0 keeps them for ever. */
	static final String RETENTION_PROPERTY = "ebx.catalog.jobs.retentionDays";
	static final int DEFAULT_RETENTION_DAYS = 30;
	/** The purge runs at startup, then at most once a day, after a job ends. */
	static final long PURGE_INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
	static final int MAX_ACTIVE_PER_OWNER = 3;
	static final int MAX_JOBS = 500;

	private static final Map<String, Job> JOBS = new ConcurrentHashMap<String, Job>();
	private static final ThreadLocal<Job> CURRENT = new ThreadLocal<Job>();
	private static volatile Runner runner = new Runner()
	{
		@Override
		public boolean run(final Runnable pWork)
		{
			return LlmTagging.WORK.schedule(pWork, 0L, TimeUnit.MILLISECONDS) != null;
		}
	};

	/** Where the tasks are recorded; null: not recorded (no catalog dataset, tests that do not set one). */
	private static volatile Store store;
	private static volatile long lastPurge;
	private static volatile long lastStoreWarning;

	private CatalogJobs()
	{
	}

	/**
	 * Where the jobs are recorded, read back after a restart. The writes run with all privileges: the table is the module's
	 * bookkeeping, read only for everybody.
	 */
	public interface Store
	{
		/** Inserts the task, or replaces the row of the same id. */
		void save(Record pRecord);

		/** The task of that id, null when there is none. */
		Record load(String pId);

		/** Moves every task still waiting or running to INTERRUPTED with {@code pMessage}; returns how many. */
		int interrupt(java.util.Date pNow, String pMessage);

		/** Deletes the finished tasks that ended before {@code pBefore}; returns how many. */
		int purge(java.util.Date pBefore);
	}

	/** One row of the table {@code BackgroundTask}: a job as it is recorded, without its result. */
	public static final class Record
	{
		public String id;
		public String kind;
		public String state;
		public String target;
		public String launchedBy;
		public java.util.Date createdAt;
		public java.util.Date startedAt;
		public java.util.Date finishedAt;
		public int done;
		public int total;
		public String message;
	}

	/** Records the jobs in {@code pStore} (null: no more). Startup ({@link #install}) and tests. */
	static void use(final Store pStore)
	{
		CatalogJobs.store = pStore;
	}

	/** The days a finished task is kept, from the JVM property; 0 keeps them for ever, an unreadable value the default. Pure. */
	static int retentionDays(final String pRaw)
	{
		if (pRaw == null || pRaw.trim().isEmpty())
		{
			return CatalogJobs.DEFAULT_RETENTION_DAYS;
		}
		try
		{
			return Math.max(0, Integer.parseInt(pRaw.trim()));
		}
		catch (final NumberFormatException ex)
		{
			return CatalogJobs.DEFAULT_RETENTION_DAYS;
		}
	}

	/** What a task interrupted by a restart says (kept in the table: for the operators, in English like the other recorded errors). */
	static final String INTERRUPTED_MESSAGE = "ON EBX stopped while this task was waiting or running: its answer was lost and nothing it would have written after that was written. Launch it again.";

	/**
	 * Repository startup: records the jobs from now on in {@code pStore}, moves the tasks the previous run left waiting or
	 * running to INTERRUPTED, and deletes the finished tasks older than the retention. Never throws.
	 */
	public static void install(final Store pStore, final LoggingCategory pLog)
	{
		CatalogJobs.store = pStore;
		if (pStore == null)
		{
			return;
		}
		try
		{
			final int interrupted = pStore.interrupt(new java.util.Date(), CatalogJobs.INTERRUPTED_MESSAGE);
			if (interrupted > 0)
			{
				pLog.warn("[data-catalog] " + interrupted + " background task(s) were waiting or running when the server stopped: marked INTERRUPTED (table BackgroundTask)");
			}
		}
		catch (final RuntimeException ex)
		{
			pLog.warn("[data-catalog] background tasks of the previous run not marked interrupted: " + ex);
		}
		CatalogJobs.purgeIfDue(System.currentTimeMillis(), true);
	}

	/** Repository shutdown: nothing is recorded any more (what is still running reads INTERRUPTED at the next start). */
	public static void shutdown()
	{
		CatalogJobs.store = null;
	}

	/** Deletes the finished tasks beyond the retention, at most once a day unless {@code pForce}. Never throws. */
	static int purgeIfDue(final long pNow, final boolean pForce)
	{
		final Store current = CatalogJobs.store;
		final int days = CatalogJobs.retentionDays(System.getProperty(CatalogJobs.RETENTION_PROPERTY));
		if (current == null || days == 0 || !pForce && pNow - CatalogJobs.lastPurge < CatalogJobs.PURGE_INTERVAL_MS)
		{
			return 0;
		}
		CatalogJobs.lastPurge = pNow;
		try
		{
			final int purged = current.purge(new java.util.Date(pNow - TimeUnit.DAYS.toMillis(days)));
			if (purged > 0)
			{
				LoggingCategory.getKernel().info("[data-catalog] " + purged + " finished background task(s) older than " + days + " day(s) deleted (" + CatalogJobs.RETENTION_PROPERTY + ")");
			}
			return purged;
		}
		catch (final RuntimeException ex)
		{
			CatalogJobs.storeWarning("old background tasks not deleted", ex);
			return 0;
		}
	}

	/** Records the job as it stands now. Saves of one job are serialised, each with the job's latest state. Never throws. */
	static void persist(final Job pJob)
	{
		final Store current = CatalogJobs.store;
		if (current == null || pJob == null || pJob.restored)
		{
			return;
		}
		synchronized (pJob.persistLock)
		{
			try
			{
				current.save(pJob.record());
			}
			catch (final RuntimeException ex)
			{
				CatalogJobs.storeWarning("background task " + pJob.id + " not recorded", ex);
			}
		}
	}

	/** One warning a minute at most: a table that refuses every write must not flood the log. */
	private static void storeWarning(final String pWhat, final RuntimeException pError)
	{
		final long now = System.currentTimeMillis();
		if (now - CatalogJobs.lastStoreWarning < 60000L)
		{
			return;
		}
		CatalogJobs.lastStoreWarning = now;
		try
		{
			LoggingCategory.getKernel().warn("[data-catalog] " + pWhat + ": " + (pError.getMessage() == null ? pError.toString() : pError.getMessage()));
		}
		catch (final RuntimeException ignored)
		{
			// the log itself is shutting down
		}
	}

	/** Replaces the thread jobs run on; tests only. */
	static void use(final Runner pRunner)
	{
		CatalogJobs.runner = pRunner;
	}

	/** One job: its state, progress, result or error. */
	public static final class Job
	{
		public final String id;
		public final Kind kind;
		/** login of the user who launched it: only they (or a catalog administrator) read or cancel it */
		public final String owner;
		/** the asset or product it works on */
		public final String subject;
		public final long createdAt;
		/** True for a job read back from the table after a restart: it has no result and moves no more. */
		public final boolean restored;
		/** Serialises the saves of this job ({@link CatalogJobs#persist}); package-private (no synthetic accessor, GUIDE §6). */
		final Object persistLock = new Object();
		/** package-private: read by {@link CatalogJobs#cancel} under the job's lock (no synthetic accessor, GUIDE §6) */
		State state = State.QUEUED;
		volatile boolean cancelRequested;
		private int done;
		private int total;
		private long startedAt;
		private long finishedAt;
		private Object result;
		private String error;
		/** Wave 12: what a pass that ended DONE reported as errors (a connection refused before any call...), for the task table. */
		private String note;

		Job(final Kind pKind, final String pOwner, final String pSubject)
		{
			this.id = UUID.randomUUID().toString();
			this.kind = pKind;
			this.owner = pOwner;
			this.subject = pSubject;
			this.createdAt = System.currentTimeMillis();
			this.restored = false;
		}

		/** A job read back from its recorded task: finished, no result. */
		Job(final Record pRecord, final Kind pKind, final State pState)
		{
			this.id = pRecord.id;
			this.kind = pKind;
			this.owner = pRecord.launchedBy == null ? "" : pRecord.launchedBy;
			this.subject = pRecord.target;
			this.createdAt = pRecord.createdAt == null ? 0L : pRecord.createdAt.getTime();
			this.restored = true;
			this.state = pState;
			this.done = Math.max(0, pRecord.done);
			this.total = Math.max(this.done, pRecord.total);
			this.startedAt = pRecord.startedAt == null ? 0L : pRecord.startedAt.getTime();
			this.finishedAt = pRecord.finishedAt == null ? this.createdAt : pRecord.finishedAt.getTime();
			this.error = pRecord.message;
		}

		/** The job as the table records it. */
		synchronized Record record()
		{
			final Record r = new Record();
			r.id = this.id;
			r.kind = this.kind.name();
			r.state = this.state.name();
			r.target = this.subject;
			r.launchedBy = this.owner;
			r.createdAt = new java.util.Date(this.createdAt);
			r.startedAt = this.startedAt > 0 ? new java.util.Date(this.startedAt) : null;
			r.finishedAt = this.finishedAt > 0 ? new java.util.Date(this.finishedAt) : null;
			r.done = this.done;
			r.total = this.total;
			final String message = this.error != null ? this.error : this.note;
			r.message = message == null ? null : message.length() > 2000 ? message.substring(0, 2000) : message;
			return r;
		}

		public synchronized State state()
		{
			return this.state;
		}

		/** Moves the job when the move exists; false (and nothing changed) otherwise. */
		synchronized boolean moveTo(final State pNext)
		{
			if (!this.state.canMoveTo(pNext))
			{
				return false;
			}
			this.state = pNext;
			if (pNext == State.RUNNING)
			{
				this.startedAt = System.currentTimeMillis();
			}
			if (pNext.isFinished())
			{
				this.finishedAt = System.currentTimeMillis();
			}
			return true;
		}

		public boolean cancelRequested()
		{
			return this.cancelRequested;
		}

		public synchronized int done()
		{
			return this.done;
		}

		public synchronized int total()
		{
			return this.total;
		}

		/** What the work answered, once {@link State#DONE}; null otherwise. */
		public synchronized Object result()
		{
			return this.state == State.DONE ? this.result : null;
		}

		public synchronized String error()
		{
			return this.error;
		}

		/** Seconds since the job started (or was created, while it waits). */
		public synchronized long seconds()
		{
			final long from = this.startedAt > 0 ? this.startedAt : this.createdAt;
			final long to = this.finishedAt > 0 ? this.finishedAt : System.currentTimeMillis();
			return Math.max(0L, (to - from) / 1000L);
		}

		/** True when the progress changed (the checkpoint is then recorded). */
		synchronized boolean progress(final int pDone, final int pTotal)
		{
			final int done = Math.max(0, pDone);
			final int total = Math.max(done, pTotal);
			final boolean moved = done != this.done || total != this.total;
			this.done = done;
			this.total = total;
			return moved;
		}

		synchronized void finish(final State pState, final Object pResult, final String pError)
		{
			if (this.moveTo(pState))
			{
				this.result = pState == State.DONE ? pResult : null;
				this.error = pError;
				this.note = pState == State.DONE ? CatalogJobs.reportedErrors(pResult) : null;
			}
		}

		/** The job as the REST route and the screens' scripts read it; {@code result} is added by the caller. */
		public ObjectNode toJson()
		{
			final ObjectNode out = LlmTagging.MAPPER.createObjectNode();
			synchronized (this)
			{
				out.put("id", this.id);
				out.put("kind", this.kind.name());
				out.put("state", this.state.name());
				out.put("cancelRequested", this.cancelRequested);
				out.put("done", this.done);
				out.put("total", this.total);
				out.put("seconds", this.seconds());
				if (this.restored)
				{
					out.put("restored", true);
				}
				if (this.error != null)
				{
					out.put("error", this.error);
				}
			}
			return out;
		}
	}

	/**
	 * The errors a finished pass reported in its result (its {@code Report}, or the JSON of it the REST routes keep), joined;
	 * null when none. The screens show them from the result; this puts them in the task's {@code message} too. Pure.
	 */
	static String reportedErrors(final Object pResult)
	{
		final List<String> errors = new ArrayList<String>();
		if (pResult instanceof LlmTagging.Report)
		{
			errors.addAll(((LlmTagging.Report) pResult).errors);
		}
		else if (pResult instanceof GlossaryLlm.Report)
		{
			errors.addAll(((GlossaryLlm.Report) pResult).errors);
		}
		else if (pResult instanceof UsageDraft.Report)
		{
			errors.addAll(((UsageDraft.Report) pResult).errors);
		}
		else if (pResult instanceof com.fasterxml.jackson.databind.JsonNode)
		{
			for (final com.fasterxml.jackson.databind.JsonNode error : ((com.fasterxml.jackson.databind.JsonNode) pResult).path("errors"))
			{
				errors.add(error.asText());
			}
		}
		errors.removeIf(error -> error == null || error.trim().isEmpty());
		return errors.isEmpty() ? null : String.join(" | ", errors);
	}

	// ------------------------------------------------------------------ submitting

	/**
	 * Starts a job for this session, after the caller's own checks; null when the session lacks the job's catalog right.
	 * The right is asked again here so that no entry point can start a job of a wider right than it checked.
	 *
	 * @throws IllegalStateException when the user already has {@value #MAX_ACTIVE_PER_OWNER} jobs waiting or running,
	 *         or when the module is stopping
	 */
	public static Job submit(final Session pSession, final Kind pKind, final String pSubject, final Callable<?> pWork)
	{
		if (!CatalogRights.has(pSession, CatalogRights.job(pKind)))
		{
			CatalogRights.logDenied(pSession, "job " + pKind, CatalogRights.job(pKind));
			return null;
		}
		return CatalogJobs.submit(pKind, CatalogRights.userOf(pSession), pSubject, pWork);
	}

	/** The job without the session check (the rights are the caller's business); tests and {@link #submit(Session, Kind, String, Callable)}. */
	static Job submit(final Kind pKind, final String pOwner, final String pSubject, final Callable<?> pWork)
	{
		CatalogJobs.prune(System.currentTimeMillis());
		int active = 0;
		for (final Job job : CatalogJobs.JOBS.values())
		{
			if (job.owner.equals(pOwner) && !job.state().isFinished())
			{
				active++;
			}
		}
		if (active >= CatalogJobs.MAX_ACTIVE_PER_OWNER)
		{
			throw new IllegalStateException("too many jobs: " + active + " of yours are still waiting or running");
		}
		final Job job = new Job(pKind, pOwner, pSubject);
		CatalogJobs.JOBS.put(job.id, job);
		CatalogJobs.persist(job);
		final boolean accepted = CatalogJobs.runner.run(new Runnable()
		{
			@Override
			public void run()
			{
				CatalogJobs.execute(job, pWork);
			}
		});
		if (!accepted)
		{
			job.finish(State.FAILED, null, "the module is stopping");
			CatalogJobs.persist(job);
		}
		return job;
	}

	static void execute(final Job pJob, final Callable<?> pWork)
	{
		if (!pJob.moveTo(State.RUNNING))
		{
			return; // cancelled while it waited
		}
		CatalogJobs.persist(pJob);
		CatalogJobs.CURRENT.set(pJob);
		try
		{
			final Object result = pWork.call();
			if (pJob.cancelRequested())
			{
				pJob.finish(State.CANCELLED, null, null);
			}
			else
			{
				pJob.finish(State.DONE, result, null);
			}
		}
		catch (final CancellationException ex)
		{
			pJob.finish(State.CANCELLED, null, null);
		}
		catch (final Throwable ex)
		{
			LoggingCategory.getKernel().error("[data-catalog] job " + pJob.kind + " on " + pJob.subject + " failed: " + ex, ex);
			pJob.finish(State.FAILED, null, ex.getMessage() == null ? ex.toString() : ex.getMessage());
		}
		finally
		{
			CatalogJobs.CURRENT.remove();
			CatalogJobs.persist(pJob);
			CatalogJobs.purgeIfDue(System.currentTimeMillis(), false);
		}
	}

	// ------------------------------------------------------------------ inside a job

	/**
	 * A checkpoint of the work running on this thread, outside any job a no-op: records the progress ({@code pDone} of
	 * {@code pTotal} steps) and stops the work when its job was cancelled. Call it between two model calls and before
	 * writing, never inside a {@code catch (Exception)} that would swallow the stop.
	 *
	 * @throws CancellationException when the job was cancelled
	 */
	public static void step(final int pDone, final int pTotal)
	{
		final Job job = CatalogJobs.CURRENT.get();
		if (job == null)
		{
			return;
		}
		final boolean moved = job.progress(pDone, pTotal);
		if (moved)
		{
			CatalogJobs.persist(job);
		}
		if (job.cancelRequested())
		{
			throw new CancellationException("cancelled");
		}
	}

	// ------------------------------------------------------------------ reading and cancelling

	/** The job of that id if this caller may see it (its owner, or a catalog administrator); null otherwise. */
	public static Job find(final Session pSession, final String pId)
	{
		return CatalogJobs.find(pId, CatalogRights.userOf(pSession), CatalogRights.has(pSession, CatalogRights.Right.ADMINISTER));
	}

	static Job find(final String pId, final String pCaller, final boolean pAdministrator)
	{
		Job job = pId == null ? null : CatalogJobs.JOBS.get(pId);
		if (job == null && pId != null)
		{
			job = CatalogJobs.restore(pId);
		}
		return job == null || !pAdministrator && !job.owner.equals(pCaller) ? null : job;
	}

	/**
	 * The job of a task the memory no longer has (a restart, or finished more than {@value #KEEP_MINUTES} minutes ago), read
	 * from the table: finished, without its result. A task recorded as waiting or running that this run does not know was
	 * left by a stopped server: it reads INTERRUPTED. Null when there is no such task (or no table).
	 */
	static Job restore(final String pId)
	{
		final Store current = CatalogJobs.store;
		if (current == null || pId.length() > 40)
		{
			return null;
		}
		final Record record;
		try
		{
			record = current.load(pId);
		}
		catch (final RuntimeException ex)
		{
			CatalogJobs.storeWarning("background task " + pId + " not read", ex);
			return null;
		}
		final Kind kind = record == null ? null : Kind.named(record.kind);
		State state = record == null ? null : State.named(record.state);
		if (kind == null || state == null)
		{
			return null;
		}
		if (!state.isFinished())
		{
			state = State.INTERRUPTED;
			if (record.message == null)
			{
				record.message = CatalogJobs.INTERRUPTED_MESSAGE;
			}
		}
		return new Job(record, kind, state);
	}

	/** Asks the job to stop: a queued job ends at once, a running one at its next checkpoint. False when already finished. */
	public static boolean cancel(final Job pJob)
	{
		if (pJob == null || pJob.state().isFinished())
		{
			return false;
		}
		synchronized (pJob)
		{
			pJob.cancelRequested = true;
			if (pJob.state == State.QUEUED)
			{
				pJob.moveTo(State.CANCELLED); // a running job moves at its checkpoint, or when its work returns
			}
		}
		CatalogJobs.persist(pJob);
		return true;
	}

	/** Forgets finished jobs older than {@value #KEEP_MINUTES} minutes, and the oldest finished ones beyond {@value #MAX_JOBS}. */
	static void prune(final long pNow)
	{
		final List<Job> finished = new ArrayList<Job>();
		for (final Iterator<Job> it = CatalogJobs.JOBS.values().iterator(); it.hasNext();)
		{
			final Job job = it.next();
			if (!job.state().isFinished())
			{
				continue;
			}
			if (pNow - job.createdAt > TimeUnit.MINUTES.toMillis(CatalogJobs.KEEP_MINUTES))
			{
				it.remove();
			}
			else
			{
				finished.add(job);
			}
		}
		if (CatalogJobs.JOBS.size() > CatalogJobs.MAX_JOBS)
		{
			finished.sort((a, b) -> Long.compare(a.createdAt, b.createdAt));
			for (int i = 0; i < finished.size() && CatalogJobs.JOBS.size() > CatalogJobs.MAX_JOBS; i++)
			{
				CatalogJobs.JOBS.remove(finished.get(i).id);
			}
		}
	}

	/** Forgets a job in memory, as a restart does; tests only. */
	static void forget(final String pId)
	{
		CatalogJobs.JOBS.remove(pId);
	}

	/** Jobs waiting or running, for the status route. */
	public static int active()
	{
		int n = 0;
		for (final Job job : CatalogJobs.JOBS.values())
		{
			if (!job.state().isFinished())
			{
				n++;
			}
		}
		return n;
	}
}
