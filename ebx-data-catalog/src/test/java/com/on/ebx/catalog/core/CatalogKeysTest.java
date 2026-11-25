package com.on.ebx.catalog.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Audit D-07: the natural keys are built the way ebx-connectors writes them in its catalog documents, whatever the
 * characters of the names (quotes, pipes, backslashes, accents, spaces, colons, dots), and nothing is escaped, trimmed or
 * case-changed on the way. Offline: no repository.
 */
public final class CatalogKeysTest
{
	/** Names a source can really hold, with every character that broke a key built or split as a string. */
	public static final List<String> NAMES = Arrays.asList("SALES.CUSTOMER", "sales.customer", "O'Brien.\"Order Lines\"", "a|b.c|d", "C:\\data\\x.csv",
		"données.été", "Kunden Straße", "dept 1/emp 2", "x:y.z", " leading.trailing ", "a\\|b", "日本.表");

	public static void main(final String[] pArgs)
	{
		for (final String name : CatalogKeysTest.NAMES)
		{
			// ebx-connectors main, CatalogOperations.java:305 / JdbcConnector.java:1252: assetKey = source + ":" + qualifiedName
			final String connectorsAsset = "SRC_1" + ":" + name;
			CatalogKeysTest.check(connectorsAsset.equals(CatalogKeys.assetKey("SRC_1", name)), "asset key of " + name);
			CatalogKeysTest.check(connectorsAsset.equals(CatalogKeys.assetKey(" SRC_1 ", name)), "the source id is trimmed, the name is not: " + name);
			// CatalogOperations.java:326 / JdbcConnector.java:1284: columnKey = assetKey + "." + column
			final String connectorsColumn = connectorsAsset + "." + name;
			CatalogKeysTest.check(connectorsColumn.equals(CatalogKeys.columnKey(connectorsAsset, name)), "column key of " + name);
			CatalogKeysTest.check(connectorsAsset.equals(CatalogKeys.assetKeyOfColumn(connectorsColumn, name)), "asset key back from the column key of " + name);
			// CatalogOperations.java:594: edgeKey = (fromColumnKey|fromAssetKey) + ">" + (toColumnKey|toAssetKey)
			CatalogKeysTest.check((connectorsColumn + ">" + connectorsAsset).equals(CatalogKeys.edgeKey(connectorsAsset, connectorsColumn, connectorsAsset, null)),
				"column-to-table edge key of " + name);
			CatalogKeysTest.check((connectorsAsset + ">" + connectorsColumn).equals(CatalogKeys.edgeKey(connectorsAsset, "", "other", connectorsColumn)),
				"an empty column is a table-level end: " + name);
			CatalogKeysTest.check(CatalogKeys.literal(name).equals("'" + name.replace("'", "''") + "'"), "XPath literal of " + name);
			CatalogKeysTest.check(CatalogKeys.domToken(connectorsColumn).matches("k[0-9a-f]{20}"), "DOM token of " + name);
			CatalogKeysTest.check(CatalogKeys.plausible(connectorsColumn, CatalogKeys.COLUMN_KEY_MAX), "a real key is accepted as a parameter: " + name);
		}
		CatalogKeysTest.check(CatalogKeys.assetKey(null, "x") == null && CatalogKeys.assetKey("S", "") == null && CatalogKeys.assetKey(" ", "x") == null,
			"no asset key without a source and a name");
		CatalogKeysTest.check(CatalogKeys.columnKey("S:x", null) == null && CatalogKeys.columnKey(null, "c") == null, "no column key without both parts");
		CatalogKeysTest.check(CatalogKeys.edgeKey(null, null, "S:x", null) == null, "no edge key without a from end");
		CatalogKeysTest.check(CatalogKeys.assetKeyOfColumn("S:x:column:42", "NAME") == null, "a column key the scan builds otherwise is not split");
		CatalogKeysTest.check("/root/Asset[./assetKey='S:O''Brien']".equals(CatalogKeys.recordXPath("/root/Asset", "./assetKey", "S:O'Brien")), "record xpath quotes the key");

		// alert keys: one event, one key; long subjects cut with a digest, never two long keys on one
		final String drift = CatalogKeys.alertKey("DRIFT", "S:a|b.c", "2026-10-06");
		CatalogKeysTest.check("DRIFT|S:a|b.c|2026-10-06".equals(drift), "alert key " + drift);
		CatalogKeysTest.check(drift.equals(CatalogKeys.alertKey("DRIFT", "S:a|b.c", "2026-10-06")), "same event, same alert key");
		CatalogKeysTest.check(!drift.equals(CatalogKeys.alertKey("DRIFT", "S:a|b.c", "2026-10-07")), "another day, another alert");
		final StringBuilder longName = new StringBuilder();
		for (int i = 0; i < 1300; i++) longName.append((char) ('a' + i % 26));
		final String a = CatalogKeys.alertKey("TYPE_CHANGE", longName + "x", "STRING>INTEGER|2026-10-06");
		final String b = CatalogKeys.alertKey("TYPE_CHANGE", longName + "y", "STRING>INTEGER|2026-10-06");
		CatalogKeysTest.check(a.length() == CatalogKeys.ALERT_KEY_MAX && b.length() == CatalogKeys.ALERT_KEY_MAX, "long alert keys fit the field");
		CatalogKeysTest.check(!a.equals(b), "two long alert keys that differ at the end stay apart");
		CatalogKeysTest.check(a.equals(CatalogKeys.alertKey("TYPE_CHANGE", longName + "x", "STRING>INTEGER|2026-10-06")), "a cut alert key is still deterministic");
		CatalogKeysTest.check(CatalogKeys.alertKey(null, null, null).equals("OTHER||"), "an alert with nothing is still keyed");

		// parameters: keys, not digits
		CatalogKeysTest.check(!CatalogKeys.plausible(null, 10) && !CatalogKeys.plausible("  ", 10) && !CatalogKeys.plausible("12345678901", 10)
			&& !CatalogKeys.plausible("a\nb", 10) && CatalogKeys.plausible("42", 10), "parameter check");
		final Set<String> tokens = new HashSet<String>();
		for (final String name : CatalogKeysTest.NAMES) tokens.add(CatalogKeys.domToken(name));
		CatalogKeysTest.check(tokens.size() == CatalogKeysTest.NAMES.size(), "one DOM token per key");
		System.out.println("PASS: natural keys (asset, column, edge, alert) built as ebx-connectors builds them, with quotes, pipes, backslashes, accents and spaces kept; long alert keys cut with a digest; parameter and DOM-token checks");
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
