package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.ContextPaths;
import com.on.ebx.catalog.core.PreviewRules;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.DQEngine;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The "Data preview" tab of an asset: the first rows of the table, asked for by the reader, never before.
 * <p>
 * The tab itself holds no value and no column name: when it is first shown, its script ({@code preview.js}) asks the module what a
 * preview would show ({@code GET /v1/preview/plan}: columns shown or masked, and why), and the rows only on the button. A table of
 * this repository is read by the module with the reader's own EBX permissions ({@code POST /v1/preview}); a table read at its
 * source is served by ebx-connectors, which answers EBX administrators only, so the button is offered for those to holders of the
 * catalog right ADMINISTER who are EBX administrators. What is masked is decided on the server
 * ({@link com.on.ebx.catalog.core.PreviewRules}); the "hide values" box of the tab only changes what is displayed.
 */
final class DataPreviewPane implements UIFormPane
{
	/** The stylesheet's version in its address: changed with the file. */
	static final String CSS = "catalog/preview.css";
	static final String CSS_VERSION = "?v=1";

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		final Locale locale = pContext.getLocale();
		final Session session = pContext.getSession();
		pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
		pWriter.add("<link rel='stylesheet' href='" + FormHtml.esc(pWriter.getURLForResource(ResourceType.STYLESHEET, DataPreviewPane.CSS)) + DataPreviewPane.CSS_VERSION + "'/>");
		if (!CatalogRights.has(session, CatalogRights.pane(CatalogRights.PANE_DATA_PREVIEW)))
		{
			pWriter.add("<section class='ftpv'><p>" + DataPreviewPane.t(locale, "denied") + "</p></section>");
			return;
		}
		final Adaptation asset = pContext.getCurrentRecord();
		if (asset == null)
		{
			pWriter.add("<section class='ftpv'><p>" + DataPreviewPane.t(locale, "saveFirst") + "</p></section>");
			return;
		}
		// audit D-07: the asset key (source:qualifiedName) never reaches the page as is: a token for element ids, URL-encoded in the addresses
		final String assetKey = asset.getOccurrencePrimaryKey().format();
		final String id = "catalogPreview" + CatalogKeys.domToken(assetKey);
		final String query;
		try
		{
			query = java.net.URLEncoder.encode(assetKey, "UTF-8");
		}
		catch (final java.io.UnsupportedEncodingException e)
		{
			throw new IllegalStateException(e);
		}
		final boolean local = DQEngine.localTable(asset.getContainer(), asset) != null;
		// rows read at the source: the catalog right ADMINISTER, and ebx-connectors answers EBX administrators only
		final boolean canRemote = CatalogRights.has(session, CatalogRights.pane(CatalogRights.PANE_DATA_PREVIEW_SOURCE)) && session.isUserInRole(Profile.ADMINISTRATOR);
		pWriter.add("<section class='ftpv' id='" + id + "'>");
		pWriter.add("<div class='ftpv-head'><div><h3>" + DataPreviewPane.t(locale, "title") + "</h3><p class='ftpv-lead'>"
			+ DataPreviewPane.t(locale, local ? "lead.local" : "lead.remote", Integer.valueOf(PreviewRules.ROWS)) + "</p></div>");
		pWriter.add("<div class='ftpv-actions'><label><input type='checkbox' data-pv-privacy> " + DataPreviewPane.t(locale, "maskAll") + "</label>"
			+ "<button type='button' data-pv-clear hidden>" + DataPreviewPane.t(locale, "clear") + "</button>"
			+ "<button type='button' data-pv-load disabled>" + DataPreviewPane.t(locale, "load") + "</button></div></div>");
		pWriter.add("<div class='ftpv-summary' data-pv-summary></div>");
		pWriter.add("<details class='ftpv-rules'><summary>" + DataPreviewPane.t(locale, "rules.title") + "</summary><ul>");
		for (final String rule : new String[] { local ? "rules.permissions" : "rules.source", "rules.masking", "rules.rows", "rules.values", "rules.stored", "rules.logged" })
		{
			pWriter.add("<li>" + DataPreviewPane.t(locale, rule, Integer.valueOf(PreviewRules.ROWS), Integer.valueOf(PreviewRules.VALUE_CHARS)) + "</li>");
		}
		pWriter.add("</ul></details><div data-pv-body aria-live='polite'></div></section>");
		// audit D-23: the script's texts come from the bundle, in the user's locale
		final String texts = Messages.dictionary(DataPreviewPane.class, locale, "preview.js.");
		final String cfg = "{plan:'" + MarketplaceUserService.js(ContextPaths.catalog() + "rest/v1/preview/plan?asset=" + query) + "',local:'"
			+ MarketplaceUserService.js(ContextPaths.catalog() + "rest/v1/preview?asset=" + query) + "',remote:'"
			+ MarketplaceUserService.js(ContextPaths.connectors() + "rest/v1/catalog/preview?asset=" + query) + "',canRemote:" + canRemote + "}";
		pWriter.addJS("(function(root,cfg,L){if(!root)return;" + DataPreviewPane.script() + "\n})(document.getElementById('" + id + "')," + cfg + "," + texts + ");");
	}

	/** The page script (preview.js, next to this class). */
	static String script()
	{
		return ClasspathText.of(DataPreviewPane.class, "preview.js");
	}

	private static String t(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return FormHtml.esc(Messages.get(DataPreviewPane.class, pLocale, "preview." + pKey, pArgs));
	}
}
