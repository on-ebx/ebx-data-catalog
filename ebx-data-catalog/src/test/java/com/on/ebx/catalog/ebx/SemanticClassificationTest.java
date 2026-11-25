package com.on.ebx.catalog.ebx;

public final class SemanticClassificationTest {
 public static void main(String[] args) {
  SemanticClassification.Report r=new SemanticClassification.Report();
  for(String id:new String[]{"1","2","3"}) {SemanticClassification.Item i=new SemanticClassification.Item();i.id=id;i.outcome="No valid answer returned";r.items.add(i);}
  r.terms.put("COUNTRY_CODE","Country code");
  SemanticClassification.parse("{\"columns\":[{\"id\":\"1\",\"meaning\":\"Country code\",\"term\":\"COUNTRY_CODE\",\"confidence\":90},{\"id\":\"2\",\"meaning\":\"Country name\",\"term\":\"invented\"},{\"id\":\"999\"}]}",r);
  check(r.items.get(0).outcome.startsWith("Approved"),"approved candidate accepted");
  check(r.items.get(1).outcome.startsWith("Rejected"),"hallucinated code rejected");
  check(r.items.get(2).outcome.equals("No valid answer returned"),"missing answer explicit");
  check(r.rejected==2,"rejected count");
  try {SemanticClassification.parse("{}",r);throw new AssertionError("invalid schema accepted");}catch(IllegalArgumentException expected){}
  SemanticClassification.Report draft=new SemanticClassification.Report();SemanticClassification.Item i=new SemanticClassification.Item();i.id="1";draft.items.add(i);
  SemanticClassification.parse("{\"columns\":[{\"id\":\"1\",\"meaning\":\"Country name\",\"definition\":\"Name of a country\",\"term\":\"\",\"confidence\":75}]}",draft);
  check(i.outcome.startsWith("Draft"),"no match yields draft, not privacy clearance");
  System.out.println("PASS: semantic response parsing, unknown codes, missing columns, explicit drafts and scores");
 }
 static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
}
