package com.on.ebx.catalog.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.on.ebx.catalog.core.PreviewRules.Reason;
import com.on.ebx.catalog.core.PreviewRules.TagFacts;

/** The rule of the data preview: a value is shown only when everything known about its column says it may be. */
public final class PreviewRulesTest
{
	public static void main(final String[] pArgs)
	{
		final List<TagFacts> none = Collections.<TagFacts> emptyList();
		final TagFacts business = new TagFacts("INTERNAL", "BUSINESS");
		final TagFacts personal = new TagFacts("INTERNAL", "PERSONAL_DATA");
		final TagFacts payment = new TagFacts("RESTRICTED", "PAYMENT");

		// classification alone
		check(PreviewRules.column("PUBLIC", none, false) == Reason.SHOWN && PreviewRules.column("INTERNAL", none, false) == Reason.SHOWN, "Public and Internal are shown");
		check(PreviewRules.column(null, none, false) == Reason.UNCLASSIFIED && PreviewRules.column("", none, false) == Reason.UNCLASSIFIED
			&& PreviewRules.column("SOMETHING_NEW", none, false) == Reason.UNCLASSIFIED, "no classification, or one the rule does not know, is masked");
		check(PreviewRules.column("CONFIDENTIAL", none, false) == Reason.CONFIDENTIAL && PreviewRules.column("RESTRICTED", none, false) == Reason.RESTRICTED,
			"Confidential and Restricted are masked, and say so");

		// tags
		check(PreviewRules.column("INTERNAL", Arrays.asList(business), false) == Reason.SHOWN, "a business tag of an open sensitivity does not mask");
		check(PreviewRules.column("PUBLIC", Arrays.asList(business, personal), false) == Reason.PERSONAL_DATA, "a personal-data tag masks whatever the classification");
		check(PreviewRules.column("INTERNAL", Arrays.asList(payment), false) == Reason.SENSITIVE_TAG, "a tag of a closed sensitivity masks");
		check(PreviewRules.column("INTERNAL", Arrays.asList(TagFacts.unknown()), false) == Reason.UNKNOWN_TAG, "a tag the reader cannot read masks");
		check(PreviewRules.column("INTERNAL", null, false) == Reason.UNKNOWN_TAG, "tags the reader cannot read at all mask");
		check(PreviewRules.column("INTERNAL", Arrays.asList(new TagFacts(null, "BUSINESS")), false) == Reason.SENSITIVE_TAG
			&& PreviewRules.column("INTERNAL", Arrays.asList(new TagFacts("INTERNAL", null)), false) == Reason.SENSITIVE_TAG, "a tag without sensitivity or family masks");
		check(PreviewRules.column("INTERNAL", Arrays.asList(TagFacts.unknown(), payment, personal), false) == Reason.PERSONAL_DATA, "the most telling reason is given");
		check(PreviewRules.column("RESTRICTED", Arrays.asList(personal), false) == Reason.RESTRICTED, "the classification is said first");

		// a protected tag waiting for a review
		check(PreviewRules.column("INTERNAL", none, true) == Reason.PENDING_REVIEW, "a protected tag waiting for review masks a column that would be shown");
		check(PreviewRules.column(null, none, true) == Reason.PENDING_REVIEW && PreviewRules.column("CONFIDENTIAL", none, true) == Reason.CONFIDENTIAL,
			"the pending review never opens anything");

		// a table read at its source
		check(!PreviewRules.tableProtected("INTERNAL", none) && !PreviewRules.tableProtected("PUBLIC", Arrays.asList(business)), "an open table is not protected as a whole");
		check(PreviewRules.tableProtected(null, none) && PreviewRules.tableProtected("CONFIDENTIAL", none) && PreviewRules.tableProtected("INTERNAL", Arrays.asList(personal))
			&& PreviewRules.tableProtected("INTERNAL", null), "an unclassified, closed or personal-data table is protected as a whole");

		// values
		final StringBuilder longText = new StringBuilder();
		for (int i = 0; i < 400; i++)
		{
			longText.append('x');
		}
		final String cut = PreviewRules.cut(longText.toString());
		check(cut.length() == PreviewRules.VALUE_CHARS && cut.endsWith("…"), "a value is cut: " + cut.length());
		check("a b c".equals(PreviewRules.cut("a\nb\tc")) && PreviewRules.cut("a\u0001b").indexOf('\u0001') < 0 && PreviewRules.cut(null) == null, "control characters never go out");
		check(PreviewRules.ROWS == 20, "the row limit the guides state");
		System.out.println("PASS: data preview rule (classification, tags, pending review, protected table, value cut)");
	}

	private static void check(final boolean pOk, final String pWhy)
	{
		if (!pOk)
		{
			throw new AssertionError(pWhy);
		}
	}
}
