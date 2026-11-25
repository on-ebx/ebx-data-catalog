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
  System.out.println("PASS: marketplace exact platform local logos and neutral/fail-closed fallbacks");
 }
 private static void check(boolean p,String m){if(!p)throw new AssertionError(m);}
}
