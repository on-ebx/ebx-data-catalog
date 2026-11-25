package com.on.ebx.catalog.ebx.ui;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import com.on.ebx.catalog.ebx.PolicyRegistry;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.form.*;
/** Read-only pilot view; no source enforcement. */
final class PolicyAssociationsPane implements UIFormPane {
 public void writePane(UIFormPaneWriter w,UIFormContext c){
  w.add(ThemeTokens.style(c)); // audit D-26: the colours of the perspective that displays the screen
  Locale locale=c.getLocale();
  w.add("<section style='padding:20px'><h3>"+text(locale,"title")+"</h3><p>"+text(locale,"noEnforcement")+"</p>");
  // audit D-09: the right STEWARD (CatalogRights), no longer the EBX administrator alone
  if(!com.on.ebx.catalog.ebx.CatalogRights.has(c.getSession(),com.on.ebx.catalog.ebx.CatalogRights.pane(com.on.ebx.catalog.ebx.CatalogRights.PANE_POLICIES))){w.add("<p>"+text(locale,"adminOnly")+"</p></section>");return;}
  Adaptation record=c.getCurrentRecord();
  if(record==null){w.add("<p>"+text(locale,"saveFirst")+"</p></section>");return;}
  try{w.add(render(PolicyRegistry.effectiveForRecord(c.getSession(),record.getContainer(),record),locale));}
  catch(RuntimeException unavailable){w.add("<p role='status'>"+text(locale,"unavailable")+"</p>");}
  w.add("</section>");
 }
 /** The text of a screen label, escaped for HTML. */
 private static String text(Locale locale,String key){return FormHtml.esc(Messages.get(PolicyAssociationsPane.class,locale,"policyAssoc."+key));}
 static String render(JsonNode result){return render(result,Locale.ENGLISH);}
 static String render(JsonNode result,Locale locale){
  StringBuilder h=new StringBuilder("<p>"+text(locale,"derived")+"</p>");
  if(result.path("associationsByTag").size()==0)return h.append("<p>"+text(locale,"none")+"</p>").toString();
  h.append("<table><caption>"+text(locale,"caption")+"</caption><thead><tr><th>"+text(locale,"col.tag")+"</th><th>"+text(locale,"col.policy")+"</th><th>"+text(locale,"col.version")+"</th><th>"+text(locale,"col.type")+"</th><th>"+text(locale,"col.resolution")+"</th><th>"+text(locale,"col.owner")+"</th></tr></thead><tbody>");
  Iterator<Map.Entry<String,JsonNode>> tags=result.path("associationsByTag").fields();
  while(tags.hasNext()){
   Map.Entry<String,JsonNode> tag=tags.next();
   for(JsonNode item:tag.getValue()){
    h.append("<tr>");
    for(String s:new String[]{tag.getKey(),item.path("binding").path("id").asText(),item.path("binding").path("version").asText(),item.path("definition").path("type").asText(),item.path("resolution").asText(),item.path("definition").path("owner").asText()})
     h.append("<td style='padding:8px;border-bottom:1px solid var(--ebx-table-border,#ddd)'>").append(FormHtml.esc(s)).append("</td>");
    h.append("</tr>");
   }
  }
  h.append("</tbody></table>");
  if(result.path("conflicts").size()>0)h.append("<p role='status'>"+text(locale,"conflicts")+"</p><pre>").append(FormHtml.esc(result.path("conflicts").toPrettyString())).append("</pre>");
  return h.toString();
 }
}
