package com.pilipala.marcomovie;
import java.text.Normalizer;import java.util.Locale;import java.util.regex.*;import org.json.*;
/** Local projection, never a search side effect. Do not infer an offset from list order. */
final class MobileEpisodeScope{
 static String text(String s){return Normalizer.normalize(s==null?"":s,Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);}
 static final Pattern S=Pattern.compile("^(?:第\\s*(\\d+)季\\s*第?(\\d+)[集话]?|s0*(\\d+)[ ._-]*e0*(\\d+))$",Pattern.CASE_INSENSITIVE);
 static final Pattern D=Pattern.compile("^(?:第\\s*)?(20\\d{2})[-./年]?(\\d{2})[-./月]?(\\d{2})(?:日|期)?\\s*(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$");
 static String nice(String input,String fallback){String a=text(input);Matcher d=D.matcher(a);if(d.matches()){
   String day=d.group(1)+d.group(2)+d.group(3);try{java.util.GregorianCalendar c=new java.util.GregorianCalendar();c.clear();c.setLenient(false);c.set(Integer.parseInt(day.substring(0,4)),Integer.parseInt(day.substring(4,6))-1,Integer.parseInt(day.substring(6)));c.getTimeInMillis();}catch(Exception ex){return fallback;}
   String z=d.group(4);return "d"+day+(z==null?"":z.matches("上集|上|a")?"-a":z.matches("下集|下|b")?"-b":z.matches("加更|extra")?"-extra":z.matches("纯享|pure")?"-pure":"-full");}
  Matcher r=Pattern.compile("^(?:第)?(\\d{1,5})\\s*(?:[-~～至])\\s*(\\d{1,5})[集话]?$").matcher(a);if(r.matches()){int x=num(r.group(1)),y=num(r.group(2));return x>0&&x<y?String.format(Locale.ROOT,"r%03d-%03d",x,y):fallback;}
  Matcher f=Pattern.compile("^(?:第)?(\\d{1,4})\\.(\\d{1,2})[集话]?$").matcher(a);if(f.matches())return String.format(Locale.ROOT,"e%03d-%s",num(f.group(1)),f.group(2));
  Matcher e=Pattern.compile("^(sp|ova|oad|特别篇|预告|访谈|总集篇)\\s*[-_#]?\\s*(\\d{0,3})$").matcher(a);if(e.matches()){if(e.group(2).isEmpty())return fallback;String kind=e.group(1);if(kind.equals("特别篇"))kind="sp";if(kind.equals("预告"))kind="trailer";if(kind.equals("访谈"))kind="interview";if(kind.equals("总集篇"))kind="recap";return String.format(Locale.ROOT,"%s-%03d",kind,e.group(2).isEmpty()?1:num(e.group(2)));}
  Matcher se=S.matcher(a);if(se.matches()){int s=num(se.group(1)!=null?se.group(1):se.group(3)),n=num(se.group(2)!=null?se.group(2):se.group(4));return s>0&&n>0?String.format(Locale.ROOT,"s%02d-e%03d",s,n):fallback;}
  return fallback;}
 static int num(String n){try{return Integer.parseInt(n);}catch(Exception e){return -1;}}
 static String coordinate(JSONObject row){String label=text(row.optString("episode"));if(label.matches("(?:第|ep\\s*)?\\d{1,6}[集话期]?"))return ""+num(label.replaceAll("[^0-9]",""));return nice(label,label);}
 static String target(JSONObject src,String upstream,String fallback){
  if("disputed".equals(src.optString("status")))return "";JSONObject sc=src.optJSONObject("scope"),m=src.optJSONObject("mapping");String k=sc==null?"whole":sc.optString("kind");int n=num(upstream);
  if("absolute".equals(k)&&(n<sc.optInt("from")||n>sc.optInt("to")))return "";
  if("date".equals(k)){
   // Worker examples use original YYYYMMDD[-part]; the local projector prefixes canonical dates with d.
   String coord=upstream.replaceFirst("^d(?=[0-9]{8}(?:-|$))","");
   if(!coord.matches("[0-9]{8}(?:-[A-Za-z0-9._-]+)?"))return "";
   String day=coord.substring(0,8);if(day.compareTo(sc.optString("from"))<0||day.compareTo(sc.optString("to"))>0)return "";
   try{java.util.GregorianCalendar cal=new java.util.GregorianCalendar();cal.clear();cal.setLenient(false);cal.set(num(day.substring(0,4)),num(day.substring(4,6))-1,num(day.substring(6)));cal.getTimeInMillis();}catch(IllegalArgumentException impossible){return "";}
   upstream=coord;
  }
  if("season".equals(k)){Matcher z=Pattern.compile("^s(\\d+)-?e(\\d+)$").matcher(upstream);if(!z.matches()||num(z.group(1))!=sc.optInt("season"))return "";}
  if(m==null)return fallback;JSONArray x=m.optJSONArray("exceptions");for(int i=0;x!=null&&i<x.length();i++){JSONObject v=x.optJSONObject(i);if(v!=null&&v.optString("from").equals(upstream))return v.optString("to");}
  if("explicit".equals(m.optString("mode")))return "";if(!"linear".equals(m.optString("mode")))return fallback;
  JSONArray ranges=m.optJSONArray("segments");for(int i=0;ranges!=null&&i<ranges.length();i++){JSONObject v=ranges.optJSONObject(i);if(v!=null&&n>=v.optInt("from")&&n<=v.optInt("to"))return String.format(Locale.ROOT,"s%02d-e%03d",v.optInt("season"),v.optInt("first")+n-v.optInt("from"));}return "";
 }
}
