package com.pilipala.marcomovie;

import android.app.AlertDialog;
import android.content.SharedPreferences;
/** The active catalogue is supplied only by the signed-in station; no legacy restore or import fallback. */
final class MobileWebsiteSources {
    static boolean websiteOnly(){return true;}
    static void account(MainActivity a){CloudTvMobilePanel.show(a);}
    static boolean allowed(Cms.Site s){return s!=null&&(CloudTvManagedSites.csp(s)||HttpT4Engine.eligible(s)||((s.type==0||s.type==1)&&s.supported()));}
    private static String scope(MainActivity a){try{return a.privateMode?"":CloudTvSession.get(a).owner();}catch(Exception noSession){return "";}}
    private static SharedPreferences state(MainActivity a){return a.getSharedPreferences("cloudtv_mobile_selection",0);}
    static String selected(MainActivity a){String k=scope(a);return k.isEmpty()?"":state(a).getString(k,"");}
    static boolean valid(MainActivity a,Cms.Site site){return !a.privateMode&&a.config!=null&&a.config.sites.contains(site)&&allowed(site);}
    static void install(MainActivity a,String owner,long gen,Cms.Config cfg,String label){
        if(a.privateMode||!owner.equals(scope(a))||gen!=CloudTvSession.get(a).generation())return;
        String prior=selected(a),next="";if(cfg!=null){cfg.depots=new org.json.JSONArray();for(Cms.Site s:cfg.sites){CloudTvManagedSites.remember(owner,s,gen);if(allowed(s)&&(next.isEmpty()||s.key.equals(prior)))next=s.key;}}
        if(!prior.equals(next))state(a).edit().putString(owner,next).apply();
        boolean changed=a.config!=null && (cfg==null||!java.util.Objects.equals(a.config.raw,cfg.raw));
        a.config=cfg;a.configOrigin="";a.cloudCatalogLabel=label;
        if(changed){if(a.player!=null&&a.cloudPlayingManaged&&!CloudTvManagedSites.playable(a,a.cloudPlayingSite))a.releasePlayer();a.closeEngines();}
    }
    static void choose(MainActivity a){
        String owner=scope(a);if(owner.isEmpty()){account(a);return;}
        long gen=CloudTvSession.get(a).generation();Cms.Config cfg=a.config;
        if(cfg==null||cfg.sites.isEmpty()){a.toast(a.cloudCatalogLabel.isEmpty()?"尚无可用缓存，连接网站后可重试":a.cloudCatalogLabel);account(a);return;}
        String[] names=new String[cfg.sites.size()];int current=-1;String selected=selected(a);
        for(int i=0;i<names.length;i++){Cms.Site s=cfg.sites.get(i);names[i]=s.name+(allowed(s)?"":"（本设备不支持）");if(s.key.equals(selected))current=i;}
        new MobileWebsiteDialog(a).setTitle("网站线路"+(a.cloudCatalogLabel.isEmpty()?"":" · "+a.cloudCatalogLabel))
            .setSingleChoiceItems(names,current,(d,i)->{if(!owner.equals(scope(a))||gen!=CloudTvSession.get(a).generation()||a.config!=cfg){d.dismiss();return;}
                Cms.Site site=cfg.sites.get(i);if(!allowed(site)){a.toast("本设备不支持此线路");return;}
                state(a).edit().putString(owner,site.key).apply();d.dismiss();a.back.clear();a.open(new MainActivity.Screen(()->a.contentHome(site)),false);
            }).setNegativeButton("关闭",null).show();
    }
}
