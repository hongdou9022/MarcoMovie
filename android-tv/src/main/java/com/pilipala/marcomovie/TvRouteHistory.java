package com.pilipala.marcomovie;

import android.content.*;
import android.net.*;
import java.util.*;
import org.json.*;

/** Local rolling quality journal for real TV playback. Ranking never bypasses episode/identity checks. */
final class TvRouteHistory {
 private static final long SPAN=14L*86400000;
 private static final WeakHashMap<MoviePlayer,String> lastEvent=new WeakHashMap<>();
 private static String net(MainActivity h){try{ConnectivityManager cm=(ConnectivityManager)h.getSystemService(Context.CONNECTIVITY_SERVICE);NetworkInfo n=cm.getActiveNetworkInfo();return n==null?"offline":n.getTypeName()+":"+cm.isActiveNetworkMetered();}catch(Exception e){return "unavailable";}}
 private static SharedPreferences storage(MainActivity h){return h.getSharedPreferences("tv.al14.route.stats",Context.MODE_PRIVATE);}
 private static String bucket(String site,String line,String network){return LibraryWire.label(site+"|"+network+"|"+line);}
 private static JSONArray data(SharedPreferences p,String key){try{return new JSONArray(p.getString(key,"[]"));}catch(Exception bad){return new JSONArray();}}
 static double score(double reliability,double smooth,double startup,double delivery,double site,double history){double[] a={reliability,smooth,startup,delivery,site,history};int[] w={30,25,15,10,10,10};double s=0;for(int i=0;i<w.length;i++)s+=w[i]*Math.min(1,Math.max(0,a[i]));return s/100.;}
 static void sample(MainActivity h,MoviePlayer p,String site,String vod,Cms.Line line,String episode,int kind){
  if(h==null||h.privateMode||line==null||p==null||site==null||!site.startsWith("ct@"))return;
  if(kind==1&&(!p.isPlaying()||p.getFirstFrameMs()<0||p.getCurrentPosition()<1000))return;
  String session=site+'\t'+vod+'\t'+line.name+'\t'+episode+'#';synchronized(lastEvent){String old=lastEvent.get(p);if(old!=null&&old.startsWith(session)&&(kind==1||old.equals(session+kind)))return;lastEvent.put(p,session+kind);}
  String id=bucket(site,line.name,net(h)),film=LibraryWire.label(vod),episodeId=LibraryWire.label(vod+"/"+episode);
  if(!ViewingLibrary.identityReady(h,site))return;
  try{long now=System.currentTimeMillis();SharedPreferences pref=storage(h);JSONArray records=data(pref,id),clean=new JSONArray();
   for(int i=Math.max(0,records.length()-23);i<records.length();i++){JSONObject r=records.optJSONObject(i);if(r!=null&&r.optLong("t")>=now-SPAN)clean.put(r);}
   JSONObject t=p.playbackTelemetry(),r=new JSONObject().put("t",now).put("k",kind).put("f",film).put("e",episodeId).put("startup",p.getFirstFrameMs());
   long rate=t.optLong("bandwidth_estimate_bps"),bps=t.optLong("video_bitrate");if(rate>0&&bps>0)r.put("delivery",Math.min(1,rate/(bps*Math.max(.25,p.getSpeed()))));clean.put(r);
   SharedPreferences.Editor ed=pref.edit();Map<String,?> keys=pref.getAll();if(keys.size()>=512&&!keys.containsKey(id)){long min=Long.MAX_VALUE;String drop=null;for(String k:keys.keySet()){JSONArray list=data(pref,k);JSONObject tail=list.optJSONObject(list.length()-1);long tm=tail==null?0:tail.optLong("t");if(tm<min){min=tm;drop=k;}}if(drop!=null)ed.remove(drop);}
   ed.putString(id,clean.toString()).apply();
  }catch(Exception ignored){}
 }
 static List<Cms.Line> prioritize(MainActivity host,Cms.Site site,Cms.Video title,Cms.Episode ep,List<Cms.Line> candidates){
  if(host==null||site==null||title==null||!ViewingLibrary.identityReady(host,site.key))return candidates;
  List<Cms.Line> ranked=new ArrayList<>();Map<Cms.Line,Double> values=new HashMap<>();long now=System.currentTimeMillis();String network=net(host),film=LibraryWire.label(title.id),episode=LibraryWire.label(title.id+"/"+(ep==null?"":ep.name));SharedPreferences pref=storage(host);
  for(Cms.Line l:candidates){if(l==null)continue;JSONArray log=data(pref,bucket(site.key,l.name,network));int passes=0,failures=0,stalls=0,startN=2,rateN=2,recent=0;double wait=1,rate=1,seen=.5;boolean skip=false;
   for(int i=0;i<log.length();i++){JSONObject x=log.optJSONObject(i);if(x==null)continue;long age=now-x.optLong("t");if(age<0||age>SPAN)continue;
    switch(x.optInt("k")){case 0:failures++;if(age<900000){recent++;if(age<600000&&episode.equals(x.optString("e")))skip=true;}break;
     case 1:passes++;if(film.equals(x.optString("f")))seen=1;if(x.optLong("startup",-1)>=0){wait+=Math.max(0,1-x.optLong("startup")/12000.);startN++;}if(x.has("delivery")){rate+=x.optDouble("delivery");rateN++;}break;case 2:stalls++;break;default:break;}
   }
   if(skip||recent>=2)continue;values.put(l,score((passes+1.)/(2+passes+failures),(passes+1.)/(2+passes+stalls),wait/startN,rate/rateN,.5,seen));ranked.add(l);
  }
  ranked.sort((a,b)->Double.compare(values.get(b),values.get(a)));return ranked;
 }
}
