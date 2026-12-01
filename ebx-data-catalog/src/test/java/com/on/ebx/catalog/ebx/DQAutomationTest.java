package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 2026-12-01: where rule occurrences come from without anyone typing them, the parts that need no repository: the bounds read from
 * a text, when a template's rule is switched off and on again, the roll-ups a batch defers, the names the catalog gives a rule, the
 * bound of a model constraint.
 */
public final class DQAutomationTest
{
	private DQAutomationTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		DQAutomationTest.ranges();
		DQAutomationTest.switches();
		DQAutomationTest.batches();
		DQAutomationTest.names();
		DQAutomationTest.bounds();
		System.out.println("PASS: DQAutomationTest (bounds read from a text, rules switched off and on with their reason, one roll-up per batch, rule names from the bundles, numeric model bounds only)");
	}

	private static void ranges()
	{
		// two numbers and a comma, nothing else: two bounds (it had become the single number 0130, a minimum)
		range("0", "130", "0,130");
		range("0", "130", "[0, 130]");
		range("0", "130", "(0;130)");
		range("1", "2", "1,2");
		range("-5", "5", "-5,5");
		range("0.5", "1.5", "0.5, 1.5");
		// a number written with thousands separators stays one number
		range("1000", null, "1,000");
		range("12345678", null, "12,345,678");
		range("10200", null, "10,200");
		range("1000", "2000", "1,000..2,000");
		range("0", "1000000", "between 0 and 1,000,000");
		range(null, "1000", "at most 1,000");
		// any other comma between two digits is a decimal comma
		range("0.5", "1.5", "0,5 to 1,5");
		range("0.130", "0.250", "between 0,130 and 0,250");
		range("1.25", null, ">= 1,25");
		range("0", "1.5", "entre 0 et 1,5");
		// the negation is read before the word it negates
		range("5", null, "not less than 5");
		range("5", null, "no fewer than 5");
		range("5", null, "not below 5");
		range(null, "5", "not more than 5");
		range(null, "5", "no more than 5");
		range(null, "5", "not greater than 5");
		range("5", null, "pas moins de 5");
		range(null, "5", "pas plus de 5");
		range(null, "5", "less than 5");
		range("5", null, "at least 5");
		range(null, "100", "max 100");
		range("0", null, "> 0");
		range(null, "10", "x < 10");
		// what already held
		range("10", "20", "10-20");
		range("-10", "-2", "-10 to -2");
		range("0", "130", "amount2 BETWEEN 0 AND 130");
		range("18", "65", "age >= 18 and age <= 65");
		range(null, null, "no number here");
		range(null, null, null);
	}

	private static void range(final String pMin, final String pMax, final String pText)
	{
		final List<String> got = Arrays.asList(DQAutomation.range(pText));
		check(Arrays.asList(pMin, pMax).equals(got), "\"" + pText + "\" reads as " + Arrays.asList(pMin, pMax) + ", got " + got);
	}

	private static void switches()
	{
		// the column lost the term or the tag of an automated template: off, with the catalog's reason; nothing to do when already off
		check(DQAutomation.OFF_NO_LONGER.equals(DQAutomation.switchFor(true, false, true, true, false, Boolean.FALSE)), "a rule whose column no longer qualifies is switched off");
		check(DQAutomation.OFF_NO_LONGER.equals(DQAutomation.switchFor(true, false, true, true, true, Boolean.FALSE)), "also when the same save approves the template");
		check(DQAutomation.switchFor(false, false, true, true, false, Boolean.FALSE) == null && DQAutomation.switchFor(false, true, true, true, true, Boolean.FALSE) == null,
			"already off: left alone, and not switched on by an approval");
		// the column qualifies again: only a rule the catalog had switched off for that reason comes back
		check("ON".equals(DQAutomation.switchFor(false, true, true, true, false, Boolean.TRUE)), "the catalog switches back on what it had switched off");
		check(DQAutomation.switchFor(false, false, true, true, false, Boolean.TRUE) == null, "a rule a steward switched off stays off");
		check(DQAutomation.switchFor(true, false, true, true, false, Boolean.TRUE) == null, "a rule that is on and qualifies: nothing");
		// a save that changes the template's status takes its rules with it; one that does not leaves the switch alone
		check("OFF".equals(DQAutomation.switchFor(true, false, false, false, true, Boolean.TRUE)), "a template retired switches its rules off");
		check("ON".equals(DQAutomation.switchFor(false, false, true, true, true, Boolean.TRUE)), "a template approved switches its rules on");
		check(DQAutomation.switchFor(true, false, false, false, false, Boolean.TRUE) == null, "a save that keeps the status keeps the switch");
		// a template that is not automated places and removes nothing; an unknown column decides nothing
		check(DQAutomation.switchFor(true, false, true, false, false, Boolean.FALSE) == null, "automation off: the column's terms decide nothing");
		check(DQAutomation.switchFor(true, false, true, true, false, null) == null, "a column that is gone decides nothing");
		// a column in the scope of a template: by term, or by one of its tags
		final List<String> none = Collections.<String> emptyList();
		check(DQAutomation.qualifies("LEI", none, Arrays.asList("LEI", "COMPANY"), none), "by glossary term");
		check(DQAutomation.qualifies(null, Arrays.asList("PII", "EMAIL"), none, Arrays.asList("EMAIL")), "by tag");
		check(!DQAutomation.qualifies("COUNTRY", Arrays.asList("PII"), Arrays.asList("LEI"), Arrays.asList("EMAIL")) && !DQAutomation.qualifies(null, none, Arrays.asList("LEI"), none),
			"neither: out of scope");
		// the reason is recognised in any language of the bundles, and nothing else is
		final String en = com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, Locale.ENGLISH, DQAutomation.OFF_NO_LONGER);
		final String fr = com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, Locale.FRENCH, DQAutomation.OFF_NO_LONGER);
		check(!en.equals(fr) && !en.equals(DQAutomation.OFF_NO_LONGER) && en.startsWith("Switched off by the catalog") && fr.startsWith("Désactivée par le catalogue"),
			"the reason is a text of both bundles: " + en + " / " + fr);
		check(DQAutomation.isOffMessage(en, DQAutomation.OFF_NO_LONGER) && DQAutomation.isOffMessage(" " + fr + " ", DQAutomation.OFF_NO_LONGER), "recognised in English and in French");
		check(!DQAutomation.isOffMessage(en, DQAutomation.OFF_MODEL) && DQAutomation.isOffMessage(en, null), "each reason is its own; any of them with no key");
		check(!DQAutomation.isOffMessage("12 of 40 records failed.", null) && !DQAutomation.isOffMessage(null, null) && !DQAutomation.isOffMessage("", DQAutomation.OFF_MODEL),
			"the message of a run is not a reason of the catalog");
		// the columns of a tag are found by the request
		check("./tags='PII' or ./tags='O''Neil'".equals(DQAutomation.anyOf("./tags", Arrays.asList("PII", "O'Neil"))) && DQAutomation.anyOf("./tags", none) == null,
			"one of the tags, quoted; nothing for no tag");
	}

	private static void batches() throws Exception
	{
		// outside a batch nothing is collected (the roll-up runs at once and needs a repository)
		DQAutomation.rollup(null, null, Collections.<String> emptySet(), Collections.<String> emptySet());
		final DQAutomation.Batch batch = DQAutomation.open();
		try
		{
			check(batch != null && DQAutomation.open() == null, "one batch per thread: an inner one joins the outer");
			DQAutomation.rollup(null, null, Arrays.asList("c1", "c2"), Arrays.asList("a1"));
			DQAutomation.rollup(null, null, Arrays.asList("c2", "c3"), Arrays.asList("a1", "a2"));
			DQAutomation.close(null);
			DQAutomation.rollup(null, null, Arrays.asList("c4"), Collections.<String> emptySet());
		}
		finally
		{
			DQAutomation.close(batch);
		}
		check(batch.columns.equals(new java.util.LinkedHashSet<String>(Arrays.asList("c1", "c2", "c3", "c4"))) && batch.assets.equals(new java.util.LinkedHashSet<String>(Arrays.asList("a1", "a2"))),
			"every roll-up asked during the batch is collected once: " + batch.columns + " " + batch.assets);
		final DQAutomation.Batch next = DQAutomation.open();
		check(next != null && next.columns.isEmpty(), "a closed batch leaves the thread clean");
		DQAutomation.close(next);
		// a body that fails closes its batch too
		try
		{
			DQAutomation.batch(null, null, new ModuleWrites.Body()
			{
				@Override
				public void run() throws com.orchestranetworks.service.OperationException
				{
					throw new IllegalStateException("stop");
				}
			});
			throw new AssertionError("the failure of the body goes on");
		}
		catch (final IllegalStateException expected)
		{
			final DQAutomation.Batch after = DQAutomation.open();
			check(after != null, "a failed batch is closed");
			DQAutomation.close(after);
		}
		// a batch in which nothing asked for a roll-up does none
		DQAutomation.batch(null, null, new ModuleWrites.Body()
		{
			@Override
			public void run()
			{
				// nothing changed
			}
		});
	}

	private static void names()
	{
		eq("Mandatory (email)", DQAutomation.ruleName(Locale.ENGLISH, "NOT_NULL", "email"), "the label of the type and the column");
		eq("Obligatoire (email)", DQAutomation.ruleName(Locale.FRENCH, "NOT_NULL", "email"), "in French");
		eq("Longueur maximale", DQAutomation.ruleName(Locale.FRENCH, "STRING_MAX_LENGTH", null), "without a column");
		eq("Rule", DQAutomation.ruleName(Locale.ENGLISH, null, null), "no type");
		eq("Règle (lei)", DQAutomation.ruleName(Locale.FRENCH, null, "lei"), "no type, in French");
		eq("BRAND_NEW (x)", DQAutomation.ruleName(Locale.ENGLISH, "BRAND_NEW", "x"), "a type the bundles do not name yet: its code, never a key");
		for (final String type : new String[] { "NOT_NULL", "UNIQUE", "RANGE_CHECK", "FORMAT_REGEX", "ENUM_WHITELIST", "STRING_MAX_LENGTH", "STRING_MIN_LENGTH", "REFERENCE_CHECK", "CROSS_FIELD",
			"FRESHNESS", "XPATH_PREDICATE", "EXTERNAL" })
		{
			for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
			{
				final String name = DQAutomation.ruleName(locale, type, null);
				check(!name.equals(type) && !name.contains("_") && !name.startsWith("dq."), "every rule type of the model has a name in " + locale + ": " + type + " gives " + name);
			}
		}
		check(DQAutomation.ruleName(Locale.ENGLISH, "NOT_NULL", new String(new char[400]).replace('\0', 'x')).length() == 255, "cut to the field");
	}

	private static void bounds()
	{
		eq("0", DQAutomation.bound(Integer.valueOf(0)), "an integer bound");
		eq("130.5", DQAutomation.bound(new java.math.BigDecimal("130.5")), "a decimal bound");
		eq("10000000000", DQAutomation.bound(new java.math.BigDecimal("1E+10")), "no exponent");
		check(DQAutomation.bound(new java.util.Date()) == null, "a date bound gives no range rule (its text was 'Thu Nov 12 ...', which a range rule cannot compare)");
		check(DQAutomation.bound("2026-01-01") == null && DQAutomation.bound(null) == null && DQAutomation.bound(Double.valueOf(Double.NaN)) == null, "nor a text, nothing, or not a number");
	}

	private static void eq(final String pExpected, final String pGot, final String pWhat)
	{
		if (!pExpected.equals(pGot))
		{
			throw new AssertionError(pWhat + ": expected " + pExpected + ", got " + pGot);
		}
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
