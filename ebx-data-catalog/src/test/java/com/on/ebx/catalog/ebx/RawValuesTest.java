package com.on.ebx.catalog.ebx;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths.ColumnSample;
import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.ValueContextForUpdate;

/** Audit D2-02: no value of the source in a snapshot of a text column, none shown to a CONSUME reader. */
public final class RawValuesTest
{
	/** A row recording what it holds, standing for the occurrence a before-trigger may change. */
	private static ValueContextForUpdate row(final Map<Path, Object> pValues)
	{
		return (ValueContextForUpdate) Proxy.newProxyInstance(RawValuesTest.class.getClassLoader(), new Class<?>[] { ValueContextForUpdate.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				if ("getValue".equals(pMethod.getName())) return pValues.get(pArgs[0]);
				if ("setValue".equals(pMethod.getName()))
				{
					pValues.put((Path) pArgs[1], pArgs[0]);
					return null;
				}
				throw new UnsupportedOperationException(pMethod.getName());
			}
		});
	}

	private static Map<Path, Object> stats(final Object pMin, final Object pMax, final Object pMean)
	{
		final Map<Path, Object> m = new HashMap<Path, Object>();
		m.put(ProfileSnapshot.MIN_VALUE, pMin);
		m.put(ProfileSnapshot.MAX_VALUE, pMax);
		m.put(ProfileSnapshot.MEAN_VALUE, pMean);
		m.put(ProfileSnapshot.ROW_COUNT, Integer.valueOf(10));
		return m;
	}

	private static RawValues.Reader reader(final boolean pMay)
	{
		return new RawValues.Reader()
		{
			@Override
			public boolean mayReadValues()
			{
				return pMay;
			}
		};
	}

	public static void main(final String[] args)
	{
		// a text column: the figures of the source are removed, the volumes stay
		final Map<Path, Object> text = stats("aaron.b@example.com", "zoe.z@example.com", "m");
		check(RawValues.maskStatistics(row(text), "VARCHAR(255)"), "a text column loses its statistics");
		check(text.get(ProfileSnapshot.MIN_VALUE) == null && text.get(ProfileSnapshot.MAX_VALUE) == null && text.get(ProfileSnapshot.MEAN_VALUE) == null, "min, max, mean emptied");
		check(Integer.valueOf(10).equals(text.get(ProfileSnapshot.ROW_COUNT)), "other fields untouched");
		// numeric and date columns keep them
		for (final String type : new String[] { "NUMBER(38,0)", "INTEGER", "int4", "FLOAT8", "double precision", "DECIMAL", "DATE", "TIMESTAMP_NTZ", "TIMESTAMP WITH TIME ZONE", "bigint", "uint64" })
		{
			final Map<Path, Object> m = stats("1", "9", "5");
			check(!RawValues.maskStatistics(row(m), type), type + " keeps its statistics");
			check("1".equals(m.get(ProfileSnapshot.MIN_VALUE)) && "5".equals(m.get(ProfileSnapshot.MEAN_VALUE)), type + " values stay");
		}
		// text-like, unknown and empty types are masked (fail closed)
		for (final String type : new String[] { "VARCHAR", "TEXT", "STRING", "CHAR(3)", "INTERVAL DAY", "BOOLEAN", "VARIANT", "", null, "geography" })
		{
			check(!RawValues.keepsStatistics(type), String.valueOf(type) + " is not numeric or a date");
		}
		// the form: a CONSUME reader gets no raw value, a STEWARD does
		final List<Path> section = Arrays.asList(ProfileSnapshot.MIN_VALUE, ProfileSnapshot.MAX_VALUE, ProfileSnapshot.MEAN_VALUE, ProfileSnapshot.STD_DEV, ProfileSnapshot.MIN_LENGTH);
		final List<Path> consume = RawValues.visible(section, reader(false));
		check(consume.equals(Arrays.asList(ProfileSnapshot.STD_DEV, ProfileSnapshot.MIN_LENGTH)), "CONSUME: statistics left out: " + consume);
		check(RawValues.visible(section, reader(true)).equals(section), "STEWARD: everything");
		check(RawValues.visible(section, null).size() == 2, "no reader: nothing raw");
		final List<Path> sample = Arrays.asList(ColumnSample.COLUMN, ColumnSample.VALUES, ColumnSample.SUMMARY);
		check(RawValues.visible(sample, reader(false)).equals(Arrays.asList(ColumnSample.COLUMN, ColumnSample.SUMMARY)), "CONSUME: sampled values left out");
		check(RawValues.visible(sample, reader(true)).equals(sample), "STEWARD: sampled values shown");
		// 2026-12-01: the most frequent values of a column, the keys of the records that failed a rule and the samples of old runs are
		// values of the source too: a CONSUME reader's form leaves them out, a STEWARD's shows them
		final List<Path> run = Arrays.asList(com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.EXECUTED_AT, com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.FAILED_KEYS,
			com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.FAILURE_SAMPLES, com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.RECORDS_FAILED);
		check(RawValues.visible(run, reader(false)).equals(Arrays.asList(com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.EXECUTED_AT, com.on.ebx.catalog.core.CatalogPaths.DQRuleRun.RECORDS_FAILED)),
			"CONSUME: failed keys and old samples left out");
		check(RawValues.visible(run, reader(true)).equals(run), "STEWARD: failed keys shown");
		final List<Path> profile = Arrays.asList(ProfileSnapshot.TOP_VALUES, ProfileSnapshot.PATTERNS, ProfileSnapshot.ROW_COUNT);
		check(RawValues.visible(profile, reader(false)).equals(Arrays.asList(ProfileSnapshot.PATTERNS, ProfileSnapshot.ROW_COUNT)), "CONSUME: most frequent values left out, patterns kept");
		purgeProgress();
		System.out.println("PASS: RawValuesTest");
	}

	/** D3-09: more snapshots than the cap, numeric snapshots filling the front of the key order: every text snapshot ends up emptied. */
	private static void purgeProgress()
	{
		final Map<String, Integer> filled = new HashMap<String, Integer>();
		final List<RawValues.ColumnRef> columns = new ArrayList<RawValues.ColumnRef>();
		// 30 numeric columns of 100 filled snapshots each (3000 legitimate rows, sorted first), then 20 text columns of 90 rows
		for (int i = 0; i < 30; i++)
		{
			columns.add(new RawValues.ColumnRef("a-num" + i, "NUMBER(10,2)"));
			filled.put("a-num" + i, Integer.valueOf(100));
		}
		for (int i = 0; i < 20; i++)
		{
			columns.add(new RawValues.ColumnRef("b-txt" + i, "VARCHAR(40)"));
			filled.put("b-txt" + i, Integer.valueOf(90));
		}
		final int[] cursor = { 0 };
		final int[] writes = { 0 };
		final int[] biggest = { 0 };
		final String[] current = { null };
		final RawValues.Source<String> source = new RawValues.Source<String>()
		{
			@Override
			public List<RawValues.ColumnRef> nextColumns(final int pCount)
			{
				final List<RawValues.ColumnRef> lot = new ArrayList<RawValues.ColumnRef>();
				while (lot.size() < pCount && cursor[0] < columns.size()) lot.add(columns.get(cursor[0]++));
				return lot;
			}

			@Override
			public List<String> pending(final String pColumnKey, final int pLimit)
			{
				current[0] = pColumnKey;
				final List<String> rows = new ArrayList<String>();
				for (int i = 0; i < Math.min(pLimit, filled.get(pColumnKey).intValue()); i++) rows.add(pColumnKey);
				return rows;
			}

			@Override
			public int empty(final List<String> pRows)
			{
				writes[0]++;
				biggest[0] = Math.max(biggest[0], pRows.size());
				filled.put(current[0], Integer.valueOf(filled.get(current[0]).intValue() - pRows.size()));
				return pRows.size();
			}
		};
		// a cap (500) well below the backlog (1800) and below the legitimate rows (3000): three starts finish it
		int start = 0;
		RawValues.Outcome o = null;
		do
		{
			cursor[0] = 0;
			o = RawValues.purge(source, 500, 7, 40);
			start++;
			check(start <= 6, "the backlog is not finishing after " + start + " starts");
			check(o.emptied <= 500, "the cap counts the rows emptied: " + o.emptied);
		}
		while (!o.complete || o.emptied > 0);
		int left = 0;
		for (int i = 0; i < 20; i++) left += filled.get("b-txt" + i).intValue();
		check(left == 0, "every snapshot of a text column is emptied, " + left + " left");
		for (int i = 0; i < 30; i++) check(filled.get("a-num" + i).intValue() == 100, "the snapshots of a numeric column stay filled");
		check(biggest[0] <= 40, "a write is bounded by the batch: " + biggest[0]);
		check(start >= 4, "the backlog needed several starts under the cap (" + start + ")");
		// a run with nothing to empty ends complete and writes nothing
		cursor[0] = 0;
		final int before = writes[0];
		final RawValues.Outcome idle = RawValues.purge(source, 500, 7, 40);
		check(idle.complete && idle.emptied == 0 && idle.columnsExamined == 50 && writes[0] == before, "an idle run examines the columns and writes nothing");
		// a failing write does not loop for ever
		cursor[0] = 0;
		filled.put("b-txt0", Integer.valueOf(5));
		final RawValues.Outcome failing = RawValues.purge(new RawValues.Source<String>()
		{
			@Override
			public List<RawValues.ColumnRef> nextColumns(final int pCount)
			{
				return source.nextColumns(pCount);
			}

			@Override
			public List<String> pending(final String pColumnKey, final int pLimit)
			{
				return source.pending(pColumnKey, pLimit);
			}

			@Override
			public int empty(final List<String> pRows)
			{
				return 0;
			}
		}, 500, 7, 40);
		check(failing.complete && failing.failedColumns == 1, "a failed write is counted and does not block: " + failing.failedColumns);
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
