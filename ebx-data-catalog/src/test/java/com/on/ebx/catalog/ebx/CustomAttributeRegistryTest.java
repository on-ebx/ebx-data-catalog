package com.on.ebx.catalog.ebx;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
public final class CustomAttributeRegistryTest {
 public static void main(String[] args)throws Exception{
  ObjectNode d=definition("INTEGER");CustomAttributeRegistry.validate(d,"Asset",BulkGovernance.JSON.readTree("12"));
  reject(d,"Asset",BulkGovernance.JSON.readTree("12.5"));reject(d,"Asset",BulkGovernance.JSON.readTree("\"12\""));reject(d,"Column",BulkGovernance.JSON.readTree("12"));
  d.put("active",false);reject(d,"Asset",BulkGovernance.JSON.readTree("12"));d.put("active",true);
  d.set("allowedValues",BulkGovernance.JSON.readTree("[12,13]"));CustomAttributeRegistry.validate(d,"Asset",BulkGovernance.JSON.readTree("12"));reject(d,"Asset",BulkGovernance.JSON.readTree("14"));
  for(String key:Arrays.asList("unqualified","bad key.x","a..b","a.b()"))check(!CustomAttributeRegistry.key(key),"invalid key");check(CustomAttributeRegistry.key("business.reviewCode"),"namespaced key");
  check(CustomAttributeRegistry.typed("BOOLEAN",BulkGovernance.JSON.readTree("true")),"boolean typed");check(!CustomAttributeRegistry.typed("BOOLEAN",BulkGovernance.JSON.readTree("\"true\"")),"no coercion");
  check(CustomAttributeRegistry.typed("DECIMAL",BulkGovernance.JSON.readTree("12.25")),"decimal typed");check(!CustomAttributeRegistry.typed("INTEGER",BulkGovernance.JSON.readTree("9223372036854775808")),"integer overflow");
  ObjectNode text=definition("STRING");CustomAttributeRegistry.validate(text,"Asset",BulkGovernance.JSON.getNodeFactory().textNode("${literal.notExecuted}"));
  reject(text,"Asset",BulkGovernance.JSON.readTree("{}"));reject(text,"Asset",BulkGovernance.JSON.readTree("null"));
  ObjectNode legacy=CustomAttributeRegistry.object("{\"legacyKey\":\"unchanged\"}");check("unchanged".equals(legacy.path("legacyKey").asText()),"legacy object preserved");
  for(String bad:Arrays.asList("{} {}","{\"x\":1,\"x\":2}","[]"))try{CustomAttributeRegistry.object(bad);throw new AssertionError("ambiguous attributes accepted");}catch(Exception expected){}
  ObjectNode approved=BulkGovernance.JSON.createObjectNode();approved.put("previewCreatedAt",100L);approved.put("previewExpiresAt",600100L);approved.set("attributeDefinitions",d);
  ObjectNode changed=approved.deepCopy();((ObjectNode)changed.path("attributeDefinitions")).put("owner","different");check(!BulkGovernance.sameReviewedPlan(changed,approved,200L),"definition changes stale preview");
  com.on.ebx.catalog.ebx.trigger.CustomAttributeDefinitionTrigger registry=new com.on.ebx.catalog.ebx.trigger.CustomAttributeDefinitionTrigger();
  try{registry.handleBeforeCreate(context(null));throw new AssertionError("anonymous definition create");}catch(com.orchestranetworks.service.OperationException expected){}
  com.on.ebx.catalog.ebx.trigger.CustomAttributeValueTrigger values=new com.on.ebx.catalog.ebx.trigger.CustomAttributeValueTrigger();values.handleBeforeCreate(context(null));
  try{values.handleBeforeCreate(context("{\"business.reviewCode\":\"secret\"}"));throw new AssertionError("anonymous value write");}catch(com.orchestranetworks.service.OperationException expected){check(!expected.getMessage().contains("secret"),"error does not disclose attribute value");}
  System.out.println("PASS: custom attributes typed/no-coercion, applicability/activity, allowed values, namespace/bounds, legacy preservation and stale definitions");
 }
 static ObjectNode definition(String type){ObjectNode d=BulkGovernance.JSON.createObjectNode();d.put("key","business.reviewCode");d.put("valueType",type);d.put("active",true);d.put("owner","Fixture owner");d.put("sensitivity","INTERNAL");d.putArray("entityTypes").add("Asset");d.putArray("allowedValues");return d;}
 static com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext context(String value){
  Object update=java.lang.reflect.Proxy.newProxyInstance(CustomAttributeRegistryTest.class.getClassLoader(),new Class<?>[]{com.orchestranetworks.service.ValueContextForUpdate.class},(p,m,a)->"getValue".equals(m.getName())?value:null);
  return (com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext)java.lang.reflect.Proxy.newProxyInstance(CustomAttributeRegistryTest.class.getClassLoader(),new Class<?>[]{com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext.class},(p,m,a)->"getOccurrenceContextForUpdate".equals(m.getName())?update:null);
 }
 static void reject(JsonNode d,String entity,JsonNode v){try{CustomAttributeRegistry.validate(d,entity,v);throw new AssertionError("invalid accepted");}catch(IllegalArgumentException expected){}}
 static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
}
