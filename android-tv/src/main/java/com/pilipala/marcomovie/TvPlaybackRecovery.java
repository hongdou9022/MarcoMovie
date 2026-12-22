package com.pilipala.marcomovie;
import android.content.*;import android.net.*;import android.os.SystemClock;import java.util.*;
/** TV session-local passive buffering observations, bound to the current decoder and remote-control intent. */
final class TvPlaybackRecovery {
 interface Gate { boolean valid(); }
 private static class Health {long since;int position;Runnable fire;int index;final long[] ends=new long[3],lengths=new long[3];}
 private static final Map<MoviePlayer,Health> observations=new WeakHashMap<>();
 static int retrySeconds(java.util.Map<String,java.util.List<String>> headers,long now){
  if(headers!=null)for(java.util.Map.Entry<String,java.util.List<String>> entry:headers.entrySet()){if(!"Retry-After".equalsIgnoreCase(entry.getKey())||entry.getValue()==null||entry.getValue().isEmpty())continue;
   String s=entry.getValue().get(0);try{if(s.matches("[0-9]{1,9}"))return (int)Math.min(86400,Math.max(1,Long.parseLong(s)));java.text.SimpleDateFormat http=new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",java.util.Locale.US);http.setLenient(false);return (int)Math.min(86400,Math.max(1,(http.parse(s).getTime()-now+999)/1000));}catch(Exception invalid){break;}}
  return 60;
 }
 private static boolean managed(Cms.Site site) {
  return site != null && site.key != null && site.key.startsWith("ct@");
 }
 static boolean allowBackup(MainActivity host, Cms.Site site) {
  return host == null || !managed(site) || ViewingLibrary.recoveryMode(host) != 3;
 }
 static boolean unavailable(Cms.Site site, MoviePlayer player) {
  return managed(site) && player != null && player.libraryHttpStatus() == 404;
 }
 static String holdMessage(MainActivity host,Cms.Site site,MoviePlayer player,int error){
  if(!managed(site)||player==null||error<2000||error>=3000)return null;
  try{android.net.ConnectivityManager cm=(android.net.ConnectivityManager)host.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
    if(cm!=null&&(cm.getActiveNetworkInfo()==null||!cm.getActiveNetworkInfo().isConnected()))return "网络已断开，进度已保留。恢复网络后可重试";}catch(RuntimeException unknown){}
  return player.libraryHttpStatus()==429?"片源暂时限流，请在 "+Math.max(1,player.libraryRetryDelay())+" 秒后重试，或手动换线":null;
 }
 static boolean online(MainActivity host){try{ConnectivityManager cm=(ConnectivityManager)host.getSystemService(Context.CONNECTIVITY_SERVICE);NetworkInfo net=cm==null?null:cm.getActiveNetworkInfo();return net!=null&&net.isConnected();}catch(Exception ignored){return false;}}
 static int limit(int setting){switch(setting){case 1:return 5000;case 2:return 15000;case 3:return Integer.MAX_VALUE;default:return 8000;}}
 static boolean eligible(long start,long now,long previous,int runs,int setting){long elapsed=now-start;return setting!=3&&elapsed>=0&&(elapsed>=limit(setting)||(runs>=3&&elapsed+previous>limit(setting)));}
 static void event(MainActivity a,MoviePlayer p,Cms.Site site,boolean loading,Gate gate,Runnable next){
  if(site==null||!ViewingLibrary.identityReady(a,site.key))return;
  Health h=observations.get(p);if(h==null){h=new Health();observations.put(p,h);}long t=SystemClock.elapsedRealtime();
  if(!loading){if(h.fire!=null)a.ui.removeCallbacks(h.fire);h.fire=null;if(h.since>0){int i=h.index++%3;h.ends[i]=t;h.lengths[i]=t-h.since;h.since=0;}return;}
  int mode=ViewingLibrary.recoveryMode(a);if(h.since!=0||mode==3||!gate.valid()||!online(a))return;
  int runs=1;long prev=0;for(int i=0;i<3;i++){if(h.ends[i]>0&&t-h.ends[i]<=60000){runs++;prev+=h.lengths[i];}}
  h.since=t;h.position=p.getCurrentPosition();final Health active=h;final long total=prev;final int count=runs;
  h.fire=()->{active.fire=null;if(active.since==0||!gate.valid()||!online(a)||!ViewingLibrary.identityReady(a,site.key)||ViewingLibrary.recoveryMode(a)==3)return;
    if(p.getCurrentPosition()<=active.position+1250&&eligible(active.since,SystemClock.elapsedRealtime(),total,count,mode))next.run();};
  a.ui.postDelayed(h.fire,(runs<3?limit(mode):Math.max(3000,limit(mode)-prev+1))+30);
 }
 static boolean budget(Cms.Episode episode,long now,boolean hard){if(episode==null||episode.media==null||episode.media.optInt("_lineHopCount")>=3)return false;long last=episode.media.optLong("_al14LastSwitch");return hard||last==0||now-last>=60000;}
 static void mark(Cms.Episode ep){try{ep.media.put("_al14LastSwitch",SystemClock.elapsedRealtime());}catch(Exception ignored){}}
}
