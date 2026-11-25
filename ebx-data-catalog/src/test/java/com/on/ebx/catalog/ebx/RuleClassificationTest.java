package com.on.ebx.catalog.ebx;

public final class RuleClassificationTest {
 public static void main(String[] args) {
  yes("Geographies/Geographies/root/Country","Alpha2Code","STRING");
  yes("Geographies/Geographies/root/Country","Alpha3Code","STRING");
  yes("Country","NumericCode","INTEGER");
  yes("Country","Name","STRING");
  yes("Countries","NameFR","STRING");
  yes("public.currency","IsoCode","STRING");
  yes("Languages","Code","STRING");
  yes("Units","Symbol","STRING");
  yes("Company","Address/CountryCode","STRING");
  no("Person","Name","STRING");
  no("Company","Name","STRING");
  no("Account","Id","STRING");
  no("Country","Name","BOOLEAN");
  no("Country","CustomerName","STRING");
  no("Country","OtherCodes/Name","STRING");
  no("Country","CountryCodeVerified","STRING");
  no(null,"Name","STRING");no("Country",null,"STRING");no("Country","Name",null);
  System.out.println("PASS: reference rule coverage and ambiguous/unsupported metadata exclusions");
 }
 static void yes(String a,String f,String t){if(!RuleClassification.reference(a,f,t))throw new AssertionError("missed "+a+"/"+f);}
 static void no(String a,String f,String t){if(RuleClassification.reference(a,f,t))throw new AssertionError("false match "+a+"/"+f);}
}
