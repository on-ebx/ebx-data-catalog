package com.on.ebx.catalog.ebx;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.*;
/** Retains run-specific topology independently of LineageEdge's latest-run pointer. Metadata only. */
final class RunLineageSnapshots {
 static final ObjectMapper JSON=new ObjectMapper();
 private RunLineageSnapshots(){}
 /** Reject invalid persisted data rather than replacing (and losing) its provenance. */
 static ObjectNode read(String text)throws Exception{
  if(text!=null&&text.length()>1000000)throw new IllegalArgumentException("Stored run snapshot exceeds safety limit.");
  JsonNode parsed=text==null||text.trim().isEmpty()?JSON.createObjectNode():JSON.readTree(text);
  if(parsed==null||!parsed.isObject())throw new IllegalArgumentException("Stored run snapshot must be an object.");
  ObjectNode snapshot=(ObjectNode)parsed;
  if(snapshot.has("version")&&(!snapshot.get("version").isIntegralNumber()||snapshot.get("version").asInt()!=1))
   throw new IllegalArgumentException("Unsupported run snapshot version.");
  for(String section:Arrays.asList("edges","inputs","outputs","edgeHistory")){
   if(snapshot.has(section)&&!snapshot.get(section).isObject())throw new IllegalArgumentException("Invalid run snapshot section: "+section);
   if(!snapshot.has(section))snapshot.putObject(section);
  }
  Iterator<JsonNode> records=snapshot.path("edges").elements();while(records.hasNext())validateRecord(records.next());
  Iterator<JsonNode> histories=snapshot.path("edgeHistory").elements();while(histories.hasNext()){
   JsonNode history=histories.next();if(!history.isArray())throw new IllegalArgumentException("Invalid edge history.");
   for(JsonNode record:history)validateRecord(record);
  }
  return snapshot;
 }
 private static java.time.Instant validateRecord(JsonNode record){
  if(!record.isObject()||!record.path("observedAt").isTextual())throw new IllegalArgumentException("Invalid run edge observation.");
  String at=record.path("observedAt").asText();return at.isEmpty()?null:java.time.Instant.parse(at);
 }
 /** Replay is idempotent; distinct observations are retained, including out-of-order ones. */
 static void mergeEdge(ObjectNode snapshot,String id,ObjectNode record){
  java.time.Instant incoming=validateRecord(record);
  ObjectNode edges=(ObjectNode)snapshot.get("edges"),histories=(ObjectNode)snapshot.get("edgeHistory");
  JsonNode previous=edges.get(id);
  if(record.equals(previous))return;
  ArrayNode history=histories.has(id)?(ArrayNode)histories.get(id):histories.putArray(id);
  for(JsonNode observation:history)if(record.equals(observation))return;
  if(previous==null){edges.set(id,record.deepCopy());return;}
  java.time.Instant prior=validateRecord(previous);
  // An unknown/equal timestamp cannot establish which report is newer. Keep the first
  // current value and retain the alternate in history instead of discarding evidence.
  if(incoming!=null&&(prior==null||incoming.isAfter(prior))){history.add(previous.deepCopy());edges.set(id,record.deepCopy());}
  else history.add(record.deepCopy());
 }
 static String serialize(ObjectNode snapshot){
  String serialized=snapshot.toString();
  if(snapshot.path("edges").size()>2000||serialized.length()>1000000)throw new IllegalArgumentException("Run lineage snapshot exceeds safety limit; event not committed.");
  return serialized;
 }
 /** Construct only from the current event, never from the shared latest edge row. */
 static ObjectNode observation(String id,String fromAsset,String fromColumn,String toAsset,String toColumn,
   String fromName,String fromColumnName,String toName,String toColumnName,String type,String transformation,Date at){
  ObjectNode record=JSON.createObjectNode();
  record.put("edgeId",id);record.put("observedAt",at==null?"":at.toInstant().toString());
  record.put("fromAsset",fromAsset);record.put("fromColumn",fromColumn);record.put("toAsset",toAsset);record.put("toColumn",toColumn);
  record.put("fromName",fromName);record.put("fromColumnName",fromColumnName);record.put("toName",toName);record.put("toColumnName",toColumnName);
  record.put("transformationType",type==null?"UNKNOWN":type);record.put("transformation",transformation);record.put("origin","OPENLINEAGE");
  return record;
 }
 static void capture(ProcedureContext context,Adaptation dataset,Adaptation run,List<ObjectNode> observations,List<Adaptation> inputs,List<Adaptation> outputs)throws Exception{
  Adaptation current=dataset.getTable(CatalogPaths.RUN).lookupAdaptationByPrimaryKey(run.getOccurrencePrimaryKey());
  if(current==null)throw new IllegalArgumentException("Run disappeared while capturing lineage.");
  String text=current.getString(Path.parse("./lineageSnapshot"));
  ObjectNode snapshot=read(text);
  snapshot.put("version",1);snapshot.put("externalRunId",current.getString(CatalogPaths.Run.EXTERNAL_RUN_ID));
  snapshot.put("job",current.getString(CatalogPaths.Run.JOB));snapshot.put("semantics","Union of reported relationships for this run; missing links are unknown.");
  for(ObjectNode observation:observations)mergeEdge(snapshot,observation.path("edgeId").asText(),observation);
  for(String kind:Arrays.asList("inputs","outputs")){
   ObjectNode values=snapshot.has(kind)?(ObjectNode)snapshot.get(kind):snapshot.putObject(kind);
   for(Adaptation asset:"inputs".equals(kind)?inputs:outputs)values.put(asset.getOccurrencePrimaryKey().format(),asset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
  }
  String serialized=serialize(snapshot);
  ValueContextForUpdate update=context.getContext(current.getAdaptationName());update.setValue(serialized,Path.parse("./lineageSnapshot"));context.doModifyContent(current,update);
 }
}
