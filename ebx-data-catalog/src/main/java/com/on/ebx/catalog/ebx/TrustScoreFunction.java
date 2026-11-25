package com.on.ebx.catalog.ebx;

import java.util.Collections;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.schema.ValueFunction;
import com.orchestranetworks.schema.ValueFunctionContext;

/**
 * {@code Asset.trustScore}, 0-100, four blocks:
 * <ul>
 * <li><b>documentation</b> (30): description 10, owner 10, at least half of the columns described 10;</li>
 * <li><b>freshness</b> (25): seen by a scan within 2 days 15; refreshed within twice its declared
 * frequency 10 (5 when the frequency is unknown but the asset was seen recently);</li>
 * <li><b>quality</b> (30): profiled within 7 days 10, no column in drift 15, status ACTIVE 5;</li>
 * <li><b>governance</b> (15): domain 5, steward 5, classification done (a sensitivity or a tag) 5.</li>
 * </ul>
 * Audit D2-03: the field is NOT computed on read any more. {@code getValue} answers the stored figure
 * ({@link TrustScoreStore}), which the trigger of Column and the refresh pass keep; an asset with no stored score yet answers null
 * (empty) until the first computation. {@link #score(Adaptation)} is the one computation that reads the asset's columns, called
 * by the store only.
 */
public final class TrustScoreFunction implements ValueFunction
{
	@Override
	public void setup(final ValueFunctionContext pContext)
	{
		// no dependency declaration available on ValueFunctionContext
	}

	@Override
	public Object getValue(final Adaptation pAsset)
	{
		return TrustScoreStore.stored(pAsset);
	}

	/** The score computed from the asset's columns: one request that scans the table. For {@link TrustScoreStore} only, never for a read. */
	public static int score(final Adaptation pAsset)
	{
		final Request request = pAsset.getContainer().getTable(CatalogPaths.COLUMN).createRequest();
		request.setXPathFilter("./asset=" + com.on.ebx.catalog.core.CatalogKeys.literal(pAsset.getOccurrencePrimaryKey().format()));
		return TrustScoreFunction.score(pAsset, Tagging.rows(request));
	}

	/**
	 * The score from the asset's columns already read (null = none). A page listing many assets must use
	 * this one: an osd:function is not cached, every read of {@code Asset.trustScore} runs the column
	 * request again.
	 */
	public static int score(final Adaptation pAsset, final List<Adaptation> pColumns)
	{
		final List<Adaptation> columns = pColumns == null ? Collections.<Adaptation>emptyList() : pColumns;
		int described = 0, drifted = 0, classified = 0;
		Date lastProfiled = null;
		for (final Adaptation c : columns)
		{
			if (TrustScoreFunction.filled(c.getString(CatalogPaths.Column.DESCRIPTION)) || TrustScoreFunction.filled(c.getString(CatalogPaths.Column.BUSINESS_NAME))) described++;
			if (Boolean.TRUE.equals(c.get(CatalogPaths.Column.DRIFT_FLAG))) drifted++;
			if (c.getString(CatalogPaths.Column.SENSITIVITY) != null || (c.get(CatalogPaths.Column.TAGS) instanceof List && !((List<?>) c.get(CatalogPaths.Column.TAGS)).isEmpty())) classified++;
			final Date p = (Date) c.get(CatalogPaths.Column.LAST_PROFILED_AT);
			if (p != null && (lastProfiled == null || p.after(lastProfiled))) lastProfiled = p;
		}
		return TrustScoreFunction.score(pAsset, columns.size(), described, drifted, classified, lastProfiled);
	}

	/**
	 * The score from figures of the asset's columns already summed (a screen that summarises every column of a dataset in one
	 * streaming read): the number of columns, of those described (description or business name), in drift, classified (a
	 * sensitivity or a tag), and the latest profiling date (null: never).
	 */
	public static int score(final Adaptation pAsset, final int pColumns, final int pDescribed, final int pDrifted, final int pClassified, final Date pLastProfiled)
	{
		final Date now = new Date();
		int score = 0;
		// documentation
		if (TrustScoreFunction.filled(pAsset.getString(CatalogPaths.Asset.DESCRIPTION))) score += 10;
		if (TrustScoreFunction.filled(pAsset.getString(CatalogPaths.Asset.OWNER))) score += 10;
		if (pColumns > 0 && pDescribed * 2 >= pColumns) score += 10;
		// freshness
		final Date lastSeen = (Date) pAsset.get(CatalogPaths.Asset.LAST_SEEN);
		final boolean seenRecently = lastSeen != null && now.getTime() - lastSeen.getTime() <= 2L * 86400000L;
		if (seenRecently) score += 15;
		final Date refreshed = (Date) pAsset.get(CatalogPaths.Asset.LAST_REFRESHED_AT);
		final long period = TrustScoreFunction.periodMs(pAsset.getString(CatalogPaths.Asset.REFRESH_FREQUENCY));
		if (refreshed != null && period > 0 && now.getTime() - refreshed.getTime() <= 2 * period) score += 10;
		else if (refreshed == null || period == 0)
		{
			// no frequency to hold the refresh against, or no refresh known: recent evidence is worth 5
			final boolean refreshedRecently = refreshed != null && now.getTime() - refreshed.getTime() <= 2L * 86400000L;
			if (seenRecently || refreshedRecently) score += 5;
		}
		// quality
		if (pLastProfiled != null && now.getTime() - pLastProfiled.getTime() <= 7L * 86400000L) score += 10;
		if (pDrifted == 0) score += 15;
		if ("ACTIVE".equals(pAsset.getString(CatalogPaths.Asset.STATUS))) score += 5;
		// governance
		if (TrustScoreFunction.filled(pAsset.getString(CatalogPaths.Asset.DOMAIN))) score += 5;
		if (TrustScoreFunction.filled(pAsset.getString(CatalogPaths.Asset.STEWARD))) score += 5;
		if (pAsset.getString(CatalogPaths.Asset.SENSITIVITY) != null || pClassified > 0) score += 5;
		return Math.min(100, score);
	}

	static boolean filled(final String pValue)
	{
		return pValue != null && !pValue.trim().isEmpty();
	}

	static long periodMs(final String pFrequency)
	{
		if (pFrequency == null) return 0;
		switch (pFrequency)
		{
			case "REALTIME": return 3600000L;
			case "HOURLY": return 3600000L;
			case "DAILY": return 86400000L;
			case "WEEKLY": return 7L * 86400000L;
			case "MONTHLY": return 31L * 86400000L;
			default: return 0;
		}
	}
}
