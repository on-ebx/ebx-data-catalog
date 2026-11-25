package com.on.ebx.catalog.ebx.ui;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import com.orchestranetworks.service.AccessPermission;
/** Tests the production permission gate; sealed EBX entities require live integration tests. */
public final class CatalogHomeDataTest {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 public static void main(String[] args) {
  Supplier<AccessPermission> allow=()->AccessPermission.getReadOnly(),deny=()->AccessPermission.getHidden();
  check(!CatalogHomeData.readable(null),"null permission fails closed");
  check(CatalogHomeData.authorized(allow,allow,allow,allow,allow),"all allowed");
  for(int denied=0;denied<5;denied++) {
   @SuppressWarnings("unchecked") Supplier<AccessPermission>[] checks=new Supplier[5];
   AtomicInteger calls=new AtomicInteger();
   for(int i=0;i<5;i++)checks[i]=i==denied?deny:()->{calls.incrementAndGet();return AccessPermission.getReadOnly();};
   check(!CatalogHomeData.authorized(checks),"home/dataset/table/record/field denied stage "+denied);
   check(calls.get()==denied,"no subsequent check after denial");
  }
  check(!CatalogHomeData.authorized(()->{throw new IllegalStateException("fixture");}),"permission exception fails closed");
  CatalogHomeData.Snapshot s=CatalogHomeData.load(null,null);
  check(s.metrics.size()==4,"fixed metric structure");
  for(CatalogHomeData.Metric m:s.metrics)check(m.count==null&&"UNAVAILABLE".equals(m.state),"unavailable is not zero");
  check(s.trustedAssets.isEmpty()&&s.recentAssets.isEmpty(),"no labels without context");
  check(new CatalogHomeData.Metric("x","x",3L,"BOUNDED","/root/Asset").scope.contains("Lower bound"),"bounded scope");
  check(s.scope.contains("counted by the catalog engine")&&s.notes.isEmpty(),"list scope, no note without a catalog");
  CatalogHomeData.Metric counted=new CatalogHomeData.Metric("Asset","Assets",12480L,"COUNTED","/root/Asset");
  check(counted.count==12480L&&counted.scope.contains("counted by the catalog engine")&&counted.scope.contains("not applied"),"a large table is counted, not bounded");
  System.out.println("CatalogHomeDataTest PASS: hierarchy denial, fail-closed and unavailable/bounded contracts; live permission integration pending");
 }
}
