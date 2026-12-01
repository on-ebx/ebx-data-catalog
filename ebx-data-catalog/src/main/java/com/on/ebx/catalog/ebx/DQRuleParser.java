package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Data quality round 2 (2026-11-26): a rule written in plain words becomes a rule type and its parameters (natural-language
 * reads the rule template description and suggests the rule). Deterministic, so a steward gets the same answer every time and
 * can see why; when the sentence is not understood, {@link #parse} says which phrasings are.
 *
 * <p>English and French. Examples: "must not be empty", "is unique", "between 0 and 100", "at most 35 characters",
 * "one of FR, DE, IT", "has 18 alphanumeric characters and 2 digits", "is a two-letter code", "is an e-mail address",
 * "updated in the last 30 days", "must match [A-Z]{3}", "end date is after the start date".</p>
 */
public final class DQRuleParser
{
	private DQRuleParser()
	{
	}

	/** What a sentence was read as. */
	public static final class Parsed
	{
		public String type;
		public String expression;
		public String min;
		public String max;
		public String dimension;
		/** Plain words, in English: how the sentence was read (logs and tests; a screen asks {@link #reading(Locale)}). */
		public String reading;
		/** The bundle key of {@link #reading} ({@code dq.parser.read.*}) and its arguments: what a screen shows, in its reader's language. */
		public String readingKey;
		public String[] readingArgs = {};

		/** How the sentence was read, in {@code pLocale} (2026-12-01: the screen showed the English sentence to every reader). */
		public String reading(final Locale pLocale)
		{
			return this.readingKey == null ? this.reading
				: com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale == null ? Locale.ENGLISH : pLocale, this.readingKey, (Object[]) this.readingArgs);
		}
		/** True when the rule needs a second column (comparison, reference). */
		public boolean needsSecondColumn;

		@Override
		public String toString()
		{
			return this.type + (this.expression == null ? "" : " " + this.expression) + (this.min == null ? "" : " min=" + this.min)
				+ (this.max == null ? "" : " max=" + this.max);
		}
	}

	/**
	 * Phrasings understood, for the message when a sentence is not, in {@code pLocale} (the examples are sentences of that language: the
	 * parser reads English and French). 2026-12-01: was an English constant shown to every reader.
	 */
	public static String help(final Locale pLocale)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale == null ? Locale.ENGLISH : pLocale, "dq.parser.help");
	}

	private static final Map<String, Integer> WORDS = new LinkedHashMap<String, Integer>();
	static
	{
		final String[] en = { "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
			"fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty" };
		for (int i = 0; i < en.length; i++)
		{
			DQRuleParser.WORDS.put(en[i], Integer.valueOf(i));
		}
		final String[] fr = { "zéro", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf", "dix" };
		for (int i = 0; i < fr.length; i++)
		{
			DQRuleParser.WORDS.put(fr[i], Integer.valueOf(i));
		}
		DQRuleParser.WORDS.put("une", Integer.valueOf(1));
	}

	private static final String NUM = "(-?\\d+(?:[.,]\\d+)?)";
	private static final Pattern EXPLICIT_REGEX = Pattern.compile("(?:match(?:es)?|pattern|regex|format|motif|respecte)\\s*:?\\s*[`'\"/]?([\\^\\[\\(\\\\][^`'\"]*?|[A-Za-z0-9\\[\\]{}()\\\\|^$.*+?-]{3,})[`'\"/]?\\s*$");
	private static final Pattern BETWEEN = Pattern.compile("(?:between|entre)\\s+" + DQRuleParser.NUM + "\\s+(?:and|et)\\s+" + DQRuleParser.NUM);
	private static final Pattern LEN_EXACT = Pattern.compile("(?:exactly|exactement)\\s+(\\w+)\\s+(?:characters?|caract[eè]res?|chars?)");
	private static final Pattern LEN_MAX = Pattern.compile("(?:at most|no more than|up to|maximum(?: of)?|max\\.?|au plus|au maximum|pas plus de)\\s+(\\w+)\\s+(?:characters?|caract[eè]res?|chars?)");
	private static final Pattern LEN_MIN = Pattern.compile("(?:at least|no fewer than|minimum(?: of)?|min\\.?|au moins|au minimum)\\s+(\\w+)\\s+(?:characters?|caract[eè]res?|chars?)");
	private static final Pattern NUM_MIN = Pattern.compile("(?:at least|greater than or equal to|>=|no less than|au moins|sup[eé]rieur ou [eé]gal [aà])\\s+" + DQRuleParser.NUM + "(?!\\s*(?:characters?|caract))");
	private static final Pattern NUM_MAX = Pattern.compile("(?:at most|less than or equal to|<=|no more than|au plus|inf[eé]rieur ou [eé]gal [aà])\\s+" + DQRuleParser.NUM + "(?!\\s*(?:characters?|caract))");
	private static final Pattern POSITIVE = Pattern.compile("\\b(?:positive|greater than zero|above zero|strictement positif|positif)\\b");
	private static final Pattern FRESH = Pattern.compile("(?:in the last|within(?: the last)?|not older than|no older than|less than|dans les|depuis moins de|de moins de)\\s+(\\w+)\\s+(days?|jours?|weeks?|semaines?|months?|mois)");
	private static final Pattern ONE_OF = Pattern.compile("(?:one of|is in|among|in the list|l'une? des valeurs|parmi|valeurs? (?:possibles?|permises?)\\s*:?)\\s*:?\\s*\\(?([^()]+?)\\)?\\s*\\.?$");
	private static final Pattern PIECE = Pattern.compile("(?:(\\w+)\\s+(?:to|and|or|-|à|et|ou)\\s+)?(\\w+)\\s+(?:check |control )?(uppercase |capital |lowercase |majuscules? |minuscules? )?(alphanumeric characters?|alphanumerics?|letters? or digits?|letters?|digits?|numbers?|characters?|chiffres?|lettres?(?: ou chiffres?)?|caract[eè]res? alphanum[eé]riques?|caract[eè]res?)(?: check digits?| de contr[oô]le)?");
	private static final Pattern CODE = Pattern.compile("(\\w+)[- ](?:letter|lettres?) (?:code|country code|iso code|codes?)|code (?:à|a) (\\w+) lettres");
	private static final Pattern COMPARE = Pattern.compile("(?:is |must be |doit être |est )?(after|later than|before|earlier than|greater than|less than|not equal to|equal to|equals|the same as|apr[eè]s|avant|sup[eé]rieure? [aà]|inf[eé]rieure? [aà]|[eé]gale? [aà]|diff[eé]rente? de)\\s+(?:the |la |le |l')?([a-z][\\w ]*)$");

	/** Reads a sentence; null when it is not understood (show {@link #help}). */
	public static Parsed parse(final String pText)
	{
		if (pText == null || pText.trim().isEmpty())
		{
			return null;
		}
		final String raw = pText.trim();
		// same text, same positions, lower case: values are cut from the original
		final String norm = raw.replaceAll("\\s+", " ").replaceAll("[.;]+$", "").trim();
		final String t = norm.toLowerCase(Locale.ENGLISH);
		// an explicit regular expression wins
		final Matcher rx = DQRuleParser.EXPLICIT_REGEX.matcher(raw.replaceAll("[.;]+$", "").trim());
		if (rx.find() && DQRuleParser.looksLikeRegex(rx.group(1)))
		{
			String re = rx.group(1).trim();
			if (re.startsWith("^"))
			{
				re = re.substring(1);
			}
			if (re.endsWith("$"))
			{
				re = re.substring(0, re.length() - 1);
			}
			return DQRuleParser.p("FORMAT_REGEX", re, null, null, "VALIDITY", "the value matches the pattern " + re, "pattern", re);
		}
		if (t.matches(".*\\b(e-?mail|courriel|adresse électronique)\\b.*") && !t.matches(".*\\b(not empty|required|mandatory|obligatoire)\\b.*"))
		{
			return DQRuleParser.p("FORMAT_REGEX", "[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}", null, null, "VALIDITY", "the value is an e-mail address", "email");
		}
		if (t.matches(".*\\b(unique|no duplicates?|not duplicated|appears? once|only once|sans doublons?|une seule fois)\\b.*"))
		{
			return DQRuleParser.p("UNIQUE", null, null, null, "UNIQUENESS", "no two records have the same value", "unique");
		}
		if (t.matches(".*\\b(not (be )?(empty|blank|null|missing)|never (empty|blank|null|missing)|is required|are required|mandatory|must be (filled|provided|present|given)|must have a value|always (filled|present|has a value)|has an? |have an? |non vides?|obligatoires?|toujours renseign[ée]e?s?|doit être renseign[ée]e?)\\b.*")
			&& !DQRuleParser.PIECE.matcher(t).find() && !t.contains(" one of ") && !t.matches(".*\\b(between|entre|characters?|caract)\\b.*"))
		{
			return DQRuleParser.p("NOT_NULL", null, null, null, "COMPLETENESS", "every record has a value", "notNull");
		}
		final Matcher between = DQRuleParser.BETWEEN.matcher(t);
		if (between.find())
		{
			final String lo = between.group(1).replace(',', '.'), hi = between.group(2).replace(',', '.');
			// "between 9 and 15 letters or digits" is a length of letters or digits, not a value range
			final String pieces = DQRuleParser.pieces(t);
			if (pieces != null && pieces.contains("{" + lo + "," + hi + "}"))
			{
				return DQRuleParser.p("FORMAT_REGEX", pieces, null, null, "VALIDITY", "the value is " + pieces, "shape", pieces);
			}
			if (t.matches(".*\\b(characters?|caract[eè]res?|chars?|long)\\b.*"))
			{
				final Parsed p = DQRuleParser.p("STRING_MAX_LENGTH", null, lo, hi, "CONFORMITY", "between " + lo + " and " + hi + " characters", "lengthBetween", lo, hi);
				p.type = "FORMAT_REGEX";
				p.expression = "[\\s\\S]{" + lo + "," + hi + "}";
				p.min = null;
				p.max = null;
				return p;
			}
			return DQRuleParser.p("RANGE_CHECK", null, lo, hi, "VALIDITY", "the value is between " + lo + " and " + hi, "between", lo, hi);
		}
		Matcher m = DQRuleParser.LEN_EXACT.matcher(t);
		if (m.find() && DQRuleParser.number(m.group(1)) != null)
		{
			final Integer n = DQRuleParser.number(m.group(1));
			return DQRuleParser.p("FORMAT_REGEX", "[\\s\\S]{" + n + "}", null, null, "CONFORMITY", "exactly " + n + " characters", "lengthExact", String.valueOf(n));
		}
		m = DQRuleParser.LEN_MAX.matcher(t);
		if (m.find() && DQRuleParser.number(m.group(1)) != null)
		{
			final Integer n = DQRuleParser.number(m.group(1));
			return DQRuleParser.p("STRING_MAX_LENGTH", null, null, String.valueOf(n), "CONFORMITY", "at most " + n + " characters", "lengthMax", String.valueOf(n));
		}
		m = DQRuleParser.LEN_MIN.matcher(t);
		if (m.find() && DQRuleParser.number(m.group(1)) != null)
		{
			final Integer n = DQRuleParser.number(m.group(1));
			return DQRuleParser.p("STRING_MIN_LENGTH", null, String.valueOf(n), null, "CONFORMITY", "at least " + n + " characters", "lengthMin", String.valueOf(n));
		}
		m = DQRuleParser.FRESH.matcher(t);
		if (m.find() && DQRuleParser.number(m.group(1)) != null)
		{
			final int n = DQRuleParser.number(m.group(1)).intValue();
			final String unit = m.group(2);
			final int days = unit.startsWith("week") || unit.startsWith("semaine") ? n * 7 : unit.startsWith("month") || unit.startsWith("mois") ? n * 30 : n;
			return DQRuleParser.p("FRESHNESS", null, String.valueOf(days), null, "TIMELINESS", "the date is at most " + days + " days old", "fresh", String.valueOf(days));
		}
		m = DQRuleParser.ONE_OF.matcher(t);
		if (m.find())
		{
			final List<String> values = new ArrayList<String>();
			final String list = t.length() == norm.length() ? norm.substring(m.start(1), m.end(1)) : m.group(1);
			for (final String v : list.replaceAll("[.;)]+$", "").split("\\s*(?:,|;|\\||\\bor\\b|\\bou\\b|\\band\\b|\\bet\\b)\\s*"))
			{
				final String clean = v.trim().replaceAll("^[\"'(]+|[\"')]+$", "");
				if (!clean.isEmpty())
				{
					values.add(clean);
				}
			}
			if (values.size() >= 2)
			{
				final StringBuilder b = new StringBuilder();
				for (final String v : values)
				{
					b.append(b.length() == 0 ? "" : "|").append(v);
				}
				return DQRuleParser.p("ENUM_WHITELIST", b.toString(), null, null, "VALIDITY", "the value is one of " + values, "oneOf", String.join(", ", values));
			}
		}
		final Matcher code = DQRuleParser.CODE.matcher(t);
		if (code.find())
		{
			final Integer n = DQRuleParser.number(code.group(1) != null ? code.group(1) : code.group(2));
			if (n != null)
			{
				return DQRuleParser.p("FORMAT_REGEX", "[A-Z]{" + n + "}", null, null, "CONFORMITY", "a code of " + n + " capital letters", "code", String.valueOf(n));
			}
		}
		final String pieces = DQRuleParser.pieces(t);
		if (pieces != null)
		{
			return DQRuleParser.p("FORMAT_REGEX", pieces, null, null, "VALIDITY", "the value is " + pieces, "shape", pieces);
		}
		m = DQRuleParser.NUM_MIN.matcher(t);
		if (m.find())
		{
			return DQRuleParser.p("RANGE_CHECK", null, m.group(1).replace(',', '.'), null, "VALIDITY", "the value is at least " + m.group(1), "atLeast", m.group(1));
		}
		m = DQRuleParser.NUM_MAX.matcher(t);
		if (m.find())
		{
			return DQRuleParser.p("RANGE_CHECK", null, null, m.group(1).replace(',', '.'), "VALIDITY", "the value is at most " + m.group(1), "atMost", m.group(1));
		}
		if (DQRuleParser.POSITIVE.matcher(t).find())
		{
			return DQRuleParser.p("RANGE_CHECK", null, "0.000001", null, "VALIDITY", "the value is above zero", "positive");
		}
		m = DQRuleParser.COMPARE.matcher(t);
		if (m.find())
		{
			final String op = DQRuleParser.operator(m.group(1));
			if (op != null)
			{
				final Parsed p = DQRuleParser.p("CROSS_FIELD", op, null, null, "CONSISTENCY", "the value is " + m.group(1) + " " + m.group(2).trim()
					+ " (set the second glossary term or the secondary column to that field)", "compare." + DQRuleParser.operatorName(op), m.group(2).trim());
				p.needsSecondColumn = true;
				return p;
			}
		}
		if (t.matches(".*\\b(exists? in|found in|must reference|refers to|present in|existe dans|référence)\\b.*"))
		{
			final Parsed p = DQRuleParser.p("REFERENCE_CHECK", null, null, null, "CONSISTENCY",
				"the value exists in a reference column (set the secondary column to it)", "reference");
			p.needsSecondColumn = true;
			return p;
		}
		return null;
	}

	/** "18 alphanumeric characters and 2 digits" → [A-Z0-9]{18}[0-9]{2}; null when the sentence is not a sequence of pieces. */
	static String pieces(final String pText)
	{
		final Matcher m = DQRuleParser.PIECE.matcher(pText);
		final StringBuilder re = new StringBuilder();
		int count = 0;
		while (m.find())
		{
			// 2026-11-26: "9 to 15 letters or digits", "between 9 and 15 digits" are a range of lengths
			final Integer lo = m.group(1) == null ? null : DQRuleParser.number(m.group(1));
			final Integer n = DQRuleParser.number(m.group(2));
			if (n == null || n.intValue() <= 0 || n.intValue() > 200 || lo != null && (lo.intValue() < 0 || lo.intValue() > n.intValue()))
			{
				continue;
			}
			final String kind = m.group(4);
			final String casing = m.group(3) == null ? "" : m.group(3).trim();
			final String cls;
			if (kind.startsWith("alphanum") || kind.startsWith("letter or") || kind.startsWith("letters or") || kind.contains("ou chiffre") || kind.contains("alphanum"))
			{
				cls = casing.startsWith("lower") || casing.startsWith("minus") ? "[a-z0-9]" : "[A-Z0-9]";
			}
			else if (kind.startsWith("letter") || kind.startsWith("lettre"))
			{
				cls = casing.startsWith("lower") || casing.startsWith("minus") ? "[a-z]" : casing.isEmpty() ? "[A-Za-z]" : "[A-Z]";
			}
			else if (kind.startsWith("digit") || kind.startsWith("number") || kind.startsWith("chiffre"))
			{
				cls = "[0-9]";
			}
			else
			{
				cls = ".";
			}
			re.append(cls).append('{').append(lo == null ? "" : lo + ",").append(n).append('}');
			count++;
		}
		return count == 0 ? null : re.toString();
	}

	private static String operator(final String pWords)
	{
		final String w = pWords.toLowerCase(Locale.ENGLISH);
		if (w.startsWith("after") || w.startsWith("later") || w.startsWith("greater") || w.startsWith("apr") || w.startsWith("sup"))
		{
			return ">";
		}
		if (w.startsWith("before") || w.startsWith("earlier") || w.startsWith("less") || w.startsWith("avant") || w.startsWith("inf"))
		{
			return "<";
		}
		if (w.startsWith("not equal") || w.startsWith("diff"))
		{
			return "!=";
		}
		if (w.startsWith("equal") || w.startsWith("the same") || w.startsWith("égal") || w.startsWith("egal"))
		{
			return "=";
		}
		return null;
	}

	static Integer number(final String pWord)
	{
		if (pWord == null)
		{
			return null;
		}
		final String w = pWord.trim().toLowerCase(Locale.FRENCH);
		if (w.matches("\\d+"))
		{
			return Integer.valueOf(w);
		}
		return DQRuleParser.WORDS.get(w);
	}

	private static boolean looksLikeRegex(final String pCandidate)
	{
		if (pCandidate == null || pCandidate.trim().length() < 2 || !pCandidate.matches(".*[\\[\\]{}()\\\\|^$*+?].*"))
		{
			return false;
		}
		try
		{
			return BoundedRegex.compileChecked(pCandidate.trim()) != null;
		}
		catch (final IllegalArgumentException ex)
		{
			return false;
		}
	}

	/** The name of a comparison in the reading keys: gt, lt, ne, eq. */
	static String operatorName(final String pOperator)
	{
		return ">".equals(pOperator) ? "gt" : "<".equals(pOperator) ? "lt" : "!=".equals(pOperator) ? "ne" : "eq";
	}

	private static Parsed p(final String pType, final String pExpression, final String pMin, final String pMax, final String pDimension, final String pReading,
		final String pReadingKey, final String... pReadingArgs)
	{
		final Parsed p = new Parsed();
		p.type = pType;
		p.expression = pExpression;
		p.min = pMin;
		p.max = pMax;
		p.dimension = pDimension;
		p.reading = pReading;
		p.readingKey = "dq.parser.read." + pReadingKey;
		p.readingArgs = pReadingArgs == null ? new String[0] : pReadingArgs;
		return p;
	}
}
