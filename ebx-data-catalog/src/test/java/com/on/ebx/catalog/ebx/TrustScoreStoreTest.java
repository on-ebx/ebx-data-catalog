package com.on.ebx.catalog.ebx;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;

/**
 * Audit D2-03, offline: the trust score is stored. The decisions of the store are pure and run here; the rest is read in the sources:
 * the value functions answer the stored figure and scan nothing, the trigger of Column recomputes, the MCP tools read no table whole.
 * <p>
 * Argument: the module's {@code src/main/java} directory.
 */
public final class TrustScoreStoreTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		// the column fields the score reads recompute; the routine scan dates do not
		check(TrustScoreStore.relevantColumnChange(true, Collections.<com.orchestranetworks.schema.Path>emptyList()), "a new column recomputes");
		check(TrustScoreStore.relevantColumnChange(false, Arrays.asList(CatalogPaths.Column.DESCRIPTION)), "description recomputes");
		check(TrustScoreStore.relevantColumnChange(false, Arrays.asList(CatalogPaths.Column.DRIFT_FLAG)), "drift recomputes");
		check(TrustScoreStore.relevantColumnChange(false, Arrays.asList(CatalogPaths.Column.LAST_PROFILED_AT)), "a profile recomputes");
		check(!TrustScoreStore.relevantColumnChange(false, Arrays.asList(CatalogPaths.Column.LAST_SEEN)), "the routine scan date does not");
		check(!TrustScoreStore.relevantColumnChange(false, Collections.<com.orchestranetworks.schema.Path>emptyList()), "no change, no recompute");
		// a write only when the figure moved or none was stored
		check(TrustScoreStore.mustWrite(null, 40) && TrustScoreStore.mustWrite(Integer.valueOf(40), 55) && !TrustScoreStore.mustWrite(Integer.valueOf(55), 55), "write only on change");
		// the refresh pass: no time, or older than the age
		final Date now = new Date(1790000000000L);
		check(TrustScoreStore.needsRefresh(null, now, TrustScoreStore.DEFAULT_MAX_AGE_MS), "never scored");
		check(!TrustScoreStore.needsRefresh(new Date(now.getTime() - 3600000L), now, TrustScoreStore.DEFAULT_MAX_AGE_MS), "an hour old: fresh");
		check(TrustScoreStore.needsRefresh(new Date(now.getTime() - 25L * 3600000L), now, TrustScoreStore.DEFAULT_MAX_AGE_MS), "25 hours old: refreshed");
		check(!TrustScoreStore.needsRefresh(new Date(0L), now, Long.MAX_VALUE), "missing-only pass keeps old scores");

		check(TrustScoreStore.relevantAssetChange(Arrays.asList(CatalogPaths.Asset.DESCRIPTION)) && TrustScoreStore.relevantAssetChange(Arrays.asList(CatalogPaths.Asset.OWNER)), "an edit of description or owner recomputes");
		check(!TrustScoreStore.relevantAssetChange(Arrays.asList(CatalogPaths.Asset.LAST_SEEN, CatalogPaths.Asset.ROW_COUNT)), "a scan date or a row count does not");
		check(TrustScoreStore.defaultLimit() == 2000, "default limit");

		if (pArgs.length > 0)
		{
			final String root = pArgs[0] + "/com/on/ebx/catalog/ebx/";
			final String asset = read(root + "TrustScoreFunction.java");
			final String getValue = asset.substring(asset.indexOf("public Object getValue"), asset.indexOf("public static int score(final Adaptation pAsset)"));
			check(getValue.contains("TrustScoreStore.stored") && !getValue.contains("createRequest") && !getValue.contains("score("), "Asset.trustScore reads the stored field, no column request");
			final String product = read(root + "ProductTrustScoreFunction.java");
			final String productGet = product.substring(product.indexOf("public Object getValue"), product.indexOf("/** The score with member scores"));
			check(productGet.contains("TrustScoreStore.stored") && !productGet.contains("score("), "DataProduct.trustScore reads the stored field");
			check(!product.contains("TrustScoreFunction.score(asset)"), "a product never scans a member's columns");
			final String trigger = read(root + "trigger/ColumnTrigger.java");
			check(trigger.contains("TrustScoreStore.columnChanged"), "the Column trigger recomputes the asset's score");
			final String installer = read(root + "CatalogInstaller.java");
			check(installer.contains("TrustScoreStore.fillMissing") && installer.indexOf("TrustScoreStore.fillMissing") < installer.indexOf("StartupPasses.schedule(passes"), "a startup pass stores the missing scores (and so honours startup.sweeps=off)");
			final String assetTrigger = read(root + "trigger/CustomAttributeValueTrigger.java");
			check(assetTrigger.contains("handleAfterModify") && assetTrigger.contains("TrustScoreStore.assetChanged") && assetTrigger.contains("CatalogPaths.ASSET.equals"), "the Asset trigger recomputes on an edit of a field the score reads");
			final String facts = read(root + "ui/CatalogFacts.java");
			check(facts.contains("TrustScoreStore.stored(a)"), "the facts read the stored score");
			final String mcp = read(root + "mcp/CatalogMcpTools.java");
			for (final String whole : new String[] { "rows(CatalogPaths.DATA_PRODUCT, null)", "rows(CatalogPaths.OUTPUT_PORT, null)", "rows(CatalogPaths.GLOSSARY_TERM, null)",
				"rows(CatalogPaths.ALERT,", "rows(CatalogPaths.COLUMN," })
			{
				check(!mcp.contains(whole), "no MCP tool reads a whole table or all the rows of a key: " + whole);
			}
			check(read(root + "ui/IndexCache.java").indexOf("DATED_KINDS") < 0, "IndexCache has no dated kinds any more");
		}
		System.out.println("PASS: stored trust score (decisions, value functions without a column scan, trigger, bounded MCP reads)");
	}

	static String read(final String pPath) throws Exception
	{
		return new String(Files.readAllBytes(Paths.get(pPath)), StandardCharsets.UTF_8);
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
