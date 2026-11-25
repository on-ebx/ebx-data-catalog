package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.Session;

/**
 * What the explorers need to know about EVERY asset and product of a dataset to filter, count and sort them on the server
 * (audit D-05 at 100,000 assets and more): one compact fact per asset (its facet values, its figures drawn from its columns,
 * its trust score) and one per product (its members), each built by ONE streaming read of the tables involved under the
 * reader's session and kept in {@link IndexCache} until one of those tables changes. Never a lookup per row.
 */
final class CatalogFacts
{
	private CatalogFacts()
	{
	}

	/** What the asset cards and facets show, for one asset. */
	static final class AssetFact
	{
		String key;
		String source;
		String kind;
		String domain;
		String sensitivity;
		String status;
		String schema;
		String qualifiedName;
		String businessName;
		/** The display name, lower case (the page's sort on names). */
		String name;
		int columns;
		int drifted;
		int profiled;
		int trust;
		long rows;
		long popularity;
		long recent;
		/** The health flags of the asset explorer, space-separated (drift, unclassified, undocumented, notProfiled, lowTrust, noDomain). */
		String flags;
	}

	/** The figures of the columns of one asset, summed in one pass over the Column table. */
	static final class ColumnSum
	{
		int columns;
		int described;
		int drifted;
		int classified;
		int profiled;
		boolean tagged;
		Date lastProfiled;
	}

	/** Every asset the reader may read, by primary key, in primary-key order. */
	static final class Assets
	{
		final Map<String, AssetFact> byKey;
		final long buildMillis;

		Assets(final Map<String, AssetFact> pByKey, final long pBuildMillis)
		{
			this.byKey = Collections.unmodifiableMap(pByKey);
			this.buildMillis = pBuildMillis;
		}

		/** Asset key → trust score, for the product trust scores. */
		Map<String, Integer> trust()
		{
			final Map<String, Integer> out = new HashMap<String, Integer>();
			for (final AssetFact f : this.byKey.values())
				out.put(f.key, Integer.valueOf(f.trust));
			return out;
		}
	}

	/** One product: its key, the token of its key (a facet value), its name, its status and its members. */
	static final class ProductFact
	{
		String key;
		String token;
		String name;
		String status;
		List<String> members = new ArrayList<String>();
	}

	/** Every product the reader may read, and for each asset the space-separated tokens of the products it belongs to. */
	static final class Products
	{
		final Map<String, ProductFact> byKey;
		final Map<String, String> tokensByAsset;

		Products(final Map<String, ProductFact> pByKey, final Map<String, String> pTokensByAsset)
		{
			this.byKey = Collections.unmodifiableMap(pByKey);
			this.tokensByAsset = Collections.unmodifiableMap(pTokensByAsset);
		}
	}

	/** The facts of every asset of the dataset the reader may read; rebuilt when Asset or Column changes. */
	static Assets assets(final Adaptation pDataset, final Session pSession)
	{
		return IndexCache.get(IndexCache.key("assets", pDataset, pSession, CatalogPaths.ASSET, CatalogPaths.COLUMN), IndexCache.token(pDataset, CatalogPaths.ASSET, CatalogPaths.COLUMN), new IndexCache.Builder<Assets>()
		{
			@Override
			public Assets build()
			{
				return CatalogFacts.buildAssets(pDataset, pSession);
			}
		});
	}

	/** The members of every product of the dataset the reader may read; rebuilt when DataProduct changes. */
	static Products products(final Adaptation pDataset, final Session pSession)
	{
		return IndexCache.get(IndexCache.key("products", pDataset, pSession, CatalogPaths.DATA_PRODUCT), IndexCache.token(pDataset, CatalogPaths.DATA_PRODUCT), new IndexCache.Builder<Products>()
		{
			@Override
			public Products build()
			{
				return CatalogFacts.buildProducts(pDataset, pSession);
			}
		});
	}

	/** Streams a table under the reader's session (audit D-09) in primary-key order, never keeping its records. */
	static void each(final AdaptationTable pTable, final Session pSession, final RowAction pAction)
	{
		CatalogFacts.each(pTable, pSession, null, pAction);
	}

	/** Same, for the rows of an XPath filter (null: every row). */
	static void each(final AdaptationTable pTable, final Session pSession, final String pFilter, final RowAction pAction)
	{
		final Request request = pTable.createRequest();
		request.setSession(pSession);
		request.setOrderByPrimaryKey();
		if (pFilter != null) request.setXPathFilter(pFilter);
		final RequestResult result;
		try
		{
			result = request.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return; // the filter reads a field hidden from the reader: no row counts (rule of 2026-10-14, fail closed)
		}
		try
		{
			for (Adaptation r = result.nextAdaptation(); r != null; r = result.nextAdaptation())
				pAction.accept(r);
		}
		finally
		{
			result.close();
		}
	}

	interface RowAction
	{
		void accept(Adaptation pRow);
	}

	static Assets buildAssets(final Adaptation pDataset, final Session pSession)
	{
		final long start = System.currentTimeMillis();
		final Map<String, ColumnSum> sums = new HashMap<String, ColumnSum>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.COLUMN), pSession, new RowAction()
		{
			@Override
			public void accept(final Adaptation c)
			{
				final String asset = FormHtml.str(c, Column.ASSET);
				if (asset == null) return;
				ColumnSum s = sums.get(asset);
				if (s == null) sums.put(asset, s = new ColumnSum());
				CatalogFacts.add(s, c);
			}
		});
		final Map<String, AssetFact> facts = new LinkedHashMap<String, AssetFact>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.ASSET), pSession, new RowAction()
		{
			@Override
			public void accept(final Adaptation a)
			{
				final AssetFact f = CatalogFacts.fact(a, sums.get(a.getOccurrencePrimaryKey().format()));
				facts.put(f.key, f);
			}
		});
		return new Assets(facts, System.currentTimeMillis() - start);
	}

	/** Adds one column to the sums of its asset (the same tests as {@link com.on.ebx.catalog.ebx.TrustScoreFunction} and the asset card). */
	static void add(final ColumnSum pSum, final Adaptation c)
	{
		pSum.columns++;
		if (CatalogFacts.filled(FormHtml.str(c, Column.DESCRIPTION)) || CatalogFacts.filled(FormHtml.str(c, Column.BUSINESS_NAME))) pSum.described++;
		if (Boolean.TRUE.equals(FormHtml.value(c, Column.DRIFT_FLAG))) pSum.drifted++;
		final Object tags = FormHtml.value(c, Column.TAGS);
		final boolean tagged = tags instanceof List && !((List<?>) tags).isEmpty();
		if (tagged) pSum.tagged = true;
		if (FormHtml.str(c, Column.SENSITIVITY) != null || tagged) pSum.classified++;
		final Object profiledAt = FormHtml.value(c, Column.LAST_PROFILED_AT);
		if (profiledAt instanceof Date && (pSum.lastProfiled == null || ((Date) profiledAt).after(pSum.lastProfiled))) pSum.lastProfiled = (Date) profiledAt;
		// UX-004: figures without a recorded date still count as a profile
		if (com.on.ebx.catalog.ebx.ProfileDates.hasFigures(profiledAt, FormHtml.value(c, Column.LAST_NULL_RATE), FormHtml.value(c, Column.LAST_DISTINCT_COUNT))) pSum.profiled++;
	}

	/** The fact of one asset from its record and the sums of its columns (null: none). */
	static AssetFact fact(final Adaptation a, final ColumnSum pSum)
	{
		final ColumnSum s = pSum == null ? new ColumnSum() : pSum;
		final AssetFact f = new AssetFact();
		f.key = a.getOccurrencePrimaryKey().format();
		f.source = FormHtml.text(a, Asset.SOURCE);
		f.kind = FormHtml.fallback(FormHtml.text(a, Asset.KIND), "OTHER");
		f.domain = FormHtml.text(a, Asset.DOMAIN);
		f.sensitivity = FormHtml.text(a, Asset.SENSITIVITY);
		f.status = FormHtml.fallback(FormHtml.text(a, Asset.STATUS), "ACTIVE");
		f.schema = FormHtml.text(a, Asset.SCHEMA_NAME);
		f.qualifiedName = FormHtml.text(a, Asset.QUALIFIED_NAME);
		f.businessName = FormHtml.text(a, Asset.BUSINESS_NAME);
		f.name = FormHtml.fallback(f.businessName, f.qualifiedName).toLowerCase(java.util.Locale.ENGLISH);
		f.columns = s.columns;
		f.drifted = s.drifted;
		f.profiled = s.profiled;
		// audit D2-03: the stored score (what every other reader answers); computed from the sums only for a row not scored yet
		final Integer stored = com.on.ebx.catalog.ebx.TrustScoreStore.stored(a);
		f.trust = stored != null ? stored.intValue() : com.on.ebx.catalog.ebx.TrustScoreFunction.score(a, s.columns, s.described, s.drifted, s.classified, s.lastProfiled);
		f.rows = CatalogFacts.number(FormHtml.value(a, Asset.ROW_COUNT));
		f.popularity = CatalogFacts.number(FormHtml.value(a, Asset.QUERY_COUNT_30D));
		final Object seen = FormHtml.value(a, Asset.LAST_SEEN);
		f.recent = seen instanceof Date ? ((Date) seen).getTime() / 1000 : 0;
		final Object own = FormHtml.value(a, Asset.TAGS);
		final boolean tagged = s.tagged || own instanceof List && !((List<?>) own).isEmpty();
		final StringBuilder flags = new StringBuilder();
		if (s.drifted > 0) flags.append(" drift");
		if (!tagged && f.sensitivity.isEmpty()) flags.append(" unclassified");
		if (FormHtml.text(a, Asset.DESCRIPTION).trim().isEmpty() || FormHtml.text(a, Asset.OWNER).trim().isEmpty()) flags.append(" undocumented");
		if (s.profiled == 0) flags.append(" notProfiled");
		if (f.trust < 50) flags.append(" lowTrust");
		if (f.domain.isEmpty()) flags.append(" noDomain");
		// rule of 2026-10-14: a flag or a figure that reads a field hidden from the reader is dropped, not computed from an empty value
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		f.flags = access == null ? flags.toString().trim() : ExplorerRights.strip(flags.toString().trim(), ExplorerRights.hidden(access, a.getContainer(), ExplorerRights.ASSET_FLAGS, a));
		if (access != null && access.hidden(a, Asset.TRUST_SCORE)) f.trust = 0;
		return f;
	}

	static Products buildProducts(final Adaptation pDataset, final Session pSession)
	{
		final Map<String, ProductFact> products = new LinkedHashMap<String, ProductFact>();
		final Map<String, String> tokens = new HashMap<String, String>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.DATA_PRODUCT), pSession, new RowAction()
		{
			@Override
			public void accept(final Adaptation p)
			{
				final ProductFact f = new ProductFact();
				f.key = p.getOccurrencePrimaryKey().format();
				f.token = CatalogExplorerUserService.token(f.key);
				f.name = FormHtml.fallback(FormHtml.text(p, CatalogPaths.DataProduct.NAME), f.token);
				f.status = FormHtml.fallback(FormHtml.text(p, CatalogPaths.DataProduct.STATUS), "DRAFT");
				final Object members = FormHtml.value(p, CatalogPaths.DataProduct.ASSETS);
				if (members instanceof List) for (final Object id : (List<?>) members)
				{
					final String key = String.valueOf(id);
					f.members.add(key);
					final String known = tokens.get(key);
					if (known == null) tokens.put(key, f.token);
					else if (!(" " + known + " ").contains(" " + f.token + " ")) tokens.put(key, known + " " + f.token);
				}
				products.put(f.key, f);
			}
		});
		return new Products(products, tokens);
	}

	static boolean filled(final String pValue)
	{
		return pValue != null && !pValue.trim().isEmpty();
	}

	static long number(final Object pValue)
	{
		return pValue instanceof Number ? ((Number) pValue).longValue() : 0;
	}
}
