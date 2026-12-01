package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 2026-12-01, review of the data quality screens: what the corrections hold, as far as it can be checked without EBX. The pure parts
 * are run (figures of the usage page, bounds, addresses); the parts that need a repository are read from the sources:
 * <ul>
 * <li>the Data quality tab, the rule's score tab, the run's tab and the usage page read through {@link ExplorerReads} and
 * {@link FormHtml} only (no request of their own, no lookup by key without the reader's session, no engine read without it), are
 * bounded, and ask {@code DQEngine.readableTable} before they list failing records;</li>
 * <li>no address of the module is written with a fixed context, no link to a file the route would refuse;</li>
 * <li>"Check the pipeline gate" only evaluates; the two services stop at 250 selected records;</li>
 * <li>every text these screens name is in both bundles;</li>
 * <li>the glossary script escapes the status it writes into markup and keeps the page's state from the table view; the style sheets
 * hold no shorthand the browser drops.</li>
 * </ul>
 * Argument: the repository's {@code ebx-data-catalog/src/main} folder (default: relative to the repository root).
 */
public final class ScreenReviewFixesTest
{
	private ScreenReviewFixesTest()
	{
	}

	private static File main;

	public static void main(final String[] pArgs) throws Exception
	{
		main = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main");
		pure();
		final String pane = java("ebx/ui/DataQualityPane.java"), rule = java("ebx/ui/RuleScorePane.java"), run = java("ebx/ui/DQRunPane.java"), usage = java("ebx/ui/UsageAnalyticsUserService.java");
		final String quality = java("ebx/ui/DataQualityUserService.java"), tools = java("ebx/ui/CatalogToolsUserService.java"), charts = java("ebx/ui/DQCharts.java");
		// ---- the four read-only screens read as their reader, through the bounded readers
		final String[][] readers = { { "DataQualityPane", pane }, { "RuleScorePane", rule }, { "DQRunPane", run }, { "UsageAnalyticsUserService", usage } };
		for (final String[] screen : readers)
		{
			for (final String forbidden : new String[] { ".createRequest()", "createRequestResult(", "CatalogRecords.byKey(", "DQObservability.readings(", "DQOperations.history(", "PipelineGate.lastChecks(",
				"DQEngine.occurrences(", "DQEngine.rulesOfScorecard(", ".getString(", "\"/ebx-data-catalog", "href='" })
			{
				check(!screen[1].contains(forbidden), screen[0] + " no longer uses " + forbidden);
			}
		}
		check(count(pane, "ExplorerReads.") >= 9, "the Data quality tab reads through ExplorerReads: " + count(pane, "ExplorerReads."));
		check(pane.contains("static final int RULES_MAX = 1000;") && pane.contains("static final int RULES_SHOWN = 50;") && pane.contains("static final int FAILING_RULES = 10;")
			&& pane.contains("static final int PARENTS_MAX = 1000;"), "the bounds of the tab are the documented ones");
		// a domain, a term, a product: keys first, then rules by chunks of keys (never a request per asset or column)
		final String rules = between(pane, "static Rules rules(", "/** The keys of the assets or columns of a record");
		check(!rules.contains("for (Adaptation") && !rules.contains("while ("), "no loop over the assets or columns of a record that reads their rules one by one");
		check(count(rules, "DataQualityPane.addRulesOf(") == 5 && between(pane, "private static void addRulesOf(", "/** The style sheet").contains("ExplorerReads.whereIn("), "rules found by chunks of keys");
		// the failing records: only where some failed, for the first rules, after the reader's right on the table
		final String failing = between(pane, "private static String failing(", "private static String cut(");
		check(failing.contains("DQEngine.readableTable(pSession, source)") && failing.indexOf("DQEngine.readableTable(pSession, source)") < failing.indexOf("lookupAdaptationByPrimaryKey"),
			"the reader's right on the business table is asked before any of its records is read");
		check(failing.contains("FormHtml.linked(pRule, DQRuleOccurrence.COLUMN)") && failing.contains("clear && !fieldHidden ?"), "the column through the field layer; a label only next to a clear value");
		final String rows = between(pane, "for (final Adaptation r : drawn)", "w.add(\"</tbody></table></div>\");");
		check(rows.contains("if (failed != null && failed.signum() > 0)") && rows.contains("listed < DataQualityPane.FAILING_RULES"), "failing records are read only where some failed, for the first rules");
		check(count(rows, "DataQualityPane.latestRuns(") == 1, "one request on the runs per rule drawn");
		check(rule.contains("failed != null && failed.signum() > 0 && RuleScorePane.downloadable(dataset, rule, session)") && rule.contains("DQEngine.readableTable(pSession, local.table())"),
			"the download of a rule is offered only where the route answers");
		check(rule.contains("ContextPaths.catalog() + \"rest/v1/dq/rules/\"") && tools.contains("ContextPaths.catalog() + \"rest/v1/policies/sources/\"") && pane.contains("FormHtml.esc(ContextPaths.catalog())"),
			"the addresses of the module go through ContextPaths");
		check(quality.contains("RuleScorePane.downloadable(this.dataset, occ, pCtx.getSession())") && !quality.contains("\"/ebx-data-catalog") && !tools.contains("\"/ebx-data-catalog"),
			"the service links only the files the route serves");
		check(run.contains("FormHtml.linked(run, DQRuleRun.OCCURRENCE)") && run.contains("FormHtml.linked(run, DQRuleRun.ASSET)") && run.contains("FormHtml.linked(run, DQRuleRun.COLUMN)"),
			"a run names its rule, asset and column only when the reader may read them");
		// ---- the usage page
		check(usage.contains("FieldAccess.open(pSession)") && usage.contains("\"date-greater-than(\"") && usage.contains("static final int WINDOW_DAYS = 84;") && usage.contains("ROWS_MAX"),
			"the usage page reads 84 days of each table, under the reader's field layer");
		check(!usage.contains("\"#\" +") && !usage.contains("titleCase(") && usage.contains("ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.ASSET)"),
			"no key of an asset is printed, no code of an alert kind; the most viewed assets are read as the reader");
		check(usage.contains("\"usage.page.title\"") && !usage.contains("\"usage.title\""), "the page has its own title (usage.title is the usage notes of a product)");
		// ---- services
		check(!tools.contains("PipelineGate.check(") && tools.contains("PipelineGate.evaluate(this.dataset, asset, this.locale, pCtx.getSession())"), "Check the pipeline gate only reads the verdict");
		for (final String[] service : new String[][] { { "DataQualityUserService", quality }, { "CatalogToolsUserService", tools } })
		{
			check(service[1].contains("static final int MAX_SELECTED = 250;") && service[1].contains("this.keys.size() >= MAX_SELECTED") && service[1].contains("\"dq.svc.tooMany\""),
				service[0] + " stops at 250 selected records, with a message");
			check(!service[1].contains("href='") && !service[1].contains("getLastStep().format())) + \"</p>"), service[0] + ": double-quoted links, the table by its label");
		}
		check(!quality.contains("setAllPrivileges(") && quality.contains("ModuleWrites.privileged(pContext,") && !quality.contains("DQRuleParser.HELP") && !quality.contains("\", min \""),
			"the answer to an anomaly is written as the module after the right check; no English literal of the parser");
		check(!charts.contains(">expected range<") && charts.contains("\"dq.chart.expectedRange\""), "the chart's label comes from the bundles");
		check(!pane.contains("\"never\""), "no English literal in the gate block");
		// ---- every text the screens name exists in both bundles
		final Set<String> keys = new TreeSet<String>();
		final Matcher named = Pattern.compile("\"((?:dq|usage|tools)\\.[A-Za-z0-9_.]*[A-Za-z0-9_])\"").matcher(pane + rule + run + usage + quality + tools + charts + java("ebx/CatalogCuration.java"));
		while (named.find())
		{
			keys.add(named.group(1));
		}
		keys.remove("dq.dimension"); // a prefix: DataQualityPane.dimensionName adds the code of the dimension
		check(keys.size() > 200, "the screens name their texts: " + keys.size());
		for (final String key : keys)
		{
			for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
			{
				final String text = Messages.get(Messages.class, locale, key);
				check(!key.equals(text), "text of " + key + " in " + locale);
				new java.text.MessageFormat(text, locale).format(new Object[] { Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3), Integer.valueOf(4) });
			}
		}
		check("Analyse d’usage".equals(Messages.get(Messages.class, Locale.FRENCH, "usage.page.title")), "the French title of the usage page");
		check(Messages.get(Messages.class, Locale.FRENCH, "tools.help.gate").contains("seulement lue") && !Messages.get(Messages.class, Locale.ENGLISH, "tools.help.gate").contains("the check is logged"),
			"the help of the gate button says it only reads");
		for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
		{
			check(!"glossary.actions".equals(Messages.get(Messages.class, locale, "glossary.actions")), "the heading of the glossary's actions column in " + locale);
		}
		// ---- the dimension of a rule is named as the tiles name it
		DQText.set(Locale.FRENCH);
		try
		{
			check("Complétude".equals(DataQualityPane.dimensionName("COMPLETENESS", "Completeness")) && "Mes règles".equals(DataQualityPane.dimensionName("COMPLETENESS", "Mes règles"))
				&& "Maison".equals(DataQualityPane.dimensionName("HOUSE", "Maison")), "a shipped dimension from the bundles, a renamed or added one by its own label");
		}
		finally
		{
			DQText.clear();
		}
		check(pane.contains("DataQualityPane.dimensionOf(r, dimensionNames)") && java("ebx/ui/CatalogForm.java").contains("DataQualityPane.dimensionOf(pRecord, null)"),
			"the rules table and the chips of the forms name a dimension the same way");
		// ---- static files
		final String glossary = text(new File(main, "resources/com/on/ebx/catalog/ebx/ui/glossary.js"));
		check(glossary.contains("esc(statusClass(t.status))") && glossary.contains(".replace(/[^a-z0-9_-]/g, '')") && !glossary.contains("class=\"' + statusClass("), "the status is escaped where it is written into markup");
		check(glossary.contains("data-ftg-key=") && glossary.contains("leaveFor(target.getAttribute('data-ftg-key'))") && count(glossary, "save('');") == 2 && glossary.contains("ftg-tbl-edit"),
			"the table view keeps the page's state and return origin, remembers the view, and has the edit entry");
		for (final String sheet : new String[] { "glossary.css", "find.css" })
		{
			final String css = text(new File(main, "webapp/www/common/stylesheets/catalog/" + sheet));
			final Matcher shorthand = Pattern.compile("font\\s*:[^;}]*[^;}\\s]\\s+inherit\\b").matcher(css.replaceAll("(?s)/\\*.*?\\*/", ""));
			check(!shorthand.find(), sheet + " holds no font shorthand ending in inherit (the browser drops the whole declaration)");
		}
		final String find = text(new File(main, "webapp/www/common/stylesheets/catalog/find.css"));
		check(find.contains(".ftf-bar .l{min-width:0;overflow:hidden;text-overflow:ellipsis") && find.contains("repeat(3,minmax(0,1fr))") && find.contains(".ftf-w.w1 .ftf-t"),
			"the bar label is cut in its column, the dashboard columns may shrink, a narrow list keeps the columns it has room for");
		check(pane.contains("repeat(auto-fit,minmax(110px,1fr))") && pane.contains(".ftdq-obs{display:flex;flex-wrap:wrap") && pane.contains("word-break:break-all"),
			"the tab wraps under 1,024 px instead of overflowing");
		System.out.println("PASS: ScreenReviewFixesTest (" + keys.size() + " texts of the data quality, tools and usage screens in both bundles; bounded, session-read panes; "
			+ "guarded download links; read-only gate check; selection capped at 250; glossary and style sheet fixes)");
	}

	/** The parts that run without EBX. */
	private static void pure()
	{
		// the median: the middle value, the mean of the two middle ones for an even count
		check(UsageAnalyticsUserService.median(new ArrayList<Long>()) == null, "no value, no median");
		check(Long.valueOf(5).equals(UsageAnalyticsUserService.median(longs(9, 5, 1))), "odd count");
		check(Long.valueOf(50).equals(UsageAnalyticsUserService.median(longs(1, 100, 40, 60))), "even count: the mean of the two middle values, not the upper one");
		check(Long.valueOf(80).equals(UsageAnalyticsUserService.median(longs(60, 100))) && Long.valueOf(7).equals(UsageAnalyticsUserService.median(longs(7))), "two values, one value");
		// the comparison with the previous period: never an arrow on a difference of zero
		check("none".equals(UsageAnalyticsUserService.changeKind(0, 0)) && "new".equals(UsageAnalyticsUserService.changeKind(3, 0)) && "same".equals(UsageAnalyticsUserService.changeKind(4, 4))
			&& "up".equals(UsageAnalyticsUserService.changeKind(5, 4)) && "down".equals(UsageAnalyticsUserService.changeKind(3, 4)), "the five cases of the comparison");
		// who a view belongs to: the login of the row, whether or not the user has a Person record
		check("alice".equals(UsageAnalyticsUserService.viewer("alice|2026-11-30", null)) && "a|b".equals(UsageAnalyticsUserService.viewer("a|b|2026-11-30", "P1"))
			&& "P1".equals(UsageAnalyticsUserService.viewer(null, "P1")) && UsageAnalyticsUserService.viewer(null, null) == null && UsageAnalyticsUserService.viewer("|2026-11-30", " ") == null,
			"the viewer of a view");
		// the date of an XPath predicate always carries its seconds
		final java.util.Calendar c = java.util.Calendar.getInstance();
		c.set(2026, java.util.Calendar.NOVEMBER, 30, 9, 5, 0);
		check("2026-11-30T09:05:00".equals(UsageAnalyticsUserService.stamp(c.getTime())), "a predicate date with its seconds: " + UsageAnalyticsUserService.stamp(c.getTime()));
		// bounds
		final boolean[] cut = new boolean[1];
		check(DataQualityPane.firstOf(Arrays.asList("a", "b", "c"), 2, cut).equals(new java.util.LinkedHashSet<String>(Arrays.asList("a", "b"))) && cut[0], "the first keys, and that some were left");
		final boolean[] whole = new boolean[1];
		check(DataQualityPane.firstOf(Arrays.asList("a", "b"), 2, whole).size() == 2 && !whole[0], "nothing left: not cut");
		// addresses: under the module's context, the identifier encoded
		check("EBX_TEST%3ACompanies%2Froot%2FLegal%20Entity".equals(DataQualityPane.urlValue("EBX_TEST:Companies/root/Legal Entity")), "a key in a URL");
		check("/ebx-data-catalog/rest/v1/dq/rules/42/failing.csv".equals(RuleScorePane.failingCsv("42")), "the file of a rule: " + RuleScorePane.failingCsv("42"));
		check("/ebx-data-catalog/rest/v1/policies/sources/My%20source%27s.sql".equals(CatalogToolsUserService.policiesSql("My source's")), "the policies of a source: " + CatalogToolsUserService.policiesSql("My source's"));
		System.setProperty(com.on.ebx.catalog.core.ContextPaths.CATALOG_PROPERTY, "/proxy/catalog");
		try
		{
			check("/proxy/catalog/rest/v1/dq/rules/42/failing.csv".equals(RuleScorePane.failingCsv("42")), "the context a reverse proxy publishes");
		}
		finally
		{
			System.clearProperty(com.on.ebx.catalog.core.ContextPaths.CATALOG_PROPERTY);
		}
		check(DataQualityPane.FAILING_SHOWN == 10 && RuleScorePane.RUNS_SHOWN == 60 && UsageAnalyticsUserService.ROWS_MAX == 20000 && DataQualityUserService.MAX_SELECTED == 250
			&& CatalogToolsUserService.MAX_SELECTED == 250, "the bounds");
		check(new Date().after(UsageAnalyticsUserService.daysAgo(1)), "daysAgo is in the past");
	}

	private static List<Long> longs(final long... pValues)
	{
		final List<Long> out = new ArrayList<Long>();
		for (final long v : pValues)
		{
			out.add(Long.valueOf(v));
		}
		return out;
	}

	private static String java(final String pFile) throws Exception
	{
		return text(new File(main, "java/com/on/ebx/catalog/" + pFile));
	}

	private static String text(final File pFile) throws Exception
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	private static String between(final String pText, final String pFrom, final String pTo)
	{
		final int a = pText.indexOf(pFrom);
		final int b = a < 0 ? -1 : pText.indexOf(pTo, a);
		check(a >= 0 && b > a, "the source holds " + pFrom + " ... " + pTo);
		return pText.substring(a, b);
	}

	private static int count(final String pText, final String pPart)
	{
		int n = 0;
		for (int i = pText.indexOf(pPart); i >= 0; i = pText.indexOf(pPart, i + pPart.length()))
		{
			n++;
		}
		return n;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
