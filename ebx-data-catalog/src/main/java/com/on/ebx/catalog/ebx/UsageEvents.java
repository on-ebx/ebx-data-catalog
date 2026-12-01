package com.on.ebx.catalog.ebx;

import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;

/**
 * 2026-11-26: usage events the module logs on its own (page views of assets), with all privileges: a consumer who opens an
 * asset cannot write the usage tables, and the usage analytics page reads them.
 */
public final class UsageEvents
{
	private UsageEvents()
	{
	}

	/** System property: log who opened which asset, once a day per user (AssetView). 2026-11-30: off unless set to true. */
	public static final String PROP_RECORD_VIEWS = "ebx.catalog.usage.recordViews";

	/** Whether page views are logged. */
	public static boolean recordsViews()
	{
		return Boolean.getBoolean(UsageEvents.PROP_RECORD_VIEWS);
	}

	/** Logs a view of the asset by this user today, once, when {@link #PROP_RECORD_VIEWS} is on; never fails the form. */
	public static void recordView(final Adaptation pAsset, final com.orchestranetworks.service.Session pSession)
	{
		if (!UsageEvents.recordsViews())
		{
			return;
		}
		try
		{
			final Adaptation data = pAsset.getContainer();
			final AdaptationTable vt = data.getTable(CatalogPaths.ASSET_VIEW);
			if (vt == null || pSession == null || pSession.getUserReference() == null)
			{
				return;
			}
			final String user = pSession.getUserReference().getUserId();
			final String ref = (user + "|" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new java.util.Date())).replace("'", "''");
			final String asset = pAsset.getOccurrencePrimaryKey().format();
			final Request req = vt.createRequest();
			req.setXPathFilter("./asset=" + "'" + asset.replace("'", "''") + "'" + " and ./sessionRef='" + ref + "'");
			final RequestResult res = req.execute();
			try
			{
				if (res.nextAdaptation() != null)
				{
					return;
				}
			}
			finally
			{
				res.close();
			}
			com.orchestranetworks.service.ProgrammaticService.createForSession(pSession, data.getHome()).execute(pProcedure -> {
				final com.orchestranetworks.service.ProcedureContext ctx = pProcedure;
				ctx.setAllPrivileges(true);
				try
				{
					final com.orchestranetworks.service.ValueContextForUpdate v = ctx.getContextForNewOccurrence(vt);
					v.setValue(asset, CatalogPaths.AssetView.ASSET);
					v.setValue(new java.util.Date(), CatalogPaths.AssetView.VIEWED_AT);
					v.setValue(user + "|" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new java.util.Date()), CatalogPaths.AssetView.SESSION_REF);
					final Adaptation person = People.find(data, user);
					if (person != null)
					{
						v.setValue(person.getOccurrencePrimaryKey().format(), CatalogPaths.AssetView.VIEWED_BY);
					}
					ctx.doCreateOccurrence(v, vt);
				}
				finally
				{
					ctx.setAllPrivileges(false);
				}
			});
		}
		catch (final Exception | LinkageError ignored)
		{
			// a view that cannot be logged changes nothing on the form
		}
	}
}
