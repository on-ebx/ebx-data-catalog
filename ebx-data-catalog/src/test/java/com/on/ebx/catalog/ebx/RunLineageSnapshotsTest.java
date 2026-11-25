package com.on.ebx.catalog.ebx;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.LinkedHashSet;

/** Offline regression tests: no repository mutations or external calls. */
public final class RunLineageSnapshotsTest {
 public static void main(String[] args)throws Exception{
  ObjectNode snapshot=RunLineageSnapshots.read(null);
  ObjectNode first=record("2026-09-16T10:00:00Z","trim");
  RunLineageSnapshots.mergeEdge(snapshot,"1",first);
  String original=RunLineageSnapshots.serialize(snapshot);
  RunLineageSnapshots.mergeEdge(snapshot,"1",first);
  check(original.equals(RunLineageSnapshots.serialize(snapshot)),"exact replay must be idempotent");
  ObjectNode later=record("2026-09-16T11:00:00Z","upper");
  RunLineageSnapshots.mergeEdge(snapshot,"1",later);
  check(snapshot.path("edges").path("1").equals(later),"latest observation becomes current");
  check(snapshot.path("edgeHistory").path("1").get(0).equals(first),"previous provenance retained");
  String updated=RunLineageSnapshots.serialize(snapshot);
  RunLineageSnapshots.mergeEdge(snapshot,"1",first);
  check(updated.equals(RunLineageSnapshots.serialize(snapshot)),"old replay does not duplicate history");
  ObjectNode late=record("2026-09-16T09:00:00Z","lower");
  RunLineageSnapshots.mergeEdge(snapshot,"1",late);
  check(snapshot.path("edges").path("1").equals(later),"late arrival does not regress current");
  check(snapshot.path("edgeHistory").path("1").size()==2,"late provenance retained");
  RunLineageSnapshots.mergeEdge(snapshot,"1",record("2026-09-16T11:00:00Z","conflict"));
  check(snapshot.path("edges").path("1").equals(later),"equal timestamp does not silently overwrite");
  check(snapshot.path("edgeHistory").path("1").size()==3,"equal timestamp alternate retained");
  check(RunLineageSnapshots.read(RunLineageSnapshots.serialize(snapshot)).equals(snapshot),"history roundtrip");
  ObjectNode separateRun=RunLineageSnapshots.read(null);
  RunLineageSnapshots.mergeEdge(separateRun,"1",record("2026-09-17T00:00:00Z","other run"));
  check(snapshot.path("edges").path("1").equals(later),"separate run cannot overwrite prior run history");
  java.util.Date eventAt=java.util.Date.from(java.time.Instant.parse("2026-09-17T00:00:00Z"));
  ObjectNode missing=RunLineageSnapshots.observation("1","a","ac","b","bc","A","colA","B","colB","UNKNOWN",null,eventAt);
  ObjectNode runWithoutTransform=RunLineageSnapshots.read(null);
  RunLineageSnapshots.mergeEdge(runWithoutTransform,"1",missing);
  check(runWithoutTransform.path("edges").path("1").path("transformation").isNull(),"missing event transform stays unknown, not inherited from other run");
  check("UNKNOWN".equals(missing.path("transformationType").asText()),"missing type stays unknown");
  check(!missing.has("annotation"),"curated shared-edge annotation is not falsely reported as event evidence");
  RunLineageSnapshots.mergeEdge(separateRun,"1",missing);
  check(separateRun.path("edgeHistory").path("1").size()==1,"equal-time event-specific missing facet retained independently");
  check(!OpenLineageImporter.newerObservation(eventAt,new java.util.Date(eventAt.getTime()-1)),"late event cannot regress latest edge or asset");
  check(!OpenLineageImporter.newerObservation(eventAt,eventAt),"equal timestamp cannot choose a different latest run");
  check(!OpenLineageImporter.newerObservation(eventAt,null),"unknown timestamp cannot replace known latest");
  check(!OpenLineageImporter.newerObservation(null,null),"two unknown timestamps cannot establish order");
  check(OpenLineageImporter.newerObservation(null,eventAt),"first known event time accepted");
  check(OpenLineageImporter.newerObservation(eventAt,new java.util.Date(eventAt.getTime()+1)),"newer event accepted");
  for(String malformed:Arrays.asList("[]","null","{", "{\"edges\":[]}","{\"inputs\":null}","{\"version\":2}","{\"version\":\"1\"}","{\"edges\":{\"1\":{\"observedAt\":\"bad\"}}}","{\"edgeHistory\":{\"1\":{}}}")){
   try{RunLineageSnapshots.read(malformed);throw new AssertionError("accepted malformed snapshot: "+malformed);}catch(AssertionError e){throw e;}catch(Exception expected){}
  }
  ObjectNode large=RunLineageSnapshots.read(null);
  for(int i=0;i<2001;i++)RunLineageSnapshots.mergeEdge(large,String.valueOf(i),first);
  try{RunLineageSnapshots.serialize(large);throw new AssertionError("missing size limit");}catch(IllegalArgumentException expected){}
  check(CatalogFlows.DECLARED_OPERATIONS.get("google-drive").equals(new LinkedHashSet<String>(Arrays.asList("catalog"))),"Google Drive metadata-only fallback");
  check(CatalogFlows.DECLARED_OPERATIONS.get("onedrive").equals(new LinkedHashSet<String>(Arrays.asList("catalog"))),"OneDrive metadata-only fallback");
  check(CatalogFlows.DECLARED_OPERATIONS.get("sharepoint").equals(new LinkedHashSet<String>(Arrays.asList("catalog","glossary"))),"SharePoint catalog and Term Store fallback");
  for(String fileType:Arrays.asList("sftp","s3","azure-blob","gcs","ftp","sample-file")){
   check(CatalogFlows.DECLARED_OPERATIONS.get(fileType).equals(new LinkedHashSet<String>(Arrays.asList("catalog"))),fileType+" catalog-only fallback");
  }

  // outputs[].outputFacets.outputStatistics.rowCount (§2.3 lot 25, live bug fixed 2026-09-19): rows written this
  // run, and what the target asset's own rowCount total is allowed to become from it.
  com.fasterxml.jackson.databind.ObjectMapper mapper=new com.fasterxml.jackson.databind.ObjectMapper();
  com.fasterxml.jackson.databind.JsonNode outWithStats=mapper.readTree("{\"outputFacets\":{\"outputStatistics\":{\"rowCount\":632}}}");
  check(java.math.BigDecimal.valueOf(632L).equals(OpenLineageImporter.outputStatisticsRowCount(outWithStats)),"rowCount read from outputFacets.outputStatistics, not facets");
  com.fasterxml.jackson.databind.JsonNode outUnderFacets=mapper.readTree("{\"facets\":{\"outputStatistics\":{\"rowCount\":632}}}");
  check(OpenLineageImporter.outputStatisticsRowCount(outUnderFacets)==null,"rowCount nested under facets (the pre-fix emitter bug) is not read: outputFacets is a sibling, not a parent, of facets");
  check(OpenLineageImporter.outputStatisticsRowCount(mapper.readTree("{}"))==null,"no outputFacets at all: no rowCount");
  check(OpenLineageImporter.outputStatisticsRowCount(mapper.readTree("{\"outputFacets\":{\"outputStatistics\":{\"rowCount\":-1}}}"))==null,"a negative rowCount is rejected");

  com.fasterxml.jackson.databind.JsonNode publicationRun=mapper.readTree("{\"run\":{\"facets\":{\"ebx_connectors\":{\"publication\":true}}}}");
  com.fasterxml.jackson.databind.JsonNode ordinaryRun=mapper.readTree("{\"run\":{\"facets\":{\"ebx_connectors\":{\"mapping\":42}}}}");
  java.math.BigDecimal written=java.math.BigDecimal.valueOf(632L);
  check(written.equals(OpenLineageImporter.assetRowCount(publicationRun,outWithStats,written)),"a full-reload product publication: rowCount total = rows written this run");
  check(OpenLineageImporter.assetRowCount(ordinaryRun,outWithStats,written)==null,"an ordinary (possibly partial) run's own write count never becomes the asset's total");
  check(OpenLineageImporter.assetRowCount(publicationRun,outWithStats,null)==null,"no written rows known: no total either, even for a publication");
  com.fasterxml.jackson.databind.JsonNode outWithTotal=mapper.readTree("{\"facets\":{\"dataQualityMetrics\":{\"rowCount\":9999}}}");
  check(java.math.BigDecimal.valueOf(9999L).equals(OpenLineageImporter.assetRowCount(ordinaryRun,outWithTotal,written)),"an explicit dataQualityMetrics total wins even for an ordinary run");
  check(java.math.BigDecimal.valueOf(9999L).equals(OpenLineageImporter.assetRowCount(publicationRun,outWithTotal,written)),"an explicit dataQualityMetrics total wins over the publication fallback too");

  System.out.println("PASS: snapshot validation, replay, out-of-order/equal-time history, event-local missing facets, latest-pointer guards, run isolation, bounds, shared-drive operation fallbacks, and output row-count facet nesting");
 }
 private static ObjectNode record(String at,String transformation){ObjectNode n=RunLineageSnapshots.JSON.createObjectNode();n.put("observedAt",at);n.put("transformation",transformation);return n;}
 private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
}
