package com.on.ebx.catalog.ebx.ui;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
public final class PolicyAssociationsPaneTest {
 public static void main(String[] args){
  ObjectNode root=new ObjectMapper().createObjectNode();check(PolicyAssociationsPane.render(root).contains("No explicit tag"),"empty state");
  ObjectNode item=root.putObject("associationsByTag").putArray("<tag>").addObject();
  item.putObject("binding").put("id","<script>alert(1)</script>").put("version","v1");item.put("resolution","LEGACY_UNRESOLVED");
  root.putArray("conflicts").addObject().put("type","<unsafe>");String html=PolicyAssociationsPane.render(root);
  check(!html.contains("<script>")&&!html.contains("<tag>")&&!html.contains("<unsafe>"),"dynamic content escaped");
  check(html.contains("LEGACY_UNRESOLVED")&&html.contains("no automatic winner"),"resolution/conflict visible");
  System.out.println("PASS: policy associations renderer escaping, empty and unresolved/conflict states");
 }
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
}
