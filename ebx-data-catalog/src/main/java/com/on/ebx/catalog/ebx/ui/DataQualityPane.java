package com.on.ebx.catalog.ebx.ui;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.ContextPaths;
import com.on.ebx.catalog.ebx.DQEngine;
import com.on.ebx.catalog.ebx.FieldAccess;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.UIComponentWriter;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * Data quality (2026-11-25): the "Data quality" tab of a column, an asset, a glossary term, a domain, a data product and a scorecard.
 *
 * <p>The Data quality tab: the overall score against its rules, the latest score per dimension,
 * the rules against target (good / acceptable / bad / not run), and every rule with its dimension, criticality, how it
 * was measured, score and trend, failed rows and last run. Beyond it: for an EBX table the failing records of the latest
 * run link to the records themselves, so a steward fixes the data in one click.</p>
 *
 * <p>2026-12-01: EBX writes every tab of a form when the record opens, so this pane is bounded and reads as its
 * reader. Every table is read through {@link ExplorerReads} under the reader's session and every field through {@link FormHtml#value}
 * (a field EBX hides reads as empty); a linked record goes through {@link FormHtml#linked}. The rules of a domain, a term, a product or
 * a scorecard are found in requests of {@link ListWindow#CHUNK} keys, never one request per asset or column; at most {@link #RULES_MAX}
 * rules are read and {@link #RULES_SHOWN} drawn (one request on the runs each, for the sparkline and the failing records); the failing
 * records are listed for the first {@link #FAILING_RULES} rules that have some, after {@link DQEngine#readableTable} said the reader may
 * read their table. Histories are read newest first and limited by the engine.</p>
 */
public final class DataQualityPane implements UIFormPane
{
	private static final ObjectMapper JSON = new ObjectMapper();
	/** Failing records listed under one rule. */
	static final int FAILING_SHOWN = 10;
	/** Rules read for the figures of the tab. */
	static final int RULES_MAX = 1000;
	/** Rules drawn: each costs one request on its runs. */
	static final int RULES_SHOWN = 50;
	/** Rules whose failing records are listed: each costs up to {@link #FAILING_SHOWN} reads in the business table. */
	static final int FAILING_RULES = 10;
	/** Assets of a domain, columns of a term, members of a product read to find their rules. */
	static final int PARENTS_MAX = 1000;
	static final int HISTORY_DAYS = 90;
	static final int READINGS_SHOWN = 60;
	static final int SPARK_RUNS = 12;
	static final int TICKETS_SHOWN = 200;
	static final int GATE_CHECKS_SHOWN = 5;

	/** The rules of a record, as far as they were read. */
	static final class Rules
	{
		final List<Adaptation> list = new ArrayList<Adaptation>();
		/** There are more rules than {@link #RULES_MAX}. */
		boolean cut;
		/** The record has more assets or columns than {@link #PARENTS_MAX}: the rules of the first ones only. */
		boolean parentsCut;
	}

	/** The element the content is loaded into, and the request parameters that name the record. */
	static final String LAZY_ID = "ftdqLazy", PARAM_TABLE = "ftdqTable", PARAM_KEY = "ftdqKey";

	/**
	 * 2026-12-01: computed only when asked. EBX writes every tab of a form when the record opens; this pane used to read the rules, their
	 * runs, the tickets, the watch and the gate of the record at each opening, clicked or not. It now writes an empty box and a script:
	 * the content ({@link #content}) is asked from {@link DataQualityAjax} the first time the tab is shown, and never for a reader who
	 * does not open it.
	 */
	@Override
	public void writePane(final UIFormPaneWriter w, final UIFormContext pContext)
	{
		DQText.set(pContext.getSession() == null ? null : pContext.getSession().getLocale());
		try
		{
			FormHtml.head(w, pContext.getSession());
			final Adaptation record = pContext.getCurrentRecord();
			if (record == null || pContext.isCreatingRecord())
			{
				w.add("<div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("dq.saveFirst")) + "</div>");
				return;
			}
			final Map<String, String> parameters = new LinkedHashMap<String, String>();
			parameters.put(DataQualityPane.PARAM_TABLE, record.getContainerTable().getTablePath().format());
			parameters.put(DataQualityPane.PARAM_KEY, record.getOccurrencePrimaryKey().format());
			w.add(DataQualityPane.STYLE);
			w.add("<div id=\"" + DataQualityPane.LAZY_ID + "\" data-url=\"" + FormHtml.esc(w.getURLForAjaxComponent(DataQualityAjax.ADDRESS, parameters))
				+ "\"><div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("dq.lazy.loading")) + "</div></div>");
			w.addJS_cr(DataQualityPane.lazyScript(DQText.t("dq.lazy.failed"), DQText.t("dq.lazy.retry"),
				FormHtml.perspectiveLinks(BrowserStorage.userId(pContext.getSession()))));
		}
		finally
		{
			DQText.clear();
		}
	}

	/**
	 * The script of the empty box: it waits until the box is shown (EBX keeps the tabs that are not open in the page, hidden), asks the
	 * content once through EBX's own AJAX handler, puts it in the box and rewrites its links into the perspective like the links of the
	 * rest of the form. A failed request leaves a line and a link to ask again.
	 */
	static String lazyScript(final String pFailed, final String pRetry, final String pRewriteLinks)
	{
		return "(function(){var box=document.getElementById('" + DataQualityPane.LAZY_ID + "');if(!box||box.dataset.ftdqWired)return;box.dataset.ftdqWired='1';"
			+ "function shown(){return box.offsetParent!==null&&getComputedStyle(box).visibility!=='hidden';}"
			+ "function links(){try{" + pRewriteLinks + "}catch(e){}}"
			+ "function failed(){box.dataset.ftdqState='';box.textContent='';var d=document.createElement('div');d.className='ftas-empty';d.appendChild(document.createTextNode("
			+ DataQualityPane.js(pFailed) + "+' '));var a=document.createElement('a');a.setAttribute('href','#');a.appendChild(document.createTextNode(" + DataQualityPane.js(pRetry)
			+ "));a.addEventListener('click',function(e){e.preventDefault();load();});d.appendChild(a);box.appendChild(d);}"
			+ "function load(){if(box.dataset.ftdqState)return;box.dataset.ftdqState='asked';try{var h=new EBX_AJAXResponseHandler();"
			+ "h.handleAjaxResponseSuccess=function(c){box.dataset.ftdqState='loaded';box.innerHTML=c;links();};"
			+ "h.handleAjaxResponseFailed=function(){failed();};h.sendRequest(box.dataset.url);}catch(e){failed();}}"
			+ "var t=setInterval(function(){if(!document.body.contains(box)){clearInterval(t);return;}if(shown()){clearInterval(t);load();}},300);})();";
	}

	/** A text as a JavaScript string literal. */
	static String js(final String pText)
	{
		final StringBuilder b = new StringBuilder("'");
		for (final char c : (pText == null ? "" : pText).toCharArray())
		{
			if (c == '\'' || c == '\\')
			{
				b.append('\\').append(c);
			}
			else if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == 0x2028 || c == 0x2029)
			{
				b.append(String.format("\\u%04x", Integer.valueOf(c)));
			}
			else
			{
				b.append(c);
			}
		}
		return b.append('\'').toString();
	}

	/** The tab itself: everything it shows of {@code record}, read as {@code session}. Called by {@link DataQualityAjax}, when asked. */
	static void content(final UIComponentWriter w, final Adaptation record, final Session session)
	{
		final Adaptation dataset = record.getContainer();
		final Path table = record.getContainerTable().getTablePath();
		final Rules found = DataQualityPane.rules(dataset, table, record, session);
		final List<Adaptation> rules = found.list;
		// worst first: what needs a steward comes before the rules that pass (the rank and the score of each rule are read once, not at
		// every comparison of the sort)
		final Map<Adaptation, Object[]> order = new java.util.IdentityHashMap<Adaptation, Object[]>();
		for (final Adaptation r : rules)
		{
			order.put(r, new Object[] { Integer.valueOf(DataQualityPane.rank(r)), DataQualityPane.decimal(r, DQRuleOccurrence.SCORE) });
		}
		java.util.Collections.sort(rules, new java.util.Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				final Object[] ka = order.get(a), kb = order.get(b);
				final int r = ((Integer) ka[0]).intValue() - ((Integer) kb[0]).intValue();
				if (r != 0)
				{
					return r;
				}
				final BigDecimal sa = (BigDecimal) ka[1], sb = (BigDecimal) kb[1];
				return sa == null ? (sb == null ? 0 : 1) : sb == null ? -1 : sa.compareTo(sb);
			}
		});
		w.add("<div class=\"ftdq\">");
		final BigDecimal score = DataQualityPane.decimal(record, CatalogPaths.Column.DQ_SCORE);
		final String status = FormHtml.str(record, CatalogPaths.Column.DQ_STATUS);
		final Object updatedValue = FormHtml.value(record, CatalogPaths.Column.DQ_UPDATED_AT);
		final Date updated = updatedValue instanceof Date ? (Date) updatedValue : null;
		// header: overall score + rules against target
		int good = 0, acceptable = 0, bad = 0, notRun = 0;
		for (final Adaptation r : rules)
		{
			if (Boolean.FALSE.equals(FormHtml.value(r, DQRuleOccurrence.ENABLED)))
			{
				continue;
			}
			final String s = FormHtml.str(r, DQRuleOccurrence.STATUS);
			if ("GOOD".equals(s))
			{
				good++;
			}
			else if ("ACCEPTABLE".equals(s))
			{
				acceptable++;
			}
			else if ("BAD".equals(s) || "ERROR".equals(s))
			{
				bad++;
			}
			else
			{
				notRun++;
			}
		}
		w.add("<div class=\"ftdq-head\">");
		w.add("<div class=\"ftdq-ring " + DataQualityPane.tone(status) + "\"><div class=\"ftdq-num\">" + (score == null ? "&mdash;" : DataQualityPane.pct(score))
			+ "</div><div class=\"ftdq-sub\">" + FormHtml.esc(DQText.t("dq.qualityScore")) + "</div></div>");
		w.add("<div class=\"ftdq-headtext\"><div class=\"ftdq-title\">" + FormHtml.esc(DataQualityPane.headline(status, rules.size())) + "</div>");
		w.add("<div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.ruleCount", Integer.valueOf(rules.size())))
			+ (updated == null ? "" : " &middot; " + FormHtml.esc(DQText.t("dq.updated", DataQualityPane.date(updated)))) + " &middot; " + FormHtml.esc(DQText.t("dq.weighted")) + "</div>");
		w.add("<div class=\"ftdq-against\">"
			+ DataQualityPane.pill("good", good, DQText.t("dq.pill.good")) + DataQualityPane.pill("acceptable", acceptable, DQText.t("dq.pill.acceptable"))
			+ DataQualityPane.pill("bad", bad, DQText.t("dq.pill.bad")) + DataQualityPane.pill("none", notRun, DQText.t("dq.pill.notRun")) + "</div></div>");
		// round 2: the score over time
		final List<Object[]> history = DataQualityPane.history(dataset, DataQualityPane.scope(table), record.getOccurrencePrimaryKey().format(), session);
		w.add("<div class=\"ftdq-trendbox\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("dq.scoreOverTime")) + "</div>" + DQCharts.trend(history, null, null, 420, 132) + "</div></div>");
		if (found.cut)
		{
			w.add("<div class=\"ftdq-muted ftdq-note\">" + FormHtml.esc(DQText.t("dq.rules.cut", Integer.valueOf(DataQualityPane.RULES_MAX))) + "</div>");
		}
		if (found.parentsCut)
		{
			w.add("<div class=\"ftdq-muted ftdq-note\">" + FormHtml.esc(DQText.t("dq.rules.parentsCut", Integer.valueOf(DataQualityPane.PARENTS_MAX))) + "</div>");
		}
		// dimensions
		final Map<String, BigDecimal> dims = DataQualityPane.dimensions(FormHtml.str(record, CatalogPaths.Column.DQ_DIMENSIONS));
		final List<String[]> dimensionList = DataQualityPane.dimensionList(dataset, session);
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.byDimension")) + "</div><div class=\"ftdq-dims\">");
		for (final String[] d : dimensionList)
		{
			final BigDecimal v = dims.get(d[0]);
			final int rulesOfDim = DataQualityPane.count(rules, d[0]);
			w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DataQualityPane.dimensionName(d[0], d[1])) + "</div><div class=\"ftdq-dimval " + DataQualityPane.toneOf(v) + "\">"
				+ (v == null ? "&mdash;" : DataQualityPane.pct(v)) + "</div><div class=\"ftdq-bar\"><span class=\"" + DataQualityPane.toneOf(v) + "\" style=\"width:"
				+ (v == null ? 0 : Math.min(100, Math.max(2, v.intValue()))) + "%\"></span></div><div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.ruleCount", Integer.valueOf(rulesOfDim))) + "</div></div>");
		}
		w.add("</div>");
		// round 2: volume and freshness of an asset
		if (table.equals(CatalogPaths.ASSET) && record.getSchemaNode().getNode(CatalogPaths.Asset.OBS_STATUS) != null)
		{
			DataQualityPane.observability(w, dataset, record, session);
		}
		// active metadata: what a pipeline asking before it runs hears now
		if (table.equals(CatalogPaths.ASSET) && record.getSchemaNode().getNode(CatalogPaths.Asset.GATE_MODE) != null)
		{
			DataQualityPane.gate(w, dataset, record, session);
		}
		// round 2: open tickets on these rules
		DataQualityPane.tickets(w, dataset, rules, session);
		// rules
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.rules")) + "</div>");
		if (rules.isEmpty())
		{
			w.add("<div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("dq.noRules")) + "</div>");
		}
		else
		{
			final boolean showColumn = !table.equals(CatalogPaths.COLUMN);
			final Map<String, String> dimensionNames = new LinkedHashMap<String, String>();
			for (final String[] d : dimensionList)
			{
				dimensionNames.put(d[0], DataQualityPane.dimensionName(d[0], d[1]));
			}
			final List<Adaptation> drawn = rules.size() > DataQualityPane.RULES_SHOWN ? rules.subList(0, DataQualityPane.RULES_SHOWN) : rules;
			w.add("<div class=\"ftdq-scroll\"><table class=\"ftdq-table\"><thead><tr><th>" + DataQualityPane.th("dq.col.rule") + "</th>" + (showColumn ? "<th>" + DataQualityPane.th("dq.col.column") + "</th>" : "")
				+ "<th>" + DataQualityPane.th("dq.col.dimension") + "</th><th>" + DataQualityPane.th("dq.col.criticality") + "</th><th>" + DataQualityPane.th("dq.col.measured") + "</th><th class=\"r\">"
				+ DataQualityPane.th("dq.col.score") + "</th><th class=\"r\">" + DataQualityPane.th("dq.col.target") + "</th><th class=\"r\">" + DataQualityPane.th("dq.col.failedRows") + "</th><th>"
				+ DataQualityPane.th("dq.col.status") + "</th><th>" + DataQualityPane.th("dq.col.lastRun") + "</th></tr></thead><tbody>");
			int listed = 0, notListed = 0;
			for (final Adaptation r : drawn)
			{
				final BigDecimal s = DataQualityPane.decimal(r, DQRuleOccurrence.SCORE), prev = DataQualityPane.decimal(r, DQRuleOccurrence.PREVIOUS_SCORE);
				final BigDecimal total = DataQualityPane.decimal(r, DQRuleOccurrence.TOTAL_ROWS), failed = DataQualityPane.decimal(r, DQRuleOccurrence.FAILED_ROWS);
				// the column a rule is on: nothing when the reader may not read it (FormHtml.linked)
				final Adaptation col = showColumn ? FormHtml.linked(r, DQRuleOccurrence.COLUMN) : null;
				final boolean off = Boolean.FALSE.equals(FormHtml.value(r, DQRuleOccurrence.ENABLED));
				final String ruleStatus = FormHtml.str(r, DQRuleOccurrence.STATUS);
				final Object lastRunValue = FormHtml.value(r, DQRuleOccurrence.LAST_RUN_AT);
				final Date lastRun = lastRunValue instanceof Date ? (Date) lastRunValue : null;
				final String criticality = FormHtml.str(r, DQRuleOccurrence.CRITICALITY);
				final Object target = FormHtml.value(r, DQRuleOccurrence.TARGET);
				// one request on the runs of the rule: its last scores (sparkline) and, first of them, its latest run (failing records)
				final List<Adaptation> runs = DataQualityPane.latestRuns(dataset, r, DataQualityPane.SPARK_RUNS, session);
				w.add("<tr" + (off ? " class=\"off\"" : "") + "><td>" + FormHtml.link(r, DataQualityPane.or(FormHtml.str(r, DQRuleOccurrence.NAME), "#" + r.getOccurrencePrimaryKey().format()))
					+ "<div class=\"ftdq-muted\">" + FormHtml.esc(DataQualityPane.origin(FormHtml.str(r, DQRuleOccurrence.ORIGIN))) + (off ? " &middot; " + FormHtml.esc(DQText.t("dq.disabled")) : "") + "</div></td>"
					+ (showColumn ? "<td>" + (col == null ? "" : FormHtml.link(col, DataQualityPane.or(FormHtml.str(col, CatalogPaths.Column.NAME), ""))) + "</td>" : "")
					+ "<td>" + FormHtml.esc(DataQualityPane.dimensionOf(r, dimensionNames)) + "</td>"
					+ "<td><span class=\"ftdq-crit " + FormHtml.esc(String.valueOf(criticality).toLowerCase(Locale.ENGLISH)) + "\">"
					+ FormHtml.esc(DataQualityPane.shown(r, DQRuleOccurrence.CRITICALITY)) + "</span></td>"
					+ "<td>" + FormHtml.esc(DataQualityPane.measured(r)) + "</td>"
					+ "<td class=\"r\"><strong>" + (s == null ? "&mdash;" : DataQualityPane.pct(s)) + "</strong>" + DataQualityPane.trend(s, prev)
					+ "<div>" + DQCharts.spark(DataQualityPane.scores(runs)) + "</div></td>"
					+ "<td class=\"r\">" + (target == null ? "&mdash;" : FormHtml.esc(String.valueOf(target)) + "%") + "</td>"
					+ "<td class=\"r\">" + (total == null ? "&mdash;" : FormHtml.esc(DataQualityPane.num(failed)) + " / " + FormHtml.esc(DataQualityPane.num(total))) + "</td>"
					+ "<td><span class=\"ftdq-st " + DataQualityPane.tone(ruleStatus) + "\">" + FormHtml.esc("NOT_RUN".equals(ruleStatus) && lastRun != null ? DQText.t("dq.notMeasurable") : DataQualityPane.statusLabel(ruleStatus))
					+ "</span></td><td>" + FormHtml.esc(lastRun == null ? DQText.t("dq.never") : DataQualityPane.date(lastRun)) + "</td></tr>");
				final String message = FormHtml.str(r, DQRuleOccurrence.MESSAGE);
				// the failing records: only where some failed, and for the first rules only (each list reads the business table)
				String failing = null;
				if (failed != null && failed.signum() > 0)
				{
					if (listed < DataQualityPane.FAILING_RULES)
					{
						failing = DataQualityPane.failing(dataset, r, runs.isEmpty() ? null : runs.get(0), session);
						if (failing != null)
						{
							listed++;
						}
					}
					else
					{
						notListed++;
					}
				}
				final boolean unmeasured = "NOT_RUN".equals(ruleStatus) && lastRun != null && message != null;
				if (failing != null || "ERROR".equals(ruleStatus) || unmeasured)
				{
					w.add("<tr class=\"ftdq-detail\"><td colspan=\"" + (showColumn ? 10 : 9) + "\">" + (failing == null ? "" : failing)
						+ ("ERROR".equals(ruleStatus) && message != null ? "<div class=\"ftdq-err\">" + FormHtml.esc(message) + "</div>" : "")
						+ (unmeasured ? "<div class=\"ftdq-muted\">" + FormHtml.esc(message) + "</div>" : "") + "</td></tr>");
				}
			}
			w.add("</tbody></table></div>");
			if (rules.size() > drawn.size())
			{
				w.add("<div class=\"ftdq-muted ftdq-note\">" + FormHtml.esc(DQText.t("dq.rules.firstShown", Integer.valueOf(drawn.size()), Integer.valueOf(rules.size()))) + "</div>");
			}
			if (notListed > 0)
			{
				w.add("<div class=\"ftdq-muted ftdq-note\">" + FormHtml.esc(DQText.t("dq.failing.firstRules", Integer.valueOf(DataQualityPane.FAILING_RULES))) + "</div>");
			}
		}
		w.add("<div class=\"ftdq-muted ftdq-foot\">" + FormHtml.esc(DQText.t("dq.methodsFoot")) + "</div>");
		w.add("</div>");
	}

	/** A column heading from the bundles, escaped. */
	private static String th(final String pKey)
	{
		return FormHtml.esc(DQText.t(pKey));
	}

	private static String or(final String pValue, final String pDefault)
	{
		return pValue == null || pValue.trim().isEmpty() ? pDefault : pValue;
	}

	/** A decimal field of a record as its reader may see it, null otherwise. */
	static BigDecimal decimal(final Adaptation pRecord, final Path pField)
	{
		final Object v = FormHtml.value(pRecord, pField);
		return v instanceof BigDecimal ? (BigDecimal) v : v instanceof Number ? new BigDecimal(v.toString()) : null;
	}

	private static String quoted(final String pKey)
	{
		return "'" + pKey.replace("'", "''") + "'";
	}

	/**
	 * The rules of the record: its own (column), its columns' (asset), its columns' (term), its assets' (domain, product), the ones it
	 * groups (scorecard). Read as {@code pSession}; never one request per asset or column: the keys of the assets or columns are read
	 * first (at most {@link #PARENTS_MAX}), then their rules in requests of {@link ListWindow#CHUNK} keys, at most {@link #RULES_MAX}.
	 */
	static Rules rules(final Adaptation pDataset, final Path pTable, final Adaptation pRecord, final Session pSession)
	{
		final Rules out = new Rules();
		if (pDataset.getSchemaNode().getNode(CatalogPaths.DQ_RULE_OCCURRENCE) == null)
		{
			return out;
		}
		final AdaptationTable occurrences = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE);
		final String key = pRecord.getOccurrencePrimaryKey().format();
		if (pTable.equals(CatalogPaths.COLUMN) || pTable.equals(CatalogPaths.ASSET))
		{
			final Path field = pTable.equals(CatalogPaths.COLUMN) ? DQRuleOccurrence.COLUMN : DQRuleOccurrence.ASSET;
			final ExplorerReads.Page page = ExplorerReads.page(occurrences, field.format() + "=" + DataQualityPane.quoted(key), null, DataQualityPane.RULES_MAX, pSession);
			out.list.addAll(page.rows);
			out.cut = page.total > page.rows.size();
			return out;
		}
		final Map<String, Adaptation> found = new LinkedHashMap<String, Adaptation>();
		if (pTable.equals(CatalogPaths.GLOSSARY_TERM))
		{
			DataQualityPane.addRulesOf(out, found, occurrences, DQRuleOccurrence.COLUMN,
				DataQualityPane.parents(out, pDataset.getTable(CatalogPaths.COLUMN), CatalogPaths.Column.GLOSSARY_TERM.format() + "=" + DataQualityPane.quoted(key), pSession), pSession);
		}
		else if (pTable.equals(CatalogPaths.DOMAIN))
		{
			DataQualityPane.addRulesOf(out, found, occurrences, DQRuleOccurrence.ASSET,
				DataQualityPane.parents(out, pDataset.getTable(CatalogPaths.ASSET), CatalogPaths.Asset.DOMAIN.format() + "=" + DataQualityPane.quoted(key), pSession), pSession);
		}
		else if (pTable.equals(CatalogPaths.DATA_PRODUCT))
		{
			DataQualityPane.addRulesOf(out, found, occurrences, DQRuleOccurrence.ASSET, DataQualityPane.listed(out, FormHtml.value(pRecord, CatalogPaths.DataProduct.ASSETS)), pSession);
		}
		else if (pTable.equals(CatalogPaths.DQ_SCORECARD))
		{
			// what DQEngine.rulesOfScorecard counts (its rules, the rules of its assets, the rules on the columns of its terms), found by key
			final Set<String> ids = DataQualityPane.listed(out, FormHtml.value(pRecord, CatalogPaths.DQScorecard.RULES));
			final boolean[] more = new boolean[1];
			for (final Adaptation r : ExplorerReads.whereIn(occurrences, DQRuleOccurrence.ID, true, ids, null, DataQualityPane.RULES_MAX, more, pSession))
			{
				found.put(r.getOccurrencePrimaryKey().format(), r);
			}
			out.cut |= more[0];
			DataQualityPane.addRulesOf(out, found, occurrences, DQRuleOccurrence.ASSET, DataQualityPane.listed(out, FormHtml.value(pRecord, CatalogPaths.DQScorecard.ASSETS)), pSession);
			final Set<String> terms = DataQualityPane.listed(out, FormHtml.value(pRecord, CatalogPaths.DQScorecard.GLOSSARY_TERMS));
			if (!terms.isEmpty())
			{
				final boolean[] moreColumns = new boolean[1];
				final Set<String> columns = new LinkedHashSet<String>();
				for (final Adaptation c : ExplorerReads.whereIn(pDataset.getTable(CatalogPaths.COLUMN), CatalogPaths.Column.GLOSSARY_TERM, false, terms, null, DataQualityPane.PARENTS_MAX, moreColumns,
					pSession))
				{
					columns.add(c.getOccurrencePrimaryKey().format());
				}
				out.parentsCut |= moreColumns[0];
				DataQualityPane.addRulesOf(out, found, occurrences, DQRuleOccurrence.COLUMN, columns, pSession);
			}
		}
		out.list.addAll(found.values());
		return out;
	}

	/** The keys of the assets or columns of a record, at most {@link #PARENTS_MAX}; {@code pOut.parentsCut} says when there are more. */
	private static Set<String> parents(final Rules pOut, final AdaptationTable pTable, final String pFilter, final Session pSession)
	{
		final Set<String> keys = ExplorerReads.keys(pTable, pFilter, DataQualityPane.PARENTS_MAX + 1, pSession);
		return DataQualityPane.capped(pOut, keys);
	}

	/** The keys a list field holds (the assets of a product), at most {@link #PARENTS_MAX}. */
	private static Set<String> listed(final Rules pOut, final Object pList)
	{
		final Set<String> keys = new LinkedHashSet<String>();
		if (pList instanceof List)
		{
			for (final Object o : (List<?>) pList)
			{
				if (o != null)
				{
					keys.add(String.valueOf(o));
				}
			}
		}
		return DataQualityPane.capped(pOut, keys);
	}

	private static Set<String> capped(final Rules pOut, final Set<String> pKeys)
	{
		final boolean[] cut = new boolean[1];
		final Set<String> kept = DataQualityPane.firstOf(pKeys, DataQualityPane.PARENTS_MAX, cut);
		pOut.parentsCut |= cut[0];
		return kept;
	}

	/** Pure: the first {@code pMax} values in their order; {@code pCut[0]} is set when some were left. */
	static Set<String> firstOf(final Collection<String> pValues, final int pMax, final boolean[] pCut)
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final String v : pValues)
		{
			if (out.size() >= pMax)
			{
				if (pCut != null)
				{
					pCut[0] = true;
				}
				break;
			}
			out.add(v);
		}
		return out;
	}

	/** Adds the rules whose {@code pField} is one of {@code pKeys}, up to {@link #RULES_MAX} in all. */
	private static void addRulesOf(final Rules pOut, final Map<String, Adaptation> pFound, final AdaptationTable pOccurrences, final Path pField, final Collection<String> pKeys,
		final Session pSession)
	{
		final int room = DataQualityPane.RULES_MAX - pFound.size();
		if (pKeys.isEmpty())
		{
			return;
		}
		if (room <= 0)
		{
			pOut.cut = true;
			return;
		}
		final boolean[] more = new boolean[1];
		for (final Adaptation r : ExplorerReads.whereIn(pOccurrences, pField, false, pKeys, null, room, more, pSession))
		{
			pFound.put(r.getOccurrencePrimaryKey().format(), r);
		}
		pOut.cut |= more[0];
	}

	/** The style sheet of the quality screens. */
	static String style()
	{
		return DataQualityPane.STYLE;
	}

	/** The failing records of the latest run of a rule (links when the table is local), or null. */
	static String failingOf(final Adaptation pDataset, final Adaptation pRule, final Session pSession)
	{
		final List<Adaptation> latest = DataQualityPane.latestRuns(pDataset, pRule, 1, pSession);
		return latest.isEmpty() ? null : DataQualityPane.failing(pDataset, pRule, latest.get(0), pSession);
	}

	static String scope(final Path pTable)
	{
		return pTable.equals(CatalogPaths.COLUMN) ? "COLUMN" : pTable.equals(CatalogPaths.ASSET) ? "ASSET" : pTable.equals(CatalogPaths.GLOSSARY_TERM) ? "TERM"
			: pTable.equals(CatalogPaths.DATA_PRODUCT) ? "PRODUCT" : pTable.equals(CatalogPaths.DOMAIN) ? "DOMAIN" : "SCORECARD";
	}

	/** The last {@code pMax} runs of a rule, newest first: sorted and limited by the engine, read as {@code pSession}. */
	static List<Adaptation> latestRuns(final Adaptation pDataset, final Adaptation pRule, final int pMax, final Session pSession)
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.DQ_RULE_RUN) == null)
		{
			return new ArrayList<Adaptation>();
		}
		return ExplorerReads.page(pDataset.getTable(CatalogPaths.DQ_RULE_RUN), CatalogPaths.DQRuleRun.OCCURRENCE.format() + "=" + DataQualityPane.quoted(pRule.getOccurrencePrimaryKey().format()),
			new RequestSortCriteria().add(CatalogPaths.DQRuleRun.EXECUTED_AT, false), pMax, pSession).rows;
	}

	/** The scores of runs given newest first, oldest first (what a sparkline draws). */
	static List<BigDecimal> scores(final List<Adaptation> pRunsNewestFirst)
	{
		final List<BigDecimal> out = new ArrayList<BigDecimal>();
		for (int i = pRunsNewestFirst.size() - 1; i >= 0; i--)
		{
			final BigDecimal s = DataQualityPane.decimal(pRunsNewestFirst.get(i), CatalogPaths.DQRuleRun.SCORE);
			if (s != null && FormHtml.value(pRunsNewestFirst.get(i), CatalogPaths.DQRuleRun.EXECUTED_AT) instanceof Date)
			{
				out.add(s);
			}
		}
		return out;
	}

	/** {day or date, score} of rows given newest first, oldest first (what a trend chart draws). */
	static List<Object[]> points(final List<Adaptation> pNewestFirst, final Path pDate, final Path pScore)
	{
		final List<Object[]> out = new ArrayList<Object[]>();
		for (int i = pNewestFirst.size() - 1; i >= 0; i--)
		{
			final Object day = FormHtml.value(pNewestFirst.get(i), pDate);
			final BigDecimal s = DataQualityPane.decimal(pNewestFirst.get(i), pScore);
			if (day instanceof Date && s != null)
			{
				out.add(new Object[] { day, s });
			}
		}
		return out;
	}

	/** The daily scores of a record, oldest first: the last {@link #HISTORY_DAYS} snapshots, sorted and limited by the engine. */
	static List<Object[]> history(final Adaptation pDataset, final String pScope, final String pKey, final Session pSession)
	{
		if (pKey == null || pDataset.getSchemaNode().getNode(CatalogPaths.DQ_SCORE_SNAPSHOT) == null)
		{
			return new ArrayList<Object[]>();
		}
		final List<Adaptation> rows = ExplorerReads.page(pDataset.getTable(CatalogPaths.DQ_SCORE_SNAPSHOT),
			CatalogPaths.DQScoreSnapshot.SCOPE.format() + "=" + DataQualityPane.quoted(pScope) + " and " + CatalogPaths.DQScoreSnapshot.SCOPE_KEY.format() + "=" + DataQualityPane.quoted(pKey),
			new RequestSortCriteria().add(CatalogPaths.DQScoreSnapshot.DAY, false), DataQualityPane.HISTORY_DAYS, pSession).rows;
		return DataQualityPane.points(rows, CatalogPaths.DQScoreSnapshot.DAY, CatalogPaths.DQScoreSnapshot.SCORE);
	}

	/** The volume and freshness panel of an asset. */
	static void observability(final UIComponentWriter w, final Adaptation pDataset, final Adaptation pAsset, final Session pSession)
	{
		final String status = FormHtml.str(pAsset, CatalogPaths.Asset.OBS_STATUS);
		final BigDecimal min = DataQualityPane.decimal(pAsset, CatalogPaths.Asset.OBS_EXPECTED_MIN), max = DataQualityPane.decimal(pAsset, CatalogPaths.Asset.OBS_EXPECTED_MAX);
		final BigDecimal every = DataQualityPane.decimal(pAsset, CatalogPaths.Asset.OBS_EXPECTED_REFRESH_HOURS);
		final Object checkedValue = FormHtml.value(pAsset, CatalogPaths.Asset.OBS_LAST_CHECK_AT);
		final Date checked = checkedValue instanceof Date ? (Date) checkedValue : null;
		// the last readings, newest first from the engine, drawn oldest first
		final List<Object[]> shown = new ArrayList<Object[]>();
		if (pDataset.getSchemaNode().getNode(CatalogPaths.ASSET_VOLUME_SNAPSHOT) != null)
		{
			final List<Adaptation> readings = ExplorerReads.page(pDataset.getTable(CatalogPaths.ASSET_VOLUME_SNAPSHOT),
				CatalogPaths.AssetVolumeSnapshot.ASSET.format() + "=" + DataQualityPane.quoted(pAsset.getOccurrencePrimaryKey().format()),
				new RequestSortCriteria().add(CatalogPaths.AssetVolumeSnapshot.DAY, false), DataQualityPane.READINGS_SHOWN, pSession).rows;
			for (int i = readings.size() - 1; i >= 0; i--)
			{
				final Adaptation r = readings.get(i);
				final Object day = FormHtml.value(r, CatalogPaths.AssetVolumeSnapshot.DAY);
				if (day instanceof Date)
				{
					shown.add(new Object[] { day, DataQualityPane.decimal(r, CatalogPaths.AssetVolumeSnapshot.ROW_COUNT), FormHtml.value(r, CatalogPaths.AssetVolumeSnapshot.ANOMALY) });
				}
			}
		}
		final String tone = "ANOMALY".equals(status) ? "bad" : "NORMAL".equals(status) ? "good" : "none";
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.obs.title")) + "</div><div class=\"ftdq-obs\">");
		w.add("<div class=\"ftdq-obsleft\"><span class=\"ftdq-st " + tone + "\">" + FormHtml.esc("ANOMALY".equals(status) ? DQText.t("dq.obs.anomaly") : "NORMAL".equals(status) ? DQText.t("dq.obs.normal")
			: "OFF".equals(status) ? DQText.t("dq.obs.off") : DQText.t("dq.obs.learning")) + "</span>");
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.obs.expectedRows")) + "</span><strong>" + (min == null ? FormHtml.esc(DQText.t("dq.obs.learningLower")) : FormHtml.esc(DataQualityPane.num(min) + " – " + DataQualityPane.num(max)))
			+ "</strong></div>");
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.obs.every")) + "</span><strong>"
			+ (every == null ? FormHtml.esc(DQText.t("dq.obs.learningLower")) : FormHtml.esc(com.on.ebx.catalog.ebx.DQObservability.hours(every, DQText.locale()))) + "</strong></div>");
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.obs.last")) + "</span><strong>" + (checked == null ? FormHtml.esc(DQText.t("dq.never")) : FormHtml.esc(DataQualityPane.date(checked))) + "</strong></div>");
		final String msg = FormHtml.str(pAsset, CatalogPaths.Asset.OBS_MESSAGE);
		if (msg != null)
		{
			w.add("<div class=\"ftdq-muted\" style=\"margin-top:8px\">" + FormHtml.esc(msg) + "</div>");
		}
		w.add("</div><div class=\"ftdq-obsright\">" + DQCharts.volume(shown, min, max, 560, 150) + "</div></div>");
	}

	/** The pipeline gate of an asset: its mode, what a pipeline hears now and why, the last checks, and how to call it. */
	static void gate(final UIComponentWriter w, final Adaptation pDataset, final Adaptation pAsset, final Session pSession)
	{
		// the verdict is the one a pipeline hears: it does not depend on who reads this form, so it is evaluated as the module
		final com.on.ebx.catalog.ebx.PipelineGate.Verdict v = com.on.ebx.catalog.ebx.PipelineGate.evaluate(pDataset, pAsset, DQText.locale(), pSession);
		final String tone = "BLOCK".equals(v.verdict) ? "bad" : "WARN".equals(v.verdict) ? "warn" : "good";
		final String modeText = "BLOCK".equals(v.mode) ? DQText.t("dq.gate.block") : "WARN".equals(v.mode) ? DQText.t("dq.gate.warn") : DQText.t("dq.gate.off");
		final BigDecimal score = DataQualityPane.decimal(pAsset, CatalogPaths.Asset.DQ_SCORE);
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.gate.title")) + "</div><div class=\"ftdq-obs\">");
		w.add("<div class=\"ftdq-obsleft\"><span class=\"ftdq-st " + tone + "\">" + FormHtml.esc("BLOCK".equals(v.verdict) ? DQText.t("dq.gate.blocksNow")
			: "WARN".equals(v.verdict) ? DQText.t("dq.gate.passesWarn") : DQText.t("dq.gate.passes")) + "</span>");
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.gate.mode")) + "</span><strong>" + FormHtml.esc(modeText) + "</strong></div>");
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.gate.score")) + "</span><strong>" + (score == null ? "&mdash;" : DataQualityPane.pct(score)) + "</strong></div>");
		// the last checks, newest first, as the reader may see them
		final List<Adaptation> checks = pDataset.getSchemaNode().getNode(CatalogPaths.PIPELINE_GATE_CHECK) == null ? new ArrayList<Adaptation>()
			: ExplorerReads.page(pDataset.getTable(CatalogPaths.PIPELINE_GATE_CHECK),
				CatalogPaths.PipelineGateCheck.ASSET.format() + "=" + DataQualityPane.quoted(pAsset.getOccurrencePrimaryKey().format()),
				new RequestSortCriteria().add(CatalogPaths.PipelineGateCheck.CHECKED_AT, false), DataQualityPane.GATE_CHECKS_SHOWN, pSession).rows;
		final Object lastAsked = checks.isEmpty() ? null : FormHtml.value(checks.get(0), CatalogPaths.PipelineGateCheck.CHECKED_AT);
		w.add("<div class=\"ftdq-obsline\"><span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.gate.lastAsked")) + "</span><strong>"
			+ FormHtml.esc(lastAsked instanceof Date ? DataQualityPane.date((Date) lastAsked) : DQText.t("dq.never")) + "</strong></div>");
		w.add("</div><div class=\"ftdq-obsright\">");
		final boolean anyReason = !v.reasons.isEmpty() || v.reasonsNotVisible > 0;
		w.add("<div style=\"font-size:12.5px;font-weight:600;margin-bottom:6px\">" + FormHtml.esc(anyReason ? DQText.t("dq.gate.why") : DQText.t("dq.gate.healthy")) + "</div>");
		if (!v.reasons.isEmpty())
		{
			// the reasons name rules and tickets: PipelineGate lists the ones this reader may read
			w.add("<ul style=\"margin:0 0 8px 18px;padding:0;font-size:12.5px;line-height:1.55\">");
			for (final String r : v.reasons)
			{
				w.add("<li>" + FormHtml.esc(r) + "</li>");
			}
			w.add("</ul>");
		}
		if (v.reasonsNotVisible > 0)
		{
			w.add("<div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.gate.reasonsHidden", Integer.valueOf(v.reasonsNotVisible))) + "</div>");
		}
		w.add("<div class=\"ftdq-muted\" style=\"margin-top:6px\">" + FormHtml.esc(DQText.t("dq.gate.howTo")) + "</div>");
		w.add("<pre class=\"ftdq-code\">curl -fsS -u $EBX_USER \"$EBX" + FormHtml.esc(ContextPaths.catalog()) + "rest/v1/gate?asset="
			+ FormHtml.esc(DataQualityPane.urlValue(pAsset.getOccurrencePrimaryKey().format())) + "&amp;job=&lt;your-job&gt;&amp;strict=true\"</pre>");
		if (!checks.isEmpty())
		{
			w.add("<table class=\"ftdq-table\" style=\"margin-top:10px\"><thead><tr><th>" + DataQualityPane.th("dq.gate.asked") + "</th><th>" + DataQualityPane.th("dq.gate.by") + "</th><th>"
				+ DataQualityPane.th("dq.gate.pipeline") + "</th><th>" + DataQualityPane.th("dq.gate.answer") + "</th></tr></thead><tbody>");
			for (final Adaptation c : checks)
			{
				final String verdict = FormHtml.str(c, CatalogPaths.PipelineGateCheck.VERDICT);
				final Object at = FormHtml.value(c, CatalogPaths.PipelineGateCheck.CHECKED_AT);
				w.add("<tr><td>" + (at instanceof Date ? FormHtml.esc(DataQualityPane.date((Date) at)) : "&mdash;") + "</td><td>"
					+ FormHtml.esc(DataQualityPane.or(FormHtml.str(c, CatalogPaths.PipelineGateCheck.CALLER), "")) + "</td><td>" + FormHtml.esc(DataQualityPane.or(FormHtml.str(c, CatalogPaths.PipelineGateCheck.JOB), ""))
					+ "</td><td><span class=\"ftdq-st " + ("BLOCK".equals(verdict) ? "bad" : "WARN".equals(verdict) ? "warn" : "good") + "\">"
					+ FormHtml.esc("BLOCK".equals(verdict) ? DQText.t("dq.gate.blocked") : "WARN".equals(verdict) ? DQText.t("dq.gate.warned") : DQText.t("dq.gate.passed")) + "</span></td></tr>");
			}
			w.add("</tbody></table>");
		}
		w.add("</div></div>");
	}

	/** A value written in a URL query (UTF-8, a space as %20). */
	static String urlValue(final String pValue)
	{
		try
		{
			return java.net.URLEncoder.encode(pValue == null ? "" : pValue, "UTF-8").replace("+", "%20");
		}
		catch (final java.io.UnsupportedEncodingException impossible)
		{
			throw new IllegalStateException(impossible);
		}
	}

	/** The tickets not closed on the rules shown: found by the rules' keys in requests of {@link ListWindow#CHUNK}, at most {@link #TICKETS_SHOWN}. */
	static void tickets(final UIComponentWriter w, final Adaptation pDataset, final List<Adaptation> pRules, final Session pSession)
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.DQ_ISSUE) == null || pRules.isEmpty())
		{
			return;
		}
		final Set<String> ids = new LinkedHashSet<String>();
		for (final Adaptation r : pRules)
		{
			ids.add(r.getOccurrencePrimaryKey().format());
		}
		final boolean[] more = new boolean[1];
		final List<Adaptation> open = ExplorerReads.whereIn(pDataset.getTable(CatalogPaths.DQ_ISSUE), CatalogPaths.DQIssue.OCCURRENCE, false, ids,
			"(" + CatalogPaths.DQIssue.STATUS.format() + "='OPEN' or " + CatalogPaths.DQIssue.STATUS.format() + "='IN_PROGRESS' or " + CatalogPaths.DQIssue.STATUS.format() + "='RECOVERED')",
			DataQualityPane.TICKETS_SHOWN, more, pSession);
		if (open.isEmpty())
		{
			return;
		}
		final Date today = new Date();
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t(more[0] ? "dq.tickets.titleFirst" : "dq.tickets.title", Integer.valueOf(open.size()))) + "</div><div class=\"ftdq-scroll\"><table class=\"ftdq-table\"><thead><tr><th>"
			+ DataQualityPane.th("dq.tickets.ticket") + "</th><th>" + DataQualityPane.th("dq.tickets.priority") + "</th><th>" + DataQualityPane.th("dq.tickets.assignee") + "</th><th>" + DataQualityPane.th("dq.col.status")
			+ "</th><th class=\"r\">" + DataQualityPane.th("dq.tickets.scoreAtOpen") + "</th><th class=\"r\">" + DataQualityPane.th("dq.tickets.now") + "</th><th>" + DataQualityPane.th("dq.tickets.due")
			+ "</th></tr></thead><tbody>");
		for (final Adaptation t : open)
		{
			final Object dueValue = FormHtml.value(t, CatalogPaths.DQIssue.DUE_DATE);
			final Date due = dueValue instanceof Date ? (Date) dueValue : null;
			final String ticketStatus = FormHtml.str(t, CatalogPaths.DQIssue.STATUS);
			final boolean late = due != null && due.before(today) && !"RECOVERED".equals(ticketStatus);
			final String who = FormHtml.str(t, CatalogPaths.DQIssue.ASSIGNEE);
			final BigDecimal at = DataQualityPane.decimal(t, CatalogPaths.DQIssue.SCORE_AT_OPEN), now = DataQualityPane.decimal(t, CatalogPaths.DQIssue.LATEST_SCORE);
			w.add("<tr><td>" + FormHtml.link(t, "#" + t.getOccurrencePrimaryKey().format() + " " + DataQualityPane.or(FormHtml.str(t, CatalogPaths.DQIssue.TITLE), "")) + "</td><td>"
				+ FormHtml.esc(DataQualityPane.shown(t, CatalogPaths.DQIssue.PRIORITY)) + "</td><td>" + FormHtml.esc(who == null ? DQText.t("dq.tickets.unassigned") : com.on.ebx.catalog.ebx.People.name(pDataset, who))
				+ "</td><td><span class=\"ftdq-st " + ("RECOVERED".equals(ticketStatus) ? "good" : "acceptable") + "\">"
				+ FormHtml.esc(DataQualityPane.issueStatus(ticketStatus)) + "</span></td><td class=\"r\">"
				+ (at == null ? "&mdash;" : DataQualityPane.pct(at)) + "</td><td class=\"r\">" + (now == null ? "&mdash;" : DataQualityPane.pct(now)) + DataQualityPane.trend(now, at)
				+ "</td><td" + (late ? " class=\"ftdq-late\"" : "") + ">" + (due == null ? "" : FormHtml.esc(new SimpleDateFormat("d MMM", DQText.locale()).format(due)) + (late ? " " + FormHtml.esc(DQText.t("dq.tickets.late")) : ""))
				+ "</td></tr>");
		}
		w.add("</tbody></table></div>");
	}

	private static String issueStatus(final String pStatus)
	{
		return "IN_PROGRESS".equals(pStatus) ? DQText.t("dq.tickets.inProgress") : "RECOVERED".equals(pStatus) ? DQText.t("dq.tickets.recovered") : DQText.t("dq.tickets.open");
	}

	/**
	 * The failing records of a run, as links to the EBX records when the table is local; null when none was kept or when the reader may not
	 * read the column the rule is on.
	 * <p>
	 * 2026-11-30: a record the reader may not open is not named at all, a field the reader may not read shows no value,
	 * and a value of a column not classified Public or Internal is masked, as in the preview and the CSV. 2026-12-01: the keys were kept
	 * by a run that may have been the scheduled task's, so the reader's right on the business table is asked first, dataspace, dataset
	 * and table ({@link DQEngine#readableTable}); and, as in the CSV, a record whose value is masked is named by its key alone (its
	 * label is built from its fields, the masked one perhaps).
	 */
	private static String failing(final Adaptation pDataset, final Adaptation pRule, final Adaptation pLatestRun, final Session pSession)
	{
		final String keys = pLatestRun == null ? null : FormHtml.str(pLatestRun, CatalogPaths.DQRuleRun.FAILED_KEYS);
		if (keys == null || pSession == null)
		{
			return null;
		}
		final List<String> list = new ArrayList<String>();
		try
		{
			for (final JsonNode n : JSON.readTree(keys))
			{
				list.add(n.asText());
			}
		}
		catch (final Exception ex)
		{
			return null;
		}
		final Adaptation column = FormHtml.linked(pRule, DQRuleOccurrence.COLUMN);
		final DQEngine.LocalField local = column == null ? null : DQEngine.local(pDataset, column);
		final AdaptationTable source = local == null ? null : local.table();
		if (source == null || list.isEmpty())
		{
			return null;
		}
		if (!DQEngine.readableTable(pSession, source))
		{
			return "<span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.failing.tableHidden")) + "</span>";
		}
		final StringBuilder b = new StringBuilder("<span class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.failing")) + "</span> ");
		final String sensitivity = FormHtml.str(column, CatalogPaths.Column.SENSITIVITY);
		final boolean clear = "PUBLIC".equals(sensitivity) || "INTERNAL".equals(sensitivity);
		final com.orchestranetworks.schema.SchemaNode fieldNode = source.getTableOccurrenceRootNode().getNode(local.field());
		int hidden = 0;
		int shown = 0;
		for (int i = 0; i < list.size() && i < FAILING_SHOWN; i++)
		{
			Adaptation rec = null;
			try
			{
				rec = source.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(list.get(i)));
				if (rec != null && pSession.getPermissions().getAdaptationAccessPermission(rec).isHidden())
				{
					hidden++;
					continue;
				}
			}
			catch (final RuntimeException ex)
			{
				rec = null;
			}
			if (rec == null)
			{
				continue; // no longer in the table
			}
			// the record by its label (its key when it has none, or when its value is masked), and the value that fails
			final boolean fieldHidden = fieldNode == null || pSession.getPermissions().getNodeAccessPermission(fieldNode, rec).isHidden();
			final Object value = fieldHidden ? null : rec.get(local.field());
			final String shownValue = fieldHidden ? null : value == null || String.valueOf(value).isEmpty() ? DQText.t("dq.failing.empty") : clear ? DataQualityPane.cut(String.valueOf(value), 60)
				: com.on.ebx.catalog.ebx.DQOperations.MASKED;
			final String label = clear && !fieldHidden ? com.on.ebx.catalog.ebx.CatalogLocales.label(rec, pSession.getLocale()) : null;
			b.append(shown == 0 ? "" : " &middot; ").append(FormHtml.link(rec, (label == null || label.trim().isEmpty() ? "#" + list.get(i) : DataQualityPane.cut(label.trim(), 80))));
			if (shownValue != null)
			{
				b.append(" <code class=\"ftdq-val\">").append(FormHtml.esc(shownValue)).append("</code>");
			}
			shown++;
		}
		if (hidden > 0)
		{
			b.append(shown == 0 ? "" : " &middot; ").append(FormHtml.esc(DQText.t("dq.failing.hidden", Integer.valueOf(hidden))));
		}
		if (list.size() > FAILING_SHOWN)
		{
			b.append(" &hellip; ").append(FormHtml.esc(DQText.t("dq.failing.more", Integer.valueOf(list.size() - FAILING_SHOWN))));
		}
		return b.toString();
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText.length() <= pMax ? pText : pText.substring(0, pMax - 1) + "…";
	}

	/**
	 * The name of a dimension for the reader (2026-12-01). A shipped dimension whose
	 * label is still the shipped one is named from the bundles; a dimension the administrator renamed or added keeps its own label.
	 */
	static String dimensionName(final String pCode, final String pLabel)
	{
		final String shipped = com.on.ebx.catalog.ebx.DQSeed.shippedLabel(pCode);
		if (shipped == null || !shipped.equals(pLabel))
		{
			return pLabel;
		}
		final String key = "dq.dimension" + '.' + pCode;
		return DQText.t(key);
	}

	/**
	 * The dimension of a rule (or of any record whose {@code dimension} field points to one), named as the tiles name it. 2026-12-01: the
	 * rules table and the chips showed the stored label of the dimension record, "Completeness" next to a tile reading "Complétude".
	 */
	static String dimensionOf(final Adaptation pRecord, final Map<String, String> pNames)
	{
		final String code = FormHtml.str(pRecord, DQRuleOccurrence.DIMENSION);
		if (code == null)
		{
			return "";
		}
		final String known = pNames == null ? null : pNames.get(code);
		if (known != null)
		{
			return known;
		}
		final Adaptation dimension = FormHtml.linked(pRecord, DQRuleOccurrence.DIMENSION);
		final String label = dimension == null ? null : FormHtml.str(dimension, CatalogPaths.DQDimension.LABEL);
		final String name = DataQualityPane.dimensionName(code, label == null ? com.on.ebx.catalog.ebx.DQSeed.shippedLabel(code) : label);
		return name == null ? DataQualityPane.titleCase(code) : name;
	}

	/** The dimensions in their order: {code, label}. */
	private static List<String[]> dimensionList(final Adaptation pDataset, final Session pSession)
	{
		final List<String[]> out = new ArrayList<String[]>();
		if (pDataset.getSchemaNode().getNode(CatalogPaths.DQ_DIMENSION) == null)
		{
			return out;
		}
		for (final Adaptation r : ExplorerReads.page(pDataset.getTable(CatalogPaths.DQ_DIMENSION), null, new RequestSortCriteria().add(CatalogPaths.DQDimension.POSITION), 100, pSession).rows)
		{
			final String code = FormHtml.str(r, CatalogPaths.DQDimension.CODE);
			if (code != null)
			{
				out.add(new String[] { code, DataQualityPane.or(FormHtml.str(r, CatalogPaths.DQDimension.LABEL), code) });
			}
		}
		return out;
	}

	static Map<String, BigDecimal> dimensions(final String pJson)
	{
		final Map<String, BigDecimal> out = new LinkedHashMap<String, BigDecimal>();
		if (pJson == null)
		{
			return out;
		}
		try
		{
			final JsonNode n = JSON.readTree(pJson);
			for (final java.util.Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext();)
			{
				final Map.Entry<String, JsonNode> e = it.next();
				out.put(e.getKey(), e.getValue().decimalValue());
			}
		}
		catch (final Exception ex)
		{
			// a hand-edited value: no breakdown
		}
		return out;
	}

	private static int count(final List<Adaptation> pRules, final String pDimension)
	{
		int n = 0;
		for (final Adaptation r : pRules)
		{
			if (pDimension.equals(FormHtml.str(r, DQRuleOccurrence.DIMENSION)))
			{
				n++;
			}
		}
		return n;
	}

	/** Sort order of a rule: bad, could not run, acceptable, not run, good, then disabled. */
	static int rank(final Adaptation pRule)
	{
		if (Boolean.FALSE.equals(FormHtml.value(pRule, DQRuleOccurrence.ENABLED)))
		{
			return 9;
		}
		final String s = FormHtml.str(pRule, DQRuleOccurrence.STATUS);
		return "BAD".equals(s) ? 0 : "ERROR".equals(s) ? 1 : "ACCEPTABLE".equals(s) ? 2 : "GOOD".equals(s) ? 4 : 3;
	}

	static String tone(final String pStatus)
	{
		if ("GOOD".equals(pStatus))
		{
			return "good";
		}
		if ("ACCEPTABLE".equals(pStatus))
		{
			return "acceptable";
		}
		if ("BAD".equals(pStatus) || "ERROR".equals(pStatus))
		{
			return "bad";
		}
		return "none";
	}

	private static String toneOf(final BigDecimal pScore)
	{
		if (pScore == null)
		{
			return "none";
		}
		return pScore.compareTo(BigDecimal.valueOf(95)) >= 0 ? "good" : pScore.compareTo(BigDecimal.valueOf(80)) >= 0 ? "acceptable" : "bad";
	}

	private static String headline(final String pStatus, final int pRules)
	{
		if (pRules == 0)
		{
			return DQText.t("dq.head.none");
		}
		if ("GOOD".equals(pStatus))
		{
			return DQText.t("dq.head.good");
		}
		if ("ACCEPTABLE".equals(pStatus))
		{
			return DQText.t("dq.head.acceptable");
		}
		if ("BAD".equals(pStatus))
		{
			return DQText.t("dq.head.bad");
		}
		return DQText.t("dq.head.notRun");
	}

	private static String pill(final String pTone, final int pCount, final String pLabel)
	{
		return "<span class=\"ftdq-pill " + pTone + "\"><strong>" + pCount + "</strong> " + FormHtml.esc(pLabel) + "</span>";
	}

	private static String trend(final BigDecimal pScore, final BigDecimal pPrevious)
	{
		if (pScore == null || pPrevious == null)
		{
			return "";
		}
		final int c = pScore.compareTo(pPrevious);
		return c == 0 ? "" : "<span class=\"ftdq-trend " + (c > 0 ? "up\">&#9650;" : "down\">&#9660;") + "</span>";
	}

	static String pct(final BigDecimal pScore)
	{
		final BigDecimal s = pScore.stripTrailingZeros();
		return FormHtml.esc((s.scale() <= 0 ? s.setScale(0) : s.setScale(Math.min(1, s.scale()), java.math.RoundingMode.HALF_UP)).toPlainString()) + "%";
	}

	private static String num(final BigDecimal pValue)
	{
		return pValue == null ? "0" : String.format(DQText.locale(), "%,d", Long.valueOf(pValue.longValue()));
	}

	private static String date(final Date pDate)
	{
		return java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, DQText.locale()).format(pDate);
	}

	/**
	 * A field of a record as EBX shows it in the reader's language (the label of an enumerated code or of a referenced record); empty when
	 * the reader may not see the field.
	 */
	static String shown(final Adaptation pRecord, final Path pField)
	{
		final Object v = FormHtml.value(pRecord, pField);
		if (v == null)
		{
			return "";
		}
		try
		{
			final com.orchestranetworks.schema.SchemaNode node = pRecord.getSchemaNode().getNode(pField);
			final String s = node == null ? null : node.displayOccurrence(v, true, pRecord.createValueContext(), DQText.locale());
			return s == null || s.isEmpty() ? DataQualityPane.titleCase(String.valueOf(v)) : s;
		}
		catch (final RuntimeException ex)
		{
			return DataQualityPane.titleCase(String.valueOf(v));
		}
	}

	static String titleCase(final String pCode)
	{
		if (pCode == null || pCode.isEmpty())
		{
			return "";
		}
		final String t = pCode.replace('_', ' ').toLowerCase(Locale.ENGLISH);
		return Character.toUpperCase(t.charAt(0)) + t.substring(1);
	}

	/** What the last run really did; before any run, the configured method. */
	private static String measured(final Adaptation pRule)
	{
		final String last = FormHtml.str(pRule, DQRuleOccurrence.LAST_METHOD);
		return last != null ? DataQualityPane.method(last) : DQText.t("dq.method.notRunYet", DataQualityPane.method(FormHtml.str(pRule, DQRuleOccurrence.METHOD)));
	}

	static String method(final String pMethod)
	{
		if ("EBX_EXACT".equals(pMethod))
		{
			return DQText.t("dq.method.exact");
		}
		if ("EBX_PARTIAL".equals(pMethod))
		{
			return DQText.t("dq.method.partial");
		}
		if ("PROFILE_ESTIMATE".equals(pMethod))
		{
			return DQText.t("dq.method.estimated");
		}
		if ("EXTERNAL".equals(pMethod))
		{
			return DQText.t("dq.method.external");
		}
		return DQText.t("dq.method.manual");
	}

	private static String origin(final String pOrigin)
	{
		if ("TEMPLATE".equals(pOrigin))
		{
			return DQText.t("dq.origin.template");
		}
		if ("SUGGESTION".equals(pOrigin))
		{
			return DQText.t("dq.origin.suggestion");
		}
		if ("EBX_MODEL".equals(pOrigin))
		{
			return DQText.t("dq.origin.model");
		}
		if ("IMPORT".equals(pOrigin))
		{
			return DQText.t("dq.origin.import");
		}
		return DQText.t("dq.origin.manual");
	}

	private static String statusLabel(final String pStatus)
	{
		if ("GOOD".equals(pStatus))
		{
			return DQText.t("dq.status.good");
		}
		if ("ACCEPTABLE".equals(pStatus))
		{
			return DQText.t("dq.status.acceptable");
		}
		if ("BAD".equals(pStatus))
		{
			return DQText.t("dq.status.bad");
		}
		if ("ERROR".equals(pStatus))
		{
			return DQText.t("dq.status.error");
		}
		return DQText.t("dq.status.notRun");
	}

	/*
	 * 2026-12-01 (layout under 1,024 px, read from the rules): the header and the two-column blocks wrap instead of pushing the form
	 * sideways; the dimension tiles fill the width they have (auto-fit) instead of asking for seven columns; a block that holds a chart
	 * or a command line may shrink (min-width:0) and the command line breaks anywhere; a table wider than its place scrolls in its own box.
	 */
	private static final String STYLE = "<style>"
		+ ".ftdq{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Arial,sans-serif;color:#1d2433;padding:8px 4px 24px}"
		+ ".ftdq-head{display:flex;flex-wrap:wrap;gap:22px;align-items:center;padding:18px 20px;border:1px solid #e6e3f5;border-radius:14px;background:linear-gradient(135deg,#faf8ff,#f2fbf8)}"
		+ ".ftdq-ring{width:132px;height:132px;border-radius:50%;display:flex;flex-direction:column;align-items:center;justify-content:center;border:10px solid #cbd5e1;background:#fff;flex:none}"
		+ ".ftdq-ring.good{border-color:#10b981}.ftdq-ring.acceptable{border-color:#f59e0b}.ftdq-ring.bad{border-color:#ef4444}"
		+ ".ftdq-num{font-size:30px;font-weight:800;letter-spacing:-1px}.ftdq-sub{font-size:11px;color:#6b7280;text-transform:uppercase;letter-spacing:1px}"
		+ ".ftdq-title{font-size:20px;font-weight:700;margin-bottom:4px}.ftdq-muted{font-size:12px;color:#6b7280}"
		+ ".ftdq-against{display:flex;gap:8px;flex-wrap:wrap;margin-top:12px}"
		+ ".ftdq-pill{font-size:12px;padding:5px 12px;border-radius:999px;border:1px solid #e5e7eb;background:#fff}"
		+ ".ftdq-pill.good{border-color:#a7f3d0;background:#ecfdf5;color:#065f46}.ftdq-pill.acceptable{border-color:#fde68a;background:#fffbeb;color:#92400e}"
		+ ".ftdq-pill.bad{border-color:#fecaca;background:#fef2f2;color:#991b1b}.ftdq-pill.none{color:#475569}"
		+ ".ftdq-h{font-size:12px;font-weight:700;letter-spacing:1.5px;text-transform:uppercase;color:#5723f4;margin:22px 0 10px}"
		+ ".ftdq-dims{display:grid;grid-template-columns:repeat(auto-fit,minmax(110px,1fr));gap:10px}"
		+ ".ftdq-dim{border:1px solid #eceaf6;border-radius:12px;padding:12px;background:#fff;min-width:0;overflow-wrap:anywhere}.ftdq-dimname{font-size:12px;font-weight:600;color:#374151}"
		+ ".ftdq-dimval{font-size:22px;font-weight:800;margin:6px 0}.ftdq-dimval.good{color:#059669}.ftdq-dimval.acceptable{color:#d97706}.ftdq-dimval.bad{color:#dc2626}.ftdq-dimval.none{color:#94a3b8}"
		+ ".ftdq-bar{height:6px;background:#f1f5f9;border-radius:3px;overflow:hidden;margin-bottom:6px}.ftdq-bar span{display:block;height:6px}"
		+ ".ftdq-bar span.good{background:#10b981}.ftdq-bar span.acceptable{background:#f59e0b}.ftdq-bar span.bad{background:#ef4444}"
		+ ".ftdq-scroll{overflow-x:auto;max-width:100%}"
		+ ".ftdq-table{width:100%;border-collapse:collapse;font-size:12.5px}.ftdq-table th{text-align:left;font-size:11px;text-transform:uppercase;letter-spacing:.8px;color:#6b7280;padding:8px;border-bottom:1px solid #e5e7eb}"
		+ ".ftdq-table td{padding:9px 8px;border-bottom:1px solid #f1f1f6;vertical-align:top}.ftdq-table .r{text-align:right;white-space:nowrap}.ftdq-table tr.off td{opacity:.5}"
		+ ".ftdq-st{font-size:11.5px;font-weight:600;padding:3px 10px;border-radius:999px;white-space:nowrap}"
		+ ".ftdq-st.good{background:#ecfdf5;color:#047857}.ftdq-st.acceptable{background:#fffbeb;color:#b45309}.ftdq-st.bad{background:#fef2f2;color:#b91c1c}.ftdq-st.none{background:#f1f5f9;color:#475569}.ftdq-st.warn{background:#fffbeb;color:#b45309}"
		+ ".ftdq-crit{font-size:11.5px}.ftdq-crit.critical{color:#b91c1c;font-weight:700}.ftdq-crit.high{color:#c2410c;font-weight:600}"
		+ ".ftdq-trend{font-size:10px;margin-left:5px}.ftdq-trend.up{color:#059669}.ftdq-trend.down{color:#dc2626}"
		+ ".ftdq-detail td{background:#fcfbff;font-size:12px;padding-top:4px;overflow-wrap:anywhere}"
		+ ".ftdq-trendbox{margin-left:auto;min-width:0;flex:1 1 300px;max-width:440px;background:#fff;border:1px solid #eceaf6;border-radius:12px;padding:8px 10px}.ftdq-headtext{flex:1 1 220px;min-width:0}"
		+ ".ftdq-obs{display:flex;flex-wrap:wrap;gap:18px;align-items:stretch;border:1px solid #eceaf6;border-radius:12px;padding:14px;background:#fff}.ftdq-obsleft{flex:1 1 220px;max-width:300px;min-width:0}"
		+ ".ftdq-obsright{flex:999 1 320px;min-width:0}"
		+ ".ftdq-code{margin:6px 0 0;padding:8px 10px;background:#0f1028;color:#e7e6ff;border-radius:8px;font-size:11.5px;white-space:pre-wrap;overflow-wrap:anywhere;word-break:break-all}"
		+ ".ftdq-obsline{display:flex;justify-content:space-between;gap:10px;font-size:12.5px;margin-top:8px}.ftdq-late{color:#b91c1c;font-weight:600}.ftdq-spark{margin-top:2px}.ftdq-err{color:#b91c1c;margin-top:4px}.ftdq-val{font-size:11px;background:#fef2f2;color:#991b1b;padding:1px 5px;border-radius:4px;margin-left:3px}.ftdq-foot{margin-top:14px}.ftdq-note{margin-top:8px}"
		+ "</style>";
}
