package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;

/** Review of #18: the XPath the engine uses to narrow search candidates is a superset of what the Java check accepts. */
public final class SearchEngineFilterTest
{
	public static void main(final String[] pArgs)
	{
		check(null == filter("customer orders"), "free text alone: no asset filter (columns are narrowed instead)");
		check("./kind='TABLE'".equals(filter("kind:table")), "a code is compared as stored: " + filter("kind:table"));
		check("./kind='BUSINESS_VIEW'".equals(filter("kind:\"business view\"")), "spaces become underscores: " + filter("kind:\"business view\""));
		check(filter("sensitivity:confidential status:active").contains("./sensitivity='CONFIDENTIAL'") && filter("sensitivity:confidential status:active").contains(" and "),
			"clauses are combined with and: " + filter("sensitivity:confidential status:active"));
		// 2026-12-01: a negated code is "empty, or another code" (an asset without a kind is not a table), and != is that negation
		check("(osd:is-null(./kind) or ./kind!='TABLE')".equals(filter("-kind:table")), "a negated code: " + filter("-kind:table"));
		check("(osd:is-null(./kind) or ./kind!='TABLE')".equals(filter("kind!=table")), "!= is the negation: " + filter("kind!=table"));
		check("./kind='TABLE'".equals(filter("-kind!=table")), "a double negation: " + filter("-kind!=table"));
		check(null == filter("-owner:smith") && null == filter("-customer"), "a negated reference or word is left to the Java check");
		check("(./dqStatus='NOT_RUN' or osd:is-null(./dqStatus))".equals(filter("dq:not_run")), "not run is also no status yet: " + filter("dq:not_run"));
		check("(osd:is-not-null(./dqStatus) and ./dqStatus!='NOT_RUN')".equals(filter("-dq:\"not run\"")), "run at least once: " + filter("-dq:\"not run\""));
		check("(./gateMode='BLOCK' or ./gateVerdict='BLOCK')".equals(filter("gate:block")) && null == filter("-gate:block"), "the gate: " + filter("gate:block"));
		check("./certified=true".equals(filter("certified:yes")) && "./certified=true".equals(filter("-certified:no")), "certified needs the flag: " + filter("certified:yes"));
		// 2026-12-01: "not certified now" is the flag off, or a flag with an end date (whether it is past is the Java check's)
		final String notCertified = "(osd:is-null(./certified) or ./certified=false or osd:is-not-null(./certifiedUntil))";
		check(notCertified.equals(filter("certified:no")) && notCertified.equals(filter("-certified:yes")) && notCertified.equals(filter("certified!=yes")),
			"not certified also covers an expired one: " + filter("certified:no"));
		check("./kind='TABLE'".equals(filter("kind>table")), "an operator a code does not have is read as ':' (and warned about): " + filter("kind>table"));
		// what the request can compare beyond codes: as wide as the Java check
		check("80".equals(CatalogSearch.numberLiteral("80%")) && "97.5".equals(CatalogSearch.numberLiteral(" 97.5 ")) && null == CatalogSearch.numberLiteral("bad")
			&& null == CatalogSearch.numberLiteral("1e3") && null == CatalogSearch.numberLiteral("80' or 1=1"), "a number of a clause, or nothing");
		check("not(date-less-than(./lastSeen,'2026-11-02T00:00:00.000'))".equals(CatalogSearch.dayFilter("./lastSeen", ">", "2026-11-01")), "after a day: from the next day");
		check("not(date-less-than(./lastSeen,'2026-11-01T00:00:00.000'))".equals(CatalogSearch.dayFilter("./lastSeen", ">=", "2026-11-01")), "from a day");
		check("date-less-than(./lastSeen,'2026-11-01T00:00:00.000')".equals(CatalogSearch.dayFilter("./lastSeen", "<", "2026-11-01")), "before a day");
		check("date-less-than(./lastSeen,'2026-12-01T00:00:00.000')".equals(CatalogSearch.dayFilter("./lastSeen", "<=", "2026-11-30")), "until a day: before the next one, across a month");
		check("(not(date-less-than(./lastSeen,'2026-11-01T00:00:00.000')) and date-less-than(./lastSeen,'2026-11-02T00:00:00.000'))".equals(CatalogSearch.dayFilter("./lastSeen", ":", "2026-11-01")),
			"on a day");
		check(null == CatalogSearch.dayFilter("./lastSeen", ">", "2026-11") && null == CatalogSearch.dayFilter("./lastSeen", ">", "2026-13-45") && null == CatalogSearch.dayFilter("./lastSeen", ">", "x'y"),
			"not a day: no filter");
		check("./assetKey='a' or ./assetKey='O''Brien'".equals(CatalogSearch.anyOf("./assetKey", java.util.Arrays.asList("a", "O'Brien"))), "keys are quoted");
		check(null == filter("kind:x'y"), "a value that is not a plain code is left to the Java check");
		check(null == filter("owner:smith"), "a reference (owner, domain, source) is left to the Java check");
		check("./dqStatus='BAD'".equals(filter("dq:bad")), "a quality status word: " + filter("dq:bad"));
		check(null == filter("dq>80"), "a quality comparison is not one of the stored codes (the reader's request compares the score)");
		System.out.println("PASS: SearchEngineFilterTest (engine pre-filter on stored codes only, negations and references left to the Java check)");
	}

	private static String filter(final String pQuery)
	{
		final List<String> warnings = new ArrayList<String>();
		return CatalogSearch.assetFilter(CatalogSearch.parse(pQuery, warnings));
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
