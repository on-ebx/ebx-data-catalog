package com.on.ebx.catalog.ebx;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;

/**
 * Lookups of one {@link OpenLineageImporter#importEvents} call by business key (audit D-07). Only the primary key is
 * indexed on 6.3, so the importer used to scan a table for each source, job, run, asset (three spellings), column (three
 * spellings) and edge of each event. Here each <i>scope</i> is read once, on first use, into
 * {@link OpenLineageIndex.Rows}, and every later lookup of the call is a map access followed by a lookup by primary key,
 * which returns the row as EBX holds it at that moment (including what the current transaction wrote).
 * <ul>
 * <li>sources: the whole table (a few hundred rows at most), by lineage namespace;</li>
 * <li>jobs: the jobs of one namespace; runs: the runs of one job; columns: the columns of one asset;</li>
 * <li>assets: those of one source when the dataset's namespace names a source, the whole table (by qualified name) when
 * it does not.</li>
 * </ul>
 * Since the natural keys (audit D-07) an asset of a known source, a column and an edge are first looked up by primary
 * key ({@code source:name}, {@code assetKey.name}, {@code from>to}), each spelling in turn: no scope is read at all when
 * the catalog already has the row under the key a scan gives it, which is the case of every scanned table. The asset and
 * column scopes stay for what the key cannot answer: a dataset whose namespace names no source, and a row whose key
 * the scan of its source builds otherwise (a SharePoint list keys its columns by their definition id). Edges have no
 * scope any more: their key is the whole identity.
 * A scope that belongs to a row created by this very call (a new job has no runs, a new asset has no columns and no
 * incoming edges) is not read: it starts empty.
 * <p>
 * What the index cannot see: a row another session creates between a scope's read and the lookup. The window is the
 * duration of the call (the old predicates had one of a few milliseconds); the effect is the one two concurrent imports
 * always had, a duplicate row for the same key. Whenever an event fails, or in a dry run, everything is dropped: the
 * transaction that created the indexed rows was rolled back.
 */
final class OpenLineageLookups
{
	private final Adaptation dataset;

	private final OpenLineageIndex.Rows sources = new OpenLineageIndex.Rows();
	private boolean sourcesLoaded;
	private final Map<String, OpenLineageIndex.Rows> jobsByNamespace = new HashMap<String, OpenLineageIndex.Rows>();
	private final Map<String, OpenLineageIndex.Rows> runsByJob = new HashMap<String, OpenLineageIndex.Rows>();
	private final OpenLineageIndex.Rows assets = new OpenLineageIndex.Rows();
	private boolean assetsWhole;
	private final Set<String> assetSourcesLoaded = new HashSet<String>();
	private final Map<String, OpenLineageIndex.Rows> columnsByAsset = new HashMap<String, OpenLineageIndex.Rows>();

	OpenLineageLookups(final Adaptation pDataset)
	{
		this.dataset = pDataset;
	}

	/** Forgets everything read or noted: the next lookup reads again. */
	void reset()
	{
		this.sources.clear();
		this.sourcesLoaded = false;
		this.jobsByNamespace.clear();
		this.runsByJob.clear();
		this.assets.clear();
		this.assetsWhole = false;
		this.assetSourcesLoaded.clear();
		this.columnsByAsset.clear();
	}

	// ------------------------------------------------------------------ reading

	private static String pk(final Adaptation pRow)
	{
		return pRow.getOccurrencePrimaryKey().format();
	}

	private Adaptation row(final Path pTable, final String pPk)
	{
		return this.dataset.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pPk));
	}

	/** First row of the scope that has this exact key (and group) and still exists. */
	private Adaptation exact(final Path pTable, final OpenLineageIndex.Rows pRows, final String pKey, final String pGroup)
	{
		for (String pk = pRows.first(pKey, pGroup); pk != null; pk = pRows.first(pKey, pGroup))
		{
			final Adaptation row = this.row(pTable, pk);
			if (row != null)
			{
				return row;
			}
			pRows.remove(pKey, pk);
		}
		return null;
	}

	private static void read(final AdaptationTable pTable, final String pFilter, final OpenLineageIndex.Rows pRows, final Path pKey, final Path pGroup)
	{
		final Request request = pTable.createRequest();
		if (pFilter != null)
		{
			request.setXPathFilter(pFilter);
		}
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation row = result.nextAdaptation(); row != null; row = result.nextAdaptation())
			{
				final String key = row.getString(pKey);
				if (key != null)
				{
					pRows.add(key, pGroup == null ? null : row.getString(pGroup), OpenLineageLookups.pk(row));
				}
			}
		}
		finally
		{
			result.close();
		}
	}

	private static String q(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	// ------------------------------------------------------------------ sources, jobs, runs

	/** The source whose lineage namespace is this one, or null. */
	Adaptation source(final String pNamespace)
	{
		if (!this.sourcesLoaded)
		{
			OpenLineageLookups.read(this.dataset.getTable(CatalogPaths.SOURCE), null, this.sources, CatalogPaths.Source.LINEAGE_NAMESPACE, null);
			this.sourcesLoaded = true;
		}
		return this.exact(CatalogPaths.SOURCE, this.sources, pNamespace, null);
	}

	void sourceCreated(final Adaptation pSource, final String pNamespace)
	{
		if (this.sourcesLoaded && pNamespace != null && !pNamespace.isEmpty())
		{
			this.sources.add(pNamespace, null, OpenLineageLookups.pk(pSource));
		}
	}

	Adaptation job(final String pNamespace, final String pName)
	{
		OpenLineageIndex.Rows rows = this.jobsByNamespace.get(pNamespace);
		if (rows == null)
		{
			rows = new OpenLineageIndex.Rows();
			OpenLineageLookups.read(this.dataset.getTable(CatalogPaths.JOB), "./namespace=" + OpenLineageLookups.q(pNamespace), rows, CatalogPaths.Job.NAME, null);
			this.jobsByNamespace.put(pNamespace, rows);
		}
		return this.exact(CatalogPaths.JOB, rows, pName, null);
	}

	void jobCreated(final Adaptation pJob, final String pNamespace, final String pName)
	{
		final OpenLineageIndex.Rows rows = this.jobsByNamespace.get(pNamespace);
		if (rows != null)
		{
			rows.add(pName, null, OpenLineageLookups.pk(pJob));
		}
		// a job that did not exist has no run
		this.runsByJob.put(OpenLineageLookups.pk(pJob), new OpenLineageIndex.Rows());
	}

	Adaptation run(final Adaptation pJob, final String pExternalRunId)
	{
		final String job = OpenLineageLookups.pk(pJob);
		OpenLineageIndex.Rows rows = this.runsByJob.get(job);
		if (rows == null)
		{
			rows = new OpenLineageIndex.Rows();
			OpenLineageLookups.read(this.dataset.getTable(CatalogPaths.RUN), "./job=" + OpenLineageLookups.q(job), rows, CatalogPaths.Run.EXTERNAL_RUN_ID, null);
			this.runsByJob.put(job, rows);
		}
		return this.exact(CatalogPaths.RUN, rows, pExternalRunId, null);
	}

	void runCreated(final Adaptation pRun, final Adaptation pJob, final String pExternalRunId)
	{
		final OpenLineageIndex.Rows rows = this.runsByJob.get(OpenLineageLookups.pk(pJob));
		if (rows != null)
		{
			rows.add(pExternalRunId, null, OpenLineageLookups.pk(pRun));
		}
	}

	// ------------------------------------------------------------------ assets, columns

	/**
	 * The asset with this qualified name, tried as written, upper-cased, lower-cased; of this source when
	 * {@code pSourceId} is not null, of any source otherwise.
	 */
	Adaptation asset(final String pName, final String pSourceId)
	{
		if (pSourceId != null)
		{
			for (final String candidate : OpenLineageIndex.caseVariants(pName))
			{
				final Adaptation byKey = CatalogRecords.asset(this.dataset, CatalogKeys.assetKey(pSourceId, candidate));
				if (byKey != null)
				{
					return byKey;
				}
			}
		}
		if (!this.assetsWhole)
		{
			final AdaptationTable table = this.dataset.getTable(CatalogPaths.ASSET);
			if (pSourceId == null)
			{
				// every source: read again from the start, in table order
				this.assets.clear();
				this.assetSourcesLoaded.clear();
				OpenLineageLookups.read(table, null, this.assets, CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.SOURCE);
				this.assetsWhole = true;
			}
			else if (!this.assetSourcesLoaded.contains(pSourceId))
			{
				OpenLineageLookups.read(table, "./source=" + OpenLineageLookups.q(pSourceId), this.assets, CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.SOURCE);
				this.assetSourcesLoaded.add(pSourceId);
			}
		}
		final Adaptation[] found = new Adaptation[1];
		OpenLineageIndex.find(this.assets, pName, pSourceId, new java.util.function.Predicate<String>()
		{
			@Override
			public boolean test(final String pPk)
			{
				found[0] = OpenLineageLookups.this.row(CatalogPaths.ASSET, pPk);
				return found[0] != null;
			}
		});
		return found[0];
	}

	void assetCreated(final Adaptation pAsset, final String pSourceId, final String pQualifiedName)
	{
		this.assets.add(pQualifiedName, pSourceId, OpenLineageLookups.pk(pAsset));
		// a new asset has no column yet
		this.columnsByAsset.put(OpenLineageLookups.pk(pAsset), new OpenLineageIndex.Rows());
	}

	/** The column of this asset with this name, tried as written, upper-cased, lower-cased. */
	Adaptation column(final String pAssetId, final String pName)
	{
		for (final String candidate : OpenLineageIndex.caseVariants(pName))
		{
			final Adaptation byKey = CatalogRecords.column(this.dataset, CatalogKeys.columnKey(pAssetId, candidate));
			if (byKey != null && pAssetId.equals(byKey.getString(CatalogPaths.Column.ASSET)))
			{
				return byKey;
			}
		}
		OpenLineageIndex.Rows rows = this.columnsByAsset.get(pAssetId);
		if (rows == null)
		{
			rows = new OpenLineageIndex.Rows();
			OpenLineageLookups.read(this.dataset.getTable(CatalogPaths.COLUMN), "./asset=" + OpenLineageLookups.q(pAssetId), rows, CatalogPaths.Column.NAME, null);
			this.columnsByAsset.put(pAssetId, rows);
		}
		final Adaptation[] found = new Adaptation[1];
		OpenLineageIndex.find(rows, pName, null, new java.util.function.Predicate<String>()
		{
			@Override
			public boolean test(final String pPk)
			{
				found[0] = OpenLineageLookups.this.row(CatalogPaths.COLUMN, pPk);
				return found[0] != null;
			}
		});
		return found[0];
	}

	void columnCreated(final Adaptation pColumn, final String pAssetId, final String pName)
	{
		final OpenLineageIndex.Rows rows = this.columnsByAsset.get(pAssetId);
		if (rows != null)
		{
			rows.add(pName, null, OpenLineageLookups.pk(pColumn));
		}
	}

	// ------------------------------------------------------------------ edges

	/** The edge of this key ({@link CatalogKeys#edgeKey}), or null: the key is the whole identity of an edge. */
	Adaptation edge(final String pEdgeKey)
	{
		return CatalogRecords.edge(this.dataset, pEdgeKey);
	}
}
