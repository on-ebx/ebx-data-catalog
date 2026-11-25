package com.on.ebx.catalog.ebx.ui;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;

/**
 * What the explorers compute once per dataset and per reader and reuse until a table they read changes: the facts of every
 * asset (column figures, trust score), the product memberships, the facet indexes. An entry is keyed by what it is, the
 * dataspace and dataset, and the login of the reader (audit D-09: it is built under that reader's session, so it never holds
 * a record their permissions hide from them); it is reused while the change token of its tables is the same
 * ({@link AdaptationTable#getLastModificationDate()}, read without scanning a record) and for at most {@link #MAX_AGE_MS}.
 * At most {@link #MAX_ENTRIES} entries are kept, the least recently used dropped first.
 * <p>
 * Rule of 2026-10-14: the key also holds the fingerprint of the fields EBX hides from the reader ({@link #rights}, re-read
 * every {@link #RIGHTS_TTL_MS}), an index is built at the dataset level of the field rules, and every query of an index is
 * restricted to the keys the reader may read now ({@link #visibleKeys}, a keys-only request kept 60 s): a rights change
 * that touches no table date still reaches the counts, the search and the pages within a minute.
 */
final class IndexCache
{
	/**
	 * D2-04: an entry is reused for as long as the change token of its tables is the same: the token is the only invalidation.
	 * Audit D2-03 stores the trust score (a field of Asset and DataProduct, so a table), which removed the one dependence on the
	 * clock: no kind ages out any more.
	 */
	static final long MAX_AGE_MS = 10 * 60 * 1000L;
	static final int MAX_ENTRIES = 24;
	/** Default ceiling of the estimated bytes held by {@link #CACHE} (JVM property {@code ebx.catalog.index.maxBytes}). */
	static final long MAX_BYTES = 256L * 1024L * 1024L;

	static volatile long maxBytes = IndexCache.longProperty("ebx.catalog.index.maxBytes", IndexCache.MAX_BYTES);
	static volatile int maxEntries = (int) IndexCache.longProperty("ebx.catalog.index.maxEntries", IndexCache.MAX_ENTRIES);

	/** The time source of the ages; a test replaces it. */
	interface Clock
	{
		long now();
	}

	static volatile Clock clock = new Clock()
	{
		@Override
		public long now()
		{
			return System.currentTimeMillis();
		}
	};

	private static long longProperty(final String pName, final long pDefault)
	{
		final String v = System.getProperty(pName);
		if (v == null || v.trim().isEmpty()) return pDefault;
		try
		{
			final long n = Long.parseLong(v.trim());
			return n > 0 ? n : pDefault;
		}
		catch (final NumberFormatException bad)
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] JVM property " + pName + "=" + v + " is not a positive number, the default " + pDefault + " is used.");
			return pDefault;
		}
	}

	private static final class Cached
	{
		final Object value;
		final long token;
		final long builtAt;
		final long bytes;

		Cached(final Object pValue, final long pToken)
		{
			this(pValue, pToken, 0);
		}

		Cached(final Object pValue, final long pToken, final long pBytes)
		{
			this.value = pValue;
			this.token = pToken;
			this.builtAt = IndexCache.clock.now();
			this.bytes = pBytes;
		}
	}

	/** Entries in access order, dropped (oldest use first) beyond {@link #maxEntries} or {@link #maxBytes}: see {@link #evict}. */
	private static final Map<String, Cached> CACHE = new LinkedHashMap<String, Cached>(32, 0.75f, true);
	private static long cacheBytes;
	/** One lock per key being built, kept and dropped with the entries ({@link #maxEntries}, oldest use first): D2-04, it used to keep every key ever built. */
	private static final Map<String, Object> LOCKS = new LinkedHashMap<String, Object>(32, 0.75f, true);

	/** Builds a value of the cache. */
	interface Builder<T>
	{
		T build();
	}

	private IndexCache()
	{
	}

	/**
	 * The key of an entry: what it is, where, for whom, and which fields EBX hides from them (rule of 2026-10-14: a field rule
	 * changed for the reader touches no table date, so the fingerprint of their hidden fields is part of the key; it is
	 * recomputed at most every {@link #RIGHTS_TTL_MS}).
	 */
	static String key(final String pKind, final Adaptation pDataset, final Session pSession, final Path... pTables)
	{
		final String who = IndexCache.who(pSession);
		final StringBuilder key = new StringBuilder(pKind).append('|').append(pDataset.getHome().getKey().format()).append('|').append(pDataset.getAdaptationName().getStringName())
			.append('|').append(who).append('|').append(IndexCache.rights(pDataset, pSession));
		// second pass of 2026-10-14: the records the reader may read in every table the entry is built from, so that a record access
		// rule changed for them (no table date moves) rebuilds the entry within RIGHTS_TTL_MS: the rows of the main table and the
		// figures drawn from the others (columns per asset, drift per source, members per product)
		for (final Path table : pTables)
			key.append('|').append(IndexCache.visibleToken(pDataset, table, pSession));
		return key.toString();
	}

	/** Above this many readable records a table's visible token is the engine's count alone (logged once): the cost cap of {@link #visibleToken}. */
	static final int TOKEN_MAX_KEYS = 100000;
	private static volatile boolean tokenCapLogged;

	/**
	 * A short text that changes when the set of records of a table the reader may read changes: their number and an
	 * order-independent hash of their keys, from one keys-only request under the reader's session, kept per (reader, change
	 * token of the table) for at most {@link #RIGHTS_TTL_MS}. Past {@link #TOKEN_MAX_KEYS} records, the count only (a rule that
	 * swaps records one for one is then seen at the next rebuild). Empty without a session.
	 */
	static String visibleToken(final Adaptation pDataset, final Path pTable, final Session pSession)
	{
		if (pSession == null || pDataset.getSchemaNode().getNode(pTable) == null) return "";
		final long token = IndexCache.token(pDataset, pTable);
		final String key = "vtoken|" + IndexCache.who(pSession) + "|" + pDataset.getHome().getKey().format() + "|" + pDataset.getAdaptationName().getStringName() + "|" + pTable.format();
		synchronized (IndexCache.RIGHTS)
		{
			final Cached e = IndexCache.RIGHTS.get(key);
			if (e != null && e.token == token && IndexCache.clock.now() - e.builtAt < IndexCache.RIGHTS_TTL_MS) return (String) e.value;
		}
		String value;
		try
		{
			final long size = ExplorerReads.size(pDataset.getTable(pTable), null, pSession);
			if (size > IndexCache.TOKEN_MAX_KEYS)
			{
				if (!IndexCache.tokenCapLogged)
				{
					IndexCache.tokenCapLogged = true;
					com.orchestranetworks.service.LoggingCategory.getKernel().info("[data-catalog] table " + pTable.format() + " holds " + size + " records readable by " + IndexCache.who(pSession)
						+ ", more than " + IndexCache.TOKEN_MAX_KEYS + ": a change of record rights there reaches the explorers' figures through the record count only, else at the next rebuild. Logged once.");
				}
				value = "n" + size;
			}
			else
			{
				value = IndexCache.setToken(ExplorerReads.keys(pDataset.getTable(pTable), null, IndexCache.TOKEN_MAX_KEYS + 1, pSession));
			}
		}
		catch (final RuntimeException denied)
		{
			value = "denied";
		}
		synchronized (IndexCache.RIGHTS)
		{
			IndexCache.RIGHTS.put(key, new Cached(value, token));
		}
		return value;
	}

	/** The count and an order-independent 64-bit hash of a set of keys. Pure. */
	static String setToken(final java.util.Collection<String> pKeys)
	{
		long sum = 0, xor = 0;
		for (final String k : pKeys)
		{
			long h = k.hashCode() * 0x9E3779B97F4A7C15L;
			h ^= h >>> 31;
			sum += h;
			xor ^= h * 0xBF58476D1CE4E5B9L;
		}
		return pKeys.size() + ":" + Long.toHexString(sum) + ":" + Long.toHexString(xor);
	}

	/** Above this many readable records of a table, the record-dependent field rules stay at the dataset level in the explorers' counts and sorts (logged once). */
	static final int EXACT_MAX_RECORDS = 5000;
	private static final java.util.Set<String> EXACT_CAP_LOGGED = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

	/** What a screen derives from one record whose fields {@code pHidden} (among those it asked) EBX hides from the reader on that record. */
	interface Masker
	{
		FacetIndex.RowMask mask(Adaptation pRecord, java.util.Set<Path> pHidden);
	}

	/**
	 * Second pass of 2026-10-14, exact counts and sorts: for each record of a table the reader may read, the fields of
	 * {@code pFields} EBX hides on THAT record (record-dependent rules, which an index built at the dataset level cannot see),
	 * turned into a {@link FacetIndex.RowMask} by {@code pMasker}; only records with something hidden are listed. One streaming
	 * read under the reader's session and one permission evaluation per (record, field visible in the dataset), kept like
	 * {@link #visibleKeys} (reader, change token of the table, {@link #RIGHTS_TTL_MS}). Null without a session, and above
	 * {@link #EXACT_MAX_RECORDS} readable records (logged once per table): the counts and sorts then keep the dataset-level answer.
	 */
	static Map<String, FacetIndex.RowMask> recordMasks(final String pKind, final Adaptation pDataset, final Path pTable, final Session pSession, final java.util.List<Path> pFields,
		final Masker pMasker)
	{
		if (pSession == null || pDataset.getSchemaNode().getNode(pTable) == null) return null;
		final long token = IndexCache.token(pDataset, pTable);
		final String key = "masks|" + pKind + "|" + IndexCache.who(pSession) + "|" + pDataset.getHome().getKey().format() + "|" + pDataset.getAdaptationName().getStringName() + "|" + pTable.format();
		synchronized (IndexCache.RIGHTS)
		{
			final Cached e = IndexCache.RIGHTS.get(key);
			if (e != null && e.token == token && IndexCache.clock.now() - e.builtAt < IndexCache.RIGHTS_TTL_MS)
			{
				@SuppressWarnings("unchecked")
				final Map<String, FacetIndex.RowMask> masks = (Map<String, FacetIndex.RowMask>) e.value;
				return masks;
			}
		}
		Map<String, FacetIndex.RowMask> masks;
		try
		{
			masks = IndexCache.computeMasks(pDataset, pTable, pSession, pFields, pMasker);
		}
		catch (final RuntimeException failure)
		{
			masks = null;
		}
		synchronized (IndexCache.RIGHTS)
		{
			IndexCache.RIGHTS.put(key, new Cached(masks, token));
		}
		return masks;
	}

	private static Map<String, FacetIndex.RowMask> computeMasks(final Adaptation pDataset, final Path pTable, final Session pSession, final java.util.List<Path> pFields, final Masker pMasker)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.of(pSession, IndexCache.EXACT_MAX_RECORDS * Math.max(1, pFields.size()));
		// a field hidden in the whole dataset is already left out of every facet and sort (ExplorerRights): only the others are asked per record
		final java.util.List<Path> asked = access.visible(pDataset, pTable, pFields);
		final Map<String, FacetIndex.RowMask> out = new java.util.HashMap<String, FacetIndex.RowMask>();
		if (asked.isEmpty()) return out;
		final long size = ExplorerReads.size(pDataset.getTable(pTable), null, pSession);
		if (size < 0 || size > IndexCache.EXACT_MAX_RECORDS)
		{
			if (IndexCache.EXACT_CAP_LOGGED.add(pTable.format()))
			{
				com.orchestranetworks.service.LoggingCategory.getKernel().info("[data-catalog] " + (size < 0 ? "an unknown number of" : String.valueOf(size)) + " records of " + pTable.format()
					+ " are readable by " + IndexCache.who(pSession) + ", more than " + IndexCache.EXACT_MAX_RECORDS
					+ ": the explorers' facet counts and sorts on that table answer record-dependent field rules at the dataset level (the cards themselves stay exact). Logged once per table.");
			}
			return null;
		}
		final boolean[] approximate = new boolean[1];
		CatalogFacts.each(pDataset.getTable(pTable), pSession, new CatalogFacts.RowAction()
		{
			@Override
			public void accept(final Adaptation pRecord)
			{
				final java.util.Set<Path> hidden = new java.util.LinkedHashSet<Path>();
				for (final Path field : asked)
					if (access.hidden(pRecord, field)) hidden.add(field);
				if (access.approximate()) approximate[0] = true;
				if (hidden.isEmpty()) return;
				final FacetIndex.RowMask mask = pMasker.mask(pRecord, hidden);
				if (mask != null && !mask.isEmpty()) out.put(pRecord.getOccurrencePrimaryKey().format(), mask);
			}
		});
		return approximate[0] ? null : out;
	}

	static String who(final Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? "" : pSession.getUserReference().getUserId();
	}

	/** How long a reader's rights (hidden fields, visible records) are trusted before they are read again from EBX. */
	static final long RIGHTS_TTL_MS = 60 * 1000L;
	private static final int RIGHTS_ENTRIES = 256;
	private static final Map<String, Cached> RIGHTS = new LinkedHashMap<String, Cached>(64, 0.75f, true)
	{
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(final Map.Entry<String, Cached> pEldest)
		{
			return this.size() > IndexCache.RIGHTS_ENTRIES;
		}
	};

	/** The fingerprint of the fields hidden from the reader in the dataset ({@link com.on.ebx.catalog.ebx.FieldAccess#fingerprint}), kept 60 s. */
	static String rights(final Adaptation pDataset, final Session pSession)
	{
		if (pSession == null) return "";
		final String key = "fields|" + IndexCache.who(pSession) + "|" + pDataset.getHome().getKey().format() + "|" + pDataset.getAdaptationName().getStringName();
		synchronized (IndexCache.RIGHTS)
		{
			final Cached e = IndexCache.RIGHTS.get(key);
			if (e != null && IndexCache.clock.now() - e.builtAt < IndexCache.RIGHTS_TTL_MS) return (String) e.value;
		}
		final String fingerprint = com.on.ebx.catalog.ebx.FieldAccess.forSession(pSession).fingerprint(pDataset);
		synchronized (IndexCache.RIGHTS)
		{
			IndexCache.RIGHTS.put(key, new Cached(fingerprint, 0));
		}
		return fingerprint;
	}

	/**
	 * The primary keys of the records of a table the reader may read NOW, by a keys-only request under their session, kept per
	 * (reader, change token of the table) for at most {@link #RIGHTS_TTL_MS}: the set every count, search and page of a cached
	 * index is restricted to, so that a record access rule changed for the reader applies within a minute even though the index
	 * itself is kept longer. Null without a session (no restriction).
	 */
	static java.util.Set<String> visibleKeys(final Adaptation pDataset, final Path pTable, final Session pSession)
	{
		if (pSession == null || pDataset.getSchemaNode().getNode(pTable) == null) return null;
		final long token = IndexCache.token(pDataset, pTable);
		final String key = "keys|" + IndexCache.who(pSession) + "|" + pDataset.getHome().getKey().format() + "|" + pDataset.getAdaptationName().getStringName() + "|" + pTable.format();
		synchronized (IndexCache.RIGHTS)
		{
			final Cached e = IndexCache.RIGHTS.get(key);
			if (e != null && e.token == token && IndexCache.clock.now() - e.builtAt < IndexCache.RIGHTS_TTL_MS)
			{
				@SuppressWarnings("unchecked")
				final java.util.Set<String> keys = (java.util.Set<String>) e.value;
				return keys;
			}
		}
		java.util.Set<String> keys;
		try
		{
			// D2-04: never the whole table. Past TOKEN_MAX_KEYS readable records the set is not kept (null = no per-minute restriction): the
			// index itself was built under this reader's session, and the count in its key (visibleToken) rebuilds it when records come or go
			final long size = ExplorerReads.size(pDataset.getTable(pTable), null, pSession);
			if (size > IndexCache.TOKEN_MAX_KEYS)
			{
				IndexCache.logTokenCap(pTable, size, pSession);
				keys = null;
			}
			else
			{
				final java.util.Set<String> read = ExplorerReads.keys(pDataset.getTable(pTable), null, IndexCache.TOKEN_MAX_KEYS + 1, pSession);
				if (read.size() > IndexCache.TOKEN_MAX_KEYS)
				{
					IndexCache.logTokenCap(pTable, read.size(), pSession);
					keys = null;
				}
				else keys = java.util.Collections.unmodifiableSet(new java.util.HashSet<String>(read));
			}
		}
		catch (final RuntimeException denied)
		{
			keys = java.util.Collections.<String>emptySet(); // fail closed: a table that cannot be read shows nothing
		}
		synchronized (IndexCache.RIGHTS)
		{
			IndexCache.RIGHTS.put(key, new Cached(keys, token));
		}
		return keys;
	}

	private static void logTokenCap(final Path pTable, final long pSize, final Session pSession)
	{
		if (IndexCache.tokenCapLogged) return;
		IndexCache.tokenCapLogged = true;
		com.orchestranetworks.service.LoggingCategory.getKernel().info("[data-catalog] table " + pTable.format() + " holds " + pSize + " records readable by " + IndexCache.who(pSession)
			+ ", more than " + IndexCache.TOKEN_MAX_KEYS + ": the explorers' counts are not restricted to a per-minute list of keys there (the index is built under that reader's session and rebuilt when the count changes). Logged once.");
	}

	/** {@code pKeys} (null: every key) restricted to {@code pVisible} (null: no restriction). */
	static java.util.Set<String> restrict(final java.util.Set<String> pKeys, final java.util.Set<String> pVisible)
	{
		if (pVisible == null) return pKeys;
		if (pKeys == null) return pVisible;
		final java.util.Set<String> out = new java.util.HashSet<String>();
		for (final String k : pKeys)
			if (pVisible.contains(k)) out.add(k);
		return out;
	}

	/** The change token of tables of a dataset: changes whenever one of them is modified. A table the model lacks counts 0. */
	static long token(final Adaptation pDataset, final Path... pTables)
	{
		long token = 17;
		for (final Path table : pTables)
		{
			long modified = 0;
			try
			{
				if (pDataset.getSchemaNode().getNode(table) != null)
				{
					final Date d = pDataset.getTable(table).getLastModificationDate();
					modified = d == null ? 0 : d.getTime();
				}
			}
			catch (final RuntimeException unknown)
			{
				modified = System.nanoTime(); // cannot say: never reuse
			}
			token = token * 31 + modified;
		}
		return token;
	}

	/** The value of {@code pKey} for {@code pToken}, built (once, whatever the number of callers) when absent, or stale (token). */
	@SuppressWarnings("unchecked")
	static <T> T get(final String pKey, final long pToken, final Builder<T> pBuilder)
	{
		final Cached cached = IndexCache.fresh(pKey, pToken);
		if (cached != null) return (T) cached.value;
		final Object lock = IndexCache.lock(pKey);
		synchronized (lock)
		{
			final Cached again = IndexCache.fresh(pKey, pToken);
			if (again != null) return (T) again.value;
			final long start = System.nanoTime();
			// an index is built at the dataset level of the field rules (FieldAccess: the record-dependent ones are checked on the cards drawn)
			final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
			final T built = access == null ? pBuilder.build() : access.datasetOnly(new java.util.function.Supplier<T>()
			{
				@Override
				public T get()
				{
					return pBuilder.build();
				}
			});
			final long builtMs = (System.nanoTime() - start) / 1000000L;
			final IndexSizer.Size size = IndexSizer.estimate(built);
			synchronized (IndexCache.CACHE)
			{
				final Cached old = IndexCache.CACHE.put(pKey, new Cached(built, pToken, size.bytes));
				if (old != null) IndexCache.cacheBytes -= old.bytes;
				IndexCache.cacheBytes += size.bytes;
				IndexCache.evict();
			}
			IndexCache.logBuild(pKey, builtMs, size);
			return built;
		}
	}

	/** Drops the entries used least recently until the count and the estimated bytes fit; the newest entry always stays. Caller holds {@link #CACHE}. */
	private static void evict()
	{
		final java.util.Iterator<Map.Entry<String, Cached>> it = IndexCache.CACHE.entrySet().iterator();
		while (IndexCache.CACHE.size() > 1 && (IndexCache.CACHE.size() > IndexCache.maxEntries || IndexCache.cacheBytes > IndexCache.maxBytes) && it.hasNext())
		{
			final Map.Entry<String, Cached> eldest = it.next();
			IndexCache.cacheBytes -= eldest.getValue().bytes;
			it.remove();
		}
	}

	private static Object lock(final String pKey)
	{
		synchronized (IndexCache.LOCKS)
		{
			Object lock = IndexCache.LOCKS.get(pKey);
			if (lock == null)
			{
				IndexCache.LOCKS.put(pKey, lock = new Object());
				final java.util.Iterator<Map.Entry<String, Object>> it = IndexCache.LOCKS.entrySet().iterator();
				while (IndexCache.LOCKS.size() > IndexCache.maxEntries && it.hasNext())
				{
					it.next();
					it.remove();
				}
			}
			return lock;
		}
	}

	/** The number of locks and of entries held, and the estimated bytes (tests, and the diagnostics line). */
	static int lockCount()
	{
		synchronized (IndexCache.LOCKS)
		{
			return IndexCache.LOCKS.size();
		}
	}

	static int entryCount()
	{
		synchronized (IndexCache.CACHE)
		{
			return IndexCache.CACHE.size();
		}
	}

	static long estimatedBytes()
	{
		synchronized (IndexCache.CACHE)
		{
			return IndexCache.cacheBytes;
		}
	}

	/** Forgets everything (tests). */
	static void clear()
	{
		synchronized (IndexCache.CACHE)
		{
			IndexCache.CACHE.clear();
			IndexCache.cacheBytes = 0;
		}
		synchronized (IndexCache.LOCKS)
		{
			IndexCache.LOCKS.clear();
		}
		synchronized (IndexCache.RIGHTS)
		{
			IndexCache.RIGHTS.clear();
		}
	}

	/** DEBUG line of every build: what it cost and how big it is, to size {@link #maxBytes} on a real catalog. */
	private static void logBuild(final String pKey, final long pMs, final IndexSizer.Size pSize)
	{
		try
		{
			final com.orchestranetworks.service.LoggingCategory log = com.orchestranetworks.service.LoggingCategory.getKernel();
			if (!log.isDebug()) return;
			final String[] parts = pKey.split("\\|", 5);
			log.debug("[data-catalog] index " + parts[0] + " for " + (parts.length > 3 ? parts[3] : "?") + " built in " + pMs + " ms, " + pSize.rows + " rows, ~" + pSize.bytes + " bytes");
		}
		catch (final RuntimeException noLog)
		{
			// a missing log category (tests) must not cost the build
			return;
		}
	}

	private static Cached fresh(final String pKey, final long pToken)
	{
		synchronized (IndexCache.CACHE)
		{
			final Cached e = IndexCache.CACHE.get(pKey);
			if (e == null || e.token != pToken) return null;
			return e;
		}
	}
}
