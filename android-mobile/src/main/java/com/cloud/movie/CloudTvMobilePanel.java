package com.cloud.movie;
import java.util.concurrent.*;
import org.json.*;

/** CloudTV account and managed library. Never imports the account URL into the manual source library. */
final class CloudTvMobilePanel {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"cloudtv-account");t.setDaemon(true);return t;});
    private static long lastCheck;
    private static final ExecutorService PREFS=Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicLong refreshOrder=new java.util.concurrent.atomic.AtomicLong();
    static void foreground(MainActivity a){refresh(a,false);}
    static void reconnected(MainActivity a){lastCheck=0;refresh(a,false);}
    static void refresh(MainActivity a,boolean force){
        CloudTvSession s=CloudTvSession.get(a);if(a.privateMode||s.username().isEmpty())return;
        long now=android.os.SystemClock.elapsedRealtime();if(!force&&lastCheck!=0&&now-lastCheck<30000)return;lastCheck=now;
        long gen=s.generation(),order=refreshOrder.incrementAndGet();
        new MobileSeries(a).synchronize();
        PREFS.execute(() -> {
            if (a.privateMode || s.generation()!=gen || refreshOrder.get()!=order) return;
            try {
                boolean updated=s.syncMetadata(gen);
                if (updated && s.generation()==gen && !a.privateMode) {
                    a.runOnUiThread(() -> {
                        if (!a.isDestroyed() && !a.isFinishing() && !a.privateMode && s.generation()==gen
                                && a.current!=null && a.current.home && s.metadata().revision>0) a.refresh();
                    });
                }
            } catch (Exception unavailable) {
                if (force) a.runOnUiThread(() -> {
                    if (!a.isDestroyed() && !a.privateMode && s.generation()==gen)
                        a.toast("影视元数据设置未更新，继续使用已有配置");
                });
            }
        });
        PREFS.execute(()->{try{s.assertGeneration(gen);if(!a.privateMode){try{if(s.deviceId().isEmpty())s.verifyIdentity(a);}catch(Exception retry){}s.assertGeneration(gen);new CloudTvPortablePrefs(a).sync();}}catch(Exception ignored){/* independently retried */}});
        IO.execute(()->{try{
            s.assertGeneration(gen);if(a.privateMode)return;CloudTvManagedCatalog.Snapshot snap=new CloudTvManagedCatalog(a).available();
            Cms.Config cfg=snap.config;
            String label=snap.fromCache?(snap.data.empty()?"此账号暂无已启用线路 · ":"")+snap.data.cacheLabel():snap.data.summary();
            a.runOnUiThread(()->{if(a.isDestroyed()||a.isFinishing()||a.privateMode||s.generation()!=gen||refreshOrder.get()!=order)return;
                boolean same=(cfg==null&&a.config==null)||(cfg!=null&&a.config!=null&&cfg.raw.equals(a.config.raw));
                if(!same||a.cloudCatalogLabel.isEmpty())MobileWebsiteSources.install(a,snap.owner,gen,cfg,label);else a.cloudCatalogLabel=label;
                if(!same&&a.current!=null&&a.current.home)a.refresh();if(force)a.toast(label);
            });
        }catch(Exception failed){a.runOnUiThread(()->{if(a.isFinishing()||a.isDestroyed()||a.privateMode)return;
            boolean denied=failed instanceof CloudTvSnapshot.AccessDenied;
            if(s.username().isEmpty()){MobileAccountSettings.detachSignedOutAsync(a,()->{if(!a.isFinishing()&&!a.isDestroyed()&&s.username().isEmpty())a.recreate();});return;}if(s.generation()==gen&&denied){a.cloudCatalogLabel="网站未授权读取订阅";if(a.player!=null&&a.cloudPlayingManaged)a.releasePlayer();a.config=null;a.closeEngines();a.back.clear();if(a.current!=null)a.open(new MainActivity.Screen(a::home),false);}
            if(failed instanceof CloudTvSnapshot.Unavailable)a.cloudCatalogLabel=failed.getMessage();if(force)a.toast(denied?"网站未授权读取订阅":failed instanceof CloudTvSnapshot.Unavailable?failed.getMessage():"暂时无法获取订阅，请稍后重试");});}});
    }
    static void openLibrary(MainActivity a) { MobileWebsiteSources.choose(a); }

    static void show(MainActivity a) {
        if (a.privateMode) { a.toast("请先退出隐私空间"); return; }
        MobileAccountPage.open(a);
    }

    static void refreshAccount(MainActivity a, Runnable updated) {
        refresh(a, true);
        // Join the two existing serial queues without blocking the UI or starting a second fetch.
        java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger(2);
        Runnable barrier = () -> {
            if (pending.decrementAndGet() == 0) a.runOnUiThread(updated);
        };
        PREFS.execute(barrier);
        IO.execute(barrier);
    }

    /** Use the currently bound programme, never a browsed line or a resolved stream URL. */
    static void cast(MainActivity a, Cms.Site site, Cms.Video video, Cms.Line line,
            Cms.Episode episode, int position, Runnable dlna) {
        if (a.privateMode) { a.toast("隐私空间已隔离推送和投屏"); return; }
        if (site == null || video == null || line == null || episode == null ||
                !CloudTvManagedSites.managed(a, site)) { dlna.run(); return; }
        String key = CloudTvManagedSites.wireKey(site);
        if (!key.startsWith("ct_") || key.length() <= 3) { dlna.run(); return; }
        final JSONObject page;
        try {
            page = new JSONObject().put("kind", "vod").put("lineId", key.substring(3))
                    .put("vodId", video.id).put("title", video.title).put("groupId", line.name)
                    .put("episodeId", episode.name).put("positionMs", Math.max(0, position));
        } catch (Exception invalid) { a.toast("无法读取当前剧集"); return; }
        long gen = CloudTvSession.get(a).generation();
        MobileBottomSheet.showPicker(a, "推送与投屏", video.title + " · " + episode.name,
                new String[]{"局域网推送", "远程推送", "投屏（DLNA）"}, -1, choice -> {
                    if (a.privateMode || a.isFinishing() || a.isDestroyed()
                            || CloudTvSession.get(a).generation() != gen) return;
                    if (choice == 0) MobileTvRemote.sendPage(a, page);
                    else if (choice == 1) MobileTvCloud.send(a, page);
                    else if (choice == 2) dlna.run();
                });
    }
}
