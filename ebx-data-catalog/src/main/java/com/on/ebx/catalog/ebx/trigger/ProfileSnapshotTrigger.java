package com.on.ebx.catalog.ebx.trigger;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogAlerts;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.RawValues;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Declared on {@code /root/ProfileSnapshot}. Before a snapshot is written, it is compared with the
 * previous snapshots of the same column (the last one, and the average of the last 7): a sudden
 * change of null rate, row count, distinct count or mean sets {@code driftFlag}, {@code driftScore}
 * and {@code driftReason} on the snapshot. After the write, the column's "last profile" fields are
 * refreshed and a drift raises an alert.
 * <p>
 * Thresholds (system properties, defaults in brackets): {@code ebx.catalog.drift.nullRateDelta}
 * [0.05] absolute change of the null rate, {@code ebx.catalog.drift.ratio} [3] multiplicative
 * change of null rate or distinct count, {@code ebx.catalog.drift.rowsDrop} [0.5] and
 * {@code ebx.catalog.drift.rowsRise} [3] on the row count, {@code ebx.catalog.drift.meanShift}
 * [0.5] relative change of the mean.
 */
public final class ProfileSnapshotTrigger extends TableTrigger
{
	private String enabled = "true";

	/**
	 * First words of the reason written per metric. Read back by the alert form, which highlights the
	 * metrics a stored reason names ({@code AlertEvidencePane.MARKERS}): keep the two in step.
	 */
	public static final String REASON_NULL_RATE = "null rate";
	public static final String REASON_ROWS = "rows";
	public static final String REASON_DISTINCT = "distinct values";
	public static final String REASON_MEAN = "mean";

	private static double property(final String pName, final double pDefault)
	{
		try
		{
			return Double.parseDouble(System.getProperty("ebx.catalog.drift." + pName, String.valueOf(pDefault)));
		}
		catch (final RuntimeException ex)
		{
			return pDefault;
		}
	}

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		// audit D-07: the column (part of the key) from the column key when a writer gave only the latter, and the reverse
		KeyDefaults.fill(pContext);
		// audit D2-02: no value of the source in a snapshot of a text column (whatever the writer sent)
		ProfileSnapshotTrigger.maskStatistics(pContext.getOccurrenceContextForUpdate(), pContext.getTable());
		if ("true".equalsIgnoreCase(this.enabled))
		{
			this.assess(pContext.getOccurrenceContextForUpdate(), pContext.getTable(), null);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.MIN_VALUE) != null || pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.MAX_VALUE) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.MEAN_VALUE) != null || pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.COLUMN) != null)
		{
			ProfileSnapshotTrigger.maskStatistics(pContext.getOccurrenceContextForUpdate(), pContext.getTable());
		}
		if ("true".equalsIgnoreCase(this.enabled) && (pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.NULL_RATE) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.ROW_COUNT) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.DISTINCT_COUNT) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.MEAN_VALUE) != null))
		{
			this.assess(pContext.getOccurrenceContextForUpdate(), pContext.getTable(), pContext.getAdaptationOccurrence());
		}
	}

	/**
	 * Audit D2-02: empties minValue, maxValue and meanValue of the row being written unless the type of its column is numeric or a
	 * date/time ({@link RawValues#keepsStatistics}); a column the catalog does not know counts as text.
	 */
	static void maskStatistics(final ValueContextForUpdate pRow, final AdaptationTable pTable)
	{
		final Object columnKey = pRow.getValue(CatalogPaths.ProfileSnapshot.COLUMN);
		String dataType = null;
		if (columnKey instanceof String)
		{
			final Adaptation column = CatalogRecords.column(pTable.getContainerAdaptation(), (String) columnKey);
			dataType = column == null ? null : column.getString(CatalogPaths.Column.DATA_TYPE);
		}
		RawValues.maskStatistics(pRow, dataType);
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if ("true".equalsIgnoreCase(this.enabled))
		{
			this.propagate(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		// a same-day re-profile rewrites the day's snapshot: the column must follow its figures, drift or not
		if ("true".equalsIgnoreCase(this.enabled) && (pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.DRIFT_FLAG) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.NULL_RATE) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.DISTINCT_COUNT) != null
			|| pContext.getChanges().getChange(CatalogPaths.ProfileSnapshot.PROFILED_AT) != null))
		{
			this.propagate(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	// ------------------------------------------------------------------ drift computation

	static final class Figures
	{
		double nullRate = -1;
		double rowCount = -1;
		double distinct = -1;
		double mean = Double.NaN;

		static Figures of(final ValueContextForUpdate pRow)
		{
			final Figures f = new Figures();
			f.nullRate = ProfileSnapshotTrigger.number(pRow.getValue(CatalogPaths.ProfileSnapshot.NULL_RATE), -1);
			f.rowCount = ProfileSnapshotTrigger.number(pRow.getValue(CatalogPaths.ProfileSnapshot.ROW_COUNT), -1);
			f.distinct = ProfileSnapshotTrigger.number(pRow.getValue(CatalogPaths.ProfileSnapshot.DISTINCT_COUNT), -1);
			f.mean = ProfileSnapshotTrigger.number(pRow.getValue(CatalogPaths.ProfileSnapshot.MEAN_VALUE), Double.NaN);
			return f;
		}

		static Figures of(final Adaptation pRow)
		{
			final Figures f = new Figures();
			f.nullRate = ProfileSnapshotTrigger.number(pRow.get(CatalogPaths.ProfileSnapshot.NULL_RATE), -1);
			f.rowCount = ProfileSnapshotTrigger.number(pRow.get(CatalogPaths.ProfileSnapshot.ROW_COUNT), -1);
			f.distinct = ProfileSnapshotTrigger.number(pRow.get(CatalogPaths.ProfileSnapshot.DISTINCT_COUNT), -1);
			f.mean = ProfileSnapshotTrigger.number(pRow.get(CatalogPaths.ProfileSnapshot.MEAN_VALUE), Double.NaN);
			return f;
		}
	}

	static double number(final Object pValue, final double pDefault)
	{
		return pValue instanceof Number ? ((Number) pValue).doubleValue() : pDefault;
	}

	/** Default for {@code ebx.catalog.drift.historyDays}: how far back the drift check looks for the snapshots it compares with. */
	static final int DEFAULT_HISTORY_DAYS = 400;

	/**
	 * Days of history the drift check may read (audit D-07), {@code ebx.catalog.drift.historyDays}, default 400; 0 reads the whole
	 * history, as before. The check wants the 7 snapshots before the new one, but the request used to sort the column's whole
	 * history (a row a day, for ever) once per inserted snapshot, so that a profile run cost more each day. 400 days holds the 7
	 * snapshots of any column profiled at least every two months.
	 */
	public static int historyDays()
	{
		try
		{
			return Math.max(0, Integer.parseInt(System.getProperty("ebx.catalog.drift.historyDays", String.valueOf(ProfileSnapshotTrigger.DEFAULT_HISTORY_DAYS)).trim()));
		}
		catch (final RuntimeException ex)
		{
			return ProfileSnapshotTrigger.DEFAULT_HISTORY_DAYS;
		}
	}

	/** The snapshots of the column before the day of {@code pProfileDate}, and after {@code pHistoryDays} days before it (no lower bound when 0). */
	public static String historyFilter(final String pColumn, final Date pProfileDate, final int pHistoryDays)
	{
		final java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd");
		final StringBuilder filter = new StringBuilder("./column='").append(pColumn.replace("'", "''")).append("' and date-less-than(./profileDate,'")
			.append(format.format(pProfileDate)).append("')");
		if (pHistoryDays > 0)
		{
			final java.util.Calendar from = java.util.Calendar.getInstance();
			from.setTime(pProfileDate);
			from.add(java.util.Calendar.DAY_OF_YEAR, -pHistoryDays);
			filter.append(" and date-greater-than(./profileDate,'").append(format.format(from.getTime())).append("')");
		}
		return filter.toString();
	}

	/**
	 * The days the drift check looks up by primary key (audit D-07), most recent first: from the day before the profile
	 * date (or the day of the column's last profile when it is earlier) back to {@code pHistoryDays} days before the
	 * profile date. Empty when the column was never profiled, or for {@code pHistoryDays} 0 (whole history, read by
	 * request). Pure.
	 */
	public static List<Date> lookupDays(final Date pProfileDate, final Date pLastProfiled, final int pHistoryDays)
	{
		final List<Date> out = new ArrayList<Date>();
		if (pProfileDate == null || pLastProfiled == null || pHistoryDays <= 0)
		{
			return out;
		}
		final java.util.Calendar floor = java.util.Calendar.getInstance();
		floor.setTime(ProfileSnapshotTrigger.dayOf(pProfileDate));
		floor.add(java.util.Calendar.DAY_OF_YEAR, -pHistoryDays);
		final java.util.Calendar day = java.util.Calendar.getInstance();
		day.setTime(ProfileSnapshotTrigger.dayOf(pProfileDate));
		day.add(java.util.Calendar.DAY_OF_YEAR, -1);
		final Date last = ProfileSnapshotTrigger.dayOf(pLastProfiled);
		if (last.before(day.getTime()))
		{
			day.setTime(last);
		}
		while (day.after(floor))
		{
			out.add(day.getTime());
			day.add(java.util.Calendar.DAY_OF_YEAR, -1);
		}
		return out;
	}

	/** Previous snapshots of the column, most recent first, excluding the row being modified. */
	private static List<Adaptation> previous(final AdaptationTable pTable, final String pColumn, final Date pProfileDate, final Adaptation pSelf, final int pMax)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (pColumn == null || pProfileDate == null)
		{
			return out;
		}
		final int historyDays = ProfileSnapshotTrigger.historyDays();
		if (historyDays > 0)
		{
			// audit D-07: (column, profileDate) is the primary key; the snapshots of the days before are read by key, one day
			// at a time from the column's last profile, never by scanning the table. A column never profiled has none.
			final Adaptation column = CatalogRecords.column(pTable.getContainerAdaptation(), pColumn);
			final Object lastProfiled = column == null ? null : column.get(CatalogPaths.Column.LAST_PROFILED_AT);
			for (final Date day : ProfileSnapshotTrigger.lookupDays(pProfileDate, lastProfiled instanceof Date ? (Date) lastProfiled : null, historyDays))
			{
				if (out.size() >= pMax) break;
				final Adaptation row = CatalogRecords.profileSnapshot(pTable, pColumn, day);
				if (row != null) out.add(row);
			}
			return out;
		}
		final Request request = pTable.createRequest();
		request.setXPathFilter(ProfileSnapshotTrigger.historyFilter(pColumn, pProfileDate, ProfileSnapshotTrigger.historyDays()));
		final RequestSortCriteria sort = new RequestSortCriteria();
		sort.add(CatalogPaths.ProfileSnapshot.PROFILE_DATE, false);
		request.setSortCriteria(sort);
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null && out.size() < pMax; row = rows.nextAdaptation())
			{
				if (pSelf == null || !row.getAdaptationName().equals(pSelf.getAdaptationName()))
				{
					out.add(row);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	private void assess(final ValueContextForUpdate pRow, final AdaptationTable pTable, final Adaptation pSelf)
	{
		final String column = (String) pRow.getValue(CatalogPaths.ProfileSnapshot.COLUMN);
		final Date profileDate = (Date) pRow.getValue(CatalogPaths.ProfileSnapshot.PROFILE_DATE);
		final List<Adaptation> history = ProfileSnapshotTrigger.previous(pTable, column, profileDate, pSelf, 7);
		if (history.isEmpty())
		{
			pRow.setValue(Boolean.FALSE, CatalogPaths.ProfileSnapshot.DRIFT_FLAG);
			pRow.setValue(null, CatalogPaths.ProfileSnapshot.DRIFT_REASON);
			pRow.setValue(BigDecimal.ZERO, CatalogPaths.ProfileSnapshot.DRIFT_SCORE);
			return;
		}
		final Figures now = Figures.of(pRow);
		final Figures last = Figures.of(history.get(0));
		// baseline = average of the history (the last snapshot alone when there is only one)
		final Figures base = new Figures();
		int n = 0;
		double nullSum = 0, rowSum = 0, distinctSum = 0, meanSum = 0;
		int meanN = 0;
		for (final Adaptation h : history)
		{
			final Figures f = Figures.of(h);
			if (f.nullRate < 0 || f.rowCount < 0) continue;
			n++;
			nullSum += f.nullRate;
			rowSum += f.rowCount;
			distinctSum += Math.max(0, f.distinct);
			if (!Double.isNaN(f.mean))
			{
				meanSum += f.mean;
				meanN++;
			}
		}
		if (n == 0)
		{
			pRow.setValue(Boolean.FALSE, CatalogPaths.ProfileSnapshot.DRIFT_FLAG);
			return;
		}
		base.nullRate = nullSum / n;
		base.rowCount = rowSum / n;
		base.distinct = distinctSum / n;
		base.mean = meanN == 0 ? Double.NaN : meanSum / meanN;

		final double nullDelta = ProfileSnapshotTrigger.property("nullRateDelta", 0.05);
		final double ratio = ProfileSnapshotTrigger.property("ratio", 3);
		final double rowsDrop = ProfileSnapshotTrigger.property("rowsDrop", 0.5);
		final double rowsRise = ProfileSnapshotTrigger.property("rowsRise", 3);
		final double meanShift = ProfileSnapshotTrigger.property("meanShift", 0.5);
		final List<String> reasons = new ArrayList<String>();
		double score = 0;

		if (now.nullRate >= 0 && base.nullRate >= 0 && Math.abs(now.nullRate - base.nullRate) >= nullDelta
			&& (base.nullRate == 0 || now.nullRate / base.nullRate >= ratio || base.nullRate / Math.max(now.nullRate, 1e-9) >= ratio))
		{
			reasons.add(ProfileSnapshotTrigger.REASON_NULL_RATE + " " + ProfileSnapshotTrigger.pct(last.nullRate) + " → " + ProfileSnapshotTrigger.pct(now.nullRate));
			score = Math.max(score, Math.abs(now.nullRate - base.nullRate));
		}
		if (now.rowCount >= 0 && base.rowCount > 0 && (now.rowCount / base.rowCount <= rowsDrop || now.rowCount / base.rowCount >= rowsRise))
		{
			reasons.add(ProfileSnapshotTrigger.REASON_ROWS + " " + (long) last.rowCount + " → " + (long) now.rowCount);
			score = Math.max(score, Math.abs(now.rowCount - base.rowCount) / base.rowCount);
		}
		if (now.distinct >= 0 && base.distinct > 0 && Math.abs(now.distinct - base.distinct) >= 10
			&& (now.distinct / base.distinct >= ratio || base.distinct / Math.max(now.distinct, 1) >= ratio))
		{
			reasons.add(ProfileSnapshotTrigger.REASON_DISTINCT + " " + (long) last.distinct + " → " + (long) now.distinct);
			score = Math.max(score, Math.abs(now.distinct - base.distinct) / base.distinct);
		}
		if (!Double.isNaN(now.mean) && !Double.isNaN(base.mean) && base.mean != 0 && Math.abs(now.mean - base.mean) / Math.abs(base.mean) >= meanShift)
		{
			reasons.add(ProfileSnapshotTrigger.REASON_MEAN + " " + ProfileSnapshotTrigger.round(last.mean) + " → " + ProfileSnapshotTrigger.round(now.mean));
			score = Math.max(score, Math.abs(now.mean - base.mean) / Math.abs(base.mean));
		}
		pRow.setValue(Boolean.valueOf(!reasons.isEmpty()), CatalogPaths.ProfileSnapshot.DRIFT_FLAG);
		pRow.setValue(new BigDecimal(ProfileSnapshotTrigger.round(score)), CatalogPaths.ProfileSnapshot.DRIFT_SCORE);
		final StringBuilder reason = new StringBuilder();
		for (final String r : reasons)
		{
			reason.append(reason.length() > 0 ? "; " : "").append(r);
		}
		if (!reasons.isEmpty() && "SAMPLE".equals(pRow.getValue(CatalogPaths.ProfileSnapshot.METHOD)))
		{
			// figures computed by ON EBX on part of the rows: said wherever the reason is shown (column, alert)
			final Object size = pRow.getValue(CatalogPaths.ProfileSnapshot.SAMPLE_SIZE);
			reason.append(" (on a sample of ").append(size instanceof Number ? String.valueOf(((Number) size).longValue()) : "?").append(" records)");
		}
		pRow.setValue(reasons.isEmpty() ? null : reason.toString(), CatalogPaths.ProfileSnapshot.DRIFT_REASON);
	}

	private static String pct(final double pRate)
	{
		return pRate < 0 ? "?" : ProfileSnapshotTrigger.round(pRate * 100) + "%";
	}

	private static String round(final double pValue)
	{
		final BigDecimal d = new BigDecimal(pValue).setScale(2, java.math.RoundingMode.HALF_UP);
		return d.stripTrailingZeros().scale() <= 0 ? String.valueOf(d.longValue()) : d.stripTrailingZeros().toPlainString();
	}

	// ------------------------------------------------------------------ propagation to the column, alert

	private void propagate(final ProcedureContext pContext, final Adaptation pSnapshot) throws OperationException
	{
		final Adaptation dataset = pSnapshot.getContainer();
		final String columnId = pSnapshot.getString(CatalogPaths.ProfileSnapshot.COLUMN);
		final Adaptation column = columnId == null ? null
			: dataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
		if (column == null)
		{
			return;
		}
		// only the newest snapshot of the column drives its "last profile" fields
		final Date snapshotDate = (Date) pSnapshot.get(CatalogPaths.ProfileSnapshot.PROFILE_DATE);
		final Date lastProfiled = (Date) column.get(CatalogPaths.Column.LAST_PROFILED_AT);
		if (snapshotDate != null && lastProfiled != null && snapshotDate.before(ProfileSnapshotTrigger.dayOf(lastProfiled)))
		{
			return;
		}
		final boolean drift = Boolean.TRUE.equals(pSnapshot.get(CatalogPaths.ProfileSnapshot.DRIFT_FLAG));
		final ValueContextForUpdate update = pContext.getContext(column.getAdaptationName());
		// UX-004: the figures never travel without a date, and a date the column had is never replaced by none
		final Date measured = com.on.ebx.catalog.ebx.ProfileDates.measuredAt((Date) pSnapshot.get(CatalogPaths.ProfileSnapshot.PROFILED_AT), snapshotDate);
		if (measured != null)
		{
			update.setValue(measured, CatalogPaths.Column.LAST_PROFILED_AT);
		}
		update.setValue(pSnapshot.get(CatalogPaths.ProfileSnapshot.NULL_RATE), CatalogPaths.Column.LAST_NULL_RATE);
		update.setValue(pSnapshot.get(CatalogPaths.ProfileSnapshot.DISTINCT_COUNT), CatalogPaths.Column.LAST_DISTINCT_COUNT);
		update.setValue(Boolean.valueOf(drift), CatalogPaths.Column.DRIFT_FLAG);
		update.setValue(drift ? pSnapshot.get(CatalogPaths.ProfileSnapshot.DRIFT_REASON) : null, CatalogPaths.Column.DRIFT_REASON);
		pContext.doModifyContent(column, update);
		if (!drift)
		{
			return;
		}
		final Adaptation asset = dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(
			PrimaryKey.parseString(column.getString(CatalogPaths.Column.ASSET)));
		final String label = (asset == null ? "?" : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME)) + "." + column.getString(CatalogPaths.Column.NAME);
		final String reason = pSnapshot.getString(CatalogPaths.ProfileSnapshot.DRIFT_REASON);
		final List<com.on.ebx.catalog.ebx.Lineage.Impact> impacts = com.on.ebx.catalog.ebx.Lineage.downstreamOfColumn(dataset, column);
		final StringBuilder message = new StringBuilder("Data drift on ").append(label).append(": ").append(reason)
			.append(" (profile of ").append(new java.text.SimpleDateFormat("yyyy-MM-dd").format(snapshotDate)).append(").");
		if (!impacts.isEmpty())
		{
			message.append("\nDownstream:\n").append(com.on.ebx.catalog.ebx.Lineage.describe(impacts));
		}
		final double score = ProfileSnapshotTrigger.number(pSnapshot.get(CatalogPaths.ProfileSnapshot.DRIFT_SCORE), 0);
		// audit D-07: one drift alert per column and profile date (a same-day re-profile does not raise a second one)
		CatalogAlerts.create(pContext, dataset, "DRIFT", score >= 1 || !impacts.isEmpty() ? "CRITICAL" : "WARNING", asset, column,
			com.on.ebx.catalog.core.CatalogKeys.day(snapshotDate), "Drift on " + label + ": " + reason, message.toString(), com.on.ebx.catalog.ebx.Lineage.recipients(impacts));
	}

	private static Date dayOf(final Date pDate)
	{
		final java.util.Calendar c = java.util.Calendar.getInstance();
		c.setTime(pDate);
		c.set(java.util.Calendar.HOUR_OF_DAY, 0);
		c.set(java.util.Calendar.MINUTE, 0);
		c.set(java.util.Calendar.SECOND, 0);
		c.set(java.util.Calendar.MILLISECOND, 0);
		return c.getTime();
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterCreate(pContext));
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterModify(pContext));
	}
}
