package com.on.ebx.catalog.ebx.ui;
import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.schema.Path;
import java.util.*;
/** An alert is read, never filled in: every panel is read-only text, its two long texts take the whole width. */
public final class AlertFormTest {
 public static void main(String[] args) {
  CatalogForm.Layout layout=CatalogForm.layoutFor(CatalogPaths.ALERT);
  Set<Path> actual=new HashSet<Path>();
  for(CatalogForm.Section section:layout.sections) {
   if(!section.readOnly||!section.asText)throw new AssertionError("Editable alert panel "+section.key);
   for(Path path:section.paths)if(!actual.add(path))throw new AssertionError("Duplicate field "+path);
  }
  if(!layout.readOnlyRecord())throw new AssertionError("The Other panel would be the one editable panel");
  Set<Path> expected=new HashSet<Path>();
  for(String field:Arrays.asList("kind","severity","asset","column","title","message","recipients","status",
    "createdAt","sentAt","acknowledgedBy","acknowledgedAt","workflowInstance","feedback","dqIssue"))expected.add(Path.parse("./"+field));
  if(!actual.equals(expected))throw new AssertionError("Alert form fields "+actual);
  // a title of 255 and a message of 4000 characters need the full width, not half a card
  for(CatalogForm.Section section:layout.sections) {
   boolean text=Arrays.asList(section.paths).contains(CatalogPaths.Alert.TITLE)
     ||Arrays.asList(section.paths).contains(CatalogPaths.Alert.MESSAGE);
   if(text&&!section.wide)throw new AssertionError("Long text in a narrow panel: "+section.key);
   if(!text&&section.wide)throw new AssertionError("Short fields stacked over the full width: "+section.key);
  }
  if(!layout.tabs.isEmpty())throw new AssertionError("An alert has no related records to list");
  // the evidence band shows what the message says: it is written by the overview, not as a tab
  if(!(layout.evidence instanceof AlertEvidencePane))throw new AssertionError("Alert evidence band missing");
  System.out.println("PASS: alert form read-only, every field shown, long texts over the full width");
 }
}
