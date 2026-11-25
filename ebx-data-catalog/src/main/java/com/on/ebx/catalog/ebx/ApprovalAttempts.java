package com.on.ebx.catalog.ebx;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Audit D2-07: failed attempts on the anonymous approval page, counted in a sliding window so that a robot hammering
 * the address with forged links is answered 429 before anything is read. Three counters answer one question each: how many
 * failures from this address, on this request number, and in all (the address comes from a header a caller can vary, so the
 * global bound is what keeps the repository reads of a forger finite). Only failures count: a link that verifies costs the
 * owner nothing. Kept in memory per node, like the explorers' caches; a restart forgets them.
 */
public final class ApprovalAttempts
{
	/** JVM properties (restart): failures per window per address, per request number, and in all. */
	public static final String PROP_ADDRESS = "ebx.catalog.approval.maxFailuresPerAddress";
	public static final String PROP_REQUEST = "ebx.catalog.approval.maxFailuresPerRequest";
	public static final String PROP_GLOBAL = "ebx.catalog.approval.maxFailuresTotal";
	public static final int DEFAULT_ADDRESS = 20;
	public static final int DEFAULT_REQUEST = 10;
	public static final int DEFAULT_GLOBAL = 300;
	public static final long WINDOW_MS = 60000L;
	static final int MAX_KEYS = 10000;

	private final int max;
	private final long windowMs;
	private final Map<String, ArrayDeque<Long>> failures = new HashMap<String, ArrayDeque<Long>>();

	public ApprovalAttempts(final int pMax, final long pWindowMs)
	{
		this.max = Math.max(1, pMax);
		this.windowMs = Math.max(1L, pWindowMs);
	}

	/** True when {@code pKey} has already failed {@code max} times within the window. */
	public synchronized boolean blocked(final String pKey, final long pNow)
	{
		final ArrayDeque<Long> times = this.failures.get(pKey);
		if (times == null)
		{
			return false;
		}
		this.expire(times, pNow);
		if (times.isEmpty())
		{
			this.failures.remove(pKey);
			return false;
		}
		return times.size() >= this.max;
	}

	public synchronized void failure(final String pKey, final long pNow)
	{
		if (this.failures.size() >= ApprovalAttempts.MAX_KEYS && !this.failures.containsKey(pKey))
		{
			this.sweep(pNow);
			if (this.failures.size() >= ApprovalAttempts.MAX_KEYS)
			{
				return; // the global counter still bounds the work; a flood of fresh keys must not grow the heap
			}
		}
		ArrayDeque<Long> times = this.failures.get(pKey);
		if (times == null)
		{
			times = new ArrayDeque<Long>();
			this.failures.put(pKey, times);
		}
		this.expire(times, pNow);
		times.addLast(Long.valueOf(pNow));
		while (times.size() > this.max)
		{
			times.removeFirst();
		}
	}

	synchronized int keys()
	{
		return this.failures.size();
	}

	private void expire(final ArrayDeque<Long> pTimes, final long pNow)
	{
		while (!pTimes.isEmpty() && pNow - pTimes.peekFirst().longValue() >= this.windowMs)
		{
			pTimes.removeFirst();
		}
	}

	private void sweep(final long pNow)
	{
		for (final Iterator<Map.Entry<String, ArrayDeque<Long>>> it = this.failures.entrySet().iterator(); it.hasNext();)
		{
			final ArrayDeque<Long> times = it.next().getValue();
			this.expire(times, pNow);
			if (times.isEmpty())
			{
				it.remove();
			}
		}
	}

	// ------------------------------------------------------------------ the page's counters

	private static final ApprovalAttempts BY_ADDRESS = new ApprovalAttempts(ApprovalAttempts.property(ApprovalAttempts.PROP_ADDRESS, ApprovalAttempts.DEFAULT_ADDRESS), ApprovalAttempts.WINDOW_MS);
	private static final ApprovalAttempts BY_REQUEST = new ApprovalAttempts(ApprovalAttempts.property(ApprovalAttempts.PROP_REQUEST, ApprovalAttempts.DEFAULT_REQUEST), ApprovalAttempts.WINDOW_MS);
	private static final ApprovalAttempts TOTAL = new ApprovalAttempts(ApprovalAttempts.property(ApprovalAttempts.PROP_GLOBAL, ApprovalAttempts.DEFAULT_GLOBAL), ApprovalAttempts.WINDOW_MS);

	/** Whether the page must answer 429 now: this address, this request number (null when the token names none) or the whole page has failed too often. */
	public static boolean pageBlocked(final String pAddress, final String pRequestId)
	{
		final long now = System.currentTimeMillis();
		return ApprovalAttempts.BY_ADDRESS.blocked("a:" + pAddress, now) || pRequestId != null && ApprovalAttempts.BY_REQUEST.blocked("r:" + pRequestId, now)
			|| ApprovalAttempts.TOTAL.blocked("*", now);
	}

	/** Records a link that did not verify. */
	public static void pageFailure(final String pAddress, final String pRequestId)
	{
		final long now = System.currentTimeMillis();
		ApprovalAttempts.BY_ADDRESS.failure("a:" + pAddress, now);
		if (pRequestId != null)
		{
			ApprovalAttempts.BY_REQUEST.failure("r:" + pRequestId, now);
		}
		ApprovalAttempts.TOTAL.failure("*", now);
	}

	static int property(final String pName, final int pDefault)
	{
		try
		{
			final String value = System.getProperty(pName);
			final int parsed = value == null || value.trim().isEmpty() ? pDefault : Integer.parseInt(value.trim());
			return parsed > 0 ? parsed : pDefault;
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}
}
