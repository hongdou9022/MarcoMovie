package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import java.util.*;

final class FavoritesScreen {
    final MainActivity a;

    static final class CardLayout {
        final int columns;
        final int posterWidthPx;
        final int posterHeightPx;
        final int cardPadHPx;
        final int cellMarginHPx;

        CardLayout(
                int columns,
                int posterWidthPx,
                int posterHeightPx,
                int cardPadHPx,
                int cellMarginHPx) {
            this.columns = columns;
            this.posterWidthPx = posterWidthPx;
            this.posterHeightPx = posterHeightPx;
            this.cardPadHPx = cardPadHPx;
            this.cellMarginHPx = cellMarginHPx;
        }
    }

    /**
     * Pure-JVM responsive grid calculator ensuring total row width never overflows at 100%, 110%,
     * or 120% UI_SCALE_PERCENT across 720p/1080p/4K displays.
     */
    static CardLayout computeCardLayout(
            int windowWidthPx, float density, int bodyHorizontalPadPx, int requestedColumns) {
        float safeDensity = Math.max(0.5f, density);
        int availPx = Math.max(1, windowWidthPx - Math.max(0, bodyHorizontalPadPx));
        int columns = Math.max(4, Math.min(6, requestedColumns));
        int minCellPx = Math.round(122f * safeDensity);
        while (columns > 4 && (availPx / columns) < minCellPx) {
            columns--;
        }
        int cellMarginH = Math.max(1, Math.round(5f * safeDensity));
        int cardPadH = Math.max(1, Math.round(5f * safeDensity));
        int posterWPx = Math.max(1, (availPx / columns) - cellMarginH * 2 - cardPadH * 2);
        int posterHPx = Math.round(posterWPx * 1.5f);
        return new CardLayout(columns, posterWPx, posterHPx, cardPadH, cellMarginH);
    }

    FavoritesScreen(MainActivity a) {
        this.a = a;
    }

    /** Bind artwork only after the card enters the visible viewport. */
    static void posterWhenVisible(
            final MainActivity a, final String address, final ImageView image) {
        posterWhenVisible(a, address, "", "", image);
    }

    static void posterWhenVisible(
            final MainActivity a,
            final String address,
            final String site,
            final String id,
            final ImageView image) {
        if ((address == null || address.isEmpty()) && !LibraryPoster.managed(a, site, id)) return;
        final class VisiblePoster
                implements View.OnAttachStateChangeListener,
                        ViewTreeObserver.OnGlobalLayoutListener,
                        ViewTreeObserver.OnScrollChangedListener {
            ViewTreeObserver observer;
            boolean loaded;
            final android.graphics.Rect bounds = new android.graphics.Rect();

            void check() {
                if (loaded
                        || !image.isShown()
                        || image.getWindowVisibility() != View.VISIBLE
                        || !image.getGlobalVisibleRect(bounds)
                        || bounds.isEmpty()) return;
                loaded = true;
                detach();
                image.removeOnAttachStateChangeListener(this);
                if (address != null && !address.isEmpty()) a.poster(address, image);
                else LibraryPoster.load(a, site, id, image);
                LibraryPoster.fallback(
                        a,
                        site,
                        id,
                        image,
                        () -> image.getDrawable() == null,
                        image::setImageBitmap);
            }

            void detach() {
                if (observer != null && observer.isAlive()) {
                    observer.removeOnGlobalLayoutListener(this);
                    observer.removeOnScrollChangedListener(this);
                }
                observer = null;
            }

            public void onViewAttachedToWindow(View v) {
                if (loaded) return;
                observer = v.getViewTreeObserver();
                observer.addOnGlobalLayoutListener(this);
                observer.addOnScrollChangedListener(this);
                v.post(this::check);
            }

            public void onViewDetachedFromWindow(View v) {
                detach();
            }

            public void onGlobalLayout() {
                check();
            }

            public void onScrollChanged() {
                check();
            }
        }
        VisiblePoster listener = new VisiblePoster();
        image.addOnAttachStateChangeListener(listener);
        if (image.isAttachedToWindow()) listener.onViewAttachedToWindow(image);
    }

    void show() {
        ViewingLibrary.foreground(a);
        a.renderPage("", "");
        a.current.favoritesChanged = a.libraryRows(this::renderRows);
        renderRows();
    }

    private void renderRows() {
        int padHPx = a.dp(48);
        a.body.setPadding(padHPx, a.dp(24), padHPx, a.dp(36));
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);

        final FavoriteRemoval action = new FavoriteRemoval(a);
        List<Favorites.Entry> entries = Favorites.read(action.shown.visible);
        LinearLayout header = a.row();
        header.setTag("favorites-modern-header");
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);

        TextView heading = a.text("我的收藏", 28, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView countPill = a.text(entries.size() + " / " + Favorites.LIMIT, 12, 0xccebebf5);
        countPill.setTypeface(null, Typeface.BOLD);
        countPill.setSingleLine(true);
        countPill.setEllipsize(TextUtils.TruncateAt.END);
        countPill.setMaxWidth(Math.round(a.windowWidth() * 0.18f));
        countPill.setPadding(a.dp(12), a.dp(5), a.dp(12), a.dp(5));
        countPill.setBackground(TvV17Surface.rounded(0x22ffffff, a.dp(999), 0, 0));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = a.dp(14);
        header.addView(countPill, pillLp);

        Button backBtn = a.navButton("‹ 返回", "favorites-back", a::onBackPressed);
        backBtn.setMinHeight(a.dp(44));
        backBtn.setMinimumHeight(a.dp(44));
        backBtn.setPadding(a.dp(16), 0, a.dp(16), 0);
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-2, -2);
        backLp.leftMargin = a.dp(a.privateMode ? 10 : 0);
        header.addView(backBtn, backLp);
        a.body.addView(header, new LinearLayout.LayoutParams(-1, -2));
        a.gap(a.body, 14);

        if (entries.isEmpty()) {
            a.paragraph("点播时，打开「更多 → 剧集与时间」，选择「加入收藏」。");
            return;
        }
        TextView summary =
                a.text(entries.size() + " 部收藏 · 确认打开影片，长按确认或按菜单键管理", 13, TvV17Theme.MUTED);
        a.body.addView(summary, new LinearLayout.LayoutParams(-1, -2));
        a.gap(a.body, 14);

        float scaledDensity = a.dp(100) / 100f;
        CardLayout layout =
                computeCardLayout(
                        a.windowWidth(),
                        scaledDensity,
                        padHPx * 2,
                        a.prefs.getInt(Prefs.HOME_COLUMNS, 6));
        int columns = layout.columns;
        LinearLayout row = null;
        for (int i = 0; i < entries.size(); i++) {
            Favorites.Entry e = entries.get(i);
            if (i % columns == 0) {
                row = a.row();
                row.setGravity(Gravity.TOP);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                a.body.addView(row);
            }
            LinearLayout card = a.vertical();
            card.setPadding(layout.cardPadHPx, a.dp(5), layout.cardPadHPx, a.dp(8));
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setId(View.generateViewId());
            card.setTag("favorite:" + e.key());
            card.setFocusable(a.isTvDevice());
            card.setFocusableInTouchMode(a.isTvDevice());
            card.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            ImageView poster = new ImageView(a);
            TvV17PosterCard.artwork(a, poster);
            card.addView(
                    poster,
                    new LinearLayout.LayoutParams(layout.posterWidthPx, layout.posterHeightPx));
            posterWhenVisible(a, e.poster, e.site, e.id, poster);
            TextView title = a.text(e.title, 13, TvV17Theme.TEXT);
            title.setTypeface(null, Typeface.BOLD);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(0, a.dp(9), 0, 0);
            card.addView(title, new LinearLayout.LayoutParams(-1, a.dp(30)));
            card.setOnClickListener(v -> open(e));
            card.setOnLongClickListener(
                    v -> {
                        manage(e, action);
                        return true;
                    });
            a.pressFeedback(card);
            card.setOnKeyListener(
                    (v, key, event) -> {
                        if (key == KeyEvent.KEYCODE_MENU) {
                            if (event.getAction() == KeyEvent.ACTION_UP) manage(e, action);
                            return true;
                        }
                        return false;
                    });
            if (a.isTvDevice()) {
                TvV17PosterCard.focus(a, card, title, false, 12);
            }
            card.setOnFocusChangeListener(
                    (v, f) -> {
                        if (a.isTvDevice()) {
                            TvV17PosterCard.focus(a, card, title, f, 12);
                        } else {
                            FocusMotion.style(
                                    a,
                                    card,
                                    f,
                                    0,
                                    TvV17Theme.SURFACE_CARD,
                                    16,
                                    MainActivity.WHITE,
                                    MainActivity.WHITE,
                                    true,
                                    1.035f);
                        }
                    });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
            size.setMargins(layout.cellMarginHPx, a.dp(5), layout.cellMarginHPx, a.dp(16));
            row.addView(card, size);
            if (i == 0) {
                a.tvInitialFocus = card;
                if (a.current != null && a.current.focus == null) {
                    a.ui.post(card::requestFocus);
                }
            }
        }
        if (row != null)
            for (int i = entries.size() % columns; i > 0 && i < columns; i++) {
                LinearLayout.LayoutParams blank = new LinearLayout.LayoutParams(0, 1, 1);
                blank.setMargins(layout.cellMarginHPx, a.dp(5), layout.cellMarginHPx, a.dp(16));
                row.addView(new View(a), blank);
            }
    }

    void open(Favorites.Entry e) {
        if (ViewingLibrary.recoverFavorite(a, e)) return;
        if (a.isTvDevice()
                && a.multiSourceStore != null
                && a.configStore != null
                && !a.privateMode) {
            TvMultiSourceStore.State msState = a.multiSourceStore.readState();
            if (msState.initialized) {
                ConfigLibrary lib = ConfigLibrary.forWebsiteClient(a.configStore.directory);
                TvMultiSourceStore.SiteResolution res =
                        a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib);
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED
                        && res.activeSite != null
                        && a.available(res.activeSite)) {
                    a.openListing(res.activeSite, e.video());
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION
                        && res.subscription != null) {
                    final TvMultiSourceStore.SubscriptionRecord sub = res.subscription;
                    final String targetStableKey = res.stableSiteKey;
                    new AppDialog.Builder(a)
                            .setTitle("「" + sub.name + "」当前已停用")
                            .setMessage("这条收藏来自已停用的订阅源「" + sub.name + "」。可重新启用来源并打开，或选择其他来源搜索。")
                            .setPositiveButton(
                                    "启用来源",
                                    (d, w) -> {
                                        try {
                                            a.multiSourceStore.setSubscriptionEnabled(sub.id, true);
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built, false, 0, 0, "已重新启用「" + sub.name + "」");
                                            if (a.config != null) {
                                                for (Cms.Site s : a.config.sites) {
                                                    if (s != null
                                                            && targetStableKey.equals(s.key)
                                                            && a.available(s)) {
                                                        a.openListing(s, e.video());
                                                        return;
                                                    }
                                                }
                                            }
                                        } catch (Exception err) {
                                            a.notice("启用来源失败：" + a.message(err));
                                        }
                                    })
                            .setNeutralButton(
                                    "选择其他来源",
                                    (d, w) -> {
                                        if (e.title != null && !e.title.trim().isEmpty()) {
                                            a.openSearch(e.title);
                                        }
                                    })
                            .setNegativeButton("保留收藏", null)
                            .show();
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE
                        && res.subscription != null) {
                    final TvMultiSourceStore.SubscriptionRecord sub = res.subscription;
                    final String rawKey = res.rawSiteKey;
                    final String targetStableKey = res.stableSiteKey;
                    new AppDialog.Builder(a)
                            .setTitle("线路「" + res.siteName + "」已停用")
                            .setMessage("该收藏对应的线路已单独停用。可重新启用并打开，或从其他来源搜索。")
                            .setPositiveButton(
                                    "启用线路",
                                    (d, w) -> {
                                        try {
                                            a.multiSourceStore.setSiteDisabled(
                                                    sub.id, rawKey, false);
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built, false, 0, 0, "");
                                            if (a.config != null) {
                                                for (Cms.Site s : a.config.sites) {
                                                    if (s != null
                                                            && targetStableKey.equals(s.key)
                                                            && a.available(s)) {
                                                        a.openListing(s, e.video());
                                                        return;
                                                    }
                                                }
                                            }
                                        } catch (Exception err) {
                                            a.notice("启用线路失败：" + a.message(err));
                                        }
                                    })
                            .setNeutralButton(
                                    "选择其他来源",
                                    (d, w) -> {
                                        if (e.title != null && !e.title.trim().isEmpty()) {
                                            a.openSearch(e.title);
                                        }
                                    })
                            .setNegativeButton("保留收藏", null)
                            .show();
                    return;
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS
                        && !res.candidates.isEmpty()) {
                    String[] labels = new String[res.candidates.size()];
                    for (int i = 0; i < res.candidates.size(); i++) {
                        TvMultiSourceStore.SiteResolution.Candidate c = res.candidates.get(i);
                        labels[i] =
                                c.subscription.name
                                        + " · "
                                        + c.siteName
                                        + (c.subscription.enabled ? "" : "（已停用）");
                    }
                    new AppDialog.Builder(a)
                            .setTitle("选择该收藏的来源")
                            .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
                            .setItems(
                                    labels,
                                    (d, idx) -> {
                                        TvMultiSourceStore.SiteResolution.Candidate pick =
                                                res.candidates.get(idx);
                                        try {
                                            if (!pick.subscription.enabled) {
                                                a.multiSourceStore.setSubscriptionEnabled(
                                                        pick.subscription.id, true);
                                            }
                                            if (pick.siteDisabled) {
                                                a.multiSourceStore.setSiteDisabled(
                                                        pick.subscription.id,
                                                        pick.rawSiteKey,
                                                        false);
                                            }
                                            TvMultiSourceStore.EffectiveBuild built =
                                                    a.multiSourceStore.buildEffectiveConfig(
                                                            lib,
                                                            a.prefs.getString(
                                                                    Prefs.PREFERRED_SITE, ""),
                                                            (cfg, st) ->
                                                                    SourceController.available(
                                                                            a, cfg, st));
                                            a.applyMultiSourceEffectiveBuild(
                                                    built, false, 0, 0, "");
                                            if (a.config != null) {
                                                for (Cms.Site s : a.config.sites) {
                                                    if (s != null
                                                            && pick.stableSiteKey.equals(s.key)
                                                            && a.available(s)) {
                                                        a.openListing(s, e.video());
                                                        return;
                                                    }
                                                }
                                            }
                                        } catch (Exception err) {
                                            a.notice("打开来源失败：" + a.message(err));
                                        }
                                    })
                            .setNegativeButton("保留收藏", null)
                            .show();
                    return;
                }
            }
        }
        Cms.Site found = null;
        if (a.config != null)
            for (Cms.Site s : a.config.sites)
                if (CloudTvManagedSites.matchesStored(s, e.site)) found = s;
        if (found == null || !a.available(found)) {
            if (a.config != null && e.title != null && !e.title.trim().isEmpty()) {
                if (!a.isTvDevice()) {
                    a.toast("原片源不在当前订阅中，已自动全网搜索该影片");
                    a.openSearch(e.title);
                } else {
                    new AppDialog.Builder(a)
                            .setTitle("原片源不在当前订阅中")
                            .setMessage("这条收藏来自其他设备或旧订阅源，是否在当前片库中全网搜索「" + e.title + "」？")
                            .setPositiveButton("全网搜索", (d, w) -> a.openSearch(e.title))
                            .setNegativeButton("保留收藏", null)
                            .show();
                }
                return;
            }
            a.notice("这个收藏的来源暂不可用，收藏仍保留。请检查配置。");
            return;
        }
        Cms.Site selected = found;
        a.openListing(selected, e.video());
    }

    static final class FavoriteRemoval {
        final MainActivity a;
        final android.content.SharedPreferences prefs;
        final TvScopedLibrary.FavoriteSnapshot shown;
        final Object screen;
        final int page;
        final long account;
        final long restoreEpoch;

        FavoriteRemoval(MainActivity a) {
            this.a = a;
            prefs = a.prefs;
            screen = a.current;
            page = a.generation;
            account = CloudTvTvStation.of(a).generation();
            restoreEpoch = WatchHistory.restoreEpoch();
            shown = TvScopedLibrary.favoriteSnapshot(prefs);
        }

        boolean current() {
            return !a.privateMode
                    && a.current == screen
                    && a.generation == page
                    && a.prefs == prefs
                    && account == CloudTvTvStation.of(a).generation()
                    && restoreEpoch == WatchHistory.restoreEpoch()
                    && !a.isFinishing()
                    && !a.isDestroyed();
        }
    }

    static void removeFavorite(FavoriteRemoval action, String site, String id, Runnable reload) {
        if (!action.current()) return;
        MainActivity a = action.a;
        WatchHistory.STORAGE_EXECUTOR.execute(
                () -> {
                    if (!action.current()) return;
                    try {
                        synchronized (a.getSharedPreferences(Prefs.FILE, 0)) {
                            if (!action.current()) return;
                            TvScopedLibrary.FavoriteSnapshot latest =
                                    TvScopedLibrary.favoriteSnapshot(action.prefs);
                            String next =
                                    action.shown.replacedWithSameContent(latest)
                                            ? null
                                            : Favorites.removeShown(
                                                    action.shown.visible, latest.visible, site, id);
                            if (next == null) {
                                a.ui.post(
                                        () -> {
                                            if (!action.current()) return;
                                            a.toast("收藏已变化，请重新选择");
                                            reload.run();
                                        });
                                return;
                            }
                            if (!action.current()) return;
                            if (TvLanRemoval.publicKey(site)) {
                                TvLanRemoval.delete(
                                        a.getSharedPreferences(Prefs.FILE, 0),
                                        true,
                                        java.util.Collections.singleton(site + "\n" + id),
                                        System.currentTimeMillis(),
                                        action::current);
                            } else if (!WorkerPreferences.persist(
                                            action.prefs.edit().putString(Prefs.FAVORITES, next))
                                    || Favorites.contains(
                                            action.prefs.getString(Prefs.FAVORITES, "[]"),
                                            site,
                                            id)) {
                                throw new java.io.IOException();
                            }
                        }
                    } catch (Exception failed) {
                        a.ui.post(
                                () -> {
                                    if (action.current()) a.toast("取消收藏未能保存，请稍后重试");
                                });
                        return;
                    }
                    a.ui.post(
                            () -> {
                                if (!action.current()) return;
                                if (!TvLanRemoval.publicKey(site))
                                    CloudSyncDialog.onFavoriteToggled(a, site, id, false);
                                reload.run();
                            });
                });
    }

    void manage(Favorites.Entry e, FavoriteRemoval action) {
        new AppDialog.Builder(a)
                .setTitle(e.title)
                .setItems(
                        new String[] {
                            "打开影片", ViewingLibrary.pinned(a, e.site, e.id) ? "取消置顶" : "置顶收藏", "取消收藏"
                        },
                        (d, n) -> {
                            if (n == 0) open(e);
                            else if (n == 1) {
                                ViewingLibrary.pin(a, e.site, e.id, a::refresh);
                            } else if (TvLanRemoval.publicKey(e.site)) {
                                new AppDialog.Builder(a)
                                        .setTitle("取消收藏？")
                                        .setMessage("从本机移除此收藏。下次局域网同步也会取消该收藏，不影响网站账号。")
                                        .setNegativeButton("取消", null)
                                        .setPositiveButton(
                                                "移除",
                                                (dialog, which) ->
                                                        removeFavorite(
                                                                action, e.site, e.id, a::refresh))
                                        .show();
                            } else removeFavorite(action, e.site, e.id, a::refresh);
                        })
                .setNegativeButton("返回", null)
                .show();
    }
}
