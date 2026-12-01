package com.on.ebx.catalog.ebx.ui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.ContextPaths;
import com.on.ebx.catalog.ebx.DQEngine;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * Data quality round 2 (2026-11-26): the score tab of one rule (the score of a rule occurrence) — the latest
 * score against target and acceptable, the trend over its runs, the failing records with a download of them all, and its
 * tickets.
 */
public final class RuleScorePane implements UIFormPane
{
	@Override
	public void writePane(final UIFormPaneWriter w, final UIFormContext pContext)
	{
		DQText.set(pContext.getSession() == null ? null : pContext.getSession().getLocale());
		try
		{
			this.write(w, pContext);
		}
		finally
		{
			DQText.clear();
		}
	}

	/** Runs drawn by the trend of a rule. */
	static final int RUNS_SHOWN = 60;

	private void write(final UIFormPaneWriter w, final UIFormContext pContext)
	{
		FormHtml.head(w, pContext.getSession());
		final Adaptation rule = pContext.getCurrentRecord();
		if (rule == null || pContext.isCreatingRecord())
		{
			w.add("<div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("dq.rule.saveFirst")) + "</div>");
			return;
		}
		final Session session = pContext.getSession();
		final Adaptation dataset = rule.getContainer();
		// 2026-12-01: every field through FormHtml.value (a field EBX hides from the reader reads as empty)
		final BigDecimal score = DataQualityPane.decimal(rule, DQRuleOccurrence.SCORE);
		final String status = FormHtml.str(rule, DQRuleOccurrence.STATUS);
		final Integer target = RuleScorePane.whole(FormHtml.value(rule, DQRuleOccurrence.TARGET)), acceptable = RuleScorePane.whole(FormHtml.value(rule, DQRuleOccurrence.ACCEPTABLE));
		final BigDecimal failed = DataQualityPane.decimal(rule, DQRuleOccurrence.FAILED_ROWS), total = DataQualityPane.decimal(rule, DQRuleOccurrence.TOTAL_ROWS);
		w.add(DataQualityPane.style());
		w.add("<div class=\"ftdq\"><div class=\"ftdq-head\">");
		w.add("<div class=\"ftdq-ring " + DataQualityPane.tone(status) + "\"><div class=\"ftdq-num\">" + (score == null ? "&mdash;" : DataQualityPane.pct(score))
			+ "</div><div class=\"ftdq-sub\">" + FormHtml.esc(DQText.t("dq.rule.score")) + "</div></div>");
		final String name = FormHtml.str(rule, DQRuleOccurrence.NAME);
		w.add("<div class=\"ftdq-headtext\"><div class=\"ftdq-title\">" + FormHtml.esc(name == null ? "#" + rule.getOccurrencePrimaryKey().format() : name) + "</div>");
		w.add("<div class=\"ftdq-muted\">" + FormHtml.esc(total == null ? DQText.t("dq.rule.notRunYet")
			: DQText.t("dq.rule.pass", Long.valueOf(total.longValue() - (failed == null ? 0 : failed.longValue())), Long.valueOf(total.longValue())))
			+ (target == null || acceptable == null ? "" : " &middot; " + FormHtml.esc(DQText.t("dq.rule.thresholds", target, acceptable))) + "</div>");
		final String exception = FormHtml.str(rule, DQRuleOccurrence.EXCEPTION_FILE);
		// the download is offered only where the route answers: a rule on an EBX table of this instance that the reader may read
		w.add("<div class=\"ftdq-against\">" + (failed != null && failed.signum() > 0 && RuleScorePane.downloadable(dataset, rule, session)
			? "<a class=\"ftdq-pill bad\" href=\"" + FormHtml.esc(RuleScorePane.failingCsv(rule.getOccurrencePrimaryKey().format()))
				+ "\" download target=\"_blank\" rel=\"noopener\">" + FormHtml.esc(DQText.t("dq.rule.download", Long.valueOf(failed.longValue()))) + "</a>" : "")
			+ (exception == null ? "" : "<span class=\"ftdq-pill none\">" + FormHtml.esc(DQText.t("dq.rule.lastFile", exception)) + "</span>") + "</div></div>");
		w.add("<div class=\"ftdq-trendbox\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("dq.rule.overRuns")) + "</div>"
			+ DQCharts.trend(RuleScorePane.runs(dataset, rule, session), target, acceptable, 440, 150) + "</div></div>");
		final List<Adaptation> one = new ArrayList<Adaptation>();
		one.add(rule);
		DataQualityPane.tickets(w, dataset, one, session);
		final String failing = failed != null && failed.signum() > 0 ? DataQualityPane.failingOf(dataset, rule, session) : null;
		if (failing != null)
		{
			w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.rule.failingLatest")) + "</div><div class=\"ftdq-muted\" style=\"font-size:12.5px;overflow-wrap:anywhere\">" + failing + "</div>");
		}
		final String message = FormHtml.str(rule, DQRuleOccurrence.MESSAGE);
		if (message != null)
		{
			w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("dq.rule.how")) + "</div><div class=\"ftdq-muted\" style=\"font-size:12.5px\">" + FormHtml.esc(message) + "</div>");
		}
		w.add("<div class=\"ftdq-muted ftdq-foot\">" + FormHtml.esc(DQText.t("dq.rule.foot")) + "</div></div>");
	}

	private static Integer whole(final Object pValue)
	{
		return pValue instanceof Number ? Integer.valueOf(((Number) pValue).intValue()) : null;
	}

	/** The address of the file of failing records of a rule, under the module's context ({@link ContextPaths}), the id encoded. */
	static String failingCsv(final String pRuleId)
	{
		return ContextPaths.catalog() + "rest/v1/dq/rules/" + DataQualityPane.urlValue(pRuleId) + "/failing.csv";
	}

	/**
	 * Whether {@code GET /v1/dq/rules/{id}/failing.csv} would answer for this rule and this reader (2026-12-01: the link was written for
	 * every rule with failed rows, and the route answers 409 for a rule that is not on an EBX table of this instance): the rule and
	 * its column are readable, the column is a field of a local table, and the reader may read that table.
	 */
	static boolean downloadable(final Adaptation pDataset, final Adaptation pRule, final Session pSession)
	{
		if (pRule == null || pSession == null)
		{
			return false;
		}
		try
		{
			if (pSession.getPermissions().getAdaptationAccessPermission(pRule).isHidden())
			{
				return false;
			}
			final Adaptation column = FormHtml.linked(pRule, DQRuleOccurrence.COLUMN);
			final DQEngine.LocalField local = column == null ? null : DQEngine.local(pDataset, column);
			return local != null && local.table() != null && DQEngine.readableTable(pSession, local.table());
		}
		catch (final RuntimeException notSure)
		{
			return false;
		}
	}

	/** {executedAt, score} of the last {@link #RUNS_SHOWN} runs of the rule, oldest first: sorted and limited by the engine. */
	static List<Object[]> runs(final Adaptation pDataset, final Adaptation pRule, final Session pSession)
	{
		return DataQualityPane.points(DataQualityPane.latestRuns(pDataset, pRule, RuleScorePane.RUNS_SHOWN, pSession), CatalogPaths.DQRuleRun.EXECUTED_AT, CatalogPaths.DQRuleRun.SCORE);
	}
}
