package com.on.ebx.catalog.ebx.ui;

import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.PlannedStructures;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.StructureChanges;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * 2026-12-03, planned structures: the "DDL and files" tab of a planned change. It says what still blocks the approval, shows the DDL
 * in the dialect of the change's source, names the tables as the scan of the source will report them, and links to the three files
 * (DDL, dbt schema, ODCS contract) served by {@code GET /v1/structures/{id}.*}. Read only, for stewards (the routes' right): the DDL
 * of a change is computed at each display from its rows, under the reader's session, and never run.
 */
final class StructureArtifactsPane implements UIFormPane
{
	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		final Locale locale = pContext.getLocale();
		pWriter.add(ThemeTokens.style(pContext));
		pWriter.add("<section class='ftsa' style='padding:12px 4px;font-size:13px;line-height:1.5;color:#1d2433;max-width:100%'>");
		if (!CatalogRights.has(pContext.getSession(), CatalogRights.pane(CatalogRights.PANE_STRUCTURE_ARTIFACTS)))
		{
			pWriter.add("<p>" + StructureArtifactsPane.t(locale, "denied") + "</p></section>");
			return;
		}
		final Adaptation change = pContext.getCurrentRecord();
		if (change == null)
		{
			pWriter.add("<p>" + StructureArtifactsPane.t(locale, "saveFirst") + "</p></section>");
			return;
		}
		final Adaptation dataset = change.getContainer();
		final PlannedStructures.Change c = StructureChanges.change(dataset, change);
		final PlannedStructures.Dialect dialect = PlannedStructures.dialect(c.platform);
		final List<PlannedStructures.Item> items = StructureChanges.items(StructureChanges.rows(dataset, c.id, pContext.getSession()));
		pWriter.add("<p style='margin:0 0 10px'>" + StructureArtifactsPane.t(locale, "lead") + "</p>");
		final List<String> problems = PlannedStructures.problems(dialect, items);
		if (!problems.isEmpty())
		{
			pWriter.add("<div role='status' style='margin:0 0 12px;padding:10px 12px;background:#fff7ed;border:1px solid #fed7aa;border-radius:8px'><strong>"
				+ StructureArtifactsPane.t(locale, "problems", Integer.valueOf(problems.size())) + "</strong><ul style='margin:6px 0 0 18px;padding:0'>");
			for (final String p : problems)
			{
				pWriter.add("<li>" + FormHtml.esc(p) + "</li>");
			}
			pWriter.add("</ul></div>");
		}
		else
		{
			// the sentence follows the state of the change: only a draft is waiting for its approval
			pWriter.add("<p role='status' style='margin:0 0 12px;padding:10px 12px;background:#f0fdf4;border:1px solid #bbf7d0;border-radius:8px'>"
				+ StructureArtifactsPane.stateSentence(locale, change) + "</p>");
			final StringBuilder names = new StringBuilder();
			for (final PlannedStructures.Table t : PlannedStructures.tables(dialect, items))
			{
				names.append(names.length() == 0 ? "" : ", ").append(PlannedStructures.expectedName(dialect, t.schema, t.name));
			}
			if (names.length() > 0)
			{
				pWriter.add("<p style='margin:0 0 12px'>" + StructureArtifactsPane.t(locale, "expected") + " <code>" + FormHtml.esc(names.toString()) + "</code></p>");
			}
		}
		pWriter.add("<p style='margin:0 0 6px'>");
		for (final String[] link : CatalogToolsUserService.structureLinks(c.id))
		{
			pWriter.add("<a href=\"" + FormHtml.esc(link[1]) + "\" download target=\"_blank\" rel=\"noopener\" style='margin-right:16px'>"
				+ FormHtml.esc(Messages.get(StructureArtifactsPane.class, locale, link[0], c.id)) + "</a>");
		}
		pWriter.add("</p>");
		pWriter.add("<pre style='margin:8px 0 0;padding:12px;background:#0f172a;color:#e2e8f0;border-radius:8px;overflow:auto;max-height:520px;font-size:12px;white-space:pre'>"
			+ FormHtml.esc(String.join("\n", PlannedStructures.ddl(c, items))) + "</pre>");
		pWriter.add("<p style='margin:10px 0 0;color:#4b5563'>" + StructureArtifactsPane.t(locale, "never") + "</p></section>");
	}

	/** What the change is waiting for: an approval (draft), its delivery (approved), nothing (delivered), new changes (rejected). */
	static String stateSentence(final Locale pLocale, final Adaptation pChange)
	{
		final String status = pChange.getString(CatalogPaths.StructureChange.STATUS);
		if ("APPROVED".equals(status) || "REJECTED".equals(status))
		{
			return StructureArtifactsPane.t(pLocale, "ready." + status, StructureArtifactsPane.who(pChange, CatalogPaths.StructureChange.APPROVED_BY));
		}
		if ("DELIVERED".equals(status))
		{
			return StructureArtifactsPane.t(pLocale, "ready.DELIVERED", StructureArtifactsPane.who(pChange, CatalogPaths.StructureChange.DELIVERED_BY));
		}
		return StructureArtifactsPane.t(pLocale, "ready");
	}

	private static String who(final Adaptation pChange, final com.orchestranetworks.schema.Path pPath)
	{
		final String who = pChange.getString(pPath);
		return who == null || who.trim().isEmpty() ? "?" : who.trim();
	}

	private static String t(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return FormHtml.esc(Messages.get(StructureArtifactsPane.class, pLocale, "structurePane." + pKey, pArgs));
	}
}
