package com.on.ebx.catalog.ebx.ui;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.form.*;
/** User-triggered preview. Browser receives only the server-masked response. */
final class DataPreviewPane implements UIFormPane {
 public void writePane(UIFormPaneWriter w,UIFormContext context){
  w.add(ThemeTokens.style(context)); // audit D-26: the colours of the perspective that displays the screen
  Adaptation asset=context.getCurrentRecord();
  // audit D-09: real (masked) values of the source: the right ADMINISTER (CatalogRights); ebx-connectors still checks its own side
  if(!com.on.ebx.catalog.ebx.CatalogRights.has(context.getSession(),com.on.ebx.catalog.ebx.CatalogRights.pane(com.on.ebx.catalog.ebx.CatalogRights.PANE_DATA_PREVIEW))){w.add("<p>"+FormHtml.esc(Messages.get(DataPreviewPane.class,context.getLocale(),"preview.denied"))+"</p>");return;}
  if(asset==null){w.add("<p>"+FormHtml.esc(Messages.get(DataPreviewPane.class,context.getLocale(),"preview.saveFirst"))+"</p>");return;}
  // audit D-07: the asset key (source:qualifiedName) never reaches the page as is: a token for element ids, URL-encoded in the request
  String assetKey=asset.getOccurrencePrimaryKey().format(),id=com.on.ebx.catalog.core.CatalogKeys.domToken(assetKey),query;
  try{query=java.net.URLEncoder.encode(assetKey,"UTF-8");}catch(java.io.UnsupportedEncodingException e){throw new IllegalStateException(e);}
  String element="catalogPreview"+id;
  // 2026-11-26: a table of this EBX instance is read by the catalog itself, with the viewer's own EBX permissions
  final String previewBase=com.on.ebx.catalog.ebx.DQEngine.localTable(asset.getContainer(),asset)!=null
    ?com.on.ebx.catalog.core.ContextPaths.catalog()+"rest/v1/preview?asset="
    :com.on.ebx.catalog.core.ContextPaths.connectors()+"rest/v1/catalog/preview?asset=";
  java.util.Locale locale=context.getLocale();
  w.add("<section style='padding:20px'><h3>"+t(locale,"title")+"</h3><p>"+t(locale,"intro1")+"</p><p>"+t(locale,"intro2")+"</p>"+(context.getSession().isUserInRole(com.orchestranetworks.service.Profile.ADMINISTRATOR)?"":"<p role='status'>"+t(locale,"ebxAdmin")+"</p>"));
  w.add("<fieldset><legend>"+t(locale,"legend")+"</legend><label><input type='radio' name='previewMode"+id+"' value='standard' checked> "+t(locale,"standard")+"</label> <label><input type='radio' name='previewMode"+id+"' value='masked'> "+t(locale,"maskAll")+"</label></fieldset><button type='button' id='"+element+"Load'>"+t(locale,"load")+"</button> <button type='button' id='"+element+"Clear'>"+t(locale,"clear")+"</button><div id='"+element+"' aria-live='polite'></div></section>");
  // audit D-23: the script's texts come from the bundle, in the user's locale
  String messages=Messages.dictionary(DataPreviewPane.class,locale,"preview.js.");
  w.addJS("(function(){var L="+messages+";function tr(k){var s=L[k];return s==null?k:s;}var target=document.getElementById('"+element+"'),button=document.getElementById('"+element+"Load'),clear=document.getElementById('"+element+"Clear');if(!target||!button)return;var generation=0,sample=null,masked=false;document.querySelectorAll('input[name=previewMode"+id+"]').forEach(function(r){r.onchange=function(){masked=r.value==='masked';if(sample)render(sample);};});function render(data){target.textContent='';var note=document.createElement('p');note.textContent=masked?tr('allMasked'):data.masking;target.appendChild(note);var rows=data.rows||[];if(!rows.length){target.appendChild(document.createTextNode(tr('noRows')));return;}var table=document.createElement('table');table.style.cssText='border-collapse:collapse;display:block;overflow:auto;max-width:100%';var names=Object.keys(rows[0]);var head=document.createElement('tr');names.forEach(function(n){var th=document.createElement('th');th.textContent=n;th.style.padding='8px';head.appendChild(th);});table.appendChild(head);rows.forEach(function(row){var tr=document.createElement('tr');names.forEach(function(n){var td=document.createElement('td');td.textContent=masked?'[MASKED]':row[n]===null?'null':String(row[n]===undefined?'':row[n]);td.style.cssText='padding:8px;border:1px solid var(--ebx-table-border,#ddd)';tr.appendChild(td);});table.appendChild(tr);});target.appendChild(table);}clear.onclick=function(){generation++;sample=null;target.textContent='';};button.onclick=function(){var token=++generation;sample=null;button.disabled=true;target.textContent=tr('loading');fetch('"+previewBase+query+"',{method:'POST',credentials:'same-origin',cache:'no-store',headers:{'Accept':'application/json'}}).then(function(r){if(!r.ok)throw new Error(tr(r.status===403?'denied':r.status===401?'expired':'unavailable'));return r.json();}).then(function(data){if(token!==generation)return;sample=data;render(sample);}).catch(function(e){if(token===generation)target.textContent=e.message;}).then(function(){button.disabled=false;});};})();");
 }
 private static String t(java.util.Locale locale,String key){return FormHtml.esc(Messages.get(DataPreviewPane.class,locale,"preview."+key));}
}
