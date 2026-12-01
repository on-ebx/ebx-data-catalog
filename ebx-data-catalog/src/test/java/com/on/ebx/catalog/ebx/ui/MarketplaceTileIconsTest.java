package com.on.ebx.catalog.ebx.ui;
public final class MarketplaceTileIconsTest {
 public static void main(String[] args) {
  check(MarketplaceTileIcons.logo("SALESFORCE","TABLE").endsWith("/Salesforce.svg"),"exact source platform");
  check(MarketplaceTileIcons.logo("POSTGRESQL","TABLE").endsWith("/PostgreSQL.svg"),"postgres");
  check(MarketplaceTileIcons.logo("Salesforce account title","TABLE").equals(MarketplaceTileIcons.fallback("TABLE")),"no guessed vendor");
  check(MarketplaceTileIcons.logo("https://evil/logo.svg","TABLE").equals(MarketplaceTileIcons.fallback("TABLE")),"no arbitrary URLs");
  check(MarketplaceTileIcons.logo("SALESFORCE","PRODUCT").endsWith("/dataproduct.svg"),"neutral product");
  check(MarketplaceTileIcons.permittedPlatform(null,null)==null,"permission unavailable fails closed");
  check(!MarketplaceTileIcons.html("\"><script>","TABLE").contains("<script>"),"untrusted platform absent");
  check(MarketplaceTileIcons.html("KAFKA","TABLE").contains("data-icon-fallback"),"fallback resource");
  check(MarketplaceTileIcons.logoForSource("POSTGRESQL", "PostgreSQL", "POSTGRES_LOCAL", "Local Postgres").endsWith("/PostgreSQL.svg"), "postgres source logo");
  check(MarketplaceTileIcons.logoForSource("SNOWFLAKE", "", "OL_SNOWFLAKE_ACCOUNT", "Snowflake DW").endsWith("/Snowflake.svg"), "snowflake source logo");
  check(MarketplaceTileIcons.logoForSource("DATABRICKS", "", "OL_DATABRICKS", "Databricks Lakehouse").endsWith("/Databricks.svg"), "databricks source logo");
  check(MarketplaceTileIcons.logoForSource("OTHER", "Kafka", "OL_KAFKA", "Kafka Cluster").endsWith("/Kafka.svg"), "kafka source logo");
  check(MarketplaceTileIcons.logoForSource("OTHER", "", "OL_COLLIBRA_CATALOG", "Collibra DGC").endsWith("/Collibra.svg"), "collibra source logo");
  check(MarketplaceTileIcons.logoForSource("OTHER", "", "OL_JDE_ENTERPRISE", "JD Edwards EnterpriseOne").endsWith("/JDEdwards.svg"), "jde source logo");
  check(MarketplaceTileIcons.sourceLogoHtml("POSTGRESQL", "PostgreSQL", "POSTGRES_LOCAL", "Local Postgres").contains("PostgreSQL.svg"), "sourceLogoHtml output");
  System.out.println("PASS: marketplace exact platform local logos and neutral/fail-closed fallbacks");
 }
 private static void check(boolean p,String m){if(!p)throw new AssertionError(m);}
}
