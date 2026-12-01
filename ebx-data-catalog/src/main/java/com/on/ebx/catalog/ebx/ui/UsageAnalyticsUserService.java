package com.on.ebx.catalog.ebx.ui;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.FieldAccess;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;

/**
 * 2026-11-26: how the catalog is used (usage analytics and reporting) — page views and viewers, access
 * requests and how fast they are decided, data quality tickets and how fast they close, alerts by kind, questions, comments
 * and ratings: the last 30 days against the 30 before, 12 weeks of trend, and the most viewed assets. Read with the viewer's
 * permissions; nothing is stored.
 * <p>
 * 2026-12-01 (review of the screens). The page needs 12 weeks: each table is read with a filter on its date ({@link #WINDOW_DAYS}
 * days), newest first, at most {@link #ROWS_MAX} rows, instead of whole; a line says when a table was cut. Fields are read through
 * {@link FormHtml#value} under the reader's field layer. An asset the reader may not read is never named, not even by its key (the key
 * of an asset holds its qualified name): it is counted in one line. The viewers are counted by the login each view carries, not by the
 * Person record, which only some users have. The kinds of alerts are named as EBX names them in the reader's language.
 */
public final class UsageAnalyticsUserService implements UserService<TableViewEntitySelection>
{
	/** The days the page shows: 12 weeks. */
	static final int WINDOW_DAYS = 84;
	/** Rows read per table, newest first. */
	static final int ROWS_MAX = 20000;
	/** Most viewed assets looked up to find the ones the reader may see, and the ones listed. */
	static final int TOP_EXAMINED = 50;
	static final int TOP_SHOWN = 10;

	private Adaptation dataset;

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pDisplay)
	{
		// 2026-12-01: the title was the key of another screen ("Usage guidance", the usage notes of a data product)
		pDisplay.setTitle(Messages.get(DQText.class, pContext.getSession() == null ? null : pContext.getSession().getLocale(), "usage.page.title"));
		pDisplay.setRightButtons(pDisplay.newCloseButton());
		final Session session = pContext.getSession();
		pDisplay.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				UsageAnalyticsUserService.this.write(pWriter, session);
			}
		});
	}

	/** A metric: the dates of its events. */
	static final class Series
	{
		final String label;
		final List<Date> dates = new ArrayList<Date>();

		Series(final String pLabel)
		{
			this.label = pLabel;
		}

		int between(final Date pFrom, final Date pTo)
		{
			int n = 0;
			for (final Date d : this.dates)
			{
				if (!d.before(pFrom) && d.before(pTo))
				{
					n++;
				}
			}
			return n;
		}
	}

	private void write(final UserServicePaneWriter w, final Session pSession)
	{
		DQText.set(pSession == null ? null : pSession.getLocale());
		// the reader's field layer, as on a record form: FormHtml.value reads a field EBX hides from the reader as empty
		try (FieldAccess.Scope scope = FieldAccess.open(pSession))
		{
			this.render(w, pSession);
		}
		finally
		{
			DQText.clear();
		}
	}

	private void render(final UserServicePaneWriter w, final Session pSession)
	{
		final Date now = new Date();
		final Date d30 = UsageAnalyticsUserService.daysAgo(30), d60 = UsageAnalyticsUserService.daysAgo(60), since = UsageAnalyticsUserService.daysAgo(UsageAnalyticsUserService.WINDOW_DAYS + 1);
		final boolean[] cut = new boolean[1];
		final Series views = new Series(DQText.t("usage.series.views")), requests = new Series(DQText.t("usage.series.requests")), ticketsOpened = new Series(DQText.t("usage.series.ticketsOpened")),
			ticketsClosed = new Series(DQText.t("usage.series.ticketsClosed")), alerts = new Series(DQText.t("usage.series.alerts")),
			tagDecisions = new Series(DQText.t("usage.series.tagDecisions"));
		final Map<String, Integer> viewsByAsset = new HashMap<String, Integer>();
		final java.util.Set<String> viewers30 = new java.util.HashSet<String>();
		for (final Adaptation r : this.since(CatalogPaths.ASSET_VIEW, CatalogPaths.AssetView.VIEWED_AT, since, pSession, cut))
		{
			final Date at = UsageAnalyticsUserService.date(r, CatalogPaths.AssetView.VIEWED_AT);
			if (at == null)
			{
				continue;
			}
			views.dates.add(at);
			if (!at.before(d30))
			{
				final String a = FormHtml.str(r, CatalogPaths.AssetView.ASSET);
				if (a != null && !a.isEmpty())
				{
					viewsByAsset.put(a, Integer.valueOf((viewsByAsset.containsKey(a) ? viewsByAsset.get(a).intValue() : 0) + 1));
				}
				final String who = UsageAnalyticsUserService.viewer(FormHtml.str(r, CatalogPaths.AssetView.SESSION_REF), FormHtml.str(r, CatalogPaths.AssetView.VIEWED_BY));
				if (who != null)
				{
					viewers30.add(who);
				}
			}
		}
		final List<Long> decisionMinutes = new ArrayList<Long>();
		for (final Adaptation r : this.since(CatalogPaths.ACCESS_REQUEST, CatalogPaths.AccessRequest.REQUESTED_AT, since, pSession, cut))
		{
			final Date at = UsageAnalyticsUserService.date(r, CatalogPaths.AccessRequest.REQUESTED_AT), decided = UsageAnalyticsUserService.date(r, CatalogPaths.AccessRequest.DECIDED_AT);
			if (at != null)
			{
				requests.dates.add(at);
				if (decided != null)
				{
					decisionMinutes.add(Long.valueOf((decided.getTime() - at.getTime()) / 60000L));
				}
			}
		}
		final List<Long> closureMinutes = new ArrayList<Long>();
		for (final Adaptation r : this.since(CatalogPaths.DQ_ISSUE, CatalogPaths.DQIssue.OPENED_AT, since, pSession, cut))
		{
			final Date at = UsageAnalyticsUserService.date(r, CatalogPaths.DQIssue.OPENED_AT);
			if (at != null)
			{
				ticketsOpened.dates.add(at);
			}
		}
		for (final Adaptation r : this.since(CatalogPaths.DQ_ISSUE, CatalogPaths.DQIssue.RESOLVED_AT, since, pSession, cut))
		{
			final Date at = UsageAnalyticsUserService.date(r, CatalogPaths.DQIssue.OPENED_AT), done = UsageAnalyticsUserService.date(r, CatalogPaths.DQIssue.RESOLVED_AT);
			if (done != null)
			{
				ticketsClosed.dates.add(done);
				if (at != null)
				{
					closureMinutes.add(Long.valueOf((done.getTime() - at.getTime()) / 60000L));
				}
			}
		}
		// the tickets not closed today, whatever their age: counted by the engine
		final long openTickets = this.dataset.getSchemaNode().getNode(CatalogPaths.DQ_ISSUE) == null ? 0
			: ExplorerReads.size(this.dataset.getTable(CatalogPaths.DQ_ISSUE), "(" + CatalogPaths.DQIssue.STATUS.format() + "='OPEN' or " + CatalogPaths.DQIssue.STATUS.format()
				+ "='IN_PROGRESS' or " + CatalogPaths.DQIssue.STATUS.format() + "='RECOVERED')", pSession);
		// the alerts of 30 days by kind; one alert of each kind is kept to ask EBX the name of the kind in the reader's language
		final Map<String, Integer> alertKinds = new LinkedHashMap<String, Integer>();
		final Map<String, Adaptation> alertOfKind = new HashMap<String, Adaptation>();
		for (final Adaptation r : this.since(CatalogPaths.ALERT, CatalogPaths.Alert.CREATED_AT, since, pSession, cut))
		{
			final Date at = UsageAnalyticsUserService.date(r, CatalogPaths.Alert.CREATED_AT);
			if (at != null)
			{
				alerts.dates.add(at);
				final String k = FormHtml.str(r, CatalogPaths.Alert.KIND);
				if (!at.before(d30) && k != null)
				{
					alertKinds.put(k, Integer.valueOf((alertKinds.containsKey(k) ? alertKinds.get(k).intValue() : 0) + 1));
					if (!alertOfKind.containsKey(k))
					{
						alertOfKind.put(k, r);
					}
				}
			}
		}
		this.dates(CatalogPaths.TAG_SUGGESTION, Path.parse("./decidedAt"), since, pSession, tagDecisions, cut);
		// page
		w.add(DataQualityPane.style());
		w.add("<div class=\"ftdq\" style=\"padding:16px 20px\">");
		w.add("<div class=\"ftdq-title\">" + FormHtml.esc(DQText.t("usage.heading")) + "</div><div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("usage.sub")) + "</div>");
		if (!com.on.ebx.catalog.ebx.UsageEvents.recordsViews())
		{
			w.add("<div class=\"ftdq-muted\" style=\"margin-top:6px\">" + FormHtml.esc(DQText.t("usage.viewsOff")) + "</div>");
		}
		if (cut[0])
		{
			w.add("<div class=\"ftdq-muted\" style=\"margin-top:6px\">" + FormHtml.esc(DQText.t("usage.cut", Integer.valueOf(UsageAnalyticsUserService.ROWS_MAX))) + "</div>");
		}
		w.add("<div class=\"ftdq-dims\" style=\"grid-template-columns:repeat(auto-fit,minmax(150px,1fr));margin-top:14px\">");
		for (final Series s : new Series[] { views, requests, ticketsOpened, ticketsClosed, alerts, tagDecisions })
		{
			final int cur = s.between(d30, now), prev = s.between(d60, d30);
			w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(s.label) + "</div><div class=\"ftdq-dimval none\" style=\"color:#1d2433\">" + cur + "</div>"
				+ "<div class=\"ftdq-muted\">" + FormHtml.esc(UsageAnalyticsUserService.change(cur, prev)) + "</div>"
				+ DQCharts.spark(UsageAnalyticsUserService.weekly(s, 12)) + "</div>");
		}
		w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("usage.viewers")) + "</div><div class=\"ftdq-dimval none\" style=\"color:#1d2433\">" + viewers30.size()
			+ "</div><div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("usage.viewersSub")) + "</div></div>");
		w.add("</div>");
		w.add("<div class=\"ftdq-dims\" style=\"grid-template-columns:repeat(auto-fit,minmax(200px,1fr));margin-top:10px\">");
		w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("usage.decidedIn")) + "</div><div class=\"ftdq-dimval none\" style=\"color:#1d2433\">"
			+ FormHtml.esc(UsageAnalyticsUserService.duration(UsageAnalyticsUserService.median(decisionMinutes))) + "</div><div class=\"ftdq-muted\">" + FormHtml.esc(DQText.t("usage.decided", Integer.valueOf(decisionMinutes.size()))) + "</div></div>");
		w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("usage.closedIn")) + "</div><div class=\"ftdq-dimval none\" style=\"color:#1d2433\">"
			+ FormHtml.esc(UsageAnalyticsUserService.duration(UsageAnalyticsUserService.median(closureMinutes))) + "</div><div class=\"ftdq-muted\">"
			+ (openTickets < 0 ? "" : FormHtml.esc(DQText.t("usage.openNow", Long.valueOf(openTickets)))) + "</div></div>");
		final StringBuilder kinds = new StringBuilder();
		for (final Map.Entry<String, Integer> k : alertKinds.entrySet())
		{
			// the kind as EBX names it in the reader's language (the label of the enumerated value), not its code
			kinds.append(kinds.length() == 0 ? "" : " · ").append(FormHtml.esc(DataQualityPane.shown(alertOfKind.get(k.getKey()), CatalogPaths.Alert.KIND))).append(' ').append(k.getValue());
		}
		w.add("<div class=\"ftdq-dim\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("usage.alertsByKind")) + "</div><div class=\"ftdq-muted\" style=\"margin-top:8px\">"
			+ (kinds.length() == 0 ? FormHtml.esc(DQText.t("usage.noneShort")) : kinds.toString()) + "</div></div></div>");
		// 12 weeks
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("usage.weeks")) + "</div><div style=\"display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:12px\">");
		for (final Series s : new Series[] { views, requests, ticketsOpened, alerts })
		{
			final List<BigDecimal> weeks = UsageAnalyticsUserService.weekly(s, 12);
			final List<Object[]> bars = new ArrayList<Object[]>();
			for (int i = 0; i < weeks.size(); i++)
			{
				bars.add(new Object[] { UsageAnalyticsUserService.daysAgo(7 * (weeks.size() - 1 - i)), weeks.get(i), Boolean.FALSE });
			}
			w.add("<div class=\"ftdq-trendbox\" style=\"margin:0;max-width:none\"><div class=\"ftdq-dimname\">" + FormHtml.esc(DQText.t("usage.perWeek", s.label)) + "</div>" + DQCharts.volume(bars, null, null, 460, 120, false) + "</div>");
		}
		w.add("</div>");
		// most viewed
		final List<Map.Entry<String, Integer>> top = new ArrayList<Map.Entry<String, Integer>>(viewsByAsset.entrySet());
		java.util.Collections.sort(top, (a, b) -> b.getValue().intValue() - a.getValue().intValue());
		w.add("<div class=\"ftdq-h\">" + FormHtml.esc(DQText.t("usage.mostViewed")) + "</div>");
		if (top.isEmpty())
		{
			w.add("<div class=\"ftas-empty\">" + FormHtml.esc(DQText.t("usage.noViews")) + "</div>");
		}
		else
		{
			// the most viewed assets are read under the reader's session: one they may not read (or that is gone) is not in the answer,
			// and is never named, not by its key either; it is counted in the line under the table
			final List<Map.Entry<String, Integer>> examined = top.subList(0, Math.min(UsageAnalyticsUserService.TOP_EXAMINED, top.size()));
			final List<String> keys = new ArrayList<String>();
			for (final Map.Entry<String, Integer> e : examined)
			{
				keys.add(e.getKey());
			}
			final Map<String, Adaptation> readable = ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.ASSET), CatalogPaths.Asset.ASSET_KEY, keys, pSession);
			final StringBuilder rows = new StringBuilder();
			int shown = 0, notVisible = 0;
			for (final Map.Entry<String, Integer> e : examined)
			{
				if (shown >= UsageAnalyticsUserService.TOP_SHOWN)
				{
					break;
				}
				final Adaptation a = readable.get(e.getKey());
				final String name = a == null ? null : FormHtml.str(a, CatalogPaths.Asset.QUALIFIED_NAME);
				if (name == null)
				{
					notVisible++;
					continue;
				}
				rows.append("<tr><td>").append(FormHtml.link(a, name)).append("</td><td class=\"r\">").append(e.getValue()).append("</td></tr>");
				shown++;
			}
			if (shown > 0)
			{
				w.add("<table class=\"ftdq-table\"><thead><tr><th>" + FormHtml.esc(DQText.t("dq.run.asset")) + "</th><th class=\"r\">" + FormHtml.esc(DQText.t("usage.viewsCol")) + "</th></tr></thead><tbody>"
					+ rows + "</tbody></table>");
			}
			if (notVisible > 0)
			{
				w.add("<div class=\"ftdq-muted\" style=\"margin-top:8px\">" + FormHtml.esc(DQText.t("usage.notVisible", Integer.valueOf(notVisible))) + "</div>");
			}
		}
		w.add("</div>");
	}

	/** A date field of a row as its reader may see it. */
	private static Date date(final Adaptation pRow, final Path pField)
	{
		final Object v = FormHtml.value(pRow, pField);
		return v instanceof Date ? (Date) v : null;
	}

	/**
	 * Pure: who a view belongs to. The module writes {@code sessionRef} as {@code <login>|<yyyy-MM-dd>} on every view, and {@code viewedBy}
	 * only for a login that is also the key of a Person record; counting the latter left out every user without one.
	 */
	static String viewer(final String pSessionRef, final String pViewedBy)
	{
		if (pSessionRef != null)
		{
			final int bar = pSessionRef.lastIndexOf('|');
			final String login = bar > 0 ? pSessionRef.substring(0, bar) : bar < 0 ? pSessionRef : "";
			if (!login.trim().isEmpty())
			{
				return login.trim();
			}
		}
		return pViewedBy == null || pViewedBy.trim().isEmpty() ? null : pViewedBy.trim();
	}

	/** Pure: how the last 30 days compare with the 30 before: none, new, same, up or down. */
	static String changeKind(final int pCurrent, final int pPrevious)
	{
		return pPrevious == 0 ? (pCurrent == 0 ? "none" : "new") : pCurrent == pPrevious ? "same" : pCurrent > pPrevious ? "up" : "down";
	}

	private static String change(final int pCurrent, final int pPrevious)
	{
		final String kind = UsageAnalyticsUserService.changeKind(pCurrent, pPrevious);
		if ("none".equals(kind))
		{
			return DQText.t("usage.none");
		}
		if ("new".equals(kind))
		{
			return DQText.t("usage.new");
		}
		if ("same".equals(kind))
		{
			return DQText.t("usage.same");
		}
		return ("up".equals(kind) ? "▲ " : "▼ ") + DQText.t("usage.vs", Integer.valueOf(Math.abs(pCurrent - pPrevious)));
	}

	/** The date and time of an XPath date predicate. */
	static String stamp(final Date pDate)
	{
		return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH).format(pDate);
	}

	/**
	 * The rows of a table whose date is after {@code pSince}, newest first, at most {@link #ROWS_MAX}; {@code pCut[0]} is set when
	 * there are more. Read as {@code pSession}. Should the engine refuse the date predicate, the newest {@link #ROWS_MAX} rows are
	 * read and the old ones left out here: bounded either way.
	 */
	private List<Adaptation> since(final Path pTable, final Path pDate, final Date pSince, final Session pSession, final boolean[] pCut)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (this.dataset.getSchemaNode().getNode(pTable) == null)
		{
			return out;
		}
		final AdaptationTable table = this.dataset.getTable(pTable);
		if (table.getTableOccurrenceRootNode().getNode(pDate) == null)
		{
			return out;
		}
		final RequestSortCriteria newest = new RequestSortCriteria().add(pDate, false);
		ExplorerReads.Page page;
		try
		{
			page = ExplorerReads.page(table, "date-greater-than(" + pDate.format() + ",'" + UsageAnalyticsUserService.stamp(pSince) + "')", newest, UsageAnalyticsUserService.ROWS_MAX, pSession);
		}
		catch (final RuntimeException refused)
		{
			page = ExplorerReads.page(table, null, newest, UsageAnalyticsUserService.ROWS_MAX, pSession);
		}
		for (final Adaptation r : page.rows)
		{
			final Object at = FormHtml.value(r, pDate);
			if (at instanceof Date && !((Date) at).before(pSince))
			{
				out.add(r);
			}
		}
		if (page.total > page.rows.size())
		{
			pCut[0] = true;
		}
		return out;
	}

	private void dates(final Path pTable, final Path pField, final Date pSince, final Session pSession, final Series pOut, final boolean[] pCut)
	{
		for (final Adaptation r : this.since(pTable, pField, pSince, pSession, pCut))
		{
			final Date at = UsageAnalyticsUserService.date(r, pField);
			if (at != null)
			{
				pOut.dates.add(at);
			}
		}
	}

	static List<BigDecimal> weekly(final Series pSeries, final int pWeeks)
	{
		final List<BigDecimal> out = new ArrayList<BigDecimal>();
		for (int i = pWeeks - 1; i >= 0; i--)
		{
			out.add(BigDecimal.valueOf(pSeries.between(UsageAnalyticsUserService.daysAgo(7 * (i + 1)), UsageAnalyticsUserService.daysAgo(7 * i))));
		}
		return out;
	}

	static Date daysAgo(final int pDays)
	{
		final Calendar c = Calendar.getInstance();
		c.add(Calendar.DAY_OF_MONTH, -pDays);
		return c.getTime();
	}

	/** Pure: the median, the mean of the two middle values for an even count; null for no value. */
	static Long median(final List<Long> pValues)
	{
		if (pValues.isEmpty())
		{
			return null;
		}
		final List<Long> v = new ArrayList<Long>(pValues);
		java.util.Collections.sort(v);
		final int n = v.size();
		return n % 2 == 1 ? v.get(n / 2) : Long.valueOf(Math.round((v.get(n / 2 - 1).longValue() + v.get(n / 2).longValue()) / 2.0));
	}

	/** Minutes as "45 min", "6 h", "3 days", in the reader's language; a dash for no value. Plain text: the caller escapes it. */
	static String duration(final Long pMinutes)
	{
		if (pMinutes == null)
		{
			return "—";
		}
		final long m = pMinutes.longValue();
		return m < 1 ? DQText.t("usage.dur.underMinute") : m < 90 ? DQText.t("usage.dur.min", Long.valueOf(m)) : m < 48 * 60 ? DQText.t("usage.dur.h", Long.valueOf(Math.round(m / 60.0)))
			: DQText.t("usage.dur.days", Long.valueOf(Math.round(m / 1440.0)));
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// read-only page
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
