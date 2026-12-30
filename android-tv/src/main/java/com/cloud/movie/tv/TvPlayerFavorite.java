package com.cloud.movie.tv;

import android.app.Dialog;
import java.io.IOException;

/** One More menu, bound to the playback which opened it. */
final class TvPlayerFavorite implements Runnable, TvScopedFavorite.Changed {
    interface Label {
        void set(String title, String subtitle);
    }

    static final String LOADING = "正在读取收藏…";

    private final PlaybackControls controls;
    private final TvScopedFavorite.Guard owner;
    private Dialog menu;
    private TvScopedFavorite.State shown;

    static TvPlayerFavorite create(PlaybackControls controls) {
        MainActivity a = controls.a;
        Cms.Site site = controls.site;
        Cms.Video video = controls.video;
        if (a.current == null
                || !a.current.player
                || a.playbackControls != controls
                || site == null
                || empty(site.key)
                || empty(site.api)
                || a.miniMode
                || a.privateMode
                || a.isCast()
                || a.isLive()
                || !a.available(site)
                || video == null
                || empty(video.id)
                || empty(video.title)
                || video.id.indexOf('\n') >= 0
                || video.id.indexOf('\r') >= 0) return null;
        // Only offer cards that can be opened again from the current catalogue.
        boolean valid =
                site.key.startsWith("ct@")
                        ? CloudTvManagedSites.managed(a, site)
                        : CloudTvManagedSites.independent(site) && listed(a, site);
        if (!valid) return null;
        return new TvPlayerFavorite(controls);
    }

    private static boolean listed(MainActivity a, Cms.Site site) {
        return a.config != null && a.config.sites != null && a.config.sites.contains(site);
    }

    private static boolean empty(String value) {
        return value == null || value.trim().isEmpty();
    }

    private TvPlayerFavorite(PlaybackControls controls) {
        this.controls = controls;
        MainActivity a = controls.a;
        int session = a.playbackSessionId, resolve = a.playbackResolveSerial;
        Cms.Line line = a.activeLine;
        Cms.Episode episode = a.activeEpisode;
        TvScopedFavorite.Guard source =
                DetailScreen.favoriteGuard(a, controls.site, controls.video);
        owner =
                () -> {
                    source.check();
                    if (a.playbackControls != controls
                            || a.playbackSessionId != session
                            || a.miniMode
                            || a.playbackResolveSerial != resolve
                            || a.activeLine != line
                            || a.activeEpisode != episode
                            || a.isLive()
                            || a.isCast()
                            || (!controls.site.key.startsWith("ct@")
                                    && (!listed(a, controls.site) || !a.available(controls.site))))
                        throw new IOException();
                };
    }

    void bind(Dialog dialog, Label label) {
        menu = dialog;
        MainActivity a = controls.a;
        controls.favoriteSelection.readForMenu(
                () -> {
                    TvScopedFavorite.State state;
                    try {
                        String list;
                        synchronized (a.getSharedPreferences(Prefs.FILE, 0)) {
                            owner.check();
                            list = a.prefs.getString(Prefs.FAVORITES, "[]");
                        }
                        TvScopedFavorite scope =
                                ViewingLibrary.favoriteScope(a, controls.site.key, owner);
                        state =
                                TvScopedFavorite.menuState(
                                        scope, controls.site, controls.video.id, list);
                    } catch (Exception unavailable) {
                        state = TvScopedFavorite.State.UNAVAILABLE;
                    }
                    TvScopedFavorite.State result = state;
                    a.ui.post(
                            () -> {
                                if (!open()) return;
                                try {
                                    owner.check();
                                } catch (Exception stale) {
                                    // An in-place switch can leave this sheet visible. Never
                                    // publish the
                                    // previous episode's result or leave a permanently loading
                                    // action.
                                    shown = TvScopedFavorite.State.UNAVAILABLE;
                                    label.set("收藏暂不可用", "播放或来源已变化，请重新打开菜单");
                                    return;
                                }
                                shown = result;
                                switch (result) {
                                    case ADD:
                                        label.set("加入收藏", "保存到我的收藏");
                                        break;
                                    case REMOVE:
                                        label.set("取消收藏", "保留观看进度");
                                        break;
                                    case CHOOSE:
                                        label.set("加入收藏 · 选择分季", "各季分开保存");
                                        break;
                                    case MANAGE:
                                        label.set("管理分季收藏", "选择要加入或取消的季");
                                        break;
                                    default:
                                        label.set("收藏暂不可用", "请核实来源后重试");
                                }
                            });
                });
    }

    private boolean open() {
        return menu != null && controls.activeDialog == menu && menu.isShowing();
    }

    @Override
    public void run() {
        if (!open()) return;
        try {
            owner.check();
        } catch (Exception stale) {
            menu.dismiss();
            return;
        }
        if (shown == null || shown == TvScopedFavorite.State.UNAVAILABLE) {
            controls.a.toast(shown == null ? "正在读取收藏，请稍后再试" : "收藏暂不可用，请核实来源后重试");
            return;
        }
        menu.dismiss();
        DetailScreen.toggleFavorite(
                controls.a,
                controls.site,
                controls.video,
                controls.favoriteSelection,
                this,
                owner,
                shown);
    }

    @Override
    public boolean canChoose() {
        return controls.activeDialog == null || controls.activeDialog == menu;
    }

    @Override
    public void refresh(boolean selected) {
        controls.a.toast(selected ? "已加入收藏" : "已取消收藏");
    }
}
