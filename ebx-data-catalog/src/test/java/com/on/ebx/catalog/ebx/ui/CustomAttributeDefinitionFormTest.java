package com.on.ebx.catalog.ebx.ui;
import com.orchestranetworks.schema.Path;
import java.util.*;
/** Native registry fields only: never adds an attribute value display surface. */
public final class CustomAttributeDefinitionFormTest {
 public static void main(String[] args) {
  CatalogForm.Layout layout=CatalogForm.layoutFor(Path.parse("/root/CustomAttributeDefinition"));
  Set<Path> actual=new HashSet<Path>();
  for(CatalogForm.Section section:layout.sections)for(Path path:section.paths){
   if(!actual.add(path))throw new AssertionError("Duplicate field "+path);
  }
  Set<Path> expected=new HashSet<Path>();
  for(String field:Arrays.asList("key","description","owner","valueType","entityTypes","allowedValues","sensitivity","active"))expected.add(Path.parse("./"+field));
  if(!actual.equals(expected))throw new AssertionError("Definition form fields "+actual);
  if(!layout.tabs.isEmpty())throw new AssertionError("Registry must not expose attribute values");
  if(!layout.titles[0].equals(Path.parse("./key")))throw new AssertionError("Namespaced key title");
  System.out.println("PASS: custom attribute native definition form fields, key and no value tabs");
 }
}
