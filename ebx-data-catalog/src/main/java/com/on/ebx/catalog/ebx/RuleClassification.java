package com.on.ebx.catalog.ebx;

import java.util.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.service.*;

/** Bounded metadata-only rules pass. Writes pending suggestions, never privacy clearance. */
public final class RuleClassification {
 private RuleClassification() {}
 static List<Adaptation> rows(Session session, AdaptationTable table, String filter, int limit) {
  Request q=table.createRequest();q.setSession(session);if(filter!=null)q.setXPathFilter(filter);
  RequestResult r=q.execute();List<Adaptation> out=new ArrayList<Adaptation>();
  try {for(Adaptation a;(a=r.nextAdaptation())!=null;) {
   if(out.size()>=limit)throw new IllegalArgumentException("Interactive rules limit exceeded; use a scoped batch.");
   out.add(a);
  }}finally{r.close();}return out;
 }
 /** Exact contextual reference vocabulary; deliberately not a generic 'name' or 'id' guess. */
 static boolean reference(String asset,String field,String type) {
  if(asset==null||field==null)return false;
  if(!Arrays.asList("STRING","INTEGER","DECIMAL").contains(type))return false;
  String leaf=field.replaceAll(".*[/\\.]", "").replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ENGLISH);
  String table=asset.replaceAll(".*[/\\.]", "").toLowerCase(Locale.ENGLISH);
  if(Arrays.asList("countrycode","currencycode","languagecode","isocountrycode","isocurrencycode","unitofmeasurecode").contains(leaf))return true;
  if(field.contains("/")||field.contains("."))return false;
  if(Arrays.asList("country","countries").contains(table))return Arrays.asList("numericcode","alpha2code","alpha3code","name","namefr","nameen","shortname","officialname").contains(leaf);
  if(Arrays.asList("currency","currencies","language","languages","unit","units").contains(table))return Arrays.asList("code","isocode","numericcode","name","label","symbol").contains(leaf);
  return false;
 }
 public static List<String> run(ProcedureContext ctx,Adaptation asset)throws Exception {
  Session session=ctx.getSession();
  if(!TagReviews.canAskModel(asset,session))throw new SecurityException("Reviewer permission required.");
  SemanticClassification.readable(session,asset,CatalogPaths.Asset.QUALIFIED_NAME);
  Adaptation data=asset.getContainer();
  List<Adaptation> columns=rows(session,data.getTable(CatalogPaths.COLUMN),"./asset='"+asset.getOccurrencePrimaryKey().format().replace("'","''")+"'",200);
  List<Adaptation> tags=rows(session,data.getTable(CatalogPaths.TAG),"./active=true",1000);
  for(Adaptation t:tags)SemanticClassification.readable(session,t,CatalogPaths.Tag.CODE,CatalogPaths.Tag.ACTIVE,CatalogPaths.Tag.NAME_HINTS,CatalogPaths.Tag.DATA_TYPES,CatalogPaths.Tag.PEOPLE_ONLY,CatalogPaths.Tag.FAMILY,CatalogPaths.Tag.SENSITIVITY);
  List<NameHints.Rule> rules=Tagging.nameRules(data,tags);
  List<String> names=new ArrayList<String>();
  for(Adaptation c:columns){SemanticClassification.readable(session,c,CatalogPaths.Column.NAME,CatalogPaths.Column.DATA_TYPE,CatalogPaths.Column.TAGS);names.add(c.getString(CatalogPaths.Column.NAME));}
  List<String> outcomes=new ArrayList<String>();
  outcomes.add("Metadata rules: "+columns.size()+" readable columns, "+tags.size()+" active tags, "+rules.size()+" configured name rules. No samples or AI used. Suggestions require review; glossary links are not changed.");
  String table=SemanticClassification.value(asset,CatalogPaths.Asset.QUALIFIED_NAME);
  for(Adaptation c:columns){
   String name=SemanticClassification.value(c,CatalogPaths.Column.NAME),type=SemanticClassification.value(c,CatalogPaths.Column.DATA_TYPE);
   Map<String,Tagging.Candidate> candidates=new LinkedHashMap<String,Tagging.Candidate>();
   for(NameHints.Hit hit:NameHints.match(name,type,NameHints.describesPeople(table,name,names,rules),rules))
    for(Adaptation t:tags)if(hit.tag.equals(t.getString(CatalogPaths.Tag.CODE)))candidates.put(hit.tag,new Tagging.Candidate(t,"NAME",hit.fromGroup?50:60,"Configured name rule: "+hit.words+". Heuristic, requires review; not privacy clearance."));
   if(reference(table,name,type))for(Adaptation t:tags)if("REFERENCE_DATA".equals(t.getString(CatalogPaths.Tag.CODE)))
    candidates.put("REFERENCE_DATA",new Tagging.Candidate(t,"NAME",70,"Built-in reference vocabulary: exact field and table context. Requires review; does not establish PUBLIC sensitivity."));
   int[] count=Tagging.write(ctx,data,c,candidates.values());
   outcomes.add(name+": "+(candidates.isEmpty()?"No matching metadata rule. Configure tag name hints or run sample-based rules.":count[0]+" new pending suggestion(s); "+count[2]+" previously rejected; "+(candidates.size()-count[0]-count[2])+" already tagged or pending."));
  }
  return outcomes;
 }
}
