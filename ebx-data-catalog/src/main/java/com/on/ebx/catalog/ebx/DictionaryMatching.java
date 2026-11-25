package com.on.ebx.catalog.ebx;

import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;

/** Exact full-value dictionary matching. No inferred vocabulary or raw-value evidence. */
public final class DictionaryMatching {
 private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
 public static final int MAX_VALUES=1000,MAX_SAMPLES=10000;
 private DictionaryMatching(){}
 public static final class Result {
  public final int matched,total,rate;
  public final String evidence;
  Result(int m,int t,String version,String normalization,String digest){matched=m;total=t;rate=t==0?0:m*100/t;
   evidence="Dictionary exact full-value match rate: "+rate+"% ("+m+"/"+t+" non-blank sampled values); version="+version+"; normalization="+normalization+"; definition SHA-256="+digest+"; not a probability of correctness. Pending review only; no sample values retained in evidence.";}
 }
 public static Result match(String config,List<String> samples){
  try{
   if(config==null||config.length()>100000||samples==null||samples.size()>MAX_SAMPLES)throw new IllegalArgumentException();
   JsonNode n;
   try(JsonParser parser=JSON.getFactory().createParser(config)){n=JSON.readTree(parser);if(parser.nextToken()!=null)throw new IllegalArgumentException();}
   if(n==null||!n.isObject()||n.size()!=3||!n.path("version").isTextual()||!n.path("version").asText().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))throw new IllegalArgumentException();
   String mode=n.path("normalization").asText();
   if(!Arrays.asList("NONE","TRIM","TRIM_CASE_FOLD").contains(mode))throw new IllegalArgumentException();
   JsonNode values=n.path("values");if(!values.isArray()||values.size()==0||values.size()>MAX_VALUES)throw new IllegalArgumentException();
   SortedSet<String> dictionary=new TreeSet<String>();
   for(JsonNode v:values){if(!v.isTextual()||v.asText().length()>256||v.asText().trim().isEmpty())throw new IllegalArgumentException();dictionary.add(normalize(v.asText(),mode));}
   MessageDigest hash=MessageDigest.getInstance("SHA-256");hash.update(mode.getBytes(StandardCharsets.UTF_8));
   for(String v:dictionary){byte[] bytes=v.getBytes(StandardCharsets.UTF_8);hash.update((bytes.length+":").getBytes(StandardCharsets.UTF_8));hash.update(bytes);}
   StringBuilder fingerprint=new StringBuilder();for(byte b:hash.digest())fingerprint.append(String.format(Locale.ROOT,"%02x",b&255));
   int total=0,matched=0;
   for(String sample:samples){if(sample==null||sample.trim().isEmpty())continue;if(sample.length()>4096)throw new IllegalArgumentException();total++;if(dictionary.contains(normalize(sample,mode)))matched++;}
   return new Result(matched,total,n.path("version").asText(),mode,fingerprint.toString());
  }catch(Exception invalid){throw new IllegalArgumentException("Dictionary configuration or sample bounds invalid; dictionary classification skipped.");}
 }
 private static String normalize(String value,String mode){return "NONE".equals(mode)?value:"TRIM".equals(mode)?value.trim():value.trim().toLowerCase(Locale.ROOT);}
}
