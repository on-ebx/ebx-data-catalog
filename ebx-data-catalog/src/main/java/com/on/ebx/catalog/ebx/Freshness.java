package com.on.ebx.catalog.ebx;

import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * When the data of an asset was last refreshed at its source ({@code Asset.lastRefreshedAt}) and, from
 * it, the data products that contain the asset ({@code DataProduct.lastRefreshedAt}). Nobody has to type
 * these dates: a successful run writes them.
 * <ul>
 * <li>An OpenLineage {@code COMPLETE} event refreshes the outputs it names ({@link OpenLineageImporter}).</li>
 * <li>A job whose last run turns {@code COMPLETE} refreshes its {@code asset} — the semantic model or
 * dataflow a Power BI refresh reloads — and the targets of its active lineage edges ({@code JobTrigger}).</li>
 * </ul>
 * A scan does not refresh anything: seeing a table ({@code lastSeen}) says nothing about its data.
 * Dates only move forward, so a late or replayed event never makes an asset look older.
 */
public final class Freshness
{
	private Freshness()
	{
	}

	/** Sets the last refresh of an asset to {@code pWhen} when later than the current one; true when it moved. */
	public static boolean refreshed(final ProcedureContext pContext, final Adaptation pAsset, final Date pWhen) throws OperationException
	{
		if (pAsset == null || pWhen == null)
		{
			return false;
		}
		// read again: the row handed over may predate writes of the same procedure
		final Adaptation asset = pAsset.getContainerTable().lookupAdaptationByPrimaryKey(pAsset.getOccurrencePrimaryKey());
		if (asset == null)
		{
			return false;
		}
		final Date before = (Date) asset.get(CatalogPaths.Asset.LAST_REFRESHED_AT);
		if (before != null && !pWhen.after(before))
		{
			return false;
		}
		final ValueContextForUpdate update = pContext.getContext(asset.getAdaptationName());
		update.setValue(pWhen, CatalogPaths.Asset.LAST_REFRESHED_AT);
		pContext.doModifyContent(asset, update);
		Freshness.products(pContext, asset.getContainer(), asset.getOccurrencePrimaryKey().format(), pWhen);
		return true;
	}

	/** True when the asset's last refresh (read again) is {@code pWhen} or later. */
	public static boolean refreshedSince(final Adaptation pAsset, final Date pWhen)
	{
		if (pAsset == null || pWhen == null)
		{
			return false;
		}
		final Adaptation asset = pAsset.getContainerTable().lookupAdaptationByPrimaryKey(pAsset.getOccurrencePrimaryKey());
		final Date current = asset == null ? null : (Date) asset.get(CatalogPaths.Asset.LAST_REFRESHED_AT);
		return current != null && !current.before(pWhen);
	}

	/** A data product is as fresh as its most recently refreshed member asset. */
	static void products(final ProcedureContext pContext, final Adaptation pDataset, final String pAssetId, final Date pWhen) throws OperationException
	{
		for (final Adaptation product : Tagging.rows(pDataset.getTable(CatalogPaths.DATA_PRODUCT).createRequest()))
		{
			final Object assets = product.get(CatalogPaths.DataProduct.ASSETS);
			if (!(assets instanceof List) || !Freshness.contains((List<?>) assets, pAssetId))
			{
				continue;
			}
			final Date before = (Date) product.get(CatalogPaths.DataProduct.LAST_REFRESHED_AT);
			if (before != null && !pWhen.after(before))
			{
				continue;
			}
			final ValueContextForUpdate update = pContext.getContext(product.getAdaptationName());
			update.setValue(pWhen, CatalogPaths.DataProduct.LAST_REFRESHED_AT);
			pContext.doModifyContent(product, update);
		}
	}

	static boolean contains(final List<?> pIds, final String pId)
	{
		for (final Object id : pIds)
		{
			if (pId.equals(String.valueOf(id))) return true;
		}
		return false;
	}

	/**
	 * The assets the last run of a job reloaded, when that run is {@code COMPLETE}: the job's own
	 * {@code asset} and the targets of its active lineage edges, refreshed at {@code lastRunAt}.
	 * Returns how many dates moved.
	 */
	public static int jobCompleted(final ProcedureContext pContext, final Adaptation pJob) throws OperationException
	{
		if (!"COMPLETE".equals(pJob.getString(CatalogPaths.Job.LAST_RUN_STATUS)))
		{
			return 0;
		}
		final Date when = (Date) pJob.get(CatalogPaths.Job.LAST_RUN_AT);
		if (when == null)
		{
			return 0;
		}
		final Adaptation dataset = pJob.getContainer();
		final Set<String> ids = new LinkedHashSet<String>();
		final String own = pJob.getString(CatalogPaths.Job.ASSET);
		if (own != null && !own.isEmpty())
		{
			ids.add(own);
		}
		final Request edges = dataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		edges.setXPathFilter("./job='" + pJob.getOccurrencePrimaryKey().format().replace("'", "''") + "' and ./active=true");
		for (final Adaptation edge : Tagging.rows(edges))
		{
			final String target = edge.getString(CatalogPaths.LineageEdge.TO_ASSET);
			if (target != null && !target.isEmpty())
			{
				ids.add(target);
			}
		}
		final AdaptationTable assets = dataset.getTable(CatalogPaths.ASSET);
		int moved = 0;
		for (final String id : ids)
		{
			if (Freshness.refreshed(pContext, assets.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id)), when))
			{
				moved++;
			}
		}
		return moved;
	}
}
