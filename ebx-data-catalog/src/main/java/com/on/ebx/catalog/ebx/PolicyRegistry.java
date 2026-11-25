package com.on.ebx.catalog.ebx;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;

/** Exact version associations only. No policy execution or implied precedence. */
public final class PolicyRegistry {
 private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
 private PolicyRegistry(){}
 static JsonNode parseBindings(String text)throws Exception{
  if(text==null||text.trim().isEmpty())return JSON.createArrayNode();if(text.length()>100000)throw new IllegalArgumentException();
  try(com.fasterxml.jackson.core.JsonParser parser=JSON.getFactory().createParser(text)){JsonNode parsed=JSON.readTree(parser);if(parser.nextToken()!=null)throw new IllegalArgumentException();return parsed;}
 }
 /** Validate only newly introduced bindings; exact unchanged legacy entries remain unresolved. */
 public static void validateBindingChange(Adaptation dataset,String before,String after){
  try{
   JsonNode old=parseBindings(before),next=parseBindings(after);
   ArrayNode additions=newBindings(old,next);validateReferences(additions);resolve(dataset,additions,true);
  }catch(Exception invalid){throw new IllegalArgumentException("New policy bindings must reference existing active and effective policy versions. Unchanged legacy bindings may be preserved or explicitly removed.");}
 }
 static ArrayNode newBindings(JsonNode old,JsonNode next){
  BulkGovernance.validateStoredPolicies(old);BulkGovernance.validateStoredPolicies(next);List<JsonNode> remaining=new ArrayList<JsonNode>();for(JsonNode ref:old)remaining.add(ref);
  ArrayNode additions=BulkGovernance.JSON.createArrayNode();for(JsonNode ref:next)if(!remaining.remove(ref))additions.add(ref.deepCopy());return additions;
 }
 /** Inspection for the catalog right STEWARD (audit D-09); no policy enforcement, reconciliation or source calls. */
 public static ObjectNode effectiveForRecord(com.orchestranetworks.service.Session session,Adaptation dataset,Adaptation record){
  BulkGovernance.require(session,CatalogRights.pane(CatalogRights.PANE_POLICIES),"Policy inspection");
  try{
   String table=record.getContainerTable().getTablePath().getLastStep().format();
   if(!Arrays.asList("Tag","Asset","Column").contains(table))throw new IllegalArgumentException();
   // second pass of 2026-10-14: inside the form, the tags field hidden on the record gives no tag, and a tag the reader may not read is skipped
   FieldAccess access=FieldAccess.current();
   List<String> tags="Tag".equals(table)?Collections.singletonList(record.getOccurrencePrimaryKey().format())
    :access!=null&&access.hidden(record,com.orchestranetworks.schema.Path.parse("./tags"))?Collections.<String>emptyList():BulkGovernance.tags(record);
   if(tags.size()>250)throw new IllegalArgumentException();
   ObjectNode result=BulkGovernance.JSON.createObjectNode();result.put("scope","CATALOG_ONLY");ObjectNode byTag=result.putObject("associationsByTag");ArrayNode all=BulkGovernance.JSON.createArrayNode();
   for(String tag:tags){Adaptation tagRow=BulkGovernance.row(dataset,"Tag",tag);if(tagRow==null||access!=null&&!access.readable(tagRow))continue;ArrayNode resolved=forTag(resolve(dataset,BulkGovernance.policies(tagRow),false),Boolean.TRUE.equals(tagRow.get(CatalogPaths.Tag.ACTIVE)));byTag.set(tag,resolved);all.addAll(resolved);}
   result.set("conflicts",conflicts(all));result.put("note","Unresolved references and overlapping policies have no automatic winner. These associations do not enforce source policies.");
   if(result.toString().length()>1000000)throw new IllegalArgumentException();return result;
  }catch(Exception unavailable){throw new IllegalArgumentException("Policy associations unavailable or exceed bounded inspection limits.");}
 }
 static void validateReferences(JsonNode refs){
  if(!refs.isArray()||refs.size()>50)throw new IllegalArgumentException("Provide at most 50 exact policy references.");
  Set<String> seen=new HashSet<String>();
  for(JsonNode ref:refs){if(!reference(ref)||!seen.add(key(ref)))throw new IllegalArgumentException("Each binding must contain only a unique policy id and version.");}
 }
 static ArrayNode forTag(ArrayNode resolved,boolean active){
  ArrayNode out=resolved.deepCopy();if(!active)for(JsonNode value:out){ObjectNode item=(ObjectNode)value;item.set("policyResolution",item.path("resolution").deepCopy());item.put("resolution","INACTIVE_TAG");}return out;
 }
 static boolean reference(JsonNode ref){return ref.isObject()&&ref.size()==2&&ref.path("id").isTextual()&&ref.path("version").isTextual()&&ref.path("id").asText().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")&&ref.path("version").asText().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");}
 static String key(JsonNode ref){return ref.path("id").asText()+"@"+ref.path("version").asText();}
 static String validity(JsonNode d,long now){
  if(!"ACTIVE".equals(d.path("status").asText()))return "NOT_ACTIVE";
  for(String f:Arrays.asList("type","owner","authoritativeReference"))if(!d.path(f).isTextual()||d.path(f).asText().trim().isEmpty())return "INCOMPLETE_DEFINITION";
  try{long from=java.time.Instant.parse(d.path("effectiveFrom").asText()).toEpochMilli();
   long to=d.path("effectiveTo").isNull()||!d.has("effectiveTo")?Long.MAX_VALUE:java.time.Instant.parse(d.path("effectiveTo").asText()).toEpochMilli();
   if(to<=from)return "INVALID_INTERVAL";if(now<from)return "NOT_YET_EFFECTIVE";if(now>=to)return "EXPIRED";return "RESOLVED";
  }catch(RuntimeException invalid){return "INVALID_INTERVAL";}
 }
 static ArrayNode resolve(Adaptation dataset,JsonNode refs,boolean strict){
  if(!refs.isArray()||refs.size()>50)throw new IllegalArgumentException("Stored bindings exceed supported bounds.");
  ArrayNode out=BulkGovernance.JSON.createArrayNode();
  for(JsonNode ref:refs){ObjectNode item=out.addObject();item.set("binding",ref.deepCopy());
   String state="LEGACY_UNRESOLVED";
   if(reference(ref)){
    AdaptationTable table=dataset.getTable(CatalogPaths.POLICY);
    Request request=table.createRequest();request.setXPathFilter("./id='"+ref.path("id").asText()+"' and ./version='"+ref.path("version").asText()+"'");
    RequestResult records=request.execute();
    try{Adaptation row=records.nextAdaptation();if(row==null)state="MISSING_VERSION";
     else {ObjectNode definition=item.putObject("definition");for(String f:Arrays.asList("id","version","type","owner","status","description","authoritativeReference"))definition.put(f,row.getString(Path.parse("./"+f)));
      for(String f:Arrays.asList("effectiveFrom","effectiveTo")){Date value=(Date)row.get(Path.parse("./"+f));definition.put(f,value==null?null:value.toInstant().toString());}
      state=validity(definition,System.currentTimeMillis());
     }
    }finally{records.close();}
   }
   item.put("resolution",state);if(strict&&!"RESOLVED".equals(state))throw new IllegalArgumentException("Requested policy version is not active and effective: "+state);
  }
  return out;
 }
 static ArrayNode conflicts(JsonNode resolved){
  SortedMap<String,SortedSet<String>> types=new TreeMap<String,SortedSet<String>>();
  for(JsonNode item:resolved)if("RESOLVED".equals(item.path("resolution").asText())){JsonNode d=item.path("definition");types.computeIfAbsent(d.path("type").asText(),k->new TreeSet<String>()).add(key(d));}
  ArrayNode out=BulkGovernance.JSON.createArrayNode();
  for(Map.Entry<String,SortedSet<String>> e:types.entrySet())if(e.getValue().size()>1){ObjectNode conflict=out.addObject();conflict.put("type",e.getKey());conflict.put("status","UNRESOLVED_OVERLAP");conflict.set("policyVersions",BulkGovernance.JSON.valueToTree(e.getValue()));conflict.put("winner","NONE");}
  return out;
 }
}
