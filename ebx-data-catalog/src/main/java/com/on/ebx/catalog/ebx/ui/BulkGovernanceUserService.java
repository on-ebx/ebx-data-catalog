package com.on.ebx.catalog.ebx.ui;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.ebx.BulkGovernance;
import com.onwbp.adaptation.*;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.*;
/** The JSON editor exposes exact IDs and scope; applying a stale or edited preview is refused. */
public final class BulkGovernanceUserService implements UserService<TableViewEntitySelection> {
 private Adaptation dataset;
 private String input="",notice="";
 private JsonNode approved;
 private long previewAt;
 private JsonNode selected;
 private String mode="tag",tags="",direction="DOWNSTREAM",depth="3",annotation="",reason="",previewForm="";
 private boolean advanced;
 private java.util.Locale locale=java.util.Locale.ENGLISH;
 public void setupObjectContext(UserServiceSetupObjectContext<TableViewEntitySelection> c,UserServiceObjectContextBuilder b){
  BulkGovernance.requireAdmin(c.getSession());dataset=c.getEntitySelection().getDataset();locale=c.getSession().getLocale();
  ObjectNode request=new ObjectMapper().createObjectNode();
  String table=c.getEntitySelection().getTable().getTablePath().getLastStep().format();
  request.put("mode","Tag".equals(table)?"bindPolicies":"LineageEdge".equals(table)?"annotate":"tag");request.put("table",table);
  ArrayNode ids=request.putArray("ids");RequestResult rows=c.getEntitySelection().getSelectedRecords().execute();
  try{for(Adaptation r=rows.nextAdaptation();r!=null;r=rows.nextAdaptation()){if(ids.size()>=250)throw new IllegalArgumentException(t("tooMany"));ids.add(r.getOccurrencePrimaryKey().format());}}finally{rows.close();}
  if("Tag".equals(table))request.putArray("policies");
  else if("LineageEdge".equals(table))request.put("annotation","");
  else request.putArray("tags");
  input=request.toString();
  selected=request.deepCopy();mode=request.path("mode").asText();advanced="bindPolicies".equals(mode);
 }
 public void setupDisplay(UserServiceSetupDisplayContext<TableViewEntitySelection> c,UserServiceDisplayConfigurator d){
  BulkGovernance.requireAdmin(c.getSession());locale=c.getSession().getLocale();d.setTitle(t("title"));
  d.setLeftButtons(d.newSubmitButton(t("preview"),new UserServiceEvent(){public UserServiceEventOutcome processEvent(UserServiceEventContext e){preview(e);return null;}}),
   d.newSubmitButton(t("approve"),new UserServiceEvent(){public UserServiceEventOutcome processEvent(UserServiceEventContext e){apply(e);return null;}}));
  d.setRightButtons(d.newCloseButton());
  d.setContent(new UserServicePane(){public void writePane(UserServicePaneContext c,UserServicePaneWriter w){
   w.add(ThemeTokens.style(c)); // audit D-26: the colours of the perspective that displays the screen
   // audit D-23: the bundle's intro texts carry their own <code> markup; everything else is escaped
   w.add("<div style='padding:20px;max-width:1100px'><p>"+t("intro1")+"</p>");
   w.add("<p>"+t("intro2")+"</p>");
   w.add("<p>"+t("intro3")+"</p>");
   w.add("<p>"+t("scope",escape(selected.path("table").asText()),String.valueOf(selected.path("ids").size()))+"</p>");
   w.add("<fieldset><legend>"+escape(t("standard"))+"</legend><label>"+escape(t("action"))+" <select name='bulkMode'>"+option("tag",t("mode.tag"),mode)+option("propagate",t("mode.propagate"),mode)+option("annotate",t("mode.annotate"),mode)+"</select></label><br/>");
   w.add("<label>"+escape(t("tags"))+"<br/><textarea name='bulkTags' rows='3'>"+escape(tags)+"</textarea></label><br/>");
   w.add("<label>"+escape(t("direction"))+" <select name='bulkDirection'>"+option("DOWNSTREAM",t("dir.DOWNSTREAM"),direction)+option("UPSTREAM",t("dir.UPSTREAM"),direction)+option("BOTH",t("dir.BOTH"),direction)+"</select></label> ");
   w.add("<label>"+escape(t("depth"))+" <input type='number' name='bulkDepth' min='1' max='10' value='"+escape(depth)+"'/></label><br/>");
   w.add("<label>"+escape(t("annotation"))+"<br/><textarea name='bulkAnnotation' rows='3' maxlength='4000'>"+escape(annotation)+"</textarea></label><br/>");
   w.add("<label>"+escape(t("reason"))+"<br/><textarea name='bulkReason' rows='2' maxlength='1000'>"+escape(reason)+"</textarea></label></fieldset>");
   w.add("<p><label><input type='checkbox' name='bulkAdvanced' value='true'"+(advanced?" checked":"")+"/> "+escape(t("advanced"))+"</label></p>");
   w.add("<details"+(advanced?" open":"")+"><summary>"+escape(t("advancedSummary"))+"</summary><label for='bulkGovernanceRequest'>"+escape(t("exact"))+"</label><br/><textarea id='bulkGovernanceRequest' name='bulkGovernanceRequest' rows='14' style='width:100%;font-family:monospace'>"+escape(input)+"</textarea></details>");
   w.add("<p role='status'>"+escape(notice)+"</p>");
   w.add("<details><summary>"+escape(t("examples"))+"</summary><pre>"+escape("{\"mode\":\"propagate\",\"table\":\"Column\",\"ids\":[\"123\"],\"tags\":[\"PII\"],\"direction\":\"DOWNSTREAM\",\"depth\":3}\n{\"mode\":\"annotate\",\"table\":\"LineageEdge\",\"ids\":[\"12\"],\"annotation\":\"Reviewed mapping\",\"customAttributes\":{\"review.ticket\":\"GOV-123\"}}\n{\"mode\":\"bindPolicies\",\"table\":\"Tag\",\"ids\":[\"PII\"],\"policies\":[{\"id\":\"POL-001\",\"version\":\"v1\"}]}")+"</pre></details>");
   if(approved!=null)w.add("<h3>"+escape(t("previewHeading"))+"</h3><pre style='white-space:pre-wrap;max-height:650px;overflow:auto'>"+escape(approved.toString())+"</pre>");
   w.add("</div>");
  }});
 }
 private void preview(UserServiceEventContext c){
  approved=null;
  try{JsonNode request=readRequest(c);approved=BulkGovernance.preview(c.getSession(),dataset,request);previewForm=formFingerprint();previewAt=System.currentTimeMillis();notice=t("previewReady",String.valueOf(approved.path("changes").size()));}
  catch(Exception ex){notice=t("previewFailed",ex.getMessage());}
 }
 private void apply(UserServiceEventContext c){
  try{
   BulkGovernance.requireAdmin(c.getSession());
   if(approved==null||System.currentTimeMillis()-previewAt>600000)throw new IllegalArgumentException(t("fresh"));
   JsonNode request=readRequest(c);
   if(!formFingerprint().equals(previewForm)||!request.equals(approved.path("request")))throw new IllegalArgumentException(t("changed"));
   int count=BulkGovernance.apply(c.getSession(),dataset,approved);approved=null;notice=t("applied",String.valueOf(count));
  }catch(Exception ex){approved=null;notice=t("nothing",ex.getMessage());}
 }
 private JsonNode readRequest(UserServiceEventContext c)throws Exception {
  advanced="true".equals(c.getParameter("bulkAdvanced"));input=c.getParameter("bulkGovernanceRequest");
  mode=c.getParameter("bulkMode");tags=c.getParameter("bulkTags");direction=c.getParameter("bulkDirection");
  depth=c.getParameter("bulkDepth");annotation=c.getParameter("bulkAnnotation");reason=c.getParameter("bulkReason");
  return advanced?BulkGovernance.parse(input):BulkGovernanceRequestBuilder.build(selected,mode,tags,direction,depth,annotation,reason,locale);
 }
 private String formFingerprint(){return BulkGovernanceRequestBuilder.fingerprint(String.valueOf(advanced),input,mode,tags,direction,depth,annotation,reason);}
 private static String option(String value,String label,String chosen){return "<option value='"+value+"'"+(value.equals(chosen)?" selected":"")+">"+escape(label)+"</option>";}
 /** A text of the page in the user's locale (raw: the caller escapes it, except the intro texts, which carry their own markup). */
 String t(String key,Object... args){return Messages.get(BulkGovernanceUserService.class,locale,"bulk."+key,args);}
 private static String escape(String s){return s==null?"":s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
 public void validate(UserServiceValidateContext<TableViewEntitySelection> c){}
 public UserServiceEventOutcome processEventOutcome(UserServiceProcessEventOutcomeContext<TableViewEntitySelection> c,UserServiceEventOutcome o){return o;}
}
