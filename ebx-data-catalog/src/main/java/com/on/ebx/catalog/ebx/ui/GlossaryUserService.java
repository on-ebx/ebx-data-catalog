package com.on.ebx.catalog.ebx.ui;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.*;
public final class GlossaryUserService implements UserService<TableViewEntitySelection> {
 private Adaptation dataset;
 private String pageParameter(UserServiceAjaxContext c,String name){String v=c.getParameter(name);return v==null?"":v;}
 private final UserServiceAjaxRequest pages=new UserServiceAjaxRequest(){public void processRequest(UserServiceAjaxContext c,UserServiceAjaxResponse r){
  String result;
  try{
   String q=pageParameter(c,"q"),letter=pageParameter(c,"letter"),status=pageParameter(c,"status"),after=pageParameter(c,"after");
   if(q.length()>200||after.length()>1000||!letter.matches("[A-Z#]?")||!status.matches("|APPROVED|DRAFT|DEPRECATED"))throw new IllegalArgumentException();
   result=GlossaryData.page(dataset,c.getSession(),q,letter,status,after).toString();
  }catch(RuntimeException e){com.fasterxml.jackson.databind.node.ObjectNode error=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();error.put("error",Messages.get(GlossaryUserService.class,c.getSession().getLocale(),"glossary.unavailable"));result=error.toString();}
  r.getWriter().add(result);
 }};
 public void setupObjectContext(UserServiceSetupObjectContext<TableViewEntitySelection> c,UserServiceObjectContextBuilder b){dataset=c.getEntitySelection().getDataset();}
 public void setupDisplay(UserServiceSetupDisplayContext<TableViewEntitySelection> c,UserServiceDisplayConfigurator d){
  d.setContent(new UserServicePane(){public void writePane(UserServicePaneContext c,UserServicePaneWriter w){
   w.add(ThemeTokens.style(c));
   java.util.Locale locale=c.getSession().getLocale();
   // The native table view URL — used for the ""+t(locale,"tableView")+"" link in the header
   String table=CatalogHomeUserService.scopedDataUrl(c.getCurrentPerspective(),FormHtml.tableURI(dataset,CatalogPaths.GLOSSARY_TERM));
   // Ajax endpoint for glossary data
   String endpoint=FormHtml.esc(w.getURLForAjaxRequest(pages));
   // CSS
   w.add("<link rel='stylesheet' href='"+FormHtml.esc(w.getURLForResource(ResourceType.STYLESHEET,"catalog/glossary.css"))+"?v=5'>");
   // Main shell
   // double-quoted attributes: FormHtml.esc escapes the double quote, not the apostrophe a text of the bundles may hold
   w.add("<main class='ft-glossary' data-table=\""+FormHtml.esc(table)+"\""+BrowserStorage.attribute(c.getSession())+" data-messages=\""+FormHtml.esc(Messages.dictionary(GlossaryUserService.class,locale,"glossary.js."))+"\">");
   // ── Hero banner — matches Data Product gradient ──────────────────────
   w.add("<header>");
   w.add("  <span class='ftg-eyebrow'>"+t(locale,"eyebrow")+"</span>");
   w.add("  <h1>"+t(locale,"title")+"</h1>");
   w.add("  <p class='ftg-subtitle'>"+t(locale,"subtitle")+"</p>");
   w.add("  <div class='ftg-header-actions'>");
   // Card / "+t(locale,"tableView")+" toggle
   w.add("    <div class='ftg-view-toggle' role='group' aria-label='"+t(locale,"viewMode")+"'>");
   w.add("      <button type='button' id='ftg-view-card' class='is-active' title='"+t(locale,"cardView")+"'>"
       + "<svg viewBox='0 0 16 16' fill='currentColor'><rect x='1' y='1' width='6' height='6' rx='1'/><rect x='9' y='1' width='6' height='6' rx='1'/><rect x='1' y='9' width='6' height='6' rx='1'/><rect x='9' y='9' width='6' height='6' rx='1'/></svg>"
       + " "+t(locale,"card")+"</button>");
   w.add("      <button type='button' id='ftg-view-table' title='"+t(locale,"tableView")+"'>"
       + "<svg viewBox='0 0 16 16' fill='currentColor'><rect x='1' y='1' width='14' height='3' rx='1'/><rect x='1' y='6' width='14' height='3' rx='1'/><rect x='1' y='11' width='14' height='3' rx='1'/></svg>"
       + " "+t(locale,"table")+"</button>");
   w.add("    </div>");
   // Native EBX table link
   w.add("    <a href=\""+FormHtml.esc(table)+"\" target='_top' class='ftg-native-link'>"+t(locale,"tableView")+"</a>");
   w.add("  </div>");
   w.add("</header>");
   // ── Filter toolbar ───────────────────────────────────────────────────
   w.add("<div class='ftg-tools'>");
   w.add("  <label>"+t(locale,"search")+"<input id='ftg-search' type='search' maxlength='200' placeholder='"+t(locale,"searchPlaceholder")+"'></label>");
   w.add("  <label>"+t(locale,"status")+"<select id='ftg-status'><option value=''>"+t(locale,"statusAll")+"</option><option value='APPROVED'>"+t(locale,"statusApproved")+"</option><option value='DRAFT'>"+t(locale,"statusDraft")+"</option><option value='DEPRECATED'>"+t(locale,"statusDeprecated")+"</option></select></label>");
   w.add("</div>");
   // ── Status message ────────────────────────────────────────────────────
   w.add("<p class='ftg-stat-bar' role='status' id='ftg-message'></p>");
   // ── "+t(locale,"cardView")+" (default) ───────────────────────────────────────────────
   w.add("<div class='ftg-layout' id='ftg-card-view'>");
   w.add("  <nav aria-label='"+t(locale,"indexLabel")+"' id='ftg-index'></nav>");
   w.add("  <section aria-label='"+t(locale,"definitionsLabel")+"'>");
   w.add("    <div id='ftg-terms'></div>");
   w.add("    <div id='ftg-sentinel'></div>");
   w.add("  </section>");
   w.add("</div>");
   // ── "+t(locale,"tableView")+" ─────────────────────────────────────────────────────────
   w.add("<div class='ftg-table-view' id='ftg-table-view' hidden>");
   w.add("  <table aria-label='"+t(locale,"termsLabel")+"'>");
   w.add("    <colgroup>");
   w.add("      <col class='col-name'/><col class='col-definition'/><col class='col-owner'/>");
   w.add("      <col class='col-status'/><col class='col-domain'/><col class='col-synonyms'/><col class='col-actions'/>");
   w.add("    </colgroup>");
   w.add("    <thead><tr>");
   w.add("      <th class='col-name'>"+t(locale,"term")+"</th>");
   w.add("      <th class='col-definition'>"+t(locale,"definition")+"</th>");
   w.add("      <th class='col-owner'>"+t(locale,"owner")+"</th>");
   w.add("      <th class='col-status'>"+t(locale,"status")+"</th>");
   w.add("      <th class='col-domain'>"+t(locale,"domain")+"</th>");
   w.add("      <th class='col-synonyms'>"+t(locale,"synonyms")+"</th>");
   // 2026-12-01: the table view had no way to edit a term or to ask for an edit, as a card has
   w.add("      <th class='col-actions'>"+t(locale,"actions")+"</th>");
   w.add("    </tr></thead>");
   w.add("    <tbody id='ftg-tbl-body'></tbody>");
   w.add("  </table>");
   w.add("</div>");
   // ── Hidden endpoint anchor ────────────────────────────────────────────
   w.add("<button type='button' id='ftg-more'>"+t(locale,"more")+"</button>");
   w.add("<span id='ftg-endpoint' hidden data-url=\""+endpoint+"\"></span>");
   w.add("</main>");
   w.addJS_cr(BrowserStorage.script());
   // ── Inline JS ─────────────────────────────────────────────────────────
   try(java.io.InputStream in=GlossaryUserService.class.getResourceAsStream("glossary.js")){
    if(in==null)throw new IllegalStateException("Missing glossary script");
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
    while((n=in.read(buffer))!=-1)bytes.write(buffer,0,n);
    w.addJS_cr(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8));
   }catch(java.io.IOException e){throw new IllegalStateException(e);}
  }});
 }
 /** A label of the glossary page, escaped for HTML text and for an attribute in either kind of quotes (the page writes single-quoted ones). */
 private static String t(java.util.Locale locale,String key){return FormHtml.esc(Messages.get(GlossaryUserService.class,locale,"glossary."+key)).replace("'","&#39;");}
 public void validate(UserServiceValidateContext<TableViewEntitySelection> c){}
 public UserServiceEventOutcome processEventOutcome(UserServiceProcessEventOutcomeContext<TableViewEntitySelection> c,UserServiceEventOutcome o){return o;}
}
