package com.on.ebx.catalog.ebx.ui;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.schema.info.SchemaFacetTableRef;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIComponentWriter;
import com.on.ebx.catalog.core.ContextPaths;

/**
 * HTML helpers shared by the record forms and the explorers: escaping, value display through the
 * schema (enumeration labels, foreign-key labels, dates), record links, the null-rate sparkline
 * and the JavaScript that rewires links to the current perspective. Everything is package-private
 * and static: nothing here may be read from a nested class through a synthetic accessor.
 */
final class FormHtml
{
	static final String STYLESHEET = "catalog/record-form.css";
	static final String VERSION = "?v=15";
	/**
	 * sessionStorage key prefix: where a record was opened from (an explorer page), to return there on Close. The real key is
	 * {@code ftdcOrigin:<user>} ({@link BrowserStorage}, {@code user-storage.js}).
	 */
	static final String ORIGIN_KEY = "ftdcOrigin";

	private FormHtml()
	{
	}

	static String esc(final String pText)
	{
		return MarketplaceUserService.escape(pText);
	}

	/**
	 * The value of a field, or null when the record's table has no such field. The layouts, the related
	 * tabs and the hero read a few fields generically (url, id, status, driftFlag): EBX throws a
	 * PathAccessException for a path the table does not define, which blanked every Source, Job, Alert,
	 * AccessRequest, GlossaryTerm and DataProduct record (found live 2026-09-13).
	 */
	static Object value(final Adaptation pRecord, final Path pPath)
	{
		if (pRecord == null || pPath == null) return null;
		final SchemaNode node = pRecord.getSchemaNode();
		if (node == null || node.getNode(pPath) == null) return null;
		// rule of 2026-10-14: inside a screen (FieldAccess installed), a field EBX hides from the reader reads as empty
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		if (access != null && access.hidden(pRecord, pPath)) return null;
		return pRecord.get(pPath);
	}

	/** {@link #value} as a string (null when absent or hidden), for the places that read {@code getString}. */
	static String str(final Adaptation pRecord, final Path pPath)
	{
		final Object value = FormHtml.value(pRecord, pPath);
		return value == null ? null : String.valueOf(value);
	}

	static String text(final Adaptation pRecord, final Path pPath)
	{
		if (pRecord == null) return "";
		final Object value = FormHtml.value(pRecord, pPath);
		return value == null ? "" : String.valueOf(value);
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		return MarketplaceUserService.rows(pRequest);
	}

	static String fallback(final String pValue, final String pFallback)
	{
		return MarketplaceUserService.fallback(pValue, pFallback);
	}

	static int number(final Object pValue)
	{
		return MarketplaceUserService.number(pValue);
	}

	static String quote(final String pValue)
	{
		return "'" + pValue.replace("'", "''") + "'";
	}

	/** {@code ./id=12}, {@code ./code='X'} or {@code date-equal(./day,'2026-10-06')} (several keys joined with {@code and}). */
	static String predicate(final Adaptation pRecord)
	{
		final AdaptationTable table = pRecord.getContainerTable();
		final Path[] keys = table.getPrimaryKeySpec();
		final StringBuilder sb = new StringBuilder();
		for (final Path key : keys)
		{
			final Object value = pRecord.get(key);
			if (sb.length() > 0) sb.append(" and ");
			// getPrimaryKeySpec() answers "/id": a workspaceDisplay predicate needs "./id"
			// ("Unrecognized path: /id" otherwise, found live 2026-09-13 opening an asset from the explorer)
			final String path = key.format();
			final String field = path.startsWith("./") ? path : path.startsWith("/") ? "." + path : "./" + path;
			if (value instanceof Number) sb.append(field).append('=').append(value);
			// a date in a key (ProfileSnapshot: column, profileDate, audit D-07): EBX XPath compares dates with date-equal()
			else if (value instanceof java.util.Date)
				sb.append("date-equal(").append(field).append(",'").append(com.on.ebx.catalog.core.CatalogKeys.day((java.util.Date) value)).append("')");
			else sb.append(field).append('=').append(FormHtml.quote(String.valueOf(value)));
		}
		return sb.toString();
	}

	static String tableURI(final Adaptation pDataset, final Path pTable)
	{
		return MarketplaceUserService.EBX_UI_BASE_URI + "ui/advanced/data/" + MarketplaceUserService.pathSegment(pDataset.getHome().getKey().format()) + "/"
			+ MarketplaceUserService.pathSegment(pDataset.getAdaptationName().getStringName()) + pTable.format();
	}

	/**
	 * 2026-12-03: the creation form of a table, prefilled by an XPath predicate on it ({@code ./source='X' and ./kind='Y'}):
	 * EBX's {@code @creation} service reads the predicate's equalities as the new record's first values. Same perspective
	 * rewriting as {@link #tableURI} (an /ui/advanced/data/ link).
	 */
	static String creationURI(final Adaptation pDataset, final Path pTable, final String pPredicate)
	{
		final String base = MarketplaceUserService.appendQuery(FormHtml.tableURI(pDataset, pTable), "service=" + MarketplaceUserService.queryValue("@creation"));
		return pPredicate == null || pPredicate.isEmpty() ? base : MarketplaceUserService.appendQuery(base, "predicate=" + MarketplaceUserService.queryValue(pPredicate));
	}

	static String recordURI(final Adaptation pRecord)
	{
		final String base = FormHtml.tableURI(pRecord.getContainer(), pRecord.getContainerTable().getTablePath());
		return MarketplaceUserService.appendQuery(base, "workspaceDisplay=" + MarketplaceUserService.queryValue("record:" + FormHtml.predicate(pRecord)));
	}

	static String link(final Adaptation pRecord, final String pText)
	{
		return "<a href=\"" + FormHtml.esc(FormHtml.recordURI(pRecord)) + "\" target=\"_top\">" + FormHtml.esc(pText) + "</a>";
	}

	/** The linked record of a foreign key, or null. */
	static Adaptation linked(final Adaptation pRecord, final Path pPath)
	{
		if (pRecord == null) return null;
		final SchemaNode node = pRecord.getSchemaNode().getNode(pPath);
		if (node == null) return null;
		final SchemaFacetTableRef ref = node.getFacetOnTableReference();
		if (ref == null || node.getMaxOccurs() != 1) return null;
		// second pass of 2026-10-14: inside a screen, a foreign key hidden from the reader links to nothing, nor does a target they may not read
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		if (access != null && access.hidden(pRecord, pPath)) return null;
		try
		{
			final Adaptation target = ref.getLinkedRecord(pRecord);
			return target == null || access == null || access.readable(target) ? target : null;
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/**
	 * A record by primary key, or null when absent or, inside a screen ({@link com.on.ebx.catalog.ebx.FieldAccess#current}),
	 * when the reader may not read it (second pass of 2026-10-14: a key read from another record never opens a hidden one).
	 */
	static Adaptation lookup(final Adaptation pDataset, final Path pTable, final String pKey)
	{
		if (pDataset == null || pKey == null || pKey.isEmpty() || pDataset.getSchemaNode().getNode(pTable) == null) return null;
		try
		{
			final Adaptation found = pDataset.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey));
			final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
			return found == null || access == null || access.readable(found) ? found : null;
		}
		catch (final RuntimeException unknown)
		{
			return null;
		}
	}

	/**
	 * Inside a screen, the suggestions (tag or term) of {@code pRows} the reader may read, whose column field is visible on them
	 * and whose column they may read; every row outside a screen. A review never shows, counts or decides a suggestion on a
	 * column EBX hides from its reviewer.
	 */
	static List<Adaptation> readableSuggestions(final List<Adaptation> pRows, final Path pColumnField)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		if (access == null || !access.active() || pRows == null) return pRows;
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final Adaptation s : pRows)
		{
			if (!access.readable(s) || access.hidden(s, pColumnField)) continue;
			final Object column = s.get(pColumnField);
			if (column != null && FormHtml.lookup(s.getContainer(), CatalogPaths.COLUMN, String.valueOf(column)) == null) continue;
			out.add(s);
		}
		return out;
	}

	static String label(final Adaptation pRecord, final Locale pLocale)
	{
		if (pRecord == null) return "";
		try
		{
			return pRecord.getLabel(pLocale);
		}
		catch (final RuntimeException ex)
		{
			return pRecord.getOccurrencePrimaryKey().format();
		}
	}

	/**
	 * A value as HTML: enumeration label, linked foreign-key label(s), formatted date, check mark
	 * for a boolean, raw text otherwise.
	 */
	static String display(final Adaptation pRecord, final Path pPath, final Locale pLocale)
	{
		if (pRecord == null) return "";
		final SchemaNode node = pRecord.getSchemaNode().getNode(pPath);
		final Object value = FormHtml.value(pRecord, pPath);
		if (node == null || value == null) return "";
		if (value instanceof List)
		{
			final StringBuilder sb = new StringBuilder();
			for (final Object item : (List<?>) value)
			{
				if (sb.length() > 0) sb.append(", ");
				sb.append(FormHtml.displayOne(pRecord, node, item, pLocale));
			}
			return sb.toString();
		}
		return FormHtml.displayOne(pRecord, node, value, pLocale);
	}

	/** True for the title and the message of an alert, the two fields that hold a coded text. */
	static boolean isAlertText(final SchemaNode pNode)
	{
		if (pNode == null) return false;
		final String path = pNode.getPathInSchema().format();
		final String table = CatalogPaths.ALERT.format() + "/";
		return path.equals(table + CatalogPaths.Alert.TITLE.format().substring(2)) || path.equals(table + CatalogPaths.Alert.MESSAGE.format().substring(2));
	}

	static String displayOne(final Adaptation pRecord, final SchemaNode pNode, final Object pValue, final Locale pLocale)
	{
		if (pValue instanceof Boolean) return ((Boolean) pValue).booleanValue() ? "&#10003;" : "&#8212;";
		if (pValue instanceof Date) return FormHtml.esc(FormHtml.date((Date) pValue, pLocale));
		// L7b (D2-12): the title and message of an alert are stored as a code + arguments; every form, list and panel reads them rendered
		if (pValue instanceof String && FormHtml.isAlertText(pNode)) return FormHtml.esc(com.on.ebx.catalog.ebx.CatalogAlerts.render((String) pValue, pLocale));
		final SchemaFacetTableRef ref = pNode.getFacetOnTableReference();
		if (ref != null)
		{
			try
			{
				final AdaptationTable table = ref.getTable(pRecord.createValueContext());
				final Adaptation target = table == null ? null : table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(String.valueOf(pValue)));
				// a target record the reader may not read is shown by its key only (the key is the visible value of this field)
				final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
				if (target != null && (access == null || access.readable(target))) return FormHtml.link(target, FormHtml.label(target, pLocale));
			}
			catch (final RuntimeException ex)
			{
				// fall through: raw key
			}
			return FormHtml.esc(String.valueOf(pValue));
		}
		try
		{
			return FormHtml.esc(pNode.displayOccurrence(pValue, true, pRecord.createValueContext(), pLocale));
		}
		catch (final RuntimeException ex)
		{
			return FormHtml.esc(String.valueOf(pValue));
		}
	}

	static String date(final Date pDate, final Locale pLocale)
	{
		return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, pLocale == null ? Locale.ENGLISH : pLocale).format(pDate);
	}

	static String pct(final double pRate)
	{
		return new java.math.BigDecimal(pRate * 100).setScale(1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " %";
	}

	static String chip(final String pClass, final String pText)
	{
		return pText == null || pText.isEmpty() ? "" : "<span class=\"ftdc-chip " + pClass + "\">" + FormHtml.esc(pText) + "</span>";
	}

	/** Enumeration chip: label from the schema, CSS class from the raw value ({@code ftdc-v-status-active}). */
	static String enumChip(final Adaptation pRecord, final Path pPath, final Locale pLocale)
	{
		if (pRecord == null) return "";
		final Object value = FormHtml.value(pRecord, pPath);
		if (value == null) return "";
		final String raw = String.valueOf(value).toLowerCase(Locale.ENGLISH);
		final String field = pPath.getLastStep().format().toLowerCase(Locale.ENGLISH);
		if (value instanceof Boolean)
		{
			final SchemaNode node = pRecord.getSchemaNode().getNode(pPath);
			final String label = node == null ? field : node.getLabel(pLocale);
			return FormHtml.chip("ftdc-v-" + field + "-" + raw, ((Boolean) value).booleanValue() ? label : "");
		}
		return FormHtml.chip("ftdc-v-" + field + "-" + raw.replaceAll("[^a-z0-9]", "_"), FormHtml.stripTags(FormHtml.display(pRecord, pPath, pLocale)));
	}

	static String stripTags(final String pHtml)
	{
		return pHtml.replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
	}

	static String trustBadge(final int pScore, final String pLabel)
	{
		final String level = pScore >= 75 ? "high" : pScore >= 50 ? "mid" : "low";
		return "<span class=\"ftdc-trust ftdc-trust-" + level + "\"><i></i>" + pScore + " <small>" + FormHtml.esc(pLabel) + "</small></span>";
	}

	/**
	 * Inline SVG: null rate per daily snapshot (bars, oldest left, drift days in amber). Empty when
	 * there is fewer than two snapshots.
	 */
	static String sparkline(final List<Adaptation> pHistory, final Locale pLocale)
	{
		if (pHistory == null || pHistory.size() < 2)
		{
			return "";
		}
		final int w = 4, gap = 2, h = 18;
		final String title = Messages.get(FormHtml.class, pLocale, "assetForm.col.sparkline", Integer.valueOf(pHistory.size()));
		final StringBuilder svg = new StringBuilder("<svg class=\"ftas-spark\" width=\"").append(pHistory.size() * (w + gap)).append("\" height=\"").append(h + 2)
			.append("\" viewBox=\"0 0 ").append(pHistory.size() * (w + gap)).append(' ').append(h + 2).append("\" role=\"img\" aria-label=\"").append(FormHtml.esc(title))
			.append("\"><title>").append(FormHtml.esc(title)).append(": ").append(FormHtml.esc(FormHtml.text(pHistory.get(0), CatalogPaths.ProfileSnapshot.PROFILE_DATE)))
			.append(" → ").append(FormHtml.esc(FormHtml.text(pHistory.get(pHistory.size() - 1), CatalogPaths.ProfileSnapshot.PROFILE_DATE))).append("</title>");
		int x = 0;
		for (final Adaptation s : pHistory)
		{
			final Object rate = FormHtml.value(s, CatalogPaths.ProfileSnapshot.NULL_RATE);
			final double r = rate instanceof Number ? Math.max(0d, Math.min(1d, ((Number) rate).doubleValue())) : 0d;
			final int bar = Math.max(1, (int) Math.round(r * h));
			final boolean drift = Boolean.TRUE.equals(FormHtml.value(s, CatalogPaths.ProfileSnapshot.DRIFT_FLAG));
			svg.append("<rect x=\"").append(x).append("\" y=\"").append(h + 1 - bar).append("\" width=\"").append(w).append("\" height=\"").append(bar)
				.append(drift ? "\" style=\"fill:var(--ftdc-warning,#b54708)" : "\" class=\"ftas-spark-bar").append("\"><title>").append(FormHtml.esc(FormHtml.text(s, CatalogPaths.ProfileSnapshot.PROFILE_DATE)))
				.append(": ").append(FormHtml.pct(r)).append(drift ? " — " + FormHtml.esc(FormHtml.text(s, CatalogPaths.ProfileSnapshot.DRIFT_REASON)) : "").append("</title></rect>");
			x += w + gap;
		}
		return svg.append("</svg><div class=\"small muted\">").append(FormHtml.esc(Messages.get(FormHtml.class, pLocale, "assetForm.col.sparkLegend"))).append("</div>").toString();
	}

	/** Last {@code pMax} snapshots of a column, oldest first. */
	static List<Adaptation> history(final Adaptation pDataset, final String pColumnId, final int pMax, final com.orchestranetworks.service.Session pReader)
	{
		final Request snapshots = ExplorerReads.of(pDataset.getTable(CatalogPaths.PROFILE_SNAPSHOT), pReader);
		snapshots.setXPathFilter("./column=" + FormHtml.quote(pColumnId));
		final com.onwbp.adaptation.RequestSortCriteria byDate = new com.onwbp.adaptation.RequestSortCriteria();
		byDate.add(CatalogPaths.ProfileSnapshot.PROFILE_DATE, true);
		snapshots.setSortCriteria(byDate);
		final List<Adaptation> h = new ArrayList<Adaptation>();
		for (final Adaptation s : FormHtml.rows(snapshots))
		{
			h.add(s);
			if (h.size() > pMax) h.remove(0);
		}
		return h;
	}

	/**
	 * Inside a work item the page sits in the workflow's own frame: a link aimed at {@code _top} would replace the
	 * whole EBX window and lose the task (Done / Later). There every such link opens in a new tab instead.
	 */
	static final String WORKFLOW_LINKS_JS = "(function(){document.querySelectorAll('a[target=_top]').forEach(function(a){a.setAttribute('target','_blank');a.setAttribute('rel','noopener');});})();";

	/** True when the session runs inside a workflow work item. */
	static boolean inWorkflow(final Session pSession)
	{
		try
		{
			return pSession != null && pSession.getInteraction(true) != null;
		}
		catch (final RuntimeException ex)
		{
			return false;
		}
	}

	/** Audit D-26: the perspective's colours ({@link ThemeTokens}), then {@link #head(UIComponentWriter, Session)}. */
	static void head(final UIComponentWriter pWriter, final com.orchestranetworks.ui.form.UIFormContext pContext)
	{
		pWriter.add(ThemeTokens.style(pContext));
		FormHtml.head(pWriter, pContext.getSession());
	}

	/** {@link #head(UIComponentWriter)}, and inside a work item the links kept in the workflow's frame. */
	static void head(final UIComponentWriter pWriter, final Session pSession)
	{
		pWriter.addJS_cr(BrowserStorage.open(pSession));
		FormHtml.head(pWriter, BrowserStorage.userId(pSession));
		if (FormHtml.inWorkflow(pSession))
		{
			pWriter.addJS_cr(FormHtml.WORKFLOW_LINKS_JS);
		}
	}

	/** Stylesheet + the perspective link rewriting, once per document; the helper {@code ftdcStore} must already be on the page. */
	private static void head(final UIComponentWriter pWriter, final String pUser)
	{
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, FormHtml.STYLESHEET)).add(FormHtml.VERSION).add("\"/>");
		pWriter.addJS_cr(FormHtml.perspectiveLinks(pUser));
	}

	/**
	 * A service opened on a full ebx-ui page (the Connectors run screen of "Re-profile this table", a flow's
	 * Run) has no Close button: EBX has nowhere to close to. Clicking such a link keeps the current page in
	 * sessionStorage, where the service's own Back button finds it. The key is {@code ftServiceReturn:<encoded user id>}
	 * (the key prefix is shared with the ebx-connectors module, which reads it).
	 */
	static final String SERVICE_RETURN_KEY = "ftServiceReturn";

	static String serviceReturnJs(final String pUser)
	{
		return "(function(){var S=" + BrowserStorage.store(pUser) + ";document.querySelectorAll('a[target=_top][href*=\"service=\"]').forEach(function(a){if(a.dataset.ftdcReturn)return;a.dataset.ftdcReturn='1';"
			+ "a.addEventListener('click',function(){S.set('session','" + FormHtml.SERVICE_RETURN_KEY + "','',{url:window.top.location.href,link:a.getAttribute('href')});});});})();";
	}

	/**
	 * Links written as /ebx-ui/ui/advanced/data/... are rewritten to the perspective the page runs in (no Java API tells which).
	 * So are the service links written as /ebx-ui/ui-node/data/...?serviceParams=... (SourcePanes.runURI): ui-node has no
	 * perspective menu, and ui/custom accepts serviceParams too (measured 2026-09-14). Other ui-node links are left alone.
	 */
	static String perspectiveLinks(final String pUser)
	{
		return FormHtml.serviceReturnJs(pUser) + FormHtml.PERSPECTIVE_REWRITE_JS;
	}

	/**
	 * {@link #perspectiveLinks(String)} for a screen that does not open the user's browser store itself (the review pages):
	 * the store first, since the service-return part calls it. Without it, a link of the page written as
	 * /ebx-ui/ui/advanced/data/... ("Back to the asset", a column, a term) left the perspective for the advanced UI.
	 */
	static String perspectiveLinks(final Session pSession)
	{
		return BrowserStorage.open(pSession) + "\n" + FormHtml.perspectiveLinks(BrowserStorage.userId(pSession));
	}

	/**
	 * For a service opened by a {@code target=_top} link of a catalog form (Classify columns… on the asset form): such a link
	 * is a ui-node URL, so the service runs outside the perspective, and its own links (Back to the asset, a column) would land
	 * in the advanced UI. When the stored return ({@link #serviceReturnJs}) was written by a click on THIS service's link
	 * ({@code pOwnUri}), the links marked {@code data-ftdc-back} go back to the exact page the user came from, and the
	 * /ui/advanced/data/ links of the page go to that page's perspective. Needs {@link BrowserStorage#open(Session)} first.
	 */
	static String serviceBackJs(final String pUser, final String pOwnUri)
	{
		return "(function(){var S=" + BrowserStorage.store(pUser) + ",st=S.get('session','" + FormHtml.SERVICE_RETURN_KEY + "'),top=window.top;"
			+ "if(!st||!st.url||!st.link)return;var me,l,t;try{me=new URL('" + MarketplaceUserService.js(pOwnUri) + "',top.location.origin);"
			+ "l=new URL(st.link,top.location.origin);t=new URL(st.url,top.location.origin);}catch(e){return;}"
			+ "if(l.pathname+l.search!==me.pathname+me.search||t.origin!==top.location.origin||t.pathname.indexOf('" + MarketplaceUserService.js(ContextPaths.ui()) + "')!==0)return;"
			+ "document.querySelectorAll('a[data-ftdc-back]').forEach(function(a){a.setAttribute('href',t.href);});"
			+ "var m=/\\/ui\\/custom\\/([^\\/]+)\\//.exec(t.pathname);if(!m)return;var o='/ui/advanced/data/',n='/ui/custom/'+m[1]+'/data/';"
			+ "document.querySelectorAll('a[href*=\"'+o+'\"]').forEach(function(a){if(a.hasAttribute('data-ftdc-back'))return;a.setAttribute('href',a.getAttribute('href').split(o).join(n));});})();";
	}

	private static final String PERSPECTIVE_REWRITE_JS = "(function(){var m=/\\/ui\\/custom\\/([^\\/]+)\\//.exec(window.top.location.pathname);if(!m)return;"
		+ "var n='/ui/custom/'+m[1]+'/data/';"
		+ "[['/ui/advanced/data/',''],['/ui-node/data/','serviceParams=']].forEach(function(r){var o=r[0];"
		+ "document.querySelectorAll('a[href*=\"'+o+'\"]').forEach(function(a){var h=a.getAttribute('href');if(a.dataset.ftdcRewritten||(r[1]&&h.indexOf(r[1])<0))return;a.dataset.ftdcRewritten='1';a.setAttribute('href',h.split(o).join(n));});});})();";

	/**
	 * When the record was opened from an explorer page (sessionStorage set by the card), the
	 * form's Close button goes back to that page instead of the native table view.
	 */
	static void contextualReturn(final UIComponentWriter pWriter, final Session pSession, final Adaptation pRecord)
	{
		if (pRecord == null) return;
		final String table = pRecord.getContainerTable().getTablePath().format();
		FormHtml.contextualReturn(pWriter, pSession, table + "|" + pRecord.getOccurrencePrimaryKey().format(), table + FormHtml.NEW_ORIGIN);
	}

	/** Origin suffix of a creation form opened from an explorer ("New data product"): {@code <table path>|new}. */
	static final String NEW_ORIGIN = "|new";

	/**
	 * Same, by origin ids: {@code pId} is the record's (or {@code <table>|new} on a creation form, {@code pAlsoId} null), {@code pAlsoId}
	 * a second accepted id, so that a record just created from an explorer still closes back to it after its first save.
	 * <p>
	 * Close goes straight back. Save and close is turned into a plain Save flagged {@code closeAfterSave} in the stored
	 * origin: EBX's own Save and close always lands on the native table. When the form comes back from that save, it goes
	 * back to the origin if the save went through (an existing record, no error in the form header or on a field); a
	 * creation form still open, or an error shown, clears the flag and the user stays on the form.
	 */
	static void contextualReturn(final UIComponentWriter pWriter, final Session pSession, final String pId, final String pAlsoId)
	{
		final String key = MarketplaceUserService.js(pId);
		final String also = MarketplaceUserService.js(pAlsoId == null ? pId : pAlsoId);
		final boolean creating = pAlsoId == null && pId.endsWith(FormHtml.NEW_ORIGIN);
		pWriter.addJS_cr("(function(){if(document.documentElement.dataset.ftdcReturnBound)return;"
			+ "var S=" + BrowserStorage.store(BrowserStorage.userId(pSession)) + ",key='" + FormHtml.ORIGIN_KEY + "',topWindow=window.top,state=S.get('session',key);"
			+ "if(!state||(state.id!=='" + key + "'&&state.id!=='" + also + "')||!state.url)return;var target;try{target=new URL(state.url,topWindow.location.origin);}catch(e){S.remove('session',key);return;}"
			+ "if(target.origin!==topWindow.location.origin||target.pathname.indexOf('" + ContextPaths.ui() + "')!==0)return;"
			+ "document.documentElement.dataset.ftdcReturnBound='true';var creating=" + creating + ";"
			+ "function keep(){S.set('session',key,'',state);}"
			+ "function back(){S.remove('session',key);topWindow.location.href=target.href;}"
			+ "function failed(){return !!document.querySelector('.ebx_WorkspaceFormHeaderValidationMessages .ebx_Error,.ebx_FieldInError');}"
			+ "function bind(){var bar=document.querySelector('.ebx_ActionsBack');if(!bar)return false;"
			+ "var buttons=bar.querySelectorAll('button[type=button]');if(!buttons.length)return false;"
			+ "if(state.closeAfterSave){if(!creating&&!failed()){back();return true;}state.closeAfterSave=false;keep();}"
			+ "var close=buttons[buttons.length-1];close.addEventListener('click',function(event){"
			+ "event.preventDefault();event.stopImmediatePropagation();back();},true);"
			+ "var save=bar.querySelector('button[value=submitRecordForm]'),saveClose=bar.querySelector('button[value=submitRecordFormAndClose]');"
			+ "if(save&&saveClose)saveClose.addEventListener('click',function(event){event.preventDefault();event.stopImmediatePropagation();state.closeAfterSave=true;keep();save.click();},true);"
			+ "return true;}"
			+ "if(!bind()){var observer=new MutationObserver(function(){if(bind())observer.disconnect();});"
			+ "observer.observe(document.documentElement,{childList:true,subtree:true});}})();");
	}
}
