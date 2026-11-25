package com.on.ebx.catalog.ebx.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Date;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;

/** Renderer fixture is synthetic and offline; it does not read any catalog or source data. */
public final class CatalogHomeUiTest {
 public static void main(String[] args)throws Exception {
  com.orchestranetworks.ui.perspective.PerspectiveAction action=proxy(com.orchestranetworks.ui.perspective.PerspectiveAction.class,
   values("getServiceKey",com.orchestranetworks.service.ServiceKey.WORKFLOW,"getParameters",values("workflowView","inbox")));
  com.orchestranetworks.ui.perspective.PerspectiveActionItem item=proxy(com.orchestranetworks.ui.perspective.PerspectiveActionItem.class,
   values("getId",12345,"getAction",action));
  com.orchestranetworks.ui.perspective.PerspectiveSectionItem section=proxy(com.orchestranetworks.ui.perspective.PerspectiveSectionItem.class,
   values("getItems",java.util.Collections.singletonList(item)));
  com.orchestranetworks.ui.perspective.Perspective perspective=proxy(com.orchestranetworks.ui.perspective.Perspective.class,
   values("getName","catalog test","getSectionItems",java.util.Collections.singletonList(section)));
  check(CatalogHomeUserService.inboxUrl(perspective).equals("/ebx-ui/ui/custom/catalog%20test/action/12345"),"inbox must resolve current perspective and configured action, not fixed IDs or translated labels");
  for(String name:new String[]{"catalog test","another-deployment"}){
   com.orchestranetworks.ui.perspective.Perspective scoped=proxy(com.orchestranetworks.ui.perspective.Perspective.class,values("getName",name,"getSectionItems",java.util.Collections.singletonList(section)));
   for(String table:new String[]{"Asset","Source","DataProduct","GlossaryTerm","Alert","TagSuggestion"}){
    String nativeUrl="/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/"+table+"?workspaceDisplay=record%3A.%2Fid%3D87";
    String actual=CatalogHomeUserService.scopedDataUrl(scoped,nativeUrl);
    check(actual.equals("/ebx-ui/ui/custom/"+name.replace(" ","%20")+"/data/BDataCatalog/DataCatalog/root/"+table+"?workspaceDisplay=record%3A.%2Fid%3D87"),"all dashboard tables and record predicates retain current perspective");
    check(CatalogHomeUserService.scopedDataUrl(null,nativeUrl).equals(nativeUrl),"advanced UI fallback when not deployed in a perspective");
   }
  }
  for(String service:new String[]{"SourceExplorer","AssetExplorer","DataMarketplace"}){
   com.orchestranetworks.ui.perspective.PerspectiveAction serviceAction=proxy(com.orchestranetworks.ui.perspective.PerspectiveAction.class,values("getParameters",values("service",service)));
   com.orchestranetworks.ui.perspective.PerspectiveActionItem serviceItem=proxy(com.orchestranetworks.ui.perspective.PerspectiveActionItem.class,values("getId",9876,"getAction",serviceAction));
   com.orchestranetworks.ui.perspective.PerspectiveSectionItem serviceSection=proxy(com.orchestranetworks.ui.perspective.PerspectiveSectionItem.class,values("getItems",java.util.Collections.singletonList(serviceItem)));
   com.orchestranetworks.ui.perspective.Perspective servicePerspective=proxy(com.orchestranetworks.ui.perspective.Perspective.class,values("getName","custom catalog","getSectionItems",java.util.Collections.singletonList(serviceSection)));
   check(CatalogHomeUserService.actionUrl(servicePerspective,service).equals("/ebx-ui/ui/custom/custom%20catalog/action/9876"),"resolve configured service action dynamically");
   check(CatalogHomeUserService.actionUrl(servicePerspective,"MissingService")==null,"missing action must not yield blank /action route");
  }
  CatalogHomeData.Snapshot s=new CatalogHomeData.Snapshot();
  s.metrics.add(new CatalogHomeData.Metric("Asset","Assets",42L,"AVAILABLE","/root/Asset"));
  s.metrics.add(new CatalogHomeData.Metric("DataProduct","Data products",3L,"AVAILABLE","/root/DataProduct"));
  s.metrics.add(new CatalogHomeData.Metric("GlossaryTerm","Glossary terms",null,"UNAVAILABLE","/root/GlossaryTerm"));
  s.metrics.add(new CatalogHomeData.Metric("Source","Sources",5L,"BOUNDED","/root/Source"));
  s.sourceHealth.add(new CatalogHomeData.Metric("OK","Successful latest scans",3L,"AVAILABLE","/root/Source"));
  s.sourceHealth.add(new CatalogHomeData.Metric("PARTIAL","Partial latest scans",1L,"AVAILABLE","/root/Source"));
  s.sourceHealth.add(new CatalogHomeData.Metric("NEVER","Never scanned",1L,"AVAILABLE","/root/Source"));
  s.attention.add(new CatalogHomeData.Metric("Alert","New alerts",0L,"AVAILABLE","/root/Alert"));
  s.attention.add(new CatalogHomeData.Metric("TagSuggestion","Pending tag suggestions",2L,"AVAILABLE","/root/TagSuggestion"));
  s.trustedAssets.add(new CatalogHomeData.Item(null,"Customer accounts","Synthetic fixture · Salesforce",85,null));
  s.trustedAssets.add(new CatalogHomeData.Item(null,"Quarterly revenue","Synthetic fixture · PostgreSQL",92,null));
  s.recentAssets.add(new CatalogHomeData.Item(null,"Product catalogue","Synthetic fixture · First observed in catalog",null,new Date(0)));
  s.recentScans.add(new CatalogHomeData.Item(null,"SharePoint library","Synthetic fixture · Latest scan: Partial",null,new Date(0)));
  CatalogHomeUserService.Links links=new CatalogHomeUserService.Links(){
   public String table(Path p){return "#table-"+p.getLastStep().format();}
   public String record(Adaptation a){return "#record";}
   public String marketplace(){return "#marketplace";}
   public String inbox(){return "#inbox";}
  };
  String html=CatalogHomeUserService.render(s,links);
  check(html.contains("Unavailable"),"unknown count must not become zero");
  check(html.contains("5+"),"bounded count must show lower bound");
  check(html.contains("Task count unavailable here"),"no fabricated task metric");
  check(html.contains("Trust 85/100"),"trust scores labeled, not ratings");
  check(html.contains("not document full-text search"),"search scope honest");
  check(html.contains("href=\"#marketplace\""),"marketplace independent link");
  check(html.contains("aria-live=\"polite\""),"filter result accessibility");
  check(html.contains("ft-home-donut")&&html.contains("pathLength=\"100\""),"scan counts rendered as proportional chart");
  check(html.contains("width:85%"),"trust graph uses actual score");
  check(html.contains("Visible sources"),"chart scope is explicit");
  CatalogHomeData.Snapshot unknown=new CatalogHomeData.Snapshot();
  unknown.sourceHealth.add(new CatalogHomeData.Metric("OK","Successful latest scans",null,"UNAVAILABLE","/root/Source"));
  String unknownHtml=CatalogHomeUserService.render(unknown,links);
  check(!unknownHtml.contains("pathLength=\"100\""),"unknown scan counts must not create chart segments");
  s.recentAssets.add(new CatalogHomeData.Item(null,"<script>alert(1)</script>","\" onmouseover=\"evil & x",null,null));
  String escaped=CatalogHomeUserService.render(s,links);
  check(!escaped.contains("<script>"),"malicious source label must be escaped");
  check(escaped.contains("&lt;script&gt;"),"escaped source label preserved as text");
  check(escaped.contains("&quot; onmouseover=&quot;"),"data attribute input escaped");
  if(args.length==2){
   String css=new String(Files.readAllBytes(Paths.get(args[1])),StandardCharsets.UTF_8);
   String fixture="<!doctype html><html lang='en'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Synthetic Catalog Home fixture</title><style>"+css+"</style><body><p style='padding:12px;background:#fff3cd'>SYNTHETIC OFFLINE FIXTURE — not live EBX data</p>"+html+"<script>"+CatalogHomeUserService.SEARCH_JS+"</script></body></html>";
   Files.write(Paths.get(args[0]),fixture.getBytes(StandardCharsets.UTF_8));
  }
  System.out.println("PASS: Catalog Home renderer escaping, bounded/unavailable metrics, honest tasks/search scope and navigation placeholders");
 }
 private static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
 private static <T>T proxy(Class<T> type,java.util.Map<String,Object> values){return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->values.get(m.getName())));}
 private static java.util.Map<String,Object> values(Object... entries){java.util.Map<String,Object> map=new java.util.HashMap<>();for(int i=0;i<entries.length;i+=2)map.put((String)entries[i],entries[i+1]);return map;}
}
