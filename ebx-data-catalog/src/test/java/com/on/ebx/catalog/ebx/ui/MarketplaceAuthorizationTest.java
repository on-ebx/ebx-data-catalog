package com.on.ebx.catalog.ebx.ui;
import java.util.*;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicInteger;
import com.orchestranetworks.service.AccessPermission;
/** Production admission/reference gates; live EBX field/record policy integration remains required. */
public final class MarketplaceAuthorizationTest {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 public static void main(String[] args) {
  Supplier<AccessPermission> allow=()->AccessPermission.getReadOnly();
  check(MarketplaceAuthorization.allows(allow,allow,allow,allow,allow),"home/dataset/table/record/field readable");
  for(int denied=0;denied<5;denied++) {
   @SuppressWarnings("unchecked") Supplier<AccessPermission>[] stages=new Supplier[5];
   AtomicInteger calls=new AtomicInteger();
   for(int i=0;i<5;i++)stages[i]=i==denied?()->AccessPermission.getHidden():()->{calls.incrementAndGet();return AccessPermission.getReadOnly();};
   check(!MarketplaceAuthorization.allows(stages)&&calls.get()==denied,"hierarchy short circuit "+denied);
  }
  check(!MarketplaceAuthorization.allows(()->null),"missing permission denied");
  check(!MarketplaceAuthorization.allows(()->{throw new IllegalStateException("synthetic failure");}),"error fails closed");
  Map<String,Integer> visible=new HashMap<String,Integer>();visible.put("visible",80);
  List<Object> references=MarketplaceAuthorization.visibleReferences(Arrays.asList("visible","hidden-synthetic-marker"),visible);
  check(references.size()==1&&!references.toString().contains("hidden-synthetic-marker"),"hidden related IDs excluded before search/count/chips");
  check(MarketplaceAuthorization.productScore(references,visible,"description","owner")==80,"only visible member trust used");
  check(MarketplaceAuthorization.productScore(Arrays.<Object>asList("hidden-synthetic-marker"),visible,"description","owner")==0,"no fallback lookup of hidden member");
  check(new MarketplaceAuthorization(null,null).rows(com.orchestranetworks.schema.Path.parse("/root/Asset"),"id").isEmpty(),"null context has no data");
  System.out.println("MarketplaceAuthorizationTest PASS: admission, reference filtering, no hidden-member score fallback; live integration pending");
 }
}
