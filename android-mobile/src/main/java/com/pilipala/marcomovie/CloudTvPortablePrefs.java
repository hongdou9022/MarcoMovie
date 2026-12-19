package com.pilipala.marcomovie;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.Iterator;

/** Wire units are versioned; local UI capability bounds are independent of the six-platform contract. */
final class CloudTvPortablePrefs {
    private static String engineName(int value){return value==1?"native":value==2?"ijk":value==3?"mpv":"exo";}
    private static void applyEngine(SharedPreferences p,SharedPreferences.Editor e,JSONObject f){
        String engine=f.optString("videoEngine","");
        if("native".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,1);else if("ijk".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,2);else if("mpv".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,3);else if("exo".equals(engine))e.putInt(Prefs.PLAYER_ENGINE,0);
        if(f.has("hardwareDecode")){int before=p.getInt(Prefs.DECODER_MODE,0);boolean allow=f.optBoolean("hardwareDecode",true);
            if(!allow&&before!=2)e.putInt(Prefs.DECODER_MODE,2);else if(allow&&before==2)e.putInt(Prefs.DECODER_MODE,0);}
    }
    private final MainActivity a;private final CloudTvSession s;
    CloudTvPortablePrefs(MainActivity a){this.a=a;s=CloudTvSession.get(a);}
    private static Number num(SharedPreferences p,String k,Number d){Object v=p.getAll().get(k);return v instanceof Number?(Number)v:d;}
    private JSONObject local() throws Exception{
        SharedPreferences p=a.prefs;int theme=num(a.mobilePrefs(),Prefs.THEME_MODE,0).intValue();return CloudTvDanmuPrefs.observe(a,false,new JSONObject()
          .put("videoEngine",engineName(num(p,Prefs.PLAYER_ENGINE,0).intValue())).put("hardwareDecode",num(p,Prefs.DECODER_MODE,0).intValue()!=2)
          .put("playbackSpeed",num(p,Prefs.PLAY_SPEED,1).doubleValue()).put("skipIntroSeconds",num(p,Prefs.SKIP_INTRO,0).intValue())
          .put("skipOutroSeconds",num(p,Prefs.SKIP_OUTRO,0).intValue()).put("subtitleScale",num(p,Prefs.SUBTITLE_SIZE,45).doubleValue()/45d)
          .put("danmuEnabled",p.getBoolean(Prefs.DANMAKU_DEFAULT,true)).put("danmuOpacity",num(p,Prefs.DANMAKU_OPACITY,80).doubleValue()/100d)
          .put("theme",theme==1?"light":theme==2?"dark":"system"));
    }
    private void apply(JSONObject f) throws Exception{SharedPreferences.Editor e=a.prefs.edit();
       applyEngine(a.prefs,e,f);
       if(f.has("playbackSpeed"))e.putFloat(Prefs.PLAY_SPEED,(float)Math.max(.5,Math.min(2,f.getDouble("playbackSpeed"))));
       if(f.has("skipIntroSeconds"))e.putInt(Prefs.SKIP_INTRO,Math.min(180,f.getInt("skipIntroSeconds")));
       if(f.has("skipOutroSeconds"))e.putInt(Prefs.SKIP_OUTRO,Math.min(180,f.getInt("skipOutroSeconds")));
       if(f.has("subtitleScale"))e.putInt(Prefs.SUBTITLE_SIZE,Math.max(25,Math.min(65,(int)Math.round(45*f.getDouble("subtitleScale")))));
       if(f.has("danmuEnabled"))e.putBoolean(Prefs.DANMAKU_DEFAULT,f.getBoolean("danmuEnabled"));
       if(f.has("danmuOpacity"))e.putInt(Prefs.DANMAKU_OPACITY,(int)Math.round(100*f.getDouble("danmuOpacity")));
       if(f.has("theme")){String v=f.getString("theme");a.mobilePrefs().edit().putInt(Prefs.THEME_MODE,"light".equals(v)?1:"dark".equals(v)?2:0).apply();}e.apply();CloudTvDanmuPrefs.apply(a,false,f);}
    void sync() throws Exception {sync(0);}
    void sync(int choice) throws Exception {synchronized(s){
       String key=s.owner();SharedPreferences state=a.getSharedPreferences("cloudtv_pref_baseline",0);
       String saved=state.getString(key,"");JSONObject observed=local();JSONObject delta=new JSONObject();
       if(a.privateMode)throw new java.io.IOException("隐私空间已切换");android.content.SharedPreferences target=a.prefs;
       if(!saved.isEmpty()){JSONObject previous=new JSONObject(saved);for(Iterator<String> it=observed.keys();it.hasNext();){String k=it.next();
         if(!observed.optString(k).equals(previous.optString(k)))delta.put(k,observed.get(k));}}
       CloudTvSession.Reply r=s.call("POST","/api/v2/me/settings/bootstrap",new JSONObject().put("fields",observed),null,null);r.ok();
       JSONObject remote=r.json(),priorRemote=new JSONObject(state.getString(key+".remote",saved.isEmpty()?"{}":saved));if(choice==2)delta=new JSONObject();String path="/api/v2/me/settings/"+s.kind();
       if(delta.length()>0){for(int i=0;i<2;i++){
          if(choice==0)for(Iterator<String> cs=delta.keys();cs.hasNext();){String field=cs.next();Object server=remote.getJSONObject("fields").opt(field);if(priorRemote.has(field)&&!equivalent(server,priorRemote.opt(field))&&!equivalent(server,delta.opt(field)))throw new java.io.IOException("CloudTV 设置冲突：请手动选择保留本机或采用服务器");}
          r=s.call("PATCH",path,delta,"If-Match","\""+remote.getInt("revision")+"\"");if(r.status==412&&i==0){
             r=s.call("GET",path,null,null,null);r.ok();remote=r.json();continue;}r.ok();remote=r.json();break;}}
       if(a.privateMode||target!=a.prefs)throw new java.io.IOException("隐私空间已切换");apply(remote.getJSONObject("fields"));state.edit().putString(key,local().toString()).putString(key+".remote",remote.getJSONObject("fields").toString()).apply();
    }}
    private static boolean equivalent(Object a,Object b){if(a instanceof Number&&b instanceof Number)return Double.compare(((Number)a).doubleValue(),((Number)b).doubleValue())==0;return String.valueOf(a).equals(String.valueOf(b));}
    void clear(String owner){a.getSharedPreferences("cloudtv_pref_baseline",0).edit().remove(owner).remove(owner+".remote").apply();}
}
