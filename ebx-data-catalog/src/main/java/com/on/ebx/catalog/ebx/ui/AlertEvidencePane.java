package com.on.ebx.catalog.ebx.ui;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Alert;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.on.ebx.catalog.ebx.Lineage;
import com.on.ebx.catalog.ebx.trigger.ProfileSnapshotTrigger;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The evidence band of an alert, written between the hero and the "what happened" panel of
 * {@link CatalogForm}: what the sentence of the message says, shown. A drift and a type change read
 * the same way — the figures before and after, side by side, in two cards; both then list what the
 * lineage carries downstream. Every alert, whatever
 * its kind, then gets the track of its own life cycle (raised, dispatched, sent, acknowledged), read
 * from its own fields alone — for an access alert, which points at no record of its own, that track
 * is the whole band. Nothing at all is written rather than an empty frame when the matter is missing
 * (no column linked, a single profile, a title that does not parse): the message text of the alert
 * stays the truth that was sent to the channel.
 * <p>
 * The renderers take plain values, never a record, so they can be exercised without a repository
 * ({@code AlertEvidencePaneTest}).
 */
final class AlertEvidencePane implements UIFormPane
{
	/** Metrics of a profile snapshot, in the order the pairs and the context line show them. */
	static final String[] METRICS = { "nullRate", "rows", "distinct", "mean" };
	/**
	 * First words of the reason the trigger writes per metric, same order as {@link #METRICS}: the
	 * pairs are built for the metrics the stored reason names.
	 */
	static final String[] MARKERS = { ProfileSnapshotTrigger.REASON_NULL_RATE, ProfileSnapshotTrigger.REASON_ROWS,
		ProfileSnapshotTrigger.REASON_DISTINCT, ProfileSnapshotTrigger.REASON_MEAN };
	/** Daily profiles read at most, oldest first: enough to find the one that raised the alert and the one before it. */
	static final int HISTORY = 30;
	/** Downstream objects listed at most; that many means the list is cut. */
	static final int IMPACT_LIMIT = 12;
	/** Both timestamps are written by the same transaction: beyond that, the column moved on. */
	static final long SAME_CHANGE_MS = 120000L;

	/** One daily profile: its day, its metrics ({@code NaN} when the scan did not compute one), its drift flag. */
	static final class Point
	{
		final String day;
		final double[] values;
		final boolean drift;

		Point(final String pDay, final double[] pValues, final boolean pDrift)
		{
			this.day = pDay;
			this.values = pValues;
			this.drift = pDrift;
		}
	}

	/** One downstream object of the lineage: what to call it, how far away it is, where to open it. */
	static final class Node
	{
		final String label;
		final int depth;
		final String url;

		Node(final String pLabel, final int pDepth, final String pUrl)
		{
			this.label = pLabel;
			this.depth = pDepth;
			this.url = pUrl;
		}
	}

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
		final Adaptation alert = pContext.getCurrentRecord();
		if (alert == null || pContext.isCreatingRecord())
		{
			return;
		}
		final Locale locale = pContext.getLocale();
		final String kind = FormHtml.text(alert, Alert.KIND);
		// audit D-09: the column, asset, history and impacts shown are the ones the reader may read
		final com.orchestranetworks.service.Session reader = pContext.getSession();
		final Adaptation column = AlertEvidencePane.readable(reader, FormHtml.linked(alert, Alert.COLUMN));
		final Adaptation asset = AlertEvidencePane.readable(reader, FormHtml.linked(alert, Alert.ASSET));
		if ("DRIFT".equals(kind))
		{
			pWriter.add(AlertEvidencePane.driftOf(alert, column, locale, reader));
			pWriter.add(AlertEvidencePane.impactOf(column, asset, locale, reader));
		}
		else if ("TYPE_CHANGE".equals(kind))
		{
			pWriter.add(AlertEvidencePane.typeChangeOf(alert, column, locale));
			pWriter.add(AlertEvidencePane.impactOf(column, asset, locale, reader));
		}
		// the life cycle is the same for every kind, and for an access alert it is the only band there is
		pWriter.add(AlertEvidencePane.dispatchOf(alert, locale));
	}

	// ------------------------------------------------------------------ drift: reading the snapshots

	/**
	 * The drift band of an alert: built from the daily profiles of the column when they carry the
	 * drift, else read from the alert's own text. A seeded or imported alert — one whose figures no
	 * profile of that column ever held — then still shows what it says instead of nothing.
	 */
	/** The record when the reader may read it (or no reader is given), else null. */
	static Adaptation readable(final com.orchestranetworks.service.Session pReader, final Adaptation pRecord)
	{
		return pRecord == null || pReader == null || com.on.ebx.catalog.ebx.CatalogAccess.canRead(pReader, pRecord) ? pRecord : null;
	}

	static String driftOf(final Adaptation pAlert, final Adaptation pColumn, final Locale pLocale, final com.orchestranetworks.service.Session pReader)
	{
		final String fromProfiles = pColumn == null ? "" : AlertEvidencePane.driftFromProfiles(pAlert, pColumn, pLocale, pReader);
		return fromProfiles.isEmpty()
			? AlertEvidencePane.driftFromText(com.on.ebx.catalog.ebx.CatalogAlerts.render(FormHtml.text(pAlert, Alert.TITLE), pLocale), com.on.ebx.catalog.ebx.CatalogAlerts.render(FormHtml.text(pAlert, Alert.MESSAGE), pLocale), pLocale)
			: fromProfiles;
	}

	/** The pairs of the drifting profile and the one before it, or an empty string when the profiles say nothing. */
	static String driftFromProfiles(final Adaptation pAlert, final Adaptation pColumn, final Locale pLocale, final com.orchestranetworks.service.Session pReader)
	{
		final List<Adaptation> history = FormHtml.history(pColumn.getContainer(), pColumn.getOccurrencePrimaryKey().format(), AlertEvidencePane.HISTORY, pReader);
		if (history.size() < 2)
		{
			return "";
		}
		final List<Point> points = new ArrayList<Point>();
		for (final Adaptation snapshot : history)
		{
			points.add(new Point(AlertEvidencePane.day(FormHtml.value(snapshot, ProfileSnapshot.PROFILE_DATE)), new double[] {
				AlertEvidencePane.number(snapshot, ProfileSnapshot.NULL_RATE), AlertEvidencePane.number(snapshot, ProfileSnapshot.ROW_COUNT),
				AlertEvidencePane.number(snapshot, ProfileSnapshot.DISTINCT_COUNT), AlertEvidencePane.number(snapshot, ProfileSnapshot.MEAN_VALUE) },
				Boolean.TRUE.equals(FormHtml.value(snapshot, ProfileSnapshot.DRIFT_FLAG))));
		}
		final int focus = AlertEvidencePane.focus(history, (Date) FormHtml.value(pAlert, Alert.CREATED_AT));
		final Adaptation raising = history.get(focus);
		final String reason = FormHtml.fallback(FormHtml.text(raising, ProfileSnapshot.DRIFT_REASON), FormHtml.text(pColumn, Column.DRIFT_REASON));
		final double sample = "SAMPLE".equals(FormHtml.text(raising, ProfileSnapshot.METHOD)) ? AlertEvidencePane.number(raising, ProfileSnapshot.SAMPLE_SIZE) : Double.NaN;
		return AlertEvidencePane.drift(points, focus, reason, FormHtml.text(raising, ProfileSnapshot.DRIFT_SCORE), sample, pLocale);
	}

	/**
	 * The snapshot that raised the alert: the last drifting profile of the day of the alert or before,
	 * else the last drifting one, else the last profile. An alert opened months later then still shows
	 * the day it was about rather than today's figures.
	 */
	static int focus(final List<Adaptation> pHistory, final Date pCreatedAt)
	{
		int drifting = -1;
		for (int i = 0; i < pHistory.size(); i++)
		{
			if (!Boolean.TRUE.equals(FormHtml.value(pHistory.get(i), ProfileSnapshot.DRIFT_FLAG)))
			{
				continue;
			}
			final Object date = FormHtml.value(pHistory.get(i), ProfileSnapshot.PROFILE_DATE);
			if (pCreatedAt != null && date instanceof Date && ((Date) date).getTime() > pCreatedAt.getTime())
			{
				break;
			}
			drifting = i;
		}
		if (drifting >= 0)
		{
			return drifting;
		}
		for (int i = pHistory.size() - 1; i >= 0; i--)
		{
			if (Boolean.TRUE.equals(FormHtml.value(pHistory.get(i), ProfileSnapshot.DRIFT_FLAG)))
			{
				return i;
			}
		}
		return pHistory.size() - 1;
	}

	static double number(final Adaptation pRecord, final com.orchestranetworks.schema.Path pPath)
	{
		final Object value = FormHtml.value(pRecord, pPath);
		return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
	}

	static String day(final Object pDate)
	{
		return pDate instanceof Date ? new SimpleDateFormat("yyyy-MM-dd").format((Date) pDate) : pDate == null ? "" : String.valueOf(pDate);
	}

	// ------------------------------------------------------------------ drift: rendering

	/**
	 * The metrics the stored reason names, each as the same before → after pair as a type change
	 * (the profile before the drift, then the profile that raised the alert, with their days); the
	 * metrics the reason does not name follow as one line of context. No chart: a column the catalog
	 * profiled three times has nothing to plot, and the pair is what the alert actually says.
	 */
	static String drift(final List<Point> pHistory, final int pFocus, final String pReason, final String pScore, final double pSampleSize, final Locale pLocale)
	{
		if (pHistory == null || pHistory.size() < 2 || pFocus < 0 || pFocus >= pHistory.size())
		{
			return "";
		}
		final boolean[] hot = new boolean[AlertEvidencePane.METRICS.length];
		final String reason = pReason == null ? "" : pReason.toLowerCase(Locale.ENGLISH);
		for (int m = 0; m < hot.length; m++)
		{
			hot[m] = reason.contains(AlertEvidencePane.MARKERS[m].toLowerCase(Locale.ENGLISH));
		}
		final Point point = pHistory.get(pFocus);
		final Point before = pFocus > 0 ? pHistory.get(pFocus - 1) : null;
		if (before == null)
		{
			return "";
		}
		final StringBuilder pairs = new StringBuilder();
		final StringBuilder rest = new StringBuilder();
		for (int m = 0; m < AlertEvidencePane.METRICS.length; m++)
		{
			if (Double.isNaN(point.values[m]) || Double.isNaN(before.values[m]))
			{
				continue;
			}
			final String metric = Messages.get(AlertEvidencePane.class, pLocale, "form.ev.metric." + AlertEvidencePane.METRICS[m]);
			if (hot[m])
			{
				pairs.append("<div class=\"ftdc-ev-pairhead\">").append(FormHtml.esc(metric)).append("</div>")
					.append(AlertEvidencePane.pair(AlertEvidencePane.format(m, before.values[m]), before.day, AlertEvidencePane.format(m, point.values[m]), point.day, pLocale));
			}
			else
			{
				rest.append(rest.length() > 0 ? " \u00b7 " : "").append(metric).append(' ').append(AlertEvidencePane.format(m, before.values[m]))
					.append(" \u2192 ").append(AlertEvidencePane.format(m, point.values[m]));
			}
		}
		if (pairs.length() == 0)
		{
			return "";
		}
		final StringBuilder html = new StringBuilder("<section class=\"ftdc-ev\"><header><h3>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift"))).append("</h3>");
		if (!pScore.isEmpty())
		{
			html.append(FormHtml.chip("ftdc-ev-hotchip", Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift.score", pScore)));
		}
		html.append("<span class=\"ftdc-ev-sub\">").append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift.on", point.day)))
			.append("</span></header>").append(pairs);
		if (rest.length() > 0 || !Double.isNaN(pSampleSize))
		{
			html.append("<p class=\"ftdc-ev-legend\">").append(FormHtml.esc(rest.toString()));
			if (!Double.isNaN(pSampleSize))
			{
				html.append(rest.length() > 0 ? " &#183; " : "")
					.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift.sample", CatalogForm.big(Long.valueOf((long) pSampleSize)))));
			}
			html.append("</p>");
		}
		return html.append("</section>").toString();
	}

	/**
	 * Every {@code <label> <before> \u2192 <after>} the text holds, as {label, before, after}. The
	 * segments are separated by {@code ;} — and by {@code ,} only inside a segment that holds more
	 * than one arrow, so a decimal comma is never mistaken for a separator. The trailing
	 * "(profile of ...)" and everything after the first line break (the downstream list) are dropped.
	 */
	static List<String[]> pairsFromText(final String pText)
	{
		final List<String[]> out = new ArrayList<String[]>();
		if (pText == null || pText.indexOf('\u2192') < 0)
		{
			return out;
		}
		String text = pText.substring(pText.indexOf('\u2192') > 0 ? 0 : 0);
		final int line = text.indexOf('\n');
		if (line > 0)
		{
			text = text.substring(0, line);
		}
		final int aside = text.indexOf(" (");
		if (aside > 0 && text.indexOf('\u2192') < aside)
		{
			text = text.substring(0, aside);
		}
		final int colon = text.lastIndexOf(": ", text.indexOf('\u2192'));
		if (colon > 0)
		{
			text = text.substring(colon + 2);
		}
		for (final String part : text.split(";"))
		{
			final String[] fragments = AlertEvidencePane.count(part, '\u2192') > 1 ? part.split(",") : new String[] { part };
			for (final String fragment : fragments)
			{
				final int arrow = fragment.indexOf('\u2192');
				if (arrow < 0 || out.size() >= AlertEvidencePane.METRICS.length)
				{
					continue;
				}
				final String left = fragment.substring(0, arrow).trim();
				final String after = fragment.substring(arrow + 1).trim().replaceAll("[.]$", "").trim();
				final int cut = left.lastIndexOf(' ');
				final String before = cut < 0 ? left : left.substring(cut + 1).trim();
				final String label = cut < 0 ? "" : left.substring(0, cut).trim();
				if (!before.isEmpty() && !after.isEmpty())
				{
					out.add(new String[] { label, before, after });
				}
			}
		}
		return out;
	}

	static int count(final String pText, final char pChar)
	{
		int n = 0;
		for (int i = 0; i < pText.length(); i++)
		{
			if (pText.charAt(i) == pChar) n++;
		}
		return n;
	}

	/** The same pairs, read from the alert's title (else its message) when no profile carries the drift. */
	static String driftFromText(final String pTitle, final String pMessage, final Locale pLocale)
	{
		List<String[]> pairs = AlertEvidencePane.pairsFromText(pTitle);
		if (pairs.isEmpty())
		{
			pairs = AlertEvidencePane.pairsFromText(pMessage);
		}
		if (pairs.isEmpty())
		{
			return "";
		}
		final StringBuilder html = new StringBuilder("<section class=\"ftdc-ev\"><header><h3>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift"))).append("</h3><span class=\"ftdc-ev-sub\">")
			.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.drift.fromText"))).append("</span></header>");
		for (final String[] pair : pairs)
		{
			if (!pair[0].isEmpty())
			{
				html.append("<div class=\"ftdc-ev-pairhead\">").append(FormHtml.esc(pair[0])).append("</div>");
			}
			html.append(AlertEvidencePane.pair(pair[1], "", pair[2], "", pLocale));
		}
		return html.append("</section>").toString();
	}

	/**
	 * The before → after block shared by a type change and a drift: two cards and an arrow, the
	 * second one in the alert's colour, each with an optional second line (the native type of a
	 * column, the day of a profile).
	 */
	static String pair(final String pBefore, final String pBeforeNote, final String pAfter, final String pAfterNote, final Locale pLocale)
	{
		final StringBuilder html = new StringBuilder("<div class=\"ftdc-ev-types\"><div class=\"ftdc-ev-type\"><span>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.before"))).append("</span><b>").append(FormHtml.esc(pBefore)).append("</b>");
		if (!pBeforeNote.isEmpty())
		{
			html.append("<small>").append(FormHtml.esc(pBeforeNote)).append("</small>");
		}
		html.append("</div><div class=\"ftdc-ev-arrow\">&#8594;</div><div class=\"ftdc-ev-type ftdc-ev-after\"><span>")
			.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.after"))).append("</span><b>").append(FormHtml.esc(pAfter)).append("</b>");
		if (!pAfterNote.isEmpty())
		{
			html.append("<small>").append(FormHtml.esc(pAfterNote)).append("</small>");
		}
		return html.append("</div></div>").toString();
	}

	/** A rate as a percentage, a count in short form, a mean rounded to two decimals. */
	static String format(final int pMetric, final double pValue)
	{
		if (pMetric == 0)
		{
			return FormHtml.pct(pValue);
		}
		if (pMetric == 3)
		{
			return new java.math.BigDecimal(pValue).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
		}
		return CatalogForm.big(Long.valueOf((long) pValue));
	}

	// ------------------------------------------------------------------ type change

	/**
	 * The two types of a type-change alert. The pair comes from the alert's own title, which is the
	 * historical truth; the column only lends the pair when the title does not parse, and lends its
	 * native type and its context when it still carries this very change (same transaction).
	 */
	static String typeChangeOf(final Adaptation pAlert, final Adaptation pColumn, final Locale pLocale)
	{
		final String title = com.on.ebx.catalog.ebx.CatalogAlerts.render(FormHtml.text(pAlert, Alert.TITLE), pLocale);
		String before = "", after = "";
		final int arrow = title.lastIndexOf(" → ");
		if (arrow > 0)
		{
			final int colon = title.lastIndexOf(": ", arrow);
			if (colon > 0)
			{
				before = title.substring(colon + 2, arrow).trim();
				after = title.substring(arrow + 3).trim();
			}
		}
		final Date createdAt = (Date) FormHtml.value(pAlert, Alert.CREATED_AT);
		final Date changedAt = pColumn == null ? null : (Date) FormHtml.value(pColumn, Column.DATA_TYPE_CHANGED_AT);
		final boolean current = createdAt != null && changedAt != null
			&& Math.abs(createdAt.getTime() - changedAt.getTime()) <= AlertEvidencePane.SAME_CHANGE_MS;
		if (before.isEmpty() && pColumn != null)
		{
			before = FormHtml.text(pColumn, Column.PREVIOUS_DATA_TYPE);
			after = FormHtml.text(pColumn, Column.DATA_TYPE);
		}
		if (before.isEmpty() || after.isEmpty())
		{
			return "";
		}
		final Adaptation term = current ? FormHtml.linked(pColumn, Column.GLOSSARY_TERM) : null;
		return AlertEvidencePane.typeChange(before, after, current ? FormHtml.text(pColumn, Column.NATIVE_TYPE) : "",
			changedAt == null ? "" : FormHtml.date(changedAt, pLocale), current && Boolean.TRUE.equals(FormHtml.value(pColumn, Column.PRIMARY_KEY)),
			term == null ? "" : FormHtml.label(term, pLocale), !current, pLocale);
	}

	static String typeChange(final String pBefore, final String pAfter, final String pNativeType, final String pWhen, final boolean pPrimaryKey,
		final String pTerm, final boolean pStale, final Locale pLocale)
	{
		final StringBuilder html = new StringBuilder("<section class=\"ftdc-ev\"><header><h3>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type"))).append("</h3>");
		if (!pWhen.isEmpty() && !pStale)
		{
			html.append("<span class=\"ftdc-ev-sub\">").append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.changedAt", pWhen))).append("</span>");
		}
		html.append("</header>").append(AlertEvidencePane.pair(pBefore, "", pAfter, pNativeType, pLocale)).append("<div class=\"ftdc-ev-chips\">");
		final String familyBefore = AlertEvidencePane.family(pBefore), familyAfter = AlertEvidencePane.family(pAfter);
		final boolean same = familyBefore.equals(familyAfter);
		html.append(FormHtml.chip(same ? "" : "ftdc-ev-badchip",
			Messages.get(AlertEvidencePane.class, pLocale, same ? "form.ev.type.sameFamily" : "form.ev.type.family",
				Messages.get(AlertEvidencePane.class, pLocale, "form.ev.family." + familyBefore),
				Messages.get(AlertEvidencePane.class, pLocale, "form.ev.family." + familyAfter))));
		if (pPrimaryKey)
		{
			html.append(FormHtml.chip("ftdc-ev-badchip", Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.pk")));
		}
		if (!pTerm.isEmpty())
		{
			html.append(FormHtml.chip("", Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.term", pTerm)));
		}
		html.append("</div>");
		if (pStale)
		{
			html.append("<p class=\"ftdc-ev-legend\">").append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.type.stale"))).append("</p>");
		}
		return html.append("</section>").toString();
	}

	/**
	 * The family of a normalised data type (STRING, INTEGER, DECIMAL, BOOLEAN, DATE, TIMESTAMP,
	 * BINARY, JSON, OTHER as the scans write them): a change inside a family reads differently from a
	 * change of family, which is what breaks a downstream cast.
	 */
	static String family(final String pType)
	{
		final String type = pType == null ? "" : pType.trim().toUpperCase(Locale.ENGLISH);
		if (type.startsWith("STRING") || type.startsWith("TEXT") || type.startsWith("CHAR") || type.startsWith("VARCHAR")) return "text";
		if (type.startsWith("INTEGER") || type.startsWith("INT") || type.startsWith("DECIMAL") || type.startsWith("NUMBER") || type.startsWith("NUMERIC")
			|| type.startsWith("FLOAT") || type.startsWith("DOUBLE") || type.startsWith("LONG")) return "number";
		if (type.startsWith("BOOLEAN") || type.startsWith("BOOL")) return "boolean";
		if (type.startsWith("DATE") || type.startsWith("TIMESTAMP") || type.startsWith("TIME")) return "time";
		if (type.startsWith("BINARY") || type.startsWith("BLOB") || type.startsWith("BYTE")) return "binary";
		if (type.startsWith("JSON") || type.startsWith("STRUCT") || type.startsWith("ARRAY") || type.startsWith("VARIANT")) return "structured";
		return "other";
	}

	// ------------------------------------------------------------------ dispatch life cycle

	/** Steps of the track, in order; the status of the alert says how far it got. */
	static final String[] STEPS = { "created", "dispatched", "sent", "acknowledged" };
	/** Step states: done, the one being waited for, the one that failed, not reached yet. */
	static final String DONE = "done", NOW = "now", FAIL = "fail", TODO = "todo";

	/** The life cycle of the alert, read from its own fields — no other record is needed. */
	static String dispatchOf(final Adaptation pAlert, final Locale pLocale)
	{
		final Date created = (Date) FormHtml.value(pAlert, Alert.CREATED_AT);
		final Date sent = (Date) FormHtml.value(pAlert, Alert.SENT_AT);
		final Date acknowledged = (Date) FormHtml.value(pAlert, Alert.ACKNOWLEDGED_AT);
		return AlertEvidencePane.dispatch(FormHtml.text(pAlert, Alert.STATUS), created == null ? "" : FormHtml.date(created, pLocale),
			sent == null ? "" : FormHtml.date(sent, pLocale), acknowledged == null ? "" : FormHtml.date(acknowledged, pLocale),
			FormHtml.text(pAlert, Alert.ACKNOWLEDGED_BY), !FormHtml.text(pAlert, Alert.WORKFLOW_INSTANCE).isEmpty(), pLocale);
	}

	/**
	 * Raised → dispatched → sent → acknowledged: how far the alert got, which step is being waited
	 * for, and which one failed. A status the model does not know leaves everything after the first
	 * step unreached rather than claiming progress.
	 */
	static String dispatch(final String pStatus, final String pCreatedAt, final String pSentAt, final String pAcknowledgedAt, final String pAcknowledgedBy,
		final boolean pWorkflow, final Locale pLocale)
	{
		final String[] state = { AlertEvidencePane.DONE, AlertEvidencePane.TODO, AlertEvidencePane.TODO, AlertEvidencePane.TODO };
		if ("NEW".equals(pStatus))
		{
			state[1] = AlertEvidencePane.NOW;
		}
		else if ("DISPATCHED".equals(pStatus))
		{
			state[1] = AlertEvidencePane.DONE;
			state[2] = AlertEvidencePane.NOW;
		}
		else if ("FAILED".equals(pStatus))
		{
			state[1] = AlertEvidencePane.DONE;
			state[2] = AlertEvidencePane.FAIL;
		}
		else if ("SENT".equals(pStatus))
		{
			state[1] = AlertEvidencePane.DONE;
			state[2] = AlertEvidencePane.DONE;
			state[3] = AlertEvidencePane.NOW;
		}
		else if ("ACKNOWLEDGED".equals(pStatus))
		{
			state[1] = AlertEvidencePane.DONE;
			state[2] = AlertEvidencePane.DONE;
			state[3] = AlertEvidencePane.DONE;
		}
		final String[] when = { pCreatedAt, pWorkflow ? Messages.get(AlertEvidencePane.class, pLocale, "form.ev.dispatch.workflow") : "", pSentAt,
			pAcknowledgedAt.isEmpty() || pAcknowledgedBy.isEmpty() ? pAcknowledgedAt
				: pAcknowledgedAt + " \u00b7 " + Messages.get(AlertEvidencePane.class, pLocale, "form.ev.dispatch.by", pAcknowledgedBy) };
		final StringBuilder html = new StringBuilder("<section class=\"ftdc-ev\"><header><h3>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.dispatch"))).append("</h3></header><div class=\"ftdc-ev-track\">");
		for (int i = 0; i < AlertEvidencePane.STEPS.length; i++)
		{
			if (i > 0)
			{
				final boolean reached = !AlertEvidencePane.TODO.equals(state[i]);
				html.append("<span class=\"ftdc-ev-rail").append(reached ? " ftdc-ev-rail-on" : "").append("\"></span>");
			}
			final String label = AlertEvidencePane.FAIL.equals(state[i]) ? "form.ev.dispatch.failed" : "form.ev.dispatch." + AlertEvidencePane.STEPS[i];
			html.append("<div class=\"ftdc-ev-stepbox ftdc-ev-").append(state[i]).append("\"><i></i><b>")
				.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, label))).append("</b>");
			final String note = AlertEvidencePane.NOW.equals(state[i]) ? Messages.get(AlertEvidencePane.class, pLocale, "form.ev.dispatch.waiting") : when[i];
			if (!note.isEmpty())
			{
				html.append("<small>").append(FormHtml.esc(note)).append("</small>");
			}
			html.append("</div>");
		}
		return html.append("</div></section>").toString();
	}

	// ------------------------------------------------------------------ downstream impact

	/** What the lineage carries downstream of the column (or, without one, of the asset), as it stands today. */
	static String impactOf(final Adaptation pColumn, final Adaptation pAsset, final Locale pLocale, final com.orchestranetworks.service.Session pReader)
	{
		if (pColumn == null && pAsset == null)
		{
			return "";
		}
		final Adaptation dataset = (pColumn == null ? pAsset : pColumn).getContainer();
		final List<Lineage.Impact> impacts = AssetPanes.readable(pReader, pColumn != null
			? Lineage.downstream(dataset, Collections.singletonList(pColumn), Collections.<Adaptation> emptyList(), AlertEvidencePane.IMPACT_LIMIT, pReader)
			: Lineage.downstream(dataset, Collections.<Adaptation> emptyList(), Collections.singletonList(pAsset), AlertEvidencePane.IMPACT_LIMIT, pReader));
		final List<Node> nodes = new ArrayList<Node>();
		for (final Lineage.Impact impact : impacts)
		{
			final Adaptation record = impact.column == null ? impact.asset : impact.column;
			nodes.add(new Node(impact.label(), impact.depth, FormHtml.recordURI(record)));
		}
		final String start = pColumn != null ? FormHtml.text(pColumn, Column.NAME) : FormHtml.text(pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		return AlertEvidencePane.impact(start, nodes, impacts.size() >= AlertEvidencePane.IMPACT_LIMIT, pLocale);
	}

	static String impact(final String pStart, final List<Node> pNodes, final boolean pTruncated, final Locale pLocale)
	{
		final StringBuilder html = new StringBuilder("<section class=\"ftdc-ev\"><header><h3>");
		html.append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.impact"))).append("</h3><span class=\"ftdc-ev-sub\">")
			.append(FormHtml.esc(pNodes.isEmpty() ? Messages.get(AlertEvidencePane.class, pLocale, "form.ev.impact.none")
				: Messages.get(AlertEvidencePane.class, pLocale, "form.ev.impact.count", Integer.valueOf(pNodes.size()))))
			.append("</span></header>");
		if (pNodes.isEmpty())
		{
			return html.append("</section>").toString();
		}
		html.append("<div class=\"ftdc-ev-flow\"><span class=\"ftdc-ev-node ftdc-ev-self\">").append(FormHtml.esc(pStart)).append("</span>");
		int depth = 0;
		for (final Node node : pNodes)
		{
			if (node.depth != depth)
			{
				html.append("<span class=\"ftdc-ev-step\">&#8594;</span>");
				depth = node.depth;
			}
			html.append("<a class=\"ftdc-ev-node\" target=\"_top\" href=\"").append(FormHtml.esc(node.url)).append("\">").append(FormHtml.esc(node.label))
				.append("<i>n").append(node.depth).append("</i></a>");
		}
		if (pTruncated)
		{
			html.append("<span class=\"ftdc-ev-node ftdc-ev-more\">").append(FormHtml.esc(Messages.get(AlertEvidencePane.class, pLocale, "form.ev.impact.more"))).append("</span>");
		}
		return html.append("</div></section>").toString();
	}
}
