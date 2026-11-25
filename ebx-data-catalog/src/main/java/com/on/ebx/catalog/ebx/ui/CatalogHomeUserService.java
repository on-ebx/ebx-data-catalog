package com.on.ebx.catalog.ebx.ui;

import java.util.List;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIHttpManagerComponent;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.*;
import com.orchestranetworks.workflow.WorkflowView;
import com.orchestranetworks.ui.perspective.*;

/** Native, read-only dashboard. All displayed data comes from the permission-aware provider. */
public final class CatalogHomeUserService implements UserService<TableViewEntitySelection> {
 private Adaptation dataset;
 public void setupObjectContext(UserServiceSetupObjectContext<TableViewEntitySelection> c,UserServiceObjectContextBuilder b){dataset=c.getEntitySelection().getDataset();}
 public void setupDisplay(UserServiceSetupDisplayContext<TableViewEntitySelection> c,UserServiceDisplayConfigurator d){
  d.setTitle(Messages.get(CatalogHomeUserService.class,c.getSession().getLocale(),"home.label"));
  d.setContent(new UserServicePane(){public void writePane(UserServicePaneContext c,UserServicePaneWriter w){
   w.add(ThemeTokens.style(c)); // audit D-26: the colours of the perspective that displays the screen
   CatalogHomeData.Snapshot snapshot=CatalogHomeData.load(dataset,c.getSession());
   w.add("<link rel=\"stylesheet\" href=\""+escape(w.getURLForResource(ResourceType.STYLESHEET,"catalog/home.css"))+"?v=4\"/>");
   w.add(render(snapshot,new Links(){
    public String table(Path path){return tableUrl(c.getCurrentPerspective(),dataset,path);}
    public String record(Adaptation record){return recordUrl(c.getCurrentPerspective(),record);}
    public String marketplace(){return serviceUrl(c.getCurrentPerspective(),dataset,CatalogPaths.ASSET,MarketplaceServiceDeclaration.SERVICE_NAME);}
    public String inbox(){return inboxUrl(c.getCurrentPerspective());}
    public String favorites(){return serviceUrl(c.getCurrentPerspective(),dataset,CatalogPaths.FAVORITE,FavoritesServiceDeclaration.SERVICE_NAME);}
    public String theme(){return ThemeTokens.queryValue(c.getCurrentPerspective());}
   },c.getSession().getLocale()));
   w.addJS_cr(SEARCH_JS);
  }});
 }
 private static UIHttpManagerComponent component(){return UIHttpManagerComponent.createWithBaseURI(MarketplaceUserService.EBX_UI_BASE_URI);}
 /** Build from this invocation's perspective, never the user's last active perspective. */
 static String scopedDataUrl(Perspective perspective,String nativeUrl){
  if(perspective==null)return nativeUrl;
  String prefix=MarketplaceUserService.EBX_UI_BASE_URI+"ui/advanced/data/";
  if(!nativeUrl.startsWith(prefix))throw new IllegalArgumentException("Expected a catalog data URL");
  return MarketplaceUserService.EBX_UI_BASE_URI+"ui/custom/"+MarketplaceUserService.pathSegment(perspective.getName())+"/data/"+nativeUrl.substring(prefix.length());
 }
 static String actionUrl(Perspective perspective,String service){
  if(perspective==null)return null;
  PerspectiveActionItem item=CatalogExplorerUserService.find(perspective.getSectionItems(),service);
  return item==null?null:MarketplaceUserService.EBX_UI_BASE_URI+"ui/custom/"+MarketplaceUserService.pathSegment(perspective.getName())+"/action/"+item.getId();
 }
 static String serviceUrl(Perspective perspective,Adaptation dataset,Path table,String service){
  String action=actionUrl(perspective,service);
  if(action!=null)return action;
  return MarketplaceUserService.appendQuery(scopedDataUrl(perspective,FormHtml.tableURI(dataset,table)),"service="+MarketplaceUserService.pathSegment(service)+"&serviceMode=TABLE_VIEW");
 }
 static String tableUrl(Perspective perspective,Adaptation dataset,Path table){
  if(CatalogPaths.GLOSSARY_TERM.equals(table))return serviceUrl(perspective,dataset,table,GlossaryServiceDeclaration.SERVICE_NAME);
  if(CatalogPaths.ASSET.equals(table))return serviceUrl(perspective,dataset,table,AssetExplorerServiceDeclaration.SERVICE_NAME);
  if(CatalogPaths.SOURCE.equals(table))return serviceUrl(perspective,dataset,table,SourceExplorerServiceDeclaration.SERVICE_NAME);
  if(CatalogPaths.DATA_PRODUCT.equals(table))return serviceUrl(perspective,dataset,table,ProductExplorerServiceDeclaration.SERVICE_NAME);
  return scopedDataUrl(perspective,FormHtml.tableURI(dataset,table));
 }
 static String recordUrl(Perspective perspective,Adaptation record){
  return scopedDataUrl(perspective,FormHtml.recordURI(record));
 }
 static String inboxUrl(Perspective perspective){
  if(perspective!=null){
   for(PerspectiveSectionItem section:perspective.getSectionItems()){
    PerspectiveActionItem inbox=findInbox(section);
    if(inbox!=null){
     // Menu actions need their configured ID; selecting the generic workflow
     // service loses the perspective. IDs are resolved, never deployment constants.
     try{return MarketplaceUserService.EBX_UI_BASE_URI+"ui/custom/"+java.net.URLEncoder.encode(perspective.getName(),"UTF-8").replace("+","%20")+"/action/"+inbox.getId();}
     catch(java.io.UnsupportedEncodingException impossible){throw new IllegalStateException(impossible);}
    }
   }
  }
  UIHttpManagerComponent link=component();link.selectWorkflowView(WorkflowView.INBOX);
  if(perspective!=null)link.selectPerspective(perspective.getName());
  return link.getURIWithParameters();
 }
 private static PerspectiveActionItem findInbox(PerspectiveItemContainer container){
  for(PerspectiveItemWithIcon item:container.getItems()){
   if(item instanceof PerspectiveActionItem){
    PerspectiveActionItem action=(PerspectiveActionItem)item;
    if(action.getAction()!=null && "inbox".equals(action.getAction().getParameters().get("workflowView"))
       && com.orchestranetworks.service.ServiceKey.WORKFLOW.equals(action.getAction().getServiceKey()))return action;
   }
   if(item instanceof PerspectiveItemContainer){PerspectiveActionItem found=findInbox((PerspectiveItemContainer)item);if(found!=null)return found;}
  }
  return null;
 }
 interface Links {String table(Path path);String record(Adaptation record);String marketplace();String inbox();default String favorites(){return null;}
  /** Audit D-26: the perspective's colours, URL-encoded, for the help page opened in a new tab (empty: its own colours). */
  default String theme(){return "";}}
 static String render(CatalogHomeData.Snapshot s,Links links){return render(s,links,java.util.Locale.ENGLISH);}
 /** Audit D-25: the user guide served by the module (tools/build_help.py), the French summary for a French session. */
 static String helpUrl(java.util.Locale locale){return helpUrl(locale,"");}
 /** Audit D-26: with the perspective's colours ({@link ThemeTokens#queryValue}), which the page applies itself (ebx-theme.js). */
 static String helpUrl(java.util.Locale locale,String themeQuery){return helpUrl(locale,themeQuery,com.on.ebx.catalog.core.CatalogVersion.current().version());}
 /** About page: the module version travels in the link ("version" parameter), the static page shows it in its top bar (ebx-theme.js). */
 static String helpUrl(java.util.Locale locale,String themeQuery,String version){
  boolean french=locale!=null&&"fr".equals(locale.getLanguage());
  String url=com.on.ebx.catalog.core.ContextPaths.catalog()+"www/common/help/"+(french?"guide-utilisateur.html":"user-guide.html");
  StringBuilder query=new StringBuilder();
  if(themeQuery!=null&&!themeQuery.isEmpty())query.append("theme=").append(themeQuery);
  if(version!=null&&version.matches("[A-Za-z0-9._+-]{1,60}")&&!com.on.ebx.catalog.core.CatalogVersion.UNKNOWN.equals(version))query.append(query.length()==0?"":"&").append("version=").append(version);
  return query.length()==0?url:url+"?"+query;
 }
 /** The help link of a page: a new tab, so the screen the user reads stays open. */
 static String helpLink(java.util.Locale locale,String css){return helpLink(locale,css,"");}
 static String helpLink(java.util.Locale locale,String css,String themeQuery){
  return "<a class=\""+escape(css)+"\" href=\""+escape(helpUrl(locale,themeQuery))+"\" target=\"_blank\" rel=\"noopener\">"+escape(Messages.get(CatalogHomeUserService.class,locale,"help.link"))+"</a>";
 }
 /** Audit D-23: every sentence of the page comes from the bundle, in the locale of the session. */
 static String render(CatalogHomeData.Snapshot s,Links links,java.util.Locale locale){
  java.util.function.Function<String,String> t=key->escape(Messages.get(CatalogHomeUserService.class,locale,"home."+key));
  StringBuilder h=new StringBuilder("<main class=\"ft-home\" aria-label=\""+t.apply("aria")+"\"><header class=\"ft-home-hero\"><div><p class=\"ft-home-eyebrow\">"+t.apply("eyebrow")+"</p><h1>"+t.apply("heading")+"</h1><p>"+t.apply("intro")+"</p></div>");
  h.append("<div class=\"ft-home-hero-links\">").append(anchor(links.marketplace(),Messages.get(CatalogHomeUserService.class,locale,"home.browse"),"ft-home-primary")).append(helpLink(locale,"ft-home-help",links.theme())).append("</div></header><section class=\"ft-home-search\" aria-label=\""+t.apply("search.aria")+"\"><label for=\"catalogHomeSearch\">"+t.apply("search.label")+"</label><input id=\"catalogHomeSearch\" type=\"search\" placeholder=\""+t.apply("search.placeholder")+"\" aria-describedby=\"catalogHomeSearchScope\"/><p id=\"catalogHomeSearchScope\">"+t.apply("search.scope")+"</p><p id=\"catalogHomeSearchStatus\" role=\"status\" aria-live=\"polite\" data-pattern=\""+t.apply("search.status")+"\"></p></section>");
  for(String note:s.notes)h.append("<p class=\"ft-home-muted ft-home-note\" role=\"status\">").append(escape(note)).append("</p>");
  h.append("<details class=\"ft-home-scope\"><summary>"+t.apply("scope.summary")+"</summary>").append(escape(s.scope)).append("</details><div class=\"ft-home-overview\"><section class=\"ft-home-counts\" aria-label=\""+t.apply("overview.aria")+"\">");
  for(CatalogHomeData.Metric m:s.metrics)metric(h,m,links,true,locale);
  h.append("</section><section class=\"ft-home-card ft-home-scan\"><h2>").append(icon("Source")).append(t.apply("scan.title")).append("</h2><p class=\"ft-home-muted\">"+t.apply("scan.intro")+"</p>");
  scanChart(h,s.sourceHealth,locale);
  h.append("</section><section class=\"ft-home-card ft-home-tasks\"><h2>").append(icon("Workflow")).append(t.apply("tasks.title")).append("</h2><div class=\"ft-home-task-art\" aria-hidden=\"true\">").append(icon("Workflow")).append("</div><p class=\"ft-home-empty\">"+t.apply("tasks.unavailable")+"</p><p class=\"ft-home-muted\">"+t.apply("tasks.help")+"</p>").append(anchor(links.inbox(),Messages.get(CatalogHomeUserService.class,locale,"home.tasks.open"),"ft-home-primary")).append("</section></div>");
  favoritesCard(h,s.favorites,links,locale);
  h.append("<div class=\"ft-home-grid\">");
  items(h,"trusted",s.trustedAssets,links,true,available(s,"Asset"),locale);
  items(h,"recent",s.recentAssets,links,true,available(s,"Asset"),locale);
  items(h,"scans",s.recentScans,links,false,available(s,"Source"),locale);
  h.append("<section class=\"ft-home-card ft-home-wide\"><h2>").append(icon("Governance")).append(t.apply("attention.title")).append("</h2><p class=\"ft-home-muted\">"+t.apply("attention.help")+"</p><div class=\"ft-home-health\">");
  for(CatalogHomeData.Metric m:s.attention)metric(h,m,links,false,locale);
  return h.append("</div></section></div><footer class=\"ft-home-muted\">"+t.apply("footer")+"</footer></main>").toString();
 }
 private static String text(java.util.Locale locale,String key,Object... args){return Messages.get(CatalogHomeUserService.class,locale,"home."+key,args);}

 /** Quick access: the user's own pinned sources and assets, linking to the full list. */
 private static void favoritesCard(StringBuilder h,List<CatalogHomeData.Item> favorites,Links links,java.util.Locale locale){
  h.append("<section class=\"ft-home-card ft-home-favorites\" aria-label=\"").append(escape(text(locale,"favorites.title"))).append("\"><h2><span class=\"ft-home-star\" aria-hidden=\"true\">&#9733;</span>").append(escape(text(locale,"favorites.title"))).append("</h2><p class=\"ft-home-muted\">").append(escape(text(locale,"favorites.help"))).append("</p><ul class=\"ft-home-items\">");
  for(CatalogHomeData.Item item:favorites)h.append("<li>").append(anchor(links.record(item.record),item.label,"ft-home-item-title")).append("<p>").append(escape(item.detail)).append("</p></li>");
  h.append("</ul>");
  if(favorites.isEmpty())h.append("<p class=\"ft-home-empty\">").append(escape(text(locale,"favorites.empty"))).append("</p>");
  String all=links.favorites();
  if(all!=null)h.append(anchor(all,text(locale,"favorites.all"),"ft-home-primary"));
  h.append("</section>");
 }
 private static void scanChart(StringBuilder h,List<CatalogHomeData.Metric> metrics,java.util.Locale locale){
  long total=0;boolean known=!metrics.isEmpty(),bounded=false;
  for(CatalogHomeData.Metric m:metrics){if(m.count==null)known=false;else total+=m.count;bounded|="BOUNDED".equals(m.state);}
  String[] colors={"var(--ftdc-chart-1,#16a078)","var(--ftdc-chart-2,#e9ad24)","var(--ftdc-chart-3,#df5264)","var(--ftdc-chart-4,#a855cc)","var(--ftdc-chart-5,#94a3b8)","var(--ftdc-chart-6,#526580)"};
  h.append("<div class=\"ft-home-chart-row\"><div class=\"ft-home-donut\"><svg viewBox=\"0 0 120 120\" aria-hidden=\"true\"><circle cx=\"60\" cy=\"60\" r=\"48\" fill=\"none\" style=\"stroke:var(--ftdc-chart-track,#edf0f5)\" stroke-width=\"14\"/>");
  double offset=0;int i=0;
  if(known&&total>0)for(CatalogHomeData.Metric m:metrics){double amount=100.0*m.count/total;
   h.append("<circle cx=\"60\" cy=\"60\" r=\"48\" fill=\"none\" style=\"stroke:").append(colors[i++%colors.length]).append("\" stroke-width=\"14\" pathLength=\"100\" stroke-dasharray=\"").append(amount).append(" ").append(100-amount).append("\" stroke-dashoffset=\"").append(-offset).append("\" transform=\"rotate(-90 60 60)\"/>");offset+=amount;
  }
  h.append("</svg><div class=\"ft-home-donut-label\"><strong>").append(known?String.valueOf(total)+(bounded?"+":""):"—").append("</strong><span>").append(escape(text(locale,known?"chart.visible":"unavailable"))).append("</span></div></div><ul class=\"ft-home-legend\">");i=0;
  for(CatalogHomeData.Metric m:metrics){h.append("<li><span class=\"ft-home-dot\" style=\"background:").append(colors[i++%colors.length]).append("\"></span><span>").append(escape(m.label)).append("</span><strong>").append(m.count==null?"—":m.count).append("</strong></li>");}
  h.append("</ul></div><p class=\"ft-home-muted\">").append(escape(text(locale,"chart.help"))).append("</p>");
 }
 private static void metric(StringBuilder h,CatalogHomeData.Metric m,Links links,boolean card,java.util.Locale locale){
  h.append("<div class=\"").append(card?"ft-home-card ft-home-stat":"ft-home-stat").append("\"><p>");if(card)h.append(icon(m.key));
  String label=escape(m.label);
  h.append(m.table!=null&&m.count!=null?anchor(links.table(m.table),m.label,"ft-home-link"):label).append("</p><strong>").append(m.count==null?escape(text(locale,"unavailable")):escape(String.valueOf(m.count))+("BOUNDED".equals(m.state)?"+":"")).append("</strong><p class=\"ft-home-muted\">").append(escape(m.scope)).append("</p></div>");
 }
 private static boolean available(CatalogHomeData.Snapshot s,String key){for(CatalogHomeData.Metric metric:s.metrics)if(key.equals(metric.key))return metric.count!=null;return false;}
 private static void items(StringBuilder h,String card,List<CatalogHomeData.Item> items,Links links,boolean searchable,boolean available,java.util.Locale locale){
  h.append("<section class=\"ft-home-card\"><h2>").append(icon(searchable?"Asset":"Source")).append(escape(text(locale,card+".title"))).append("</h2><p class=\"ft-home-muted\">").append(escape(text(locale,card+".help"))).append("</p><ul class=\"ft-home-items\">");
  for(CatalogHomeData.Item item:items){
   h.append("<li");if(searchable)h.append(" data-home-search=\"").append(escape(item.label+" "+item.detail)).append("\"");h.append(">");
   h.append(item.record==null?escape(item.label):anchor(links.record(item.record),item.label,"ft-home-item-title"));
   if(item.trust!=null)h.append("<span class=\"ft-home-trust\">").append(escape(text(locale,"trust",String.valueOf(item.trust)))).append("</span><div class=\"ft-home-trust-track\" aria-hidden=\"true\"><span style=\"width:").append(Math.max(0,Math.min(100,item.trust))).append("%\"></span></div>");
   h.append("<p>").append(escape(item.detail)).append("</p>");
   if(item.time!=null)h.append("<time datetime=\"").append(item.time.toInstant()).append("\">").append(escape(item.time.toInstant().toString())).append("</time>");
   h.append("</li>");
  }
  h.append("</ul>");if(items.isEmpty())h.append("<p class=\"ft-home-empty\">").append(escape(text(locale,available?"items.empty":"items.unavailable"))).append("</p>");
  h.append("</section>");
 }
 private static String icon(String kind){
  String category="catalog",path="M3 4h18v16H3z M3 9h18 M9 9v11";
  if("DataProduct".equals(kind)){category="marketplace";path="M12 3l9 5v9l-9 5-9-5V8z M3 8l9 5 9-5 M12 13v9";}
  else if("GlossaryTerm".equals(kind)){category="marketplace";path="M4 3h15v18H4z M8 7h7 M8 11h7 M8 15h4";}
  else if("Source".equals(kind))path="M3 3h18v7H3z M3 14h18v7H3z M7 6h1 M7 17h1";
  else if("Workflow".equals(kind)){category="workflow";path="M8 5h13 M8 12h13 M8 19h13 M2 5l1 1 2-3 M2 12l1 1 2-3 M2 19l1 1 2-3";}
  else if("Governance".equals(kind)){category="governance";path="M12 3l9 17H3z M12 9v5 M12 17h.01";}
  return "<span class=\"ft-home-icon "+category+"\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.7\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\""+path+"\"/></svg></span>";
 }
 static String anchor(String url,String text,String css){return "<a class=\""+escape(css)+"\" href=\""+escape(url)+"\" target=\"_top\">"+escape(text)+"</a>";}
 static String escape(String s){return s==null?"":s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
 static final String SEARCH_JS="(function(){var root=document.querySelector('.ft-home'),input=document.getElementById('catalogHomeSearch'),status=document.getElementById('catalogHomeSearchStatus');if(!root||!input)return;input.addEventListener('input',function(){var q=input.value.toLocaleLowerCase().trim(),shown=0;root.querySelectorAll('[data-home-search]').forEach(function(row){var visible=row.getAttribute('data-home-search').toLocaleLowerCase().indexOf(q)!==-1;row.hidden=!visible;if(visible)shown++;});status.textContent=(status.getAttribute('data-pattern')||'{0}').replace('{0}',shown).replace(/''/g,\"'\");});})();";
 public void validate(UserServiceValidateContext<TableViewEntitySelection> c){}
 public UserServiceEventOutcome processEventOutcome(UserServiceProcessEventOutcomeContext<TableViewEntitySelection> c,UserServiceEventOutcome o){return o;}
}
