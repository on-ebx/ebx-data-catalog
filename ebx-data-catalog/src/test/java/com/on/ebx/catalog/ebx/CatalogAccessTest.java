package com.on.ebx.catalog.ebx;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;

import com.orchestranetworks.service.Session;

/**
 * Audit D-01 / D-28: who passes the gate of the entry points that act with all privileges. The wording of a
 * refusal and the privileged shortcut are exercised with plain values and a session double; what EBX answers
 * for a real user's table permissions needs a repository and is not covered here.
 */
public final class CatalogAccessTest
{
	public static void main(final String[] args)
	{
		// ------------------------------------------------------------------ wording
		check(CatalogAccess.refusal("POST /openlineage", "alice", true, Collections.<String> emptyList()) == null,
			"a user allowed to create in every table passes");
		check(CatalogAccess.refusal("POST /openlineage", "alice", true, null) == null, "nothing missing: passes");
		final String two = CatalogAccess.refusal("POST /openlineage", "alice", true, Arrays.asList("Asset", "LineageEdge"));
		check(two != null && two.contains("'alice'") && two.contains("POST /openlineage") && two.contains("tables Asset, LineageEdge")
			&& two.contains("administrator"), "the refusal names the user, the route, the tables and the alternative: " + two);
		final String one = CatalogAccess.refusal("POST /tagging/reviews", "bob", true, Collections.singletonList("Asset"));
		check(one != null && one.contains("table Asset "), "one missing table is named in the singular: " + one);
		final String absent = CatalogAccess.refusal("POST /openlineage", "alice", false, null);
		check(absent != null && absent.contains("not installed"), "no dataset: an ordinary user never triggers the installation: " + absent);
		final String anonymous = CatalogAccess.refusal("POST /openlineage", " ", true, Collections.<String> emptyList());
		check(anonymous != null && anonymous.contains("not authenticated"), "no user: refused whatever the tables: " + anonymous);

		// ------------------------------------------------------------------ the privileged shortcut
		check(CatalogAccess.isPrivileged(session(true, false)), "the system user is privileged");
		check(CatalogAccess.isPrivileged(session(false, true)), "an administrator is privileged");
		check(!CatalogAccess.isPrivileged(session(false, false)), "an ordinary user is not privileged");
		check(!CatalogAccess.isPrivileged(null), "no session is not privileged");
		check(CatalogAccess.writeRefusal(session(true, false), null, "POST /openlineage", CatalogAccess.LINEAGE_TABLES) == null,
			"the system user passes even before the dataset exists (it installs it)");
		check(CatalogAccess.writeRefusal(session(false, true), null, "POST /openlineage", CatalogAccess.LINEAGE_TABLES) == null,
			"an administrator passes even before the dataset exists (the first call installs it)");
		check(CatalogAccess.writeRefusal(session(false, false), null, "POST /openlineage", CatalogAccess.LINEAGE_TABLES) != null,
			"an ordinary user is refused while the dataset does not exist");
		check(CatalogAccess.writeRefusal(null, null, "POST /openlineage", CatalogAccess.LINEAGE_TABLES) != null, "no session is refused");
		check(!CatalogAccess.canRead(null, null), "nothing is readable without a session or a record");

		// ------------------------------------------------------------------ the installer (D-28)
		// With no repository behind it, an installation attempt could only fail: returning quietly shows none was made.
		CatalogInstaller.INSTALLED.set(false);
		CatalogInstaller.ensure(null, session(false, false));
		CatalogInstaller.ensure(null, null);
		check(!CatalogInstaller.INSTALLED.get(), "an ordinary caller's session never runs the installer");
		System.out.println("PASS: write gate of the all-privileges routes (refusal wording, system user and administrator shortcut, no dataset, no session)");
	}

	/** A session that only answers the two questions of the gate; a user without a reference reads as unauthenticated. */
	private static Session session(final boolean pSystem, final boolean pAdministrator)
	{
		return (Session) Proxy.newProxyInstance(CatalogAccessTest.class.getClassLoader(), new Class<?>[] { Session.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				if ("isSystemUser".equals(pMethod.getName())) return Boolean.valueOf(pSystem);
				if ("isUserInRole".equals(pMethod.getName())) return Boolean.valueOf(pAdministrator);
				if (pMethod.getReturnType() == boolean.class) return Boolean.FALSE;
				return null;
			}
		});
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
