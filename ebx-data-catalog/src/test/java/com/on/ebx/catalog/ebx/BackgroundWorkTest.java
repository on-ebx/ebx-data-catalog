package com.on.ebx.catalog.ebx;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Audit D-13: the module's background thread stops with the repository, within a bound, and can start again. */
public final class BackgroundWorkTest
{
	public static void main(final String[] args) throws Exception
	{
		final BackgroundWork work = new BackgroundWork("catalog-test-work");
		// audit D-32: the state the status route reports
		check("ready".equals(work.state()), "a fresh work accepts tasks and has no thread yet");

		// a task runs on a named daemon thread
		final AtomicReference<Thread> ran = new AtomicReference<Thread>();
		final CountDownLatch done = new CountDownLatch(1);
		work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				ran.set(Thread.currentThread());
				done.countDown();
			}
		}, 0, TimeUnit.MILLISECONDS);
		check(done.await(5, TimeUnit.SECONDS), "a scheduled task runs");
		check("working".equals(work.state()), "once a task was scheduled the thread exists");
		check(ran.get().isDaemon() && "catalog-test-work".equals(ran.get().getName()), "on the module's named daemon thread");

		// stop: what waits never runs, what runs is interrupted, the thread ends
		final AtomicBoolean later = new AtomicBoolean(false);
		final AtomicBoolean interrupted = new AtomicBoolean(false);
		final CountDownLatch started = new CountDownLatch(1);
		work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				started.countDown();
				try
				{
					Thread.sleep(60000L);
				}
				catch (final InterruptedException ex)
				{
					interrupted.set(true);
				}
			}
		}, 0, TimeUnit.MILLISECONDS);
		work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				later.set(true);
			}
		}, 200, TimeUnit.MILLISECONDS);
		check(started.await(5, TimeUnit.SECONDS), "the long task started");
		final Thread worker = ran.get();
		check(work.stop(5000L), "stop returns true once the running task gave way");
		check("stopped".equals(work.state()), "a stopped work says so");
		check(interrupted.get(), "the running task was interrupted");
		worker.join(5000L);
		check(!worker.isAlive(), "the thread is gone: nothing keeps the web application's class loader");
		Thread.sleep(400L);
		check(!later.get(), "a task that was waiting never runs after the stop");
		check(work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				later.set(true);
			}
		}, 0, TimeUnit.MILLISECONDS) == null, "nothing is scheduled once stopped");
		check(work.stop(1000L), "stopping twice is harmless");

		// start again (a repository that restarts in the same web application)
		work.start();
		check("ready".equals(work.state()), "started again: accepting, the thread comes with the next task");
		final CountDownLatch again = new CountDownLatch(1);
		check(work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				again.countDown();
			}
		}, 0, TimeUnit.MILLISECONDS) != null && again.await(5, TimeUnit.SECONDS), "work resumes after a start");

		// a task that ignores the interruption: the wait is bounded
		final CountDownLatch release = new CountDownLatch(1);
		final CountDownLatch stubbornStarted = new CountDownLatch(1);
		work.schedule(new Runnable()
		{
			@Override
			public void run()
			{
				stubbornStarted.countDown();
				boolean wait = true;
				while (wait)
				{
					try
					{
						wait = !release.await(10, TimeUnit.SECONDS);
					}
					catch (final InterruptedException ignored)
					{
						// a blocking call that does not react to the interruption (a socket read)
					}
				}
			}
		}, 0, TimeUnit.MILLISECONDS);
		check(stubbornStarted.await(5, TimeUnit.SECONDS), "the stubborn task started");
		final long before = System.currentTimeMillis();
		check(!work.stop(300L), "stop reports a task still running");
		check(System.currentTimeMillis() - before < 3000L, "and does not wait beyond its bound");
		release.countDown();
		System.out.println("PASS: background work (daemon thread, stop cancels and interrupts within a bound, nothing scheduled once stopped, restartable)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
