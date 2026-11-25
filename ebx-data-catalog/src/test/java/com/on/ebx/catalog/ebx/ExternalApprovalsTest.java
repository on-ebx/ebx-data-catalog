package com.on.ebx.catalog.ebx;

import java.util.Arrays;

/**
 * Audit D-11: the pure decisions around the signed approval link — the format of links already sent still
 * verifies, a link is refused when the setting is off, answered, expired or forged, no alert text carries the
 * link, a refusal needs a comment, and the links old alerts hold are taken out. No repository.
 */
public final class ExternalApprovalsTest
{
	private static final String SECRET = "s3cret-key";
	private static final String RESUME = "wf-resume-9";
	private static final String APPROVER = "marie.martin@corp.example";
	/** Computed independently (Python HMAC-SHA256) from the format that shipped: requestId 42, expiry 1900000000. */
	private static final String LEGACY = "NDI6MTkwMDAwMDAwMA.zo8Ft6rgOUpY4LgrqyW6FXfCnwnt8_xUzSVRm_rYx8Y";
	/** Audit D2-07: the same link with the third segment (HMAC over "pre|42|1900000000"), computed independently in Python. */
	private static final String SENT_EARLIER = LEGACY + ".EVmLstT4p-mXjPzSXrlq0NZs4fP8z4JPDLWWjTbN43M";
	private static final long NOW = 1800000000L;

	public static void main(final String[] pArgs)
	{
		check("the token format is the independently computed one (three segments since D2-07)", SENT_EARLIER.equals(ExternalApprovals.token(SECRET, "42", RESUME, APPROVER, 1900000000L)));
		check("a link of the two-segment format (before D2-07) is refused: it cannot be checked without a read", "INVALID".equals(judge(LEGACY, true, SECRET, RESUME, APPROVER, true, NOW)) || !ExternalApprovals.preVerified(LEGACY, SECRET));
		check("a link sent earlier verifies", judge(SENT_EARLIER, true, SECRET, RESUME, APPROVER, true, NOW) == null);
		check("the request number is read from the token", "42".equals(ExternalApprovals.requestIdOf(SENT_EARLIER)));

		check("approval links switched off: the same valid link is refused", "INVALID".equals(judge(SENT_EARLIER, false, SECRET, RESUME, APPROVER, true, NOW)));
		check("expired, correctly signed: EXPIRED", "EXPIRED".equals(judge(SENT_EARLIER, true, SECRET, RESUME, APPROVER, true, 1900000001L)));
		check("expired and links switched off: INVALID, nothing is told", "INVALID".equals(judge(SENT_EARLIER, false, SECRET, RESUME, APPROVER, true, 1900000001L)));
		check("answered (resume id erased): INVALID", "INVALID".equals(judge(SENT_EARLIER, true, SECRET, null, APPROVER, true, NOW)));
		check("request no longer pending: INVALID", "INVALID".equals(judge(SENT_EARLIER, true, SECRET, RESUME, APPROVER, false, NOW)));
		check("another resume id (a new waiting step): INVALID", "INVALID".equals(judge(SENT_EARLIER, true, SECRET, "wf-resume-10", APPROVER, true, NOW)));
		check("another approver: INVALID", "INVALID".equals(judge(SENT_EARLIER, true, SECRET, RESUME, "other@corp.example", true, NOW)));
		check("rotated secret refuses every link", "INVALID".equals(judge(SENT_EARLIER, true, "rotated", RESUME, APPROVER, true, NOW)));
		check("no secret: INVALID", "INVALID".equals(judge(SENT_EARLIER, true, "", RESUME, APPROVER, true, NOW)));
		check("a later expiry signed by nobody is refused", "INVALID".equals(judge(forgedExpiry(SENT_EARLIER), true, SECRET, RESUME, APPROVER, true, NOW)));
		check("another request number with the same signature is refused", "INVALID".equals(judge(SENT_EARLIER.replaceFirst("^[^.]*", "NDM6MTkwMDAwMDAwMA"), true, SECRET, RESUME, APPROVER, true, NOW)));

		for (final String bad : new String[] { null, "", ".", "abc", "abc.def", "!!!.xyz", "NDI6.x", repeat('a', 401) })
		{
			check("malformed token refused: " + (bad == null ? "null" : bad.length() > 20 ? "long" : bad), ExternalApprovals.requestIdOf(bad) == null
				&& "INVALID".equals(judge(bad, true, SECRET, RESUME, APPROVER, true, NOW)));
		}
		// a payload that is not digits:expiry (request id with letters) is not a request number
		check("non-numeric request id refused", ExternalApprovals.requestIdOf(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("abc:1".getBytes()) + ".x") == null);

		// ------------------------------------------------------------------ the alert never carries the link
		final String message = ExternalApprovals.alertMessage("Access to Customers (data product X)\nPurpose: ANALYTICS", "42", "Rgovernance", "2030-01-01 10:00");
		check("the alert names the request", message.contains("request #42"));
		check("the alert names who sends the link", message.contains("Rgovernance"));
		check("the alert holds no URL", !message.contains("http") && !message.contains(ExternalApprovals.PATH) && !message.contains(SENT_EARLIER));

		// ------------------------------------------------------------------ a refusal needs a comment
		check("refusal without comment is refused", ExternalApprovals.commentProblem("REJECTED", null) != null);
		check("refusal with a blank comment is refused", ExternalApprovals.commentProblem("REJECTED", "   \n") != null);
		check("refusal with a comment passes", ExternalApprovals.commentProblem("REJECTED", "Not for marketing") == null);
		check("approval needs no comment", ExternalApprovals.commentProblem("APPROVED", null) == null);

		// ------------------------------------------------------------------ links already written into alerts
		final String old = "Access request #42 needs your decision\n\nApprove or refuse (no ON EBX login needed, valid until 2030-01-01 10:00): http://localhost:8080"
			+ ExternalApprovals.PATH + SENT_EARLIER + "\nThis link is personal: do not forward it.";
		final String redacted = ExternalApprovals.redactLinks(old);
		check("the link is taken out of an old alert", !redacted.contains(SENT_EARLIER) && !redacted.contains(ExternalApprovals.PATH) && redacted.contains("[approval link removed]"));
		check("the rest of the alert is kept", redacted.startsWith("Access request #42 needs your decision") && redacted.endsWith("This link is personal: do not forward it."));
		check("redaction is idempotent", redacted.equals(ExternalApprovals.redactLinks(redacted)));
		check("a text without link is unchanged", "plain".equals(ExternalApprovals.redactLinks("plain")) && ExternalApprovals.redactLinks(null) == null);
		// ------------------------------------------------------------------ audit D2-07: a forged token costs a hash, never a read
		final int[] reads = new int[1];
		final ExternalApprovals.RequestLoader counting = new ExternalApprovals.RequestLoader()
		{
			@Override
			public com.onwbp.adaptation.Adaptation load(final String pRequestId)
			{
				reads[0]++;
				return null;
			}
		};
		final String[] forged = { LEGACY, forgedExpiry(SENT_EARLIER), SENT_EARLIER.substring(0, SENT_EARLIER.lastIndexOf('.')) + ".AAAA", SENT_EARLIER + ".x",
			SENT_EARLIER.replaceFirst("^[^.]*", "NDM6MTkwMDAwMDAwMA"), "abc", "", null };
		for (final String token : forged)
		{
			check("forged token refused: " + token, "INVALID".equals(ExternalApprovals.verify(token, true, SECRET, counting).error));
		}
		check("no forged token reached the repository (0 reads)", reads[0] == 0);
		check("links switched off: no read either", "INVALID".equals(ExternalApprovals.verify(SENT_EARLIER, false, SECRET, counting).error) && reads[0] == 0);
		check("no secret: no read either", "INVALID".equals(ExternalApprovals.verify(SENT_EARLIER, true, "", counting).error) && reads[0] == 0);
		check("a correctly signed token is looked up once", "INVALID".equals(ExternalApprovals.verify(SENT_EARLIER, true, SECRET, counting).error) && reads[0] == 1);
		check("the pre-signature checks the request number and the expiry only", ExternalApprovals.preVerified(SENT_EARLIER, SECRET) && !ExternalApprovals.preVerified(SENT_EARLIER, "rotated"));

		// ------------------------------------------------------------------ audit D2-07: attempts are limited
		final ApprovalAttempts limiter = new ApprovalAttempts(3, 60000L);
		check("a new key is not blocked", !limiter.blocked("a:1.2.3.4", 1000L));
		limiter.failure("a:1.2.3.4", 1000L);
		limiter.failure("a:1.2.3.4", 2000L);
		check("two failures out of three: not blocked", !limiter.blocked("a:1.2.3.4", 3000L));
		limiter.failure("a:1.2.3.4", 3000L);
		check("the third failure blocks", limiter.blocked("a:1.2.3.4", 4000L));
		check("another address is not blocked", !limiter.blocked("a:5.6.7.8", 4000L));
		check("the block ends when the window has passed", !limiter.blocked("a:1.2.3.4", 61001L + 2000L));
		for (int i = 0; i < ApprovalAttempts.MAX_KEYS + 50; i++) limiter.failure("k" + i, 100000L);
		check("a flood of distinct keys does not grow the map without bound", limiter.keys() <= ApprovalAttempts.MAX_KEYS);
		check("the defaults are read from properties, a nonsense value falls back", ApprovalAttempts.property("ebx.catalog.test.none", 7) == 7);
		System.setProperty("ebx.catalog.test.bad", "abc");
		check("an unreadable property falls back", ApprovalAttempts.property("ebx.catalog.test.bad", 9) == 9);

		// ------------------------------------------------------------------ audit D2-07: the lock is per request, not global
		final Object one = ExternalApprovals.acquire("1");
		final boolean[] otherEntered = new boolean[1];
		final Thread other = new Thread(new Runnable()
		{
			@Override
			public void run()
			{
				final Object two = ExternalApprovals.acquire("2");
				try
				{
					synchronized (two)
					{
						otherEntered[0] = true;
					}
				}
				finally
				{
					ExternalApprovals.release("2");
				}
			}
		});
		synchronized (one)
		{
			other.start();
			try
			{
				other.join(2000L);
			}
			catch (final InterruptedException ex)
			{
				throw new AssertionError(ex);
			}
			check("a decision on request 2 is not held by a slow decision on request 1", otherEntered[0]);
		}
		check("the same request shares one lock while held", ExternalApprovals.acquire("1") == one);
		ExternalApprovals.release("1");
		ExternalApprovals.release("1");
		check("locks leave the map when their last user is done", ExternalApprovals.gatesHeld() == 0);
		System.out.println("PASS: approval links (earlier links still verify, refused when switched off / answered / expired / forged, never in the alert text, comment required to refuse, old alerts scrubbed)");
	}

	private static String judge(final String pToken, final boolean pEnabled, final String pSecret, final String pResume, final String pApprover, final boolean pPending,
		final long pNow)
	{
		return ExternalApprovals.judge(pToken, pEnabled, pSecret, pResume, pApprover, pPending, pNow);
	}

	/** The same signature under a payload that claims a later expiry. */
	private static String forgedExpiry(final String pToken)
	{
		final String payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("42:2900000000".getBytes());
		return payload + pToken.substring(pToken.indexOf('.'));
	}

	private static String repeat(final char pChar, final int pCount)
	{
		final char[] chars = new char[pCount];
		Arrays.fill(chars, pChar);
		return new String(chars) + ".x";
	}

	private static void check(final String pLabel, final boolean pOk)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
