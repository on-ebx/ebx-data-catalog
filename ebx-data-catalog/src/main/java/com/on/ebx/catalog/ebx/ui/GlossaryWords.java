package com.on.ebx.catalog.ebx.ui;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The words of the glossary in a search (1.4.5): a term is found when its label and synonyms hold every word typed, accents
 * and case ignored, the way {@link ListWindow#words} reads the search box. Pure: no ON EBX read here.
 */
final class GlossaryWords
{
	private GlossaryWords()
	{
	}

	/** A text as the search compares it: accents dropped, lower case. */
	static String fold(final String pText)
	{
		return pText == null ? "" : Normalizer.normalize(pText, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ENGLISH);
	}

	/** The searchable text of a term: its label, then each synonym, one per line. */
	static String text(final String pLabel, final Object pSynonyms)
	{
		final StringBuilder sb = new StringBuilder(pLabel == null ? "" : pLabel);
		if (pSynonyms instanceof List) for (final Object synonym : (List<?>) pSynonyms)
		{
			if (synonym != null) sb.append('\n').append(synonym);
		}
		return sb.toString();
	}

	/** True when every word is a fragment of the text. Never true without words. */
	static boolean holds(final String pText, final List<String> pWords)
	{
		if (pWords == null || pWords.isEmpty()) return false;
		final String folded = GlossaryWords.fold(pText);
		for (final String word : pWords)
		{
			if (word == null || word.isEmpty() || folded.indexOf(GlossaryWords.fold(word)) < 0) return false;
		}
		return true;
	}

	/** The codes of the terms whose text ({@link #text}) holds every word, in the order given, at most {@code pMax}. */
	static Set<String> codes(final Map<String, String> pTextByCode, final List<String> pWords, final int pMax)
	{
		final Set<String> out = new LinkedHashSet<String>();
		if (pTextByCode == null) return out;
		for (final Map.Entry<String, String> term : pTextByCode.entrySet())
		{
			if (out.size() >= pMax) break;
			if (term.getKey() != null && !term.getKey().isEmpty() && GlossaryWords.holds(term.getValue(), pWords)) out.add(term.getKey());
		}
		return out;
	}

	/** True when one of the references of a list field (foreign keys as ON EBX returns them) is one of the keys. */
	static boolean anyOf(final Object pReferences, final Set<String> pKeys)
	{
		if (!(pReferences instanceof List) || pKeys == null || pKeys.isEmpty()) return false;
		for (final Object reference : (List<?>) pReferences)
		{
			if (reference != null && pKeys.contains(String.valueOf(reference))) return true;
		}
		return false;
	}
}
