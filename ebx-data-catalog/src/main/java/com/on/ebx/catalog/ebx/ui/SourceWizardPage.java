package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.on.ebx.catalog.ebx.SourceWizard;

/**
 * The HTML of the source wizard (2026-12-01), from plain values only (no EBX object), so that it renders from fixtures in
 * {@code SourceWizardPageTest}. The four steps are all in the page; {@code source-wizard.js} shows one at a time, fills
 * the description from the chosen connection and keeps the posted fields ({@code ftsw*}) up to date. What the server
 * refused comes back in {@link Model#problems} and reopens the page on the first step concerned, with the entry kept.
 */
final class SourceWizardPage
{
	private SourceWizardPage()
	{
	}

	static final class Model
	{
		Locale locale = Locale.ENGLISH;
		String user = "";
		SourceWizard.Draft draft = new SourceWizard.Draft();
		List<SourceWizard.Problem> problems = new ArrayList<SourceWizard.Problem>();
		String failure;
		/** False when the Connectors module is not there (or its dataset lacks what the flows need). */
		boolean connectorsAvailable = true;
		List<SourceWizard.Connection> connections = new ArrayList<SourceWizard.Connection>();
		List<ProductWizardPage.Option> people = new ArrayList<ProductWizardPage.Option>();
		Set<String> sourceIds = new TreeSet<String>();
		int step;
		String standardURI = "#";
		String explorerURI = "";
		/** The connection catalog of ebx-connectors, where a missing connection is created; empty when not reachable. */
		String connectionCatalogURI = "";
	}

	static String esc(final String pText)
	{
		return ProductWizardPage.esc(pText);
	}

	static String m(final Model pModel, final String pKey, final Object... pArgs)
	{
		return Messages.get(SourceWizardPage.class, pModel.locale, pKey, pArgs);
	}

	static String e(final Model pModel, final String pKey, final Object... pArgs)
	{
		return SourceWizardPage.esc(SourceWizardPage.m(pModel, pKey, pArgs));
	}

	// ------------------------------------------------------------------ the wizard

	static String render(final Model pModel)
	{
		final SourceWizard.Draft d = pModel.draft;
		int step = SourceWizard.STEP_CONNECTION;
		if (!pModel.problems.isEmpty()) step = pModel.problems.get(0).step;
		else if (pModel.failure != null) step = SourceWizard.STEP_REVIEW;
		else if (pModel.step > 0) step = pModel.step;
		final StringBuilder sb = new StringBuilder(16384);
		sb.append("<div class=\"ftmk ftpw ftsw\" id=\"ftsw\" data-step=\"").append(step).append("\" data-ids=\"").append(SourceWizardPage.esc(String.join(",", pModel.sourceIds)))
			.append("\" data-origin=\"").append(SourceWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.SOURCE.format() + FormHtml.NEW_ORIGIN)).append("\" data-origin-key=\"").append(FormHtml.ORIGIN_KEY)
			.append("\"").append(BrowserStorage.attribute(pModel.user)).append(" data-explorer=\"").append(SourceWizardPage.esc(pModel.explorerURI)).append("\" data-standard=\"")
			.append(SourceWizardPage.esc(pModel.standardURI)).append("\" data-messages=\"").append(SourceWizardPage.esc(SourceWizardPage.clientMessages(pModel))).append("\">");

		sb.append("<header class=\"ftpw-head\"><div><p class=\"ftpw-eyebrow\">").append(SourceWizardPage.e(pModel, "source.wizard.eyebrow")).append("</p><h1>")
			.append(SourceWizardPage.e(pModel, "source.wizard.title")).append("</h1><p>").append(SourceWizardPage.e(pModel, "source.wizard.intro")).append("</p></div>")
			.append("<button type=\"button\" class=\"ftmk-btn ftpw-standard\" id=\"ftswStandard\" title=\"").append(SourceWizardPage.e(pModel, "source.wizard.standard.hint")).append("\">")
			.append(SourceWizardPage.e(pModel, "source.wizard.standard")).append("</button></header>");

		if (pModel.failure != null)
		{
			sb.append("<div class=\"ftmk-notice ftmk-notice-warn\" role=\"alert\">").append(SourceWizardPage.e(pModel, "source.wizard.failed", pModel.failure)).append("</div>");
		}
		else if (!pModel.problems.isEmpty())
		{
			sb.append("<div class=\"ftmk-notice ftmk-notice-warn\" role=\"alert\">").append(SourceWizardPage.e(pModel, "source.wizard.refused")).append("<ul>");
			for (final SourceWizard.Problem p : pModel.problems)
			{
				sb.append("<li>").append(SourceWizardPage.e(pModel, "source.wizard.step." + p.step)).append(" — ").append(SourceWizardPage.e(pModel, p.key)).append("</li>");
			}
			sb.append("</ul></div>");
		}

		sb.append("<div class=\"ftpw-body\"><ol class=\"ftpw-steps\">");
		for (int i = SourceWizard.STEP_CONNECTION; i <= SourceWizard.STEP_REVIEW; i++)
		{
			sb.append("<li data-step=\"").append(i).append("\"><button type=\"button\"><b>").append(i).append("</b><span>").append(SourceWizardPage.e(pModel, "source.wizard.step." + i))
				.append("</span><small>").append(SourceWizardPage.e(pModel, "source.wizard.step." + i + ".hint")).append("</small></button></li>");
		}
		sb.append("</ol><div class=\"ftpw-main\">");

		SourceWizardPage.connection(sb, pModel, d);
		SourceWizardPage.description(sb, pModel, d);
		SourceWizardPage.scope(sb, pModel, d);
		SourceWizardPage.review(sb, pModel);

		sb.append("<footer class=\"ftpw-nav\"><button type=\"button\" class=\"ftmk-btn\" id=\"ftswCancel\">").append(SourceWizardPage.e(pModel, "source.wizard.cancel"))
			.append("</button><span class=\"ftpw-progress\" id=\"ftswProgress\"></span>")
			.append("<button type=\"button\" class=\"ftmk-btn\" id=\"ftswBack\">← ").append(SourceWizardPage.e(pModel, "source.wizard.back")).append("</button>")
			.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftswNext\">").append(SourceWizardPage.e(pModel, "source.wizard.next")).append(" →</button>")
			.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftswCreate\" hidden>").append(SourceWizardPage.e(pModel, "source.wizard.create")).append("</button></footer>");
		sb.append("</div></div></div>");
		return sb.toString();
	}

	/** The texts the script shows, as one JSON object. */
	static String clientMessages(final Model pModel)
	{
		final Map<String, String> texts = new LinkedHashMap<String, String>();
		for (final String key : new String[] { "required", "idFree", "idTaken", "idInvalid", "namespace", "revokeMissing", "chooseConnection", "progress", "noMatch", "none", "noConnection",
			"flowsUnknown", "flowsNone", "reviewLeadNone", "inactive", "used", "flow.scan", "flow.profile", "flow.sample", "flow.usage", "flow.lineage", "flow.jobs", "flow.grant", "flow.revoke" })
		{
			texts.put(key, SourceWizardPage.m(pModel, "source.wizard.js." + key));
		}
		SourceWizardPage.fileMessages(pModel.locale, texts);
		return SourceWizardPage.json(texts);
	}

	/** 2026-12-02: the texts of the OpenLineage file, on the wizard and on the page that follows. */
	static final String[] FILE_KEYS = { "chooseFile", "reading", "unreadable", "tooBig", "empty", "summary", "runs", "declarations", "namespaceRow", "namespacePick", "otherNamespaces",
		"fileRow", "fileFlow", "importing", "imported", "importedNone", "importFailed", "otherSources", "documented", "owners", "errors", "retry", "noPending", "refused",
		"columnsNote", "fileKind", "reviewLead", "reviewHint" };

	static void fileMessages(final Locale pLocale, final Map<String, String> pTexts)
	{
		for (final String key : FILE_KEYS) pTexts.put("ol." + key, Messages.get(SourceWizardPage.class, pLocale, "source.wizard.ol." + key));
	}

	static String json(final Map<String, String> texts)
	{
		final StringBuilder json = new StringBuilder("{");
		for (final Map.Entry<String, String> t : texts.entrySet())
		{
			if (json.length() > 1) json.append(',');
			json.append('"').append(t.getKey()).append("\":\"").append(t.getValue().replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
		}
		return json.append('}').toString();
	}

	static boolean refused(final Model pModel, final String pField)
	{
		for (final SourceWizard.Problem p : pModel.problems) if (p.field.equals(pField)) return true;
		return false;
	}

	static void open(final StringBuilder pOut, final Model pModel, final int pStep)
	{
		pOut.append("<section class=\"ftpw-panel\" data-step=\"").append(pStep).append("\" hidden><h2>").append(SourceWizardPage.e(pModel, "source.wizard.step." + pStep + ".title"))
			.append("</h2><p class=\"ftpw-lead\">").append(SourceWizardPage.e(pModel, "source.wizard.step." + pStep + ".lead")).append("</p>");
	}

	/** A labelled field: label, optional "required" mark, the control, a hint, and the place of the live message. */
	static void field(final StringBuilder pOut, final Model pModel, final String pField, final boolean pRequired, final String pControl)
	{
		pOut.append("<div class=\"ftpw-field").append(SourceWizardPage.refused(pModel, pField) ? " ftpw-bad" : "").append("\" data-field=\"").append(pField).append("\"><label for=\"ftsw-")
			.append(pField).append("\">").append(SourceWizardPage.e(pModel, "source.wizard.field." + pField)).append(pRequired ? " <i>*</i>" : "").append("</label>").append(pControl)
			.append("<p class=\"ftpw-hint\">").append(SourceWizardPage.e(pModel, "source.wizard.field." + pField + ".hint")).append("</p><p class=\"ftpw-msg\" aria-live=\"polite\"></p></div>");
	}

	static String input(final String pField, final String pName, final String pValue, final int pMax, final String pExtra)
	{
		return "<input type=\"text\" id=\"ftsw-" + pField + "\" name=\"" + pName + "\" value=\"" + SourceWizardPage.esc(pValue) + "\" maxlength=\"" + pMax + "\" autocomplete=\"off\"" + pExtra + "/>";
	}

	// ------------------------------------------------------------------ 1. the connection

	static void connection(final StringBuilder pOut, final Model pModel, final SourceWizard.Draft pDraft)
	{
		SourceWizardPage.open(pOut, pModel, SourceWizard.STEP_CONNECTION);
		if (!pModel.connectorsAvailable)
		{
			pOut.append("<div class=\"ftmk-notice\">").append(SourceWizardPage.e(pModel, "source.wizard.connectors.unavailable")).append("</div>");
		}
		final Set<String> types = new TreeSet<String>();
		int unscannable = 0;
		for (final SourceWizard.Connection c : pModel.connections)
		{
			if (!c.type.isEmpty()) types.add(c.type);
			if (!SourceWizard.scannable(c.type)) unscannable++;
		}
		if (!pModel.connections.isEmpty())
		{
			pOut.append("<div class=\"ftpw-asset-tools\"><input type=\"search\" id=\"ftswSearch\" placeholder=\"").append(SourceWizardPage.e(pModel, "source.wizard.connections.search"))
				.append("\" autocomplete=\"off\"/><select id=\"ftswType\"><option value=\"\">").append(SourceWizardPage.e(pModel, "source.wizard.connections.allTypes")).append("</option>");
			for (final String type : types)
			{
				pOut.append("<option value=\"").append(SourceWizardPage.esc(type)).append("\">").append(SourceWizardPage.esc(type)).append("</option>");
			}
			pOut.append("</select>");
			if (unscannable > 0)
			{
				pOut.append("<label class=\"ftpw-toggle\"><input type=\"checkbox\" id=\"ftswAll\"/> ").append(SourceWizardPage.e(pModel, "source.wizard.connections.showAll", Integer.valueOf(unscannable)))
					.append("</label>");
			}
			pOut.append("</div>");
		}
		pOut.append("<div class=\"ftsw-cards").append(SourceWizardPage.refused(pModel, "connector") ? " ftpw-bad" : "").append("\" id=\"ftswCards\" role=\"radiogroup\" aria-label=\"")
			.append(SourceWizardPage.e(pModel, "source.wizard.step.1")).append("\" data-field=\"connector\">");
		for (final SourceWizard.Connection c : pModel.connections)
		{
			final boolean scannable = SourceWizard.scannable(c.type);
			final String platform = SourceWizard.platformFor(c.type);
			pOut.append("<label class=\"ftsw-card").append(c.active ? "" : " ftsw-off").append("\" data-id=\"").append(SourceWizardPage.esc(c.id)).append("\" data-label=\"")
				.append(SourceWizardPage.esc(c.label.isEmpty() ? c.id : c.label)).append("\" data-type=\"").append(SourceWizardPage.esc(c.type)).append("\" data-platform=\"").append(platform)
				.append("\" data-family=\"").append(SourceWizard.scopeFamily(platform)).append("\" data-scannable=\"").append(scannable).append("\" data-grant=\"")
				.append(SourceWizard.canGrant(c.type)).append("\" data-active=\"").append(c.active).append("\" data-flows=\"").append(String.join(",", SourceWizard.expectedFlows(c.type, false))).append("\" data-used=\"")
				.append(SourceWizardPage.esc(String.join(", ", c.sources))).append("\" data-text=\"")
				.append(SourceWizardPage.esc((c.id + " " + c.label + " " + c.type + " " + c.host).toLowerCase(Locale.ENGLISH))).append("\"").append(scannable ? "" : " hidden")
				.append("><input type=\"radio\" name=\"ftswConnector\" value=\"").append(SourceWizardPage.esc(c.id)).append('"').append(c.id.equals(pDraft.connector) && !pDraft.noConnection ? " checked" : "")
				.append("/><span class=\"ftsw-card-type\">").append(SourceWizardPage.esc(c.type)).append("</span><b>").append(SourceWizardPage.esc(c.label.isEmpty() ? c.id : c.label))
				.append("</b><small>").append(SourceWizardPage.esc(c.id)).append(c.host.isEmpty() ? "" : " · " + SourceWizardPage.esc(c.host)).append("</small><span class=\"ftsw-card-pills\">");
			if (!c.active) pOut.append("<span class=\"ftmk-chip ftsw-warn\">").append(SourceWizardPage.e(pModel, "source.wizard.js.inactive")).append("</span>");
			if (!c.sources.isEmpty()) pOut.append("<span class=\"ftmk-chip\">").append(SourceWizardPage.e(pModel, "source.wizard.connections.usedBy", String.join(", ", c.sources))).append("</span>");
			if (!scannable) pOut.append("<span class=\"ftmk-chip ftsw-warn\">").append(SourceWizardPage.e(pModel, "source.wizard.connections.noScan")).append("</span>");
			pOut.append("</span></label>");
		}
		// a source known only from the lineage events that name it: no flow, no scan
		pOut.append("<label class=\"ftsw-card ftsw-none\" data-id=\"\" data-label=\"\" data-type=\"\" data-platform=\"OTHER\" data-family=\"sql\" data-scannable=\"false\" data-grant=\"false\" data-flows=\"\" data-used=\"\" data-text=\"\">")
			.append("<input type=\"radio\" name=\"ftswConnector\" value=\"\" id=\"ftswNone\"").append(pDraft.noConnection ? " checked" : "").append("/><span class=\"ftsw-card-type\">")
			.append(SourceWizardPage.e(pModel, "source.wizard.none.kind")).append("</span><b>").append(SourceWizardPage.e(pModel, "source.wizard.none.title")).append("</b><small>")
			.append(SourceWizardPage.e(pModel, "source.wizard.none.text")).append("</small></label>");
		// 2026-12-02: a source filled from an OpenLineage file: no connection either, its tables come from the file
		pOut.append("<label class=\"ftsw-card ftsw-none ftsw-file\" data-id=\"\" data-label=\"\" data-type=\"\" data-platform=\"OTHER\" data-family=\"sql\" data-scannable=\"false\" data-grant=\"false\" data-flows=\"\" data-used=\"\" data-text=\"\">")
			.append("<input type=\"radio\" name=\"ftswConnector\" value=\"\" id=\"ftswFile\"").append(pDraft.olFile ? " checked" : "").append("/><span class=\"ftsw-card-type\">")
			.append(SourceWizardPage.e(pModel, "source.wizard.ol.kind")).append("</span><b>").append(SourceWizardPage.e(pModel, "source.wizard.ol.title")).append("</b><small>")
			.append(SourceWizardPage.e(pModel, "source.wizard.ol.text")).append("</small></label>");
		pOut.append("<p class=\"ftmk-empty\" id=\"ftswEmpty\" hidden>").append(SourceWizardPage.e(pModel, "source.wizard.js.noMatch")).append("</p></div>");
		pOut.append("<p class=\"ftpw-msg ftsw-cards-msg\" aria-live=\"polite\"></p>");
		SourceWizardPage.fileBox(pOut, pModel, "ftswOl", pDraft.olFile);
		// the connection is missing: created in the Connectors module (another tab), then the list read again here, entry kept
		pOut.append("<div class=\"ftsw-missing\"><p>").append(SourceWizardPage.e(pModel, pModel.connections.isEmpty() ? "source.wizard.connections.none" : "source.wizard.connections.missing"))
			.append("</p><div>");
		if (!pModel.connectionCatalogURI.isEmpty())
		{
			pOut.append("<a class=\"ftmk-btn\" id=\"ftswNewConnection\" target=\"_blank\" rel=\"noopener\" data-ftdc-rewritten=\"1\" href=\"").append(SourceWizardPage.esc(pModel.connectionCatalogURI))
				.append("\">").append(SourceWizardPage.e(pModel, "source.wizard.connections.create")).append(" ↗</a>");
		}
		pOut.append("<button type=\"button\" class=\"ftmk-btn\" id=\"ftswReload\">").append(SourceWizardPage.e(pModel, "source.wizard.connections.reload")).append("</button></div></div>");
		pOut.append("<input type=\"hidden\" name=\"ftswNoConnection\" id=\"ftswNoConnection\" value=\"").append(pDraft.noConnection ? "1" : "").append("\"/>");
		pOut.append("<input type=\"hidden\" name=\"ftswOlFile\" id=\"ftswOlFile\" value=\"").append(pDraft.olFile ? "1" : "").append("\"/>");
		pOut.append("<input type=\"hidden\" name=\"ftswReloading\" id=\"ftswReloading\" value=\"\"/></section>");
	}

	/** The place where an OpenLineage file is chosen and what was read in it is summed up (filled by the script). */
	static void fileBox(final StringBuilder pOut, final Model pModel, final String pId, final boolean pShown)
	{
		pOut.append("<div class=\"ftsw-ol\" id=\"").append(pId).append("\"").append(pShown ? "" : " hidden").append("><label class=\"ftsw-ol-drop\"><b>").append(SourceWizardPage.e(pModel, "source.wizard.ol.drop"))
			.append("</b><small>").append(SourceWizardPage.e(pModel, "source.wizard.ol.drop.hint")).append("</small><input type=\"file\" id=\"").append(pId)
			.append("Input\" accept=\".json,.ndjson,.jsonl,application/json,application/x-ndjson\"/></label><div class=\"ftsw-ol-summary\" id=\"").append(pId)
			.append("Summary\" aria-live=\"polite\"></div></div>");
	}

	// ------------------------------------------------------------------ 2. description

	static void description(final StringBuilder pOut, final Model pModel, final SourceWizard.Draft pDraft)
	{
		SourceWizardPage.open(pOut, pModel, SourceWizard.STEP_DESCRIPTION);
		pOut.append("<div class=\"ftpw-grid\">");
		SourceWizardPage.field(pOut, pModel, "label", true, SourceWizardPage.input("label", "ftswLabel", pDraft.label, SourceWizard.LABEL_MAX, ""));
		SourceWizardPage.field(pOut, pModel, "id", true, SourceWizardPage.input("id", "ftswId", pDraft.id, SourceWizard.ID_MAX, " spellcheck=\"false\""));
		pOut.append("</div><div class=\"ftpw-grid\">");
		final StringBuilder platform = new StringBuilder("<select id=\"ftsw-platform\" name=\"ftswPlatform\"><option value=\"\">").append(SourceWizardPage.e(pModel, "source.wizard.choose")).append("</option>");
		for (final String value : SourceWizard.PLATFORMS)
		{
			platform.append("<option value=\"").append(value).append("\" data-family=\"").append(SourceWizard.scopeFamily(value)).append('"').append(value.equals(pDraft.platform) ? " selected" : "")
				.append('>').append(SourceWizardPage.e(pModel, "source.wizard.platform." + value)).append("</option>");
		}
		SourceWizardPage.field(pOut, pModel, "platform", true, platform.append("</select>").toString());
		final StringBuilder owner = new StringBuilder("<select id=\"ftsw-owner\" name=\"ftswOwner\"><option value=\"\">").append(SourceWizardPage.e(pModel, "source.wizard.choose")).append("</option>");
		for (final ProductWizardPage.Option o : pModel.people)
		{
			owner.append("<option value=\"").append(SourceWizardPage.esc(o.key)).append('"').append(o.key.equals(pDraft.owner) ? " selected" : "").append('>').append(SourceWizardPage.esc(o.label))
				.append("</option>");
		}
		SourceWizardPage.field(pOut, pModel, "owner", false, owner.append("</select>").toString());
		pOut.append("</div>");
		final StringBuilder env = new StringBuilder("<div class=\"ftpw-pills\" role=\"radiogroup\" id=\"ftsw-environment\">");
		for (final String value : SourceWizard.ENVIRONMENTS)
		{
			env.append("<label><input type=\"radio\" name=\"ftswEnvironment\" value=\"").append(value).append('"').append(value.equals(pDraft.environment) ? " checked" : "").append("/><span>")
				.append(SourceWizardPage.e(pModel, "source.wizard.environment." + value)).append("</span></label>");
		}
		SourceWizardPage.field(pOut, pModel, "environment", false, env.append("</div>").toString());
		SourceWizardPage.field(pOut, pModel, "description", false, "<textarea id=\"ftsw-description\" name=\"ftswDescription\" rows=\"4\" maxlength=\"" + SourceWizard.DESCRIPTION_MAX + "\">"
			+ SourceWizardPage.esc(pDraft.description) + "</textarea>");
		pOut.append("</section>");
	}

	// ------------------------------------------------------------------ 3. scope

	static void scope(final StringBuilder pOut, final Model pModel, final SourceWizard.Draft pDraft)
	{
		SourceWizardPage.open(pOut, pModel, SourceWizard.STEP_SCOPE);
		// one label and one hint per family of platform; the script shows the one of the chosen platform
		final StringBuilder filter = new StringBuilder();
		filter.append("<div class=\"ftpw-field").append(SourceWizardPage.refused(pModel, "schemaFilter") ? " ftpw-bad" : "").append("\" data-field=\"schemaFilter\" id=\"ftswScope\">");
		for (final String family : new String[] { "sql", "bi", "ebx", "none" })
		{
			filter.append("<label for=\"ftsw-schemaFilter\" data-family=\"").append(family).append("\">").append(SourceWizardPage.e(pModel, "source.wizard.field.schemaFilter." + family)).append("</label>");
		}
		filter.append(SourceWizardPage.input("schemaFilter", "ftswSchemaFilter", pDraft.schemaFilter, SourceWizard.SCHEMA_FILTER_MAX, " spellcheck=\"false\""));
		for (final String family : new String[] { "sql", "bi", "ebx", "none" })
		{
			filter.append("<p class=\"ftpw-hint\" data-family=\"").append(family).append("\">").append(SourceWizardPage.e(pModel, "source.wizard.field.schemaFilter." + family + ".hint")).append("</p>");
		}
		filter.append("<p class=\"ftpw-msg\" aria-live=\"polite\"></p></div>");
		pOut.append(filter);
		SourceWizardPage.field(pOut, pModel, "lineageNamespace", false, SourceWizardPage.input("lineageNamespace", "ftswNamespace", pDraft.lineageNamespace, SourceWizard.NAMESPACE_MAX,
			" spellcheck=\"false\" placeholder=\"snowflake://account/DATABASE\""));
		// 2026-12-02: the namespaces of the OpenLineage file, as buttons that fill the field (the script writes them)
		pOut.append("<div class=\"ftsw-ol-ns\" id=\"ftswOlNamespaces\" hidden></div>");
		final boolean open = !pDraft.grantSql.isEmpty() || !pDraft.revokeSql.isEmpty() || SourceWizardPage.refused(pModel, "grantSql") || SourceWizardPage.refused(pModel, "revokeSql");
		pOut.append("<details class=\"ftsw-access\" id=\"ftswAccess\"").append(open ? " open" : "").append("><summary>").append(SourceWizardPage.e(pModel, "source.wizard.access.title"))
			.append("</summary><p class=\"ftpw-hint\">").append(SourceWizardPage.e(pModel, "source.wizard.access.lead")).append("</p>");
		SourceWizardPage.field(pOut, pModel, "grantSql", false, "<textarea id=\"ftsw-grantSql\" name=\"ftswGrant\" rows=\"2\" spellcheck=\"false\" maxlength=\"" + SourceWizard.SQL_MAX
			+ "\" placeholder=\"GRANT SELECT ON ${asset} TO ${user}\">" + SourceWizardPage.esc(pDraft.grantSql) + "</textarea>");
		SourceWizardPage.field(pOut, pModel, "revokeSql", false, "<textarea id=\"ftsw-revokeSql\" name=\"ftswRevoke\" rows=\"2\" spellcheck=\"false\" maxlength=\"" + SourceWizard.SQL_MAX
			+ "\" placeholder=\"REVOKE SELECT ON ${asset} FROM ${user}\">" + SourceWizardPage.esc(pDraft.revokeSql) + "</textarea>");
		pOut.append("</details></section>");
	}

	// ------------------------------------------------------------------ 4. review

	static void review(final StringBuilder pOut, final Model pModel)
	{
		SourceWizardPage.open(pOut, pModel, SourceWizard.STEP_REVIEW);
		pOut.append("<div class=\"ftpw-review\"><dl id=\"ftswSummary\">");
		for (final String row : new String[] { "connector", "olFile", "label", "id", "platform", "environment", "owner", "description", "schemaFilter", "lineageNamespace", "grantSql" })
		{
			pOut.append("<div data-row=\"").append(row).append("\"><dt>").append(SourceWizardPage.e(pModel, "source.wizard.field." + row)).append("</dt><dd></dd></div>");
		}
		pOut.append("</dl><aside><h3>").append(SourceWizardPage.e(pModel, "source.wizard.review.flows")).append("</h3><ul class=\"ftsw-flows\" id=\"ftswFlows\"></ul><p class=\"ftpw-hint\" id=\"ftswFlowsHint\">")
			.append(SourceWizardPage.e(pModel, "source.wizard.review.flows.hint")).append("</p></aside></div></section>");
	}

	// ------------------------------------------------------------------ after the creation

	/** What the page shows once the source exists. */
	static final class Done
	{
		Locale locale = Locale.ENGLISH;
		String user = "";
		String id = "";
		String label = "";
		/** The labels of the flows read right after the creation. */
		List<String> flows = new ArrayList<String>();
		/** Why the flows could not be declared (the Connectors right), or null. */
		String flowProblem;
		boolean noConnection;
		/** 2026-12-02: the source was asked to be filled from an OpenLineage file: the page imports the file the wizard kept. */
		boolean olFile;
		String namespace = "";
		/** {@code POST /rest/v1/openlineage} of this module. */
		String importURI = "";
		String recordURI = "";
		String explorerURI = "";
		String againURI = "";
		/** The run of the scan flow, empty when there is none or the user may not run it. */
		String scanURI = "";
	}

	static String created(final Done pDone)
	{
		final Model model = new Model();
		model.locale = pDone.locale;
		final StringBuilder sb = new StringBuilder("<div class=\"ftmk ftpw ftpw-done ftsw-done\" id=\"ftswDone\" data-origin-key=\"").append(FormHtml.ORIGIN_KEY).append("\"")
			.append(BrowserStorage.attribute(pDone.user)).append(" data-origin=\"").append(SourceWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.SOURCE.format() + FormHtml.NEW_ORIGIN))
			.append("\" data-record-origin=\"").append(SourceWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.SOURCE.format() + "|" + pDone.id)).append("\" data-explorer=\"")
			.append(SourceWizardPage.esc(pDone.explorerURI)).append("\"><div class=\"ftpw-done-box\"><p class=\"ftpw-done-mark\" aria-hidden=\"true\">✓</p><h1>")
			.append(SourceWizardPage.e(model, "source.wizard.done.title", pDone.label)).append("</h1><p>");
		if (pDone.olFile) sb.append(SourceWizardPage.e(model, "source.wizard.done.olFile", pDone.id, pDone.namespace));
		else if (pDone.noConnection) sb.append(SourceWizardPage.e(model, "source.wizard.done.noConnection", pDone.id));
		else if (pDone.flows.isEmpty()) sb.append(SourceWizardPage.e(model, "source.wizard.done.noFlow", pDone.id));
		else sb.append(SourceWizardPage.e(model, "source.wizard.done.text", pDone.id, Integer.valueOf(pDone.flows.size())));
		sb.append("</p>");
		if (pDone.flowProblem != null)
		{
			sb.append("<div class=\"ftmk-notice ftmk-notice-warn\">").append(SourceWizardPage.esc(pDone.flowProblem)).append("</div>");
		}
		if (!pDone.flows.isEmpty())
		{
			sb.append("<ul class=\"ftsw-flows ftsw-flows-done\">");
			for (final String flow : pDone.flows) sb.append("<li class=\"ok\">").append(SourceWizardPage.esc(flow)).append("</li>");
			sb.append("</ul>");
		}
		if (pDone.olFile)
		{
			final Map<String, String> texts = new LinkedHashMap<String, String>();
			SourceWizardPage.fileMessages(pDone.locale, texts);
			sb.append("<section class=\"ftsw-import\" id=\"ftswImport\" data-uri=\"").append(SourceWizardPage.esc(pDone.importURI)).append("\" data-source=\"").append(SourceWizardPage.esc(pDone.id))
				.append("\" data-namespace=\"").append(SourceWizardPage.esc(pDone.namespace)).append("\" data-messages=\"").append(SourceWizardPage.esc(SourceWizardPage.json(texts))).append("\"><h2>")
				.append(SourceWizardPage.e(model, "source.wizard.ol.importTitle")).append("</h2><p class=\"ftsw-import-status\" id=\"ftswImportStatus\" aria-live=\"polite\">")
				.append(SourceWizardPage.e(model, "source.wizard.ol.reading")).append("</p><ul class=\"ftsw-import-result\" id=\"ftswImportResult\" hidden></ul>");
			SourceWizardPage.fileBox(sb, model, "ftswImportPick", false);
			sb.append("<p class=\"ftpw-hint\">").append(SourceWizardPage.e(model, "source.wizard.ol.next", pDone.importURI)).append("</p></section>");
		}
		sb.append("<div class=\"ftpw-done-actions\">");
		if (!pDone.scanURI.isEmpty())
		{
			sb.append("<a class=\"ftmk-btn ftmk-btn-primary\" id=\"ftswScan\" target=\"_top\" href=\"").append(SourceWizardPage.esc(pDone.scanURI)).append("\">")
				.append(SourceWizardPage.e(model, "source.wizard.done.scan")).append("</a>");
		}
		sb.append("<a class=\"ftmk-btn").append(pDone.scanURI.isEmpty() ? " ftmk-btn-primary" : "").append("\" id=\"ftswOpen\" target=\"_top\" href=\"").append(SourceWizardPage.esc(pDone.recordURI))
			.append("\">").append(SourceWizardPage.e(model, "source.wizard.done.open")).append("</a><a class=\"ftmk-btn\" id=\"ftswToExplorer\" target=\"_top\" href=\"")
			.append(SourceWizardPage.esc(pDone.explorerURI)).append("\">").append(SourceWizardPage.e(model, "source.wizard.done.explorer")).append("</a><a class=\"ftmk-btn\" id=\"ftswAgain\" target=\"_top\" href=\"")
			.append(SourceWizardPage.esc(pDone.againURI)).append("\">").append(SourceWizardPage.e(model, "source.wizard.done.again")).append("</a></div><h2>")
			.append(SourceWizardPage.e(model, "source.wizard.done.next")).append("</h2><ul><li>").append(SourceWizardPage.e(model, "source.wizard.done.next.scan")).append("</li><li>")
			.append(SourceWizardPage.e(model, "source.wizard.done.next.schedule")).append("</li><li>").append(SourceWizardPage.e(model, "source.wizard.done.next.document"))
			.append("</li></ul></div></div>");
		return sb.toString();
	}
}
