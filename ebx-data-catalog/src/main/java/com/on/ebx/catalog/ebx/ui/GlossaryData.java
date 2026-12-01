package com.on.ebx.catalog.ebx.ui;
import java.text.Normalizer;
import java.util.Locale;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.service.*;
/** Bounded, session-scoped dictionary pages; no global cache or privileged reads. */
public final class GlossaryData {
 private static final ObjectMapper JSON=new ObjectMapper();
 public static String normalized(String s){return Normalizer.normalize(s==null?"":s,Normalizer.Form.NFD).replaceAll("\\p{M}+","").toLowerCase(Locale.ROOT).trim();}
 public static String initial(String s){String n=normalized(s);return !n.isEmpty()&&n.charAt(0)>='a'&&n.charAt(0)<='z'?n.substring(0,1).toUpperCase(Locale.ROOT):"#";}
 static String value(SessionPermissions p,Adaptation r,String f){
  try {
   com.orchestranetworks.schema.Path path=com.orchestranetworks.schema.Path.parse("./"+f);
   if(!CatalogHomeData.rowReadable(p,r)||!CatalogHomeData.authorized(()->p.getNodeAccessPermission(r.getSchemaNode().getNode(path),r)))return null;
   Object v=r.get(path);return v==null?"":String.valueOf(v);
  }catch(RuntimeException denied){return null;}
 }
 /** Synonyms of a term, joined by newlines; empty when none or not readable. */
 static String synonyms(SessionPermissions p,Adaptation r){
  try {
   com.orchestranetworks.schema.Path path=CatalogPaths.GlossaryTerm.SYNONYMS;
   if(!CatalogHomeData.rowReadable(p,r)||!CatalogHomeData.authorized(()->p.getNodeAccessPermission(r.getSchemaNode().getNode(path),r)))return "";
   Object v=r.get(path);if(!(v instanceof java.util.List))return v==null?"":String.valueOf(v);
   StringBuilder sb=new StringBuilder();
   for(Object o:(java.util.List<?>)v)if(o!=null){if(sb.length()>0)sb.append('\n');sb.append(o);}
   return sb.toString();
  }catch(RuntimeException denied){return "";}
 }
 public static ObjectNode page(Adaptation data,Session session,String q,String letter,String status,String after){
  if(data==null||session==null)throw new SecurityException();
  SessionPermissions p=session.getPermissions();
  AdaptationTable table=data.getTable(CatalogPaths.GLOSSARY_TERM);
  if(!CatalogHomeData.authorized(()->p.getHomeAccessPermission(data.getHome()),()->p.getAdaptationAccessPermission(data),()->p.getNodeAccessPermission(table.getTableNode(),data)))throw new SecurityException();
  final String search=normalized(q);
  Request request=table.createRequest();request.setSession(session);
  request.setSortCriteria(new RequestSortCriteria().add(CatalogPaths.GlossaryTerm.LABEL,true).add(CatalogPaths.GlossaryTerm.CODE,true));
  request.setSpecificFilter(r->{
   String label=value(p,r,"label"),definition=value(p,r,"definition"),code=value(p,r,"code"),state=value(p,r,"status"),synonyms=synonyms(p,r);
   return label!=null&&code!=null&&!label.trim().isEmpty()&&(letter.isEmpty()||initial(label).equals(letter))
    &&(status.isEmpty()||status.equals(state))&&(search.isEmpty()||normalized(label).contains(search)||(definition!=null&&normalized(definition).contains(search))||normalized(synonyms).contains(search));
  });
  RequestPagination pagination=request.paginate();pagination.setPageSize(60);
  RequestPagination.Page page;
  if(after.isEmpty())page=pagination.getFirstPage();
  else {
   Adaptation anchor=table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(after));
   if(anchor==null||value(p,anchor,"code")==null||value(p,anchor,"label")==null)throw new IllegalArgumentException("Restart glossary browsing.");
   page=pagination.getNextPage(anchor);
  }
  ObjectNode out=JSON.createObjectNode();ArrayNode terms=out.putArray("terms");
  String cursor="";
  for(Adaptation r:page.getRows()){
   String label=value(p,r,"label"),code=value(p,r,"code");if(label==null||code==null)throw new SecurityException();
   ObjectNode term=terms.addObject();term.put("label",label);term.put("key",r.getOccurrencePrimaryKey().format());term.put("predicate",FormHtml.predicate(r));term.put("letter",initial(label));
   term.put("definition",value(p,r,"definition"));
   ArrayNode syn=term.putArray("synonyms");for(String x:synonyms(p,r).split("\n"))if(!x.trim().isEmpty())syn.add(x.trim());term.put("status",value(p,r,"status"));
   // owner — resolved display name via Person table
   String ownerPk=value(p,r,"owner");
   if(ownerPk!=null&&!ownerPk.isEmpty()){
    AdaptationTable personTable=data.getTable(com.orchestranetworks.schema.Path.parse("/root/Person"));
    if(personTable!=null){
     Adaptation person=personTable.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(ownerPk));
     if(person!=null){String dn=value(p,person,"displayName");term.put("owner",dn!=null?dn:ownerPk);}
     else term.put("owner",ownerPk);
    } else term.put("owner",ownerPk);
   } else term.put("owner","");
   /* The standard EBX record form is the edit surface.  Its permission is
      evaluated for the current session, so administrators get a direct edit
      and other users get the same safe entry point where EBX can apply the
      configured edit-item workflow. */
   try {
    com.orchestranetworks.service.AccessPermission formPermission=p.getNodeAccessPermissionForForm(r.getSchemaNode(),r);
    term.put("editMode",formPermission!=null&&formPermission.isReadWrite()?"DIRECT":"WORKFLOW");
   } catch(RuntimeException deniedOrUnavailable) { term.put("editMode","WORKFLOW"); }
   String domain=value(p,r,"domain");
   if(domain!=null&&!domain.isEmpty()){
    Adaptation dr=data.getTable(CatalogPaths.DOMAIN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(domain));
    if(dr!=null)term.put("domain",value(p,dr,"label"));
   }
   cursor=r.getOccurrencePrimaryKey().format();
  }
  out.put("next",page.hasNextPage()?cursor:"");return out;
 }
}
