package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

/** Data quality (2026-11-25): the pure engine (checks, scores, statuses, rollups) and the pure helpers of the EBX engine. */
public final class DQEvaluationTest
{
	public static void main(final String[] pArgs)
	{
		DQEvaluationTest.checks();
		DQEvaluationTest.scoresAndStatus();
		DQEvaluationTest.rollups();
		DQEvaluationTest.engineHelpers();
		DQEvaluationTest.ranges();
		System.out.println("PASS: DQEvaluationTest (every rule type on values, failing keys, configuration errors, score/target/acceptable, weighted rollups by dimension, "
			+ "local EBX namespaces, qualified names, schedules, suggestion ranges)");
	}

	private static DQEvaluation.Check run(final String pType, final String pExpr, final String pMin, final String pMax, final List<String> pRef, final Object... pValues)
	{
		final DQEvaluation.Check c = new DQEvaluation.Check(new DQEvaluation.Rule(pType, pExpr, pMin, pMax), pRef, new Date(1800000000000L));
		for (int i = 0; i < pValues.length; i++)
		{
			c.accept("k" + i, pValues[i], null);
		}
		return c;
	}

	private static void eq(final Object pExpected, final Object pActual, final String pWhat)
	{
		if (pExpected == null ? pActual != null : !pExpected.equals(pActual))
		{
			throw new AssertionError(pWhat + ": expected " + pExpected + ", got " + pActual);
		}
	}

	private static void checks()
	{
		DQEvaluation.Check c = DQEvaluationTest.run("NOT_NULL", null, null, null, null, "a", null, " ", "b");
		DQEvaluationTest.eq(4L, c.evaluated(), "not null evaluated");
		DQEvaluationTest.eq(2L, c.failed(), "not null failed (null and blank)");
		DQEvaluationTest.eq(Arrays.asList("k1", "k2"), c.failedKeys(), "not null keys");
		DQEvaluationTest.eq(new BigDecimal("50.00"), c.score(), "not null score");

		c = DQEvaluationTest.run("UNIQUE", null, null, null, null, "x", "y", "x", "z", "x", null);
		DQEvaluationTest.eq(3L, c.failed(), "unique: every record of a duplicated value fails, nulls do not");
		DQEvaluationTest.eq(Arrays.asList("k0", "k2", "k4"), c.failedKeys(), "unique keys include the first holder");

		c = DQEvaluationTest.run("RANGE_CHECK", null, "0", "130", null, "12", "131", "-1", "abc", new BigDecimal("130"));
		DQEvaluationTest.eq(3L, c.failed(), "range: above, below and not a number");

		c = DQEvaluationTest.run("FORMAT_REGEX", "[A-Z0-9]{18}[0-9]{2}", null, null, null, "529900T8BM49AURSDO55", "BAD", "969500UP76J52A9OXU27");
		DQEvaluationTest.eq(1L, c.failed(), "LEI format");
		DQEvaluationTest.eq(null, c.configurationError(), "valid regex");
		c = DQEvaluationTest.run("FORMAT_REGEX", "(a+)+", null, null, null, "aaa");
		if (c.configurationError() == null) throw new AssertionError("nested repetition must be refused");
		c = DQEvaluationTest.run("FORMAT_REGEX", null, null, null, null, "x");
		if (c.configurationError() == null) throw new AssertionError("a format rule without a regex is a configuration error");

		c = DQEvaluationTest.run("ENUM_WHITELIST", "FR|DE| US ", null, null, null, "FR", "US", "UK", null);
		DQEvaluationTest.eq(1L, c.failed(), "allowed values trim and skip nulls");

		c = DQEvaluationTest.run("STRING_MAX_LENGTH", null, null, "3", null, "abc", "abcd");
		DQEvaluationTest.eq(1L, c.failed(), "max length");
		c = DQEvaluationTest.run("STRING_MIN_LENGTH", null, "2", null, null, "a", "ab");
		DQEvaluationTest.eq(1L, c.failed(), "min length");

		c = DQEvaluationTest.run("REFERENCE_CHECK", null, null, null, Arrays.asList("FR", "DE"), "FR", "XX");
		DQEvaluationTest.eq(1L, c.failed(), "reference check");
		c = DQEvaluationTest.run("REFERENCE_CHECK", null, null, null, null, "FR");
		if (c.configurationError() == null) throw new AssertionError("a reference check without its reference is a configuration error");

		final DQEvaluation.Check cross = new DQEvaluation.Check(new DQEvaluation.Rule("CROSS_FIELD", "<=", null, null), null, new Date());
		cross.accept("a", new Date(1000L), new Date(2000L));
		cross.accept("b", new Date(3000L), new Date(2000L));
		cross.accept("c", "5", "10");
		cross.accept("d", null, "10");
		DQEvaluationTest.eq(1L, cross.failed(), "comparison: start date after end date");

		final Date now = new Date(1800000000000L);
		c = DQEvaluationTest.run("FRESHNESS", null, "30", null, null, new Date(now.getTime() - 10L * 86400000L), new Date(now.getTime() - 40L * 86400000L), "not a date");
		DQEvaluationTest.eq(2L, c.failed(), "freshness: too old and not a date");
		c = DQEvaluationTest.run("FRESHNESS", null, null, null, null, new Date());
		if (c.configurationError() == null) throw new AssertionError("freshness without a maximum age is a configuration error");
		// 2026-12-01: a parameter that is not a number is a configuration error, not a rule that every record passes
		DQEvaluationTest.eq("dq.config.lengthNotNumber", new DQEvaluation.Check(new DQEvaluation.Rule("STRING_MAX_LENGTH", null, null, "abc"), null, null).configurationError(),
			"a maximum length that is not a number");
		DQEvaluationTest.eq("dq.config.lengthNotNumber", new DQEvaluation.Check(new DQEvaluation.Rule("STRING_MIN_LENGTH", null, null, null), null, null).configurationError(),
			"a minimum length without a number");
		DQEvaluationTest.eq(null, new DQEvaluation.Check(new DQEvaluation.Rule("STRING_MAX_LENGTH", "20", null, null), null, null).configurationError(), "a length given as the expression");
		DQEvaluationTest.eq("dq.config.rangeNotNumber", new DQEvaluation.Check(new DQEvaluation.Rule("RANGE_CHECK", null, "0", "x"), null, null).configurationError(),
			"a range bound that is not a number");
		DQEvaluationTest.eq(null, new DQEvaluation.Check(new DQEvaluation.Rule("RANGE_CHECK", null, "0", null), null, null).configurationError(), "a range with its minimum only");

		DQEvaluationTest.eq(null, DQEvaluationTest.run("NOT_NULL", null, null, null, null).score(), "an empty table has no score (Not run), not 100%");
		DQEvaluationTest.eq("NOT_RUN", DQEvaluation.status(DQEvaluation.score(0, 0), 95, 80), "an empty table reads Not run");
	}

	private static void scoresAndStatus()
	{
		DQEvaluationTest.eq(new BigDecimal("99.67"), DQEvaluation.score(300, 1), "score rounds to two decimals");
		DQEvaluationTest.eq("GOOD", DQEvaluation.status(new BigDecimal("95"), 95, 80), "target reached");
		DQEvaluationTest.eq("ACCEPTABLE", DQEvaluation.status(new BigDecimal("94.99"), 95, 80), "below target");
		DQEvaluationTest.eq("BAD", DQEvaluation.status(new BigDecimal("79.99"), 95, 80), "below acceptable");
		DQEvaluationTest.eq("BAD", DQEvaluation.status(new BigDecimal("89"), 90, 95), "acceptable above target is capped at the target");
		DQEvaluationTest.eq("NOT_RUN", DQEvaluation.status(null, 95, 80), "no score");
		DQEvaluationTest.eq("COMPLETENESS", DQEvaluation.defaultDimension("NOT_NULL"), "dimension of not null");
		DQEvaluationTest.eq("CONSISTENCY", DQEvaluation.defaultDimension("REFERENCE_CHECK"), "dimension of a reference check");
		DQEvaluationTest.eq("TIMELINESS", DQEvaluation.defaultDimension("FRESHNESS"), "dimension of freshness");
	}

	private static void rollups()
	{
		final DQEvaluation.Rollup r = DQEvaluation.rollup(Arrays.asList(
			new DQEvaluation.Scored(new BigDecimal("100"), "CRITICAL", "COMPLETENESS", "GOOD"),
			new DQEvaluation.Scored(new BigDecimal("50"), "LOW", "VALIDITY", "BAD"),
			new DQEvaluation.Scored(null, "HIGH", "VALIDITY", "NOT_RUN")));
		DQEvaluationTest.eq(new BigDecimal("91.67"), r.score, "weighted: (100*5 + 50*1) / 6");
		DQEvaluationTest.eq("ACCEPTABLE", r.status, "a failing low rule does not turn the scope red");
		DQEvaluationTest.eq(2, r.rules, "unscored rules are not counted");
		DQEvaluationTest.eq("{\"COMPLETENESS\":100.00,\"VALIDITY\":50.00}", r.dimensionsJson(), "scores by dimension");
		final DQEvaluation.Rollup bad = DQEvaluation.rollup(Arrays.asList(new DQEvaluation.Scored(new BigDecimal("60"), "HIGH", "VALIDITY", "BAD")));
		DQEvaluationTest.eq("BAD", bad.status, "a failing high rule turns the scope red");
		DQEvaluationTest.eq("NOT_RUN", DQEvaluation.rollup(Arrays.<DQEvaluation.Scored>asList()).status, "nothing scored");
		DQEvaluationTest.eq("BAD", DQEvaluation.worse("GOOD", "BAD"), "worse");
		final DQEvaluation.Rollup withError = DQEvaluation.rollup(Arrays.asList(new DQEvaluation.Scored(new BigDecimal("100"), "HIGH", "VALIDITY", "GOOD"),
			new DQEvaluation.Scored(null, "HIGH", "VALIDITY", "ERROR")));
		DQEvaluationTest.eq("ERROR", withError.status, "a rule in error stays visible in the roll-up");
		DQEvaluationTest.eq("ERROR", DQEvaluation.rollup(Arrays.asList(new DQEvaluation.Scored(null, "LOW", "VALIDITY", "ERROR"))).status, "only errors: Error, not Not run");
		// second review, point 5.3: a failing rule whose run then fails keeps its last score, so the roll-up does not rise
		final DQEvaluation.Rollup before = DQEvaluation.rollup(Arrays.asList(new DQEvaluation.Scored(new BigDecimal("100"), "HIGH", "VALIDITY", "GOOD"),
			new DQEvaluation.Scored(new BigDecimal("40"), "HIGH", "VALIDITY", "BAD")));
		final DQEvaluation.Rollup after = DQEvaluation.rollup(Arrays.asList(new DQEvaluation.Scored(new BigDecimal("100"), "HIGH", "VALIDITY", "GOOD"),
			new DQEvaluation.Scored(new BigDecimal("40"), "HIGH", "VALIDITY", "ERROR")));
		DQEvaluationTest.eq(before.score, after.score, "the rule in error still counts with its last measured score");
		DQEvaluationTest.eq(2, after.rules, "and is still counted");
		DQEvaluationTest.eq("ERROR", after.status, "the roll-up says a rule is in error");
		DQEvaluationTest.eq(Boolean.TRUE, Boolean.valueOf(DQEvaluation.keepsLastScore(true, false)), "a failed run keeps the last score");
		DQEvaluationTest.eq(Boolean.FALSE, Boolean.valueOf(DQEvaluation.keepsLastScore(true, true)), "a rule that cannot be measured has no score");
		DQEvaluationTest.eq(Boolean.FALSE, Boolean.valueOf(DQEvaluation.keepsLastScore(false, false)), "a measured run replaces the score");
	}

	/** Review of #18: bounds read from suggestions and the length rules the parser writes. */
	static void ranges()
	{
		DQEvaluationTest.eq(Arrays.asList("10", "20"), Arrays.asList(DQAutomation.range("10-20")), "a hyphen separates two bounds");
		DQEvaluationTest.eq(Arrays.asList("10", "20"), Arrays.asList(DQAutomation.range("10 - 20")), "spaced hyphen");
		DQEvaluationTest.eq(Arrays.asList("-5", "5"), Arrays.asList(DQAutomation.range("between -5 and 5")), "a negative lower bound");
		DQEvaluationTest.eq(Arrays.asList("-10", "-2"), Arrays.asList(DQAutomation.range("-10 to -2")), "two negative bounds");
		DQEvaluationTest.eq(Arrays.asList("1000", "2500.5"), Arrays.asList(DQAutomation.range("1,000..2,500.5")), "thousands separators");
		DQEvaluationTest.eq(Arrays.asList(null, "100"), Arrays.asList(DQAutomation.range("<= 100")), "an upper bound alone is a maximum");
		DQEvaluationTest.eq(Arrays.asList(null, "100"), Arrays.asList(DQAutomation.range("at most 100")), "at most");
		DQEvaluationTest.eq(Arrays.asList("0", null), Arrays.asList(DQAutomation.range(">= 0")), "a lower bound alone is a minimum");
		final java.util.regex.Pattern len = BoundedRegex.compileChecked(DQRuleParser.parse("between 3 and 5 characters").expression);
		if (!BoundedRegex.matchesOne(len, "abcd") || BoundedRegex.matchesOne(len, "ab")) throw new AssertionError("the length rule the parser writes runs under the regex guard");
		final java.util.regex.Pattern exact = BoundedRegex.compileChecked(DQRuleParser.parse("exactly 4 characters").expression);
		if (!BoundedRegex.matchesOne(exact, "a\nbc")) throw new AssertionError("an exact length counts line breaks");
	}

	private static void engineHelpers()
	{
		if (!DQEngine.isLocalNamespace("ebx://localhost:8080", null)) throw new AssertionError("localhost is this instance");
		if (!DQEngine.isLocalNamespace("ebx://127.0.0.1", null)) throw new AssertionError("loopback is this instance");
		if (DQEngine.isLocalNamespace("ebx://prod.example.com:8080", null)) throw new AssertionError("a remote instance is not local");
		if (!DQEngine.isLocalNamespace("ebx://mdm.example.com", "ebx://other, ebx://mdm.example.com")) throw new AssertionError("listed namespace is local");
		if (DQEngine.isLocalNamespace("jdbc://localhost", null)) throw new AssertionError("only ebx:// namespaces");
		DQEvaluationTest.eq(Arrays.asList("Companies", "Companies", "/root/Companies"), Arrays.asList(DQEngine.split("Companies/Companies/root/Companies")), "split");
		DQEvaluationTest.eq(Arrays.asList("Party", "InsuranceParty", "/root/Party/Individual"), Arrays.asList(DQEngine.split("Party/InsuranceParty/root/Party/Individual")), "split nested");
		if (DQEngine.split("FINANCE.REVENUE") != null || DQEngine.split("a/b/c") != null) throw new AssertionError("not an EBX table");
		final Date now = new Date(1800000000000L);
		if (!DQEngine.isDue("DAILY", null, now, false)) throw new AssertionError("never run is due");
		if (DQEngine.isDue("DAILY", new Date(now.getTime() - 3600000L), now, false)) throw new AssertionError("ran an hour ago");
		if (!DQEngine.isDue("DAILY", new Date(now.getTime() - 23L * 3600000L), now, false)) throw new AssertionError("daily after 23 h");
		if (DQEngine.isDue("MANUAL", null, now, true)) throw new AssertionError("manual never by schedule");
		if (DQEngine.isDue("ON_SCAN", new Date(0L), now, false) || !DQEngine.isDue("ON_SCAN", new Date(0L), now, true)) throw new AssertionError("on scan");
		DQEvaluationTest.eq(Arrays.asList("0", "130"), Arrays.asList(DQAutomation.range("BETWEEN 0 AND 130")), "range of a suggestion");
		DQEvaluationTest.eq(Arrays.asList("0", "130"), Arrays.asList(DQAutomation.range("amount2 BETWEEN 0 AND 130")), "a digit in the column name is not a bound");
		DQEvaluationTest.eq(Arrays.asList("10", "20"), Arrays.asList(DQAutomation.range("col_1: 10-20")), "hyphen between the bounds, a numbered column");
		DQEvaluationTest.eq(Arrays.asList("0.5", "1.5"), Arrays.asList(DQAutomation.range("ratio3 between 0.5 and 1.5")), "decimals");
		DQEvaluationTest.eq(Arrays.asList("-5.5", null), Arrays.asList(DQAutomation.range(">= -5.5")), "one bound");
	}
}
