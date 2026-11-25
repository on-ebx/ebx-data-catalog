package com.on.ebx.catalog.ebx.ui;
import com.on.ebx.catalog.ebx.trigger.ProfileSnapshotTrigger;
import java.util.*;
/** The alert evidence bands: what is highlighted, what is escaped, and what is not drawn at all. */
public final class AlertEvidencePaneTest {
 public static void main(String[] args){
  // the reason stored on a snapshot is what tells the band which metrics moved
  check(AlertEvidencePane.MARKERS[0].equals(ProfileSnapshotTrigger.REASON_NULL_RATE)
    &&AlertEvidencePane.MARKERS[3].equals(ProfileSnapshotTrigger.REASON_MEAN),"reason markers shared with the trigger");
  for(String key:new String[]{"form.ev.drift","form.ev.drift.sample","form.ev.metric.nullRate","form.ev.metric.rows","form.ev.metric.distinct",
    "form.ev.metric.mean","form.ev.type","form.ev.type.before","form.ev.type.after","form.ev.type.pk","form.ev.type.stale","form.ev.family.text",
    "form.ev.family.number","form.ev.impact","form.ev.impact.none","form.ev.impact.more"})
   for(Locale locale:new Locale[]{Locale.ENGLISH,Locale.FRENCH})
    check(!Messages.get(AlertEvidencePane.class,locale,key).equals(key),"label "+key+" in "+locale);

  List<AlertEvidencePane.Point> history=new ArrayList<AlertEvidencePane.Point>();
  for(int day=1;day<=8;day++)history.add(point("2026-09-0"+day,0.02,1200000,14800,12.5,false));
  history.add(point("2026-09-09",0.41,1200000,120,12.5,true));
  String html=AlertEvidencePane.drift(history,8,"null rate 2 % \u2192 41 %; distinct values 14800 \u2192 120","3.4",50000,Locale.ENGLISH);
  // a drift reads like a type change: the same two-card block, one per metric the reason names
  check(count(html,"ftdc-ev-types")==2&&count(html,"ftdc-ev-after")==2,"one before/after pair per named metric");
  check(count(html,"ftdc-ev-pairhead")==2&&html.contains("Null rate")&&html.contains("Distinct values"),"each pair says which metric it is");
  check(html.contains(">2 %</b>")&&html.contains(">41 %</b>")&&html.contains("2026-09-08")&&html.contains("2026-09-09"),"figures and the days they come from");
  check(!html.contains("<svg")&&!html.contains("<rect"),"no chart any more");
  // the metrics the reason does not name stay as one line of context, not as a pair
  check(html.contains("Rows 1.2M")&&html.contains("Mean 12.5")&&html.contains("50.0k"),"context line and sample size");
  check(count(html,"<b>")==count(html,"</b>")&&count(html,"<section")==1,"balanced markup, one band");
  // a drift with nothing to compare against, or no metric named, draws nothing
  check(AlertEvidencePane.drift(history,0,"null rate","1",Double.NaN,Locale.ENGLISH).isEmpty(),"no earlier profile: nothing to compare");
  check(AlertEvidencePane.drift(history,8,"something else","1",Double.NaN,Locale.ENGLISH).isEmpty(),"a reason naming no metric draws nothing");
  check(AlertEvidencePane.drift(history.subList(0,1),0,"null rate","1",Double.NaN,Locale.ENGLISH).isEmpty(),"single profile draws nothing");
  check(AlertEvidencePane.drift(history,99,"null rate","1",Double.NaN,Locale.ENGLISH).isEmpty(),"a focus out of the history draws nothing");
  // a day and a reason are stored strings: they reach the cards
  List<AlertEvidencePane.Point> unsafe=new ArrayList<AlertEvidencePane.Point>();
  unsafe.add(point("<script>",0.1,10,10,1,false));unsafe.add(point("\"><b>",0.9,10,10,1,true));
  String escaped=AlertEvidencePane.drift(unsafe,1,"null rate <img src=x>","<i>",Double.NaN,Locale.FRENCH);
  check(!escaped.contains("<script>")&&!escaped.contains("<img")&&!escaped.contains("\"><b>"),"days and figures escaped");
  // the real case that started this: three daily profiles, and it reads the same as any other
  List<AlertEvidencePane.Point> three=new ArrayList<AlertEvidencePane.Point>();
  three.add(point("2026-09-11",0.0825,400,367,Double.NaN,false));
  three.add(point("2026-09-12",0.3325,400,267,Double.NaN,true));
  three.add(point("2026-09-13",0.0825,400,367,Double.NaN,false));
  String small=AlertEvidencePane.drift(three,1,"null rate 8.25% \u2192 33.25%","0.25",Double.NaN,Locale.ENGLISH);
  check(count(small,"ftdc-ev-types")==1&&small.contains(">8.3 %</b>")&&small.contains(">33.3 %</b>"),"three profiles: one pair, no chart to shrink");
  check(small.contains("Distinct values 367")&&!small.contains("Mean"),"a metric with no value is left out of the context line");
  // an alert whose figures no profile carries (a seeded or imported one): read its own text
  java.util.List<String[]> read=AlertEvidencePane.pairsFromText("Drift on PRODUCT.INVENTORY.ON_HAND: max 899 \u2192 12 480, mean 448 \u2192 2 105 (profile of 2026-09-06).");
  check(read.size()==2,"two pairs read from the title");
  check(read.get(0)[0].equals("max")&&read.get(0)[1].equals("899")&&read.get(0)[2].equals("12 480"),"label, before and after split on the arrow");
  check(read.get(1)[0].equals("mean")&&read.get(1)[2].equals("2 105"),"a thousands space does not end the value");
  // a decimal comma must not be taken for a separator
  java.util.List<String[]> decimals=AlertEvidencePane.pairsFromText("D\u00e9rive : moyenne 2,5 \u2192 3,5");
  check(decimals.size()==1&&decimals.get(0)[1].equals("2,5")&&decimals.get(0)[2].equals("3,5"),"a single arrow keeps its commas");
  check(AlertEvidencePane.pairsFromText("nothing to read here").isEmpty()&&AlertEvidencePane.pairsFromText(null).isEmpty(),"no arrow, no pair");
  String seeded=AlertEvidencePane.driftFromText("Drift on X: max 899 \u2192 12 480, mean 448 \u2192 2 105 (profile of 2026-09-06).","",Locale.FRENCH);
  check(count(seeded,"ftdc-ev-types")==2&&seeded.contains("12 480")&&seeded.contains("2 105"),"the seeded alert gets its two pairs");
  check(seeded.contains("ftdc-ev-sub")&&!seeded.contains("<small>"),"it says where the figures come from, and shows no profile day");
  String fromMessage=AlertEvidencePane.driftFromText("Drift on X","Data drift on X: null rate 2 % \u2192 41 %.",Locale.ENGLISH);
  check(count(fromMessage,"ftdc-ev-types")==1,"the message is read when the title holds no arrow");
  check(AlertEvidencePane.driftFromText("<script>a \u2192 b","",Locale.ENGLISH).indexOf("<script>")<0,"text pairs escaped");
  String type=AlertEvidencePane.typeChange("STRING","DECIMAL","NUMBER(10,2)","17 Sep 2026",true,"Amount",false,Locale.ENGLISH);
  check(type.contains("ftdc-ev-badchip")&&type.contains("text")&&type.contains("number"),"a change of family is flagged");
  check(type.contains("NUMBER(10,2)")&&type.contains("primary key")&&type.contains("Amount"),"native type and context shown");
  check(!type.contains("form.ev."),"no unresolved label");
  String same=AlertEvidencePane.typeChange("INTEGER","DECIMAL","","",false,"",false,Locale.ENGLISH);
  check(!same.contains("ftdc-ev-badchip")&&same.contains("same type family"),"inside one family, no red chip");
  String stale=AlertEvidencePane.typeChange("<script>x","<img src=y>","","1 Jan",false,"",true,Locale.ENGLISH);
  check(!stale.contains("<script>")&&!stale.contains("<img")&&stale.contains("ftdc-ev-legend")&&!stale.contains("1 Jan"),"stale: types escaped, no current context");
  check(AlertEvidencePane.family("VARCHAR(20)").equals("text")&&AlertEvidencePane.family("timestamp_tz").equals("time")
    &&AlertEvidencePane.family(null).equals("other"),"type families");

  List<AlertEvidencePane.Node> nodes=new ArrayList<AlertEvidencePane.Node>();
  check(AlertEvidencePane.impact("c",nodes,false,Locale.ENGLISH).contains("no downstream dependency"),"empty impact states it");
  nodes.add(new AlertEvidencePane.Node("<script>a",1,"/x?a=1&b=2"));nodes.add(new AlertEvidencePane.Node("DWH.DIM",2,"/y"));
  String impact=AlertEvidencePane.impact("<self>",nodes,true,Locale.ENGLISH);
  check(!impact.contains("<script>")&&!impact.contains("<self>")&&impact.contains("&amp;b=2"),"labels and URLs escaped");
  check(count(impact,"ftdc-ev-step")==2&&impact.contains("ftdc-ev-more")&&impact.contains("n2"),"an arrow after the start and one per new depth, cut list said");
  // the dispatch track: read from the alert row alone, so an access alert has something to show too
  for(String key:new String[]{"form.ev.dispatch","form.ev.dispatch.created","form.ev.dispatch.dispatched","form.ev.dispatch.sent",
    "form.ev.dispatch.acknowledged","form.ev.dispatch.failed","form.ev.dispatch.waiting","form.ev.dispatch.workflow"})
   for(Locale locale:new Locale[]{Locale.ENGLISH,Locale.FRENCH})
    check(!Messages.get(AlertEvidencePane.class,locale,key).equals(key),"label "+key+" in "+locale);
  String fresh=AlertEvidencePane.dispatch("NEW","17 Sep 2026 03:12","","","",false,Locale.ENGLISH);
  check(count(fresh,"ftdc-ev-done")==1&&count(fresh,"ftdc-ev-now")==1&&count(fresh,"ftdc-ev-todo")==2,"a new alert waits at the dispatch step");
  check(count(fresh,"class=\"ftdc-ev-rail")==3&&count(fresh,"ftdc-ev-rail-on")==1,"rails only up to where it got");
  String failed=AlertEvidencePane.dispatch("FAILED","d1","","","",true,Locale.ENGLISH);
  check(failed.contains("ftdc-ev-fail")&&failed.contains("Sending failed")&&!failed.contains("ftdc-ev-now"),"a failed send is the step in error");
  check(failed.contains("workflow launched"),"the launched workflow marks the dispatch step");
  String acked=AlertEvidencePane.dispatch("ACKNOWLEDGED","d1","d2","d3","<b>phil",true,Locale.FRENCH);
  check(count(acked,"ftdc-ev-done")==4&&!acked.contains("<b>phil")&&acked.contains("d3"),"acknowledged: four steps done, name escaped");
  String unknown=AlertEvidencePane.dispatch("WHATEVER","d1","","","",false,Locale.ENGLISH);
  check(count(unknown,"ftdc-ev-done")==1&&count(unknown,"ftdc-ev-todo")==3&&!unknown.contains("ftdc-ev-rail-on"),"an unknown status claims no progress");
  System.out.println("PASS: alert evidence bands (drift and type change as before/after pairs, downstream impact, dispatch track)");
 }
 static AlertEvidencePane.Point point(String day,double nullRate,double rows,double distinct,double mean,boolean drift){
  return new AlertEvidencePane.Point(day,new double[]{nullRate,rows,distinct,mean},drift);
 }
 static int count(String haystack,String needle){
  int n=0;for(int i=haystack.indexOf(needle);i>=0;i=haystack.indexOf(needle,i+needle.length()))n++;return n;
 }
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
}
