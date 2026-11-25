package com.on.ebx.catalog.ebx.workflow;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.TagReviews;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.workflow.ScriptTaskBean;
import com.orchestranetworks.workflow.ScriptTaskBeanContext;

/**
 * Workflow script task of the tag review ({@code CatalogTagReview}): counts the suggestions of the
 * asset still pending ({@code pending}, output) and ends the asset's review when none is left or when
 * the reviewer postponed it ({@code close=true}), so that the next pending suggestion opens a new
 * review. Declared in module.xml.
 */
public final class TagReviewBean extends ScriptTaskBean
{
	private String assetId;
	private String close;
	private String pending;

	@Override
	public void executeScript(final ScriptTaskBeanContext pContext) throws OperationException
	{
		if (this.assetId == null || this.assetId.trim().isEmpty())
		{
			throw OperationException.createError("assetId is required");
		}
		final Adaptation dataset = com.on.ebx.catalog.ebx.CatalogInstaller.dataset(pContext.getRepository());
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		final Adaptation asset = dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(dataset.getTable(CatalogPaths.ASSET).computePrimaryKey(new Object[] { this.assetId }));
		if (asset == null)
		{
			this.pending = "0"; // the asset is gone: nothing to review
			return;
		}
		final int count = TagReviews.pendingCount(dataset, asset);
		this.pending = String.valueOf(count);
		if (count > 0 && !"true".equalsIgnoreCase(this.close))
		{
			return;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				TagReviews.close(pProcedure, asset);
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Closing the tag review of asset " + this.assetId + " failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
		}
	}

	public String getAssetId()
	{
		return this.assetId;
	}

	public void setAssetId(final String pAssetId)
	{
		this.assetId = pAssetId;
	}

	public String getClose()
	{
		return this.close;
	}

	public void setClose(final String pClose)
	{
		this.close = pClose;
	}

	public String getPending()
	{
		return this.pending;
	}

	public void setPending(final String pPending)
	{
		this.pending = pPending;
	}
}
