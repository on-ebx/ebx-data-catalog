package com.on.ebx.catalog.rest;

import java.util.Locale;

/**
 * Audit D2-12 (lot L6): the texts of the anonymous approval page and of its refusals come from the bundles, in the locale of the
 * caller; the access request refusals too. No repository.
 */
public final class ApprovalPageTextsTest
{
	public static void main(final String[] pArgs)
	{
		final String[] kinds = { "APPROVED", "REJECTED", "EXPIRED", "COMMENT_REQUIRED", "BAD_REQUEST", "FAILED", "RATE_LIMITED", "INVALID" };
		for (final String kind : kinds)
		{
			final String en = ApprovalResource.message(Locale.ENGLISH, kind);
			final String fr = ApprovalResource.message(Locale.FRENCH, kind);
			check(kind + " has no bundle key left in the English page", !en.contains("approval."));
			check(kind + " has no bundle key left in the French page", !fr.contains("approval."));
			check(kind + " differs between the languages", !en.equals(fr));
		}
		check("a French caller reads French", ApprovalResource.message(Locale.FRENCH, "INVALID").contains("Lien non valide"));
		check("an unknown kind is the invalid-link page", ApprovalResource.message(Locale.ENGLISH, "whatever").equals(ApprovalResource.message(Locale.ENGLISH, "INVALID")));
		check("no locale reads English", ApprovalResource.message(null, "APPROVED").contains("Request approved"));
		check("the rate limit page tells to wait", ApprovalResource.message(Locale.ENGLISH, "RATE_LIMITED").contains("Wait a minute"));
		for (final String key : new String[] { "approval.title", "approval.intro", "approval.requester", "approval.product", "approval.asset", "approval.purpose",
			"approval.duration", "approval.days", "approval.reason", "approval.comment", "approval.approve", "approval.refuse", "approval.note", "approval.unknownRequest",
			"approval.bodyNotJson", "approval.noLink", "approval.governanceOnly", "access.refusal.requesterOnlyAdmin", "access.refusal.requesterUnknown", "access.refusal.duration" })
		{
			for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
			{
				final String text = ApprovalResource.text(locale, key, "7", "9");
				check(key + " exists in " + locale, !text.equals(key) && !text.isEmpty());
			}
			check(key + " is translated", !ApprovalResource.text(Locale.ENGLISH, key, "7", "9").equals(ApprovalResource.text(Locale.FRENCH, key, "7", "9")));
		}
		check("the title carries the request number", ApprovalResource.text(Locale.FRENCH, "approval.title", "42").equals("Demande d’accès n° 42"));
		check("the duration refusal names the bound", ApprovalResource.text(Locale.FRENCH, "access.refusal.duration", "731", "730").contains("730"));
		check("the unknown requester is named", ApprovalResource.text(Locale.ENGLISH, "access.refusal.requesterUnknown", "admin", "jhon.doe").contains("jhon.doe"));
		System.out.println("PASS: approval page and refusals read from the EN/FR bundles");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}

	private static void check(final String pMessage, final boolean pCondition)
	{
		check(pCondition, pMessage);
	}
}
