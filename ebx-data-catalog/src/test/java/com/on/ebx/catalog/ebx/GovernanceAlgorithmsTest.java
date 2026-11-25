package com.on.ebx.catalog.ebx;
import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
public final class GovernanceAlgorithmsTest {
 public static void main(String[] args) {
  List<String[]> edges=Arrays.asList(new String[]{"ingest","transform"},new String[]{"transform","warehouse"},new String[]{"warehouse","bi"},new String[]{"warehouse","bi"},new String[]{"ingest","sibling"});
  check(BulkGovernance.reachable(Arrays.asList("transform"),edges,"BOTH",6,20).equals(new TreeSet<String>(Arrays.asList("ingest","warehouse","bi"))),"independent traversal must not spill into sibling");
  check(BulkGovernance.reachable(Arrays.asList("transform"),edges,"DOWNSTREAM",1,20).equals(new TreeSet<String>(Arrays.asList("warehouse"))),"depth");
  List<String[]> cycle=Arrays.asList(new String[]{"a","b"},new String[]{"b","a"});
  check(BulkGovernance.reachable(Arrays.asList("a"),cycle,"BOTH",10,20).equals(new TreeSet<String>(Arrays.asList("b"))),"cycle dedup");
  try{BulkGovernance.reachable(Arrays.asList("ingest"),edges,"DOWNSTREAM",6,1);throw new AssertionError("overflow");}catch(IllegalArgumentException expected){}
  try{BulkGovernance.reachable(Arrays.asList("ingest"),edges,"WRONG",6,10);throw new AssertionError("direction");}catch(IllegalArgumentException expected){}
  List<ObjectNode> evidence=Arrays.asList(edge("1","a","b","IDENTITY",null),edge("2","b","c","UNKNOWN",null),edge("3","c","d","TRANSFORMATION","hash"));
  List<String[]> safe=BulkGovernance.traversable(evidence,new TreeSet<String>());
  check(BulkGovernance.reachable(Arrays.asList("a"),safe,"DOWNSTREAM",6,20).equals(new TreeSet<String>(Arrays.asList("b"))),"unknown transforms stop propagation by default");
  check(BulkGovernance.reachable(Arrays.asList("d"),safe,"UPSTREAM",6,20).isEmpty(),"upstream transforms also stop propagation");
  List<String[]> reviewed=BulkGovernance.traversable(evidence,new TreeSet<String>(Arrays.asList("2")));
  check(BulkGovernance.reachable(Arrays.asList("a"),reviewed,"DOWNSTREAM",6,20).equals(new TreeSet<String>(Arrays.asList("b","c"))),"only explicitly reviewed barrier may be crossed");
  check(BulkGovernance.transformationBarrier(edge("4","a","b","IDENTITY","mask")),"identity label cannot override transformation text");
  try{BulkGovernance.traversable(evidence,new TreeSet<String>(Arrays.asList("missing")));throw new AssertionError("missing reviewed edge accepted");}catch(IllegalArgumentException expected){}
  ObjectNode approved=BulkGovernance.JSON.createObjectNode();approved.put("previewCreatedAt",100L);approved.put("previewExpiresAt",600100L);approved.put("reviewer","admin");
  approved.set("graph",BulkGovernance.JSON.valueToTree(evidence));
  ObjectNode same=approved.deepCopy();same.put("previewCreatedAt",200L);same.put("previewExpiresAt",600200L);
  check(BulkGovernance.sameReviewedPlan(same,approved,200L),"recomputed preview clock does not invalidate unchanged evidence");
  ((ObjectNode)same.path("graph").get(1)).put("transformation","mask");
  check(!BulkGovernance.sameReviewedPlan(same,approved,200L),"same endpoints with changed transformation must require reapproval");
  same=approved.deepCopy();same.put("reviewer","other");
  check(!BulkGovernance.sameReviewedPlan(same,approved,200L),"reviewer identity is bound");
  check(!BulkGovernance.sameReviewedPlan(approved,approved,600100L),"core expiry cannot be bypassed via direct apply");
  check(!BulkGovernance.sameReviewedPlan(approved,approved,99L),"future preview invalid");
  check(!OperationalMetadata.replace(new Date(20),"FAIL",new Date(10),"COMPLETE"),"late event");
  check(!OperationalMetadata.replace(new Date(20),"COMPLETE",new Date(20),"START"),"terminal cannot regress");
  check(OperationalMetadata.replace(new Date(20),"RUNNING",new Date(20),"COMPLETE"),"terminal wins");
  check(OperationalMetadata.replace(null,null,new Date(0),"COMPLETE"),"epoch and zero are valid");
  System.out.println("PASS: direction/cycle/limits, transformation barriers and explicit review, graph/reviewer/expiry binding, load-event ordering");
 }
 static ObjectNode edge(String id,String from,String to,String type,String transformation){ObjectNode e=BulkGovernance.JSON.createObjectNode();e.put("id",id);e.put("from",from);e.put("to",to);e.put("transformationType",type);e.put("transformation",transformation);return e;}
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
}
