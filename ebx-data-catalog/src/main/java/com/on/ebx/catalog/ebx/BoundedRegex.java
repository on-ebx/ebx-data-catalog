package com.on.ebx.catalog.ebx;
import java.util.*;
import java.util.regex.Pattern;

/** Full matches with synchronous shared character-work budget; no timeout worker survives failure. */
public final class BoundedRegex {
 public static final int MAX_PATTERN=500,MAX_INPUT=4096,MAX_SAMPLES=10000,MAX_READS=2000000;
 private BoundedRegex(){}
 public static final class Result {public final int matched,total,rate;Result(int m,int t){matched=m;total=t;rate=t==0?0:m*100/t;}}
 public static Result match(String expression,List<String> samples){
  try{
   if(expression==null||expression.length()>MAX_PATTERN||samples==null||samples.size()>MAX_SAMPLES)throw new IllegalArgumentException();
   checkStructure(expression);Pattern pattern=Pattern.compile(expression);Budget budget=new Budget();int matched=0,total=0;
   for(String sample:samples){if(sample==null||sample.trim().isEmpty())continue;if(sample.length()>MAX_INPUT)throw new IllegalArgumentException();total++;if(pattern.matcher(new Input(sample,0,sample.length(),budget)).matches())matched++;}
   return new Result(matched,total);
  }catch(RuntimeException|StackOverflowError failure){throw new IllegalArgumentException("Regex rule skipped: invalid syntax, unsupported repetition structure, or work/input limit.");}
 }
 /** Data quality: compiles {@code expression} after the same length and structure checks as {@link #match}, or throws. */
 public static Pattern compileChecked(String expression){
  try{if(expression==null||expression.length()>MAX_PATTERN)throw new IllegalArgumentException();checkStructure(expression);return Pattern.compile(expression);}
  catch(RuntimeException|StackOverflowError failure){throw new IllegalArgumentException("Regex rule skipped: invalid syntax, unsupported repetition structure, or length limit.");}
 }
 /** Data quality: a full match of one value under its own character-work budget; false when the value or the work is over the limits. */
 public static boolean matchesOne(Pattern pattern,String value){
  if(value==null||value.length()>MAX_INPUT)return false;
  try{return pattern.matcher(new Input(value,0,value.length(),new Budget())).matches();}catch(RuntimeException|StackOverflowError failure){return false;}
 }
 /** Conservative group repetition subset prevents zero-width repeated-group work bypassing charAt budgets.
  * Repeated groups may be optional or fixed 1..32 repeats, never nested repeated groups. */
 static void checkStructure(String p){
  Deque<Integer> groups=new ArrayDeque<Integer>();List<Integer> repeated=new ArrayList<Integer>();boolean cls=false;
  for(int i=0;i<p.length();i++){
   char c=p.charAt(i);if(c=='\\'){if(i+1<p.length()&&p.charAt(i+1)=='Q')throw new IllegalArgumentException();i++;continue;}
   if(c=='['){cls=true;continue;}if(c==']'){cls=false;continue;}if(cls)continue;
   if(c=='('){
    if(p.startsWith("(?",i)&&!p.startsWith("(?:",i)&&!p.startsWith("(?=",i)&&!p.startsWith("(?!",i)&&!p.startsWith("(?<=",i)&&!p.startsWith("(?<!",i))throw new IllegalArgumentException();
    groups.push(i);
   }
   if(c=='}')continue;
   if(c=='{'){
    int end=p.indexOf('}',i);if(end<0)throw new IllegalArgumentException();String count=p.substring(i+1,end);
    if(!count.matches("[0-9]{1,4}(,[0-9]{0,4})?"))throw new IllegalArgumentException();
    for(String part:count.split(","))if(!part.isEmpty()&&Integer.parseInt(part)>MAX_INPUT)throw new IllegalArgumentException();
   }
   if(c==')'){
    if(groups.isEmpty())throw new IllegalArgumentException();int start=groups.pop();
    if(i+1<p.length()){
     char q=p.charAt(i+1);boolean repeats=q=='?'||q=='{'||q=='*'||q=='+';
     if(repeats){
      if(q=='*'||q=='+')throw new IllegalArgumentException();
      if(q=='{'){int end=p.indexOf('}',i+1);if(end<0)throw new IllegalArgumentException();String n=p.substring(i+2,end);
       // Shipped phone rule: every iteration necessarily consumes digits and a separator.
       // This exact audited baseline exception remains bounded by input size and character work.
       boolean phoneGroup="2,".equals(n)&&"(\\(?[0-9]{1,4}\\)?[ .-])".equals(p.substring(start,i+1));
       if(!phoneGroup&&(!n.matches("[0-9]{1,2}")||Integer.parseInt(n)<1||Integer.parseInt(n)>32))throw new IllegalArgumentException();}
      for(Integer nested:repeated)if(nested>start)throw new IllegalArgumentException();
      if(p.substring(start,i).contains("(?=")||p.substring(start,i).contains("(?!")||p.substring(start,i).contains("(?<"))throw new IllegalArgumentException();
      repeated.add(start);
     }
    }
   }
  }
 }
 private static final class Budget {int remaining=MAX_READS;void read(){if(--remaining<0)throw new IllegalArgumentException();}}
 private static final class Input implements CharSequence {
  final String text;final int start,end;final Budget budget;
  Input(String s,int a,int b,Budget n){text=s;start=a;end=b;budget=n;}
  public int length(){budget.read();return end-start;}
  public char charAt(int i){budget.read();if(i<0||i>=end-start)throw new IndexOutOfBoundsException();return text.charAt(start+i);}
  public CharSequence subSequence(int a,int b){budget.read();if(a<0||b<a||b>end-start)throw new IndexOutOfBoundsException();return new Input(text,start+a,start+b,budget);}
  public String toString(){throw new IllegalArgumentException("Regex input materialization is unsupported.");}
 }
}
