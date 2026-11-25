package com.on.ebx.catalog.ebx.mcp;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Word matching of {@code catalog_search} (2026-09-30), deterministic and pure (no EBX type): a query
 * written by a person or an agent against catalog names written by systems.
 * <ul>
 * <li>words: accents dropped, lower case, split on anything not a letter or digit and inside camelCase
 * ({@code firstName}, {@code CustomerID} → first name, customer id), a plural reduced ({@code customers},
 * {@code companies}, {@code adresses});</li>
 * <li>a query word matches a text word exactly (1), as its start when it has three letters or more (0.9),
 * as two text words written together ({@code email} ~ {@code e mail}, 1), or with one typo when it has
 * five letters or more, two from nine (0.8);</li>
 * <li>a text's score is the share of query words it matches, 1.2 when they appear as the same phrase,
 * 0 below half (a one- or two-word query needs every word);</li>
 * <li>the query written as one word ({@code e mail} → {@code email}) is tried too.</li>
 * </ul>
 */
final class SearchMatcher
{
	private SearchMatcher()
	{
	}

	static List<String> words(final String pText)
	{
		final List<String> out = new ArrayList<String>();
		if (pText == null)
		{
			return out;
		}
		// a single letter tied by a hyphen or an underscore is one word: e-mail, E_MAIL, e-commerce, x-ray
		final String plain = Normalizer.normalize(pText, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replaceAll("(?<![A-Za-z0-9])([A-Za-z])[-_](?=[A-Za-z])", "$1");
		final String spaced = plain.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2");
		for (final String w : spaced.toLowerCase(Locale.ENGLISH).split("[^a-z0-9]+"))
		{
			if (!w.isEmpty()) out.add(SearchMatcher.stem(w));
		}
		return out;
	}

	/** Words that carry no meaning in a search, English and French. */
	static final java.util.Set<String> STOP = new java.util.HashSet<String>(java.util.Arrays.asList("a", "an", "the", "of", "for", "in", "on", "and", "or",
		"to", "with", "by", "le", "la", "l", "de", "d", "du", "un", "une", "et", "ou", "en", "pour", "par", "au", "aux", "sur", "avec"));

	/** The words of a query without the stop words (all of them kept when nothing else is left). */
	static List<String> query(final String pText)
	{
		final List<String> all = SearchMatcher.words(pText);
		final List<String> out = new ArrayList<String>();
		for (final String w : all)
		{
			if (!SearchMatcher.STOP.contains(w)) out.add(w);
		}
		return out.isEmpty() ? all : out;
	}

	/**
	 * The share of query words the table names that the column itself does not: what the table adds
	 * ("customer" in "customer email" for the EMAIL column of SALES.CUSTOMER), 0 when the column says it all.
	 */
	static double added(final List<String> pQuery, final List<String> pColumn, final List<String> pTable)
	{
		int added = 0;
		for (final String q : pQuery)
		{
			if (SearchMatcher.word(q, pColumn) == 0 && SearchMatcher.word(q, pTable) > 0) added++;
		}
		return pQuery.isEmpty() ? 0 : (double) added / pQuery.size();
	}

	/** The share of query words found somewhere in the text (0 to 1), without the partial-match threshold of {@link #score}. */
	static double covered(final List<String> pQuery, final List<String> pText)
	{
		int n = 0;
		for (final String q : pQuery)
		{
			if (SearchMatcher.word(q, pText) > 0) n++;
		}
		return pQuery.isEmpty() ? 0 : (double) n / pQuery.size();
	}

	/** A light plural reduction, English and French: companies → company, customers → customer, adresses → adresse; never under four letters. */
	static String stem(final String pWord)
	{
		if (pWord.length() > 4 && pWord.endsWith("ies")) return pWord.substring(0, pWord.length() - 3) + "y";
		if (pWord.length() > 3 && pWord.endsWith("s") && !pWord.endsWith("ss") && !pWord.endsWith("us") && !pWord.endsWith("is")) return pWord.substring(0, pWord.length() - 1);
		return pWord;
	}

	/** How well one query word matches the text: 0 to 1. */
	static double word(final String pQuery, final List<String> pText)
	{
		double best = 0;
		for (int i = 0; i < pText.size(); i++)
		{
			final String t = pText.get(i);
			if (t.equals(pQuery)) return 1;
			if (i + 1 < pText.size() && (t + pText.get(i + 1)).equals(pQuery)) return 1;
			if (pQuery.length() >= 3 && t.startsWith(pQuery)) best = Math.max(best, 0.9);
			else if (pQuery.length() >= 5 && Math.abs(t.length() - pQuery.length()) <= 2 && SearchMatcher.distance(pQuery, t) <= (pQuery.length() >= 9 ? 2 : 1))
			{
				best = Math.max(best, 0.8);
			}
		}
		return best;
	}

	/** 0 (no match), up to 1 (every word), 1.2 (the query as a phrase). */
	static double score(final List<String> pQuery, final List<String> pText)
	{
		if (pQuery.isEmpty() || pText.isEmpty())
		{
			return 0;
		}
		double best = SearchMatcher.scoreOnce(pQuery, pText);
		if (pQuery.size() > 1)
		{
			final StringBuilder joined = new StringBuilder();
			for (final String q : pQuery) joined.append(q);
			final List<String> one = new ArrayList<String>();
			one.add(joined.toString());
			best = Math.max(best, SearchMatcher.scoreOnce(one, pText));
		}
		return best;
	}

	static double scoreOnce(final List<String> pQuery, final List<String> pText)
	{
		double sum = 0;
		int matched = 0;
		for (final String q : pQuery)
		{
			final double w = SearchMatcher.word(q, pText);
			if (w > 0) matched++;
			sum += w;
		}
		if (matched == 0 || pQuery.size() <= 2 && matched < pQuery.size() || matched * 2 < pQuery.size())
		{
			return 0;
		}
		final double share = sum / pQuery.size();
		return matched == pQuery.size() && SearchMatcher.phrase(pQuery, pText) ? 1.2 : share;
	}

	static boolean phrase(final List<String> pQuery, final List<String> pText)
	{
		return (" " + String.join(" ", pText) + " ").contains(" " + String.join(" ", pQuery) + " ");
	}

	/**
	 * How well the query names a glossary label or synonym: its own score when it covers more than half of
	 * that label's words, 0.9 when it contains the whole label among other words ("customer email" contains
	 * the synonym "email"), else 0 ("adress" does not name "Adresse e-mail").
	 */
	static double names(final List<String> pQuery, final List<String> pLabel)
	{
		if (pLabel.isEmpty()) return 0;
		int covered = 0;
		for (final String t : pLabel)
		{
			if (SearchMatcher.word(t, pQuery) > 0 || SearchMatcher.coveredByPair(t, pQuery)) covered++;
		}
		if (covered == pLabel.size())
		{
			return Math.max(0.9, SearchMatcher.score(pQuery, pLabel));
		}
		return covered * 2 > pLabel.size() ? SearchMatcher.score(pQuery, pLabel) : 0;
	}

	/** A label word written as two query words ("e mail" in the query for "email"). */
	static boolean coveredByPair(final String pWord, final List<String> pQuery)
	{
		for (int i = 0; i + 1 < pQuery.size(); i++)
		{
			if ((pQuery.get(i) + pQuery.get(i + 1)).equals(pWord)) return true;
		}
		return false;
	}

	/** Levenshtein distance. */
	static int distance(final String pA, final String pB)
	{
		int[] previous = new int[pB.length() + 1];
		int[] current = new int[pB.length() + 1];
		for (int j = 0; j <= pB.length(); j++) previous[j] = j;
		for (int i = 1; i <= pA.length(); i++)
		{
			current[0] = i;
			for (int j = 1; j <= pB.length(); j++)
			{
				final int cost = pA.charAt(i - 1) == pB.charAt(j - 1) ? 0 : 1;
				current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
			}
			final int[] swap = previous;
			previous = current;
			current = swap;
		}
		return previous[pB.length()];
	}
}
