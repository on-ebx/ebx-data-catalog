package com.on.ebx.catalog.ebx;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogKeysTest;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.trigger.KeyDefaults;
import com.on.ebx.catalog.ebx.trigger.ProfileSnapshotTrigger;
import com.orchestranetworks.schema.Path;

/**
 * Audit D-07, offline: every path that creates an asset, a column, an edge or an alert lands on the same key for the same
 * object. The trigger safety net ({@link KeyDefaults}, what a user's form, a REST client or another module gets) is run on a
 * row held in a map; the module's own writers are checked to build their keys with {@link CatalogKeys} (the formulas
 * {@code CatalogKeysTest} compares with ebx-connectors). Also: the rewrite of the pre-D-07 lookups of existing flows, the
 * days the drift check reads by key, and the posted lists of keys of the product wizard.
 * <p>
 * Argument: the module's {@code src/main/java} directory.
 */
public final class NaturalKeysTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final List<String> names = CatalogKeysTest.NAMES;
		for (final String name : names)
		{
			final String connectorsAsset = "SRC_1:" + name;
			final Map<Path, Object> asset = NaturalKeysTest.create(CatalogPaths.ASSET, CatalogPaths.Asset.SOURCE, "SRC_1", CatalogPaths.Asset.QUALIFIED_NAME, name);
			NaturalKeysTest.check(connectorsAsset.equals(asset.get(CatalogPaths.Asset.ASSET_KEY)), "trigger asset key of " + name);
			NaturalKeysTest.check(CatalogKeys.assetKey("SRC_1", name).equals(asset.get(CatalogPaths.Asset.ASSET_KEY)), "trigger and importer agree on " + name);
			final Map<Path, Object> column = NaturalKeysTest.create(CatalogPaths.COLUMN, CatalogPaths.Column.ASSET, connectorsAsset, CatalogPaths.Column.NAME, name);
			NaturalKeysTest.check((connectorsAsset + "." + name).equals(column.get(CatalogPaths.Column.COLUMN_KEY)), "trigger column key of " + name);
			final Map<Path, Object> edge = NaturalKeysTest.create(CatalogPaths.LINEAGE_EDGE, CatalogPaths.LineageEdge.FROM_ASSET, connectorsAsset,
				CatalogPaths.LineageEdge.FROM_COLUMN, connectorsAsset + "." + name, CatalogPaths.LineageEdge.TO_ASSET, "SRC_2:t");
			NaturalKeysTest.check((connectorsAsset + "." + name + ">SRC_2:t").equals(edge.get(CatalogPaths.LineageEdge.EDGE_KEY)), "trigger edge key of " + name);
		}
		final Map<Path, Object> kept = NaturalKeysTest.create(CatalogPaths.ASSET, CatalogPaths.Asset.SOURCE, "S", CatalogPaths.Asset.QUALIFIED_NAME, "x",
			CatalogPaths.Asset.ASSET_KEY, "S:sharepoint:drive:42");
		NaturalKeysTest.check("S:sharepoint:drive:42".equals(kept.get(CatalogPaths.Asset.ASSET_KEY)), "a key the writer set is never replaced");
		final Map<Path, Object> none = NaturalKeysTest.create(CatalogPaths.ASSET, CatalogPaths.Asset.QUALIFIED_NAME, "x");
		NaturalKeysTest.check(none.get(CatalogPaths.Asset.ASSET_KEY) == null, "no source, no key: EBX refuses the row instead of a wrong key");
		final Date created = new Date(1791288000000L);
		final Map<Path, Object> alert = NaturalKeysTest.create(CatalogPaths.ALERT, CatalogPaths.Alert.KIND, "OTHER", CatalogPaths.Alert.COLUMN, "S:t.c",
			CatalogPaths.Alert.ASSET, "S:t", CatalogPaths.Alert.CREATED_AT, created);
		NaturalKeysTest.check(CatalogKeys.alertKey("OTHER", "S:t.c", CatalogKeys.instant(created)).equals(alert.get(CatalogPaths.Alert.ALERT_KEY)),
			"a hand-made alert is keyed by kind, its column and its creation instant");
		NaturalKeysTest.create(CatalogPaths.TAG, CatalogPaths.Tag.CODE, "EMAIL"); // another table: nothing to fill, nothing thrown

		// the module's own writers build every key with CatalogKeys, never by hand
		final String java = pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java";
		final String importer = NaturalKeysTest.read(java, "com/on/ebx/catalog/ebx/OpenLineageImporter.java");
		for (final String call : Arrays.asList("CatalogKeys.assetKey(", "CatalogKeys.columnKey(", "CatalogKeys.edgeKey("))
		{
			NaturalKeysTest.check(importer.contains(call), "the OpenLineage import uses " + call);
		}
		NaturalKeysTest.check(!importer.contains("+ \">\" +") && !importer.contains("+ \":\" + pName"), "the OpenLineage import joins no key by hand");
		NaturalKeysTest.check(NaturalKeysTest.read(java, "com/on/ebx/catalog/ebx/CatalogAlerts.java").contains("CatalogKeys.alertKey("), "alerts are keyed by CatalogKeys");
		NaturalKeysTest.check(NaturalKeysTest.read(java, "com/on/ebx/catalog/ebx/trigger/KeyDefaults.java").contains("CatalogKeys.assetKey("), "the trigger uses CatalogKeys");

		// flows created before natural keys: their lookups are rewritten, an administrator's own text is not
		NaturalKeysTest.check(CatalogFlows.ASSET_LOOKUP.equals(CatalogFlows.upgradedLookups("lookup(/root/Asset,./assetKey,./id)")), "asset lookup upgraded");
		NaturalKeysTest.check(CatalogFlows.COLUMN_LOOKUP.equals(CatalogFlows.upgradedLookups("lookup(/root/Column,./columnKey,./id)")), "column lookup upgraded");
		NaturalKeysTest.check("GRANT SELECT ON ${./asset|lookup(/root/Asset,./assetKey,./qualifiedName)} TO ${./dbUser}"
			.equals(CatalogFlows.upgradedLookups("GRANT SELECT ON ${./asset|lookup(/root/Asset,./id,./qualifiedName)} TO ${./dbUser}")), "grant input upgraded");
		NaturalKeysTest.check("GRANT SELECT ON ${./asset|lookup(/root/Asset,./assetKey,./qualifiedName)} TO ${./dbUser}"
			.equals(CatalogFlows.accessSql("GRANT SELECT ON ${asset} TO ${user}")), "a new grant flow goes from the asset key");
		NaturalKeysTest.check("lookup(/root/Column,./columnKey,./name)".equals(CatalogFlows.upgradedLookups("lookup(/root/Column,./id,./name)")), "Collibra lookup upgraded");
		for (final String[] legacy : CatalogFlows.LEGACY_LOOKUPS)
		{
			final String once = CatalogFlows.upgradedLookups(legacy[0]);
			NaturalKeysTest.check(once.equals(CatalogFlows.upgradedLookups(once)) && !once.contains("./id"), "upgrade is idempotent: " + legacy[0]);
		}
		NaturalKeysTest.check("trim|left(120)".equals(CatalogFlows.upgradedLookups("trim|left(120)")) && CatalogFlows.upgradedLookups(null) == null,
			"other transformations untouched");
		NaturalKeysTest.check("lookup(/root/Other,./id,./x)".equals(CatalogFlows.upgradedLookups("lookup(/root/Other,./id,./x)")), "a lookup on another table untouched");

		// the drift check reads the days before the profile by key, from the column's last profile
		final Date day = NaturalKeysTest.day(2026, 10, 6);
		final List<Date> daily = ProfileSnapshotTrigger.lookupDays(day, NaturalKeysTest.day(2026, 10, 5), 400);
		NaturalKeysTest.check(daily.size() == 399 && daily.get(0).equals(NaturalKeysTest.day(2026, 10, 5)) && daily.get(398).equals(NaturalKeysTest.day(2025, 9, 2)),
			"profiled yesterday: from yesterday back, the floor day excluded");
		final List<Date> gap = ProfileSnapshotTrigger.lookupDays(day, NaturalKeysTest.day(2026, 9, 1), 400);
		NaturalKeysTest.check(gap.get(0).equals(NaturalKeysTest.day(2026, 9, 1)), "a column last profiled a month ago: no lookup of the empty month");
		NaturalKeysTest.check(ProfileSnapshotTrigger.lookupDays(day, NaturalKeysTest.day(2026, 10, 6), 400).get(0).equals(NaturalKeysTest.day(2026, 10, 5)),
			"a same-day re-profile starts from the day before");
		NaturalKeysTest.check(ProfileSnapshotTrigger.lookupDays(day, null, 400).isEmpty(), "never profiled: nothing to read");
		NaturalKeysTest.check(ProfileSnapshotTrigger.lookupDays(day, NaturalKeysTest.day(2026, 10, 5), 0).isEmpty(), "0 = whole history, read by request");
		NaturalKeysTest.check(ProfileSnapshotTrigger.lookupDays(day, NaturalKeysTest.day(2020, 1, 1), 30).isEmpty(), "a last profile older than the window: nothing");

		// the product wizard posts asset keys: commas, spaces and quotes survive the round trip
		final List<String> keys = Arrays.asList("SRC:a,b", "SRC: spaced ", "SRC:O'Brien", "SRC:a|b\\c", "SRC:données été", "SRC:x+y%20z");
		NaturalKeysTest.check(keys.equals(ProductWizard.keyList(ProductWizard.keyCsv(keys))), "posted asset keys round trip");
		NaturalKeysTest.check(!ProductWizard.keyCsv(keys).contains(" ") && ProductWizard.keyCsv(keys).split(",").length == keys.size(), "one comma per key, no space");
		NaturalKeysTest.check(Arrays.asList("SRC:a b").equals(ProductWizard.keyList("SRC%3Aa%20b")), "the page's encodeURIComponent is read back");
		System.out.println("PASS: natural keys: trigger safety net = importer = ebx-connectors for assets, columns, edges; hand-made alerts; legacy flow lookups rewritten; drift days by key; wizard key lists");
	}

	/** Runs the trigger safety net on a new row of {@code pTable} holding these (path, value) pairs; answers the row. */
	static Map<Path, Object> create(final Path pTable, final Object... pValues)
	{
		final Map<Path, Object> row = new HashMap<Path, Object>();
		for (int i = 0; i < pValues.length; i += 2)
		{
			row.put((Path) pValues[i], pValues[i + 1]);
		}
		final ClassLoader loader = NaturalKeysTest.class.getClassLoader();
		final Object values = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { com.orchestranetworks.service.ValueContextForUpdate.class }, (p, m, a) -> {
			if ("getValue".equals(m.getName()) && a != null && a.length == 1 && a[0] instanceof Path) return row.get(a[0]);
			if ("setValue".equals(m.getName()) && a != null && a.length == 2 && a[1] instanceof Path) row.put((Path) a[1], a[0]);
			return null;
		});
		final Object table = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { com.onwbp.adaptation.AdaptationTable.class },
			(p, m, a) -> "getTablePath".equals(m.getName()) ? pTable : null);
		final com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext context = (com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext) java.lang.reflect.Proxy
			.newProxyInstance(loader, new Class<?>[] { com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext.class },
				(p, m, a) -> "getOccurrenceContextForUpdate".equals(m.getName()) ? values : "getTable".equals(m.getName()) ? table : null);
		KeyDefaults.fill(context);
		return row;
	}

	static Date day(final int pYear, final int pMonth, final int pDay)
	{
		final Calendar c = Calendar.getInstance();
		c.clear();
		c.set(pYear, pMonth - 1, pDay);
		return c.getTime();
	}

	static String read(final String pRoot, final String pFile) throws Exception
	{
		return new String(Files.readAllBytes(Paths.get(pRoot, pFile)), StandardCharsets.UTF_8);
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
