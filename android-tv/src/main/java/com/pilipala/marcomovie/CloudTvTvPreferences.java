package com.pilipala.marcomovie;

import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.Iterator;

/** Settings the TV currently exposes. Unsupported fields are left untouched on the service. */
final class CloudTvTvPreferences {
    private static String engineName(int value){return value==1?"native":value==2?"ijk":value==3?"mpv":"exo";}
    private static void applyEngine(SharedPreferences p,SharedPreferences.Editor e,JSONObject f){
        String engine=f.optString("videoEngine","");
        if("native".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,1);else if("ijk".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,2);else if("mpv".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,3);else if("exo".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,0);
        if(f.has("hardwareDecode")){int before=p.getInt(Prefs.DECODER_MODE,0);boolean allow=f.optBoolean("hardwareDecode",true);
            if(!allow&&before!=2)e.putInt(Prefs.DECODER_MODE,2);else if(allow&&before==2)e.putInt(Prefs.DECODER_MODE,0);}
    }
    private static boolean eq(Object a,Object b){if(a instanceof Number&&b instanceof Number)return Double.compare(((Number)a).doubleValue(),((Number)b).doubleValue())==0;return String.valueOf(a).equals(String.valueOf(b));}
    private static Number n(SharedPreferences p,String k,Number fallback){Object v=p.getAll().get(k);return v instanceof Number?(Number)v:fallback;}
    private static JSONObject read(MainActivity a, SharedPreferences p)throws Exception{
        return CloudTvDanmuPrefs.observe(a,true,new JSONObject().put("videoEngine",engineName(n(p,Prefs.PLAYER_ENGINE,0).intValue())).put("hardwareDecode",n(p,Prefs.DECODER_MODE,0).intValue()!=2).put("playbackSpeed",n(p,Prefs.PLAY_SPEED,1).doubleValue())
          .put("skipIntroSeconds",n(p,Prefs.SKIP_INTRO,0).intValue()).put("skipOutroSeconds",n(p,Prefs.SKIP_OUTRO,0).intValue())
          .put("subtitleScale",n(p,Prefs.SUBTITLE_SIZE,45).doubleValue()/45d).put("danmuEnabled",p.getBoolean(Prefs.DANMAKU_DEFAULT,true)));
    }
    static void sync(MainActivity a,CloudTvTvStation s)throws Exception {sync(a,s,0);}
    static void sync(MainActivity a,CloudTvTvStation s,int choice)throws Exception {synchronized(s){
        if(a.privateMode)throw new java.io.IOException(); final SharedPreferences target=a.prefs;
        SharedPreferences baselines=a.getSharedPreferences("cloudtv_tv_settings",0);String key=s.accountScope(),base=baselines.getString(key,"");
        JSONObject local=read(a,target),delta=new JSONObject();
        if(!base.isEmpty()){JSONObject prev=new JSONObject(base);for(Iterator<String> it=local.keys();it.hasNext();){String k=it.next();if(!prev.optString(k).equals(local.optString(k)))delta.put(k,local.get(k));}}
        JSONObject remote=s.api("me/settings/bootstrap","POST",new JSONObject().put("fields",local),null).object();
        JSONObject priorRemote=new JSONObject(baselines.getString(key+".remote",base.isEmpty()?"{}":base));if(choice==2)delta=new JSONObject();
        if(delta.length()>0){for(int i=0;i<2;i++){if(choice==0)for(Iterator<String> cs=delta.keys();cs.hasNext();){String k=cs.next();Object current=remote.getJSONObject("fields").opt(k);if(priorRemote.has(k)&&!eq(current,priorRemote.opt(k))&&!eq(current,delta.opt(k)))throw new java.io.IOException("CloudTV 设置冲突，请手动处理");}CloudTvTvStation.R r=s.api("me/settings/android_tv","PATCH",delta,"\""+remote.getInt("revision")+"\"");
            if(r.code==412&&i==0){remote=s.api("me/settings/android_tv","GET",null,null).object();continue;}remote=r.object();break;}}
        if(a.privateMode||target!=a.prefs||!key.equals(s.accountScope()))throw new java.io.IOException();
        JSONObject f=remote.getJSONObject("fields"); SharedPreferences.Editor e=target.edit();applyEngine(target,e,f);
        if(f.has("playbackSpeed"))e.putFloat(Prefs.PLAY_SPEED,(float)Math.max(.5,Math.min(2,f.getDouble("playbackSpeed"))));
        if(f.has("skipIntroSeconds"))e.putInt(Prefs.SKIP_INTRO,Math.min(180,f.getInt("skipIntroSeconds")));
        if(f.has("skipOutroSeconds"))e.putInt(Prefs.SKIP_OUTRO,Math.min(180,f.getInt("skipOutroSeconds")));
        if(f.has("subtitleScale"))e.putInt(Prefs.SUBTITLE_SIZE,Math.max(25,Math.min(65,(int)Math.round(45*f.getDouble("subtitleScale")))));
        if(f.has("danmuEnabled"))e.putBoolean(Prefs.DANMAKU_DEFAULT,f.getBoolean("danmuEnabled"));e.apply();CloudTvDanmuPrefs.apply(a,true,f);
        baselines.edit().putString(key,read(a,target).toString()).putString(key+".remote",f.toString()).apply();
    }}
}
