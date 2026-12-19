package com.pilipala.marcomovie;
import java.util.WeakHashMap;
import org.json.JSONObject;
/** Only sites handed out by the user's managed catalog may use its public danmu origin.
 * Does not alter the user's manual list, subtitle sources, local imports, or credentials. */
final class CloudTvDanmu {
    private static final WeakHashMap<Cms.Site,String> sites=new WeakHashMap<>();
    private static String owner="",origin="";
    static synchronized void remember(String key,Cms.Site s){sites.put(s,key);}
    static boolean managed(MainActivity a,Cms.Site site){try{String scope=CloudTvSession.get(a).owner();synchronized(CloudTvDanmu.class){return !scope.isEmpty()&&scope.equals(sites.get(site));}}catch(Exception ex){return false;}}
    static synchronized void clear(){owner="";origin="";} // retain weak provenance for already-open panels after logout
    static SourceEngine managedEngine(MainActivity a,Cms.Site site)throws Exception {
        final String provenance; synchronized(CloudTvDanmu.class){provenance=sites.get(site);}
        if(provenance==null)return null;
        if(a.privateMode||!provenance.equals(CloudTvSession.get(a).owner()))throw new java.io.IOException("托管来源已退出或账号已切换");
        // Personal sources may use the same TVBox key. Never reuse their engine, merged config, cookies or executable plugins.
        if(HttpT4Engine.eligible(site))return new HttpT4Engine(site);
        if((site.type==0||site.type==1)&&site.supported())return new JsonCmsEngine(site);
        throw new java.io.IOException("此托管线路所需的外部运行时尚未验证");
    }
    static synchronized DandanplayProvider provider(MainActivity a,Cms.Site site,DanmuSettingsPanel.DanmuConfig local){
      if(!a.privateMode&&!owner.isEmpty()&&owner.equals(sites.get(site))&&!origin.isEmpty()&&local.appId.isEmpty()&&local.appSecret.isEmpty()
        &&(local.serverUrls.trim().isEmpty()||local.serverUrls.equals(DandanplayProvider.DEFAULT_SERVER_URLS)))return new DandanplayProvider(origin,"","");
      return local.createProvider();
    }
    static void refresh(CloudTvSession session,String scope){try{CloudTvSession.Reply r=session.call("GET","/api/v2/me/danmu-provider",null,null,null);r.ok();JSONObject b=r.json();
        String v=b.isNull("origin")?"":b.getString("origin");if(!v.isEmpty())v=CloudTvSession.origin(v);
        synchronized(CloudTvDanmu.class){owner=scope;origin=v;}}catch(Exception ignored){synchronized(CloudTvDanmu.class){owner="";origin="";}}}
}
