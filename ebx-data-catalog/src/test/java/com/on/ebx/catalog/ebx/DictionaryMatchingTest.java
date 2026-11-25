package com.on.ebx.catalog.ebx;
import java.util.*;
public final class DictionaryMatchingTest {
 public static void main(String[] args){
  String config="{\"version\":\"v1\",\"normalization\":\"TRIM_CASE_FOLD\",\"values\":[\"SensitiveMarker\",\"public\"]}";
  DictionaryMatching.Result r=DictionaryMatching.match(config,Arrays.asList(" SENSITIVEMARKER ","PUBLIC","not SensitiveMarker",null," "));
  check(r.matched==2&&r.total==3&&r.rate==66,"exact full values, nonblank denominator and floor match rate");
  check(!r.evidence.contains("SensitiveMarker")&&!r.evidence.contains("PUBLIC"),"no raw sample or dictionary value evidence");
  check(r.evidence.contains("version=v1")&&r.evidence.contains("2/3")&&r.evidence.contains("SHA-256="),"versioned measured evidence");
  check(DictionaryMatching.match(config.replace("TRIM_CASE_FOLD","NONE"),Arrays.asList(" SensitiveMarker ")).matched==0,"NONE preserves whitespace");
  check(DictionaryMatching.match(config.replace("TRIM_CASE_FOLD","TRIM"),Arrays.asList(" SENSITIVEMARKER ")).matched==0,"TRIM remains case sensitive");
  check(DictionaryMatching.match(config,Collections.<String>emptyList()).total==0,"empty sample no inference");
  Tagging.Candidate candidate=Tagging.withNameEvidence(new Tagging.Candidate(null,"DICTIONARY",r.rate,r.evidence),"name agrees");
  check(candidate.confidence==66&&"DICTIONARY".equals(candidate.origin),"name evidence cannot inflate measured dictionary score or change origin");
  Tagging.Candidate combined=Tagging.dictionaryCandidate(null,r,new Tagging.Candidate(null,"REGEX",100,"SensitiveMarker"));
  check(combined.confidence==66&&"DICTIONARY".equals(combined.origin),"regex agreement cannot promote dictionary to auto-apply origin or inflate measured score");
  check(combined.evidence.contains("regex observed match rate=100%")&&!combined.evidence.contains("SensitiveMarker"),"independent stronger regex measurement retained without sample evidence");
  for(String invalid:Arrays.asList("{}",config+" {}",config.replace("\"version\":\"v1\"","\"version\":\"v1\",\"version\":\"v2\""),config.replace("v1","bad version"),config.replace("TRIM_CASE_FOLD","SUBSTRING"),config.replace("[\"SensitiveMarker\",\"public\"]","[]"),config.replace("[\"SensitiveMarker\",\"public\"]","[123]"))){
   try{DictionaryMatching.match(invalid,Arrays.asList("SensitiveMarker"));throw new AssertionError("invalid accepted");}catch(IllegalArgumentException expected){check(!expected.getMessage().contains("SensitiveMarker"),"sanitized invalid error");}
  }
  try{DictionaryMatching.match(config,Collections.nCopies(10001,"SensitiveMarker"));throw new AssertionError("sample cap");}catch(IllegalArgumentException expected){}
  char[] huge=new char[4097];Arrays.fill(huge,'x');
  try{DictionaryMatching.match(config,Arrays.asList(new String(huge)));throw new AssertionError("value length cap");}catch(IllegalArgumentException expected){}
  String changed=config.replace("public","private");
  check(!DictionaryMatching.match(config,Collections.<String>emptyList()).evidence.equals(DictionaryMatching.match(changed,Collections.<String>emptyList()).evidence),"definition content change detectable despite same version");
  System.out.println("PASS: dictionary exact normalization, rate/version evidence, confidentiality, bounds and name-score isolation");
 }
 static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
