package com.on.ebx.catalog.ebx;

/** Account-free checks of the favorites rules that need no repository: limits, type/key validation, predicate escaping, AJAX answer. */
public final class FavoritesLogicTest
{
	public static void main(final String[] args)
	{
		check(Favorites.validType("SOURCE") && Favorites.validType("ASSET") && Favorites.validType("DATA_PRODUCT"), "the three kinds accepted");
		for (final String bad : new String[] { null, "", "source", "COLUMN", "ASSET ", "SOURCE'", "PRODUCT", "data_product" })
		{
			check(!Favorites.validType(bad), "kind refused: " + bad);
		}
		check(Favorites.withinLimit(0) && Favorites.withinLimit(Favorites.MAX_PER_USER - 1), "below the limit accepted");
		check(!Favorites.withinLimit(Favorites.MAX_PER_USER) && !Favorites.withinLimit(Favorites.MAX_PER_USER + 5), "limit reached refused");
		check(Favorites.validKey("12") && Favorites.validKey("SNOW_DEMO"), "ordinary keys accepted");
		check(!Favorites.validKey(null) && !Favorites.validKey("   ") && !Favorites.validKey(new String(new char[256]).replace('\0', 'x')), "empty or oversized key refused");
		check(Favorites.validKey(new String(new char[255]).replace('\0', 'x')), "255 characters accepted (field length)");
		check("./userLogin='marie'".equals(Favorites.predicate("marie", null, null)), "user only");
		check("./userLogin='marie' and ./targetType='ASSET'".equals(Favorites.predicate("marie", "ASSET", null)), "user and kind");
		check("./userLogin='marie' and ./targetType='ASSET' and ./targetKey='7'".equals(Favorites.predicate("marie", "ASSET", "7")), "full key");
		check("./userLogin='o''brien'".equals(Favorites.predicate("o'brien", null, null)), "quote doubled: a login cannot break out of the predicate");
		check("./userLogin='x'' or ''1''=''1'".equals(Favorites.predicate("x' or '1'='1", null, null)), "injection attempt stays a literal");
		check("{\"favorite\":true}".equals(Favorites.json(new Favorites.Outcome(true, null), null)), "added answer");
		check("{\"favorite\":false}".equals(Favorites.json(new Favorites.Outcome(false, null), null)), "removed answer");
		check("{\"favorite\":false,\"error\":\"Too \\\"many\\\"\"}".equals(Favorites.json(new Favorites.Outcome(false, Favorites.ERR_LIMIT), "Too \"many\"")), "error text escaped");
		check("{\"favorite\":false,\"error\":\"LIMIT\"}".equals(Favorites.json(new Favorites.Outcome(false, Favorites.ERR_LIMIT), null)), "error code as fallback text");
		check(Favorites.login(null) == null, "no session, no user, nothing read or written");
		check(Favorites.toggle(null, null, "ASSET", "1").error != null && Favorites.ERR_BAD_REQUEST.equals(Favorites.toggle(null, null, "ASSET", "1").error), "toggle without a user is refused");
		// second pass of 2026-10-14: favorites whose target the reader may not read are filtered at the source
		final java.util.Set<String> pinned = new java.util.HashSet<String>(java.util.Arrays.asList("a", "hidden", "b"));
		check(Favorites.visibleTargets(pinned, k -> !"hidden".equals(k)).equals(new java.util.HashSet<String>(java.util.Arrays.asList("a", "b"))), "a favorite on a hidden target is left out");
		check(Favorites.visibleTargets(null, k -> true).isEmpty() && Favorites.visibleTargets(pinned, k -> false).isEmpty(), "nothing pinned, or nothing visible");
		check(Favorites.keys((com.onwbp.adaptation.Adaptation) null, (com.orchestranetworks.service.Session) null, "ASSET").isEmpty(), "no session: no favorite shown");
		System.out.println("PASS FavoritesLogicTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
