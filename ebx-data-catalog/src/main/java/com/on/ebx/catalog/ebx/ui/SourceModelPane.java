package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.ContextPaths;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.SourceModel;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The "Model" tab of a source: a read-only diagram of its tables, their columns and the relations between them, as the last scan
 * found them. The tab holds nothing of the model: its script ({@code source-model.js}) asks for it when the tab is first shown
 * ({@code GET /v1/sources/{id}/model}, read under the reader's session), draws one card per table grouped by schema, and lets the
 * reader move, zoom, search and pick the schemas of a large source. Nothing is written: the positions of a session are not kept.
 */
final class SourceModelPane implements UIFormPane
{
	static final String CSS = "catalog/source-model.css";
	static final String CSS_VERSION = "?v=3";

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		final Locale locale = pContext.getLocale();
		pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
		pWriter.add("<link rel='stylesheet' href='" + FormHtml.esc(pWriter.getURLForResource(ResourceType.STYLESHEET, SourceModelPane.CSS)) + SourceModelPane.CSS_VERSION + "'/>");
		if (!CatalogRights.has(pContext.getSession(), CatalogRights.pane(CatalogRights.PANE_SOURCE_MODEL)))
		{
			pWriter.add("<section class='ftsm'><p>" + SourceModelPane.t(locale, "denied") + "</p></section>");
			return;
		}
		final Adaptation source = pContext.getCurrentRecord();
		if (source == null)
		{
			pWriter.add("<section class='ftsm'><p>" + SourceModelPane.t(locale, "saveFirst") + "</p></section>");
			return;
		}
		final String sourceId = source.getOccurrencePrimaryKey().format();
		final String id = "catalogModel" + CatalogKeys.domToken(sourceId);
		final String path;
		try
		{
			// a path segment: URLEncoder writes a space as "+", which a path reads as a plus sign
			path = java.net.URLEncoder.encode(sourceId, "UTF-8").replace("+", "%20");
		}
		catch (final java.io.UnsupportedEncodingException e)
		{
			throw new IllegalStateException(e);
		}
		// 2026-12-03, planned structures: a steward plans tables and columns on this source from here
		final String plan = !CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD) ? ""
			: " <a href=\"" + FormHtml.esc(FormHtml.creationURI(source.getContainer(), CatalogPaths.STRUCTURE_CHANGE, "./source=" + FormHtml.quote(sourceId)))
				+ "\" target=\"_top\">" + SourceModelPane.t(locale, "plan") + "</a>";
		pWriter.add("<section class='ftsm' id='" + id + "'><h3>" + SourceModelPane.t(locale, "title") + "</h3><p class='ftsm-lead'>"
			+ SourceModelPane.t(locale, "lead", Integer.valueOf(SourceModel.TABLES)) + plan + "</p><div class='ftsm-shell' data-sm-shell></div></section>");
		// audit D-23: the script's texts come from the bundle, in the user's locale
		final String texts = Messages.dictionary(SourceModelPane.class, locale, "model.js.");
		final String cfg = "{model:'" + MarketplaceUserService.js(ContextPaths.catalog() + "rest/v1/sources/" + path + "/model") + "',assetBase:'"
			+ MarketplaceUserService.js(MarketplaceUserService.appendQuery(FormHtml.tableURI(source.getContainer(), CatalogPaths.ASSET), "workspaceDisplay=")) + "'}";
		pWriter.addJS("(function(root,cfg,L){if(!root)return;" + SourceModelPane.script() + "\n})(document.getElementById('" + id + "')," + cfg + "," + texts + ");");
	}

	/** The page script (source-model.js, next to this class). */
	static String script()
	{
		return ClasspathText.of(SourceModelPane.class, "source-model.js");
	}

	private static String t(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return FormHtml.esc(Messages.get(SourceModelPane.class, pLocale, "model." + pKey, pArgs));
	}
}
