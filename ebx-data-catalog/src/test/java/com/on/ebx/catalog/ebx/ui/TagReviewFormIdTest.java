package com.on.ebx.catalog.ebx.ui;

import java.util.Arrays;

/**
 * Audit D-07: a tag suggestion is keyed by (column, tag); EBX formats that key with the column key in it, which can hold
 * the commas the review page cuts its posted list on and the spaces it trims. The checkbox value carries it encoded.
 */
public final class TagReviewFormIdTest
{
	public static void main(final String[] pArgs)
	{
		for (final String key : Arrays.asList("SRC:a,b.c|EMAIL", "SRC: x .y|PII", "SRC:O'Brien.col\\|x|TAG", "SRC:données.été|IBAN", "T:like a term|X"))
		{
			final String posted = TagReviewUserService.formId(key);
			TagReviewFormIdTest.check(posted.indexOf(',') < 0 && posted.equals(posted.trim()) && !posted.startsWith("T:"), "posted form of " + key);
			TagReviewFormIdTest.check(key.equals(TagReviewUserService.fromFormId(posted)), "round trip of " + key);
		}
		System.out.println("PASS: tag suggestion keys survive the review page's posted list (commas, spaces, quotes, pipes, accents; never read as a term id)");
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
