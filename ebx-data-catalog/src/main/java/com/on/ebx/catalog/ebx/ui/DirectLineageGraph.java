package com.on.ebx.catalog.ebx.ui;

import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.service.SessionPermissions;
import com.orchestranetworks.ui.form.*;

/** Read-only, permission-aware direct mappings; expressions are displayed, never executed. */
final class DirectLineageGraph {
 static String text(SessionPermissions p,Adaptation r,String field){
  Object v=CatalogHomeData.value(p,r,field);
  return v instanceof String?(String)v:"";
 }
 static String name(SessionPermissions p,Adaptation r){
  String n=text(p,r,"businessName");return n.isEmpty()?text(p,r,"qualifiedName"):n;
 }
 static void write(UIFormPaneWriter w,UIFormContext c,AssetPanes.Lookups lookup,List<Adaptation> incoming,List<Adaptation> outgoing){
  w.add(ThemeTokens.style(c)); // audit D-26: the colours of the perspective that displays the screen
  SessionPermissions p=c.getSession().getPermissions();
  ObjectMapper mapper=new ObjectMapper();ArrayNode rows=mapper.createArrayNode();Set<String> seen=new HashSet<String>();
  List<Adaptation> all=new ArrayList<Adaptation>(incoming);all.addAll(outgoing);boolean truncated=false;
  for(Adaptation edge:all){
   if(!seen.add(edge.getOccurrencePrimaryKey().format()))continue;
   if(rows.size()>=1000){truncated=true;break;}
   String from=text(p,edge,"fromAsset"),to=text(p,edge,"toAsset");
   if(from.isEmpty()||to.isEmpty())continue;
   Adaptation a=lookup.asset(from),b=lookup.asset(to);
   if(!CatalogHomeData.rowReadable(p,a)||!CatalogHomeData.rowReadable(p,b))continue;
   ObjectNode n=rows.addObject();n.put("from",name(p,a));n.put("to",name(p,b));
   n.put("input",text(p,lookup.get(CatalogPaths.COLUMN,text(p,edge,"fromColumn")),"name"));
   n.put("output",text(p,lookup.get(CatalogPaths.COLUMN,text(p,edge,"toColumn")),"name"));
   n.put("expression",text(p,edge,"transformation"));n.put("origin",text(p,edge,"origin"));
   n.put("job",text(p,lookup.get(CatalogPaths.JOB,text(p,edge,"job")),"name"));
   n.put("annotation",text(p,edge,"annotation"));
  }
  w.add("<link rel='stylesheet' href='"+w.getURLForResource(com.orchestranetworks.ui.ResourceType.STYLESHEET,"catalog/direct-lineage.css")+"?v=2'/>");
  java.util.Locale locale=c.getLocale();
  w.add("<section class='dl-map' id='directLineageGraph'><h3>"+t(locale,"title")+"</h3><p>"+t(locale,"intro")+"</p><div class='dl-tools'><label>"+t(locale,"search")+" <input data-search type='search' placeholder='"+t(locale,"searchPlaceholder")+"'/></label><button type='button' data-expand>"+t(locale,"expandAll")+"</button><button type='button' data-collapse>"+t(locale,"collapseAll")+"</button><button type='button' data-toggle>"+t(locale,"toggle")+"</button></div><p data-count aria-live='polite'></p><div data-content></div><div class='dl-tools'><button type='button' data-prev>"+t(locale,"previous")+"</button><button type='button' data-next>"+t(locale,"next")+"</button></div><p data-selection aria-live='polite'>"+t(locale,"selectHint")+"</p>");
  if(truncated)w.add("<p>"+t(locale,"truncated")+"</p>");
  w.add("</section>");
  String json=rows.toString().replace("<","\\u003c").replace(">","\\u003e").replace("&","\\u0026").replace("\u2028","\\u2028").replace("\u2029","\\u2029");
  // audit D-23: the script's texts come from the bundle, in the user's locale
  w.addJS("(function(){var root=document.getElementById('directLineageGraph'),rows="+json+",L="+Messages.dictionary(DirectLineageGraph.class,locale,"directLineage.js.")+";"+script()+"})();");
 }
 /** A label of the mapping view, escaped for HTML text and quoted attributes. */
 private static String t(java.util.Locale locale,String key){return FormHtml.esc(Messages.get(DirectLineageGraph.class,locale,"directLineage."+key));}
 private static String script(){
  return ClasspathText.of(DirectLineageGraph.class,"direct-lineage.js");
 }
}
