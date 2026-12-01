package com.on.ebx.catalog.ebx;

/** Data quality round 2 (2026-11-26): rules written in plain words, English and French. */
public final class DQRuleParserTest
{
	public static void main(final String[] pArgs)
	{
		DQRuleParserTest.is("Every legal entity has an LEI", "NOT_NULL", null, null, null);
		DQRuleParserTest.is("The country must not be empty.", "NOT_NULL", null, null, null);
		DQRuleParserTest.is("Le pays est obligatoire", "NOT_NULL", null, null, null);
		DQRuleParserTest.is("The customer number is unique", "UNIQUE", null, null, null);
		DQRuleParserTest.is("No duplicates", "UNIQUE", null, null, null);
		DQRuleParserTest.is("The discount is between 0 and 100", "RANGE_CHECK", null, "0", "100");
		DQRuleParserTest.is("Le taux est entre 0,5 et 2,5", "RANGE_CHECK", null, "0.5", "2.5");
		DQRuleParserTest.is("At most 35 characters", "STRING_MAX_LENGTH", null, null, "35");
		DQRuleParserTest.is("au moins trois caractères", "STRING_MIN_LENGTH", null, "3", null);
		DQRuleParserTest.is("exactly eleven characters", "FORMAT_REGEX", "[\\s\\S]{11}", null, null);
		DQRuleParserTest.is("An LEI has 18 alphanumeric characters and 2 check digits", "FORMAT_REGEX", "[A-Z0-9]{18}[0-9]{2}", null, null);
		// a range of lengths
		DQRuleParserTest.is("A tax ID has between 9 and 15 letters or digits", "FORMAT_REGEX", "[A-Z0-9]{9,15}", null, null);
		DQRuleParserTest.is("A tax ID has 9 to 15 letters or digits", "FORMAT_REGEX", "[A-Z0-9]{9,15}", null, null);
		DQRuleParserTest.is("Un code postal a 5 chiffres", "FORMAT_REGEX", "[0-9]{5}", null, null);
		DQRuleParserTest.is("A BIC has 4 letters, 2 letters and 2 letters or digits", "FORMAT_REGEX", "[A-Za-z]{4}[A-Za-z]{2}[A-Z0-9]{2}", null, null);
		DQRuleParserTest.is("A country is a two-letter code", "FORMAT_REGEX", "[A-Z]{2}", null, null);
		DQRuleParserTest.is("The status is one of ACTIVE, INACTIVE or PENDING", "ENUM_WHITELIST", "ACTIVE|INACTIVE|PENDING", null, null);
		DQRuleParserTest.is("valeurs permises : EUR, USD, GBP", "ENUM_WHITELIST", "EUR|USD|GBP", null, null);
		DQRuleParserTest.is("The contact is an e-mail address", "FORMAT_REGEX", "[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}", null, null);
		DQRuleParserTest.is("Updated in the last 30 days", "FRESHNESS", null, "30", null);
		DQRuleParserTest.is("within 2 weeks", "FRESHNESS", null, "14", null);
		DQRuleParserTest.is("must match ^[A-Z]{3}$", "FORMAT_REGEX", "[A-Z]{3}", null, null);
		DQRuleParserTest.is("The amount is positive", "RANGE_CHECK", null, "0.000001", null);
		DQRuleParserTest.is("at least 18", "RANGE_CHECK", null, "18", null);
		DQRuleParserTest.is("The end date is after the start date", "CROSS_FIELD", ">", null, null);
		DQRuleParserTest.is("The country code exists in the country table", "REFERENCE_CHECK", null, null, null);
		if (DQRuleParser.parse("make the data good") != null || DQRuleParser.parse("") != null)
		{
			throw new AssertionError("vague text must not be read as a rule");
		}
		System.out.println("PASS: DQRuleParserTest (mandatory, unique, ranges, lengths, character patterns, codes, lists, e-mail, freshness, regex, comparisons, references; English and French)");
	}

	private static void is(final String pText, final String pType, final String pExpr, final String pMin, final String pMax)
	{
		final DQRuleParser.Parsed p = DQRuleParser.parse(pText);
		if (p == null)
		{
			throw new AssertionError("not understood: " + pText);
		}
		if (!pType.equals(p.type) || !DQRuleParserTest.same(pExpr, p.expression) || !DQRuleParserTest.same(pMin, p.min) || !DQRuleParserTest.same(pMax, p.max))
		{
			throw new AssertionError(pText + ": expected " + pType + " " + pExpr + " " + pMin + " " + pMax + ", got " + p);
		}
	}

	private static boolean same(final String a, final String b)
	{
		return a == null ? b == null : a.equals(b);
	}
}
