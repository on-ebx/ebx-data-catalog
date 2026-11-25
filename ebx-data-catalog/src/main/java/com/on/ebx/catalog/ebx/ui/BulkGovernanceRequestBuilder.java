package com.on.ebx.catalog.ebx.ui;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
/** Pure standard-form request contract; the selected scope is never read from submitted text. */
final class BulkGovernanceRequestBuilder {
 static ObjectNode build(JsonNode selected,String mode,String tags,String direction,String depth,String annotation,String reason) {
  return build(selected,mode,tags,direction,depth,annotation,reason,Locale.ENGLISH);
 }
 /** Audit D-23: a refusal reads in the user's locale. */
 static ObjectNode build(JsonNode selected,String mode,String tags,String direction,String depth,String annotation,String reason,Locale locale) {
  java.util.function.Function<String,IllegalArgumentException> refuse=key->new IllegalArgumentException(Messages.get(BulkGovernanceRequestBuilder.class,locale,"bulk.err."+key));
  ObjectNode out=new ObjectMapper().createObjectNode();
  String table=selected.path("table").asText();
  if(!Arrays.asList("tag","propagate","annotate").contains(mode))throw refuse.apply("mode");
  if(("tag".equals(mode)||"propagate".equals(mode))&&!Arrays.asList("Asset","Column").contains(table))
   throw refuse.apply("tagTable");
  if("annotate".equals(mode)&&!"LineageEdge".equals(table))throw refuse.apply("annotateTable");
  if(!selected.path("ids").isArray()||selected.path("ids").size()==0)throw refuse.apply("noTargets");
  if(reason==null||reason.trim().isEmpty()||reason.length()>1000)throw refuse.apply("reason");
  out.put("mode",mode);out.put("table",table);out.set("ids",selected.path("ids").deepCopy());out.put("reason",reason.trim());
  if("annotate".equals(mode)){
   if(annotation==null||annotation.length()>4000)throw refuse.apply("annotation");
   out.put("annotation",annotation);
  }else{
   Set<String> unique=new LinkedHashSet<String>();
   for(String tag:(tags==null?"":tags).split("[,\\r\\n]"))if(!tag.trim().isEmpty())unique.add(tag.trim());
   if(unique.isEmpty()||unique.size()>250)throw refuse.apply("tags");
   ArrayNode values=out.putArray("tags");for(String tag:unique)values.add(tag);
   if("propagate".equals(mode)){
    if(!Arrays.asList("UPSTREAM","DOWNSTREAM","BOTH").contains(direction))throw refuse.apply("direction");
    int hops;try{hops=Integer.parseInt(depth);}catch(Exception e){throw refuse.apply("depthInteger");}
    if(hops<1||hops>10)throw refuse.apply("depth");
    out.put("direction",direction);out.put("depth",hops);
   }
  }
  return out;
 }
 static String fingerprint(String... fields){ArrayNode a=new ObjectMapper().createArrayNode();for(String field:fields)a.add(field==null?"":field);return a.toString();}
}
