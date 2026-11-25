package com.on.ebx.catalog.ebx;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * One daemon thread for deferred work of the module (the language-model pass, the catch-up of the tag
 * reviews), stopped with the repository. A thread left running after the web application stops keeps its
 * class loader, and every class of the module, in memory; its tasks would also call a repository that is
 * gone. The thread is created at the first task and again after a stop followed by a start, so a repository
 * that restarts in the same web application finds it working.
 */
final class BackgroundWork
{
	private final String threadName;
	private ScheduledExecutorService executor;
	private boolean stopped;

	BackgroundWork(final String pThreadName)
	{
		this.threadName = pThreadName;
	}

	/** Accepts tasks again after a {@link #stop} (repository startup). */
	synchronized void start()
	{
		this.stopped = false;
	}

	/** Runs the task after the delay; null, and nothing scheduled, once stopped. */
	synchronized ScheduledFuture<?> schedule(final Runnable pTask, final long pDelay, final TimeUnit pUnit)
	{
		if (this.stopped)
		{
			return null;
		}
		if (this.executor == null)
		{
			final String name = this.threadName;
			this.executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory()
			{
				@Override
				public Thread newThread(final Runnable pRunnable)
				{
					final Thread thread = new Thread(pRunnable, name);
					thread.setDaemon(true);
					return thread;
				}
			});
		}
		return this.executor.schedule(pTask, pDelay, pUnit);
	}

	/**
	 * Drops what waits, interrupts what runs and waits up to {@code pWaitMs} for the thread to end. False when
	 * a task was still running at the end of the wait (a call that does not react to the interruption: the
	 * thread ends with it, nothing new starts).
	 */
	boolean stop(final long pWaitMs)
	{
		final ScheduledExecutorService current;
		synchronized (this)
		{
			this.stopped = true;
			current = this.executor;
			this.executor = null;
		}
		if (current == null)
		{
			return true;
		}
		current.shutdownNow();
		try
		{
			return current.awaitTermination(Math.max(0L, pWaitMs), TimeUnit.MILLISECONDS);
		}
		catch (final InterruptedException ex)
		{
			Thread.currentThread().interrupt();
			return false;
		}
	}

	String threadName()
	{
		return this.threadName;
	}

	/**
	 * What the status route reports: {@code stopped} (the repository shut down: nothing is accepted), {@code working} (the
	 * thread exists: a task ran or waits) or {@code ready} (accepting tasks, none scheduled yet, so no thread).
	 */
	synchronized String state()
	{
		return this.stopped ? "stopped" : this.executor != null ? "working" : "ready";
	}
}
