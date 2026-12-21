package com.pilipala.marcomovie;
import java.util.WeakHashMap;
/** Identity attaches to the actual parsed object and login generation, never an arbitrary ct_ prefix. */
final class CloudTvManagedSites {
    private static final class Stamp{final String owner;final long gen;Stamp(String s,long g){owner=s;gen=g;}}
    private static final WeakHashMap<Cms.Site,Stamp> sites=new WeakHashMap<>();
    static synchronized void remember(String scope,Cms.Site site,long gen){if(sites.containsKey(site))return;
        if(!scope.matches("[a-f0-9]{64}")||!site.key.startsWith("ct_"))return;
        site.key="ct@"+scope+"@"+site.key;sites.put(site,new Stamp(scope,gen));}
    static synchronized String wireKey(Cms.Site site){Stamp st=sites.get(site);if(st==null)return "";String p="ct@"+st.owner+"@";return site.key.startsWith(p)?site.key.substring(p.length()):"";}
    static synchronized boolean tagged(Cms.Site site){return sites.containsKey(site);}
    static boolean managed(MainActivity a,Cms.Site site){
        Stamp p;synchronized(CloudTvManagedSites.class){p=sites.get(site);}if(p==null||a.privateMode)return false;
        try{if(!p.owner.equals(CloudTvSession.get(a).owner())||p.gen!=CloudTvSession.get(a).generation()||a.config==null)return false;
            if(site.ownerConfig==a.config)return true;for(Cms.Site known:a.config.sites)if(known==site || (known.key.equals(site.key)&&java.util.Objects.equals(known.api,site.api)&&known.type==site.type))return true;
        }catch(Exception revoked){}return false;
    }
    private static final WeakHashMap<Cms.Site,Cms.Config> liveConfigs=new WeakHashMap<>();
    static synchronized void rememberLive(MainActivity a,Cms.Site s){if(a!=null&&!a.privateMode&&!a.isDestroyed()&&a.config!=null)liveConfigs.put(s,a.config);}
    static synchronized boolean live(MainActivity a,Cms.Site s){return a!=null&&!a.privateMode&&!a.isDestroyed()&&a.config!=null&&liveConfigs.get(s)==a.config;}
    static boolean playable(MainActivity a,Cms.Site s){return managed(a,s)||live(a,s)||independent(s);}
    static boolean independent(Cms.Site s){if(s==null)return false;String api=s.api==null?"":s.api;
        return api.startsWith("emby://account/")||api.startsWith("alist://mount/")||api.startsWith("cloudlib://")||
               ("local_drive".equals(s.key)&&"local://drive".equals(api))||(("cast".equals(s.key)||"download".equals(s.key))&&api.isEmpty());
    }
    // Only a website-declared remote JAR can enter the native CSP pipeline.
    // Never resolve a missing plug-in from a former local subscription.
    static boolean csp(Cms.Site site) {
        if (!CspEngine.eligible(site) || site.isExtTooLarge() || site.jar == null) return false;
        String[] parts = site.jar.split("(?i);md5;", -1);
        if (parts.length > 2 || (parts.length == 2 && !parts[1].matches("[0-9a-fA-F]{32}"))) return false;
        try {
            java.net.URI uri = new java.net.URI(parts[0]);
            return uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                        || ("http".equalsIgnoreCase(uri.getScheme()) && parts.length == 2));
        } catch (java.net.URISyntaxException malformed) {
            return false;
        }
    }
    static SourceEngine managedEngine(MainActivity a,Cms.Site site)throws Exception{
        if(!tagged(site)){if(independent(site))return null;throw new java.io.IOException("此来源不属于当前网站目录");}
        if(!managed(a,site))throw new java.io.IOException("托管来源已退出、下架或账号已切换");
        if(HttpT4Engine.eligible(site))return new HttpT4Engine(site);
        if((site.type==0||site.type==1)&&site.supported())return new JsonCmsEngine(site);
        if (csp(site) && a.config.sites.contains(site)) {
            if (!a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true))
                throw new java.io.IOException("此线路需要启用 CSP 引擎");
            // SourceController owns the per-account engine queue and checks its epoch again.
            return null;
        }
        throw new java.io.IOException("此线路所需运行时不受支持");
    }
}
