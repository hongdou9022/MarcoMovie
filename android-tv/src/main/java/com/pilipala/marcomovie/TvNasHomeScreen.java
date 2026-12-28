package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dedicated Android TV NAS Media Library Home screen supporting fnOS ({@code trim.media} / 飞牛影视)
 * and Emby servers.
 *
 * <p>Displays a unified poster wall, live "继续观看" (Continue Watching with progress bars), "我的收藏",
 * and per-library horizontal shelves with full-grid browse, while keeping {@code current.home =
 * true} so double-pressing MENU anywhere switches seamlessly between NAS and Marco.
 */
final class TvNasHomeScreen {
    private static final int TEXT_PRIMARY = 0xfff5f5f7;
    private static final int TEXT_SECONDARY = 0xc8d7e0ec;
    private static final int TEXT_MUTED = 0x99aeb8c7;
    private static final int BG_CARD = 0x1effffff;

    private final MainActivity a;
    private int ticket;
    private final int artworkScope;
    private final java.util.concurrent.atomic.AtomicInteger loadSerial =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private LinearLayout contentContainer;
    private TextView statusTv;
    private Button serverBtn;
    private Cms.Site activeSite;

    TvNasHomeScreen(MainActivity activity) {
        this.a = activity;
        this.artworkScope = ImageLoader.newScope();
    }

    private boolean alive() {
        return ticket == a.generation && !a.isFinishing();
    }

    void show() {
        a.renderPage("", "", false);
        this.ticket = a.generation;
        if (a.current != null) {
            a.current.home = true;
            a.current.retainedHome = null;
        }
        activeSite = TvNasWorkspace.resolveActiveNasSite(a);

        LinearLayout root = a.vertical();
        root.setTag("tv-nas-home-screen");
        root.setPadding(a.dp(28), a.dp(16), a.dp(28), a.dp(24));
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // 1. Top Navigation Bar
        LinearLayout topBar = a.row();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);

        TextView brand = a.text("NAS 媒体库", 22f, TEXT_PRIMARY);
        brand.setTypeface(null, Typeface.BOLD);
        topBar.addView(brand, new LinearLayout.LayoutParams(-2, -2));

        String serverLabel = activeSite != null ? (activeSite.name + " ▾") : "未连接 NAS · 点击添加";
        serverBtn = makeTopPill(serverLabel, "nas-home-server", this::chooseNasServer);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        sbLp.leftMargin = a.dp(14);
        topBar.addView(serverBtn, sbLp);

        Button searchBtn = makeTopPill("搜索", "nas-home-search", this::openNasSearch);
        TvUiIcon.attach(a, searchBtn, TvUiIcon.Kind.SEARCH, 13, 6);
        LinearLayout.LayoutParams seLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        seLp.leftMargin = a.dp(8);
        topBar.addView(searchBtn, seLp);

        Button refreshBtn = makeTopPill("刷新", "nas-home-refresh", this::loadContent);
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        rfLp.leftMargin = a.dp(8);
        topBar.addView(refreshBtn, rfLp);

        Button addFnosBtn =
                makeTopPill(
                        "+ 飞牛影视",
                        "nas-home-add-fnos",
                        () ->
                                TvFnosConnectDialog.show(
                                        a,
                                        null,
                                        saved -> {
                                            if (saved != null) {
                                                TvNasWorkspace.enterNasMode(a, saved.toSite());
                                            }
                                        }));
        LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(-2, a.dp(36));
        afLp.leftMargin = a.dp(8);
        topBar.addView(addFnosBtn, afLp);

        View spacer = new View(a);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView hintPill = a.text("双击菜单键切换 NAS / Marco", 11.5f, TEXT_MUTED);
        hintPill.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setCornerRadius(a.dp(14));
        hintBg.setColor(0x18ffffff);
        hintPill.setBackground(hintBg);
        LinearLayout.LayoutParams hpLp = new LinearLayout.LayoutParams(-2, -2);
        hpLp.rightMargin = a.dp(10);
        topBar.addView(hintPill, hpLp);

        Button toMarcoBtn =
                makeTopPill(
                        "切回 Marco", "nas-home-to-marco", () -> TvNasWorkspace.enterMarcoMode(a));
        topBar.addView(toMarcoBtn, new LinearLayout.LayoutParams(-2, a.dp(36)));

        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        // 2. Content Body (outer TvScrollView is managed by MainActivity.renderPage)
        contentContainer = a.vertical();
        contentContainer.setClipChildren(false);
        contentContainer.setClipToPadding(false);
        contentContainer.setPadding(0, a.dp(16), 0, a.dp(24));

        statusTv = a.text("正在加载 NAS 媒体库…", 13.5f, TEXT_SECONDARY);
        contentContainer.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        root.addView(contentContainer, new LinearLayout.LayoutParams(-1, -2));

        a.body.removeAllViews();
        a.body.setPadding(0, 0, 0, 0);
        a.body.addView(root, new LinearLayout.LayoutParams(-1, -2));

        loadContent();
        serverBtn.post(serverBtn::requestFocus);
    }

    private void openNasSearch() {
        if (activeSite == null) {
            a.toast("请先连接飞牛影视或 Emby");
            return;
        }
        a.openSiteSearch(activeSite, "");
    }

    private void chooseNasServer() {
        final List<Cms.Site> all = TvNasWorkspace.collectAllNasSites(a);
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        for (final Cms.Site s : all) {
            boolean cur = activeSite != null && s.key.equals(activeSite.key);
            String prefix = FnosAccounts.isFnosApi(s.api) ? "飞牛 · " : "Emby · ";
            String name = s.name != null && !s.name.isEmpty() ? s.name : prefix;
            labels.add((cur ? "● " : "") + name);
            actions.add(
                    () -> {
                        TvNasWorkspace.setActiveNasSiteKey(a, s.key);
                        activeSite = s;
                        if (serverBtn != null) serverBtn.setText(s.name + " ▾");
                        loadContent();
                    });
        }
        if (activeSite != null && FnosAccounts.isFnosApi(activeSite.api)) {
            final FnosAccounts.Account curAcct = FnosAccounts.getByApi(a, activeSite.api);
            if (curAcct != null) {
                labels.add("⚙ 编辑当前飞牛影视配置");
                actions.add(
                        () ->
                                TvFnosConnectDialog.show(
                                        a,
                                        curAcct,
                                        saved -> {
                                            if (saved != null) {
                                                TvNasWorkspace.enterNasMode(a, saved.toSite());
                                            } else {
                                                TvNasWorkspace.enterNasMode(a, null);
                                            }
                                        }));
            }
        }
        labels.add("+ 添加飞牛影视 (fnOS)");
        actions.add(
                () ->
                        TvFnosConnectDialog.show(
                                a,
                                null,
                                saved -> {
                                    if (saved != null) {
                                        TvNasWorkspace.enterNasMode(a, saved.toSite());
                                    }
                                }));
        labels.add("+ 连接 Emby 媒体库");
        actions.add(
                () ->
                        TvEmbyConnectDialog.show(
                                a,
                                null,
                                saved -> {
                                    if (saved != null) {
                                        TvNasWorkspace.enterNasMode(a, saved);
                                    }
                                }));
        labels.add("⇄ 切换资源库（NAS / Marco）");
        actions.add(() -> TvNasWorkspace.showLibraryModeChooser(a));

        new AppDialog.Builder(a)
                .setTitle("选择或管理 NAS 服务")
                .wrapChoices()
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("取消", null)
                .show();
    }

    private void loadContent() {
        if (!alive()) return;
        final int reqSerial = loadSerial.incrementAndGet();
        contentContainer.removeAllViews();
        if (activeSite == null) {
            renderEmptyConnectPrompt();
            return;
        }
        statusTv = a.text("正在同步「" + activeSite.name + "」海报墙与观看记录…", 13.5f, TEXT_SECONDARY);
        contentContainer.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        final Cms.Site targetSite = activeSite;
        if (FnosAccounts.isFnosApi(targetSite.api)) {
            loadFnosDashboard(targetSite, reqSerial);
        } else {
            loadGenericNasDashboard(targetSite, reqSerial);
        }
    }

    private void renderEmptyConnectPrompt() {
        LinearLayout box = a.vertical();
        box.setPadding(a.dp(24), a.dp(28), a.dp(24), a.dp(28));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(18));
        bg.setColor(0x16ffffff);
        box.setBackground(bg);

        TextView title = a.text("尚未连接任何 NAS 媒体库", 19f, TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView desc =
                a.text(
                        "支持直接接入飞牛影视（fnOS 自带影视服务，默认端口 5666）或 Emby，自动同步海报墙、剧集季集与播放续播记录。",
                        13.5f,
                        TEXT_SECONDARY);
        desc.setLineSpacing(a.dp(3), 1.15f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = a.dp(8);
        dlp.bottomMargin = a.dp(18);
        box.addView(desc, dlp);

        LinearLayout row = a.row();
        Button addFnos =
                makeTopPill(
                        "立即连接飞牛影视 (fnOS)",
                        "nas-empty-add-fnos",
                        () ->
                                TvFnosConnectDialog.show(
                                        a,
                                        null,
                                        saved -> {
                                            if (saved != null) {
                                                TvNasWorkspace.enterNasMode(a, saved.toSite());
                                            }
                                        }));
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(-2, a.dp(42));
        b1.rightMargin = a.dp(12);
        row.addView(addFnos, b1);

        Button addEmby =
                makeTopPill(
                        "连接 Emby",
                        "nas-empty-add-emby",
                        () ->
                                TvEmbyConnectDialog.show(
                                        a,
                                        null,
                                        saved -> {
                                            if (saved != null) {
                                                TvNasWorkspace.enterNasMode(a, saved);
                                            }
                                        }));
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(-2, a.dp(42));
        b2.rightMargin = a.dp(12);
        row.addView(addEmby, b2);

        Button backMarco =
                makeTopPill(
                        "返回 Marco 资源库",
                        "nas-empty-back-marco",
                        () -> TvNasWorkspace.enterMarcoMode(a));
        row.addView(backMarco, new LinearLayout.LayoutParams(-2, a.dp(42)));

        box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        contentContainer.addView(box, new LinearLayout.LayoutParams(-1, -2));
        addFnos.post(addFnos::requestFocus);
    }

    private static final class FnosDashboardData {
        final FnosAccounts.Account account;
        final List<FnosClient.MediaItem> continueWatching;
        final List<FnosClient.MediaItem> favorites;
        final List<FnosClient.MediaDb> libraries;
        final Map<String, List<FnosClient.MediaItem>> libraryPreviews;

        FnosDashboardData(
                FnosAccounts.Account account,
                List<FnosClient.MediaItem> continueWatching,
                List<FnosClient.MediaItem> favorites,
                List<FnosClient.MediaDb> libraries,
                Map<String, List<FnosClient.MediaItem>> libraryPreviews) {
            this.account = account;
            this.continueWatching = continueWatching;
            this.favorites = favorites;
            this.libraries = libraries;
            this.libraryPreviews = libraryPreviews;
        }
    }

    private void loadFnosDashboard(final Cms.Site site, final int reqSerial) {
        a.worker.execute(
                () -> {
                    try {
                        FnosAccounts.Account acct = FnosAccounts.getByApi(a, site.api);
                        if (acct == null) throw new java.io.IOException("飞牛影视配置不存在");
                        if (acct.baseUrl.isEmpty() && !acct.fnId.isEmpty()) {
                            acct.baseUrl = FnosClient.fnIdRelayBaseUrl(acct.fnId);
                        }
                        if (acct.token.isEmpty()
                                && !acct.username.isEmpty()
                                && !acct.password.isEmpty()) {
                            if (!acct.fnId.isEmpty()) {
                                FnosClient.LoginSession sess =
                                        FnosClient.loginFnId(
                                                acct.fnId, acct.username, acct.password);
                                acct.baseUrl = sess.baseUrl;
                                acct.token = sess.token;
                                FnosAccounts.save(a, acct);
                            } else {
                                acct.token =
                                        FnosClient.login(
                                                acct.baseUrl, acct.username, acct.password);
                                FnosAccounts.updateToken(a, acct.id, acct.token);
                            }
                        }
                        List<FnosClient.MediaDb> dbs;
                        try {
                            dbs = FnosClient.listMediaDbs(acct.baseUrl, acct.token);
                        } catch (FnosClient.AuthExpiredException expired) {
                            if (acct.username.isEmpty() || acct.password.isEmpty()) throw expired;
                            if (!acct.fnId.isEmpty()) {
                                FnosClient.LoginSession sess =
                                        FnosClient.loginFnId(
                                                acct.fnId, acct.username, acct.password);
                                acct.baseUrl = sess.baseUrl;
                                acct.token = sess.token;
                                FnosAccounts.save(a, acct);
                            } else {
                                acct.token =
                                        FnosClient.login(
                                                acct.baseUrl, acct.username, acct.password);
                                FnosAccounts.updateToken(a, acct.id, acct.token);
                            }
                            dbs = FnosClient.listMediaDbs(acct.baseUrl, acct.token);
                        }
                        List<FnosClient.MediaItem> cw = Collections.emptyList();
                        try {
                            cw = FnosClient.listContinueWatching(acct.baseUrl, acct.token);
                        } catch (Throwable ignored) {
                        }
                        List<FnosClient.MediaItem> favs = Collections.emptyList();
                        try {
                            favs = FnosClient.listFavorites(acct.baseUrl, acct.token, 1, 20);
                        } catch (Throwable ignored) {
                        }
                        Map<String, List<FnosClient.MediaItem>> previews = new LinkedHashMap<>();
                        int maxPreviewLibs = Math.min(dbs.size(), 8);
                        for (int i = 0; i < maxPreviewLibs; i++) {
                            FnosClient.MediaDb db = dbs.get(i);
                            try {
                                FnosClient.ItemPage page =
                                        FnosClient.listItems(
                                                acct.baseUrl,
                                                acct.token,
                                                db.guid,
                                                null,
                                                Arrays.asList("Movie", "TV", "Directory", "Video"),
                                                true,
                                                "create_time",
                                                "DESC",
                                                1,
                                                18);
                                previews.put(db.guid, page.items);
                            } catch (Throwable ignored) {
                                previews.put(db.guid, Collections.emptyList());
                            }
                        }
                        final FnosDashboardData data =
                                new FnosDashboardData(acct, cw, favs, dbs, previews);
                        a.ui.post(
                                () -> {
                                    if (reqSerial == loadSerial.get()) {
                                        renderFnosDashboard(site, data);
                                    }
                                });
                    } catch (final Exception err) {
                        a.ui.post(
                                () -> {
                                    if (reqSerial == loadSerial.get()) {
                                        renderLoadError(site, err);
                                    }
                                });
                    }
                });
    }

    private void renderFnosDashboard(Cms.Site site, FnosDashboardData data) {
        if (!alive()) return;
        contentContainer.removeAllViews();

        // 1. Featured Hero Banner (first Continue Watching item or first library item)
        FnosClient.MediaItem hero = null;
        if (!data.continueWatching.isEmpty()) {
            hero = data.continueWatching.get(0);
        } else {
            for (List<FnosClient.MediaItem> list : data.libraryPreviews.values()) {
                if (list != null && !list.isEmpty()) {
                    hero = list.get(0);
                    break;
                }
            }
        }
        if (hero != null) {
            addHeroBanner(site, data.account, hero);
        }

        // 2. Continue Watching Shelf
        if (!data.continueWatching.isEmpty()) {
            addFnosShelf(
                    site,
                    data.account,
                    "继续观看",
                    FnosEngine.CAT_CONTINUE,
                    data.continueWatching,
                    true);
        }

        // 3. Favorites Shelf
        if (!data.favorites.isEmpty()) {
            addFnosShelf(
                    site, data.account, "我的收藏", FnosEngine.CAT_FAVORITE, data.favorites, false);
        }

        // 4. Media Libraries (with Cover Rail + Per-Library Poster Rows)
        if (!data.libraries.isEmpty()) {
            addLibraryDirectoryRow(site, data.account, data.libraries);
            for (FnosClient.MediaDb db : data.libraries) {
                List<FnosClient.MediaItem> items = data.libraryPreviews.get(db.guid);
                if (items != null && !items.isEmpty()) {
                    addFnosShelf(site, data.account, db.title, db.guid, items, false);
                }
            }
        } else if (data.continueWatching.isEmpty()) {
            TextView empty = a.text("当前飞牛影视媒体库暂无内容，请先在飞牛 NAS 后台添加媒体文件夹。", 14f, TEXT_SECONDARY);
            contentContainer.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void addHeroBanner(
            final Cms.Site site, final FnosAccounts.Account acct, final FnosClient.MediaItem item) {
        FrameLayout heroFrame = new FrameLayout(a);
        heroFrame.setClipChildren(true);
        if (Build.VERSION.SDK_INT >= 21) {
            heroFrame.setOutlineProvider(
                    new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View v, Outline outline) {
                            outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), a.dp(18));
                        }
                    });
            heroFrame.setClipToOutline(true);
        }
        GradientDrawable heroBg = new GradientDrawable();
        heroBg.setCornerRadius(a.dp(18));
        heroBg.setColor(0xff141c2b);
        heroFrame.setBackground(heroBg);

        ImageView bgImg = new ImageView(a);
        bgImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroFrame.addView(bgImg, new FrameLayout.LayoutParams(-1, -1));
        String backdropUrl = FnosClient.buildImageUrl(acct.baseUrl, item.backdrop, 1280, acct.id);
        if (!backdropUrl.isEmpty()) {
            ImageLoader.poster(a, backdropUrl, bgImg, true, artworkScope);
        }

        View scrim = new View(a);
        GradientDrawable scrimBg =
                new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {0xee090d14, 0xaa090d14, 0x22090d14});
        scrim.setBackground(scrimBg);
        heroFrame.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout info = a.vertical();
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(a.dp(26), a.dp(18), a.dp(26), a.dp(18));

        String eyebrow = FnosEngine.formatItemBadge(item);
        if (eyebrow.isEmpty()) eyebrow = acct.displayName();
        TextView eyebrowTv = a.text(eyebrow, 12f, 0xff93c5fd);
        eyebrowTv.setTypeface(null, Typeface.BOLD);
        info.addView(eyebrowTv, new LinearLayout.LayoutParams(-2, -2));

        TextView titleTv = a.text(item.displayTitle(), 24f, TEXT_PRIMARY);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setMaxLines(1);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = a.dp(4);
        info.addView(titleTv, tlp);

        if (!item.overview.isEmpty()) {
            TextView ov = a.text(item.overview, 12.5f, TEXT_SECONDARY);
            ov.setMaxLines(2);
            ov.setEllipsize(TextUtils.TruncateAt.END);
            ov.setLineSpacing(a.dp(2), 1.12f);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(a.dp(520), -2);
            olp.topMargin = a.dp(6);
            info.addView(ov, olp);
        }

        LinearLayout btns = a.row();
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.topMargin = a.dp(14);
        Button openBtn =
                makeTopPill(
                        item.tsSeconds > 10L ? "▶ 继续观看" : "▶ 立即查看",
                        "nas-hero-open",
                        () -> openFnosItem(site, acct, item));
        btns.addView(openBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));
        info.addView(btns, blp);

        heroFrame.addView(info, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, a.dp(200));
        hlp.bottomMargin = a.dp(18);
        contentContainer.addView(heroFrame, hlp);
    }

    private void addLibraryDirectoryRow(
            final Cms.Site site,
            final FnosAccounts.Account acct,
            final List<FnosClient.MediaDb> libraries) {
        TextView hdr = a.text("媒体库分类", 16.5f, TEXT_PRIMARY);
        hdr.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.bottomMargin = a.dp(8);
        contentContainer.addView(hdr, hlp);

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setClipChildren(false);
        hsv.setClipToPadding(false);
        LinearLayout row = a.row();
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(a.dp(2), a.dp(4), a.dp(16), a.dp(8));

        for (final FnosClient.MediaDb db : libraries) {
            FrameLayout tile = new FrameLayout(a);
            tile.setFocusable(true);
            tile.setFocusableInTouchMode(true);
            tile.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(tile, false);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(14));
            bg.setColor(0xff1a2232);
            bg.setStroke(Math.max(1, a.dp(1)), 0x26ffffff);
            tile.setBackground(bg);

            ImageView cover = new ImageView(a);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            String posterUrl = FnosClient.buildImageUrl(acct.baseUrl, db.poster, 400, acct.id);
            if (!posterUrl.isEmpty()) {
                ImageLoader.poster(a, posterUrl, cover, false, artworkScope);
            }
            View overlay = new View(a);
            overlay.setBackgroundColor(0x88080c14);
            tile.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

            TextView nameTv = a.text(db.title, 15f, TEXT_PRIMARY);
            nameTv.setTypeface(null, Typeface.BOLD);
            nameTv.setGravity(Gravity.CENTER);
            nameTv.setPadding(a.dp(10), 0, a.dp(10), 0);
            tile.addView(nameTv, new FrameLayout.LayoutParams(-1, -1));

            tile.setOnFocusChangeListener(
                    (v, focused) -> {
                        bg.setStroke(
                                focused ? Math.max(2, a.dp(2.5f)) : Math.max(1, a.dp(1)),
                                focused ? TvV17Theme.FOCUS : 0x26ffffff);
                        float sc = focused && !a.reduced ? 1.04f : 1f;
                        tile.animate()
                                .scaleX(sc)
                                .scaleY(sc)
                                .setDuration(a.reduced ? 0 : 120)
                                .start();
                    });
            tile.setOnClickListener(
                    v ->
                            a.open(
                                    new MainActivity.Screen(
                                            () -> a.videos(site, db.guid, db.title, 1, null)),
                                    true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(170), a.dp(92));
            lp.rightMargin = a.dp(12);
            row.addView(tile, lp);
        }

        hsv.addView(row, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.bottomMargin = a.dp(16);
        contentContainer.addView(hsv, slp);
    }

    private void addFnosShelf(
            final Cms.Site site,
            final FnosAccounts.Account acct,
            final String title,
            final String categoryId,
            final List<FnosClient.MediaItem> items,
            final boolean wideProgressCards) {
        LinearLayout head = a.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView hdr = a.text(title, 16.5f, TEXT_PRIMARY);
        hdr.setTypeface(null, Typeface.BOLD);
        head.addView(hdr, new LinearLayout.LayoutParams(0, -2, 1f));

        Button moreBtn =
                makeTopPill(
                        "查看全部 ›",
                        "nas-shelf-more:" + categoryId,
                        () ->
                                a.open(
                                        new MainActivity.Screen(
                                                () -> a.videos(site, categoryId, title, 1, null)),
                                        true));
        head.addView(moreBtn, new LinearLayout.LayoutParams(-2, a.dp(32)));

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.bottomMargin = a.dp(8);
        contentContainer.addView(head, hlp);

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setClipChildren(false);
        hsv.setClipToPadding(false);
        LinearLayout row = a.row();
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(a.dp(2), a.dp(4), a.dp(16), a.dp(10));

        int cardW = a.dp(wideProgressCards ? 210 : 138);
        int imgH = a.dp(wideProgressCards ? 118 : 204);

        for (final FnosClient.MediaItem item : items) {
            LinearLayout card = a.vertical();
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setPadding(a.dp(5), a.dp(5), a.dp(5), a.dp(7));
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setCornerRadius(a.dp(12));
            cardBg.setColor(BG_CARD);
            cardBg.setStroke(Math.max(1, a.dp(1)), 0x1effffff);
            card.setBackground(cardBg);

            FrameLayout artWrap = new FrameLayout(a);
            GradientDrawable artPh = new GradientDrawable();
            artPh.setCornerRadius(a.dp(9));
            artPh.setColor(0xff1b2230);
            artWrap.setBackground(artPh);
            if (Build.VERSION.SDK_INT >= 21) {
                artWrap.setOutlineProvider(
                        new ViewOutlineProvider() {
                            @Override
                            public void getOutline(View v, Outline outline) {
                                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), a.dp(9));
                            }
                        });
                artWrap.setClipToOutline(true);
            }
            ImageView img = new ImageView(a);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artWrap.addView(img, new FrameLayout.LayoutParams(-1, -1));
            String imgPath =
                    wideProgressCards && !item.backdrop.isEmpty() ? item.backdrop : item.poster;
            String imgUrl =
                    FnosClient.buildImageUrl(
                            acct.baseUrl, imgPath, wideProgressCards ? 480 : 360, acct.id);
            if (!imgUrl.isEmpty()) {
                ImageLoader.poster(a, imgUrl, img, false, artworkScope);
            }

            // Progress bar overlay for Continue Watching / partially watched items
            if (item.tsSeconds > 0L && item.durationSeconds > 0L) {
                float pct =
                        Math.max(
                                0.04f,
                                Math.min(
                                        1f, (float) item.tsSeconds / (float) item.durationSeconds));
                FrameLayout barTrack = new FrameLayout(a);
                barTrack.setBackgroundColor(0x88000000);
                View barFill = new View(a);
                barFill.setBackgroundColor(0xff3b82f6);
                barTrack.addView(
                        barFill,
                        new FrameLayout.LayoutParams(
                                Math.max(a.dp(6), Math.round(cardW * pct)), -1));
                FrameLayout.LayoutParams barLp =
                        new FrameLayout.LayoutParams(-1, a.dp(4), Gravity.BOTTOM);
                artWrap.addView(barTrack, barLp);
            }

            card.addView(artWrap, new LinearLayout.LayoutParams(-1, imgH));

            TextView t = a.text(item.displayTitle(), 13f, TEXT_PRIMARY);
            t.setTypeface(null, Typeface.BOLD);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
            tlp.topMargin = a.dp(6);
            card.addView(t, tlp);

            String sub = FnosEngine.formatItemBadge(item);
            if (!sub.isEmpty()) {
                TextView st = a.text(sub, 11f, TEXT_MUTED);
                st.setSingleLine(true);
                st.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(st, new LinearLayout.LayoutParams(-1, -2));
            }

            card.setOnFocusChangeListener(
                    (v, focused) -> {
                        cardBg.setColor(focused ? 0x36ffffff : BG_CARD);
                        cardBg.setStroke(
                                focused ? Math.max(2, a.dp(2)) : Math.max(1, a.dp(1)),
                                focused ? TvV17Theme.FOCUS : 0x1effffff);
                        float sc = focused && !a.reduced ? 1.04f : 1f;
                        card.animate()
                                .scaleX(sc)
                                .scaleY(sc)
                                .setDuration(a.reduced ? 0 : 120)
                                .start();
                    });
            card.setOnClickListener(v -> openFnosItem(site, acct, item));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cardW, -2);
            clp.rightMargin = a.dp(12);
            row.addView(card, clp);
        }

        hsv.addView(row, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.bottomMargin = a.dp(18);
        contentContainer.addView(hsv, slp);
    }

    private void openFnosItem(Cms.Site site, FnosAccounts.Account acct, FnosClient.MediaItem item) {
        if (item.isFolder()) {
            a.open(
                    new MainActivity.Screen(
                            () ->
                                    a.videos(
                                            site,
                                            FnosEngine.CAT_FOLDER_PREFIX + item.guid,
                                            item.displayTitle(),
                                            1,
                                            null)),
                    true);
            return;
        }
        Cms.Video v = new Cms.Video();
        v.id = item.guid;
        v.title = item.displayTitle();
        v.poster = FnosClient.buildImageUrl(acct.baseUrl, item.poster, 400, acct.id);
        v.remarks = FnosEngine.formatItemBadge(item);
        v.description = item.overview;
        a.openListing(site, v);
    }

    private void loadGenericNasDashboard(final Cms.Site site, final int reqSerial) {
        a.worker.execute(
                () -> {
                    try {
                        SourceEngine eng = a.engine(site);
                        String rawHome = eng.home();
                        List<Cms.Category> categories = Cms.categories(rawHome);
                        Cms.Listing homeList = Cms.listing(rawHome);
                        Cms.Listing recent = Cms.listing(eng.homeVideos());
                        a.ui.post(
                                () -> {
                                    if (reqSerial == loadSerial.get()) {
                                        renderGenericNasDashboard(
                                                site, categories, homeList, recent);
                                    }
                                });
                    } catch (final Exception err) {
                        a.ui.post(
                                () -> {
                                    if (reqSerial == loadSerial.get()) {
                                        renderLoadError(site, err);
                                    }
                                });
                    }
                });
    }

    private void renderGenericNasDashboard(
            Cms.Site site, List<Cms.Category> categories, Cms.Listing home, Cms.Listing recent) {
        if (!alive()) return;
        contentContainer.removeAllViews();
        if (categories != null && !categories.isEmpty()) {
            TextView hdr = a.text("媒体库分类", 16.5f, TEXT_PRIMARY);
            hdr.setTypeface(null, Typeface.BOLD);
            contentContainer.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = a.row();
            row.setPadding(a.dp(2), a.dp(8), a.dp(16), a.dp(14));
            for (final Cms.Category c : categories) {
                Button pill =
                        makeTopPill(
                                c.name,
                                "nas-cat:" + c.id,
                                () ->
                                        a.open(
                                                new MainActivity.Screen(
                                                        () ->
                                                                a.videos(
                                                                        site, c.id, c.name, 1,
                                                                        null)),
                                                true));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(40));
                lp.rightMargin = a.dp(10);
                row.addView(pill, lp);
            }
            hsv.addView(row, new FrameLayout.LayoutParams(-2, -2));
            contentContainer.addView(hsv, new LinearLayout.LayoutParams(-1, -2));
        }

        List<Cms.Video> vids =
                recent != null && recent.videos != null
                        ? recent.videos
                        : (home != null && home.videos != null
                                ? home.videos
                                : Collections.<Cms.Video>emptyList());
        if (!vids.isEmpty()) {
            TextView hdr = a.text("最近添加与推荐", 16.5f, TEXT_PRIMARY);
            hdr.setTypeface(null, Typeface.BOLD);
            contentContainer.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = a.row();
            row.setPadding(a.dp(2), a.dp(8), a.dp(16), a.dp(12));
            for (final Cms.Video v : vids) {
                LinearLayout card = a.vertical();
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                card.setClickable(true);
                card.setPadding(a.dp(5), a.dp(5), a.dp(5), a.dp(7));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(a.dp(12));
                bg.setColor(BG_CARD);
                bg.setStroke(Math.max(1, a.dp(1)), 0x1effffff);
                card.setBackground(bg);

                ImageView img = new ImageView(a);
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                card.addView(img, new LinearLayout.LayoutParams(-1, a.dp(196)));
                if (v.poster != null && !v.poster.isEmpty()) {
                    ImageLoader.poster(a, v.poster, img, false, artworkScope);
                }
                TextView t = a.text(v.title, 13f, TEXT_PRIMARY);
                t.setTypeface(null, Typeface.BOLD);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
                tlp.topMargin = a.dp(6);
                card.addView(t, tlp);

                card.setOnFocusChangeListener(
                        (vw, focused) -> {
                            bg.setStroke(
                                    focused ? Math.max(2, a.dp(2)) : Math.max(1, a.dp(1)),
                                    focused ? TvV17Theme.FOCUS : 0x1effffff);
                        });
                card.setOnClickListener(vw -> a.openListing(site, v));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(136), -2);
                clp.rightMargin = a.dp(12);
                row.addView(card, clp);
            }
            hsv.addView(row, new FrameLayout.LayoutParams(-2, -2));
            contentContainer.addView(hsv, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void renderLoadError(Cms.Site site, Exception err) {
        if (!alive()) return;
        contentContainer.removeAllViews();
        String msg =
                err != null && err.getMessage() != null && !err.getMessage().isEmpty()
                        ? err.getMessage()
                        : "连接 NAS 媒体库失败，请检查网络或重新登录";
        TextView tv = a.text("加载「" + site.name + "」失败：" + msg, 14f, 0xfffca5a5);
        contentContainer.addView(tv, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = a.row();
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = a.dp(14);
        Button retry = makeTopPill("重试", "nas-err-retry", this::loadContent);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(-2, a.dp(38));
        b1.rightMargin = a.dp(10);
        row.addView(retry, b1);

        Button edit =
                makeTopPill(
                        "重新配置连接",
                        "nas-err-config",
                        () -> {
                            if (FnosAccounts.isFnosApi(site.api)) {
                                TvFnosConnectDialog.show(
                                        a,
                                        FnosAccounts.getByApi(a, site.api),
                                        saved ->
                                                TvNasWorkspace.enterNasMode(
                                                        a, saved != null ? saved.toSite() : site));
                            } else {
                                TvEmbyConnectDialog.show(
                                        a,
                                        site,
                                        saved ->
                                                TvNasWorkspace.enterNasMode(
                                                        a, saved != null ? saved : site));
                            }
                        });
        row.addView(edit, new LinearLayout.LayoutParams(-2, a.dp(38)));
        contentContainer.addView(row, rlp);
        retry.post(retry::requestFocus);
    }

    private Button makeTopPill(String label, String tag, Runnable action) {
        Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(12.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(a.dp(14), 0, a.dp(14), 0);
        b.setStateListAnimator(null);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(16));
        bg.setColor(0x24ffffff);
        b.setBackground(bg);
        b.setTextColor(TEXT_PRIMARY);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setOnClickListener(
                v -> {
                    if (alive() && action != null) action.run();
                });
        b.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        bg.setColor(TvV17Theme.FOCUS);
                        b.setTextColor(0xff0b0e14);
                    } else {
                        bg.setColor(0x24ffffff);
                        b.setTextColor(TEXT_PRIMARY);
                    }
                });
        return b;
    }
}
