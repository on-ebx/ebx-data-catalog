package com.on.ebx.catalog.ebx;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;

/** Literal typed metadata only. Existing unregistered keys are never silently migrated. */
public final class CustomAttributeRegistry {
 private CustomAttributeRegistry(){}
 static boolean key(String key){return key!=null&&key.length()<=100&&key.matches("[A-Za-z][A-Za-z0-9_-]*(\\.[A-Za-z][A-Za-z0-9_-]*)+");}
 static boolean typed(String type,JsonNode value){
  if(value==null||value.isNull()||value.isContainerNode()||value.toString().length()>2000)return false;
  if("STRING".equals(type))return value.isTextual();if("BOOLEAN".equals(type))return value.isBoolean();
  if("INTEGER".equals(type))return value.isIntegralNumber()&&value.canConvertToLong();
  return "DECIMAL".equals(type)&&value.isNumber()&&Double.isFinite(value.asDouble());
 }
 static void definition(JsonNode d){
  if(!key(d.path("key").asText())||!Arrays.asList("STRING","BOOLEAN","INTEGER","DECIMAL").contains(d.path("valueType").asText())||d.path("owner").asText().trim().isEmpty()||!d.path("active").isBoolean()||!Arrays.asList("PUBLIC","INTERNAL","CONFIDENTIAL","RESTRICTED").contains(d.path("sensitivity").asText()))throw new IllegalArgumentException("Invalid attribute definition.");
  JsonNode entities=d.path("entityTypes");if(!entities.isArray()||entities.size()==0||entities.size()>3)throw new IllegalArgumentException("Specify applicable entity types.");
  for(JsonNode e:entities)if(!e.isTextual()||!Arrays.asList("Asset","Column","LineageEdge").contains(e.asText()))throw new IllegalArgumentException("Unsupported attribute entity type.");
  JsonNode allowed=d.path("allowedValues");if(!allowed.isArray()||allowed.size()>100)throw new IllegalArgumentException("Allowed values must be an array of at most 100 values.");
  for(JsonNode v:allowed)if(!typed(d.path("valueType").asText(),v))throw new IllegalArgumentException("Allowed values do not match declared type.");
 }
 static void validate(JsonNode d,String entity,JsonNode value){
  definition(d);if(!d.path("active").asBoolean())throw new IllegalArgumentException("Attribute definition is inactive.");
  boolean applicable=false;for(JsonNode e:d.path("entityTypes"))if(entity.equals(e.asText()))applicable=true;
  if(!applicable||!typed(d.path("valueType").asText(),value))throw new IllegalArgumentException("Attribute type or applicability mismatch.");
  JsonNode allowed=d.path("allowedValues");boolean matches=allowed.size()==0;
  for(JsonNode v:allowed)if(v.equals(value)||(v.isNumber()&&value.isNumber()&&v.decimalValue().compareTo(value.decimalValue())==0))matches=true;
  if(!matches)throw new IllegalArgumentException("Attribute value is outside the allowed set.");
 }
 public static ObjectNode definitionValues(com.orchestranetworks.instance.ValueContext context)throws Exception{
  ObjectNode d=BulkGovernance.JSON.createObjectNode();for(String f:Arrays.asList("key","valueType","owner","active","sensitivity","description","entityTypes"))d.set(f,BulkGovernance.JSON.valueToTree(context.getValue(Path.parse("./"+f))));
  Object raw=context.getValue(Path.parse("./allowedValues"));if(raw!=null&&raw.toString().length()>20000)throw new IllegalArgumentException("Allowed values exceed bounds.");d.set("allowedValues",PolicyRegistry.parseBindings(raw==null?null:raw.toString()));definition(d);return d;
 }
 public static ObjectNode validateRequested(Adaptation dataset,String entity,JsonNode requested)throws Exception{
  BulkGovernance.validateAttributes(requested);ObjectNode evidence=BulkGovernance.JSON.createObjectNode();
  Iterator<Map.Entry<String,JsonNode>> it=requested.fields();while(it.hasNext()){
   Map.Entry<String,JsonNode> e=it.next();if(!key(e.getKey()))throw new IllegalArgumentException("Attribute keys must be namespaced.");
   AdaptationTable table=dataset.getTable(CatalogPaths.CUSTOM_ATTRIBUTE_DEFINITION);Adaptation row=table.lookupAdaptationByPrimaryKey(table.computePrimaryKey(new Object[]{e.getKey()}));
   if(row==null)throw new IllegalArgumentException("Attribute definition is missing.");ObjectNode d=definitionValues(row.createValueContext());validate(d,entity,e.getValue());evidence.set(e.getKey(),d);
  }return evidence;
 }
 public static void validateNative(Adaptation dataset,String entity,Object before,Object after)throws Exception{
  JsonNode old=object(before),next=object(after);ObjectNode changes=BulkGovernance.JSON.createObjectNode();
  Iterator<Map.Entry<String,JsonNode>> fields=next.fields();while(fields.hasNext()){Map.Entry<String,JsonNode> e=fields.next();if(!e.getValue().equals(old.get(e.getKey())))changes.set(e.getKey(),e.getValue());}
  validateRequested(dataset,entity,changes);
 }
 static ObjectNode object(Object value)throws Exception{
  if(value==null||value.toString().trim().isEmpty())return BulkGovernance.JSON.createObjectNode();JsonNode n=PolicyRegistry.parseBindings(value.toString());if(!n.isObject()||n.size()>100)throw new IllegalArgumentException("Custom attributes must be a bounded JSON object.");return (ObjectNode)n;
 }
}
