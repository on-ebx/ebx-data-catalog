package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.AssetVolumeSnapshot;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality round 2 (2026-11-26): data observability (freshness and volume of a source, anomaly events
 * that learn from the steward's answers).
 *
 * <p><b>Volume</b>: one row-count reading a day per asset. For an EBX table of this instance the count is exact, and the
 * first observation reconstructs the past from the creation dates of the records present today (records deleted since are
 * not counted, which the message says). Other assets use the row count of their last scan. The expected range is the median
 * of the previous readings ± the band width × the median absolute deviation (at least 5% of the median); a reading outside it
 * is an anomaly. Answering "expected" on the alert widens the band of that asset by half; "real issue" keeps it.</p>
 *
 * <p><b>Freshness</b>: when the data was last updated — the latest record change of an EBX table, else the latest run of a
 * job that writes the asset (lineage), else the asset's last refresh. The expected interval is the median gap between
 * updates; data older than twice that (and at least six hours late) is stale.</p>
 *
 * <p>Nothing is invented: an asset with too little history is "learning" and is not judged.</p>
 */
public final class DQObservability
{
	private DQObservability()
	{
	}

	private static final Path RUN_LAST_EVENT_AT = Path.parse("./lastEventAt");
	private static final long HOUR = 3600000L;

	// ------------------------------------------------------------------ pure maths (tested)

	/** The expected range of the next reading: {min, max}, or null when there are fewer than {@code pMinHistory} readings. */
	public static BigDecimal[] band(final List<BigDecimal> pHistory, final BigDecimal pWidth, final int pMinHistory)
	{
		if (pHistory == null || pHistory.size() < Math.max(2, pMinHistory))
		{
			return null;
		}
		final BigDecimal median = DQObservability.median(pHistory);
		final List<BigDecimal> deviations = new ArrayList<BigDecimal>();
		for (final BigDecimal v : pHistory)
		{
			deviations.add(v.subtract(median).abs());
		}
		final BigDecimal mad = DQObservability.median(deviations).multiply(new BigDecimal("1.4826"));
		BigDecimal half = mad.multiply(pWidth == null ? BigDecimal.valueOf(3) : pWidth);
		final BigDecimal floor = median.abs().multiply(new BigDecimal("0.05")).max(BigDecimal.ONE);
		if (half.compareTo(floor) < 0)
		{
			half = floor;
		}
		return new BigDecimal[] { median.subtract(half).max(BigDecimal.ZERO).setScale(0, RoundingMode.FLOOR), median.add(half).setScale(0, RoundingMode.CEILING) };
	}

	public static BigDecimal median(final List<BigDecimal> pValues)
	{
		final List<BigDecimal> v = new ArrayList<BigDecimal>(pValues);
		Collections.sort(v);
		final int n = v.size();
		if (n == 0)
		{
			return BigDecimal.ZERO;
		}
		return n % 2 == 1 ? v.get(n / 2) : v.get(n / 2 - 1).add(v.get(n / 2)).divide(BigDecimal.valueOf(2), 6, RoundingMode.HALF_UP);
	}

	/** The usual interval between updates in hours (median gap between distinct update times), or null with fewer than 3 updates. */
	public static BigDecimal expectedIntervalHours(final List<Date> pUpdates)
	{
		final List<Date> d = new ArrayList<Date>(new LinkedHashSet<Date>(pUpdates));
		Collections.sort(d);
		if (d.size() < 3)
		{
			return null;
		}
		final List<BigDecimal> gaps = new ArrayList<BigDecimal>();
		for (int i = 1; i < d.size(); i++)
		{
			gaps.add(BigDecimal.valueOf(d.get(i).getTime() - d.get(i - 1).getTime()).divide(BigDecimal.valueOf(HOUR), 4, RoundingMode.HALF_UP));
		}
		return DQObservability.median(gaps).max(new BigDecimal("0.0167")); // at least a minute
	}

	/** Stale when the data is older than twice its usual interval and at least six hours late. */
	public static boolean stale(final Date pLastUpdate, final BigDecimal pExpectedHours, final Date pNow)
	{
		return DQObservability.stale(pLastUpdate, pExpectedHours, pNow, 2d);
	}

	/** Stale when older than {@code pFactor} times the usual interval and at least six hours late. */
	public static boolean stale(final Date pLastUpdate, final BigDecimal pExpectedHours, final Date pNow, final double pFactor)
	{
		if (pLastUpdate == null || pExpectedHours == null)
		{
			return false;
		}
		final long age = pNow.getTime() - pLastUpdate.getTime();
		final long expected = pExpectedHours.multiply(BigDecimal.valueOf(HOUR)).longValue();
		return age > pFactor * expected && age - expected > 6 * HOUR;
	}

	/**
	 * Pure: whether a pause was already there when the watch first looked at the asset. 2026-12-01:
	 * switching the watch on raised one alert per asset whose pipeline had stopped long before. Such a pause is shown on the asset and not alerted; a pause that starts while the asset is watched is alerted as before.
	 *
	 * @param pFirstLook the asset has never been observed
	 * @param pFirstDay the day of the oldest reading that knew a last update, {@code pFirstUpdate} that last update
	 */
	static boolean lateBeforeWatch(final boolean pFirstLook, final Date pLastUpdate, final BigDecimal pExpectedHours, final Date pFirstDay, final Date pFirstUpdate,
		final double pFactor)
	{
		if (pLastUpdate == null)
		{
			return false;
		}
		if (pFirstLook)
		{
			return true;
		}
		return pFirstDay != null && pFirstUpdate != null && pFirstUpdate.getTime() == pLastUpdate.getTime()
			&& DQObservability.stale(pLastUpdate, pExpectedHours, pFirstDay, pFactor);
	}

	// ------------------------------------------------------------------ observing an asset

	/** What one observation found. */
	public static final class Result
	{
		public String status = "LEARNING";
		public BigDecimal rows;
		public BigDecimal[] band;
		public Date lastUpdate;
		public BigDecimal expectedHours;
		public boolean volumeAnomaly;
		public boolean freshnessAnomaly;
		public int readings;
		public String message;
	}

	/** Observes an asset now: today's reading, the learned range and interval, the asset fields, and alerts for anomalies. */
	public static Result observe(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final Result[] out = new Result[1];
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				out[0] = DQObservability.observePrivileged(pContext, pDataset, pAsset);
			}
		});
		return out[0];
	}

	static Result observePrivileged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final Result r = new Result();
		if (!DQOperations.hasTable(pDataset, CatalogPaths.ASSET_VOLUME_SNAPSHOT))
		{
			r.message = DQObservability.t("dq.observe.noTables");
			return r;
		}
		final DQOperations.Settings settings = DQOperations.settings(pDataset);
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		final Date today = DQOperations.today();
		final AdaptationTable local = DQEngine.localTable(pDataset, pAsset);
		final StringBuilder note = new StringBuilder();
		// today's reading
		String origin = null;
		if (local != null && !DQEngine.readableTable(pContext.getSession(), local))
		{
			// the table's size and change times are read with the permissions of whoever asks
			r.message = DQObservability.t("dq.observe.notReadable");
			return r;
		}
		if (local != null)
		{
			final com.onwbp.adaptation.Request allRequest = local.createRequest();
			allRequest.setSession(pContext.getSession());
			final RequestResult all = allRequest.execute();
			Date last = null;
			final TreeMap<Date, Integer> createdPerDay = new TreeMap<Date, Integer>();
			final List<Date> changes = new ArrayList<Date>();
			try
			{
				r.rows = BigDecimal.valueOf(all.getSize());
				for (Adaptation rec; (rec = all.nextAdaptation()) != null;)
				{
					final Date m = rec.getTimeOfLastModification();
					if (m != null && (last == null || m.after(last)))
					{
						last = m;
					}
					if (m != null && changes.size() < 20000)
					{
						changes.add(m);
					}
					final Date c = rec.getTimeOfCreation();
					if (c != null)
					{
						final Date d = DQObservability.dayOf(c);
						final Integer n = createdPerDay.get(d);
						createdPerDay.put(d, Integer.valueOf(n == null ? 1 : n.intValue() + 1));
					}
				}
			}
			finally
			{
				all.close();
			}
			r.lastUpdate = last;
			origin = "EBX_EXACT";
			// how often the table changes: the usual gap between distinct change times of its records, to the minute
			final Set<Date> minutes = new LinkedHashSet<Date>();
			for (final Date c : changes)
			{
				minutes.add(new Date(c.getTime() / 60000L * 60000L));
			}
			if (minutes.size() >= 3)
			{
				r.expectedHours = DQObservability.expectedIntervalHours(new ArrayList<Date>(minutes));
				note.append(DQObservability.t("dq.observe.changes", String.valueOf(minutes.size()))).append(' ');
			}
			// first observation of an EBX table: the past, from the creation dates of the records present today
			if (DQObservability.readings(pDataset, assetKey).isEmpty() && !createdPerDay.isEmpty())
			{
				long running = 0;
				int added = 0;
				for (final java.util.Map.Entry<Date, Integer> e : createdPerDay.entrySet())
				{
					running += e.getValue().intValue();
					if (e.getKey().before(today))
					{
						DQObservability.reading(pContext, pDataset, assetKey, e.getKey(), BigDecimal.valueOf(running), null, "EBX_EXACT");
						added++;
					}
				}
				if (added > 0)
				{
					note.append(DQObservability.t("dq.observe.rebuilt", String.valueOf(added))).append(' ');
				}
			}
		}
		else
		{
			final Object rc = pAsset.get(Asset.ROW_COUNT);
			r.rows = rc instanceof BigDecimal ? (BigDecimal) rc : rc instanceof Number ? BigDecimal.valueOf(((Number) rc).longValue()) : null;
			r.lastUpdate = (Date) pAsset.get(Asset.LAST_REFRESHED_AT);
			origin = "SCAN";
		}
		// freshness history: record changes of the EBX table, or runs of the jobs that write the asset
		final List<Date> updates = DQObservability.jobRuns(pDataset, assetKey);
		if (!updates.isEmpty())
		{
			final Date latestRun = Collections.max(updates);
			if (r.lastUpdate == null || latestRun.after(r.lastUpdate) && local == null)
			{
				r.lastUpdate = latestRun;
			}
			if (r.expectedHours == null || local == null)
			{
				r.expectedHours = DQObservability.expectedIntervalHours(updates);
			}
			note.append(DQObservability.t("dq.observe.jobRuns", String.valueOf(updates.size()))).append(' ');
		}
		// history before today, without the readings confirmed as real issues
		final List<BigDecimal> hRows = new ArrayList<BigDecimal>();
		final List<Boolean> hAnomaly = new ArrayList<Boolean>(), hBaseline = new ArrayList<Boolean>(), hBefore = new ArrayList<Boolean>();
		final List<Date> readingUpdates = new ArrayList<Date>();
		Date firstDay = null, firstUpdate = null, baselineDay = null;
		for (final Adaptation s : DQObservability.readings(pDataset, assetKey))
		{
			if (firstUpdate == null && s.get(AssetVolumeSnapshot.LAST_UPDATED_AT) instanceof Date)
			{
				firstDay = (Date) s.get(AssetVolumeSnapshot.DAY);
				firstUpdate = (Date) s.get(AssetVolumeSnapshot.LAST_UPDATED_AT);
			}
			final Date day = (Date) s.get(AssetVolumeSnapshot.DAY);
			final boolean confirmed = DQObservability.isBaseline(s);
			if (confirmed)
			{
				// a steward confirmed a new level that day: what came before no longer says what to expect
				baselineDay = day;
			}
			hRows.add(s.get(AssetVolumeSnapshot.ROW_COUNT) instanceof BigDecimal ? (BigDecimal) s.get(AssetVolumeSnapshot.ROW_COUNT) : null);
			hAnomaly.add(Boolean.valueOf(Boolean.TRUE.equals(s.get(AssetVolumeSnapshot.ANOMALY))));
			hBaseline.add(Boolean.valueOf(confirmed));
			hBefore.add(Boolean.valueOf(day != null && day.before(today)));
			if (s.get(AssetVolumeSnapshot.LAST_UPDATED_AT) instanceof Date)
			{
				readingUpdates.add((Date) s.get(AssetVolumeSnapshot.LAST_UPDATED_AT));
			}
		}
		final List<BigDecimal> history = DQObservability.history(hRows, hAnomaly, hBaseline, hBefore);
		if (r.expectedHours == null && !readingUpdates.isEmpty())
		{
			if (r.lastUpdate != null)
			{
				readingUpdates.add(r.lastUpdate);
			}
			r.expectedHours = DQObservability.expectedIntervalHours(readingUpdates);
		}
		r.readings = history.size();
		final BigDecimal width = pAsset.get(Asset.OBS_SENSITIVITY) instanceof BigDecimal ? (BigDecimal) pAsset.get(Asset.OBS_SENSITIVITY) : settings.obsSensitivity;
		r.band = DQObservability.band(history, width, settings.obsMinHistory);
		r.volumeAnomaly = r.band != null && r.rows != null && (r.rows.compareTo(r.band[0]) < 0 || r.rows.compareTo(r.band[1]) > 0);
		// answering "expected" widens the band, and the freshness tolerance with it
		final double factor = 2d * Math.max(1d, width.doubleValue() / settings.obsSensitivity.doubleValue());
		r.freshnessAnomaly = DQObservability.stale(r.lastUpdate, r.expectedHours, new Date(), factor);
		// one alert per pause: an answer "expected" on it ends the anomaly until the data moves again
		final String pause = r.freshnessAnomaly ? DQObservability.pauseAnswer(pDataset, assetKey, r.lastUpdate) : null;
		if ("EXPECTED".equals(pause))
		{
			r.freshnessAnomaly = false;
		}
		// a pause older than the watch is shown on the asset, not alerted (see lateBeforeWatch)
		final boolean beforeWatch = r.freshnessAnomaly
			&& DQObservability.lateBeforeWatch(pAsset.get(Asset.OBS_LAST_CHECK_AT) == null, r.lastUpdate, r.expectedHours, firstDay, firstUpdate, factor);
		r.status = r.volumeAnomaly || r.freshnessAnomaly ? "ANOMALY" : r.band == null && r.expectedHours == null ? "LEARNING" : "NORMAL";
		// today's reading
		DQObservability.reading(pContext, pDataset, assetKey, today, r.rows, r.lastUpdate, origin).anomaly(pContext, r.volumeAnomaly);
		// the message
		// the note is stored on the asset: written in the deployment's language, its dates and numbers too
		final Locale language = CatalogLocales.deployment();
		final SimpleDateFormat f = DQObservability.dateFormat(language);
		if (r.rows != null)
		{
			note.append(r.band == null ? DQObservability.t("dq.observe.rowsLearning", DQObservability.n(r.rows, language), String.valueOf(r.readings), String.valueOf(settings.obsMinHistory))
				: DQObservability.t("dq.observe.rowsExpected", DQObservability.n(r.rows, language), DQObservability.n(r.band[0], language), DQObservability.n(r.band[1], language),
					String.valueOf(r.readings))).append(' ');
		}
		if (r.lastUpdate != null)
		{
			note.append(r.expectedHours == null ? DQObservability.t("dq.observe.lastUpdate", f.format(r.lastUpdate))
				: DQObservability.t("dq.observe.lastUpdateEvery", f.format(r.lastUpdate), DQObservability.hours(r.expectedHours, language))).append(' ');
		}
		if (beforeWatch)
		{
			note.append(DQObservability.t("dq.observe.lateBeforeWatch")).append(' ');
		}
		if (baselineDay != null && r.band == null)
		{
			note.append(DQObservability.t("dq.observe.newLevel", java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, language).format(baselineDay))).append(' ');
		}
		final String message = note.toString().trim();
		r.message = message;
		final ValueContextForUpdate u = pContext.getContext(pAsset.getAdaptationName());
		u.setValue(r.status, Asset.OBS_STATUS);
		u.setValue(r.band == null ? null : r.band[0], Asset.OBS_EXPECTED_MIN);
		u.setValue(r.band == null ? null : r.band[1], Asset.OBS_EXPECTED_MAX);
		u.setValue(r.expectedHours == null ? null : r.expectedHours.setScale(2, RoundingMode.HALF_UP), Asset.OBS_EXPECTED_REFRESH_HOURS);
		u.setValue(new Date(), Asset.OBS_LAST_CHECK_AT);
		u.setValue(DQOperations.cut(message, 2000), Asset.OBS_MESSAGE);
		pContext.doModifyContent(pAsset, u);
		// alerts, once a day per asset and kind
		final String recipients = DQObservability.recipients(pDataset, pAsset);
		if (r.volumeAnomaly && !DQObservability.alertedToday(pDataset, assetKey, "VOLUME_ANOMALY"))
		{
			CatalogAlerts.create(pContext, pDataset, "VOLUME_ANOMALY", "WARNING", pAsset, null, com.on.ebx.catalog.core.CatalogKeys.day(new java.util.Date()),
				// the texts of an alert: a code and its arguments, rendered in the reader's language (CatalogAlerts.render)
				CatalogAlerts.title("alert.obs.title.volume", DQObservability.name(pAsset)),
				CatalogAlerts.code("alert.obs.volume", DQObservability.count(r.rows), DQObservability.count(r.band[0]), DQObservability.count(r.band[1]), String.valueOf(r.readings)),
				recipients);
			Automation.fire(pContext, pDataset, Automation.Event.of("ANOMALY_RAISED", pAsset).subject(DQObservability.t("dq.observe.subject.volume", DQObservability.name(pAsset))));
		}
		if (r.freshnessAnomaly && pause == null && !beforeWatch)
		{
			CatalogAlerts.create(pContext, pDataset, "FRESHNESS_ANOMALY", "WARNING", pAsset, null, "since " + (r.lastUpdate == null ? "never" : String.valueOf(r.lastUpdate.getTime())),
				CatalogAlerts.title("alert.obs.title.freshness", DQObservability.name(pAsset)),
				CatalogAlerts.code("alert.obs.freshness", f.format(r.lastUpdate), DQObservability.hoursCode(r.expectedHours)),
				recipients);
			Automation.fire(pContext, pDataset,
				Automation.Event.of("ANOMALY_RAISED", pAsset).subject(DQObservability.t("dq.observe.subject.freshness", f.format(r.lastUpdate), DQObservability.name(pAsset))));
		}
		return r;
	}

	/** Observes one asset in its own procedure. */
	public static Result observeNow(final com.orchestranetworks.instance.Repository pRepository, final com.orchestranetworks.service.Session pSession,
		final String pAssetKey) throws OperationException
	{
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null)
		{
			return null;
		}
		final Result[] out = new Result[1];
		final com.orchestranetworks.service.ProcedureResult r = com.orchestranetworks.service.ProgrammaticService.createForSession(pSession, dataset.getHome())
			.execute(new com.orchestranetworks.service.Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					final Adaptation asset = CatalogRecords.byKey(dataset, CatalogPaths.ASSET, pAssetKey);
					if (asset != null)
					{
						out[0] = DQObservability.observe(pContext, dataset, asset);
					}
				}
			});
		if (r.hasFailed())
		{
			throw r.getException();
		}
		return out[0];
	}

	/** The active assets not observed today, at most {@code pLimit}. */
	public static List<String> dueToday(final Adaptation pDataset, final int pLimit)
	{
		final List<String> out = new ArrayList<String>();
		if (!DQOperations.hasTable(pDataset, CatalogPaths.ASSET_VOLUME_SNAPSHOT) || !DQOperations.settings(pDataset).obsEnabled)
		{
			return out;
		}
		final Date today = DQOperations.today();
		final RequestResult rows = pDataset.getTable(CatalogPaths.ASSET).createRequest().execute();
		try
		{
			for (Adaptation a; out.size() < pLimit && (a = rows.nextAdaptation()) != null;)
			{
				final Date last = (Date) a.get(Asset.OBS_LAST_CHECK_AT);
				if ("OFF".equals(a.getString(Asset.OBS_STATUS)) || "DELETED".equals(a.getString(Asset.STATUS)) || last != null && !last.before(today))
				{
					continue;
				}
				out.add(a.getOccurrencePrimaryKey().format());
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	/** A steward answered a volume or freshness alert: "expected" widens the range of the asset and clears the reading. */
	public static void learn(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAlert) throws OperationException
	{
		final String feedback = pAlert.getString(CatalogPaths.Alert.FEEDBACK);
		final String kind = pAlert.getString(CatalogPaths.Alert.KIND);
		final Adaptation asset = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, pAlert.getString(CatalogPaths.Alert.ASSET));
		if (asset == null || !"EXPECTED".equals(feedback))
		{
			return;
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final ValueContextForUpdate u = pContext.getContext(asset.getAdaptationName());
				final BigDecimal now0 = asset.get(Asset.OBS_SENSITIVITY) instanceof BigDecimal ? (BigDecimal) asset.get(Asset.OBS_SENSITIVITY)
					: DQOperations.settings(pDataset).obsSensitivity;
				if ("FRESHNESS_ANOMALY".equals(kind))
				{
					// a pause on purpose: tolerate longer gaps for this asset (each answer: half as long again)
					u.setValue(now0.multiply(new BigDecimal("1.5")).setScale(2, RoundingMode.HALF_UP), Asset.OBS_SENSITIVITY);
				}
				if ("VOLUME_ANOMALY".equals(kind))
				{
					final BigDecimal now = asset.get(Asset.OBS_SENSITIVITY) instanceof BigDecimal ? (BigDecimal) asset.get(Asset.OBS_SENSITIVITY)
						: DQOperations.settings(pDataset).obsSensitivity;
					u.setValue(now.multiply(new BigDecimal("1.5")).setScale(2, RoundingMode.HALF_UP), Asset.OBS_SENSITIVITY);
					// the reading of that day becomes normal history
					final Date day = DQObservability.dayOf((Date) pAlert.get(CatalogPaths.Alert.CREATED_AT));
					for (final Adaptation s : DQObservability.readings(pDataset, asset.getOccurrencePrimaryKey().format()))
					{
						if (day.equals(s.get(AssetVolumeSnapshot.DAY)) && (Boolean.TRUE.equals(s.get(AssetVolumeSnapshot.ANOMALY)) || !DQObservability.isBaseline(s)))
						{
							final ValueContextForUpdate v = pContext.getContext(s.getAdaptationName());
							v.setValue(Boolean.FALSE, AssetVolumeSnapshot.ANOMALY);
							// 2026-12-01: the confirmed reading starts the history again. Before, the old readings kept the old range, the
							// following days were anomalies again, and an anomaly is left out of the history: one alert a day, for ever
							// (41 rows a day, then 300,000 for good).
							if (s.getSchemaNode().getNode(AssetVolumeSnapshot.BASELINE) != null)
							{
								v.setValue(Boolean.TRUE, AssetVolumeSnapshot.BASELINE);
							}
							pContext.doModifyContent(s, v);
						}
					}
				}
				u.setValue("NORMAL", Asset.OBS_STATUS);
				final String before = asset.getString(Asset.OBS_MESSAGE);
				u.setValue(DQOperations.cut(DQObservability.t("VOLUME_ANOMALY".equals(kind) ? "dq.observe.expectedVolume" : "dq.observe.expectedPause") + " "
					+ (before == null ? "" : before), 2000), Asset.OBS_MESSAGE);
				pContext.doModifyContent(asset, u);
			}
		});
	}

	/** True for the reading a steward confirmed as a new level (the field exists since 2026-12-01; false on a model without it). */
	static boolean isBaseline(final Adaptation pReading)
	{
		return pReading.getSchemaNode().getNode(AssetVolumeSnapshot.BASELINE) != null && Boolean.TRUE.equals(pReading.get(AssetVolumeSnapshot.BASELINE));
	}

	/**
	 * Pure: the readings the expected range is learned from. {@code pRows.get(i)} is the row count of reading i (oldest first, null when it
	 * has none), the same index of {@code pAnomaly} whether it was kept as an anomaly, of {@code pBaseline} whether a steward confirmed it as a new
	 * level, of {@code pBeforeToday} whether it is of an earlier day. A confirmed reading drops everything before it.
	 */
	static List<BigDecimal> history(final List<BigDecimal> pRows, final List<Boolean> pAnomaly, final List<Boolean> pBaseline, final List<Boolean> pBeforeToday)
	{
		final List<BigDecimal> out = new ArrayList<BigDecimal>();
		for (int i = 0; i < pRows.size(); i++)
		{
			if (pBaseline.get(i).booleanValue())
			{
				out.clear();
			}
			if (pBeforeToday.get(i).booleanValue() && pRows.get(i) != null && !pAnomaly.get(i).booleanValue())
			{
				out.add(pRows.get(i));
			}
		}
		return out;
	}

	// ------------------------------------------------------------------ readings

	private static final class Reading
	{
		final Adaptation row;

		Reading(final Adaptation pRow)
		{
			this.row = pRow;
		}

		void anomaly(final ProcedureContext pContext, final boolean pAnomaly) throws OperationException
		{
			if (this.row != null && !Boolean.valueOf(pAnomaly).equals(this.row.get(AssetVolumeSnapshot.ANOMALY)))
			{
				final ValueContextForUpdate v = pContext.getContext(this.row.getAdaptationName());
				v.setValue(Boolean.valueOf(pAnomaly), AssetVolumeSnapshot.ANOMALY);
				pContext.doModifyContent(this.row, v);
			}
		}
	}

	private static Reading reading(final ProcedureContext pContext, final Adaptation pDataset, final String pAsset, final Date pDay, final BigDecimal pRows,
		final Date pLastUpdate, final String pOrigin) throws OperationException
	{
		final AdaptationTable table = pDataset.getTable(CatalogPaths.ASSET_VOLUME_SNAPSHOT);
		Adaptation existing = null;
		for (final Adaptation s : DQObservability.readings(pDataset, pAsset))
		{
			if (pDay.equals(s.get(AssetVolumeSnapshot.DAY)))
			{
				existing = s;
			}
		}
		final ValueContextForUpdate v = existing == null ? pContext.getContextForNewOccurrence(table) : pContext.getContext(existing.getAdaptationName());
		if (existing == null)
		{
			v.setValue(pAsset, AssetVolumeSnapshot.ASSET);
			v.setValue(pDay, AssetVolumeSnapshot.DAY);
		}
		v.setValue(pRows, AssetVolumeSnapshot.ROW_COUNT);
		v.setValue(pLastUpdate, AssetVolumeSnapshot.LAST_UPDATED_AT);
		v.setValue(pOrigin, AssetVolumeSnapshot.ORIGIN);
		return new Reading(existing == null ? pContext.doCreateOccurrence(v, table) : pContext.doModifyContent(existing, v));
	}

	/** The readings of an asset, oldest first. */
	public static List<Adaptation> readings(final Adaptation pDataset, final String pAsset)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (!DQOperations.hasTable(pDataset, CatalogPaths.ASSET_VOLUME_SNAPSHOT))
		{
			return out;
		}
		final Request q = pDataset.getTable(CatalogPaths.ASSET_VOLUME_SNAPSHOT).createRequest();
		q.setXPathFilter("./asset='" + DQOperations.q(pAsset) + "'");
		final RequestResult rows = q.execute();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				out.add(r);
			}
		}
		finally
		{
			rows.close();
		}
		Collections.sort(out, new java.util.Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return ((Date) a.get(AssetVolumeSnapshot.DAY)).compareTo((Date) b.get(AssetVolumeSnapshot.DAY));
			}
		});
		return out;
	}

	/** End times of the runs of the jobs that write the asset (lineage edges into it that name a job). */
	static List<Date> jobRuns(final Adaptation pDataset, final String pAsset)
	{
		final Set<String> jobs = new LinkedHashSet<String>();
		final Request edges = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		edges.setXPathFilter("./toAsset='" + DQOperations.q(pAsset) + "' and osd:is-not-null(./job)");
		final RequestResult e = edges.execute();
		try
		{
			for (Adaptation r; (r = e.nextAdaptation()) != null;)
			{
				jobs.add(r.getString(CatalogPaths.LineageEdge.JOB));
			}
		}
		finally
		{
			e.close();
		}
		final List<Date> out = new ArrayList<Date>();
		if (jobs.isEmpty())
		{
			return out;
		}
		final AdaptationTable runs = pDataset.getTable(CatalogPaths.RUN);
		final boolean hasLastEvent = runs.getTableOccurrenceRootNode().getNode(DQObservability.RUN_LAST_EVENT_AT) != null;
		for (final String job : jobs)
		{
			final Request q = runs.createRequest();
			q.setXPathFilter("./job='" + DQOperations.q(job) + "'");
			final RequestResult rr = q.execute();
			try
			{
				for (Adaptation r; (r = rr.nextAdaptation()) != null;)
				{
					Object t = hasLastEvent ? r.get(DQObservability.RUN_LAST_EVENT_AT) : null;
					if (!(t instanceof Date))
					{
						t = r.get(CatalogPaths.Run.ENDED_AT) instanceof Date ? r.get(CatalogPaths.Run.ENDED_AT) : r.get(CatalogPaths.Run.STARTED_AT);
					}
					if (t instanceof Date)
					{
						out.add((Date) t);
					}
				}
			}
			finally
			{
				rr.close();
			}
		}
		return out;
	}

	private static boolean alertedToday(final Adaptation pDataset, final String pAsset, final String pKind)
	{
		final Request q = pDataset.getTable(CatalogPaths.ALERT).createRequest();
		q.setXPathFilter("./asset='" + DQOperations.q(pAsset) + "' and ./kind='" + pKind + "' and date-greater-than(./createdAt, '"
			+ new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ENGLISH).format(DQOperations.today()) + "')");
		final RequestResult r = q.execute();
		try
		{
			return r.nextAdaptation() != null;
		}
		finally
		{
			r.close();
		}
	}

	/** For the freshness alerts raised since {@code pSince}: "EXPECTED" or "REAL_ISSUE" when answered, "" when raised but not answered, null when none. */
	private static String pauseAnswer(final Adaptation pDataset, final String pAsset, final Date pSince)
	{
		final Request q = pDataset.getTable(CatalogPaths.ALERT).createRequest();
		q.setXPathFilter("./asset='" + DQOperations.q(pAsset) + "' and ./kind='FRESHNESS_ANOMALY' and date-greater-than(./createdAt, '"
			+ new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ENGLISH).format(pSince) + "')");
		final RequestResult r = q.execute();
		String answer = null;
		try
		{
			for (Adaptation a; (a = r.nextAdaptation()) != null;)
			{
				final String f = a.getString(CatalogPaths.Alert.FEEDBACK);
				answer = f != null ? f : answer == null ? "" : answer;
				if ("EXPECTED".equals(f))
				{
					return f;
				}
			}
		}
		finally
		{
			r.close();
		}
		return answer;
	}

	static String recipients(final Adaptation pDataset, final Adaptation pAsset)
	{
		final Set<String> contacts = new LinkedHashSet<String>();
		for (final Path p : new Path[] { Asset.STEWARD, Asset.OWNER, Asset.TECHNICAL_EXPERT })
		{
			final String code = pAsset.getString(p);
			if (code != null)
			{
				contacts.add(People.contact(pDataset, code));
			}
		}
		final Object watchers = pAsset.get(Asset.WATCHERS);
		if (watchers instanceof List)
		{
			for (final Object w : (List<?>) watchers)
			{
				contacts.add(People.contact(pDataset, String.valueOf(w)));
			}
		}
		final StringBuilder b = new StringBuilder();
		for (final String c : contacts)
		{
			b.append(b.length() == 0 ? "" : ", ").append(c);
		}
		return b.toString();
	}

	static Date dayOf(final Date pDate)
	{
		final Calendar c = Calendar.getInstance();
		c.setTime(pDate == null ? new Date() : pDate);
		c.set(Calendar.HOUR_OF_DAY, 0);
		c.set(Calendar.MINUTE, 0);
		c.set(Calendar.SECOND, 0);
		c.set(Calendar.MILLISECOND, 0);
		return c.getTime();
	}

	private static String name(final Adaptation pAsset)
	{
		final String b = pAsset.getString(Asset.BUSINESS_NAME);
		final String n = b != null ? b : pAsset.getString(Asset.QUALIFIED_NAME);
		// 2026-11-26: the same topic or table often exists on several platforms; the alert says which one
		final String sourceKey = pAsset.getString(Asset.SOURCE);
		final Adaptation source = sourceKey == null ? null : CatalogRecords.byKey(pAsset.getContainer(), CatalogPaths.SOURCE, sourceKey);
		final String label = source == null ? null : CatalogLocales.label(source, null);
		return label == null || label.trim().isEmpty() || label.trim().equals(n) ? n : n + " (" + label.trim() + ")";
	}

	/** A text of the observations in the deployment's language: what is stored on the asset or in a log, read later by anyone. */
	private static String t(final String pKey, final Object... pArgs)
	{
		return CatalogLocales.text(pKey, pArgs);
	}

	/** The date and time of a stored note, written as {@code pLocale} writes them (the pattern is a text of the bundles). */
	private static SimpleDateFormat dateFormat(final Locale pLocale)
	{
		try
		{
			return new SimpleDateFormat(com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "dq.observe.dateFormat"), pLocale);
		}
		catch (final IllegalArgumentException ex)
		{
			return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH); // a pattern the bundle got wrong
		}
	}

	static String n(final BigDecimal pValue, final Locale pLocale)
	{
		return pValue == null ? "?" : String.format(pLocale, "%,d", Long.valueOf(pValue.longValue()));
	}

	/** A count as an argument of a coded alert text: a number, grouped in the reader's language when the text is rendered. */
	private static Object count(final BigDecimal pValue)
	{
		return pValue == null ? "?" : (Object) Long.valueOf(pValue.longValue());
	}

	/** "5 minutes", "6 hours", "2 days", in the deployment's language. */
	public static String hours(final BigDecimal pHours)
	{
		return DQObservability.hours(pHours, CatalogLocales.deployment());
	}

	/** "5 minutes", "6 hours", "2 days", in {@code pLocale}. */
	public static String hours(final BigDecimal pHours, final Locale pLocale)
	{
		final String[] d = DQObservability.duration(pHours);
		return d == null ? "?" : com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, d[0], d[1]);
	}

	/** {@link #hours} as a coded text, for an alert: the unit is written in the reader's language when the alert is rendered. */
	static String hoursCode(final BigDecimal pHours)
	{
		final String[] d = DQObservability.duration(pHours);
		return d == null ? "?" : CatalogAlerts.code(d[0], d[1]);
	}

	/** Pure: the bundle key of the unit and the count, minutes under an hour, hours under two days, then days; null for no value. */
	static String[] duration(final BigDecimal pHours)
	{
		if (pHours == null)
		{
			return null;
		}
		final double h = pHours.doubleValue();
		if (h < 1)
		{
			final long m = Math.max(1, Math.round(h * 60));
			return new String[] { m == 1 ? "alert.obs.duration.minute" : "alert.obs.duration.minutes", String.valueOf(m) };
		}
		if (h < 48)
		{
			final long r = Math.round(h);
			return new String[] { r == 1 ? "alert.obs.duration.hour" : "alert.obs.duration.hours", String.valueOf(r) };
		}
		return new String[] { "alert.obs.duration.days", String.valueOf(Math.round(h / 24)) };
	}
}
