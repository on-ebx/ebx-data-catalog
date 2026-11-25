package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.ebx.FieldAccess;

/**
 * Rule of 2026-10-14 (explorer-designer/PERMISSIONS.md), the parts that run without EBX: a flag, a pill or a sort that reads a
 * hidden field is dropped, an index is restricted to the keys the reader may read, and (read from the sources, argument: the
 * folder of the screens) the explorers install the field layer and read the fields they draw through it, never directly.
 */
public final class ExplorerRightsTest
{
	private ExplorerRightsTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		// flags: dropped one by one, order kept
		final Set<String> hidden = new HashSet<String>(Arrays.asList("undocumented", "lowTrust"));
		check(ExplorerRights.strip("drift undocumented notProfiled lowTrust", hidden).equals("drift notProfiled"), "hidden flags dropped: " + ExplorerRights.strip("drift undocumented notProfiled lowTrust", hidden));
		check(ExplorerRights.strip("undocumented", hidden).isEmpty() && ExplorerRights.strip(null, hidden).isEmpty(), "nothing left, null safe");
		check(ExplorerRights.strip("a b", Collections.<String>emptySet()).equals("a b"), "nothing hidden: unchanged");
		final Map<String, String> pills = new LinkedHashMap<String, String>();
		pills.put("drift", "Drift");
		pills.put("lowTrust", "Low trust");
		pills.put("noDomain", "No domain");
		check(ExplorerRights.without(pills, hidden).keySet().equals(new java.util.LinkedHashSet<String>(Arrays.asList("drift", "noDomain"))), "a pill of a hidden flag is not drawn");
		// without a session (module tasks), nothing is hidden; the dependency table is complete for every flag and sort offered
		check(ExplorerRights.hidden(FieldAccess.of(null), null, ExplorerRights.ASSET_FLAGS, null).isEmpty(), "no session: nothing hidden");
		check(ExplorerRights.hidden(null, null, ExplorerRights.PRODUCT_FLAGS, null).isEmpty(), "no field layer: nothing hidden");
		check(names(ExplorerRights.ASSET_FLAGS).equals(new HashSet<String>(Arrays.asList("drift", "lowTrust", "unclassified", "undocumented", "notProfiled", "noDomain"))), "every asset flag has its dependencies");
		check(names(ExplorerRights.PRODUCT_FLAGS).containsAll(Arrays.asList("portLate", "requests", "noPort", "noAssets", "noOwner", "noDescription", "noDomain", "lowTrust")), "every product flag has its dependencies");
		check(names(ExplorerRights.ASSET_SORTS).equals(new HashSet<String>(CatalogExplorerUserService.ASSET_SORTS)), "every asset sort has its dependencies");
		check(names(ExplorerRights.SOURCE_SORTS).equals(new HashSet<String>(CatalogExplorerUserService.SOURCE_SORTS)), "every source sort has its dependencies");
		check(names(ExplorerRights.PRODUCT_SORTS).equals(new HashSet<String>(CatalogExplorerUserService.PRODUCT_SORTS)), "every product sort has its dependencies");
		// a sort that reads a hidden field is never applied by the server
		check(CatalogExplorerUserService.sortOf("rows", new HashSet<String>(Collections.singleton("rows"))).equals(FacetIndex.NAME) && CatalogExplorerUserService.sortOf("trust", hidden).equals("trust")
			&& CatalogExplorerUserService.sortOf(null, hidden).equals(FacetIndex.NAME), "hidden sort falls back to the name");
		// the cached index is restricted to the keys the reader may read now
		final Set<String> visible = new HashSet<String>(Arrays.asList("a", "b"));
		check(IndexCache.restrict(null, null) == null, "no session, no search: every key");
		check(IndexCache.restrict(null, visible) == visible, "no search: the visible keys");
		check(IndexCache.restrict(new HashSet<String>(Arrays.asList("b", "c")), visible).equals(Collections.singleton("b")), "a search hit the reader may not read is dropped");
		check(IndexCache.restrict(new HashSet<String>(Arrays.asList("c")), null).equals(Collections.singleton("c")), "no restriction without a session");
		// counts over the visible rows only
		final FacetIndex index = new FacetIndex(Arrays.asList("kind"), Arrays.asList("n"), Arrays.asList(new FacetIndex.Row("a", "", "a", new String[][] { { "TABLE" } }, new long[] { 1 }),
			new FacetIndex.Row("b", "", "b", new String[][] { { "VIEW" } }, new long[] { 1 }), new FacetIndex.Row("c", "", "c", new String[][] { { "SECRET" } }, new long[] { 1 })));
		check(!index.values("kind", visible).containsKey("SECRET") && index.values("kind").containsKey("SECRET"), "a facet value of an invisible row is not listed");
		final FacetIndex.Result result = index.query(null, IndexCache.restrict(null, visible), null, FacetIndex.NAME, 0);
		check(result.rows.size() == 2 && !result.counts.get("kind").containsKey("SECRET"), "totals and counts over the visible rows");
		// search re-check: no field layer, the engine's answer stands
		check(ExplorerReads.matchesVisible(null, null, Collections.<com.orchestranetworks.schema.Path>emptyList(), Arrays.asList("x")), "no field layer: the engine's hit stands");
		check(ExplorerReads.plain("Crème BRÛLÉE").equals("creme brulee"), "the re-check compares like the search words");

		if (pArgs.length > 0) sources(new File(pArgs[0]));
		System.out.println("PASS: explorer rights (flags, pills, sorts, visible keys, search re-check" + (pArgs.length > 0 ? ", screens read through the field layer" : "") + ")");
	}

	/** The screens install the field layer and read what they draw through it. */
	static void sources(final File pFolder) throws Exception
	{
		final Pattern direct = Pattern.compile("\\b[a-zA-Z][a-zA-Z0-9]*\\.get(String)?\\((Asset|Column|Source|CatalogPaths)\\.");
		for (final String name : new String[] { "CatalogExplorerUserService.java", "CatalogFacts.java" })
		{
			final String text = read(new File(pFolder, name));
			final Matcher m = direct.matcher(text);
			check(!m.find(), name + " reads a field without the field layer: " + (m.find(0) ? text.substring(m.start(), Math.min(text.length(), m.start() + 60)) : ""));
		}
		for (final String name : new String[] { "CatalogExplorerUserService.java", "MarketplaceUserService.java", "ProductWizardUserService.java", "LineageNeighbors.java" })
		{
			check(read(new File(pFolder, name)).contains("FieldAccess.open("), name + " does not install the field layer");
		}
		check(read(new File(pFolder, "FormHtml.java")).contains("FieldAccess.current()"), "FormHtml.value does not consult the field layer");
		check(read(new File(pFolder, "IndexCache.java")).contains("datasetOnly("), "the indexes are not built at the dataset level");
	}

	static String read(final File pFile) throws Exception
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	static Set<String> names(final java.util.List<ExplorerRights.Dep> pDeps)
	{
		final Set<String> out = new HashSet<String>();
		for (final ExplorerRights.Dep d : pDeps) out.add(d.name);
		return out;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
