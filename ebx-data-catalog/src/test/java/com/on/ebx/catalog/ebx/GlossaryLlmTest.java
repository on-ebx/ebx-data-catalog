package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Audit D3-10 (1.4.2): the terms sent in one call of the glossary pass are bounded, and narrowed to the ones close to the columns of that call. */
public final class GlossaryLlmTest
{
	private GlossaryLlmTest()
	{
	}

	public static void main(final String[] pArgs)
	{
		// at or under the cap: every term, in glossary order, exactly as before the cap existed
		final List<String> small = Arrays.asList("CUSTOMER Customer client", "ORDER Order commande", "COUNTRY Country pays");
		check(GlossaryLlm.pick(small, Arrays.asList("customer_id"), 3).equals(Arrays.asList(0, 1, 2)), "a glossary that fits is sent whole");
		check(GlossaryLlm.pick(small, Arrays.asList("customer_id"), 10).equals(Arrays.asList(0, 1, 2)), "a glossary under the cap is sent whole");
		// 2,000 terms, a cap of 100: a call is bounded and keeps the terms its columns talk about
		final List<String> big = new ArrayList<String>();
		for (int i = 0; i < 2000; i++) big.add("TERM" + i + " Concept number " + i);
		big.set(1500, "IBAN International Bank Account Number iban compte");
		big.set(1700, "EMAIL_ADDRESS Email address courriel");
		final List<Integer> picked = GlossaryLlm.pick(big, Arrays.asList("customerIban", "contact_email_address"), 100);
		check(picked.size() == 100, "the call is bounded to the cap: " + picked.size());
		check(picked.contains(1500) && picked.contains(1700), "the terms that share words with the columns are kept");
		check(new java.util.HashSet<Integer>(picked).size() == 100, "no term twice");
		for (int i = 1; i < picked.size(); i++) check(picked.get(i - 1) < picked.get(i), "glossary order is kept");
		// nothing in common: the first terms fill up, deterministically
		check(GlossaryLlm.pick(big, Arrays.asList("zzzz"), 5).equals(Arrays.asList(0, 1, 2, 3, 4)), "without a match the glossary order decides");
		check(GlossaryLlm.words("customerIban_ID").containsAll(Arrays.asList("customer", "iban")), "words split at camelCase and underscores");
		check(GlossaryLlm.maxTerms() == 200, "default cap is 200 when the property is not set");
		System.setProperty(GlossaryLlm.PROP_MAX_TERMS, "abc");
		check(GlossaryLlm.maxTerms() == 200, "an unreadable value falls back to the default");
		System.setProperty(GlossaryLlm.PROP_MAX_TERMS, "50");
		check(GlossaryLlm.maxTerms() == 50, "the property sets the cap");
		System.clearProperty(GlossaryLlm.PROP_MAX_TERMS);
		System.out.println("PASS: GlossaryLlmTest (cap per call, narrowing by the call's columns, property)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
