// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.FrameLayout;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;
import com.cloud.movie.DanmuSettingsPanel.DanmuConfig;
import java.io.IOException;
import java.util.List;

/** One inline video layer. Only the account-scoped catalogue and preload survive a player handoff. */
final class MobileInlineDanmu {
    final FrameLayout layer;
    final FrameLayout toggle;
    private final MobileIcons.IconView icon;
    private final MainActivity a;
    private final MobileInlinePlayer owner;
    private final CloudTvSession session;
    private final SharedPreferences prefs;
    private SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private boolean hidden, directLoaded;
    private long account;
    private boolean pip;
    DanmuViewport viewport;
    private DanmakuView view;
    private DanmuSegmentCache cache;
    private CancellationToken customRequest;
    private CancellationToken builtinRequest;
    private float speed;
    // Only a user-initiated request for this episode may show failure feedback.
    private Cms.Episode explicitEnable;
    private boolean notifyFailure;

    MobileInlineDanmu(MainActivity activity, MobileInlinePlayer owner, Runnable onToggle) {
        a = activity;
        this.owner = owner;
        session = CloudTvSession.get(a);
        prefs = a.getSharedPreferences(DanmuSettingsPanel.PREFS_FILE, MainActivity.MODE_PRIVATE);
        layer = new FrameLayout(a);
        toggle = new FrameLayout(a);
        toggle.setTag("inline-danmaku-toggle");
        icon = MobileIcons.create(a, MobileIcons.IC_PLAYER_DANMU, 19f, 0xffffffff);
        icon.setStrokeWidthUnits(2f);
        toggle.addView(icon, new FrameLayout.LayoutParams(a.dp(19), a.dp(19), Gravity.CENTER));
        MobileMotion.bindPress(toggle, 0.92f);
        toggle.setOnClickListener(v -> onToggle.run());
        updateButton(DanmuSettingsPanel.loadConfig(a, false).enabled);
    }

    private void updateButton(boolean enabled) {
        toggle.setSelected(enabled);
        toggle.setContentDescription(enabled ? "关闭弹幕" : "开启弹幕");
        toggle.setBackground(enabled ? a.bg(0x42ffffff, 999) : null);
        icon.setTint(enabled ? 0xffffffff : 0xaaffffff);
    }

    boolean togglePreference(Cms.Episode raw) {
        // Full settings saves also rewrite the source list. Keep disabled origins intact.
        boolean enabled = !toggle.isSelected();
        prefs.edit().putBoolean(DanmuSettingsPanel.KEY_ENABLED, enabled).apply();
        updateButton(enabled);
        explicitEnable = enabled ? raw : null;
        a.toast(enabled ? "正在加载弹幕…" : "已关闭弹幕");
        return enabled;
    }

    void setPip(boolean inPip) {
        pip = inPip;
        if (view != null) view.setPipMode(pip);
    }

    void seekStarted() {
        if (view != null) view.onSeekInitiated();
    }

    void seekSettled(long position) {
        if (view != null) view.onSeekSettled(Math.max(0L, position));
    }

    void syncSpeed(MoviePlayer player) {
        if (view == null) return;
        if (account != session.generation()) {
            release();
            return;
        }
        float current = player.getSpeed();
        if (current > 0f && Math.abs(speed - current) > 0.01f) {
            speed = current;
            view.setPlaySpeed(speed);
        }
    }

    private DanmuConfig config(Cms.Site site) {
        return PlaybackControls.withSubscriptionDanmuServers(
                a, site, DanmuSettingsPanel.loadConfig(a, false));
    }

    void attach(
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode raw,
            Cms.Episode resolved,
            int position) {
        boolean explicit = raw != null && explicitEnable == raw;
        release();
        if (player == null
                || site == null
                || video == null
                || raw == null
                || a.inlinePlayer != owner) return;
        DanmuConfig cfg = config(site);
        updateButton(cfg.enabled);
        if (!cfg.enabled) {
            cancel(site, video, raw);
            return;
        }
        notifyFailure = explicit;
        account = session.generation();
        DanmakuView target =
                new DanmakuView(
                        a,
                        new DanmakuView.Clock() {
                            @Override
                            public int position() {
                                return Math.max(0, player.getCurrentPosition());
                            }

                            @Override
                            public boolean playing() {
                                return player.isPlaying();
                            }
                        });
        view = target;
        target.setTag("danmaku-view");
        target.viewport = viewport;
        target.setPipMode(pip);
        target.applyConfig(cfg);
        layer.addView(target, new FrameLayout.LayoutParams(-1, -1));
        syncSpeed(player);
        // Inline playback may remain mounted while the settings panel changes
        // the filters. Observe the saved changes, never poll preferences on ticks.
        hidden = !MobileDanmuPlayback.visible(cfg);
        settingsListener =
                (preferences, key) -> {
                    if (!DanmuSettingsPanel.KEY_SHOW_SCROLL.equals(key)
                            && !DanmuSettingsPanel.KEY_SHOW_TOP.equals(key)
                            && !DanmuSettingsPanel.KEY_SHOW_BOTTOM.equals(key)
                            && !DanmuSettingsPanel.KEY_BLOCK_RULES.equals(key)
                            && !DanmuSettingsPanel.KEY_TIME_OFFSET_MS.equals(key)) return;
                    if (!active(target, raw)) return;
                    DanmuConfig latest = config(site);
                    boolean wasHidden = hidden;
                    hidden = !MobileDanmuPlayback.visible(latest);
                    target.applyConfig(latest);
                    if (hidden && !wasHidden) {
                        if (cache != null) {
                            a.mobileDanmu.hide(site, video, raw);
                        } else {
                            if (customRequest != null) customRequest.cancel();
                            customRequest = null;
                            a.mobileDanmu.cancel(site, video, raw);
                        }
                    } else if (!hidden && wasHidden && cache == null && !directLoaded) {
                        start(
                                target,
                                player,
                                site,
                                video,
                                line,
                                raw,
                                resolved,
                                latest,
                                Math.max(0, player.getCurrentPosition()));
                    }
                };
        prefs.registerOnSharedPreferenceChangeListener(settingsListener);
        if (hidden) a.mobileDanmu.cancel(site, video, raw);
        else start(target, player, site, video, line, raw, resolved, cfg, position);
    }

    private void start(
            DanmakuView target,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode raw,
            Cms.Episode resolved,
            DanmuConfig cfg,
            int position) {
        if (a.mobileDanmu.bound(site, video, raw)) {
            loadBuiltin(target, player, site, video, line, raw, cfg, position);
            return;
        }
        List<String> urls =
                PlaybackControls.collectResolvedDanmakuUrls(a, site, video, raw, resolved);
        if (!cfg.serverUrls.isEmpty()) a.mobileDanmu.cancel(site, video, raw);
        load(target, player, site, video, line, raw, resolved, cfg, position, urls, 0);
    }

    private boolean active(DanmakuView target, Cms.Episode raw) {
        return view == target
                && !target.closed
                && a.inlinePlayer == owner
                && a.activeEpisode == raw
                && account == session.generation()
                && !a.isFinishing()
                && !a.isDestroyed();
    }

    private void load(
            DanmakuView target,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode raw,
            Cms.Episode resolved,
            DanmuConfig cfg,
            int position,
            List<String> urls,
            int index) {
        if (!active(target, raw)) return;
        if (index < urls.size()) {
            String url = urls.get(index);
            Cms.Episode source = resolved == null ? raw : resolved;
            target.load(
                    url,
                    DanmakuView.sanitizeDanmakuHeaders(url, source.url, source.headers),
                    new DanmakuView.Listener() {
                        private void next() {
                            load(
                                    target, player, site, video, line, raw, resolved, cfg, position,
                                    urls, index + 1);
                        }

                        @Override
                        public void loaded(int count) {
                            if (!active(target, raw)) return;
                            if (count == 0) {
                                next();
                                return;
                            }
                            directLoaded = true;
                            int now = Math.max(0, player.getCurrentPosition());
                            int direct = target.directWindowCount(now);
                            if (cfg.serverUrls.isEmpty()
                                    && direct < MobileDanmuPlayback.DENSE_WINDOW) {
                                loadBuiltin(
                                        target, player, site, video, line, raw, cfg, now, direct);
                            } else {
                                a.mobileDanmu.cancel(site, video, raw);
                            }
                        }

                        @Override
                        public void error(String message) {
                            next();
                        }
                    });
            return;
        }

        if (!cfg.serverUrls.isEmpty()) {
            loadCustom(target, player, site, video, raw, cfg);
            return;
        }
        loadBuiltin(target, player, site, video, line, raw, cfg, position);
    }

    private void loadBuiltin(
            DanmakuView target,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode raw,
            DanmuConfig cfg,
            int position) {
        loadBuiltin(target, player, site, video, line, raw, cfg, position, -1);
    }

    // Keep the direct stream playing during comparison. A failed or poor match
    // must not clear working comments or generate an unavailable message.
    private void loadBuiltin(
            DanmakuView target,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode raw,
            DanmuConfig cfg,
            int position,
            int direct) {
        builtinRequest =
                a.mobileDanmu.attach(
                        site,
                        video,
                        line,
                        raw,
                        position,
                        cfg,
                        (provider, best, failed) -> {
                            if (!active(target, raw)) return;
                            if (direct >= 0
                                    && (best == null
                                            || !a.mobileDanmu.richerThanDirect(
                                                    player.getCurrentPosition(),
                                                    target.timeOffsetMs,
                                                    direct))) return;
                            if (best == null) {
                                unavailable(
                                        target, failed ? "弹幕来源暂不可用，请稍后重试" : "未匹配到本集弹幕，可在全屏下手动匹配");
                            } else {
                                bind(target, player, provider, best);
                                if (direct < 0 && cache != null) {
                                    DanmuSegmentCache attached = cache;
                                    a.mobileDanmu.watch(
                                            attached,
                                            best,
                                            site,
                                            video,
                                            raw,
                                            window ->
                                                    active(target, raw)
                                                            && target.playingWindow(
                                                                    attached, window),
                                            item -> target.switchedTrack());
                                }
                            }
                        });
        if (direct < 0 && builtinRequest == null && active(target, raw))
            unavailable(target, "当前片源没有可用弹幕");
    }

    private void unavailable(DanmakuView target, String message) {
        target.enabled(false);
        toggle.setContentDescription("关闭弹幕，" + message);
        if (notifyFailure && !pip && a.hasWindowFocus()) a.toast(message);
        notifyFailure = false;
    }

    private void loadCustom(
            DanmakuView target,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode raw,
            DanmuConfig cfg) {
        DandanplayProvider provider = cfg.createProvider();
        String rawTitle = video.title == null ? "" : video.title.trim();
        SeasonParser.SeasonMeta season = SeasonParser.parseSeasonMeta(rawTitle);
        String title = EpisodeNameCleaner.cleanSearchTitle(season.baseTitle);
        if (title.isEmpty()) title = rawTitle;
        int number = EpisodeNameCleaner.clean(raw.name, title, 0).episodeNumber;
        DanmuProvider.MatchQuery query =
                new DanmuProvider.MatchQuery(
                        title,
                        raw.name,
                        season.seasonNumber,
                        number,
                        Math.max(0, player.getDuration()) / 1000L);
        CancellationToken token = new CancellationToken();
        customRequest = token;
        a.worker.execute(
                () -> {
                    Candidate match = null;
                    try {
                        List<Candidate> result = provider.matchOrSearch(query, token);
                        if (result != null && !result.isEmpty()) match = result.get(0);
                    } catch (IOException | RuntimeException ignored) {
                        // An unavailable custom service must not interrupt video playback.
                    }
                    if (token.isCancelled()) return;
                    Candidate best = match;
                    a.ui.post(
                            () -> {
                                if (token.isCancelled()
                                        || customRequest != token
                                        || !active(target, raw)) return;
                                customRequest = null;
                                DanmuConfig latest = config(site);
                                if (!PlaybackControls.shouldApplyAsyncMatchResult(cfg, latest))
                                    return;
                                target.applyConfig(latest);
                                if (best == null) unavailable(target, "未取得本集弹幕，请检查自定义服务");
                                else bind(target, player, provider, best);
                            });
                });
    }

    private void bind(
            DanmakuView target, MoviePlayer player, DanmuProvider provider, Candidate best) {
        if (best == null || best.boundEpisodeId.isEmpty()) {
            target.enabled(false);
            return;
        }
        cache = new DanmuSegmentCache(provider);
        target.attachSegmentCache(cache);
        cache.bindSession(best.boundEpisodeId);
        cache.onPlaybackTick(Math.max(0, player.getCurrentPosition()), player.isPlaying());
    }

    boolean playingAutomatic(Cms.Site site, Cms.Video video, Cms.Episode raw) {
        return cache != null && view != null && a.mobileDanmu.keepAutomatic(site, video, raw);
    }

    // Decoder changes and full-screen handoffs may still use the current episode's warm job.
    void release() {
        if (settingsListener != null)
            prefs.unregisterOnSharedPreferenceChangeListener(settingsListener);
        settingsListener = null;
        directLoaded = false;
        explicitEnable = null;
        notifyFailure = false;
        if (customRequest != null) customRequest.cancel();
        customRequest = null;
        if (view != null) {
            view.close();
            layer.removeView(view);
            view = null;
        }
        if (cache != null) cache.close();
        cache = null;
        speed = 0f;
    }

    void cancel(Cms.Site site, Cms.Video video, Cms.Episode raw) {
        release();
        if (builtinRequest != null) builtinRequest.cancel();
        builtinRequest = null;
        a.mobileDanmu.cancel(site, video, raw);
    }
}
