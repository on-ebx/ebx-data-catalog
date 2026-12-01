package com.on.ebx.catalog.ebx;

import java.lang.ref.SoftReference;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.LineageEdge;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-11-26: lineage the catalog suggests where no scanner, OpenLineage event or dbt manifest reported it (inferred
 * lineage). A column of another asset that carries the same glossary term, or has the same name and a compatible data
 * type, is a candidate. Suggestions are inactive edges (origin INFERRED, review SUGGESTED) with a confidence and the reason; a
 * steward confirms (the edge becomes active lineage) or rejects (it is never suggested again).
 *
 * <p>Direction: the direction of lineage already known between the two assets, else from the EBX master (the golden record is
 * published to the others), else from the asset seen first.</p>
 *
 * <p>Cost (2026-12-01). A pass on one asset used to read the whole Column table and keep every column in two maps. Now the
 * columns that carry one of the asset's glossary terms are read by a filter on those terms, and the names are matched in a small
 * index of the Column table ({@link NameIndex}: key, asset, name and type of the columns whose name can be matched), built by one
 * read of that table and kept while the table does not change (ten minutes at most), so that a pass asked for several assets
 * reads the table once instead of once per asset. A name is compared after normalisation (last segment, no accent, no separator),
 * which no request filter expresses: the first pass after a change of the Column table still reads every column once, and that
 * read grows with the number of columns of the catalog.</p>
 *
 * <p>The reason stored with a suggestion comes from the bundles ({@code lineage.inferred.*}), in the deployment's language.</p>
 */
public final class LineageInference
{
	private LineageInference()
	{
	}

	/** Most suggestions made for one asset in one pass. */
	public static final int MAX_PER_ASSET = 50;
	/** A name shared by more other assets than this is not evidence of a data flow (street, city, parent...). */
	public static final int MAX_NAME_ASSETS = 3;
	/** At most this many suggestions from one glossary term per column, the most likely first. */
	public static final int MAX_TERM_MATCHES = 5;
	/** How long the index of column names is reused while the Column table has not changed. */
	static final long NAMES_MAX_AGE_MS = 10L * 60L * 1000L;
	/** Glossary terms per request when the columns of the asset's terms are read. */
	private static final int TERMS_PER_REQUEST = 40;

	/** A name as compared: last path segment, accents and case dropped, separators removed ("Identification/LegalEntityIdentifier" → "legalentityidentifier"). */
	public static String normalize(final String pName)
	{
		if (pName == null)
		{
			return "";
		}
		String n = pName;
		final int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('.'));
		if (slash >= 0)
		{
			n = n.substring(slash + 1);
		}
		n = Normalizer.normalize(n, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]", "");
		return n;
	}

	/** Same family of data type (text, number, date, boolean); unknown types are compatible with anything. */
	public static boolean compatible(final String pType1, final String pType2)
	{
		final String a = LineageInference.family(pType1), b = LineageInference.family(pType2);
		return a == null || b == null || a.equals(b);
	}

	static String family(final String pType)
	{
		if (pType == null)
		{
			return null;
		}
		final String t = pType.toUpperCase(Locale.ENGLISH);
		if (t.contains("CHAR") || t.contains("STRING") || t.contains("TEXT"))
		{
			return "TEXT";
		}
		if (t.contains("INT") || t.contains("DEC") || t.contains("NUM") || t.contains("DOUBLE") || t.contains("FLOAT") || t.contains("LONG"))
		{
			return "NUMBER";
		}
		if (t.contains("DATE") || t.contains("TIME"))
		{
			return "DATE";
		}
		if (t.contains("BOOL"))
		{
			return "BOOLEAN";
		}
		return null;
	}

	/** Names too generic to suggest lineage on by themselves. */
	static final Set<String> GENERIC = new HashSet<String>(java.util.Arrays.asList("id", "name", "code", "type", "status", "description", "label", "value", "date",
		"createdat", "updatedat", "createdby", "updatedby", "active", "number", "key", "comment", "notes", "version",
		// 2026-11-26: parts of an address, a person or an amount are everywhere and say nothing about a flow on their own
		"street", "city", "zipcode", "zip", "postalcode", "postcode", "country", "state", "region", "address", "parent", "phone", "email", "firstname",
		"lastname", "title", "amount", "currency", "latitude", "longitude", "website", "url", "category", "source", "owner", "remarks"));

	/** Pure: whether a normalised name is one the matching by name uses (long enough, not generic). */
	static boolean matchable(final String pNormalized)
	{
		return pNormalized != null && pNormalized.length() >= 4 && !LineageInference.GENERIC.contains(pNormalized);
	}

	// ------------------------------------------------------------------ the columns as the matching needs them

	/** What the matching needs of a column of another asset, without the record. */
	static final class Named
	{
		final String key;
		final String asset;
		final String name;
		final String type;

		Named(final String pKey, final String pAsset, final String pName, final String pType)
		{
			this.key = pKey;
			this.asset = pAsset;
			this.name = pName;
			this.type = pType;
		}

		static Named of(final Adaptation pColumn)
		{
			return new Named(pColumn.getOccurrencePrimaryKey().format(), pColumn.getString(CatalogPaths.Column.ASSET), pColumn.getString(CatalogPaths.Column.NAME),
				pColumn.getString(CatalogPaths.Column.DATA_TYPE));
		}
	}

	/** The columns of the catalog whose name can be matched, by normalised name; see the class comment. */
	static final class NameIndex
	{
		final String dataset;
		final Date stamp;
		final long builtAt;
		final Map<String, List<Named>> byName = new HashMap<String, List<Named>>();
		private final Map<String, String> shared = new HashMap<String, String>();

		NameIndex(final String pDataset, final Date pStamp, final long pBuiltAt)
		{
			this.dataset = pDataset;
			this.stamp = pStamp;
			this.builtAt = pBuiltAt;
		}

		/** Adds a column when its name can be matched; asset keys and types are kept once (many columns share them). */
		void add(final String pKey, final String pAsset, final String pName, final String pType)
		{
			final String n = LineageInference.normalize(pName);
			if (pKey == null || pAsset == null || !LineageInference.matchable(n))
			{
				return;
			}
			List<Named> list = this.byName.get(n);
			if (list == null)
			{
				list = new ArrayList<Named>(2);
				this.byName.put(n, list);
			}
			list.add(new Named(pKey, this.once(pAsset), pName, this.once(pType)));
		}

		private String once(final String pValue)
		{
			if (pValue == null)
			{
				return null;
			}
			final String known = this.shared.get(pValue);
			if (known != null)
			{
				return known;
			}
			this.shared.put(pValue, pValue);
			return pValue;
		}

		/** The columns of OTHER assets with this normalised name. */
		List<Named> others(final String pNormalized, final String pAssetKey)
		{
			final List<Named> all = this.byName.get(pNormalized);
			if (all == null)
			{
				return Collections.emptyList();
			}
			final List<Named> out = new ArrayList<Named>(all.size());
			for (final Named n : all)
			{
				if (!n.asset.equals(pAssetKey))
				{
					out.add(n);
				}
			}
			return out;
		}

		/** Pure: whether this index still describes the table (same dataset, same last change, young enough). */
		boolean valid(final String pDataset, final Date pStamp, final long pNow)
		{
			return this.dataset.equals(pDataset) && Objects.equals(this.stamp, pStamp) && pNow - this.builtAt < LineageInference.NAMES_MAX_AGE_MS && pNow >= this.builtAt;
		}
	}

	private static volatile SoftReference<NameIndex> names;

	/** The index of column names: the one kept when the Column table has not changed since, else one read of the table. */
	static NameIndex names(final Adaptation pDataset)
	{
		final AdaptationTable table = pDataset.getTable(CatalogPaths.COLUMN);
		final String dataset = pDataset.getHome().getKey().format() + "/" + pDataset.getAdaptationName().getStringName();
		final Date stamp = table.getLastModificationDate();
		final long now = System.currentTimeMillis();
		final SoftReference<NameIndex> kept = LineageInference.names;
		final NameIndex known = kept == null ? null : kept.get();
		if (known != null && known.valid(dataset, stamp, now))
		{
			return known;
		}
		final NameIndex built = new NameIndex(dataset, stamp, now);
		final RequestResult all = table.createRequest().execute();
		try
		{
			for (Adaptation c; (c = all.nextAdaptation()) != null;)
			{
				built.add(c.getOccurrencePrimaryKey().format(), c.getString(CatalogPaths.Column.ASSET), c.getString(CatalogPaths.Column.NAME),
					c.getString(CatalogPaths.Column.DATA_TYPE));
			}
		}
		finally
		{
			all.close();
		}
		LineageInference.names = new SoftReference<NameIndex>(built);
		return built;
	}

	/** The columns of other assets that carry one of the terms, by term: read by a filter on the terms, a few terms per request. */
	private static Map<String, List<Named>> byTerm(final Adaptation pDataset, final Collection<String> pTerms, final String pAssetKey)
	{
		final Map<String, List<Named>> out = new HashMap<String, List<Named>>();
		final List<String> terms = new ArrayList<String>(pTerms);
		for (int from = 0; from < terms.size(); from += LineageInference.TERMS_PER_REQUEST)
		{
			final StringBuilder filter = new StringBuilder();
			for (final String term : terms.subList(from, Math.min(terms.size(), from + LineageInference.TERMS_PER_REQUEST)))
			{
				filter.append(filter.length() == 0 ? "" : " or ").append("./glossaryTerm=").append(LineageInference.quote(term));
			}
			for (final Adaptation c : LineageInference.columns(pDataset, filter.toString()))
			{
				if (pAssetKey.equals(c.getString(CatalogPaths.Column.ASSET)))
				{
					continue;
				}
				final String term = c.getString(CatalogPaths.Column.GLOSSARY_TERM);
				List<Named> list = out.get(term);
				if (list == null)
				{
					list = new ArrayList<Named>();
					out.put(term, list);
				}
				list.add(Named.of(c));
			}
		}
		return out;
	}

	// ------------------------------------------------------------------ the pass

	/** One candidate for a column of the asset: the other column, how sure, and why (bundle key and arguments). */
	private static final class Candidate
	{
		final Named other;
		int confidence;
		String whyKey;
		Object[] whyArguments;

		Candidate(final Named pOther, final int pConfidence, final String pWhyKey, final Object... pWhyArguments)
		{
			this.other = pOther;
			this.confidence = pConfidence;
			this.whyKey = pWhyKey;
			this.whyArguments = pWhyArguments;
		}
	}

	/** Suggests edges between the columns of {@code pAsset} and those of other assets. Returns the number of suggestions created. */
	public static int suggest(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final int[] made = new int[1];
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				made[0] = LineageInference.suggestPrivileged(pContext, pDataset, pAsset);
			}
		});
		return made[0];
	}

	static int suggestPrivileged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		final List<Adaptation> mine = LineageInference.columns(pDataset, "./asset=" + LineageInference.quote(assetKey));
		if (mine.isEmpty())
		{
			return 0;
		}
		// 2026-11-26: a new pass replaces the pending suggestions of the asset (confirmed and rejected ones stay)
		LineageInference.dropPending(pContext, pDataset, assetKey);
		// existing edges touching the asset, both ways: no duplicate, no re-suggestion of a rejected pair, known directions
		final Set<String> pairs = new HashSet<String>();
		final Map<String, Boolean> assetDirection = new HashMap<String, Boolean>(); // other asset → true when this asset feeds it
		final Request q = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		q.setXPathFilter("./fromAsset=" + LineageInference.quote(assetKey) + " or ./toAsset=" + LineageInference.quote(assetKey));
		final RequestResult edges = q.execute();
		try
		{
			for (Adaptation e; (e = edges.nextAdaptation()) != null;)
			{
				final String fc = e.getString(LineageEdge.FROM_COLUMN), tc = e.getString(LineageEdge.TO_COLUMN);
				if (fc != null && tc != null)
				{
					pairs.add(fc + ">" + tc);
					pairs.add(tc + ">" + fc);
				}
				if (!"REJECTED".equals(e.getString(LineageEdge.REVIEW_STATUS)) && !"INFERRED".equals(e.getString(LineageEdge.ORIGIN)))
				{
					final boolean out = assetKey.equals(e.getString(LineageEdge.FROM_ASSET));
					assetDirection.put(out ? e.getString(LineageEdge.TO_ASSET) : e.getString(LineageEdge.FROM_ASSET), Boolean.valueOf(out));
				}
			}
		}
		finally
		{
			edges.close();
		}
		final boolean thisIsMaster = LineageInference.isEbxMaster(pDataset, pAsset);
		final Date thisFirst = (Date) pAsset.get(CatalogPaths.Asset.FIRST_SEEN);
		// the candidates: the columns that carry one of the asset's terms (a filter), and the index of names (see the class comment)
		final Set<String> myTerms = new LinkedHashSet<String>();
		boolean anyName = false;
		for (final Adaptation c : mine)
		{
			final String term = c.getString(CatalogPaths.Column.GLOSSARY_TERM);
			if (term != null)
			{
				myTerms.add(term);
			}
			anyName |= LineageInference.matchable(LineageInference.normalize(c.getString(CatalogPaths.Column.NAME)));
		}
		final Map<String, List<Named>> byTerm = LineageInference.byTerm(pDataset, myTerms, assetKey);
		final NameIndex byName = anyName ? LineageInference.names(pDataset) : null;
		final AdaptationTable table = pDataset.getTable(CatalogPaths.LINEAGE_EDGE);
		final Map<String, Adaptation> assets = new HashMap<String, Adaptation>();
		final Map<String, String> termLabels = new HashMap<String, String>();
		int made = 0;
		for (final Adaptation c : mine)
		{
			final String mineId = c.getOccurrencePrimaryKey().format();
			final String term = c.getString(CatalogPaths.Column.GLOSSARY_TERM);
			final String n = LineageInference.normalize(c.getString(CatalogPaths.Column.NAME));
			final Map<String, Candidate> candidates = new LinkedHashMap<String, Candidate>(); // other column id → candidate
			if (term != null && byTerm.containsKey(term))
			{
				// columns of assets already exchanging data with this one first, then the rest, at most MAX_TERM_MATCHES
				final List<Named> sameTerm = new ArrayList<Named>(byTerm.get(term));
				Collections.sort(sameTerm, new Comparator<Named>()
				{
					@Override
					public int compare(final Named a, final Named b)
					{
						return Boolean.compare(!assetDirection.containsKey(a.asset), !assetDirection.containsKey(b.asset));
					}
				});
				final String label = LineageInference.termLabel(pDataset, term, termLabels);
				for (final Named o : sameTerm.subList(0, Math.min(sameTerm.size(), LineageInference.MAX_TERM_MATCHES)))
				{
					candidates.put(o.key, new Candidate(o, 80, "lineage.inferred.term", label));
				}
			}
			final List<Named> sameName = byName != null && LineageInference.matchable(n) ? byName.others(n, assetKey) : Collections.<Named> emptyList();
			final Set<String> nameAssets = LineageInference.assetsOf(sameName);
			if (!sameName.isEmpty() && LineageInference.distinctive(nameAssets, assetDirection.keySet()))
			{
				// a name many assets share counts only towards assets this one already exchanges data with
				final boolean shared = nameAssets.size() > LineageInference.MAX_NAME_ASSETS;
				for (final Named o : sameName)
				{
					if (shared && !assetDirection.containsKey(o.asset))
					{
						continue;
					}
					if (!LineageInference.compatible(c.getString(CatalogPaths.Column.DATA_TYPE), o.type))
					{
						continue;
					}
					final Candidate known = candidates.get(o.key);
					if (known != null)
					{
						known.confidence = 90;
						known.whyKey = "lineage.inferred.termAndName";
					}
					else
					{
						candidates.put(o.key, new Candidate(o, 60, "lineage.inferred.name", c.getString(CatalogPaths.Column.NAME), o.name));
					}
				}
			}
			for (final Candidate candidate : candidates.values())
			{
				if (made >= LineageInference.MAX_PER_ASSET)
				{
					return made;
				}
				final Named other = candidate.other;
				if (pairs.contains(mineId + ">" + other.key))
				{
					continue;
				}
				Adaptation oa = assets.get(other.asset);
				if (oa == null && !assets.containsKey(other.asset))
				{
					oa = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, other.asset);
					assets.put(other.asset, oa);
				}
				if (oa == null)
				{
					continue;
				}
				int confidence = candidate.confidence;
				final String direction;
				final boolean outward;
				if (assetDirection.containsKey(other.asset))
				{
					outward = assetDirection.get(other.asset).booleanValue();
					confidence = Math.min(95, confidence + 10);
					direction = "lineage.inferred.direction.known";
				}
				else if (thisIsMaster != LineageInference.isEbxMaster(pDataset, oa))
				{
					outward = thisIsMaster;
					direction = "lineage.inferred.direction.master";
				}
				else
				{
					final Date otherFirst = (Date) oa.get(CatalogPaths.Asset.FIRST_SEEN);
					outward = thisFirst != null && otherFirst != null ? !thisFirst.after(otherFirst) : true;
					direction = "lineage.inferred.direction.first";
				}
				final String fromAsset = outward ? assetKey : other.asset, toAsset = outward ? other.asset : assetKey;
				final String fromColumn = outward ? mineId : other.key, toColumn = outward ? other.key : mineId;
				final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
				row.setValue(fromAsset, LineageEdge.FROM_ASSET);
				row.setValue(fromColumn, LineageEdge.FROM_COLUMN);
				row.setValue(toAsset, LineageEdge.TO_ASSET);
				row.setValue(toColumn, LineageEdge.TO_COLUMN);
				// the key of an edge between two columns (CatalogKeys.edgeKey): the key of a column is its columnKey
				row.setValue(LineageInference.cut(fromColumn + ">" + toColumn, 1700), LineageEdge.EDGE_KEY);
				row.setValue("UNKNOWN", LineageEdge.TRANSFORMATION_TYPE);
				row.setValue("INFERRED", LineageEdge.ORIGIN);
				row.setValue(Integer.valueOf(confidence), LineageEdge.CONFIDENCE);
				row.setValue(Boolean.FALSE, LineageEdge.ACTIVE);
				row.setValue("SUGGESTED", LineageEdge.REVIEW_STATUS);
				// the reason is stored: the deployment's language, from the bundles (it was built from English literals)
				row.setValue(LineageInference.cut(CatalogLocales.text("lineage.inferred.reason", CatalogLocales.text(candidate.whyKey, candidate.whyArguments),
					CatalogLocales.text(direction)), 1000), LineageEdge.INFERRED_FROM);
				pContext.doCreateOccurrence(row, table);
				pairs.add(mineId + ">" + other.key);
				pairs.add(other.key + ">" + mineId);
				made++;
			}
		}
		return made;
	}

	/** The label of a glossary term in the deployment's language (its key when it has none), looked up once per term and pass. */
	private static String termLabel(final Adaptation pDataset, final String pTerm, final Map<String, String> pKnown)
	{
		String label = pKnown.get(pTerm);
		if (label == null)
		{
			final Adaptation term = CatalogRecords.byKey(pDataset, CatalogPaths.GLOSSARY_TERM, pTerm);
			try
			{
				label = term == null ? null : CatalogLocales.label(term, null);
			}
			catch (final RuntimeException noLabel)
			{
				label = null;
			}
			if (label == null || label.trim().isEmpty())
			{
				label = pTerm;
			}
			pKnown.put(pTerm, label);
		}
		return label;
	}

	/** Pure: the assets of a list of columns. */
	static Set<String> assetsOf(final Collection<Named> pColumns)
	{
		final Set<String> assets = new HashSet<String>();
		for (final Named c : pColumns)
		{
			assets.add(c.asset);
		}
		return assets;
	}

	/** Pure: a name is evidence when few other assets use it, or when one of them already exchanges data with this asset. */
	static boolean distinctive(final Set<String> pAssets, final Set<String> pLinkedAssets)
	{
		for (final String a : pAssets)
		{
			if (pLinkedAssets.contains(a))
			{
				return true;
			}
		}
		return pAssets.size() <= LineageInference.MAX_NAME_ASSETS;
	}

	/** Removes the asset's suggestions not yet reviewed. */
	static void dropPending(final ProcedureContext pContext, final Adaptation pDataset, final String pAssetKey) throws OperationException
	{
		final List<Adaptation> pending = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		q.setXPathFilter("./origin='INFERRED' and ./reviewStatus='SUGGESTED' and (./fromAsset=" + LineageInference.quote(pAssetKey) + " or ./toAsset=" + LineageInference.quote(pAssetKey) + ")");
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation e; (e = r.nextAdaptation()) != null;)
			{
				pending.add(e);
			}
		}
		finally
		{
			r.close();
		}
		for (final Adaptation e : pending)
		{
			pContext.doDelete(e.getAdaptationName(), false);
		}
	}

	/** A steward's answer on a suggested edge: CONFIRMED makes it active lineage, REJECTED keeps it inactive for good. */
	public static void review(final ProcedureContext pContext, final Adaptation pEdge, final boolean pConfirm) throws OperationException
	{
		// the steward's answer is written with the steward's own rights (CatalogTableRights: reviewStatus is a steward field)
		final ValueContextForUpdate u = pContext.getContext(pEdge.getAdaptationName());
		u.setValue(pConfirm ? "CONFIRMED" : "REJECTED", LineageEdge.REVIEW_STATUS);
		pContext.doModifyContent(pEdge, u);
		// what follows from it is the module's bookkeeping: the edge becomes active lineage, or stays out of it
		ModuleWrites.privileged(pContext, () -> {
			final ValueContextForUpdate a = pContext.getContext(pEdge.getAdaptationName());
			a.setValue(Boolean.valueOf(pConfirm), LineageEdge.ACTIVE);
			pContext.doModifyContent(pEdge, a);
		});
	}

	static boolean isEbxMaster(final Adaptation pDataset, final Adaptation pAsset)
	{
		final Adaptation source = CatalogRecords.byKey(pDataset, CatalogPaths.SOURCE, pAsset.getString(CatalogPaths.Asset.SOURCE));
		return source != null && "EBX".equals(source.getString(CatalogPaths.Source.PLATFORM));
	}

	private static List<Adaptation> columns(final Adaptation pDataset, final String pFilter)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		q.setXPathFilter(pFilter);
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation a; (a = r.nextAdaptation()) != null;)
			{
				out.add(a);
			}
		}
		finally
		{
			r.close();
		}
		return out;
	}

	/**
	 * Pure: a key as an XPath literal, its apostrophes doubled. 2026-12-01: the asset key went into the filters as it was, and a
	 * qualified name with an apostrophe ("Bob's export") broke the request.
	 */
	static String quote(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax - 1) + "…";
	}
}
