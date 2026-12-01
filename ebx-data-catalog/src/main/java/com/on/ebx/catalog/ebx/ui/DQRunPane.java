package com.on.ebx.catalog.ebx.ui;

import java.math.BigDecimal;
import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleRun;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * One recorded run of a data quality rule. 2026-11-30: shows only what the run recorded. No execution mode, severity
 * or default rate is made up; a missing figure reads as a dash. Values are never shown here: the failing records, with the reader's
 * permissions and masking, are on the rule's Data quality tab. Samples stored by older runs held raw values and are not displayed.
 */
public final class DQRunPane implements UIFormPane
{
	@Override
	public void writePane(final UIFormPaneWriter w, final UIFormContext context)
	{
		DQText.set(context.getSession() == null ? null : context.getSession().getLocale());
		try
		{
			this.write(w, context);
		}
		finally
		{
			DQText.clear();
		}
	}

	private void write(final UIFormPaneWriter w, final UIFormContext context)
	{
		final Adaptation run = context.getCurrentRecord();
		if (run == null)
		{
			w.add("<div style='padding:24px;color:#555;'><em>" + FormHtml.esc(DQText.t("dq.run.nothing")) + "</em></div>");
			return;
		}
		// 2026-12-01: every field through FormHtml.value and every linked record through FormHtml.linked: a field EBX hides from the
		// reader reads as empty, and a rule, an asset or a column the reader may not read is neither named nor linked
		final String status = FormHtml.str(run, DQRuleRun.STATUS);
		final String scoreStatus = FormHtml.str(run, DQRuleRun.SCORE_STATUS);
		final BigDecimal evaluated = DataQualityPane.decimal(run, DQRuleRun.RECORDS_EVALUATED);
		final BigDecimal failed = DataQualityPane.decimal(run, DQRuleRun.RECORDS_FAILED);
		final BigDecimal rate = DataQualityPane.decimal(run, DQRuleRun.PASS_RATE);
		final Object atValue = FormHtml.value(run, DQRuleRun.EXECUTED_AT);
		final Date at = atValue instanceof Date ? (Date) atValue : null;
		final String method = FormHtml.str(run, DQRuleRun.METHOD);
		final Adaptation rule = FormHtml.linked(run, DQRuleRun.OCCURRENCE);
		final Adaptation asset = FormHtml.linked(run, DQRuleRun.ASSET);
		final Adaptation column = FormHtml.linked(run, DQRuleRun.COLUMN);

		w.add("<div style='padding:20px;max-width:1000px;font-size:13px;color:#1e293b;'>");
		w.add("<div style='display:flex;gap:10px;align-items:center;margin-bottom:6px;'>" + DQRunPane.pill(status) + (scoreStatus == null ? "" : DQRunPane.pill(scoreStatus))
			+ "</div>");
		w.add("<h3 style='margin:0 0 4px 0;font-size:18px;'>" + FormHtml.esc(DQRunPane.or(FormHtml.str(run, DQRuleRun.RULE_LABEL), DQText.t("dq.run.title"))) + "</h3>");
		w.add("<div style='color:#64748b;margin-bottom:16px;'>" + (rule == null ? "" : FormHtml.esc(DQText.t("dq.col.rule")) + " " + FormHtml.link(rule, DQRunPane.or(FormHtml.str(rule, CatalogPaths.DQRuleOccurrence.NAME), "#" + rule.getOccurrencePrimaryKey().format())) + " &middot; ")
			+ (asset == null ? "" : FormHtml.esc(DQText.t("dq.run.asset")) + " " + FormHtml.link(asset, DQRunPane.or(FormHtml.str(asset, CatalogPaths.Asset.QUALIFIED_NAME), "")) + " &middot; ")
			+ (column == null ? "" : FormHtml.esc(DQText.t("dq.col.column")) + " " + FormHtml.link(column, DQRunPane.or(FormHtml.str(column, CatalogPaths.Column.NAME), "")) + " &middot; ")
			+ (at == null ? "&mdash;" : FormHtml.esc(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, DQText.locale()).format(at))) + "</div>");

		w.add("<div style='display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:10px;margin-bottom:16px;'>");
		DQRunPane.stat(w, DQText.t("dq.col.score"), rate == null ? "\u2014" : DataQualityPane.pct(rate.setScale(2, java.math.RoundingMode.HALF_UP)), false);
		DQRunPane.stat(w, DQText.t("dq.run.evaluated"), evaluated == null ? "\u2014" : DQRunPane.count(evaluated), true);
		DQRunPane.stat(w, DQText.t("dq.run.failed"), failed == null ? "\u2014" : DQRunPane.count(failed), true);
		DQRunPane.stat(w, DQText.t("dq.col.measured"), method == null ? "\u2014" : DataQualityPane.method(method), true);
		w.add("</div>");

		final String message = FormHtml.str(run, DQRuleRun.EXECUTION_MESSAGE);
		if (message != null && !message.trim().isEmpty())
		{
			w.add("<div style='border-left:3px solid #94a3b8;padding:8px 12px;margin-bottom:16px;background:#f8fafc;'>" + FormHtml.esc(message) + "</div>");
		}

		// whether keys or samples were kept is said, their content never: the failing records are on the rule's Data quality tab
		final boolean keys = DQRunPane.has(run, DQRuleRun.FAILED_KEYS) && run.get(DQRuleRun.FAILED_KEYS) != null;
		final String file = FormHtml.str(run, DQRuleRun.EXCEPTION_FILE);
		if (failed != null && failed.signum() > 0)
		{
			w.add("<div>" + FormHtml.esc(DQText.t("dq.run.failedCount", Long.valueOf(failed.longValue()))) + " "
				+ (keys ? FormHtml.esc(DQText.t("dq.run.keysKept")) + " " : "")
				+ FormHtml.esc(DQText.t("dq.run.openFrom"))
				+ (rule == null ? "" : " (" + FormHtml.link(rule, DQText.t("dq.run.openRule")) + ")") + "."
				+ (file == null ? "" : " " + FormHtml.esc(DQText.t("dq.run.file", file))) + "</div>");
		}
		else if (failed != null && evaluated != null && evaluated.signum() > 0)
		{
			w.add("<div>" + FormHtml.esc(DQText.t("dq.run.noneFailed")) + "</div>");
		}
		if (DQRunPane.has(run, DQRuleRun.FAILURE_SAMPLES) && run.get(DQRuleRun.FAILURE_SAMPLES) != null)
		{
			w.add("<div style='color:#64748b;margin-top:8px;'>" + FormHtml.esc(DQText.t("dq.run.oldSamples")) + "</div>");
		}
		w.add("</div>");
	}

	/** A count of records as the reader's language writes it. */
	private static String count(final BigDecimal pValue)
	{
		return String.format(DQText.locale(), "%,d", Long.valueOf(pValue.longValue()));
	}

	private static boolean has(final Adaptation pRecord, final com.orchestranetworks.schema.Path pPath)
	{
		return pRecord.getSchemaNode().getNode(pPath) != null;
	}

	private static String or(final String pValue, final String pDefault)
	{
		return pValue == null || pValue.trim().isEmpty() ? pDefault : pValue;
	}

	private static String pill(final String pCode)
	{
		final String c = pCode == null ? "UNKNOWN" : pCode;
		final boolean good = "PASSED".equals(c) || "GOOD".equals(c);
		final boolean bad = "FAILED".equals(c) || "BAD".equals(c) || "ERROR".equals(c);
		return "<span style='padding:2px 9px;border-radius:6px;font-size:11px;font-weight:700;background:" + (good ? "#ecfdf5;color:#15803d" : bad ? "#fef2f2;color:#b91c1c" : "#f1f5f9;color:#475569")
			+ ";'>" + FormHtml.esc(DQRunPane.code(c)) + "</span>";
	}

	private static String code(final String pCode)
	{
		final String k = "dq.run.status." + pCode;
		final String s = DQText.t(k);
		return k.equals(s) ? pCode.replace('_', ' ') : s;
	}

	/** One figure; {@code pEscape} false for a value already written as HTML ({@link DataQualityPane#pct}). */
	private static void stat(final UIFormPaneWriter w, final String pLabel, final String pValue, final boolean pEscape)
	{
		w.add("<div style='background:#f8fafc;border:1px solid #e2e8f0;border-radius:8px;padding:10px 14px;'><div style='font-size:11px;text-transform:uppercase;color:#64748b;'>"
			+ FormHtml.esc(pLabel) + "</div><div style='font-size:18px;font-weight:700;'>" + (pEscape || "\u2014".equals(pValue) ? FormHtml.esc(pValue) : pValue) + "</div></div>");
	}
}
