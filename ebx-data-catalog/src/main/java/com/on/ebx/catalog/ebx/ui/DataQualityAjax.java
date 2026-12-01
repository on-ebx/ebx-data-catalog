package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.People;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.UIAjaxComponent;
import com.orchestranetworks.ui.UIAjaxContext;

/**
 * 2026-12-01: the content of the "Data quality" tab, computed when the tab is shown and not when the record opens
 * ({@link DataQualityPane#writePane}). The record is named by its table and its key; it is read again here with the session of
 * the request, and a record that session may not read answers nothing of it.
 */
public final class DataQualityAjax extends UIAjaxComponent
{
	/**
	 * How the pane names this component: {@code <module name>@<name in module.xml>}. EBX answers "Ajax component ... does not exist. It
	 * must be defined either in the data model or in the module" to a class that is not declared (seen on an instance).
	 */
	static final String ADDRESS = "ebx-data-catalog@DataQuality";

	@Override
	public void doAjaxResponse(final UIAjaxContext pContext)
	{
		final Session session = pContext.getSession();
		DQText.set(session == null ? null : session.getLocale());
		try
		{
			final Adaptation record = DataQualityAjax.record(session, pContext.getOptionalRequestParameterValue(DataQualityPane.PARAM_TABLE),
				pContext.getOptionalRequestParameterValue(DataQualityPane.PARAM_KEY));
			if (record == null)
			{
				pContext.add("<div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("dq.lazy.notFound")) + "</div>");
				return;
			}
			DataQualityPane.content(pContext, record, session);
		}
		finally
		{
			DQText.clear();
		}
	}

	/** The record of the catalog dataset the request names, when it is one of the tables that carry the tab and the session may read it. */
	static Adaptation record(final Session pSession, final String pTable, final String pKey)
	{
		if (pSession == null || pTable == null || pKey == null || !DataQualityAjax.carriesTheTab(pTable))
		{
			return null;
		}
		try
		{
			final Adaptation dataset = People.dataset(Repository.getDefault());
			final Path table = Path.parse(pTable);
			if (dataset == null || dataset.getSchemaNode().getNode(table) == null)
			{
				return null;
			}
			final Adaptation record = dataset.getTable(table).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey));
			return record == null || pSession.getPermissions().getAdaptationAccessPermission(record).isHidden() ? null : record;
		}
		catch (final RuntimeException notARecord)
		{
			return null;
		}
	}

	/** Pure: the six tables whose form has the tab. */
	static boolean carriesTheTab(final String pTable)
	{
		for (final Path table : new Path[] { CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.GLOSSARY_TERM, CatalogPaths.DOMAIN, CatalogPaths.DATA_PRODUCT, CatalogPaths.DQ_SCORECARD })
		{
			if (table.format().equals(pTable))
			{
				return true;
			}
		}
		return false;
	}
}
