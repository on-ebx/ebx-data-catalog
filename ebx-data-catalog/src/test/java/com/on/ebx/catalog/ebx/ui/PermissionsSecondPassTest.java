package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.DataProduct;
import com.orchestranetworks.schema.Path;

/**
 * Second pass of the rule of 2026-10-14 (explorer-designer/PERMISSIONS.md), the parts that run without EBX: the per-record
 * masks of the explorers' counts and sorts, the fields an XPath filter reads (exact counts of the record forms), the token of
 * a visible set; and, read from the sources (argument: the module's java root, com/on/ebx/catalog), that the record form
 * writes every pane under the field layer, that no read path waives EBX's record rules for administrators, that the
 * triggers ask the writer's launch right and that the server-mode explorers count through the masks.
 */
public final class PermissionsSecondPassTest
{
	private PermissionsSecondPassTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		masks();
		specs();
		filters();
		tokens();
		if (pArgs.length > 0) sources(new File(pArgs[0]));
		System.out.println("PASS: permissions second pass (row masks, mask specs, filter fields, visible tokens" + (pArgs.length > 0 ? ", sources" : "") + ")");
	}

	/** A field hidden on ONE record leaves that row's facet value, flag, sort key, name and group out of the counts and order. */
	static void masks()
	{
		final FacetIndex index = new FacetIndex(Arrays.asList("sensitivity", "flags"), Arrays.asList("rows"),
			Arrays.asList(new FacetIndex.Row("a", "SRC1", "alpha", new String[][] { { "PII" }, { "drift", "undocumented" } }, new long[] { 900 }),
				new FacetIndex.Row("b", "SRC1", "beta", new String[][] { { "PII" }, { "undocumented" } }, new long[] { 10 }),
				new FacetIndex.Row("c", "SRC2", "gamma", new String[][] { { "PUBLIC" }, {} }, new long[] { 50 })));
		final Map<String, FacetIndex.RowMask> masks = new HashMap<String, FacetIndex.RowMask>();
		final FacetIndex.RowMask m = new FacetIndex.RowMask().facet("sensitivity").value("flags", "undocumented").sort("rows");
		m.name = "zeta";
		m.group = "none";
		masks.put("a", m);
		check(index.masked(null) == index && index.masked(Collections.<String, FacetIndex.RowMask>emptyMap()) == index, "no mask: the index itself");
		final FacetIndex seen = index.masked(masks);
		final FacetIndex.Result all = seen.query(null, null, null, FacetIndex.NAME, 0);
		check(all.counts.get("sensitivity").get("PII").intValue() == 1, "a hidden sensitivity is not counted: " + all.counts.get("sensitivity"));
		check(all.counts.get("flags").get("undocumented").intValue() == 1 && all.counts.get("flags").get("drift").intValue() == 1, "only the hidden flag is dropped: " + all.counts.get("flags"));
		check(all.groups.get("none").intValue() == 1 && all.groups.get("SRC1").intValue() == 1, "a hidden group goes to its fallback: " + all.groups);
		final FacetIndex.Result byRows = seen.query(null, null, null, "rows", 0);
		check(byRows.rows.get(0).key.equals("c") && byRows.rows.get(2).key.equals("a"), "a hidden sort key reads as 0 (an empty field)");
		check(all.rows.get(all.rows.size() - 1).key.equals("a"), "the name the reader may see orders the row");
		final Map<String, Set<String>> pii = new HashMap<String, Set<String>>();
		pii.put("sensitivity", new HashSet<String>(Collections.singleton("PII")));
		check(seen.query(pii, null, null, FacetIndex.NAME, 0).rows.size() == 1, "filtering on a value hidden on a record does not find that record");
		check(index.query(pii, null, null, FacetIndex.NAME, 0).rows.size() == 2, "the shared index is not modified");
		check(new FacetIndex.RowMask().isEmpty() && !new FacetIndex.RowMask().sort("x").isEmpty(), "empty mask");
	}

	/** The mask specs: what each hidden field removes from an asset or product row (pure part, no record). */
	static void specs()
	{
		final Map<Path, String> values = new HashMap<Path, String>();
		values.put(Asset.BUSINESS_NAME, "Customers");
		values.put(Asset.QUALIFIED_NAME, "DB.SALES.CUSTOMERS");
		FacetIndex.RowMask m = ExplorerRights.ASSET_MASK.mask(new HashSet<Path>(Arrays.asList(Asset.SENSITIVITY)), values::get);
		check(m.facets.contains("sensitivity") && m.values.get("flags").contains("unclassified") && m.name == null && m.group == null, "hidden sensitivity: its facet and the flag reading it");
		m = ExplorerRights.ASSET_MASK.mask(new HashSet<Path>(Arrays.asList(Asset.BUSINESS_NAME)), values::get);
		check("db.sales.customers".equals(m.name), "hidden business name: the row is named by what the card shows: " + m.name);
		m = ExplorerRights.ASSET_MASK.mask(new HashSet<Path>(Arrays.asList(Asset.BUSINESS_NAME, Asset.QUALIFIED_NAME)), values::get);
		check("".equals(m.name), "no visible name: empty");
		m = ExplorerRights.ASSET_MASK.mask(new HashSet<Path>(Arrays.asList(Asset.SOURCE, Asset.ROW_COUNT)), values::get);
		check(m.facets.contains("source") && "none".equals(m.group) && m.sorts.contains("rows"), "hidden source and row count: facet, group and sort");
		check(ExplorerRights.ASSET_MASK.mask(Collections.<Path>emptySet(), values::get).isEmpty(), "nothing hidden: no mask");
		m = ExplorerRights.PRODUCT_MASK.mask(new HashSet<Path>(Arrays.asList(DataProduct.OWNER)), p -> null);
		check(m.facets.contains("owner") && m.values.get("flags").containsAll(Arrays.asList("noOwner", "attention")), "hidden owner: noOwner and attention go");
		check(ExplorerRights.ASSET_MASK.fields().containsAll(Arrays.asList(Asset.TRUST_SCORE, Asset.DESCRIPTION, Asset.OWNER, Asset.TAGS))
			&& !ExplorerRights.ASSET_MASK.fields().contains(CatalogPaths.Column.DRIFT_FLAG), "fields asked per record: the asset's own, never another table's");
		final Set<String> facets = new HashSet<String>(ExplorerRights.ASSET_MASK.facets.keySet());
		facets.add("flags");
		facets.add("product");
		check(facets.equals(new HashSet<String>(CatalogExplorerUserService.ASSET_FILTERS)), "every asset facet is masked or comes from another table: " + facets);
		check(new HashSet<String>(CatalogExplorerUserService.SOURCE_FILTERS).equals(ExplorerRights.SOURCE_MASK.facets.keySet()), "every source facet is masked");
		final Set<String> productFacets = new HashSet<String>(ExplorerRights.PRODUCT_MASK.facets.keySet());
		productFacets.add("flags");
		productFacets.add("channel");
		check(productFacets.equals(new HashSet<String>(CatalogExplorerUserService.PRODUCT_FILTERS)), "every product facet is masked or comes from another table");
	}

	/** The fields an XPath filter reads: what a record-form figure re-checks on each counted row. */
	static void filters()
	{
		final List<Path> f = ExplorerReads.fieldsOf("./asset='a./b''s ./x' and (./status='PENDING' or ./a/b=1) and osd:is-null(./asset)");
		check(f.equals(Arrays.asList(Path.parse("./asset"), Path.parse("./status"), Path.parse("./a/b"))), "fields of a filter, literals skipped: " + f);
		check(ExplorerReads.fieldsOf(null).isEmpty() && ExplorerReads.fieldsOf("").isEmpty(), "no filter, no field");
		check(ExplorerReads.conditionVisible(null, null, f), "no field layer: every row counts");
	}

	/** The token of a visible set changes with the set, not with its order. */
	static void tokens()
	{
		final String a = IndexCache.setToken(new LinkedHashSet<String>(Arrays.asList("1", "2", "3")));
		check(a.equals(IndexCache.setToken(new LinkedHashSet<String>(Arrays.asList("3", "1", "2")))), "order-independent");
		check(!a.equals(IndexCache.setToken(new LinkedHashSet<String>(Arrays.asList("1", "2", "4")))), "one record swapped for another changes the token");
		check(!a.equals(IndexCache.setToken(new LinkedHashSet<String>(Arrays.asList("1", "2")))), "one record fewer changes the token");
	}

	static void sources(final File pRoot) throws Exception
	{
		final File ui = new File(pRoot, "ebx/ui");
		final String form = read(new File(ui, "CatalogForm.java"));
		check(form.contains("addHomeTab(FieldScopedPane.of(") && form.contains("FieldScopedPane.of(tab.pane)"), "the record form writes every pane under the field layer");
		check(read(new File(ui, "FieldScopedPane.java")).contains("FieldAccess.open("), "FieldScopedPane installs the field layer");
		for (final String name : new String[] { "AssetPanes.java", "AlertEvidencePane.java", "RelatedPane.java", "OutputPortsPane.java", "SourcePanes.java", "LineageJourneyPane.java" })
		{
			check(!read(new File(ui, name)).contains("isPrivileged("), name + " waives EBX's record rules for administrators");
		}
		check(read(new File(ui, "LineageJourneyPane.java")).contains("new AssetPanes.Lookups(dataset,context.getSession())"), "the journey resolves its nodes under the reader's session");
		check(read(new File(ui, "AssetPanes.java")).contains("IMPACT_LIMIT, reader)") && read(new File(ui, "AlertEvidencePane.java")).contains("IMPACT_LIMIT, pReader)"), "impact walks run as the reader");
		check(read(new File(ui, "AssetPanes.java")).contains("mayRunOn(TagReviewServiceDeclaration.SERVICE_KEY"), "the Classify link asks the service permission");
		check(read(new File(ui, "SourcePanes.java")).contains("SourcePanes.mayRun(com.on.ebx.catalog.ebx.FieldAccess.forSession("), "the Run link of a flow asks the service permission");
		check(read(new File(ui, "OutputPortsPane.java")).contains("mayLaunch("), "Publish / Simulate on the forms ask the launch right");
		final String explorer = read(new File(ui, "CatalogExplorerUserService.java"));
		check(!explorer.contains("index.facets.query(") && !explorer.contains("index.facets.values(") && explorer.contains("this.exact(facets).query("), "the server-mode explorers count and sort through the per-record masks");
		check(!explorer.contains("Favorites.keys(this.dataset, Favorites.login(") && !read(new File(ui, "MarketplaceUserService.java")).contains("Favorites.keys(this.dataset, login,"), "favorites are filtered at the source");
		final File ebx = new File(pRoot, "ebx");
		check(read(new File(ebx, "TagReviews.java")).contains("ProcessWorkflows.mayLaunchFromTrigger("), "the tag review asks the writer's launch right");
		check(read(new File(ebx, "trigger/AccessRequestTrigger.java")).contains("ProcessWorkflows.launchRefusal("), "the access request asks the requester's launch right");
		check(read(new File(ebx, "trigger/AlertTrigger.java")).contains("ProcessWorkflows.mayLaunchFromTrigger("), "the alert dispatch asks the writer's launch right");
		for (final String name : new String[] { "CatalogFacts.java", "MarketplaceUserService.java", "CatalogExplorerUserService.java" })
		{
			final java.util.regex.Matcher m = java.util.regex.Pattern.compile("IndexCache\\.key\\(\"\\w+\", \\w+(?:\\.\\w+)?, \\w+(?:\\.\\w+)?\\)").matcher(read(new File(ui, name)));
			check(!m.find(), name + " keys an index without the visible sets of its tables");
		}
	}

	static String read(final File pFile) throws Exception
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
