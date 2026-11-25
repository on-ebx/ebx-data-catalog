package com.on.ebx.catalog.ebx;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.ebx.trigger.PolicyRegistryTrigger;
import com.on.ebx.catalog.ebx.trigger.TagPolicyBindingTrigger;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.OperationException;
import java.lang.reflect.Proxy;

public final class PolicyRegistryTest {
 public static void main(String[] args)throws Exception{
  PolicyRegistry.validateReferences(BulkGovernance.JSON.readTree("[{\"id\":\"P1\",\"version\":\"v1\"}]"));
  ArrayNode legacy=(ArrayNode)BulkGovernance.JSON.readTree("[{\"id\":\"OLD\",\"type\":\"RETENTION\"}]");
  check(PolicyRegistry.newBindings(legacy,legacy.deepCopy()).isEmpty(),"unchanged legacy preserved without reinterpretation");
  ArrayNode edited=legacy.deepCopy();((ObjectNode)edited.get(0)).put("type","SENSITIVITY");
  try{PolicyRegistry.validateReferences(PolicyRegistry.newBindings(legacy,edited));throw new AssertionError("edited legacy accepted");}catch(IllegalArgumentException expected){}
  check(PolicyRegistry.newBindings(legacy,BulkGovernance.JSON.createArrayNode()).isEmpty(),"explicit clearing allowed by validation for administrator");
  for(String invalid:new String[]{"[] {}","[{\"id\":\"P1\",\"id\":\"P2\",\"version\":\"v1\"}]"})try{PolicyRegistry.parseBindings(invalid);throw new AssertionError("ambiguous JSON accepted");}catch(Exception expected){}
  for(String invalid:new String[]{"[{\"id\":\"P1\",\"type\":\"RETENTION\"}]","[{\"id\":\"P1\",\"version\":\"v1\",\"active\":true}]","[{\"id\":\"P1\",\"version\":\"v1\"},{\"id\":\"P1\",\"version\":\"v1\"}]"})try{PolicyRegistry.validateReferences(BulkGovernance.JSON.readTree(invalid));throw new AssertionError("bad reference");}catch(IllegalArgumentException expected){}
  ObjectNode d=definition("P1");long now=1000;
  check("RESOLVED".equals(PolicyRegistry.validity(d,now)),"active effective definition");
  d.put("status","DRAFT");check("NOT_ACTIVE".equals(PolicyRegistry.validity(d,now)),"draft cannot bind");d.put("status","ACTIVE");
  d.put("effectiveTo","1970-01-01T00:00:01Z");check("EXPIRED".equals(PolicyRegistry.validity(d,now)),"exclusive end enforced");d.putNull("effectiveTo");
  d.put("effectiveFrom","1970-01-01T00:00:02Z");check("NOT_YET_EFFECTIVE".equals(PolicyRegistry.validity(d,now)),"future version blocked");
  d.put("effectiveFrom","bad");check("INVALID_INTERVAL".equals(PolicyRegistry.validity(d,now)),"malformed interval");
  ArrayNode items=BulkGovernance.JSON.createArrayNode();for(String id:new String[]{"P1","P1","P2"}){ObjectNode item=items.addObject();item.put("resolution","RESOLVED");item.set("definition",definition(id));}
  ArrayNode conflicts=PolicyRegistry.conflicts(items);check(conflicts.size()==1&&conflicts.get(0).path("policyVersions").size()==2&&"NONE".equals(conflicts.get(0).path("winner").asText()),"same-type distinct policies remain unresolved without duplicate conflicts");
  ArrayNode inactive=PolicyRegistry.forTag(items,false);check("INACTIVE_TAG".equals(inactive.get(0).path("resolution").asText())&&PolicyRegistry.conflicts(inactive).size()==0,"inactive tags are not effective or conflicting");check("RESOLVED".equals(items.get(0).path("resolution").asText()),"inactive projection does not mutate stored/source evidence");
  ObjectNode approved=BulkGovernance.JSON.createObjectNode();approved.put("previewCreatedAt",100L);approved.put("previewExpiresAt",600100L);approved.set("definition",definition("P1"));
  ObjectNode changed=approved.deepCopy();((ObjectNode)changed.get("definition")).put("owner","Other owner");
  check(!BulkGovernance.sameReviewedPlan(changed,approved,200L),"registry definition edits invalidate preview");
  PolicyRegistryTrigger trigger=new PolicyRegistryTrigger();
  try{trigger.handleBeforeCreate(mock(BeforeCreateOccurrenceContext.class));throw new AssertionError("anonymous create");}catch(OperationException expected){}
  try{trigger.handleBeforeModify(mock(BeforeModifyOccurrenceContext.class));throw new AssertionError("anonymous modify");}catch(OperationException expected){}
  try{trigger.handleBeforeDelete(mock(BeforeDeleteOccurrenceContext.class));throw new AssertionError("anonymous delete");}catch(OperationException expected){}
  TagPolicyBindingTrigger tagTrigger=new TagPolicyBindingTrigger();tagTrigger.handleBeforeCreate(createContext(null));
  try{tagTrigger.handleBeforeCreate(createContext("[]"));throw new AssertionError("anonymous binding write");}catch(OperationException expected){}
  tagTrigger.handleBeforeDelete(deleteContext(null));
  try{tagTrigger.handleBeforeDelete(deleteContext("[{\"id\":\"legacy\"}]"));throw new AssertionError("anonymous bound tag deletion");}catch(OperationException expected){}
  System.out.println("PASS: versioned policy refs, active intervals, unresolved overlaps, stale definitions and native-write fail-closed guards");
 }
 static ObjectNode definition(String id){ObjectNode d=BulkGovernance.JSON.createObjectNode();d.put("id",id);d.put("version","v1");d.put("type","RETENTION");d.put("owner","Fixture owner");d.put("authoritativeReference","fixture:policy");d.put("status","ACTIVE");d.put("effectiveFrom","1970-01-01T00:00:00Z");d.putNull("effectiveTo");return d;}
 @SuppressWarnings("unchecked") static <T>T mock(Class<T> type){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->null);}
 static BeforeCreateOccurrenceContext createContext(String value){
  Object update=Proxy.newProxyInstance(PolicyRegistryTest.class.getClassLoader(),new Class<?>[]{com.orchestranetworks.service.ValueContextForUpdate.class},(p,m,a)->"getValue".equals(m.getName())?value:null);
  return (BeforeCreateOccurrenceContext)Proxy.newProxyInstance(PolicyRegistryTest.class.getClassLoader(),new Class<?>[]{BeforeCreateOccurrenceContext.class},(p,m,a)->"getOccurrenceContextForUpdate".equals(m.getName())?update:null);
 }
 static BeforeDeleteOccurrenceContext deleteContext(String value){
  Object update=Proxy.newProxyInstance(PolicyRegistryTest.class.getClassLoader(),new Class<?>[]{com.orchestranetworks.service.ValueContextForUpdate.class},(p,m,a)->"getValue".equals(m.getName())?value:null);
  return (BeforeDeleteOccurrenceContext)Proxy.newProxyInstance(PolicyRegistryTest.class.getClassLoader(),new Class<?>[]{BeforeDeleteOccurrenceContext.class},(p,m,a)->"getOccurrenceContextForUpdate".equals(m.getName())?update:null);
 }
 static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
}
