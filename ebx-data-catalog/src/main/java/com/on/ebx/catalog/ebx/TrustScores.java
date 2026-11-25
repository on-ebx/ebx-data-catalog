package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.schema.Path;

/**
 * Trust scores of many assets or products at once, for lists. Reading {@code Asset.trustScore} on each
 * row runs one column request per read (an osd:function is not cached); here the columns of all the
 * assets are read in a few batched requests and each score is computed once.
 */
public final class TrustScores
{
	/** Asset keys per XPath request: {@code (./asset='1' or ./asset='2' ...)}. */
	static final int BATCH = 40;

	private TrustScores()
	{
	}

	/** The trust score field of a catalog table, or null when the table has none. */
	public static Path scorePath(final Path pTable)
	{
		if (CatalogPaths.ASSET.equals(pTable)) return CatalogPaths.Asset.TRUST_SCORE;
		if (CatalogPaths.DATA_PRODUCT.equals(pTable)) return CatalogPaths.DataProduct.TRUST_SCORE;
		return null;
	}

	/** Primary key → trust score of rows of the Asset or DataProduct table; empty for any other table. */
	public static Map<String, Integer> forRows(final Adaptation pDataset, final Path pTable, final Collection<Adaptation> pRows)
	{
		if (CatalogPaths.ASSET.equals(pTable)) return TrustScores.assets(pDataset, pRows);
		if (CatalogPaths.DATA_PRODUCT.equals(pTable)) return TrustScores.products(pDataset, pRows);
		return Collections.emptyMap();
	}

	/** Asset id → trust score. */
	public static Map<String, Integer> assets(final Adaptation pDataset, final Collection<Adaptation> pAssets)
	{
		final Map<String, Adaptation> byId = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation a : pAssets) byId.put(a.getOccurrencePrimaryKey().format(), a);
		final Map<String, List<Adaptation>> columns = new HashMap<String, List<Adaptation>>();
		final List<String> ids = new ArrayList<String>(byId.keySet());
		for (int i = 0; i < ids.size(); i += TrustScores.BATCH)
		{
			final StringBuilder filter = new StringBuilder();
			for (final String id : ids.subList(i, Math.min(ids.size(), i + TrustScores.BATCH)))
			{
				if (filter.length() > 0) filter.append(" or ");
				filter.append("./asset='").append(id.replace("'", "''")).append('\'');
			}
			final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
			request.setXPathFilter(filter.toString());
			for (final Adaptation c : Tagging.rows(request))
			{
				final String asset = c.getString(CatalogPaths.Column.ASSET);
				if (!columns.containsKey(asset)) columns.put(asset, new ArrayList<Adaptation>());
				columns.get(asset).add(c);
			}
		}
		final Map<String, Integer> out = new HashMap<String, Integer>();
		for (final Map.Entry<String, Adaptation> e : byId.entrySet())
		{
			out.put(e.getKey(), Integer.valueOf(TrustScoreFunction.score(e.getValue(), columns.get(e.getKey()))));
		}
		return out;
	}

	/** Product code → trust score, the member assets of all the products scored together. */
	public static Map<String, Integer> products(final Adaptation pDataset, final Collection<Adaptation> pProducts)
	{
		final Set<String> memberIds = new LinkedHashSet<String>();
		for (final Adaptation p : pProducts)
		{
			final Object members = p.get(CatalogPaths.DataProduct.ASSETS);
			if (members instanceof List) for (final Object id : (List<?>) members) memberIds.add(String.valueOf(id));
		}
		final AdaptationTable assetTable = pDataset.getTable(CatalogPaths.ASSET);
		final List<Adaptation> members = new ArrayList<Adaptation>();
		for (final String id : memberIds)
		{
			final Adaptation asset = assetTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
			if (asset != null) members.add(asset);
		}
		final Map<String, Integer> assetScores = TrustScores.assets(pDataset, members);
		final Set<String> productIds = new LinkedHashSet<String>();
		for (final Adaptation p : pProducts) productIds.add(p.getOccurrencePrimaryKey().format());
		final Map<String, Boolean> latePorts = OutputPorts.lateByProduct(pDataset, productIds);
		final Map<String, Integer> out = new HashMap<String, Integer>();
		for (final Adaptation p : pProducts)
		{
			out.put(p.getOccurrencePrimaryKey().format(), Integer.valueOf(ProductTrustScoreFunction.score(p, assetScores, latePorts)));
		}
		return out;
	}
}
