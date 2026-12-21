package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import java.util.*;
import org.json.*;

/** Private, bounded observations. Keys are digests; no source URLs, HTTP probes or cloud writes. */
final class MobileLineJournal {
 private static final long DAY=86400000L;
 private static final Map<MoviePlayer,String> sampled=new WeakHashMap<>();
 private static String network(MainActivity a){
  try{ConnectivityManager m=(ConnectivityManager)a.getSystemService(Context.CONNECTIVITY_SERVICE);
   NetworkInfo n=m==null?null:m.getActiveNetworkInfo();return n==null?"offline":n.getType()+":"+(m.isActiveNetworkMetered()?"metered":"free");}
  catch(Exception e){return "unknown";}
 }
 private static String key(String site,String line,String net){return LibraryWire.label(site+"\n"+net+"\n"+line);}
 private static SharedPreferences prefs(MainActivity a){return a.getSharedPreferences("al14.mobile.routes",Context.MODE_PRIVATE);}
 private static double unit(double value){return Math.max(0,Math.min(1,value));}
 static double score(double success,double fluency,double frame,double bandwidth,double website,double title){return .30*unit(success)+.25*unit(fluency)+.15*unit(frame)+.10*unit(bandwidth)+.10*unit(website)+.10*unit(title);}
 private static JSONArray load(SharedPreferences p,String k){try{return new JSONArray(p.getString(k,"[]"));}catch(Exception bad){return new JSONArray();}}
 static void observe(MainActivity a,MoviePlayer player,String site,String vod,Cms.Line line,String episode,int outcome){
  if(a==null||a.privateMode||player==null||line==null||site==null||!site.startsWith("ct@"))return;
  if(outcome==1&&(player.getFirstFrameMs()<0||!player.isPlaying()||player.getCurrentPosition()<1000))return;
  try{
   String mark=site+'\t'+vod+'\t'+PlaybackLineSelection.lineKey(line)+'\t'+episode; synchronized(sampled){String state=sampled.get(player);if(state!=null&&state.startsWith(mark+"#")){if(outcome==1||state.equals(mark+"#"+outcome))return;}sampled.put(player,mark+"#"+outcome);}
   String net=network(a),k=key(site,PlaybackLineSelection.lineKey(line),net),film=LibraryWire.label(vod),ep=LibraryWire.label(vod+"\n"+episode);
   if(!ViewingLibrary.identityReady(a,site))return;
   long now=System.currentTimeMillis();JSONObject d=player.decoderDiagnostics();long rate=d.optLong("bandwidth_estimate_bps",0),bitrate=d.optLong("video_bitrate",0);
   int throughput=rate>0&&bitrate>0?(int)(100*unit(rate/(Math.max(.25,player.getSpeed())*bitrate))):-1;
   SharedPreferences pref=prefs(a);JSONArray rows=load(pref,k),keep=new JSONArray();
   for(int i=Math.max(0,rows.length()-23);i<rows.length();i++){JSONArray r=rows.optJSONArray(i);if(r!=null&&r.optLong(0)>=now-14*DAY)keep.put(r);}
   keep.put(new JSONArray().put(now).put(outcome).put(player.getFirstFrameMs()).put(throughput).put(film).put(ep));
   SharedPreferences.Editor edit=pref.edit();if(pref.getAll().size()>=512&&!pref.contains(k)){String oldest=null;long ts=Long.MAX_VALUE;for(String id:pref.getAll().keySet()){JSONArray list=load(pref,id),last=list.optJSONArray(list.length()-1);long t=last==null?0:last.optLong(0);if(t<ts){oldest=id;ts=t;}}if(oldest!=null)edit.remove(oldest);}
   edit.putString(k,keep.toString()).apply();
  }catch(Exception ignored){}
 }
 static List<Cms.Line> ranked(MainActivity a,Cms.Site site,Cms.Video vod,Cms.Line failed,Cms.Episode episode,List<Cms.Line> all){
  List<Cms.Line> order=new ArrayList<>();if(all==null||all.isEmpty())return order;
  int start=failed==null?-1:all.indexOf(failed);for(int i=1;i<=all.size();i++){Cms.Line l=all.get((Math.max(-1,start)+i)%all.size());if(l!=null&&l!=failed)order.add(l);}
  if(site==null||vod==null||!ViewingLibrary.identityReady(a,site.key))return order;
  String net=network(a),film=LibraryWire.label(vod.id),ep=LibraryWire.label(vod.id+"\n"+(episode==null?"":episode.name));long now=System.currentTimeMillis();Map<Cms.Line,Double> scores=new HashMap<>();
  for(Iterator<Cms.Line> it=order.iterator();it.hasNext();){Cms.Line l=it.next();JSONArray rows=load(prefs(a),key(site.key,PlaybackLineSelection.lineKey(l),net));
   double n=0,wins=0,stall=0,f=1,fn=2,through=1,tn=2,seen=.5;int recentFailures=0;boolean blocked=false;
   for(int i=0;i<rows.length();i++){JSONArray r=rows.optJSONArray(i);if(r==null||now-r.optLong(0)>14*DAY||r.optLong(0)>now)continue;int outcome=r.optInt(1);if(outcome==2){stall++;continue;}
    n++;if(outcome==1){wins++;if(film.equals(r.optString(4)))seen=1;long delay=r.optLong(2,-1);if(delay>=0){f+=unit(1-delay/12000.0);fn++;}int b=r.optInt(3,-1);if(b>=0){through+=b/100.;tn++;}}
    else if(outcome==0&&now-r.optLong(0)<900000){recentFailures++;if(ep.equals(r.optString(5))&&now-r.optLong(0)<600000)blocked=true;}
   }
   if(blocked||recentFailures>=2){it.remove();continue;}
   scores.put(l,score((wins+1)/(n+2),(wins+1)/(wins+stall+2),f/fn,through/tn,.5,seen));
  }
  Collections.sort(order,(x,y)->Double.compare(scores.get(y),scores.get(x)));return order;
 }
}
