package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Audit D2-02: values of the source data kept out of the catalog, and shown only to those who govern it.
 * <ul>
 * <li>{@code ProfileSnapshot.minValue/maxValue/meanValue} are real values of the column for a text column (the smallest and
 * the largest e-mail address). They are stored only for a column whose type is numeric or a date/time
 * ({@link #keepsStatistics}); for any other type, or a column the catalog does not know, a trigger empties them on write
 * ({@link #maskStatistics}), and a start-up pass empties the ones written by earlier versions ({@link #purgeOnce}).</li>
 * <li>The statistics, {@code ColumnSample.values} (the sampled values, kept only while the sample trigger is disabled) and the
 * fields of {@link #SOURCE_VALUES} are drawn by the record forms only for a reader who holds STEWARD or more ({@link #mayRead},
 * {@link #visible}).</li>
 * </ul>
 * The reader's right is passed as a {@link Reader}, so that the rule can be tested without a session.
 */
public final class RawValues
{
	/** Fields that carry a value of the source: shown to STEWARD and above only. */
	public static final List<Path> STATISTICS = Arrays.asList(CatalogPaths.ProfileSnapshot.MIN_VALUE, CatalogPaths.ProfileSnapshot.MAX_VALUE,
		CatalogPaths.ProfileSnapshot.MEAN_VALUE);

	/** Per-start cap of the purge pass ({@code -Debx.catalog.rawValues.purgeMax}); 0 or less switches the pass off. */
	public static final String PROP_PURGE_MAX = "ebx.catalog.rawValues.purgeMax";
	static final int DEFAULT_PURGE_MAX = 50000;
	static final int BATCH = 500;
	/** Columns read per lot by the purge. */
	static final int COLUMN_LOT = 1000;

	private static final Set<String> STATISTIC_TYPES = new HashSet<String>(Arrays.asList("number", "numeric", "decimal", "dec", "int", "integer", "bigint",
		"smallint", "tinyint", "mediumint", "uint", "serial", "bigserial", "smallserial", "float", "double", "real", "long", "short", "byte", "money",
		"smallmoney", "fixed", "bignumeric", "date", "time", "timestamp", "datetime", "datetime2", "smalldatetime", "timestamptz", "timetz", "timestamp_ntz",
		"timestamp_ltz", "timestamp_tz", "timestampntz", "timestampltz"));

	private RawValues()
	{
	}

	/** Whether the reader may see the values of the source. */
	public interface Reader
	{
		boolean mayReadValues();
	}

	/** The reader of a session: STEWARD or more (CONSUME does not see raw values). */
	public static Reader readerOf(final Session pSession)
	{
		return new Reader()
		{
			@Override
			public boolean mayReadValues()
			{
				return RawValues.mayRead(pSession);
			}
		};
	}

	public static boolean mayRead(final Session pSession)
	{
		return CatalogRights.has(pSession, CatalogRights.Right.STEWARD);
	}

	/**
	 * 2026-12-01 (review of the data quality screens): three more fields carry what the source holds and follow the same rule, STEWARD
	 * and above only. {@code ProfileSnapshot.topValues}: the most frequent values of a column. {@code DQRuleRun.failedKeys}: the primary
	 * keys of the records that failed a rule (a key can be an e-mail address or an identifier). {@code DQRuleRun.failureSamples}: values
	 * kept by runs of earlier builds. They are not {@link #STATISTICS}: the purge and the mask of the statistics do not concern them.
	 */
	public static final List<Path> SOURCE_VALUES = Arrays.asList(CatalogPaths.ProfileSnapshot.TOP_VALUES, CatalogPaths.DQRuleRun.FAILED_KEYS,
		CatalogPaths.DQRuleRun.FAILURE_SAMPLES);

	/** True for the fields of a snapshot, a sample or a rule run that hold a value of the source. */
	public static boolean isRawValue(final Path pPath)
	{
		return RawValues.STATISTICS.contains(pPath) || CatalogPaths.ColumnSample.VALUES.equals(pPath) || RawValues.SOURCE_VALUES.contains(pPath);
	}

	/** {@code pPaths} without the raw-value fields when the reader may not read them (the same list otherwise). */
	public static List<Path> visible(final List<Path> pPaths, final Reader pReader)
	{
		if (pReader != null && pReader.mayReadValues())
		{
			return pPaths;
		}
		final List<Path> out = new ArrayList<Path>();
		for (final Path p : pPaths)
		{
			if (!RawValues.isRawValue(p)) out.add(p);
		}
		return out;
	}

	/**
	 * True when minimum, maximum and mean of a column of this source type are figures, not values of the data: numeric types and
	 * date/times. An unknown or empty type is not kept (fail closed).
	 */
	public static boolean keepsStatistics(final String pDataType)
	{
		if (pDataType == null)
		{
			return false;
		}
		final String lower = pDataType.trim().toLowerCase(Locale.ROOT);
		int end = 0;
		while (end < lower.length() && (Character.isLetterOrDigit(lower.charAt(end)) || lower.charAt(end) == '_')) end++;
		String token = lower.substring(0, end);
		if (STATISTIC_TYPES.contains(token))
		{
			return true;
		}
		// int4, float8, int64, uint32: the width after the name
		int cut = token.length();
		while (cut > 0 && Character.isDigit(token.charAt(cut - 1))) cut--;
		token = token.substring(0, cut);
		return !token.isEmpty() && STATISTIC_TYPES.contains(token);
	}

	/**
	 * Empties minValue, maxValue and meanValue of the row being written when the type does not allow them. Returns true when a
	 * value was removed. Only touches a field that holds something.
	 */
	public static boolean maskStatistics(final ValueContextForUpdate pRow, final String pDataType)
	{
		if (RawValues.keepsStatistics(pDataType))
		{
			return false;
		}
		boolean removed = false;
		for (final Path p : RawValues.STATISTICS)
		{
			if (pRow.getValue(p) != null)
			{
				pRow.setValue(null, p);
				removed = true;
			}
		}
		return removed;
	}

	// ------------------------------------------------------------------ the start-up pass

	static int purgeMax()
	{
		try
		{
			return Integer.parseInt(System.getProperty(RawValues.PROP_PURGE_MAX, String.valueOf(RawValues.DEFAULT_PURGE_MAX)).trim());
		}
		catch (final RuntimeException ex)
		{
			return RawValues.DEFAULT_PURGE_MAX;
		}
	}

	/** A column as the purge sees it: its key and its source data type. */
	static final class ColumnRef
	{
		final String key;
		final String dataType;

		ColumnRef(final String pKey, final String pDataType)
		{
			this.key = pKey;
			this.dataType = pDataType;
		}
	}

	/**
	 * What the purge reads and writes, so that its progress can be tested without a repository. {@code R} is a snapshot row.
	 */
	interface Source<R>
	{
		/** The next lot of at most {@code pCount} columns after the ones already returned; empty at the end. */
		List<ColumnRef> nextColumns(int pCount);

		/** At most {@code pLimit} snapshots of this column that still hold a minimum, maximum or mean. */
		List<R> pending(String pColumnKey, int pLimit);

		/** Empties the three statistics of these rows; returns how many were emptied (0 when the write failed). */
		int empty(List<R> pRows);
	}

	/** What a purge run did. */
	static final class Outcome
	{
		int columnsExamined;
		int emptied;
		/** True when every column was examined; false when the cap of emptied rows stopped the run (the next run resumes). */
		boolean complete;
		/** Columns whose emptying failed (their rows are retried by the next run). */
		int failedColumns;
	}

	/**
	 * The purge (audit D3-09). It walks the columns once, in lots, and for each column that cannot keep statistics asks for ITS
	 * snapshots that still hold one (a primary-key prefix lookup, never a scan of the whole snapshot table), then empties them in
	 * bounded batches. The snapshots of numeric and date columns are never read: they stay filled, and used to fill the cap of the
	 * earlier pass so that the snapshots of text columns behind them were never reached. The cap counts the rows EMPTIED; an
	 * emptied row no longer matches the lookup, so a run stopped by the cap resumes at the next start without any stored cursor.
	 */
	static <R> Outcome purge(final Source<R> pSource, final int pCap, final int pLot, final int pBatch)
	{
		final Outcome out = new Outcome();
		columns: while (out.emptied < pCap)
		{
			final List<ColumnRef> columns = pSource.nextColumns(pLot);
			if (columns == null || columns.isEmpty())
			{
				out.complete = true;
				return out;
			}
			for (final ColumnRef column : columns)
			{
				if (out.emptied >= pCap)
				{
					break columns;
				}
				out.columnsExamined++;
				if (RawValues.keepsStatistics(column.dataType))
				{
					continue;
				}
				while (out.emptied < pCap)
				{
					final List<R> rows = pSource.pending(column.key, Math.min(pBatch, pCap - out.emptied));
					if (rows == null || rows.isEmpty())
					{
						break;
					}
					final int done = pSource.empty(rows);
					if (done <= 0)
					{
						out.failedColumns++;
						break;
					}
					out.emptied += done;
				}
			}
		}
		return out;
	}

	/**
	 * Once per start, bounded: empties minValue/maxValue/meanValue of the snapshots of non-numeric, non-date columns that earlier
	 * versions stored. Empties at most {@link #PROP_PURGE_MAX} rows (default 50000) per start, in batches of {@link #BATCH}; a
	 * larger backlog is finished by the following starts (see {@link #purge}). Always logs what it did. Never fails the startup.
	 */
	public static void purgeOnce(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		final int max = RawValues.purgeMax();
		if (pDataset == null || max <= 0)
		{
			return;
		}
		RequestResult columnRows = null;
		try
		{
			final AdaptationTable snapshots = pDataset.getTable(CatalogPaths.PROFILE_SNAPSHOT);
			columnRows = pDataset.getTable(CatalogPaths.COLUMN).createRequest().execute();
			final RequestResult stream = columnRows;
			final Source<Adaptation> source = new Source<Adaptation>()
			{
				@Override
				public List<ColumnRef> nextColumns(final int pCount)
				{
					final List<ColumnRef> lot = new ArrayList<ColumnRef>();
					for (Adaptation c = stream.nextAdaptation(); c != null; c = lot.size() < pCount ? stream.nextAdaptation() : null)
					{
						lot.add(new ColumnRef(c.getOccurrencePrimaryKey().format(), c.getString(CatalogPaths.Column.DATA_TYPE)));
					}
					return lot;
				}

				@Override
				public List<Adaptation> pending(final String pColumnKey, final int pLimit)
				{
					final List<Adaptation> out = new ArrayList<Adaptation>();
					final RequestResult r = snapshots.createRequestResult("./column=" + CatalogKeys.literal(pColumnKey)
						+ " and (osd:is-not-null(./minValue) or osd:is-not-null(./maxValue) or osd:is-not-null(./meanValue))");
					try
					{
						for (Adaptation row = r.nextAdaptation(); row != null && out.size() < pLimit; row = r.nextAdaptation())
						{
							out.add(row);
						}
					}
					finally
					{
						r.close();
					}
					return out;
				}

				@Override
				public int empty(final List<Adaptation> pRows)
				{
					return RawValues.write(pSession, pDataset, pRows, pLog);
				}
			};
			final Outcome o = RawValues.purge(source, max, RawValues.COLUMN_LOT, RawValues.BATCH);
			pLog.info("[data-catalog] raw-value purge of the profile snapshots (audit D2-02, D3-09): " + o.columnsExamined + " column(s) examined, "
				+ o.emptied + " snapshot(s) emptied of minValue/maxValue/meanValue, "
				+ (o.complete ? "nothing left to empty among the columns examined" : "stopped at the cap of " + max + " emptied row(s): the next start resumes")
				+ (o.failedColumns > 0 ? ", " + o.failedColumns + " column(s) failed (retried at the next start)" : ""));
		}
		catch (final RuntimeException ex)
		{
			pLog.warn("[data-catalog] raw-value purge of the profile snapshots failed: " + ex);
		}
		finally
		{
			if (columnRows != null) columnRows.close();
		}
	}

	private static int write(final Session pSession, final Adaptation pDataset, final List<Adaptation> pRows, final LoggingCategory pLog)
	{
		if (pRows.isEmpty())
		{
			return 0;
		}
		final List<Adaptation> rows = new ArrayList<Adaptation>(pRows);
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				pContext.setTriggerActivation(false); // a purge is not a new profile: no drift to recompute
				for (final Adaptation row : rows)
				{
					final ValueContextForUpdate update = pContext.getContext(row.getAdaptationName());
					for (final Path p : RawValues.STATISTICS) update.setValue(null, p);
					pContext.doModifyContent(row, update);
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.warn("[data-catalog] raw-value purge of " + rows.size() + " snapshot(s) failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
			return 0;
		}
		return rows.size();
	}
}
