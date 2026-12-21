package com.pilipala.marcomovie;
import org.json.*;import java.util.*;import java.util.regex.*;import java.text.Normalizer;
/** TV library projection: calendar/collections are parsed before positive, unambiguous episode numbers. */
final class TvSourceEdition{
 private static Matcher match(String regex,String s){return Pattern.compile(regex,Pattern.CASE_INSENSITIVE).matcher(s);}
 private static int n(String s){try{return Integer.parseInt(s);}catch(RuntimeException e){return -1;}}
 private static String key(int season,int episode){return String.format(Locale.ROOT,"s%02d-e%03d",season,episode);}
 private static String raw(String s){return Normalizer.normalize(s==null?"":s.trim(),Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);}
 static String canonical(String label,String otherwise){
  String t=raw(label);Matcher m=match("^(?:第\\s*)?(20\\d\\d)[.年/-]?(\\d{2})[.月/-]?(\\d{2})(?:日|期)?\\s*(上集|下集|上|下|加更|纯享|完整版|整期|full|a|b|extra|pure)?$",t);
  if(m.matches()){String date=m.group(1)+m.group(2)+m.group(3);java.text.SimpleDateFormat fmt=new java.text.SimpleDateFormat("yyyyMMdd",Locale.ROOT);fmt.setLenient(false);try{if(!fmt.format(fmt.parse(date)).equals(date))return otherwise;}catch(Exception no){return otherwise;}
   String tag=m.group(4);if(tag==null)return "d"+date;String suffix=tag.matches("上集|上|a")?"a":tag.matches("下集|下|b")?"b":tag.matches("加更|extra")?"extra":tag.matches("纯享|pure")?"pure":"full";return "d"+date+"-"+suffix;}
  m=match("^(?:第)?(\\d{1,5})\\s*[-~～至]\\s*(\\d{1,5})[集话]?$",t);if(m.matches()){int a=n(m.group(1)),z=n(m.group(2));return a>0&&z>a?String.format(Locale.ROOT,"r%03d-%03d",a,z):otherwise;}
  m=match("^第?(\\d{1,4})\\.(\\d{1,2})[集话]?$",t);if(m.matches())return String.format(Locale.ROOT,"e%03d-%s",n(m.group(1)),m.group(2));
  String[][] specials={{"sp|特别篇","sp"},{"ova","ova"},{"oad","oad"},{"预告","trailer"},{"访谈","interview"},{"总集篇","recap"}};for(String[] s:specials){m=match("^(?:"+s[0]+")\\s*[-_#]?\\s*(\\d{0,3})$",t);if(m.matches())return m.group(1).isEmpty()?otherwise:String.format(Locale.ROOT,"%s-%03d",s[1],n(m.group(1)));}
  m=match("^s(\\d{1,3})[ ._-]*e(\\d{1,6})$",t);if(!m.matches())m=match("^第\\s*(\\d+)季\\s*第?(\\d+)[集话]?$",t);if(m.matches()&&n(m.group(1))>0&&n(m.group(2))>0)return key(n(m.group(1)),n(m.group(2)));
  return otherwise;
 }
 static String sourceKey(JSONObject row){String t=raw(row.optString("episode"));Matcher z=match("^(?:第|ep\\s*)?(\\d{1,6})[期集话]?$",t);return z.matches()?String.valueOf(n(z.group(1))):canonical(t,t);}
 static String resolve(JSONObject source,String key,String fallback){
  if(source.optString("status").equals("disputed"))return "";JSONObject s=source.optJSONObject("scope"),map=source.optJSONObject("mapping");
  if(s!=null){String k=s.optString("kind");if(k.equals("absolute")&&(n(key)<s.optInt("from")||n(key)>s.optInt("to")))return "";
   if(k.equals("season")){Matcher m=match("^s(\\d+)-?e(\\d+)$",key);if(!m.matches()||n(m.group(1))!=s.optInt("season"))return "";}
   if(k.equals("date")){
    Matcher origin=match("^d?([0-9]{8})(-[A-Za-z0-9._-]+)?$",key);if(!origin.matches())return "";
    String day=origin.group(1);if(s.optString("from").compareTo(day)>0||s.optString("to").compareTo(day)<0)return "";
    java.text.SimpleDateFormat ymd=new java.text.SimpleDateFormat("yyyyMMdd",Locale.ROOT);ymd.setLenient(false);
    try{if(!day.equals(ymd.format(ymd.parse(day))))return "";}catch(java.text.ParseException invalid){return "";}
    key=day+(origin.group(2)==null?"":origin.group(2)); // original wire coordinate, not the canonical target
   }}
  if(map==null)return fallback;
  JSONArray exceptions=map.optJSONArray("exceptions");for(int i=0;exceptions!=null&&i<exceptions.length();++i){JSONObject entry=exceptions.optJSONObject(i);if(entry!=null&&key.equals(entry.optString("from")))return entry.optString("to");}
  String mode=map.optString("mode");if(mode.equals("explicit"))return "";if(!mode.equals("linear"))return fallback;
  int x=n(key);JSONArray a=map.optJSONArray("segments");for(int i=0;a!=null&&i<a.length();++i){JSONObject y=a.optJSONObject(i);if(y!=null&&y.optInt("from")<=x&&y.optInt("to")>=x)return key(y.optInt("season"),x-y.optInt("from")+y.optInt("first"));}return "";
 }
}
