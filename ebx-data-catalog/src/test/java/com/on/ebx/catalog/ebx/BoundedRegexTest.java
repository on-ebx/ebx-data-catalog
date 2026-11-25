package com.on.ebx.catalog.ebx;
import java.util.*;
public final class BoundedRegexTest {
 public static void main(String[] args)throws Exception{
  try(java.io.InputStream in=BoundedRegexTest.class.getResourceAsStream("/com/on/ebx/catalog/catalog-config.json")){
   for(com.fasterxml.jackson.databind.JsonNode seed:new com.fasterxml.jackson.databind.ObjectMapper().readTree(in).findValues("detectionPattern"))BoundedRegex.match(seed.asText(),Collections.<String>emptyList());
  }
  check(BoundedRegex.match("[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}",Arrays.asList("a@example.com","invalid")).rate==50,"email measurement");
  check(BoundedRegex.match("(?:[0-9]{4}[ -]?){3}[0-9]{4}",Arrays.asList("1234 5678 9012 3456")).matched==1,"seed card group");
  check(BoundedRegex.match("((25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])",Arrays.asList("192.168.1.1")).matched==1,"seed IPv4");
  check(BoundedRegex.match("(?=[0-9]*[A-Z])[0-9A-Z]{18}[0-9]{2}",Arrays.asList("A1234567890123456789")).matched==1,"bounded lookahead");
  check(BoundedRegex.match("(ab)\\1",Arrays.asList("abab","ab")).matched==1,"bounded backreference");
  check(BoundedRegex.match("(\\+[0-9]{1,3}[ .-]?)?(\\(?[0-9]{1,4}\\)?[ .-]){2,}[0-9]{2,4}",Arrays.asList("+1 212 555 1234")).matched==1,"audited seed phone pattern");
  for(String bad:Arrays.asList("(a+)+$","(?:a?)*","(?=a){32}","a{999999999}","((a){2}){2}","["))reject(bad,Arrays.asList("aaaaaaaaaaaa!"));
  reject("a*a*a*a*a*a*a*a*b",Arrays.asList(repeat('a',1000)));
  reject(".*",Collections.nCopies(10001,"x"));reject(".*",Arrays.asList(repeat('x',4097)));reject(repeat('x',501),Arrays.asList("x"));
  reject("a*a*a*a*a*a*a*a*b",Arrays.asList("b",repeat('a',1000))); // earlier matches never returned as partial confidence
  System.out.println("PASS: bounded regex seed patterns, lookaround/backreference, structural/work/input limits and no partial result");
 }
 static String repeat(char c,int n){char[] a=new char[n];Arrays.fill(a,c);return new String(a);}
 static void reject(String p,List<String> s){try{BoundedRegex.match(p,s);throw new AssertionError("unsafe rule accepted");}catch(IllegalArgumentException expected){check(!expected.getMessage().contains(p),"sanitized failure");}}
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
}
