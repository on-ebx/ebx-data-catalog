package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collections;

/** Audit D-11: who sees an alert of kind ACCESS. Pure: the decision and the recipient matching, no directory. */
public final class AlertAccessRuleTest
{
	public static void main(final String[] pArgs)
	{
		check("an unrelated user does not see an ACCESS alert", !AlertAccessRule.visible("ACCESS", false, false, false));
		check("an administrator or the system user does", AlertAccessRule.visible("ACCESS", true, false, false));
		check("the governance profile does", AlertAccessRule.visible("ACCESS", false, true, false));
		check("the addressee does", AlertAccessRule.visible("ACCESS", false, false, true));
		for (final String kind : new String[] { "LINEAGE", "SLA", "DRIFT", "QUALITY", null })
		{
			check("alerts of kind " + kind + " are not restricted here", AlertAccessRule.visible(kind, false, false, false));
		}

		check("the owner's e-mail names the session user", AlertAccessRule.addressed("marie.martin@corp.example", Arrays.asList("mmartin", "Marie.Martin@Corp.example")));
		check("the login can be the recipient", AlertAccessRule.addressed("mmartin", Arrays.asList("mmartin", null)));
		check("one of several recipients", AlertAccessRule.addressed("a@x.example, marie.martin@corp.example ,b@x.example", Arrays.asList("marie.martin@corp.example")));
		check("another person is not an addressee", !AlertAccessRule.addressed("marie.martin@corp.example", Arrays.asList("jdoe", "john.doe@corp.example")));
		check("a recipient that only contains the e-mail is not it", !AlertAccessRule.addressed("xmarie.martin@corp.example", Arrays.asList("marie.martin@corp.example")));
		check("no recipients, no identities", !AlertAccessRule.addressed(null, Arrays.asList("x")) && !AlertAccessRule.addressed("x", Collections.<String>emptyList())
			&& !AlertAccessRule.addressed(",,", Arrays.asList("", " ")));
		System.out.println("PASS: ACCESS alerts are hidden from everybody but administrators, the system user, the governance profile and the addressee");
	}

	private static void check(final String pLabel, final boolean pOk)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
