package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 1.4.5: the marketplace search in server mode (a catalog larger than one page) follows the glossary. Seen on 2026-11-20: with 702
 * results "chiffre d'affaires" found nothing although the term Net revenue carries that synonym and two columns carry the term.
 */
public final class GlossaryWordsTest
{
	public static void main(final String[] args) throws Exception
	{
		final List<String> typed = ListWindow.words("chiffre d'affaires");
		check(typed.equals(Arrays.asList("chiffre", "d", "affaires")), "the search box cuts the phrase at the apostrophe: " + typed);

		final String netRevenue = GlossaryWords.text("Net revenue", Arrays.asList("revenue", "CA", "chiffre d'affaires", "turnover", "sales"));
		check(GlossaryWords.holds(netRevenue, typed), "a synonym of several words is found by its words");
		check(GlossaryWords.holds(netRevenue, ListWindow.words("TURNOVER")) && GlossaryWords.holds(netRevenue, ListWindow.words("net rev")), "case ignored, a fragment is enough, the label counts");
		check(!GlossaryWords.holds(netRevenue, ListWindow.words("chiffre mensuel")), "every word must be there");
		check(!GlossaryWords.holds(netRevenue, Collections.<String>emptyList()) && !GlossaryWords.holds(netRevenue, null), "no word: nothing matches");
		check(GlossaryWords.holds(GlossaryWords.text("Société", Arrays.asList("Entité légale")), ListWindow.words("societe legale")), "accents ignored on both sides");
		check(GlossaryWords.text(null, null).isEmpty() && GlossaryWords.text("IBAN", "not a list").equals("IBAN") && GlossaryWords.text("A", Arrays.asList("b", null)).equals("A\nb"),
			"text of a term: label, then the synonyms that exist");

		final Map<String, String> terms = new LinkedHashMap<String, String>();
		terms.put("NET_REVENUE", netRevenue);
		terms.put("AOV", GlossaryWords.text("Average order value", Arrays.asList("AOV", "panier moyen")));
		terms.put("", GlossaryWords.text("chiffre d'affaires", null));
		terms.put("GROSS", GlossaryWords.text("Gross revenue", Arrays.asList("chiffre d'affaires brut")));
		check(GlossaryWords.codes(terms, typed, 10).equals(new java.util.LinkedHashSet<String>(Arrays.asList("NET_REVENUE", "GROSS"))), "codes of the terms found, a term without code left out: " + GlossaryWords.codes(terms, typed, 10));
		check(GlossaryWords.codes(terms, typed, 1).equals(Collections.singleton("NET_REVENUE")), "never more codes than the bound");
		check(GlossaryWords.codes(terms, ListWindow.words("zzz"), 10).isEmpty() && GlossaryWords.codes(null, typed, 10).isEmpty(), "nothing found: empty, never null");

		final Set<String> found = new HashSet<String>(Arrays.asList("DEMO_H2:FINANCE.REVENUE"));
		check(GlossaryWords.anyOf(Arrays.<Object>asList("DEMO_H2:SALES.ORDERS", "DEMO_H2:FINANCE.REVENUE"), found), "a product is reached through one member asset");
		check(!GlossaryWords.anyOf(Arrays.<Object>asList("DEMO_H2:SALES.ORDERS"), found) && !GlossaryWords.anyOf(null, found) && !GlossaryWords.anyOf("x", found)
			&& !GlossaryWords.anyOf(Arrays.<Object>asList("DEMO_H2:FINANCE.REVENUE"), Collections.<String>emptySet()), "no member found, no list, no key: not reached");

		// the wiring: the server search of the marketplace must go through the glossary for assets AND for products
		if (args.length > 0)
		{
			final String source = new String(Files.readAllBytes(new File(args[0], "MarketplaceUserService.java").toPath()), StandardCharsets.UTF_8);
			final int start = source.indexOf("java.util.Set<String> searchKeys("), end = source.indexOf("\n\t}\n", start);
			check(start > 0 && end > start, "searchKeys found in MarketplaceUserService");
			final String body = source.substring(start, end);
			check(body.contains("this.termAssets(pAuthorization, words)") && body.contains("ListWindow.anyOf(CatalogPaths.Asset.ASSET_KEY, termAssets)"), "the asset search adds the assets the glossary leads to");
			check(body.contains("GlossaryWords.anyOf(FormHtml.value(p, CatalogPaths.DataProduct.ASSETS), termAssets)"), "a product is found through a member asset the glossary leads to");
			check(body.contains("termAssets.retainAll(assetKeys)"), "only assets the reader was served lead to a product");
			check(source.contains("access.visible(this.dataset, CatalogPaths.COLUMN, link).size() < link.size()"), "a reader who may not see the link of a column to its term gets no glossary match");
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
