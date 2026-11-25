package com.on.ebx.catalog.ebx;

/**
 * Audit D-04: the account of an access request goes as is into the grant statement of the source, and the
 * requester is the signed-in user. Audit D-14: when the expiry task launches a revocation. Pure rules; the
 * trigger and the scheduled task that apply them need a repository.
 */
public final class AccessRequestsTest
{
	public static void main(final String[] args) throws Exception
	{
		// ------------------------------------------------------------------ the account is an identifier
		for (final String account : new String[] { "MARIE_MARTIN", "analyst2", "OPS$BATCH", "_svc", "007_BOND", "A" })
		{
			check(AccessRequests.validDbUser(account), account + " is an account name");
			check(AccessRequests.dbUserProblem(account) == null, account + " is stored");
		}
		for (final String account : new String[] { "PUBLIC; DROP TABLE SALES.ORDERS", "x' OR '1'='1", "a--", "role\"x", "a b", "marie.martin@corp.example",
			"ROLE ANALYST", "a\nb", "a/*", "é", "a,b", "a(b)", " A", "A " })
		{
			check(!AccessRequests.validDbUser(account), "'" + account + "' is not an account name");
			check(AccessRequests.dbUserProblem(account) != null, "'" + account + "' is refused with a message");
		}
		check(!AccessRequests.validDbUser(null) && !AccessRequests.validDbUser(""), "no account is not a valid account");
		check(AccessRequests.dbUserProblem(null) == null && AccessRequests.dbUserProblem("") == null, "an empty account is left to the default");
		final StringBuilder longest = new StringBuilder();
		for (int i = 0; i < 120; i++) longest.append('A');
		check(AccessRequests.validDbUser(longest.toString()) && !AccessRequests.validDbUser(longest + "A"), "120 characters at most");
		// what the trigger derives when the account is left empty always passes its own rule
		for (final String requester : new String[] { "marie.martin@corp.example", "jean-luc o'neil", "admin", "007", "x; drop table t" })
		{
			final String derived = AccessRequests.defaultDbUser(requester);
			check(derived == null || AccessRequests.validDbUser(derived), "the default account of '" + requester + "' is valid: " + derived);
		}
		// the model facet is the same expression
		final String xsd = args.length == 0 ? null : new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])), java.nio.charset.StandardCharsets.UTF_8);
		if (xsd != null)
		{
			final int field = xsd.indexOf("<xs:element name=\"dbUser\"");
			final int end = xsd.indexOf("</xs:element>", field);
			check(field > 0 && xsd.substring(field, end).contains("<xs:pattern value=\"" + AccessRequests.DB_USER_PATTERN.pattern() + "\"/>"),
				"the dbUser field of the model carries the pattern " + AccessRequests.DB_USER_PATTERN.pattern());
		}

		// ------------------------------------------------------------------ the requester is the signed-in user
		check(AccessRequests.requesterProblem("marie", "marie", false) == null, "a user files their own request");
		check(AccessRequests.requesterProblem(" marie ", "marie", false) == null, "spaces around the name do not matter");
		check(AccessRequests.requesterProblem("paul", "marie", false) != null, "a user does not file for someone else");
		check(AccessRequests.requesterProblem("paul", "admin", true) == null, "an administrator files for someone else");
		check(AccessRequests.requesterProblem("paul", null, true) == null, "the system user (a workflow, an import) too");
		check(AccessRequests.requesterProblem("", "marie", false) == null, "an empty requester is the model's business (mandatory field)");
		check("admin".equals(AccessRequests.filedBy("paul", "admin", false)), "filed by the administrator, on behalf of paul");
		check(AccessRequests.filedBy("marie", "marie", false) == null, "nothing recorded when the requester filed it");
		check(AccessRequests.filedBy("paul", "ebx-systemUser", true) == null, "nothing recorded for the system user");

		// ------------------------------------------------------------------ a request that could not be routed says so (D-15)
		final String note = AccessRequests.notRoutedComment("CatalogAccessRequest", "default", "No publication 'CatalogAccessRequest'");
		check(note.startsWith("Not routed:") && note.contains("'CatalogAccessRequest' (default)") && note.contains("nobody was asked")
			&& note.contains("Pending approval") && note.endsWith("No publication 'CatalogAccessRequest'"), "the note names the workflow, the consequence, the way out and the cause: " + note);
		final StringBuilder huge = new StringBuilder();
		for (int i = 0; i < 5000; i++) huge.append('x');
		check(AccessRequests.notRoutedComment("P", null, huge.toString()).length() == 2000, "the note fits the decision comment (2000)");
		check(AccessRequests.notRoutedComment("P", " ", null).contains("Cause: unknown"), "no cause, no origin: still a sentence");
		if (xsd != null)
		{
			final int request = xsd.indexOf("<xs:element name=\"AccessRequest\"");
			check(request > 0 && xsd.indexOf("<xs:enumeration value=\"" + AccessRequests.NOT_ROUTED + "\"", request) > request, "the status exists in the model");
		}

		// ------------------------------------------------------------------ the expiry sweep launches a revocation once, then waits
		final java.util.Date now = new java.util.Date(1_000_000_000_000L);
		final java.util.Date yesterday = new java.util.Date(now.getTime() - 24L * 3600_000L);
		final java.util.Date tomorrow = new java.util.Date(now.getTime() + 24L * 3600_000L);
		final java.util.Date tenMinutesAgo = new java.util.Date(now.getTime() - 10L * 60_000L);
		final java.util.Date twoHoursAgo = new java.util.Date(now.getTime() - 2L * 3600_000L);
		check(AccessRequests.revocationDue(yesterday, null, now, 60), "expired and never launched: launch");
		check(!AccessRequests.revocationDue(tomorrow, null, now, 60), "not expired yet: nothing");
		check(!AccessRequests.revocationDue(null, null, now, 60), "no revocation date: nothing");
		check(!AccessRequests.revocationDue(yesterday, tenMinutesAgo, now, 60), "launched ten minutes ago, still granted: not launched again at this run");
		check(AccessRequests.revocationDue(yesterday, twoHoursAgo, now, 60), "launched two hours ago, still granted, retry after one hour: launched again");
		check(!AccessRequests.revocationDue(yesterday, twoHoursAgo, now, AccessRequests.DEFAULT_REVOCATION_RETRY_MINUTES), "the default waits a day");
		check(!AccessRequests.revocationDue(yesterday, new java.util.Date(now.getTime() - 60_000L), now, 0), "a retry delay of 0 does not mean every run");
		check(AccessRequests.revocationDue(yesterday, tenMinutesAgo, now, -3), "a nonsensical delay falls back to the minimum (5 min)");
		// ------------------------------------------------------------------ audit D2-08: the duration is bounded on the server
		check(AccessRequests.durationProblem(Long.valueOf(731L), 730) != null, "731 days is refused");
		check(AccessRequests.durationProblem(Long.valueOf(2_000_000_000L), 730) != null, "two billion days is refused");
		check(AccessRequests.durationProblem(Long.valueOf(90L), 730) == null && AccessRequests.durationProblem(Long.valueOf(730L), 730) == null, "90 and 730 days pass");
		check(AccessRequests.durationProblem(Long.valueOf(0L), 730) != null && AccessRequests.durationProblem(Long.valueOf(-5L), 730) != null, "zero and negative are refused");
		check(AccessRequests.durationProblem(null, 730) == null, "no duration: the grant takes the default");
		check(AccessRequests.maxDurationDays() == 730, "the documented default is 730 days");
		System.setProperty(AccessRequests.PROP_MAX_DURATION_DAYS, "365");
		check(AccessRequests.maxDurationDays() == 365, "the maximum is configurable");
		System.setProperty(AccessRequests.PROP_MAX_DURATION_DAYS, "99999999");
		check(AccessRequests.maxDurationDays() == 3650, "never above ten years");
		System.setProperty(AccessRequests.PROP_MAX_DURATION_DAYS, "x");
		check(AccessRequests.maxDurationDays() == 730, "an unreadable setting falls back to the default");
		System.clearProperty(AccessRequests.PROP_MAX_DURATION_DAYS);

		// ------------------------------------------------------------------ audit D2-17: an administrator names a person the directory knows
		check(AccessRequests.requesterProblem("nobody", "admin", true, false) != null, "an unknown requester is refused for an administrator");
		check(AccessRequests.R_REQUESTER_UNKNOWN.equals(AccessRequests.requesterProblem("nobody", "admin", true, false)), "with its own coded message");
		check(AccessRequests.requesterProblem("marie", "admin", true, true) == null, "a known requester passes");
		check(AccessRequests.requesterProblem("admin", "admin", true, false) == null, "the signed-in user is not checked");
		check(AccessRequests.requesterProblem("", "admin", true, false) == null, "an empty requester is the signed-in user");
		check(AccessRequests.R_REQUESTER_ONLY_ADMIN.equals(AccessRequests.requesterProblem("marie", "bob", false, true)), "a non administrator still cannot name someone else");

		System.out.println("PASS: access request rules (account is a plain identifier, same pattern as the model; requester is the signed-in user unless an administrator files it; a revocation is launched once, then after the retry delay)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
