package com.on.ebx.catalog.ebx.ui;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import com.on.ebx.catalog.core.CatalogPaths.Source;
import com.on.ebx.catalog.ebx.ui.CatalogExplorerUserService.SourceCategory;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;

public final class SourceExplorerGroupingTest
{
	public static void main(String[] args)
	{
		// 1. Verify Category Ordering
		check(SourceCategory.DATA_PLATFORMS.order < SourceCategory.DATABASE.order, "Platforms before Databases");
		check(SourceCategory.DATABASE.order < SourceCategory.BUSINESS_APPS.order, "Databases before Business Apps");
		check(SourceCategory.BUSINESS_APPS.order < SourceCategory.MESSAGING.order, "Business Apps before Messaging");
		check(SourceCategory.MESSAGING.order < SourceCategory.GOVERNANCE.order, "Messaging before Governance");
		check(SourceCategory.GOVERNANCE.order < SourceCategory.CLOUD_STORAGE.order, "Governance before Cloud Storage");
		check(SourceCategory.CLOUD_STORAGE.order < SourceCategory.OTHER.order, "Cloud Storage before Other");

		// 2. Test Source Categorization
		check(CatalogExplorerUserService.categorizeSource("SNOWFLAKE", "", "OL_SNOWFLAKE_ACCOUNT", "Snowflake DW") == SourceCategory.DATA_PLATFORMS, "Snowflake is DATA_PLATFORMS");
		check(CatalogExplorerUserService.categorizeSource("DATABRICKS", "", "OL_DATABRICKS", "Databricks Workspace") == SourceCategory.DATA_PLATFORMS, "Databricks is DATA_PLATFORMS");
		check(CatalogExplorerUserService.categorizeSource("POSTGRESQL", "PostgreSQL", "POSTGRES_LOCAL", "PostgreSQL") == SourceCategory.DATABASE, "PostgreSQL is DATABASE");
		check(CatalogExplorerUserService.categorizeSource("ORACLE", "Oracle", "ORACLE_PROD", "Oracle ERP") == SourceCategory.DATABASE, "Oracle is DATABASE");
		check(CatalogExplorerUserService.categorizeSource("SALESFORCE", "Salesforce", "OL_SALESFORCE", "Salesforce") == SourceCategory.BUSINESS_APPS, "Salesforce is BUSINESS_APPS");
		check(CatalogExplorerUserService.categorizeSource("SAP", "", "OL_SAP_ODATA", "SAP OData") == SourceCategory.BUSINESS_APPS, "SAP is BUSINESS_APPS");
		check(CatalogExplorerUserService.categorizeSource("OTHER", "", "OL_JDE_AIS", "JD Edwards AIS") == SourceCategory.BUSINESS_APPS, "JDE is BUSINESS_APPS");
		check(CatalogExplorerUserService.categorizeSource("KAFKA", "", "OL_KAFKA_CLUSTER", "Kafka Broker") == SourceCategory.MESSAGING, "Kafka is MESSAGING");
		check(CatalogExplorerUserService.categorizeSource("EBX", "FastTrackCatalogLocal", "FASTTRACK_LOCAL", "FastTrack EBX") == SourceCategory.GOVERNANCE, "EBX is GOVERNANCE");
		check(CatalogExplorerUserService.categorizeSource("OTHER", "", "OL_COLLIBRA_DGC", "Collibra DGC") == SourceCategory.GOVERNANCE, "Collibra is GOVERNANCE");
		check(CatalogExplorerUserService.categorizeSource("S3", "S3", "AWS_S3_DATA_LAKE", "AWS S3 Lake") == SourceCategory.CLOUD_STORAGE, "S3 is CLOUD_STORAGE");

		// 3. Test Logo URL Generation for Sources
		check(MarketplaceTileIcons.logoForSource("POSTGRESQL", "PostgreSQL", "POSTGRES_LOCAL", "PostgreSQL").endsWith("/PostgreSQL.svg"), "PostgreSQL logo path");
		check(MarketplaceTileIcons.logoForSource("SNOWFLAKE", "", "OL_SNOWFLAKE_ACCOUNT", "Snowflake").endsWith("/Snowflake.svg"), "Snowflake logo path");
		check(MarketplaceTileIcons.logoForSource("DATABRICKS", "", "OL_DATABRICKS", "Databricks").endsWith("/Databricks.svg"), "Databricks logo path");
		check(MarketplaceTileIcons.logoForSource("SALESFORCE", "Salesforce", "OL_SALESFORCE", "Salesforce").endsWith("/Salesforce.svg"), "Salesforce logo path");
		check(MarketplaceTileIcons.logoForSource("SAP", "", "OL_SAP_ODATA", "SAP OData").endsWith("/SAP.svg"), "SAP logo path");
		check(MarketplaceTileIcons.logoForSource("OTHER", "", "OL_JDE_AIS", "JD Edwards AIS").endsWith("/JDEdwards.svg"), "JDE logo path");
		check(MarketplaceTileIcons.logoForSource("KAFKA", "", "OL_KAFKA_CLUSTER", "Kafka").endsWith("/Kafka.svg"), "Kafka logo path");
		check(MarketplaceTileIcons.logoForSource("EBX", "FastTrackCatalogLocal", "FASTTRACK_LOCAL", "FastTrack").endsWith("/EBX.svg"), "EBX logo path");
		check(MarketplaceTileIcons.logoForSource("OTHER", "", "OL_COLLIBRA_DGC", "Collibra DGC").endsWith("/Collibra.svg"), "Collibra logo path");

		System.out.println("PASS: All 15 source categorization, ordering, and connector logo tests succeeded.");
	}

	private static void check(boolean condition, String message)
	{
		if (!condition)
		{
			throw new AssertionError("FAILED: " + message);
		}
	}
}
