package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Audit D2-03: the trust score of an asset and of a product is stored ({@code trustScoreStored}, {@code trustScoreAt}), so that no
 * read of an asset scans its columns. Computing it needs the asset's columns ({@link TrustScoreFunction#score}); that is done where
 * the data changes, not where it is read:
 * <ul>
 * <li>{@link #columnChanged}: the trigger of {@code Column} recomputes the asset of the column when a field the score reads
 * changed ({@link #relevantColumnChange}), then the products that hold the asset;</li>
 * <li>{@link #refresh}: a bounded pass (the scheduled task {@code TrustScoreRefreshTask}) computes the rows with no score and
 * recomputes those older than a day, because the score compares dates with the clock and because a change of the asset's own fields
 * (description, owner, domain...) has no trigger of its own here.</li>
 * </ul>
 * A write is made only when the figure changed or none was stored, so a scan that changes nothing writes nothing. The recompute of a
 * column write can be switched off for a bulk load with {@code -Debx.catalog.trust.recomputeOnWrite=false}; the refresh pass then
 * catches up.
 */
public final class TrustScoreStore
{
	public static final Path ASSET_STORED = Path.parse("./trustScoreStored");
	public static final Path ASSET_AT = Path.parse("./trustScoreAt");
	public static final Path PRODUCT_STORED = Path.parse("./trustScoreStored");
	public static final Path PRODUCT_AT = Path.parse("./trustScoreAt");
	/** JVM property: {@code false} stops the column trigger from recomputing (the refresh pass still does). */
	public static final String PROP_ON_WRITE = "ebx.catalog.trust.recomputeOnWrite";
	/** A stored score older than this is recomputed by the refresh pass (the score compares dates with the clock). */
	public static final long DEFAULT_MAX_AGE_MS = 24L * 3600000L;

	/** The fields of a column the score reads; a change of anything else (the routine scan dates) leaves the score alone. */
	private static final Path[] COLUMN_FIELDS = { CatalogPaths.Column.DESCRIPTION, CatalogPaths.Column.BUSINESS_NAME, CatalogPaths.Column.DRIFT_FLAG,
		CatalogPaths.Column.SENSITIVITY, CatalogPaths.Column.TAGS, CatalogPaths.Column.LAST_PROFILED_AT, CatalogPaths.Column.ASSET };

	/** JVM property: assets scored per run by the refresh pass, the task and the startup pass alike (default 2000). */
	public static final String PROP_LIMIT = "ebx.catalog.trust.refreshLimit";
	/** Startup rounds of {@link #refresh} at most (each scores up to the limit), so the pass stays bounded whatever the catalog. */
	static final int STARTUP_ROUNDS = 50;

	/** The fields of an asset the score reads (the scan date is left out: the daily refresh covers its two-day threshold). */
	private static final Path[] ASSET_FIELDS = { CatalogPaths.Asset.DESCRIPTION, CatalogPaths.Asset.OWNER, CatalogPaths.Asset.DOMAIN, CatalogPaths.Asset.STEWARD,
		CatalogPaths.Asset.SENSITIVITY, CatalogPaths.Asset.STATUS, CatalogPaths.Asset.REFRESH_FREQUENCY, CatalogPaths.Asset.LAST_REFRESHED_AT };

	private TrustScoreStore()
	{
	}

	/** The stored score of an Asset or DataProduct row, null when none was computed yet. */
	public static Integer stored(final Adaptation pRow)
	{
		final Path field = pRow.getContainerTable().getTablePath().equals(CatalogPaths.DATA_PRODUCT) ? PRODUCT_STORED : ASSET_STORED;
		final Object v = pRow.get(field);
		return v instanceof Number ? Integer.valueOf(((Number) v).intValue()) : null;
	}

	/** Those fields of a column the score reads that the write changed. */
	public static List<Path> changedScoreFields(final com.orchestranetworks.schema.trigger.ValueChanges pChanges)
	{
		final List<Path> out = new ArrayList<Path>();
		for (final Path p : TrustScoreStore.COLUMN_FIELDS)
		{
			if (pChanges.getChange(p) != null) out.add(p);
		}
		return out;
	}

	/** The limit of rows scored per run: the property, 2000 by default, never under 1. */
	public static int defaultLimit()
	{
		try
		{
			return Math.max(1, Integer.parseInt(System.getProperty(PROP_LIMIT, "2000").trim()));
		}
		catch (final NumberFormatException ex)
		{
			return 2000;
		}
	}

	/** Those fields of an asset the score reads that the write changed. */
	public static List<Path> changedAssetFields(final com.orchestranetworks.schema.trigger.ValueChanges pChanges)
	{
		final List<Path> out = new ArrayList<Path>();
		for (final Path p : TrustScoreStore.ASSET_FIELDS)
		{
			if (pChanges.getChange(p) != null) out.add(p);
		}
		return out;
	}

	/** True when an edit of these asset fields must recompute the score. Pure. */
	public static boolean relevantAssetChange(final Collection<Path> pChanged)
	{
		for (final Path p : TrustScoreStore.ASSET_FIELDS)
		{
			if (pChanged.contains(p)) return true;
		}
		return false;
	}

	/** Called by the trigger of Asset after a modify: recomputes when a field the score reads changed (same guard as {@link #columnChanged}). */
	public static void assetChanged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset, final Collection<Path> pChanged)
	{
		if (!onWrite() || !relevantAssetChange(pChanged)) return;
		try
		{
			recomputeAsset(pContext, pDataset, pAsset);
		}
		catch (final OperationException | RuntimeException ex)
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] trust score not recomputed after an asset change (the refresh pass will): " + ex);
		}
	}

	/** The startup pass: scores every asset and product that has none, in rounds of at most {@link #defaultLimit}, up to {@link #STARTUP_ROUNDS}. Returns the rows stored. */
	public static int fillMissing(final Repository pRepository, final Session pSession) throws OperationException
	{
		int stored = 0;
		for (int round = 0; round < STARTUP_ROUNDS; round++)
		{
			final Result r = refresh(pRepository, pSession, Long.MAX_VALUE, defaultLimit());
			stored += r.assetsDone + r.productsDone;
			if (!r.truncated) break;
		}
		return stored;
	}

	/** True when the column trigger must recompute: the column is new, or one of the fields the score reads changed. Pure. */
	public static boolean relevantColumnChange(final boolean pCreated, final Collection<Path> pChanged)
	{
		if (pCreated) return true;
		for (final Path p : TrustScoreStore.COLUMN_FIELDS)
		{
			if (pChanged.contains(p)) return true;
		}
		return false;
	}

	/** True when a row with this score time must be recomputed: no time, or older than {@code pMaxAgeMs}. Pure. */
	public static boolean needsRefresh(final Date pAt, final Date pNow, final long pMaxAgeMs)
	{
		return pAt == null || pNow.getTime() - pAt.getTime() > pMaxAgeMs;
	}

	/** True when the stored figure must be written: none stored, or a different one. Pure. */
	public static boolean mustWrite(final Integer pStored, final int pFresh)
	{
		return pStored == null || pStored.intValue() != pFresh;
	}

	static boolean onWrite()
	{
		return !"false".equalsIgnoreCase(System.getProperty(PROP_ON_WRITE));
	}

	/**
	 * Called by the trigger of Column after a create or a modify: recomputes the asset of the column and the products that hold it.
	 * Runs inside the trigger's procedure (the caller grants the privileges). Never throws for a figure it could not compute: the
	 * column write must not fail for a score, the next refresh pass catches up; the failure is logged.
	 */
	public static void columnChanged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final boolean pCreated,
		final Collection<Path> pChanged)
	{
		if (!onWrite() || !relevantColumnChange(pCreated, pChanged)) return;
		try
		{
			final String assetId = pColumn.getString(CatalogPaths.Column.ASSET);
			if (assetId == null) return;
			final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(assetId));
			if (asset != null) recomputeAsset(pContext, pDataset, asset);
		}
		catch (final OperationException | RuntimeException ex)
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] trust score not recomputed after a column change (the refresh pass will): " + ex);
		}
	}

	/** Recomputes the stored score of one asset from its columns (one request) and then that of the products that hold it. */
	public static void recomputeAsset(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final int fresh = TrustScoreFunction.score(pAsset);
		writeAsset(pContext, pAsset, fresh, new Date());
		recomputeProductsOf(pContext, pDataset, pAsset.getOccurrencePrimaryKey().format());
	}

	/** The products that list the asset, rescored from the stored scores of their members. */
	static void recomputeProductsOf(final ProcedureContext pContext, final Adaptation pDataset, final String pAssetId) throws OperationException
	{
		final Request request = pDataset.getTable(CatalogPaths.DATA_PRODUCT).createRequest();
		request.setXPathFilter("./assets=" + com.on.ebx.catalog.core.CatalogKeys.literal(pAssetId));
		final List<Adaptation> products = Tagging.rows(request);
		if (products.isEmpty()) return;
		final Map<String, Boolean> late = lateOf(pDataset, products);
		for (final Adaptation p : products)
		{
			writeProduct(pContext, p, ProductTrustScoreFunction.score(p, null, late), new Date());
		}
	}

	private static Map<String, Boolean> lateOf(final Adaptation pDataset, final Collection<Adaptation> pProducts)
	{
		final List<String> ids = new ArrayList<String>();
		for (final Adaptation p : pProducts) ids.add(p.getOccurrencePrimaryKey().format());
		return OutputPorts.lateByProduct(pDataset, ids);
	}

	static void writeAsset(final ProcedureContext pContext, final Adaptation pAsset, final int pScore, final Date pNow) throws OperationException
	{
		if (!mustWrite(stored(pAsset), pScore) && pAsset.get(ASSET_AT) != null && !needsRefresh((Date) pAsset.get(ASSET_AT), pNow, DEFAULT_MAX_AGE_MS)) return;
		write(pContext, pAsset, pScore, pNow, ASSET_STORED, ASSET_AT);
	}

	static void writeProduct(final ProcedureContext pContext, final Adaptation pProduct, final int pScore, final Date pNow) throws OperationException
	{
		if (!mustWrite(stored(pProduct), pScore) && pProduct.get(PRODUCT_AT) != null && !needsRefresh((Date) pProduct.get(PRODUCT_AT), pNow, DEFAULT_MAX_AGE_MS)) return;
		write(pContext, pProduct, pScore, pNow, PRODUCT_STORED, PRODUCT_AT);
	}

	private static void write(final ProcedureContext pContext, final Adaptation pRow, final int pScore, final Date pNow, final Path pStored, final Path pAt)
		throws OperationException
	{
		final ValueContextForUpdate update = pContext.getContext(pRow.getAdaptationName());
		update.setValue(Integer.valueOf(pScore), pStored);
		update.setValue(pNow, pAt);
		pContext.doModifyContent(pRow, update);
	}

	/** What one pass did: rows seen that needed a score, rows written. */
	public static final class Result
	{
		public int assetsDone, productsDone;
		/** True when more rows needed a score than the limit allowed: the next pass continues. */
		public boolean truncated;
	}

	/**
	 * The bounded pass: assets with no stored score, or one older than {@code pMaxAgeMs}, at most {@code pLimit} of them, scored with
	 * batched column reads ({@link TrustScores#assets}); then the products that have no score, are older than the limit, or hold one
	 * of those assets. The assets are read once, as a stream, without a filter on their date (an XPath on a date is not worth the doubt
	 * on a table this small); the columns are never read for a row that is up to date.
	 */
	public static Result refresh(final Repository pRepository, final Session pSession, final long pMaxAgeMs, final int pLimit) throws OperationException
	{
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		final Result result = new Result();
		if (dataset == null || dataset.getTable(CatalogPaths.ASSET).getTableOccurrenceRootNode().getNode(ASSET_STORED) == null) return result;
		final Date now = new Date();
		final List<Adaptation> assets = new ArrayList<Adaptation>();
		final AdaptationTable assetTable = dataset.getTable(CatalogPaths.ASSET);
		final RequestResult rows = assetTable.createRequest().execute();
		try
		{
			for (Adaptation a; (a = rows.nextAdaptation()) != null;)
			{
				if (!needsRefresh((Date) a.get(ASSET_AT), now, pMaxAgeMs) && stored(a) != null) continue;
				if (assets.size() >= pLimit)
				{
					result.truncated = true;
					break;
				}
				assets.add(a);
			}
		}
		finally
		{
			rows.close();
		}
		final Map<String, Integer> scores = assets.isEmpty() ? new LinkedHashMap<String, Integer>() : TrustScores.assets(dataset, assets);
		final List<Adaptation> products = new ArrayList<Adaptation>();
		final RequestResult prows = dataset.getTable(CatalogPaths.DATA_PRODUCT).createRequest().execute();
		try
		{
			for (Adaptation p; (p = prows.nextAdaptation()) != null;)
			{
				boolean hit = needsRefresh((Date) p.get(PRODUCT_AT), now, pMaxAgeMs) || stored(p) == null;
				final Object members = p.get(CatalogPaths.DataProduct.ASSETS);
				if (!hit && members instanceof List) for (final Object id : (List<?>) members) hit |= scores.containsKey(String.valueOf(id));
				if (hit) products.add(p);
			}
		}
		finally
		{
			prows.close();
		}
		final List<Adaptation> productRows = products;
		final Map<String, Integer> assetScores = scores;
		final ProcedureResult written = ProgrammaticService.createForSession(pSession, dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				pProcedure.setTriggerActivation(false);
				for (final Adaptation a : assets)
				{
					final Integer s = assetScores.get(a.getOccurrencePrimaryKey().format());
					if (s != null)
					{
						write(pProcedure, a, s.intValue(), now, ASSET_STORED, ASSET_AT);
						result.assetsDone++;
					}
				}
				final Map<String, Boolean> late = lateOf(dataset, productRows);
				for (final Adaptation p : productRows)
				{
					write(pProcedure, p, ProductTrustScoreFunction.score(p, assetScores, late), now, PRODUCT_STORED, PRODUCT_AT);
					result.productsDone++;
				}
			}
		});
		if (written.hasFailed())
		{
			throw OperationException.createError("Trust scores not stored: " + written.getExceptionFullMessage(Locale.ENGLISH));
		}
		return result;
	}
}
