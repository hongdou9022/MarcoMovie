package com.pilipala.marcomovie;
import android.net.ConnectivityManager;import android.net.NetworkInfo;import java.util.*;
/** Passive VOD health. No timers/traffic between buffering callbacks and never opens a second player. */
final class MobileVodRecovery{
 interface Gate{boolean valid();}
 private static final Map<MoviePlayer,Window> windows=Collections.synchronizedMap(new WeakHashMap<>());
 private static final class Window{long start,lastHop;int position;Runnable work;boolean fired;final ArrayDeque<long[]> ended=new ArrayDeque<>();}
 static boolean eligible(long begin,long now,long recentMs,int stalls,int mode){
  long threshold=mode==1?5000:mode==2?15000:mode==3?Long.MAX_VALUE:8000;
  return mode!=3&&now>=begin&&(now-begin>=threshold||stalls>=3&&recentMs+now-begin>threshold);}
 static int retrySeconds(java.util.Map<String,java.util.List<String>> headers,long now){
  if(headers!=null)for(java.util.Map.Entry<String,java.util.List<String>> entry:headers.entrySet()){if(!"Retry-After".equalsIgnoreCase(entry.getKey())||entry.getValue()==null||entry.getValue().isEmpty())continue;
   String s=entry.getValue().get(0);try{if(s.matches("[0-9]{1,9}"))return (int)Math.min(86400,Math.max(1,Long.parseLong(s)));java.text.SimpleDateFormat http=new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",java.util.Locale.US);http.setLenient(false);return (int)Math.min(86400,Math.max(1,(http.parse(s).getTime()-now+999)/1000));}catch(Exception invalid){break;}}
  return 60;
 }
 static boolean allowLineChange(MainActivity host, Cms.Site site) {
  return site != null && (!managed(site) || ViewingLibrary.recoveryMode(host) != 3);
 }
 private static boolean managed(Cms.Site site) {
  return site != null && site.key != null && site.key.startsWith("ct@");
 }
 static boolean missingStream(Cms.Site site, MoviePlayer player) {
  return managed(site) && player != null && player.libraryHttpStatus() == 404;
 }
 static String holdMessage(MainActivity host,Cms.Site site,MoviePlayer player,int error){
  if(!managed(site)||player==null||error<2000||error>=3000)return null;
  try{android.net.ConnectivityManager cm=(android.net.ConnectivityManager)host.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
    if(cm!=null&&(cm.getActiveNetworkInfo()==null||!cm.getActiveNetworkInfo().isConnected()))return "网络已断开，进度已保留。恢复网络后可重试";}catch(RuntimeException unknown){}
  return player.libraryHttpStatus()==429?"片源暂时限流，请在 "+Math.max(1,player.libraryRetryDelay())+" 秒后重试，或手动换线":null;
 }
 static boolean online(MainActivity a){try{ConnectivityManager manager=(ConnectivityManager)a.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);NetworkInfo n=manager==null?null:manager.getActiveNetworkInfo();return n!=null&&n.isConnected();}catch(RuntimeException unknown){return false;}}
 static void event(MainActivity a,MoviePlayer player,Cms.Site site,boolean buffering,Gate valid,Runnable hop){
  if(player==null||site==null||!ViewingLibrary.identityReady(a,site.key))return;
  Window w=windows.get(player);if(w==null){w=new Window();windows.put(player,w);}final Window state=w;long t=android.os.SystemClock.elapsedRealtime();
  if(!buffering){if(w.work!=null)a.ui.removeCallbacks(w.work);w.work=null;if(w.start>0&&t>w.start)w.ended.addLast(new long[]{t,t-w.start});w.start=0;w.fired=false;return;}
  if(w.start>0||!valid.valid()||!online(a))return;
  int mode=ViewingLibrary.recoveryMode(a);if(mode==3)return;
  while(!w.ended.isEmpty()&&t-w.ended.peekFirst()[0]>60000)w.ended.removeFirst();long recent=0;for(long[] e:w.ended)recent+=e[1];int n=w.ended.size()+1;
  long limit=mode==1?5000:mode==2?15000:8000;long wait=n>=3?Math.max(3000,limit-recent+1):limit;
  final long used=recent;w.start=t;w.position=player.getCurrentPosition();
  w.work=()->{state.work=null;long now=android.os.SystemClock.elapsedRealtime();if(state.fired||state.start==0||!valid.valid()||!online(a)||!ViewingLibrary.identityReady(a,site.key)||ViewingLibrary.recoveryMode(a)==3)return;
   if(player.getCurrentPosition()-state.position>1250||!eligible(state.start,now,used,n,mode))return;
   state.fired=true;hop.run();
  };a.ui.postDelayed(w.work,wait+30);
 }
 static boolean budget(Cms.Episode ep,long t,boolean hard){
  if(ep==null||ep.media==null||ep.media.optInt("_lineHopCount",0)>=3)return false;
  long last=ep.media.optLong("_al14LastSwitch",0);return hard||last==0||t-last>=60000;
 }
 static void mark(Cms.Episode e){try{if(e!=null&&e.media!=null)e.media.put("_al14LastSwitch",android.os.SystemClock.elapsedRealtime());}catch(Exception ignored){}}
}
