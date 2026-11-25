package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Audit D2-04: the token of the tables is the only invalidation of an index (no kind ages out since D2-03 stores the trust score), the locks are dropped
 * with the entries, and the cache is capped in estimated bytes as well as in entries.
 */
public final class IndexCacheTest
{
	private static long now = 1000000L;

	public static void main(final String[] args)
	{
		IndexCache.clock = new IndexCache.Clock()
		{
			@Override
			public long now()
			{
				return IndexCacheTest.now;
			}
		};
		final long entries = IndexCache.maxEntries, bytes = IndexCache.maxBytes;
		try
		{
			unchangedTokenNeverRebuilds();
			changedTokenRebuilds();
			everyKindFollowsOnlyTheToken();
			locksAreBounded();
			byteCapEvicts();
			sizerIsReasonable();
		}
		finally
		{
			IndexCache.maxEntries = (int) entries;
			IndexCache.maxBytes = bytes;
			IndexCache.clear();
		}
		System.out.println("IndexCacheTest OK");
	}

	private static IndexCache.Builder<List<String>> counting(final AtomicInteger pBuilds, final int pRows)
	{
		return new IndexCache.Builder<List<String>>()
		{
			@Override
			public List<String> build()
			{
				pBuilds.incrementAndGet();
				final List<String> rows = new ArrayList<String>();
				for (int i = 0; i < pRows; i++)
					rows.add("row-" + i + "-0123456789");
				return rows;
			}
		};
	}

	private static void unchangedTokenNeverRebuilds()
	{
		IndexCache.clear();
		final AtomicInteger builds = new AtomicInteger();
		IndexCache.get("people|ds|x|alice|r", 7L, counting(builds, 10));
		now += 11 * 60 * 1000L;
		IndexCache.get("people|ds|x|alice|r", 7L, counting(builds, 10));
		now += 50 * 60 * 1000L;
		IndexCache.get("people|ds|x|alice|r", 7L, counting(builds, 10));
		check(builds.get() == 1, "two reads 11 minutes apart (and an hour later) with the same token build once, got " + builds.get());
	}

	private static void changedTokenRebuilds()
	{
		IndexCache.clear();
		final AtomicInteger builds = new AtomicInteger();
		IndexCache.get("people|ds|x|alice|r", 7L, counting(builds, 10));
		IndexCache.get("people|ds|x|alice|r", 8L, counting(builds, 10));
		check(builds.get() == 2, "a changed token rebuilds");
	}

	/** D2-03: the trust score is a stored field, so even the kinds that held it are rebuilt only when the token moves, however old. */
	private static void everyKindFollowsOnlyTheToken()
	{
		IndexCache.clear();
		final AtomicInteger builds = new AtomicInteger();
		for (final String kind : new String[] { "assets", "assetIndex", "productIndex", "marketIndex" })
		{
			IndexCache.get(kind + "|ds|x|alice|r", 1L, counting(builds, 10));
		}
		now += 30L * 24 * 3600 * 1000L;
		for (final String kind : new String[] { "assets", "assetIndex", "productIndex", "marketIndex" })
		{
			IndexCache.get(kind + "|ds|x|alice|r", 1L, counting(builds, 10));
		}
		check(builds.get() == 4, "a month later with the same token: no rebuild, whatever the kind");
	}

	private static void locksAreBounded()
	{
		IndexCache.clear();
		final AtomicInteger builds = new AtomicInteger();
		for (int i = 0; i < 1000; i++)
			IndexCache.get("assets|ds|x|alice|r|" + i, i, counting(builds, 1));
		check(IndexCache.lockCount() <= IndexCache.maxEntries, "locks follow the entries: " + IndexCache.lockCount());
		check(IndexCache.entryCount() <= IndexCache.maxEntries, "entries bounded: " + IndexCache.entryCount());
	}

	private static void byteCapEvicts()
	{
		IndexCache.clear();
		final AtomicInteger builds = new AtomicInteger();
		IndexCache.get("people|ds|x|a|r", 1L, counting(builds, 2000));
		final long one = IndexCache.estimatedBytes();
		check(one > 2000 * 20, "a 2000-row index is estimated at more than its characters: " + one);
		IndexCache.maxBytes = one * 2 + one / 2;
		for (int i = 0; i < 6; i++)
			IndexCache.get("people|ds|x|u" + i + "|r", 1L, counting(builds, 2000));
		check(IndexCache.entryCount() <= 2, "the byte cap keeps two of these entries, kept " + IndexCache.entryCount());
		check(IndexCache.estimatedBytes() <= IndexCache.maxBytes, "bytes within the cap");
		// the newest entry is served from the cache, not rebuilt
		final int before = builds.get();
		IndexCache.get("people|ds|x|u5|r", 1L, counting(builds, 2000));
		check(builds.get() == before, "the newest entry stays");
		// an entry larger than the cap alone is still kept (the newest always stays)
		IndexCache.maxBytes = 10;
		IndexCache.get("people|ds|x|big|r", 1L, counting(builds, 2000));
		check(IndexCache.entryCount() == 1, "only the newest remains under an impossible cap");
	}

	private static void sizerIsReasonable()
	{
		final List<String> rows = new ArrayList<String>();
		for (int i = 0; i < 100000; i++)
			rows.add("k" + i);
		final IndexSizer.Size size = IndexSizer.estimate(rows);
		check(size.rows == 100000, "rows counted: " + size.rows);
		check(size.bytes > 100000 * 40L && size.bytes < 100000 * 200L, "100,000 short strings: " + size.bytes);
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
