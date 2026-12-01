package com.on.ebx.catalog.ebx.ui;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.BulkGovernance;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.ui.form.*;
/**
 * Bounded multi-hop exploration of reported relationships; never fabricates missing cross-platform links.
 * Open to every user who reads the asset: the first page below and everything the three views load afterwards
 * come from {@link LineageNeighbors}, which keeps only what the session's permissions let it read.
 */
final class LineageJourneyPane implements UIFormPane {
 public void writePane(UIFormPaneWriter w,UIFormContext context){
  w.add(ThemeTokens.style(context)); // audit D-26: the colours of the perspective that displays the screen
  Adaptation focus=context.getCurrentRecord();if(focus==null)return;
  // audit D-09: the right CONSUME (CatalogRights), the same as the lineage routes the views call next
  if(!com.on.ebx.catalog.ebx.CatalogRights.has(context.getSession(),com.on.ebx.catalog.ebx.CatalogRights.pane(com.on.ebx.catalog.ebx.CatalogRights.PANE_LINEAGE_JOURNEY))){w.add("<p>"+FormHtml.esc(Messages.get(LineageJourneyPane.class,context.getLocale(),"journey.denied"))+"</p>");return;}
  // audit D-07: the asset key (source:qualifiedName) can hold quotes, spaces, dots: it only reaches the page JSON-encoded or
  // URL-encoded, and every element id and JavaScript argument is built from a token of letters and digits instead
  String id=focus.getOccurrencePrimaryKey().format();String key=com.on.ebx.catalog.core.CatalogKeys.domToken(id);
  Adaptation dataset=focus.getContainer();AssetPanes.Lookups lookup=new AssetPanes.Lookups(dataset,context.getSession()); // second pass of 2026-10-14: a node the reader may not read gets no preview
  // First page only: the asset and its nearest neighbors, table-level. The rest is loaded by the view, on demand, from the REST endpoints.
  com.orchestranetworks.service.SessionPermissions permissions=context.getSession().getPermissions();
  ObjectNode up=LineageNeighbors.neighbors(dataset,permissions,id,"up",0,LineageNeighbors.PAGE),down=LineageNeighbors.neighbors(dataset,permissions,id,"down",0,LineageNeighbors.PAGE);
  java.util.Locale locale=context.getLocale();
  if(up==null||down==null){w.add("<p>"+t(locale,"notReadable")+"</p>");return;}
  ObjectMapper json=new ObjectMapper();ObjectNode document=json.createObjectNode();document.put("focus",id);
  ArrayNode assets=document.putArray("nodes"),edges=document.putArray("edges");
  ObjectNode focusNode=((ObjectNode)up.get("node")).deepCopy();focusNode.put("upCount",up.get("total").asInt());focusNode.put("downCount",down.get("total").asInt());
  assets.add(focusNode);
  ObjectNode next=document.putObject("next");next.put("up",up.get("next").asInt());next.put("down",down.get("next").asInt());
  document.put("truncated",up.get("truncated").asBoolean()||down.get("truncated").asBoolean());
  for(ObjectNode page:Arrays.asList(up,down)){
   for(com.fasterxml.jackson.databind.JsonNode n:page.get("nodes"))assets.add(n);
   for(com.fasterxml.jackson.databind.JsonNode e:page.get("edges"))edges.add(e);
  }
  StringBuilder previews=new StringBuilder("var previews={};");
  for(com.fasterxml.jackson.databind.JsonNode n:assets){
   Adaptation a=lookup.asset(n.get("id").asText());if(a==null)continue;
   // A native sub-session preview retains the parent form and its exact graph state on Close. Nodes loaded later open by their address.
   try {
    com.orchestranetworks.ui.UIHttpManagerComponent preview=w.createWebComponentForSubSession();
    preview.selectInstanceOrOccurrence(a);
    String command=w.buildButtonPreview(preview).getJavaScriptCommand();
    if(command!=null&&!command.trim().isEmpty())
     previews.append("previews[").append(json.valueToTree(n.get("id").asText()).toString())
      .append("]=function(){").append(command).append("};");
   } catch (RuntimeException unavailablePreview) {
    // The node still has its permission-checked native record URL as a fallback.
   }
  }
  String dom="lineageJourney"+key;
  String assetName = FormHtml.str(focus, CatalogPaths.Asset.BUSINESS_NAME);
  if (assetName == null || assetName.trim().isEmpty()) assetName = FormHtml.str(focus, CatalogPaths.Asset.QUALIFIED_NAME);
  if (assetName == null || assetName.trim().isEmpty()) assetName = id;
  String assetKind = FormHtml.str(focus, CatalogPaths.Asset.KIND);
  if (assetKind == null || assetKind.trim().isEmpty()) assetKind = "ASSET";
  String encodedName, encodedKind, encodedId;
  try {
   encodedName = java.net.URLEncoder.encode(assetName, "UTF-8");
   encodedKind = java.net.URLEncoder.encode(assetKind, "UTF-8");
   encodedId = java.net.URLEncoder.encode(id, "UTF-8");
  } catch (java.io.UnsupportedEncodingException ex) {
   throw new IllegalStateException(ex);
  }

  w.add("<link rel='stylesheet' href='"+w.getURLForResource(com.orchestranetworks.ui.ResourceType.STYLESHEET,"catalog/journey.css")+"?v=5'/>");
  // audit D-26: the lineage pages in iframes cannot inherit the screen's tokens: they get them as an attribute (ebx-theme.js)
  String theme=FormHtml.esc(ThemeTokens.declarations(ThemeTokens.perspective(context)));
  w.add("<div class='ft-lineage-container' id='lineageContainer_"+key+"'>");
  w.add("<div class='ft-lineage-subtabs-wrap'>");
  w.add("<div class='ft-lineage-subtabs' role='tablist' aria-label='"+t(locale,"subviews")+"'>");
  w.add("<button type='button' class='ft-subtab-btn active' id='subtab_btn_journey_"+key+"' role='tab' aria-selected='true' onclick='window.ftSwitchSubtab(\""+key+"\",\"journey\")'>");
  w.add("<span class='ft-subtab-icon'>⎇</span><span class='ft-subtab-title'>"+t(locale,"tab.journey")+"</span>");
  w.add("</button>");
  w.add("<button type='button' class='ft-subtab-btn' id='subtab_btn_radial_"+key+"' role='tab' aria-selected='false' onclick='window.ftSwitchSubtab(\""+key+"\",\"radial\")'>");
  w.add("<span class='ft-subtab-icon'>◎</span><span class='ft-subtab-title'>"+t(locale,"tab.radial")+"</span>");
  w.add("</button>");
  w.add("<button type='button' class='ft-subtab-btn' id='subtab_btn_attributes_"+key+"' role='tab' aria-selected='false' onclick='window.ftSwitchSubtab(\""+key+"\",\"attributes\")'>");
  w.add("<span class='ft-subtab-icon'>⇄</span><span class='ft-subtab-title'>"+t(locale,"tab.attributes")+"</span><span class='ft-subtab-badge'>"+t(locale,"tab.new")+"</span>");
  w.add("</button>");
  w.add("</div>");
  w.add("<div class='ft-lineage-subtabs-actions'>");
  w.add("<button type='button' class='ft-subtab-expand-btn' id='expand_btn_"+key+"' onclick='window.ftToggleExpandContainer(\""+key+"\")' aria-expanded='false' title='"+t(locale,"expandTitle")+"'>");
  w.add("<span class='ft-subtab-expand-icon'>⛶</span> <span class='ft-subtab-expand-label'>"+t(locale,"js.expandPane")+"</span>");
  w.add("</button>");
  w.add("</div>");
  w.add("</div>");

  w.add("<div id='pane_journey_"+key+"' class='ft-lineage-pane' style='display:block;'>");
  w.add("<section id='"+dom+"' class='ft-journey'><h3>"+t(locale,"title")+"</h3><p>"+t(locale,"intro")+"</p><div class='fj-toolbar'><label>"+t(locale,"direction")+" <select data-direction><option value='both'>"+t(locale,"both")+"</option><option value='up'>"+t(locale,"up")+"</option><option value='down'>"+t(locale,"down")+"</option></select></label><label><input type='checkbox' role='switch' data-columns> "+t(locale,"showFields")+"</label><label><input type='checkbox' role='switch' data-transformations checked> "+t(locale,"showTransformations")+"</label><label><input type='checkbox' role='switch' data-separate> "+t(locale,"showSeparate")+"</label><button type='button' data-expand>"+t(locale,"expandTables")+"</button><button type='button' data-collapse>"+t(locale,"collapseTables")+"</button><button type='button' data-fit>"+t(locale,"fit")+"</button><label>"+t(locale,"zoom")+" <input data-zoom type='range' min='20' max='180' value='100'></label><button type='button' data-clear>"+t(locale,"clear")+"</button><button type='button' data-view>"+t(locale,"view")+"</button></div><p class='fj-legend'>"+t(locale,"legend")+"</p><p class='fj-legend' id='"+dom+"Keys'>"+t(locale,"keyboard")+"</p><div data-canvas class='fj-canvas'></div><div data-table hidden></div><aside data-detail aria-live='polite'>"+t(locale,"detail")+"</aside></section>");
  w.add("</div>");

  w.add("<div id='pane_radial_"+key+"' class='ft-lineage-pane' style='display:none;'>");
  w.add("<div class='ft-radial-wrapper'>");
  w.add("<iframe id='iframe_radial_"+key+"' src='"+com.on.ebx.catalog.core.ContextPaths.catalog()+"www/common/radial-lineage.html?v=9&id="+encodedId+"&name="+encodedName+"&kind="+encodedKind+"' class='ft-radial-iframe' title='"+t(locale,"radialTitle")+"' data-ebx-theme='"+theme+"' data-messages='"+FormHtml.esc(Messages.dictionary(LineageJourneyPane.class,locale,"radial.js."))+"'></iframe>");
  w.add("</div>");
  w.add("</div>");
  // Loaded on first display only: the page fetches its own data from the REST API.
  w.add("<div id='pane_attributes_"+key+"' class='ft-lineage-pane' style='display:none;'>");
  w.add("<div class='ft-radial-wrapper'>");
  w.add("<iframe id='iframe_attributes_"+key+"' data-src='"+com.on.ebx.catalog.core.ContextPaths.catalog()+"www/common/attribute-lineage.html?v=6&id="+encodedId+"' class='ft-radial-iframe' title='"+t(locale,"attributesTitle")+"' data-ebx-theme='"+theme+"' data-messages='"+FormHtml.esc(Messages.dictionary(LineageJourneyPane.class,locale,"attribute.js."))+"'></iframe>");
  w.add("</div>");
  w.add("</div>");
  w.add("</div>");

  String data=document.toString().replace("<","\\u003c").replace(">","\\u003e").replace("&","\\u0026").replace("\u2028","\\u2028").replace("\u2029","\\u2029");
  String switchScript = "window.ftSwitchSubtab=function(key,view){"
    + "['journey','radial','attributes'].forEach(function(v){"
    + "var b=document.getElementById('subtab_btn_'+v+'_'+key),p=document.getElementById('pane_'+v+'_'+key);if(!b||!p)return;"
    + "var on=v===view;b.classList.toggle('active',on);b.setAttribute('aria-selected',on?'true':'false');p.style.display=on?'block':'none';"
    + "if(on){var f=p.querySelector('iframe[data-src]');if(f){f.src=f.getAttribute('data-src');f.removeAttribute('data-src');}}"
    + "});"
    + "if(view==='journey'){var r=document.getElementById('lineageJourney'+key);if(r&&typeof r.ftRedraw==='function')r.ftRedraw();}"
    + "window.dispatchEvent(new Event('resize'));"
    + "};";
  String expandScript = "window.ftToggleExpandContainer=window.ftToggleExpandContainer||function(key){"
    + "var L=window.ftLineageTexts||{};"
    + "var container=document.getElementById('lineageContainer_'+key);"
    + "var btn=document.getElementById('expand_btn_'+key);"
    + "if(!container)return;"
    + "window._ftState=window._ftState||{};"
    + "var state=window._ftState[key]||{};"
    + "if(state.dialog){"
    + " var dialog=state.dialog;state.dialog=null;"
    + " if(state.marker&&state.marker.parentNode){state.marker.parentNode.insertBefore(container,state.marker);state.marker.remove();}"
    + " dialog.close();dialog.remove();container.classList.remove('ft-expanded');"
    + " if(state.frameStyles){state.frameStyles.reverse().forEach(function(s){if(s.style===null)s.el.removeAttribute('style');else s.el.setAttribute('style',s.style);});}"
    + " if(btn){btn.classList.remove('active');btn.setAttribute('aria-expanded','false');var l=btn.querySelector('.ft-subtab-expand-label');if(l)l.textContent=L.expandPane;}"
    + " var jBtn=container.querySelector('[data-expand-pane]');if(jBtn){jBtn.textContent='⛶ '+L.expandPane;jBtn.setAttribute('aria-expanded','false');}"
    + " try{var ifr=document.getElementById('iframe_radial_'+key);if(ifr&&ifr.contentWindow&&ifr.contentWindow.document){var tbBtn=ifr.contentWindow.document.getElementById('tb-expand-btn');if(tbBtn)tbBtn.textContent='⛶ '+L.expandPane;}}catch(e){}"
    + " window.dispatchEvent(new Event('resize'));"
    + "}else{"
    + " var marker=document.createComment('lineage container position');container.parentNode.insertBefore(marker,container);"
    + " var dialog=document.createElement('dialog');dialog.className='ft-lineage-dialog';dialog.setAttribute('aria-label',L.expandedView);"
    + " document.body.appendChild(dialog);dialog.appendChild(container);container.classList.add('ft-expanded');"
    + " var frameStyles=[];"
    + " try{var frame=window.frameElement;if(frame){"
    + "   for(var p=frame.parentElement;p;p=p.parentElement){"
    + "     frameStyles.push({el:p,style:p.getAttribute('style')});"
    + "     p.style.setProperty('transform','none','important');"
    + "     p.style.setProperty('filter','none','important');"
    + "     p.style.setProperty('perspective','none','important');"
    + "     p.style.setProperty('contain','none','important');"
    + "     p.style.setProperty('overflow','visible','important');"
    + "     p.style.setProperty('z-index','2147483646','important');"
    + "   }"
    + "   frameStyles.push({el:frame,style:frame.getAttribute('style')});"
    + "   frame.style.setProperty('position','fixed','important');"
    + "   frame.style.setProperty('inset','0','important');"
    + "   frame.style.setProperty('width','100vw','important');"
    + "   frame.style.setProperty('height','100vh','important');"
    + "   frame.style.setProperty('max-width','none','important');"
    + "   frame.style.setProperty('max-height','none','important');"
    + "   frame.style.setProperty('z-index','2147483647','important');"
    + "   frame.style.setProperty('background','white','important');"
    + " }}catch(e){}"
    + " state.dialog=dialog;state.marker=marker;state.frameStyles=frameStyles;window._ftState[key]=state;"
    + " dialog.addEventListener('cancel',function(e){e.preventDefault();window.ftToggleExpandContainer(key);});"
    + " dialog.showModal();"
    + " if(btn){btn.classList.add('active');btn.setAttribute('aria-expanded','true');var l=btn.querySelector('.ft-subtab-expand-label');if(l)l.textContent=L.restorePane;}"
    + " var jBtn=container.querySelector('[data-expand-pane]');if(jBtn){jBtn.textContent='⛶ '+L.restorePane;jBtn.setAttribute('aria-expanded','true');}"
    + " try{var ifr=document.getElementById('iframe_radial_'+key);if(ifr&&ifr.contentWindow&&ifr.contentWindow.document){var tbBtn=ifr.contentWindow.document.getElementById('tb-expand-btn');if(tbBtn)tbBtn.textContent='⛶ '+L.restorePane;}}catch(e){}"
    + " window.dispatchEvent(new Event('resize'));"
    + "}"
    + "};";
  // audit D-23: the scripts' texts come from the bundle, in the user's locale; the journey script also matches the form's Lineage tab by its label
  String texts=Messages.dictionary(LineageJourneyPane.class,locale,"journey.js.");
  String lineageTab=new ObjectMapper().valueToTree(Messages.get(LineageJourneyPane.class,locale,"assetForm.tab.lineage")).toString();
  w.addJS("window.ftLineageTexts="+texts+";");
  w.addJS(switchScript);
  w.addJS(expandScript);
  String launchScript = "(function(){var attempts=0;function initLineage(){"
    + "var root=document.getElementById('"+dom+"');"
    + "if(!root){if(++attempts<40)setTimeout(initLineage,150);return;}"
    + "if(root.dataset&&root.dataset.ftInit)return;"
    + "if(root.dataset)root.dataset.ftInit='true';"
    + "var data="+data+",L="+texts+";L.lineageTab="+lineageTab.replace("<","\\u003c")+";"
    + previews
    + script()
    + "}initLineage();})();";
  w.addJS(launchScript);
 }
 private static String script(){
  return ClasspathText.of(LineageJourneyPane.class,"journey.js");
 }
 /** A label of the journey pane, escaped for HTML text and quoted attributes. */
 private static String t(java.util.Locale locale,String key){return FormHtml.esc(Messages.get(LineageJourneyPane.class,locale,"journey."+key));}
}
