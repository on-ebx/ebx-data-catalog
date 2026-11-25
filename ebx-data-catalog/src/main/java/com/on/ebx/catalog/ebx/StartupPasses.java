package com.on.ebx.catalog.ebx;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.orchestranetworks.service.LoggingCategory;

/**
 * Audit D2-06: the one-time repair passes that read whole tables ({@link ColumnPlaceholders#sweepOnce},
 * {@link KeyMigration#sweepOnce}, {@link ExternalApprovals#scrubIssuedLinks}) no longer run inside the installation, on the
 * thread that boots EBX with {@link CatalogInstaller#install} holding its lock: they run once per server start on a daemon
 * thread of their own, after the installation has returned, so the module is ready at once whatever the number of columns.
 * Each pass is idempotent and only ever removes or rewrites leftovers of an older version, so running it a moment after the
 * start changes nothing the users could see in between. {@code -Debx.catalog.startup.sweeps=off} skips them altogether (an
 * operator whose catalog went through one start of this version has nothing left for them to do); {@code deferred} is the default.
 * <p>
 * Why no "already done" marker stored in the catalog: it needs a row in the data model (a new field or table), and a schema
 * change belongs to a lot of its own; the deferral and the switch remove the cost from the start, which a marker alone would
 * still pay on the first start after each upgrade.
 * <p>
 * The thread is not pooled: it ends with the last pass, so nothing keeps a class loader of the module alive after the work.
 */
final class StartupPasses
{
	static final String PROP_MODE = "ebx.catalog.startup.sweeps";
	static final String THREAD_NAME = "data-catalog-startup-passes";

	/** One server start schedules the passes once (the installation may run again on a REST call). */
	static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);

	private StartupPasses()
	{
	}

	/** A named repair pass; {@link #run} may throw, the failure is logged and the next pass runs. */
	abstract static class Pass
	{
		final String name;

		Pass(final String pName)
		{
			this.name = pName;
		}

		abstract void run() throws Exception;
	}

	/** {@code deferred} (default) or {@code off}; anything else reads as the default. */
	static String mode()
	{
		final String raw = System.getProperty(StartupPasses.PROP_MODE);
		return raw != null && "off".equalsIgnoreCase(raw.trim()) ? "off" : "deferred";
	}

	/**
	 * Hands the passes to a daemon thread and returns at once (the thread, for a caller that wants to wait for it; null when
	 * nothing was started: mode {@code off}, or already scheduled in this server run). Never runs a pass on the calling thread.
	 */
	static Thread schedule(final List<Pass> pPasses, final String pMode, final LoggingCategory pLog)
	{
		if ("off".equals(pMode))
		{
			StartupPasses.log(pLog, false, "startup repair passes skipped (" + StartupPasses.PROP_MODE + "=off)");
			return null;
		}
		if (pPasses.isEmpty() || !StartupPasses.SCHEDULED.compareAndSet(false, true))
		{
			return null;
		}
		final Thread thread = new Thread(new Runnable()
		{
			@Override
			public void run()
			{
				for (final Pass pass : pPasses)
				{
					if (Thread.currentThread().isInterrupted())
					{
						return;
					}
					try
					{
						pass.run();
					}
					catch (final Exception ex)
					{
						StartupPasses.log(pLog, true, "startup pass " + pass.name + " failed: " + ex);
					}
					catch (final LinkageError ex)
					{
						StartupPasses.log(pLog, true, "startup pass " + pass.name + " stopped (the module is shutting down): " + ex);
						return;
					}
				}
			}
		}, StartupPasses.THREAD_NAME);
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	private static void log(final LoggingCategory pLog, final boolean pWarn, final String pMessage)
	{
		if (pLog == null)
		{
			return;
		}
		try
		{
			if (pWarn) pLog.warn("[data-catalog] " + pMessage);
			else pLog.info("[data-catalog] " + pMessage);
		}
		catch (final RuntimeException | LinkageError ex)
		{
			// the log itself is shutting down
		}
	}
}
