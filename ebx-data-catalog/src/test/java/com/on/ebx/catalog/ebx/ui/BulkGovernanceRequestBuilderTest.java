package com.on.ebx.catalog.ebx.ui;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
public final class BulkGovernanceRequestBuilderTest {
 public static void main(String[] args)throws Exception {
  ObjectNode scope=(ObjectNode)new ObjectMapper().readTree("{\"table\":\"Column\",\"ids\":[\"7\",\"9\"]}");
  ObjectNode r=BulkGovernanceRequestBuilder.build(scope,"propagate","PII, PII\nFINANCE","BOTH","3","","Review \"quoted\"");
  check(r.path("ids").equals(scope.path("ids")),"selection retained");
  check(r.path("tags").size()==2&&r.path("depth").asInt()==3,"validated tags/depth");
  check(new ObjectMapper().readTree(r.toString()).path("reason").asText().equals("Review \"quoted\""),"JSON escaping");
  check(!BulkGovernanceRequestBuilder.fingerprint("a","b").equals(BulkGovernanceRequestBuilder.fingerprint("a","edited")),"edit invalidates fingerprint");
  check(!BulkGovernanceRequestBuilder.fingerprint("a,b","c").equals(BulkGovernanceRequestBuilder.fingerprint("a","b,c")),"unambiguous fingerprint");
  rejected(()->BulkGovernanceRequestBuilder.build(scope,"propagate","PII","BOTH","11","","reason"));
  rejected(()->BulkGovernanceRequestBuilder.build(scope,"tag","","BOTH","3","","reason"));
  rejected(()->BulkGovernanceRequestBuilder.build(scope,"tag","PII","BOTH","3","",""));
  rejected(()->BulkGovernanceRequestBuilder.build(scope,"annotate","","BOTH","3","text","reason"));
  scope.put("table","LineageEdge");
  r=BulkGovernanceRequestBuilder.build(scope,"annotate","","DOWNSTREAM","3","<reviewed>","reason");
  check("<reviewed>".equals(r.path("annotation").asText()),"annotation literal preserved");
  check(scope.path("ids").size()==2&&!scope.has("reason"),"selection not mutated");
  System.out.println("PASS: bulk standard request validation, selection preservation, escaping and edit detection");
 }
 interface Action{void run();}
 static void rejected(Action a){try{a.run();throw new AssertionError("accepted invalid input");}catch(IllegalArgumentException expected){}}
 static void check(boolean p,String m){if(!p)throw new AssertionError(m);}
}
