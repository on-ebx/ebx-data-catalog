package com.on.ebx.catalog.ebx;

import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.ValueFunction;
import com.orchestranetworks.schema.ValueFunctionContext;

/**
 * {@code DataProduct.trustScore}: the average trust score of the member assets (0 without assets),
 * minus 10 when the product has no description, minus 10 when it has no owner and minus 10 when it has
 * an active, non-native output port that is late or never run; bounded to 0-100.
 */
public final class ProductTrustScoreFunction implements ValueFunction
{
	@Override
	public void setup(final ValueFunctionContext pContext)
	{
		// no dependency declaration available on ValueFunctionContext
	}

	@Override
	public Object getValue(final Adaptation pProduct)
	{
		// audit D2-03: the stored figure; the computation happens where the data changes (TrustScoreStore)
		return TrustScoreStore.stored(pProduct);
	}

	/** The score with member scores already computed (asset id → score); a member missing from the map, or a null map, counts with its stored score. */
	public static int score(final Adaptation pProduct, final Map<String, Integer> pAssetScores)
	{
		return ProductTrustScoreFunction.score(pProduct, pAssetScores, null);
	}

	/**
	 * Same, with the late-port lookup of a batch already computed (product id → docked?, see
	 * {@link OutputPorts#lateByProduct}); a product missing from the map is checked on the spot.
	 */
	public static int score(final Adaptation pProduct, final Map<String, Integer> pAssetScores, final Map<String, Boolean> pLatePorts)
	{
		final Object assets = pProduct.get(CatalogPaths.DataProduct.ASSETS);
		int sum = 0, n = 0;
		if (assets instanceof List) for (final Object id : (List<?>) assets)
		{
			final Integer known = pAssetScores == null ? null : pAssetScores.get(String.valueOf(id));
			if (known != null)
			{
				sum += known.intValue();
				n++;
				continue;
			}
			final Adaptation asset = pProduct.getContainer().getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(String.valueOf(id)));
			// audit D2-03: a member absent from the batch is read from its stored score, never from its columns; one with
			// none yet is left out of the average until the refresh pass scores it
			final Integer stored = asset == null ? null : TrustScoreStore.stored(asset);
			if (stored != null)
			{
				sum += stored.intValue();
				n++;
			}
		}
		int score = n == 0 ? 0 : sum / n;
		if (!TrustScoreFunction.filled(pProduct.getString(CatalogPaths.DataProduct.DESCRIPTION))) score -= 10;
		if (!TrustScoreFunction.filled(pProduct.getString(CatalogPaths.DataProduct.OWNER))) score -= 10;
		if (ProductTrustScoreFunction.latePort(pProduct, pLatePorts)) score -= 10;
		return Math.max(0, Math.min(100, score));
	}

	/** Lot 25: docks the score of a product with an ACTIVE, non-NATIVE port that is LATE or NEVER_RUN. */
	private static boolean latePort(final Adaptation pProduct, final Map<String, Boolean> pLatePorts)
	{
		if (pLatePorts != null)
		{
			final Boolean known = pLatePorts.get(pProduct.getOccurrencePrimaryKey().format());
			if (known != null)
			{
				return known.booleanValue();
			}
		}
		return OutputPorts.hasLatePort(pProduct);
	}
}
