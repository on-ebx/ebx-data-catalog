package com.on.ebx.catalog.ebx;

/** Audit D3-11: what the masked mode sends to the language model is the shape of a value (length and character classes), never one of its characters. */
public final class TaggingMaskTest
{
	public static void main(final String[] args)
	{
		same("99 99 99 99 99", Tagging.mask("06 12 34 56 78"), "a phone number grouped by two keeps no digit (it used to keep six of ten)");
		same("+99 9 99 99 99 99", Tagging.mask("+33 6 12 34 56 78"), "international phone");
		same("aaaa99@aaaaaaa.aa", Tagging.mask("user42@example.fr"), "e-mail");
		same("A.Aaaa@aaa-aaaaa.aaa", Tagging.mask("J.Dupu@acm-paris.com"), "case of letters and separators are the shape");
		same("AA99 9999 9999 9999 9999 9999 999", Tagging.mask("FR76 3000 6000 0112 3456 7890 189"), "IBAN");
		same("Aa aa", Tagging.mask("Li wu"), "short name, shape only");
		same("", Tagging.mask(""), "empty value");
		same("a", Tagging.mask("x"), "one letter");
		same("9", Tagging.mask("7"), "one digit");
		same("aa", Tagging.mask("ab"), "two characters");
		same("99", Tagging.mask("42"), "two digits are not shown");
		same("A9", Tagging.mask("Z9"), "mixed short id");
		same("AAA-9999", Tagging.mask("ABC-1234"), "short identifier");
		// Unicode: letters of any script and digits of any script, a surrogate pair counts once, symbols are hidden
		same("Aaaaa", Tagging.mask("Élise"), "accented capital");
		same("aaaa", Tagging.mask("张伟明林"), "CJK letters");
		same("99", Tagging.mask("١٢"), "Arabic-Indic digits");
		same("a*a", Tagging.mask("a😀a"), "an emoji (surrogate pair) is one hidden character");
		same("a a", Tagging.mask("a a"), "a no-break space is a space");
		same("*", Tagging.mask("€"), "a currency symbol outside ASCII is hidden");
		// invariant: no letter or digit of the input survives in the output, for a sample of values
		final String[] samples = { "06 12 34 56 78", "user42@example.fr", "FR7630006000011234567890189", "Li Wu", "x", "42", "Élise 1", "O'Brien" };
		for (final String s : samples)
		{
			final String m = Tagging.mask(s);
			check(m.codePointCount(0, m.length()) == s.codePointCount(0, s.length()), "length kept: " + s);
			for (int i = 0; i < m.length(); i++)
			{
				final char c = m.charAt(i);
				if (Character.isLetterOrDigit(c))
				{
					check(c == 'a' || c == 'A' || c == '9', "'" + c + "' leaked from '" + s + "' into '" + m + "'");
				}
			}
		}
		System.out.println("PASS: TaggingMaskTest");
	}

	private static void same(final String pExpected, final String pActual, final String pMessage)
	{
		check(pExpected.equals(pActual), pMessage + " (expected '" + pExpected + "', got '" + pActual + "')");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
