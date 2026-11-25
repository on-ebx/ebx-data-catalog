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
   w.add(ThemeTokens.style(c)); // audit D-26: the colours of the perspective that displays the screen
   String table=CatalogHomeUserService.scopedDataUrl(c.getCurrentPerspective(),FormHtml.tableURI(dataset,CatalogPaths.GLOSSARY_TERM));
   w.add("<span id='ftg-endpoint' hidden data-url='"+FormHtml.esc(w.getURLForAjaxRequest(pages))+"'></span>");
   w.add("<link rel='stylesheet' href='"+FormHtml.esc(w.getURLForResource(ResourceType.STYLESHEET,"catalog/glossary.css"))+"?v=2'>");
   java.util.Locale locale=c.getSession().getLocale();
   w.add("<main class='ft-glossary' data-table='"+FormHtml.esc(table)+"'"+BrowserStorage.attribute(c.getSession())+" data-messages='"+FormHtml.esc(Messages.dictionary(GlossaryUserService.class,locale,"glossary.js."))+"'><header><p>"+t(locale,"eyebrow")+"</p><h1>"+t(locale,"title")+"</h1><p>"+t(locale,"subtitle")+"</p><a target='_top' href='"+FormHtml.esc(table)+"'>"+t(locale,"tableView")+"</a></header><div class='ftg-tools'><label>"+t(locale,"search")+"<input id='ftg-search' type='search' maxlength='200' placeholder='"+t(locale,"searchPlaceholder")+"'></label><label>"+t(locale,"status")+"<select id='ftg-status'><option value=''>"+t(locale,"statusAll")+"</option><option value='APPROVED'>"+t(locale,"statusApproved")+"</option><option value='DRAFT'>"+t(locale,"statusDraft")+"</option><option value='DEPRECATED'>"+t(locale,"statusDeprecated")+"</option></select></label></div><div class='ftg-layout'><nav aria-label='"+t(locale,"indexLabel")+"' id='ftg-index'></nav><section aria-label='"+t(locale,"definitionsLabel")+"'><p role='status' id='ftg-message'></p><div id='ftg-terms'></div><button type='button' id='ftg-more'>"+t(locale,"more")+"</button><div id='ftg-sentinel'></div></section></div></main>");
   w.addJS_cr(BrowserStorage.script());
   try(java.io.InputStream in=GlossaryUserService.class.getResourceAsStream("glossary.js")){
    if(in==null)throw new IllegalStateException("Missing glossary script");
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
    while((n=in.read(buffer))!=-1)bytes.write(buffer,0,n);
    w.addJS_cr(new String(bytes.toByteArray(),java.nio.charset.StandardCharsets.UTF_8));
   }catch(java.io.IOException e){throw new IllegalStateException(e);}
  }});
 }
 /** A label of the glossary page, escaped for HTML text and quoted attributes. */
 private static String t(java.util.Locale locale,String key){return FormHtml.esc(Messages.get(GlossaryUserService.class,locale,"glossary."+key));}
 public void validate(UserServiceValidateContext<TableViewEntitySelection> c){}
 public UserServiceEventOutcome processEventOutcome(UserServiceProcessEventOutcomeContext<TableViewEntitySelection> c,UserServiceEventOutcome o){return o;}
}
