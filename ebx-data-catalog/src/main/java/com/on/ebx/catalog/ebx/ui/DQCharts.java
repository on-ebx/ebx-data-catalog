package com.on.ebx.catalog.ebx.ui;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Data quality round 2 (2026-11-26): the small charts of the quality screens, as inline SVG (no script, no library): a score
 * trend with its target and acceptable lines, a sparkline of a rule's runs, and the row counts of an asset against the range
 * observability learned.
 */
final class DQCharts
{
	private DQCharts()
	{
	}

	private static final String GOOD = "#10b981", ACCEPTABLE = "#f59e0b", BAD = "#ef4444", INK = "#5723f4", GRID = "#e5e7eb", MUTED = "#6b7280";

	/** A score trend, {day, score} oldest first; target and acceptable drawn as dashed lines when given. */
	static String trend(final List<Object[]> pPoints, final Integer pTarget, final Integer pAcceptable, final int pWidth, final int pHeight)
	{
		if (pPoints == null || pPoints.isEmpty())
		{
			return "<div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.chart.noHistory")) + "</div>";
		}
		final int left = 38, right = 12, top = 12, bottom = 24;
		final int w = pWidth - left - right, h = pHeight - top - bottom;
		double lo = 100;
		for (final Object[] p : pPoints)
		{
			if (p[1] instanceof BigDecimal)
			{
				lo = Math.min(lo, ((BigDecimal) p[1]).doubleValue());
			}
		}
		if (pAcceptable != null)
		{
			lo = Math.min(lo, pAcceptable.doubleValue());
		}
		lo = Math.max(0, Math.floor((lo - 5) / 10) * 10);
		final double hi = 100;
		final StringBuilder b = new StringBuilder();
		b.append("<svg class=\"ftdq-chart\" viewBox=\"0 0 ").append(pWidth).append(' ').append(pHeight).append("\" width=\"100%\" height=\"").append(pHeight)
			.append("\" role=\"img\" aria-label=\"").append(FormHtml.esc(DQText.t("dq.scoreOverTime"))).append("\">");
		for (int i = 0; i <= 4; i++)
		{
			final double v = lo + (hi - lo) * i / 4;
			final double y = top + h - h * (v - lo) / (hi - lo);
			b.append("<line x1=\"").append(left).append("\" x2=\"").append(left + w).append("\" y1=\"").append(f(y)).append("\" y2=\"").append(f(y))
				.append("\" stroke=\"").append(GRID).append("\" stroke-width=\"1\"/>");
			b.append("<text x=\"").append(left - 6).append("\" y=\"").append(f(y + 4)).append("\" font-size=\"10\" fill=\"").append(MUTED)
				.append("\" text-anchor=\"end\">").append((int) Math.round(v)).append("%</text>");
		}
		DQCharts.dashed(b, pTarget, lo, hi, left, w, top, h, GOOD, DQText.t("dq.chart.target"));
		DQCharts.dashed(b, pAcceptable, lo, hi, left, w, top, h, BAD, DQText.t("dq.chart.acceptable"));
		final int n = pPoints.size();
		final StringBuilder line = new StringBuilder(), area = new StringBuilder();
		String lastX = null, lastY = null;
		for (int i = 0; i < n; i++)
		{
			final Object v = pPoints.get(i)[1];
			if (!(v instanceof BigDecimal))
			{
				continue;
			}
			final double x = n == 1 ? left + w / 2.0 : left + w * i / (double) (n - 1);
			final double y = top + h - h * (((BigDecimal) v).doubleValue() - lo) / (hi - lo);
			line.append(line.length() == 0 ? "M" : " L").append(f(x)).append(',').append(f(y));
			if (area.length() == 0)
			{
				area.append('M').append(f(x)).append(',').append(top + h);
			}
			area.append(" L").append(f(x)).append(',').append(f(y));
			lastX = f(x);
			lastY = f(y);
		}
		if (lastX != null)
		{
			area.append(" L").append(lastX).append(',').append(top + h).append(" Z");
			b.append("<path d=\"").append(area).append("\" fill=\"").append(INK).append("\" fill-opacity=\"0.08\"/>");
			b.append("<path d=\"").append(line).append("\" fill=\"none\" stroke=\"").append(INK).append("\" stroke-width=\"2.2\" stroke-linejoin=\"round\"/>");
			b.append("<circle cx=\"").append(lastX).append("\" cy=\"").append(lastY).append("\" r=\"4\" fill=\"").append(INK).append("\"/>");
		}
		final SimpleDateFormat d = DQCharts.axisFormat((Date) pPoints.get(0)[0], (Date) pPoints.get(n - 1)[0]);
		b.append("<text x=\"").append(left).append("\" y=\"").append(pHeight - 6).append("\" font-size=\"10\" fill=\"").append(MUTED).append("\">")
			.append(d.format((Date) pPoints.get(0)[0])).append("</text>");
		if (n > 1)
		{
			b.append("<text x=\"").append(left + w).append("\" y=\"").append(pHeight - 6).append("\" font-size=\"10\" fill=\"").append(MUTED)
				.append("\" text-anchor=\"end\">").append(d.format((Date) pPoints.get(n - 1)[0])).append("</text>");
		}
		b.append("</svg>");
		return b.toString();
	}

	private static void dashed(final StringBuilder b, final Integer pValue, final double lo, final double hi, final int left, final int w, final int top, final int h,
		final String pColor, final String pLabel)
	{
		if (pValue == null || pValue.doubleValue() < lo)
		{
			return;
		}
		final double y = top + h - h * (pValue.doubleValue() - lo) / (hi - lo);
		b.append("<line x1=\"").append(left).append("\" x2=\"").append(left + w).append("\" y1=\"").append(f(y)).append("\" y2=\"").append(f(y)).append("\" stroke=\"")
			.append(pColor).append("\" stroke-width=\"1.2\" stroke-dasharray=\"5 4\"/>");
		b.append("<text x=\"").append(left + w - 2).append("\" y=\"").append(f(y - 4)).append("\" font-size=\"10\" fill=\"").append(pColor)
			.append("\" text-anchor=\"end\">").append(FormHtml.esc(pLabel)).append(' ').append(pValue).append("%</text>");
	}

	/** A sparkline of scores, oldest first. */
	static String spark(final List<BigDecimal> pScores)
	{
		if (pScores == null || pScores.size() < 2)
		{
			return "";
		}
		final int w = 64, h = 18;
		double lo = 100, hi = 0;
		for (final BigDecimal s : pScores)
		{
			lo = Math.min(lo, s.doubleValue());
			hi = Math.max(hi, s.doubleValue());
		}
		if (hi - lo < 1)
		{
			lo = hi - 1;
		}
		final StringBuilder p = new StringBuilder();
		for (int i = 0; i < pScores.size(); i++)
		{
			final double x = 1 + (w - 2) * i / (double) (pScores.size() - 1);
			final double y = 2 + (h - 4) * (1 - (pScores.get(i).doubleValue() - lo) / (hi - lo));
			p.append(i == 0 ? "M" : " L").append(f(x)).append(',').append(f(y));
		}
		final double last = pScores.get(pScores.size() - 1).doubleValue(), first = pScores.get(0).doubleValue();
		final String color = last > first ? GOOD : last < first ? BAD : MUTED;
		return "<svg class=\"ftdq-spark\" viewBox=\"0 0 " + w + " " + h + "\" width=\"" + w + "\" height=\"" + h + "\" aria-hidden=\"true\"><path d=\"" + p
			+ "\" fill=\"none\" stroke=\"" + color + "\" stroke-width=\"1.6\" stroke-linejoin=\"round\"/></svg>";
	}

	/** Row counts of an asset (oldest first, {day, rows, anomaly}) as bars, with the expected range as a band. */
	static String volume(final List<Object[]> pReadings, final BigDecimal pMin, final BigDecimal pMax, final int pWidth, final int pHeight)
	{
		return DQCharts.volume(pReadings, pMin, pMax, pWidth, pHeight, true);
	}

	/** The same bars; {@code pRows} false: a bar's tooltip gives a count, not rows. */
	static String volume(final List<Object[]> pReadings, final BigDecimal pMin, final BigDecimal pMax, final int pWidth, final int pHeight, final boolean pRows)
	{
		if (pReadings == null || pReadings.isEmpty())
		{
			return "<div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("dq.chart.noReading")) + "</div>";
		}
		final int left = 54, right = 10, top = 10, bottom = 22;
		final int w = pWidth - left - right, h = pHeight - top - bottom;
		double hi = 1;
		for (final Object[] r : pReadings)
		{
			if (r[1] instanceof BigDecimal)
			{
				hi = Math.max(hi, ((BigDecimal) r[1]).doubleValue());
			}
		}
		if (pMax != null)
		{
			hi = Math.max(hi, pMax.doubleValue());
		}
		// small counts (a few requests a week) get an even whole-number scale, so the middle line is a whole number too
		hi = hi <= 10 ? Math.max(2, 2 * Math.ceil(hi * 1.08 / 2)) : hi * 1.08;
		final StringBuilder b = new StringBuilder();
		b.append("<svg class=\"ftdq-chart\" viewBox=\"0 0 ").append(pWidth).append(' ').append(pHeight).append("\" width=\"100%\" height=\"").append(pHeight)
			.append("\" role=\"img\" aria-label=\"").append(FormHtml.esc(DQText.t(pRows ? "dq.chart.rowsPerDay" : "dq.chart.countPerWeek"))).append("\">");
		for (int i = 0; i <= 2; i++)
		{
			final double v = hi * i / 2;
			final double y = top + h - h * v / hi;
			b.append("<line x1=\"").append(left).append("\" x2=\"").append(left + w).append("\" y1=\"").append(f(y)).append("\" y2=\"").append(f(y))
				.append("\" stroke=\"").append(GRID).append("\"/>");
			b.append("<text x=\"").append(left - 6).append("\" y=\"").append(f(y + 4)).append("\" font-size=\"10\" fill=\"").append(MUTED)
				.append("\" text-anchor=\"end\">").append(DQCharts.compact(v)).append("</text>");
		}
		if (pMin != null && pMax != null)
		{
			final double y1 = top + h - h * pMax.doubleValue() / hi, y2 = top + h - h * pMin.doubleValue() / hi;
			b.append("<rect x=\"").append(left).append("\" y=\"").append(f(y1)).append("\" width=\"").append(w).append("\" height=\"").append(f(Math.max(1, y2 - y1)))
				.append("\" fill=\"").append(GOOD).append("\" fill-opacity=\"0.12\"/>");
			b.append("<text x=\"").append(left + w - 2).append("\" y=\"").append(f(y1 - 3)).append("\" font-size=\"10\" fill=\"").append("#047857")
				.append("\" text-anchor=\"end\">").append(FormHtml.esc(DQText.t("dq.chart.expectedRange"))).append("</text>");
		}
		final int n = pReadings.size();
		final double slot = w / (double) n;
		final double bw = Math.max(2, Math.min(28, slot * 0.7));
		for (int i = 0; i < n; i++)
		{
			final Object v = pReadings.get(i)[1];
			if (!(v instanceof BigDecimal))
			{
				continue;
			}
			final double bh = h * ((BigDecimal) v).doubleValue() / hi;
			final double x = left + slot * i + (slot - bw) / 2;
			final boolean anomaly = Boolean.TRUE.equals(pReadings.get(i)[2]);
			b.append("<rect x=\"").append(f(x)).append("\" y=\"").append(f(top + h - bh)).append("\" width=\"").append(f(bw)).append("\" height=\"").append(f(bh))
				.append("\" rx=\"2\" fill=\"").append(anomaly ? BAD : i == n - 1 ? INK : "#a78bfa").append("\"><title>")
				.append(FormHtml.esc(DQText.t(pRows ? "dq.chart.rowsOn" : "dq.chart.countOn", java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, DQText.locale()).format((Date) pReadings.get(i)[0]),
					Long.valueOf(((BigDecimal) v).longValue())))).append("</title></rect>");
		}
		final SimpleDateFormat d = DQCharts.axisFormat((Date) pReadings.get(0)[0], (Date) pReadings.get(n - 1)[0]);
		b.append("<text x=\"").append(left).append("\" y=\"").append(pHeight - 6).append("\" font-size=\"10\" fill=\"").append(MUTED).append("\">")
			.append(d.format((Date) pReadings.get(0)[0])).append("</text>");
		b.append("<text x=\"").append(left + w).append("\" y=\"").append(pHeight - 6).append("\" font-size=\"10\" fill=\"").append(MUTED)
			.append("\" text-anchor=\"end\">").append(d.format((Date) pReadings.get(n - 1)[0])).append("</text>");
		b.append("</svg>");
		return b.toString();
	}

	private static String compact(final double v)
	{
		if (v >= 1e6)
		{
			return String.format(DQText.locale(), "%.1fM", Double.valueOf(v / 1e6));
		}
		if (v >= 1e4)
		{
			return String.format(DQText.locale(), "%.0fk", Double.valueOf(v / 1e3));
		}
		return String.valueOf(Math.round(v));
	}

	private static String f(final double v)
	{
		return String.format(Locale.ENGLISH, "%.1f", Double.valueOf(v));
	}

	/** "MMM d", with the year when the axis spans more than one (Dec 13, 2025 ... Nov 26, 2026). */
	static SimpleDateFormat axisFormat(final Date pFirst, final Date pLast)
	{
		final SimpleDateFormat y = new SimpleDateFormat("yyyy", Locale.ENGLISH);
		return y.format(pFirst).equals(y.format(pLast)) ? new SimpleDateFormat("d MMM", DQText.locale()) : new SimpleDateFormat("d MMM yyyy", DQText.locale());
	}
}
