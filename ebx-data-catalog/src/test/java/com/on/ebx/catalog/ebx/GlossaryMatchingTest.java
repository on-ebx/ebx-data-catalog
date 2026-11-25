package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Offline: the term candidates of a column from its name, business name and tags (no EBX). */
public final class GlossaryMatchingTest
{
	public static void main(final String[] pArgs)
	{
		final List<GlossaryMatching.Term> terms = new ArrayList<GlossaryMatching.Term>();
		terms.add(new GlossaryMatching.Term("VAT_NUMBER", "VAT number", Arrays.asList("VAT ID", "Numéro de TVA"), Arrays.asList("VAT_NUMBER")));
		terms.add(new GlossaryMatching.Term("COUNTRY", "Country", null, null));
		terms.add(new GlossaryMatching.Term("CUSTOMER", "Customer", Arrays.asList("Client"), null));
		terms.add(new GlossaryMatching.Term("UDI_DI", "UDI-DI", null, Arrays.asList("UDI")));
		terms.add(new GlossaryMatching.Term("BASIC_UDI_DI", "Basic UDI-DI", null, Arrays.asList("UDI")));
		terms.add(new GlossaryMatching.Term("GTIN", "GTIN", Arrays.asList("EAN"), Arrays.asList("GTIN")));

		// the whole name is the label, the synonym, or the business name
		GlossaryMatchingTest.best(terms, "VAT_NUMBER", null, null, null, "VAT_NUMBER", "NAME", 65);
		GlossaryMatchingTest.best(terms, "vatId", null, null, null, "VAT_NUMBER", "NAME", 60);
		GlossaryMatchingTest.best(terms, "NUMERO_DE_TVA", null, null, null, "VAT_NUMBER", "NAME", 60);
		GlossaryMatchingTest.best(terms, "C_NO", "VAT number", null, null, "VAT_NUMBER", "NAME", 70);
		GlossaryMatchingTest.best(terms, "Address/Country", null, null, null, "COUNTRY", "NAME", 65);
		GlossaryMatchingTest.best(terms, "CLIENT", null, null, null, "CUSTOMER", "NAME", 60);
		// the label followed by one key word: weaker
		GlossaryMatchingTest.best(terms, "CUSTOMER_ID", null, null, null, "CUSTOMER", "NAME", 50);
		GlossaryMatchingTest.best(terms, "countryCode", null, null, null, "COUNTRY", "NAME", 50);
		// but never after a synonym: ACCOUNT_CODE is not the key of a customer
		GlossaryMatchingTest.none(terms, "CLIENT_ID", null, null, null);
		// a word inside a longer name is not the term
		GlossaryMatchingTest.none(terms, "CUSTOMER_SEGMENT_NAME", null, null, null);
		GlossaryMatchingTest.none(terms, "COUNTRY_OF_BIRTH_ID", null, null, null);
		GlossaryMatchingTest.none(terms, "VAT_RATE", null, null, null);
		// a tag the term alone carries: applied 75, only suggested 55
		GlossaryMatchingTest.best(terms, "TAX_REF", null, Arrays.asList("VAT_NUMBER"), null, "VAT_NUMBER", "TAG", 75);
		final Map<String, Integer> suggested = new HashMap<String, Integer>();
		suggested.put("VAT_NUMBER", Integer.valueOf(88));
		GlossaryMatchingTest.best(terms, "TAX_REF", null, null, suggested, "VAT_NUMBER", "TAG", 55);
		// a tag two terms carry does not propose anything alone (FIRST_NAME is not a last name)...
		GlossaryMatchingTest.none(terms, "DEVICE_REF", null, Arrays.asList("UDI"), null);
		// ...but supports a name match: the stronger plus 10
		GlossaryMatchingTest.best(terms, "UDI_DI", null, Arrays.asList("UDI"), null, "UDI_DI", "NAME", 75);
		// name and tag together: the stronger plus 10
		GlossaryMatchingTest.best(terms, "EAN", null, Arrays.asList("GTIN"), null, "GTIN", "TAG", 85);
		GlossaryMatchingTest.best(terms, "VAT_NUMBER", "VAT number", Arrays.asList("VAT_NUMBER"), null, "VAT_NUMBER", "TAG", 85);
		// nothing to go on
		GlossaryMatchingTest.none(terms, "", null, Collections.<String>emptyList(), null);
		GlossaryMatchingTest.none(terms, null, null, null, null);
		System.out.println("PASS: glossary term candidates from name, synonyms, business name and carried tags");
	}

	static void best(final List<GlossaryMatching.Term> pTerms, final String pName, final String pBusiness, final List<String> pTags, final Map<String, Integer> pSuggested,
		final String pTerm, final String pOrigin, final int pConfidence)
	{
		final List<GlossaryMatching.Candidate> found = GlossaryMatching.candidates(pTerms, pName, pBusiness, pTags, pSuggested);
		GlossaryMatchingTest.check(!found.isEmpty(), pName + ": no candidate");
		final GlossaryMatching.Candidate c = found.get(0);
		GlossaryMatchingTest.check(pTerm.equals(c.term) && pOrigin.equals(c.origin) && c.confidence == pConfidence,
			pName + ": expected " + pTerm + "/" + pOrigin + "/" + pConfidence + ", got " + GlossaryMatchingTest.dump(found));
	}

	static void none(final List<GlossaryMatching.Term> pTerms, final String pName, final String pBusiness, final List<String> pTags, final Map<String, Integer> pSuggested)
	{
		final List<GlossaryMatching.Candidate> found = GlossaryMatching.candidates(pTerms, pName, pBusiness, pTags, pSuggested);
		GlossaryMatchingTest.check(found.isEmpty(), pName + ": expected nothing, got " + GlossaryMatchingTest.dump(found));
	}

	static String dump(final List<GlossaryMatching.Candidate> pFound)
	{
		final StringBuilder sb = new StringBuilder();
		for (final GlossaryMatching.Candidate c : pFound)
		{
			sb.append('[').append(c.term).append(' ').append(c.origin).append(' ').append(c.confidence).append(": ").append(c.evidence).append(']');
		}
		return sb.toString();
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
