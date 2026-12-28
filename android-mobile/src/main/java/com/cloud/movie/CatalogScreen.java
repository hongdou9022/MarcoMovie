package com.cloud.movie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Category listing, paginated video grid browsing, and watch history management extracted from
 * {@link MainActivity}.
 */
final class CatalogScreen {
    private CatalogScreen() {}

    /** Visible back entry so remote and touch users can always leave a library page. */
    static void addBack(MainActivity a, String tag) {
        if (!a.isTvDevice()) {
            addMobileHeader(a, "返回", null, tag, null);
            return;
        }
        a.body.addView(
                a.navButton("‹ 返回", tag, a::onBackPressed),
                new LinearLayout.LayoutParams(a.dp(82), a.dp(32)));
        a.gap(a.body, 8);
    }

    private static void addMobileHeader(
            MainActivity a, String title, String subtitle, String backTag, Runnable onSearch) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout bar = a.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, a.dp(14));

        FrameLayout backBtn = new FrameLayout(a);
        backBtn.setTag(backTag);
        backBtn.setContentDescription("返回");
        backBtn.setBackground(MobileIcons.insetDisc(a, MobileTheme.subtleBg(a, 999), 36));
        MobileIcons.IconView backIc =
                MobileIcons.create(a, MobileIcons.IC_BACK, 18f, p.textPrimary);
        backIc.setStrokeWidthUnits(2.2f);
        backBtn.addView(backIc, new FrameLayout.LayoutParams(a.dp(18), a.dp(18), Gravity.CENTER));
        MobileMotion.bindPress(backBtn, 0.90f);
        backBtn.setOnClickListener(v -> a.onBackPressed());
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(a.dp(48), a.dp(48));
        bLp.rightMargin = a.dp(6);
        bar.addView(backBtn, bLp);

        LinearLayout titleCol = a.vertical();
        TextView titleTv = a.text(title == null ? "" : title, 19f, p.textPrimary);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleTv);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = a.text(subtitle, 12.5f, p.textSecondary);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, a.dp(2), 0, 0);
            titleCol.addView(subTv);
        }
        bar.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        if (onSearch != null) {
            FrameLayout searchBtn = new FrameLayout(a);
            searchBtn.setTag("search");
            searchBtn.setContentDescription("搜索");
            searchBtn.setBackground(MobileIcons.insetDisc(a, MobileTheme.subtleBg(a, 999), 36));
            MobileIcons.IconView searchIc =
                    MobileIcons.create(a, MobileIcons.IC_SEARCH, 17f, p.textPrimary);
            searchBtn.addView(
                    searchIc, new FrameLayout.LayoutParams(a.dp(17), a.dp(17), Gravity.CENTER));
            MobileMotion.bindPress(searchBtn, 0.90f);
            searchBtn.setOnClickListener(v -> onSearch.run());
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(a.dp(48), a.dp(48));
            sLp.leftMargin = a.dp(2);
            bar.addView(searchBtn, sLp);
        }

        a.body.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    }

    private static TextView makeMobileActionPill(
            MainActivity a, String label, String tag, boolean primary, Runnable onClick) {
        MobileTheme.Palette p = MobileTheme.of(a);
        TextView pill = a.text(label, 14f, primary ? p.accentOnFill : p.textPrimary);
        pill.setTag(tag);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setMinimumHeight(a.dp(42));
        pill.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10));
        pill.setBackground(primary ? a.bg(p.accent, 14) : MobileTheme.cardBg(a, 14));
        MobileMotion.bindPress(pill, 0.96f);
        pill.setOnClickListener(v -> onClick.run());
        return pill;
    }

    static void categories(MainActivity a, Cms.Site s) {
        a.prefs.edit().putString(Prefs.SELECTED_SITE, s.key).apply();
        final boolean tv = a.isTvDevice();
        a.renderPage(tv ? s.name : "", tv ? "CHOOSE A CATEGORY" : "");
        if (!tv) {
            addMobileHeader(a, s.name, "选择分类目录", "catalog-back", a::globalSearchDialog);
            TextView latestPill =
                    makeMobileActionPill(
                            a,
                            "全部 / 最新内容",
                            "latest",
                            true,
                            () ->
                                    a.open(
                                            new MainActivity.Screen(
                                                    () -> videos(a, s, "", "最新内容", 1, null)),
                                            true));
            a.body.addView(latestPill, new LinearLayout.LayoutParams(-1, -2));
            a.gap(a.body, 14);
        } else {
            addBack(a, "catalog-back");
            LinearLayout actions = a.row();
            a.addButton(actions, a.button("全局搜索", "search", a::globalSearchDialog));
            a.addButton(
                    actions,
                    a.button(
                            "最新内容",
                            "latest",
                            () ->
                                    a.open(
                                            new MainActivity.Screen(
                                                    () -> videos(a, s, "", "最新内容", 1, null)),
                                            true)));
            a.body.addView(actions);
        }
        a.load(
                "正在读取分类…",
                () -> Cms.categories(a.engine(s).home()),
                cats -> {
                    if (cats.isEmpty()) {
                        a.paragraph("来源没有返回分类，可尝试“最新内容”或搜索。");
                        return;
                    }
                    if (!tv) {
                        java.util.List<View> catRows = new ArrayList<>();
                        MobileTheme.Palette mp = MobileTheme.of(a);
                        for (Cms.Category c : cats) {
                            View row =
                                    MobileSectionGroup.navRow(
                                            a,
                                            MobileIcons.IC_FOLDER,
                                            mp.accent,
                                            c.name,
                                            null,
                                            () ->
                                                    a.open(
                                                            new MainActivity.Screen(
                                                                    () ->
                                                                            videos(
                                                                                    a, s, c.id,
                                                                                    c.name, 1,
                                                                                    null)),
                                                            true));
                            row.setTag("category:" + c.id);
                            catRows.add(row);
                        }
                        a.body.addView(
                                MobileSectionGroup.create(a, "分类列表", null, catRows),
                                new LinearLayout.LayoutParams(-1, -2));
                        return;
                    }
                    for (Cms.Category c : cats)
                        a.addButton(
                                a.body,
                                a.button(
                                        c.name,
                                        "category:" + c.id,
                                        () ->
                                                a.open(
                                                        new MainActivity.Screen(
                                                                () ->
                                                                        videos(
                                                                                a, s, c.id, c.name,
                                                                                1, null)),
                                                        true)));
                });
    }

    static void videos(
            MainActivity a, Cms.Site s, String cat, String title, int page, String search) {
        final boolean tv = a.isTvDevice();
        a.renderPage(tv ? title : "", tv ? "EXPLORE THE LIBRARY" : "");
        if (s != null
                && (SourceController.isConfigOrNetdiskSite(s)
                        || ConfigCenterBridge.isConfigCenterSite(s))) {
            PluginDialogStyler.allowInteractivePluginUi();
            PluginDialogStyler.watch(a);
        }
        if (!tv) {
            addMobileHeader(a, title, s.name + " · 第 " + page + " 页", "catalog-back", null);
        } else {
            addBack(a, "catalog-back");
            a.paragraph(s.name + " · 第 " + page + " 页");
        }
        a.load(
                "正在读取影片…",
                () -> {
                    SourceEngine selected = a.engine(s);
                    return search != null
                            ? MobileDriveSearch.listing(a, s, selected.search(search, page))
                            : Cms.listing(selected.category(cat, page));
                },
                list -> {
                    if (list.videos.isEmpty()) a.paragraph("这一页没有影片。");
                    int cols =
                            tv
                                    ? TvLayoutPolicy.catalogColumns(
                                            a.windowWidth()
                                                    / a.getResources().getDisplayMetrics().density,
                                            a.formFactor,
                                            a.isPortrait())
                                    : MobileHomePage.resolvePosterColumns(
                                            Math.max(
                                                    240f,
                                                    a.windowWidth()
                                                                    / a.getResources()
                                                                            .getDisplayMetrics()
                                                                            .density
                                                            - 36f),
                                            a.isPortrait(),
                                            a.prefs.getInt(Prefs.MOBILE_POSTER_DENSITY, 1));
                    MobileTheme.Palette mp = tv ? null : MobileTheme.of(a);
                    LinearLayout cards = null;
                    for (int i = 0; i < list.videos.size(); i++) {
                        if (i % cols == 0) {
                            cards = a.row();
                            cards.setGravity(Gravity.TOP);
                            cards.setClipChildren(false);
                            cards.setClipToPadding(false);
                            a.body.addView(cards);
                        }
                        Cms.Video v = list.videos.get(i);
                        LinearLayout card = a.vertical();
                        card.setPadding(
                                a.dp(tv ? 5 : 2),
                                a.dp(tv ? 5 : 2),
                                a.dp(tv ? 5 : 2),
                                a.dp(tv ? 10 : 6));
                        card.setClipChildren(false);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                        lp.setMargins(
                                a.dp(tv ? 5 : 4),
                                a.dp(tv ? 5 : 4),
                                a.dp(tv ? 14 : 4),
                                a.dp(tv ? 19 : 14));
                        cards.addView(card, lp);
                        FrameLayout art = new FrameLayout(a);
                        if (tv) {
                            art.setBackground(
                                    new GradientDrawable(
                                            GradientDrawable.Orientation.TL_BR,
                                            new int[] {0xff304c70, 0xff141c2c}));
                        } else {
                            art.setBackground(MobileTheme.subtleBg(a, 12));
                            if (android.os.Build.VERSION.SDK_INT >= 21) {
                                art.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
                                UiCompat.setClipToOutline(art, true);
                            }
                        }
                        ImageView img = new ImageView(a);
                        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        art.addView(img, new FrameLayout.LayoutParams(-1, -1));
                        card.addView(art, new LinearLayout.LayoutParams(-1, a.dp(tv ? 185 : 162)));
                        a.poster(v.poster, img);
                        TextView label =
                                a.text(
                                        v.title,
                                        tv ? 16 : 13.5f,
                                        tv ? MainActivity.WHITE : mp.textPrimary);
                        label.setPadding(a.dp(tv ? 5 : 2), a.dp(tv ? 10 : 7), a.dp(tv ? 5 : 2), 0);
                        label.setLines(2);
                        label.setEllipsize(TextUtils.TruncateAt.END);
                        if (!tv) label.setTypeface(null, Typeface.BOLD);
                        card.addView(label);
                        TextView remark =
                                a.text(
                                        v.remarks,
                                        11.5f,
                                        tv ? MainActivity.MUTED : mp.textSecondary);
                        remark.setPadding(a.dp(tv ? 0 : 2), a.dp(2), a.dp(tv ? 0 : 2), 0);
                        remark.setMaxLines(1);
                        remark.setEllipsize(TextUtils.TruncateAt.END);
                        card.addView(remark);
                        card.setFocusable(tv);
                        card.setFocusableInTouchMode(tv);
                        card.setClickable(true);
                        card.setTag(i == 0 ? "primary" : "video:" + v.id);
                        card.setOnClickListener(view -> a.openListing(s, v));
                        if (tv) {
                            card.setOnFocusChangeListener(
                                    (view, focus) ->
                                            FocusMotion.style(
                                                    a,
                                                    card,
                                                    focus,
                                                    0x00101c30,
                                                    0xff435c7c,
                                                    10,
                                                    MainActivity.WHITE,
                                                    MainActivity.WHITE,
                                                    true,
                                                    1.035f));
                        } else {
                            MobileMotion.bindPress(card, 0.97f);
                        }
                    }
                    if (cards != null) {
                        int remainder = list.videos.size() % cols;
                        if (remainder > 0)
                            for (int i = remainder; i < cols; i++) {
                                LinearLayout.LayoutParams blank =
                                        new LinearLayout.LayoutParams(0, 1, 1);
                                blank.setMargins(
                                        a.dp(tv ? 5 : 4),
                                        a.dp(tv ? 5 : 4),
                                        a.dp(tv ? 14 : 4),
                                        a.dp(tv ? 19 : 14));
                                cards.addView(new View(a), blank);
                            }
                    }
                    LinearLayout paging = a.row();
                    if (!tv) paging.setPadding(0, a.dp(8), 0, a.dp(12));
                    if (page > 1) {
                        if (!tv) {
                            TextView prevBtn =
                                    makeMobileActionPill(
                                            a,
                                            "上一页",
                                            "previous",
                                            false,
                                            () ->
                                                    a.open(
                                                            new MainActivity.Screen(
                                                                    () ->
                                                                            videos(
                                                                                    a, s, cat,
                                                                                    title, page - 1,
                                                                                    search)),
                                                            false));
                            LinearLayout.LayoutParams plp =
                                    new LinearLayout.LayoutParams(0, -2, 1f);
                            if (page < list.pageCount) plp.rightMargin = a.dp(10);
                            paging.addView(prevBtn, plp);
                        } else {
                            a.addButton(
                                    paging,
                                    a.button(
                                            "上一页",
                                            "previous",
                                            () ->
                                                    a.open(
                                                            new MainActivity.Screen(
                                                                    () ->
                                                                            videos(
                                                                                    a, s, cat,
                                                                                    title, page - 1,
                                                                                    search)),
                                                            false)));
                        }
                    }
                    if (page < list.pageCount) {
                        if (!tv) {
                            TextView nextBtn =
                                    makeMobileActionPill(
                                            a,
                                            "下一页",
                                            "next",
                                            true,
                                            () ->
                                                    a.open(
                                                            new MainActivity.Screen(
                                                                    () ->
                                                                            videos(
                                                                                    a, s, cat,
                                                                                    title, page + 1,
                                                                                    search)),
                                                            false));
                            paging.addView(nextBtn, new LinearLayout.LayoutParams(0, -2, 1f));
                        } else {
                            a.addButton(
                                    paging,
                                    a.button(
                                            "下一页",
                                            "next",
                                            () ->
                                                    a.open(
                                                            new MainActivity.Screen(
                                                                    () ->
                                                                            videos(
                                                                                    a, s, cat,
                                                                                    title, page + 1,
                                                                                    search)),
                                                            false)));
                        }
                    }
                    a.body.addView(paging);
                    a.restore(a.current);
                });
    }

    static String historyLabel(WatchHistory.Entry e) {
        if (e == null) return "";
        String ep = e.episode == null ? "" : e.episode.trim();
        String prog =
                e.complete()
                        ? "已看完"
                        : PlaybackController.formatTime(e.position)
                                + (e.duration > 0
                                        ? " / " + PlaybackController.formatTime(e.duration)
                                        : "");
        return ep.isEmpty() ? prog : ep + " · " + prog;
    }

    static List<Cms.Site> collectAlternativeHistorySites(MainActivity a, String failedSiteKey) {
        if (a == null || a.config == null || a.config.sites == null) {
            return java.util.Collections.emptyList();
        }
        boolean quarkReady = MobileDetailRoutePicker.isDriveReadySafe(a, NetdiskStore.DRIVE_QUARK);
        List<Cms.Site> directPool = new ArrayList<>();
        List<Cms.Site> netdiskPool = new ArrayList<>();
        for (Cms.Site s : SourcePreferences.prioritized(a, a.config.sites)) {
            if (s == null || !s.searchable || !a.available(s)) continue;
            if (SourceController.isConfigOrNetdiskSite(s)
                    || MobileSearchPage.isNonMediaUtilitySite(s)) continue;
            if (!quarkReady && MobileDetailRoutePicker.isLikelyNetdiskSource(s)) {
                netdiskPool.add(s);
            } else {
                directPool.add(s);
            }
        }
        List<Cms.Site> pool = new ArrayList<>(directPool.size() + netdiskPool.size());
        pool.addAll(directPool);
        pool.addAll(netdiskPool);
        String selectedKey = a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "";
        return HistoryResumeMatcher.rankAlternativeSites(
                pool, failedSiteKey, selectedKey, pool.size());
    }

    static boolean hasAlternativeHistorySources(MainActivity a, String failedSiteKey) {
        return !collectAlternativeHistorySites(a, failedSiteKey).isEmpty();
    }

    static String stripSiteNamespace(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int sep = s.lastIndexOf("::");
        if (sep >= 0 && sep + 2 < s.length()) {
            s = s.substring(sep + 2).trim();
        }
        int hash = s.lastIndexOf('#');
        if (hash > 0 && hash + 1 < s.length()) {
            String tail = s.substring(hash + 1);
            if (tail.matches("\\d+")) {
                s = s.substring(0, hash).trim();
            }
        }
        return s;
    }

    static String normalizeSiteDisplayName(String raw) {
        if (raw == null) return "";
        String s = stripSiteNamespace(raw);
        s = s.replaceAll("[\\p{So}\\p{Cs}\\p{Cf}]", " ");
        s = s.replaceAll("[┃|丨｜·•\\[\\]()（）【】<>《》\\-_/\\\\]+", " ");
        s =
                s.replaceAll(
                        "(?i)\\b(?:csp|drpy|js|py|t4|4k|hdr|uhd|fhd|hd|sd|vip|app|tv|pan|netdisk)\\b",
                        " ");
        s = s.replaceAll("(?:弹幕|资源|影视|网盘|线路|专区|高清|超清|原画|秒播|备用|推送|片单)+", " ");
        return s.replaceAll("\\s+", "").trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Resolves a synced watch-history {@code siteKey} against the currently available subscription
     * sites across exact key, {@link Cms.Site#siteId()}, stripped merged-depot namespace, and
     * normalized display-name matches so TV/iOS/desktop records seamlessly match equivalent phone
     * sites without showing "原片源不在当前订阅中".
     */
    static Cms.Site findSiteForHistory(List<Cms.Site> availableSites, String rawSiteKey) {
        if (availableSites == null || availableSites.isEmpty() || rawSiteKey == null) return null;
        String target = rawSiteKey.trim();
        if (target.isEmpty()) return null;
        for (Cms.Site s : availableSites) {
            if (s != null && s.key != null && s.key.equals(target)) {
                return s;
            }
        }
        if (target.startsWith("ct@")) {
            for (Cms.Site s : availableSites)
                if (CloudTvManagedSites.matchesStored(s, target)) return s;
            return null;
        }
        // TV appends ::<8 lower-hex subscription id> to the raw site key. Exact literal
        // keys already won above; otherwise verify subscription origin identity cleanly.
        if (isTvScopedKey(target)) {
            String raw = target.substring(0, target.length() - 10);
            String shortId = target.substring(target.length() - 8);
            Cms.Site match = null;
            for (Cms.Site s : availableSites) {
                if (s == null || (!raw.equals(s.key) && !raw.equals(s.siteId()))) continue;
                String origin = s.sourceOrigin == null ? "" : s.sourceOrigin.trim();
                if (origin.isEmpty() || SubscriptionManager.isMergedOrigin(origin)) continue;
                try {
                    if (!ConfigLibrary.identity(origin, "").startsWith(shortId)) continue;
                } catch (Exception unavailable) {
                    return null;
                }
                if (match != null) return null;
                match = s;
            }
            return match;
        }
        String strippedTarget = stripSiteNamespace(target);
        Cms.Site idMatch = null;
        for (Cms.Site s : availableSites) {
            if (s == null) continue;
            String sid = s.siteId();
            if (target.equals(sid)
                    || target.equalsIgnoreCase(s.key)
                    || (!strippedTarget.isEmpty()
                            && (strippedTarget.equalsIgnoreCase(stripSiteNamespace(s.key))
                                    || strippedTarget.equalsIgnoreCase(stripSiteNamespace(sid))))) {
                if (idMatch == null) idMatch = s;
                else {
                    // Prefer exact siteId match if multiple sites share stripped suffix.
                    if (target.equals(sid) && !target.equals(idMatch.siteId())) {
                        idMatch = s;
                    }
                }
            }
        }
        if (idMatch != null) return idMatch;

        // Pass 3: match unique spider api (e.g. TV saved key "csp_Wogg" while phone uses a
        // localized key with api "csp_Wogg").
        if (!strippedTarget.isEmpty()) {
            Cms.Site apiMatch = null;
            for (Cms.Site s : availableSites) {
                if (s == null || s.api == null || s.api.trim().isEmpty()) continue;
                if (strippedTarget.equalsIgnoreCase(s.api.trim())) {
                    if (apiMatch != null) {
                        apiMatch = null;
                        break;
                    }
                    apiMatch = s;
                }
            }
            if (apiMatch != null) return apiMatch;
        }

        String normTarget = normalizeSiteDisplayName(target);
        Cms.Site nameMatch = null;
        for (Cms.Site s : availableSites) {
            if (s == null) continue;
            if (target.equals(s.name)) return s;
            if (normTarget.length() >= 2) {
                String normName = normalizeSiteDisplayName(s.name);
                if (normTarget.equals(normName)) {
                    if (nameMatch != null) {
                        nameMatch = null;
                        break;
                    }
                    nameMatch = s;
                }
            }
        }
        return nameMatch;
    }

    static boolean isTvScopedKey(String key) {
        if (key == null || key.length() <= 10 || !key.startsWith("::", key.length() - 10))
            return false;
        return key.substring(key.length() - 8).matches("[0-9a-f]{8}");
    }

    static String stripTvScopedKey(String key) {
        if (key == null) return "";
        String trimmed = key.trim();
        return isTvScopedKey(trimmed) ? trimmed.substring(0, trimmed.length() - 10) : trimmed;
    }

    // An old local row for the same video must not mask the newer TV bookmark the
    // user just opened. Keep both storage keys intact for old clients and tombstones.
    static WatchHistory.Entry preferNewerTvBookmark(
            List<Cms.Site> sites,
            Cms.Site selected,
            WatchHistory.Entry local,
            WatchHistory.Entry tv) {
        if (local == null
                || tv == null
                || selected == null
                || tv.updated <= local.updated
                || !isTvScopedKey(tv.site)
                || Cms.Site.isGenericPlaceholderVodId(local.id)
                || !local.id.equals(tv.id)
                || !java.util.Objects.equals(local.site, selected.key)) return local;
        // Replacing the subscription while details load invalidates the earlier selection.
        return findSiteForHistory(sites, tv.site) == selected ? tv : local;
    }

    static void resumeHistory(MainActivity a, WatchHistory.Entry e) {
        if (a == null || e == null) return;
        a.historyRecovery = null;
        if (ViewingLibrary.missing(a, e.site)) {
            resumeHistoryFromAlternativeSources(a, e, e.site, "原片源不在当前订阅中", false);
            return;
        }
        if (MobileDownloads.DOWNLOAD_SITE_KEY.equals(e.site)) {
            DownloadManager.Task localTask =
                    MobileDownloads.findTaskForHistoryEntry(DownloadManager.get(a).snapshot(), e);
            if (localTask != null) {
                MobileDownloads.play(a, localTask, e.resume());
                return;
            }
            if (e.title != null && !e.title.trim().isEmpty() && a.config != null) {
                a.toast("本机未找到该离线缓存文件，已自动为您搜索《" + e.title.trim() + "》");
                a.openSearch(e.title.trim());
            } else {
                a.toast("该离线缓存文件不存在或已被删除");
            }
            return;
        }
        if (PersonalNetdiskBrowser.tryOpenPersonalCloudEntry(a, e.site, e.id)) {
            return;
        }
        if (e.site != null
                && e.site.startsWith("ct@")
                && (a.config == null || a.config.sites == null || a.config.sites.isEmpty())) {
            new MobileWebsiteDialog(a)
                    .setTitle("当前没有可用的网站线路")
                    .setMessage("这条观看记录已保留。在网站启用片源后，刷新订阅即可重新查找。")
                    .setNegativeButton("保留记录", null)
                    .setPositiveButton(
                            "刷新网站订阅", (dialog, which) -> CloudTvMobilePanel.refresh(a, true))
                    .show();
            return;
        }
        if (a.config == null) {
            String origin = a.prefs != null ? a.prefs.getString(Prefs.ORIGIN, "") : "";
            if (origin != null && !origin.trim().isEmpty()) {
                a.toast("正在加载片源配置，请稍后再点击继续观看");
            } else {
                a.notice("当前尚未导入片源配置，导入片源后即可继续观看该历史记录。");
            }
            return;
        }
        List<Cms.Site> availableSites = new ArrayList<>();
        if (a.config.sites != null) {
            for (Cms.Site s : a.config.sites) {
                if (s != null && a.available(s)) availableSites.add(s);
            }
        }
        Cms.Site site = findSiteForHistory(availableSites, e.site);
        if (site == null || !a.available(site)) {
            String cleanTitle = e.title == null ? "" : e.title.trim();
            if (!cleanTitle.isEmpty() && hasAlternativeHistorySources(a, e.site)) {
                resumeHistoryFromAlternativeSources(a, e, e.site, "原片源不在当前订阅中", false);
                return;
            }
            if (!cleanTitle.isEmpty()) {
                new MobileWebsiteDialog(a)
                        .setTitle("原片源不在当前订阅中")
                        .setMessage("这条观看记录来自其他设备或旧订阅源，是否在当前片库中全网搜索「" + cleanTitle + "」？")
                        .setPositiveButton("全网搜索", (d, w) -> a.openSearch(cleanTitle))
                        .setNegativeButton("保留记录", null)
                        .show();
                return;
            }
            a.notice("这条记录的来源已不可用，记录仍保留在本机。");
            return;
        }
        final Cms.Site selected = site;
        a.historyFallbackBookmark = WatchHistory.cloneEntry(e);
        a.historyFallbackInFlight = false;
        Cms.Video listing = new Cms.Video();
        String targetId = e.id == null ? "" : e.id.trim();
        if (Cms.Site.isGenericPlaceholderVodId(targetId)
                && e.shareUrl != null
                && !e.shareUrl.trim().isEmpty()) {
            targetId = e.shareUrl.trim();
        }
        listing.id = targetId;
        listing.title = e.title;
        listing.poster = e.poster;
        a.open(new MainActivity.Screen(() -> a.detail(selected, listing)), true);
    }

    static final class AltHistoryHit {
        final Cms.Site site;
        final Cms.Video video;
        final int score;

        final boolean inline;
        final int siteRank;

        AltHistoryHit(Cms.Site site, Cms.Video video, WatchHistory.Entry bookmark, int siteRank) {
            this.site = site;
            this.video = video;
            this.siteRank = siteRank;
            score = HistoryResumeMatcher.scoreTitleMatch(bookmark, video);
            inline =
                    MobileHistoryRecovery.sameWork(bookmark, video)
                            && HistoryResumeMatcher.matchEpisodeForFailover(video, bookmark)
                                    != null;
        }

        static int compare(AltHistoryHit x, AltHistoryHit y) {
            if (x.inline != y.inline) return x.inline ? -1 : 1;
            int byTitle = Integer.compare(y.score, x.score);
            return byTitle != 0 ? byTitle : Integer.compare(x.siteRank, y.siteRank);
        }
    }

    private static boolean recoveryCurrent(MainActivity a, MobileHistoryRecovery recovery) {
        return a != null
                && recovery != null
                && a.historyRecovery == recovery
                && !a.isFinishing()
                && !a.isDestroyed()
                && recovery.current(
                        a.config,
                        a.privateMode,
                        a.engineEpoch,
                        CloudTvSession.get(a).generation(),
                        a.generation);
    }

    static boolean retryHistoryStartup(MainActivity a, Cms.Site failedSite) {
        MobileHistoryRecovery recovery = a == null ? null : a.historyRecovery;
        if (failedSite == null
                || !recoveryCurrent(a, recovery)
                || !recovery.reject(failedSite.key, a.activeLine, a.activeEpisode)) return false;
        if (recovery.startupDeadline != null) a.ui.removeCallbacks(recovery.startupDeadline);
        // Keep the original position and duration, including when a decoder reports zero.
        a.historyFallbackBookmark = null;
        resumeHistoryFromAlternativeSources(
                a, recovery.bookmark, recovery.bookmark.site, "备用片源启动失败", true, recovery, null);
        return true;
    }

    static boolean acceptHistoryPreparation(
            MainActivity a, Cms.Site site, Cms.Video video, long duration, long now) {
        MobileHistoryRecovery recovery = a.historyRecovery;
        if (recovery == null || !recovery.owns(site.key, video)) return true;
        if (!recoveryCurrent(a, recovery)
                || !recovery.pending(site.key, a.activeLine, a.activeEpisode)) return false;
        if (recovery.remaining(now) > 0 && recovery.acceptsDuration(duration)) return true;
        retryHistoryStartup(a, site);
        return false;
    }

    static void historyStartupPrepared(MainActivity a, Cms.Site site) {
        MobileHistoryRecovery recovery = a == null ? null : a.historyRecovery;
        if (recovery == null) {
            // The original inline player has prepared. A later manual episode owns its own retry.
            if (a != null && !a.historyFallbackInFlight) a.historyFallbackBookmark = null;
            return;
        }
        if (site != null
                && recoveryCurrent(a, recovery)
                && recovery.pending(site.key, a.activeLine, a.activeEpisode)) {
            a.historyRecovery = null;
            if (recovery.startupDeadline != null) a.ui.removeCallbacks(recovery.startupDeadline);
            a.historyFallbackBookmark = null;
            a.historyFallbackInFlight = false;
        }
    }

    static List<Cms.Video> historyCandidates(WatchHistory.Entry bookmark, List<Cms.Video> videos) {
        List<Cms.Video> matches = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        if (videos != null)
            for (Cms.Video video : videos) {
                if (video == null
                        || video.id == null
                        || video.id.trim().isEmpty()
                        || HistoryResumeMatcher.scoreTitleMatch(bookmark, video) <= 54
                        || !MobileHistoryRecovery.canFetchDetail(bookmark, video)
                        || !ids.add(video.id)) continue;
                matches.add(video);
            }
        java.util.Collections.sort(
                matches,
                (x, y) ->
                        Integer.compare(
                                HistoryResumeMatcher.scoreTitleMatch(bookmark, y),
                                HistoryResumeMatcher.scoreTitleMatch(bookmark, x)));
        return matches;
    }

    private static void finishHistoryLoading(MainActivity a) {
        a.historyFallbackBookmark = null;
        a.historyFallbackInFlight = false;
        a.historyRecovery = null;
        a.resumeAt = 0;
        PlaybackController.cancelPlaybackResolution(a);
        PlaybackController.failInPlaceSwitchQuiet(a, "自动续播已停止，原记录已保留。可重试、手动选集或返回。");
    }

    static void resumeHistoryFromAlternativeSources(
            final MainActivity a,
            final WatchHistory.Entry rawBookmark,
            final String failedSiteKey,
            final String reason,
            final boolean replaceCurrentScreen) {
        resumeHistoryFromAlternativeSources(
                a, rawBookmark, failedSiteKey, reason, replaceCurrentScreen, null, null);
    }

    /** Each search owns only its progress sheet and, at most, one outstanding decision. */
    private static final class RecoverySheets {
        final MainActivity a;
        final MobileWebsiteDialog progress;
        private MobileWebsiteDialog choice;

        RecoverySheets(MainActivity a) {
            this.a = a;
            progress = new MobileWebsiteDialog(a);
        }

        MobileWebsiteDialog nextChoice() {
            if (choice != null) choice.dismiss();
            choice = new MobileWebsiteDialog(a);
            return choice;
        }

        void dismiss() {
            // Programmatic dismissal never means "continue search".
            if (choice != null) choice.dismiss();
            choice = null;
            progress.dismiss();
        }
    }

    private static void resumeHistoryFromAlternativeSources(
            MainActivity a,
            WatchHistory.Entry rawBookmark,
            String failedSiteKey,
            String reason,
            boolean replaceCurrentScreen,
            MobileHistoryRecovery previous,
            AltHistoryHit review) {
        if (a == null || rawBookmark == null || a.isFinishing()) return;
        final WatchHistory.Entry bookmark = WatchHistory.cloneEntry(rawBookmark);
        if (bookmark.cloudMapping.isEmpty() && bookmark.cloudEpisode.equals(bookmark.episode)) {
            if (bookmark.cloudEpisode.matches("ep-[0-9]{1,5}"))
                bookmark.episode = "第" + bookmark.cloudEpisode.substring(3) + "集";
            else if (bookmark.cloudEpisode.matches("s[0-9]{1,3}-e[0-9]{1,5}"))
                bookmark.episode = bookmark.cloudEpisode.replace("-e", "e");
        }
        final String title = bookmark.title == null ? "" : bookmark.title.trim();
        if (title.isEmpty()) {
            a.historyFallbackInFlight = false;
            a.notice("该观看记录缺少片名，无法自动匹配其他片源。");
            return;
        }
        final MobileHistoryRecovery recovery =
                previous != null
                        ? previous
                        : new MobileHistoryRecovery(
                                bookmark,
                                a.config,
                                a.privateMode,
                                a.engineEpoch,
                                CloudTvSession.get(a).generation(),
                                a.generation,
                                android.os.SystemClock.elapsedRealtime());
        a.historyRecovery = recovery;
        a.historyFallbackBookmark = null;
        final boolean manual = "手动切换片源".equals(reason) || "仅恢复收藏来源".equals(reason);
        final List<Cms.Site> candidates =
                review == null
                        ? collectAlternativeHistorySites(a, failedSiteKey)
                        : java.util.Collections.singletonList(review.site);
        final java.util.Map<String, Cms.Video> reusableDetails =
                new java.util.concurrent.ConcurrentHashMap<>();
        if (candidates.isEmpty()) {
            finishHistoryLoading(a);
            new MobileWebsiteDialog(a)
                    .setTitle("原片源暂不可用")
                    .setMessage(reason + "，当前没有其他可用片源可自动切换，是否前往全网搜索「" + title + "」？")
                    .setPositiveButton("全网搜索", (d, w) -> a.openSearch(title))
                    .setNegativeButton("保留记录", null)
                    .show();
            return;
        }

        a.historyFallbackInFlight = true;
        final TvSearchContext ctx = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean resolvedOk =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final SearchCoordinator[] coordRef = new SearchCoordinator[1];
        final java.util.concurrent.Future<?>[] detailRequest =
                new java.util.concurrent.Future<?>[1];
        final int[] detailSerial = {0};
        final Runnable[] deadline = new Runnable[1];
        final boolean[] limited = {false};
        final List<Cms.Site> remainingSites = new ArrayList<>();
        for (Cms.Site site : candidates) {
            if (!recovery.completedSites.contains(site.key)) remainingSites.add(site);
        }
        for (int i = recovery.pendingHits.size() - 1; i >= 0; i--) {
            if (!candidates.contains(recovery.pendingHits.get(i).site))
                recovery.pendingHits.remove(i);
        }
        if (recovery.review != null && !candidates.contains(recovery.review.site))
            recovery.review = null;

        final TextView statusText =
                a.text(
                        reason + "，正在从其他 " + candidates.size() + " 个片源自动匹配《" + title + "》…",
                        14.5f,
                        MobileTheme.of(a).textPrimary);
        statusText.setLineSpacing(a.dp(4), 1f);
        final RecoverySheets sheets = new RecoverySheets(a);
        Runnable cancel =
                () -> {
                    if (!cancelled.compareAndSet(false, true) || resolvedOk.get()) return;
                    sheets.dismiss();
                    if (coordRef[0] != null) coordRef[0].close();
                    detailSerial[0]++;
                    if (detailRequest[0] != null) detailRequest[0].cancel(true);
                    if (deadline[0] != null) a.ui.removeCallbacks(deadline[0]);
                    if (recoveryCurrent(a, recovery)) finishHistoryLoading(a);
                    if (a.historyRecovery == recovery) {
                        a.historyFallbackInFlight = false;
                        a.historyRecovery = null;
                    }
                };
        sheets.progress
                .setTitle("自动切换可用片源")
                .setView(statusText)
                .setNegativeButton("取消", (d, w) -> cancel.run())
                .setOnCancelListener(d -> cancel.run())
                .setOnDismissListener(d -> cancel.run())
                .show();
        if (!sheets.progress.isShowing()) {
            cancel.run();
            return;
        }

        // A manual handoff ends this search without marking a decoder as pending.
        final Runnable finishChoice =
                () -> {
                    resolvedOk.set(true);
                    if (coordRef[0] != null) coordRef[0].close();
                    if (deadline[0] != null) a.ui.removeCallbacks(deadline[0]);
                    sheets.dismiss();
                    a.historyFallbackInFlight = false;
                    a.historyFallbackBookmark = null;
                    a.historyRecovery = null;
                };
        final List<AltHistoryHit> hits = recovery.pendingHits;
        final int[] finishedCount = {candidates.size() - remainingSites.size()};
        final boolean[] detailChecking = {false};
        final AltHistoryHit[] chosen = {null};
        final boolean[] allDone = {remainingSites.isEmpty()};
        final Runnable[] tryNextHitRef = new Runnable[1];

        final Runnable handleAllExhausted =
                () -> {
                    if (cancelled.get() || resolvedOk.get()) return;
                    boolean current = recoveryCurrent(a, recovery);
                    cancel.run();
                    if (!current) return;
                    MobileWebsiteDialog result =
                            new MobileWebsiteDialog(a)
                                    .setTitle(
                                            recovery.outcome(
                                                    android.os.SystemClock.elapsedRealtime(),
                                                    limited[0]))
                                    .setMessage(
                                            reason
                                                    + "。原记录与进度已保留。"
                                                    + (recovery.review == null
                                                            ? "可全网搜索手动挑选。"
                                                            : "已有同集候选，请核对版本。"))
                                    .setPositiveButton("全网搜索", (d, w) -> a.openSearch(title))
                                    .setNegativeButton("保留记录", null);
                    AltHistoryHit option = recovery.review;
                    if (option != null)
                        result.setNeutralButton(
                                "核对同集版本",
                                (d, w) -> {
                                    if (!a.isFinishing()
                                            && !a.isDestroyed()
                                            && a.historyRecovery == null
                                            && recovery.current(
                                                    a.config,
                                                    a.privateMode,
                                                    a.engineEpoch,
                                                    CloudTvSession.get(a).generation(),
                                                    a.generation)
                                            && collectAlternativeHistorySites(a, failedSiteKey)
                                                    .contains(option.site))
                                        resumeHistoryFromAlternativeSources(
                                                a,
                                                bookmark,
                                                failedSiteKey,
                                                "手动切换片源",
                                                replaceCurrentScreen,
                                                null,
                                                option);
                                });
                    result.show();
                };
        deadline[0] =
                () -> {
                    limited[0] = true;
                    handleAllExhausted.run();
                };
        a.ui.postDelayed(deadline[0], recovery.remaining(android.os.SystemClock.elapsedRealtime()));

        tryNextHitRef[0] =
                () -> {
                    if (cancelled.get()
                            || resolvedOk.get()
                            || detailChecking[0]
                            || !recoveryCurrent(a, recovery)
                            || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
                        return;
                    }
                    if (recovery.atStartLimit()
                            || recovery.remaining(android.os.SystemClock.elapsedRealtime()) == 0) {
                        deadline[0].run();
                        return;
                    }
                    if (hits.isEmpty()) {
                        if (allDone[0]) handleAllExhausted.run();
                        return;
                    }
                    detailChecking[0] = true;
                    final AltHistoryHit hit = hits.remove(0);
                    final String originKey = hit.site.key + "\n" + hit.video.id;
                    final Cms.Video cachedDetail = reusableDetails.get(originKey);
                    boolean needRemote = cachedDetail == null && (hit == review || !hit.inline);
                    if (cachedDetail == null && !recovery.visit(hit.site.key, hit.video.id)) {
                        detailChecking[0] = false;
                        a.ui.post(tryNextHitRef[0]);
                        return;
                    }
                    if (needRemote
                            && !recovery.takeDetail(android.os.SystemClock.elapsedRealtime())) {
                        limited[0] = true;
                        detailChecking[0] = false;
                        a.ui.post(tryNextHitRef[0]);
                        return;
                    }
                    final int detailToken = ++detailSerial[0];
                    statusText.setText(
                            "已匹配到「"
                                    + hit.site.name
                                    + "」，正在核对同季同集（来源 "
                                    + finishedCount[0]
                                    + "/"
                                    + candidates.size()
                                    + "）…");
                    final Runnable detailTimeout =
                            () -> {
                                if (detailToken != detailSerial[0]
                                        || cancelled.get()
                                        || resolvedOk.get()
                                        || !recoveryCurrent(a, recovery)) return;
                                detailSerial[0]++;
                                if (detailRequest[0] != null) detailRequest[0].cancel(true);
                                detailChecking[0] = false;
                                a.ui.post(tryNextHitRef[0]);
                            };
                    a.ui.postDelayed(
                            detailTimeout,
                            Math.min(
                                    MobileHistoryRecovery.DETAIL_MS,
                                    recovery.remaining(android.os.SystemClock.elapsedRealtime())));
                    detailRequest[0] =
                            a.details.submit(
                                    () -> {
                                        Cms.Video detailVideo = null;
                                        try {
                                            if (cachedDetail != null) {
                                                detailVideo = cachedDetail;
                                            } else if (!needRemote) {
                                                detailVideo = hit.video;
                                            } else {
                                                a.beginBackgroundRace();
                                                try {
                                                    SourceEngine eng =
                                                            SourceController.engine(
                                                                    a, hit.site, ctx);
                                                    Cms.Listing list =
                                                            Cms.listing(eng.detail(hit.video.id));
                                                    if (!list.videos.isEmpty()) {
                                                        detailVideo = list.videos.get(0);
                                                    }
                                                } finally {
                                                    a.endBackgroundRace();
                                                }
                                            }
                                            if (detailVideo != null) {
                                                if (detailVideo.id == null
                                                        || detailVideo.id.trim().isEmpty()) {
                                                    detailVideo.id = hit.video.id;
                                                }
                                                if (detailVideo.title == null
                                                        || detailVideo.title.isEmpty()) {
                                                    detailVideo.title =
                                                            hit.video.title != null
                                                                            && !hit.video.title
                                                                                    .isEmpty()
                                                                    ? hit.video.title
                                                                    : title;
                                                }
                                                if (detailVideo.poster == null
                                                        || detailVideo.poster.isEmpty()) {
                                                    detailVideo.poster =
                                                            hit.video.poster != null
                                                                            && !hit.video.poster
                                                                                    .isEmpty()
                                                                    ? hit.video.poster
                                                                    : bookmark.poster;
                                                }
                                            }
                                        } catch (Throwable ignored) {
                                            detailVideo = null;
                                        }
                                        if (cancelled.get()
                                                || Thread.currentThread().isInterrupted()) return;
                                        final Cms.Video readyVideo =
                                                detailVideo != null
                                                                && hit.video.id.equals(
                                                                        detailVideo.id)
                                                                && MobileDetailRoutePicker
                                                                        .isDetailConsistentWithTarget(
                                                                                bookmark.title,
                                                                                hit.video,
                                                                                detailVideo,
                                                                                hit.site.name)
                                                                && MobileHistoryRecovery.sameWork(
                                                                        bookmark, detailVideo)
                                                        ? detailVideo
                                                        : null;
                                        final Cms.Video playableView =
                                                readyVideo != null
                                                        ? MobileDetailRoutePicker
                                                                .filterPlayableLinesView(
                                                                        a, hit.site, readyVideo)
                                                        : null;
                                        final HistoryResumeMatcher.EpisodeMatch matched =
                                                playableView != null
                                                                && !playableView.lines.isEmpty()
                                                        ? HistoryResumeMatcher
                                                                .matchEpisodeForFailover(
                                                                        playableView, bookmark)
                                                        : null;
                                        // Query the account mirror on the existing detail worker,
                                        // never in
                                        // the UI callback. Only the winning candidate may activate
                                        // a trial.
                                        final boolean playable =
                                                readyVideo != null
                                                        && matched != null
                                                        && !"仅恢复收藏来源".equals(reason)
                                                        && !cancelled.get()
                                                        && !resolvedOk.get();
                                        final boolean confirmedTarget =
                                                playable
                                                        && PlaybackLineSelection.confirmedTransfer(
                                                                a,
                                                                bookmark.site,
                                                                bookmark.id,
                                                                hit.site.key,
                                                                readyVideo.id,
                                                                bookmark.episode,
                                                                matched.line,
                                                                matched.episode);
                                        final ViewingLibrary.Observation trial =
                                                playable && !confirmedTarget
                                                        ? ViewingLibrary.prepareObservation(
                                                                a,
                                                                bookmark,
                                                                hit.site,
                                                                readyVideo,
                                                                matched)
                                                        : null;
                                        a.ui.post(
                                                () -> {
                                                    if (detailToken != detailSerial[0]) return;
                                                    a.ui.removeCallbacks(detailTimeout);
                                                    detailChecking[0] = false;
                                                    if (cancelled.get()
                                                            || resolvedOk.get()
                                                            || !recoveryCurrent(a, recovery)
                                                            || !ctx.matches(
                                                                    a.config,
                                                                    a.privateMode,
                                                                    a.engineEpoch)) return;
                                                    if (recovery.remaining(
                                                                    android.os.SystemClock
                                                                            .elapsedRealtime())
                                                            == 0) {
                                                        deadline[0].run();
                                                        return;
                                                    }
                                                    if (readyVideo != null)
                                                        reusableDetails.put(originKey, readyVideo);
                                                    if ("仅恢复收藏来源".equals(reason)) {
                                                        if (readyVideo == null
                                                                || !ViewingLibrary.canConfirm(
                                                                        a,
                                                                        bookmark,
                                                                        hit.site,
                                                                        readyVideo,
                                                                        null)) {
                                                            a.ui.post(tryNextHitRef[0]);
                                                            return;
                                                        }
                                                        detailChecking[0] = true;
                                                        Runnable next =
                                                                () -> {
                                                                    detailChecking[0] = false;
                                                                    a.ui.post(tryNextHitRef[0]);
                                                                };
                                                        sheets.nextChoice()
                                                                .setTitle("确认收藏来源")
                                                                .setMessage(
                                                                        hit.site.name
                                                                                + " · "
                                                                                + readyVideo.title
                                                                                + "。请确认是同一版本。关联收藏后将打开播放页，影片可能自动播放。")
                                                                .setPositiveButton(
                                                                        "关联并查看",
                                                                        (d, w) -> {
                                                                            if (cancelled.get()
                                                                                    || !recoveryCurrent(
                                                                                            a,
                                                                                            recovery))
                                                                                return;
                                                                            ViewingLibrary
                                                                                    .bindConfirmed(
                                                                                            a,
                                                                                            bookmark,
                                                                                            hit.site,
                                                                                            readyVideo,
                                                                                            () -> {
                                                                                                if (cancelled
                                                                                                                .get()
                                                                                                        || !recoveryCurrent(
                                                                                                                a,
                                                                                                                recovery))
                                                                                                    return;
                                                                                                if (!ViewingLibrary
                                                                                                        .sameMedia(
                                                                                                                a,
                                                                                                                bookmark.site,
                                                                                                                bookmark.id,
                                                                                                                hit.site
                                                                                                                        .key,
                                                                                                                readyVideo
                                                                                                                        .id)) {
                                                                                                    next
                                                                                                            .run();
                                                                                                    return;
                                                                                                }
                                                                                                finishChoice
                                                                                                        .run();
                                                                                                a.resumeAt =
                                                                                                        -1;
                                                                                                a
                                                                                                        .openListing(
                                                                                                                hit.site,
                                                                                                                readyVideo);
                                                                                            });
                                                                        })
                                                                .setNegativeButton(
                                                                        "继续查找",
                                                                        (d, w) -> next.run())
                                                                .setOnCancelListener(
                                                                        d -> next.run())
                                                                .show();
                                                        return;
                                                    }
                                                    if (readyVideo != null
                                                            && matched != null
                                                            && "手动切换片源".equals(reason)
                                                            && hit != chosen[0]
                                                            && confirmedTarget) {
                                                        detailChecking[0] = true;
                                                        Runnable next =
                                                                () -> {
                                                                    detailChecking[0] = false;
                                                                    a.ui.post(tryNextHitRef[0]);
                                                                };
                                                        sheets.nextChoice()
                                                                .setTitle("选择已关联片源")
                                                                .setMessage(
                                                                        hit.site.name
                                                                                + " · "
                                                                                + readyVideo.title
                                                                                + " · "
                                                                                + matched.episode
                                                                                        .name)
                                                                .setPositiveButton(
                                                                        "切换并续播",
                                                                        (d, w) -> {
                                                                            if (cancelled.get()
                                                                                    || !recoveryCurrent(
                                                                                            a,
                                                                                            recovery))
                                                                                return;
                                                                            chosen[0] = hit;
                                                                            hits.add(0, hit);
                                                                            next.run();
                                                                        })
                                                                .setNegativeButton(
                                                                        "继续查找",
                                                                        (d, w) -> next.run())
                                                                .setOnCancelListener(
                                                                        d -> next.run())
                                                                .show();
                                                        return;
                                                    }
                                                    if (matched != null
                                                            && recovery.alreadyStarted(
                                                                    hit.site.key, readyVideo.id)) {
                                                        a.ui.post(tryNextHitRef[0]);
                                                        return;
                                                    }
                                                    boolean observing =
                                                            ViewingLibrary.beginObservation(
                                                                    a, trial);
                                                    if (readyVideo != null
                                                            && matched != null
                                                            && !confirmedTarget
                                                            && !observing) {
                                                        if (!manual) {
                                                            if (recovery.review == null
                                                                    && ViewingLibrary.canConfirm(
                                                                            a,
                                                                            bookmark,
                                                                            hit.site,
                                                                            readyVideo,
                                                                            matched))
                                                                recovery.review = hit;
                                                            a.ui.post(tryNextHitRef[0]);
                                                            return;
                                                        }
                                                        if (ViewingLibrary.canConfirm(
                                                                a,
                                                                bookmark,
                                                                hit.site,
                                                                readyVideo,
                                                                matched)) {
                                                            detailChecking[0] = true;
                                                            Runnable next =
                                                                    () -> {
                                                                        detailChecking[0] = false;
                                                                        a.ui.post(tryNextHitRef[0]);
                                                                    };
                                                            sheets.nextChoice()
                                                                    .setTitle("确认同一版本并续播")
                                                                    .setMessage(
                                                                            hit.site.name
                                                                                    + " · "
                                                                                    + readyVideo
                                                                                            .title
                                                                                    + " · "
                                                                                    + matched.episode
                                                                                            .name
                                                                                    + "。确认同一版本后，此片源将与原片源共用收藏和分集进度。")
                                                                    .setPositiveButton(
                                                                            "确认并续播",
                                                                            (d, w) -> {
                                                                                if (cancelled.get()
                                                                                        || !recoveryCurrent(
                                                                                                a,
                                                                                                recovery))
                                                                                    return;
                                                                                ViewingLibrary
                                                                                        .bindConfirmed(
                                                                                                a,
                                                                                                bookmark,
                                                                                                hit.site,
                                                                                                readyVideo,
                                                                                                () -> {
                                                                                                    if (cancelled
                                                                                                                    .get()
                                                                                                            || !recoveryCurrent(
                                                                                                                    a,
                                                                                                                    recovery))
                                                                                                        return;
                                                                                                    if (ViewingLibrary
                                                                                                            .sameMedia(
                                                                                                                    a,
                                                                                                                    bookmark.site,
                                                                                                                    bookmark.id,
                                                                                                                    hit.site
                                                                                                                            .key,
                                                                                                                    readyVideo
                                                                                                                            .id)) {
                                                                                                        int
                                                                                                                latest =
                                                                                                                        ViewingLibrary
                                                                                                                                .resume(
                                                                                                                                        a,
                                                                                                                                        hit.site
                                                                                                                                                .key,
                                                                                                                                        readyVideo
                                                                                                                                                .id,
                                                                                                                                        matched.episode
                                                                                                                                                .name,
                                                                                                                                        matched
                                                                                                                                                .line
                                                                                                                                                .episodes
                                                                                                                                                .indexOf(
                                                                                                                                                        matched.episode));
                                                                                                        if (latest
                                                                                                                >= 0)
                                                                                                            bookmark.position =
                                                                                                                    latest;
                                                                                                        chosen[
                                                                                                                        0] =
                                                                                                                hit;
                                                                                                        hits
                                                                                                                .add(
                                                                                                                        0,
                                                                                                                        hit);
                                                                                                    } else
                                                                                                        a
                                                                                                                .toast(
                                                                                                                        "未能关联该片源，原记录已保留");
                                                                                                    next
                                                                                                            .run();
                                                                                                });
                                                                            })
                                                                    .setNeutralButton(
                                                                            "作为其他版本播放",
                                                                            (dialog, which) -> {
                                                                                if (cancelled.get()
                                                                                        || !recoveryCurrent(
                                                                                                a,
                                                                                                recovery))
                                                                                    return;
                                                                                ViewingLibrary
                                                                                        .chooseOtherEdition(
                                                                                                a,
                                                                                                bookmark,
                                                                                                hit.site,
                                                                                                readyVideo,
                                                                                                sheets
                                                                                                        .nextChoice(),
                                                                                                () -> {
                                                                                                    if (cancelled
                                                                                                                    .get()
                                                                                                            || !recoveryCurrent(
                                                                                                                    a,
                                                                                                                    recovery))
                                                                                                        return;
                                                                                                    finishChoice
                                                                                                            .run();
                                                                                                    int
                                                                                                            own =
                                                                                                                    ViewingLibrary
                                                                                                                            .resume(
                                                                                                                                    a,
                                                                                                                                    hit.site
                                                                                                                                            .key,
                                                                                                                                    readyVideo
                                                                                                                                            .id,
                                                                                                                                    matched.episode
                                                                                                                                            .name,
                                                                                                                                    matched
                                                                                                                                            .line
                                                                                                                                            .episodes
                                                                                                                                            .indexOf(
                                                                                                                                                    matched.episode));
                                                                                                    a.resumeAt =
                                                                                                            Math
                                                                                                                    .max(
                                                                                                                            0,
                                                                                                                            own);
                                                                                                    a
                                                                                                            .resolvePlayer(
                                                                                                                    hit.site,
                                                                                                                    readyVideo,
                                                                                                                    matched.line,
                                                                                                                    matched.episode);
                                                                                                },
                                                                                                next);
                                                                            })
                                                                    .setNegativeButton(
                                                                            "继续查找",
                                                                            (d, w) -> next.run())
                                                                    .setOnCancelListener(
                                                                            d -> next.run())
                                                                    .show();
                                                            return;
                                                        }
                                                        detailChecking[0] = true;
                                                        Runnable skipUnverified =
                                                                () -> {
                                                                    detailChecking[0] = false;
                                                                    a.ui.post(tryNextHitRef[0]);
                                                                };
                                                        sheets.nextChoice()
                                                                .setTitle("确认备用片源")
                                                                .setMessage(
                                                                        "无法确认同一版本和剧集。可打开详情手动选择，原进度会保留。")
                                                                .setPositiveButton(
                                                                        "查看详情",
                                                                        (d, w) -> {
                                                                            if (cancelled.get()
                                                                                    || !recoveryCurrent(
                                                                                            a,
                                                                                            recovery))
                                                                                return;
                                                                            finishChoice.run();
                                                                            a.resumeAt = -1;
                                                                            a.open(
                                                                                    new MainActivity
                                                                                            .Screen(
                                                                                            () ->
                                                                                                    a
                                                                                                            .detail(
                                                                                                                    hit.site,
                                                                                                                    readyVideo,
                                                                                                                    readyVideo)),
                                                                                    true);
                                                                        })
                                                                .setNegativeButton(
                                                                        "继续查找",
                                                                        (d, w) ->
                                                                                skipUnverified
                                                                                        .run())
                                                                .setOnCancelListener(
                                                                        d -> skipUnverified.run())
                                                                .show();
                                                        return;
                                                    }
                                                    if (readyVideo != null && matched != null) {
                                                        int resumePos =
                                                                HistoryResumeMatcher
                                                                        .resolveFailoverResumePositionMs(
                                                                                matched, bookmark);
                                                        if (bookmark.resume() > 0
                                                                && resumePos == 0) {
                                                            a.ui.post(tryNextHitRef[0]);
                                                            return;
                                                        }
                                                        recovery.bookmark.position =
                                                                bookmark.position;
                                                        recovery.observing = observing;
                                                        int position =
                                                                ViewingLibrary.identityReady(
                                                                                a, hit.site.key)
                                                                        ? MobileTransferClock.start(
                                                                                resumePos, -1, true,
                                                                                observing, -1)
                                                                        : resumePos;
                                                        if (!recovery.arm(
                                                                hit.site.key,
                                                                readyVideo,
                                                                matched.line,
                                                                matched.episode,
                                                                a.generation,
                                                                position,
                                                                android.os.SystemClock
                                                                        .elapsedRealtime())) {
                                                            limited[0] = true;
                                                            handleAllExhausted.run();
                                                            return;
                                                        }
                                                        resolvedOk.set(true);
                                                        a.ui.removeCallbacks(deadline[0]);
                                                        if (coordRef[0] != null)
                                                            coordRef[0].close();
                                                        sheets.dismiss();
                                                        a.migratingHistoryOldKey = null;
                                                        a.historyFallbackBookmark = null;
                                                        a.historyFallbackInFlight = false;
                                                        a.resumeAt = position;
                                                        String epHint =
                                                                matched.episode.name != null
                                                                                && !matched.episode
                                                                                        .name
                                                                                        .trim()
                                                                                        .isEmpty()
                                                                        ? " · "
                                                                                + matched.episode
                                                                                        .name.trim()
                                                                        : "";
                                                        String posHint =
                                                                resumePos > 0
                                                                        ? "（续播 "
                                                                                + PlaybackController
                                                                                        .formatTime(
                                                                                                resumePos)
                                                                                + "）"
                                                                        : "";
                                                        a.toast(
                                                                "原源已失效，已自动切换至「"
                                                                        + hit.site.name
                                                                        + "」"
                                                                        + epHint
                                                                        + posHint);
                                                        recovery.startupDeadline =
                                                                () -> {
                                                                    if (!recoveryCurrent(
                                                                                    a, recovery)
                                                                            || !recovery.owns(
                                                                                    hit.site.key,
                                                                                    readyVideo))
                                                                        return;
                                                                    PlaybackController
                                                                            .cancelPlaybackResolution(
                                                                                    a);
                                                                    if (a.inlinePlayer != null)
                                                                        a.inlinePlayer
                                                                                .stopHistoryStartup();
                                                                    if (!a.prepared
                                                                            && a.player != null) {
                                                                        MoviePlayer pending =
                                                                                a.player;
                                                                        a.player = null;
                                                                        PlaybackEngineCleanup
                                                                                .release(pending);
                                                                    }
                                                                    finishHistoryLoading(a);
                                                                };
                                                        a.ui.postDelayed(
                                                                recovery.startupDeadline,
                                                                recovery.remaining(
                                                                        android.os.SystemClock
                                                                                .elapsedRealtime()));
                                                        if (a.current != null && a.current.player) {
                                                            a.resolvePlayer(
                                                                    hit.site,
                                                                    readyVideo,
                                                                    matched.line,
                                                                    matched.episode);
                                                        } else {
                                                            // The watch page starts exactly the
                                                            // verified selection once.
                                                            a.open(
                                                                    new MainActivity.Screen(
                                                                            () ->
                                                                                    a.detail(
                                                                                            hit.site,
                                                                                            readyVideo,
                                                                                            readyVideo)),
                                                                    !replaceCurrentScreen);
                                                            recovery.enterPage(a.generation);
                                                        }
                                                    } else {
                                                        tryNextHitRef[0].run();
                                                    }
                                                });
                                    });
                };

        int maxConc = a.isTvDevice() ? 1 : 2;
        SearchCoordinator.configureThreads(a.prefs.getInt(Prefs.SEARCH_THREADS, 6));
        SearchCoordinator coordinator =
                new SearchCoordinator(
                        (site, q) -> {
                            String prevSite = MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
                            MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
                            a.beginBackgroundRace();
                            try {
                                SourceEngine eng = SourceController.engine(a, site, ctx);
                                return MobileDriveSearch.listing(
                                                a, site, eng.search(q, 1, site.quickSearch))
                                        .videos;
                            } finally {
                                a.endBackgroundRace();
                                if (prevSite == null) {
                                    MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
                                } else {
                                    MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(prevSite);
                                }
                            }
                        },
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            if (cancelled.get()
                                                    || resolvedOk.get()
                                                    || !recoveryCurrent(a, recovery)) return;
                                            if (!recovery.completedSites.add(site.key)) return;
                                            finishedCount[0]++;
                                            // A usable final search hit can return before detail
                                            // validation.
                                            allDone[0] = finishedCount[0] >= candidates.size();
                                            if (videos != null && !videos.isEmpty()) {
                                                List<Cms.Video> matches =
                                                        historyCandidates(bookmark, videos);
                                                if (!matches.isEmpty()) {
                                                    int rank = candidates.indexOf(site);
                                                    for (Cms.Video match : matches)
                                                        hits.add(
                                                                new AltHistoryHit(
                                                                        site, match, bookmark,
                                                                        rank));
                                                    java.util.Collections.sort(
                                                            hits, AltHistoryHit::compare);
                                                    if (!detailChecking[0]) {
                                                        tryNextHitRef[0].run();
                                                        return;
                                                    }
                                                }
                                            }
                                            if (!detailChecking[0]) {
                                                statusText.setText(
                                                        reason
                                                                + "，正在匹配《"
                                                                + title
                                                                + "》其他片源（"
                                                                + finishedCount[0]
                                                                + "/"
                                                                + candidates.size()
                                                                + "）…");
                                            }
                                            if (allDone[0] && !detailChecking[0])
                                                tryNextHitRef[0].run();
                                        }),
                        6000,
                        15000,
                        8,
                        maxConc);
        coordRef[0] = coordinator;
        if (recovery.remaining(android.os.SystemClock.elapsedRealtime()) == 0) {
            deadline[0].run();
        } else if (review != null) {
            finishedCount[0] = 1;
            allDone[0] = true;
            hits.add(review);
            tryNextHitRef[0].run();
        } else {
            if (!remainingSites.isEmpty())
                coordinator.start(remainingSites, HistoryResumeMatcher.cleanSearchTitle(title));
            if (!hits.isEmpty() || allDone[0]) a.ui.post(tryNextHitRef[0]);
        }
    }

    static void playBookmark(
            MainActivity a, Cms.Site site, Cms.Video video, WatchHistory.Entry bookmark) {
        HistoryResumeMatcher.EpisodeMatch matched =
                HistoryResumeMatcher.matchEpisode(video, bookmark);
        if (matched == null) {
            a.notice("上次的线路或集数已变更，请在下方重新选集。");
            return;
        }
        a.historyFallbackBookmark = WatchHistory.cloneEntry(bookmark);
        a.historyFallbackInFlight = false;
        int matchedEpIdx =
                matched.line.episodes != null ? matched.line.episodes.indexOf(matched.episode) : -1;
        a.resumeAt =
                HistoryResumeMatcher.resolveResumePositionMs(
                        matched.line, matched.episode, matchedEpIdx, bookmark);
        a.resolvePlayer(site, video, matched.line, matched.episode);
    }

    private static String historyProgressBadge(WatchHistory.Entry e) {
        if (e.complete()) return "已看完";
        if (e.duration > 0) {
            int pct = Math.max(1, Math.min(99, Math.round(e.position * 100f / e.duration)));
            return "已看 " + pct + "%";
        }
        if (e.position > 0) return "已看 " + PlaybackController.formatTime(e.position);
        return "刚刚观看";
    }

    private static String historyTimeSummary(WatchHistory.Entry e) {
        String ep = e.episode == null ? "" : e.episode.trim();
        if (e.complete()) return ep.isEmpty() ? "已看完" : ep + " · 已看完";
        if (e.duration > 0)
            return PlaybackController.formatTime(e.position)
                    + " / "
                    + PlaybackController.formatTime(e.duration);
        if (e.position > 0) return "观看至 " + PlaybackController.formatTime(e.position);
        return ep.isEmpty() ? "继续观看" : ep;
    }

    private static void confirmClearHistory(MainActivity a) {
        new MobileWebsiteDialog(a)
                .setTitle("清空观看历史？")
                .setMessage(
                        a.privateMode
                                ? "清空此空间的观看历史，收藏不受影响。"
                                : "清空当前观看历史，收藏不受影响。已开启观影同步时，账号下的其他设备也会同步删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "清空",
                        (d, n) -> {
                            final boolean wasCorrupted =
                                    WatchHistory.isCorrupted()
                                            || a.prefs.getBoolean(
                                                    WatchHistory.CORRUPTED_PREF, false);
                            final List<WatchHistory.Entry> prev =
                                    wasCorrupted
                                            ? java.util.Collections.emptyList()
                                            : a.watchHistory();
                            a.clearWatchHistory(
                                    () -> {
                                        if (!wasCorrupted) {
                                            CloudSyncDialog.onHistoryCleared(a, prev);
                                        }
                                        a.refresh();
                                    });
                        })
                .show();
    }

    private static void manageHistoryEntry(MainActivity a, WatchHistory.Entry e) {
        new MobileWebsiteDialog(a)
                .setTitle(e.title == null || e.title.isEmpty() ? "观看记录" : e.title)
                .setItems(
                        new String[] {"继续观看", "移除此记录"},
                        (d, n) -> {
                            if (n == 0) {
                                resumeHistory(a, e);
                                return;
                            }
                            confirmRemoveHistory(a, e);
                        })
                .setNegativeButton("返回", null)
                .show();
    }

    private static void confirmRemoveHistory(MainActivity a, WatchHistory.Entry e) {
        new MobileWebsiteDialog(a)
                .setTitle("移除观看记录？")
                .setMessage(
                        a.privateMode
                                ? "移除此空间的这条记录，收藏不受影响。"
                                : "移除这条记录，保留收藏和下载。开启观影同步时，当前账号的其他设备也会同步删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "移除此记录",
                        (dialog, which) -> {
                            List<Cms.Site> avail = a.config != null ? a.config.sites : null;
                            List<String> keys =
                                    CrossSourceHistoryMerger.matchingKeysForRemoval(
                                            a.watchHistory(),
                                            e,
                                            avail,
                                            CrossSourceHistoryMerger.isEnabled(a));
                            CloudSyncDialog.removeHistoriesWithTombstone(a, keys, a::refresh);
                        })
                .show();
    }

    static void historyPage(MainActivity a) {
        a.renderPage("观看历史", "CONTINUE WATCHING");
        renderHistoryRows(a);
    }

    static void renderHistoryRows(MainActivity a) {
        List<WatchHistory.Entry> entries =
                CrossSourceHistoryMerger.collapseForDisplay(
                        a.watchHistory(),
                        a.config != null ? a.config.sites : null,
                        CrossSourceHistoryMerger.isEnabled(a));
        if (entries.isEmpty()) {
            boolean corrupted =
                    WatchHistory.isCorrupted()
                            || a.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false);
            a.paragraph(corrupted ? "观看历史数据异常，已暂停更新并保留本地损坏备份。可重置历史后恢复记录。" : "播放后会在这里记录集数和进度。");
            if (corrupted) {
                a.addButton(
                        a.body,
                        a.navButton(
                                "重置观看历史（保留损坏备份）",
                                "history-reset-corrupted",
                                () -> confirmClearHistory(a)));
            }
            if (!a.privateMode) {
                a.addButton(
                        a.body,
                        a.navButton(
                                "记录管理",
                                "history-cloud-sync",
                                () -> CloudSyncDialog.show(a, a::refresh)));
            }
            return;
        }
        if (a.isTvDevice()) {
            LinearLayout topBar = a.row();
            topBar.setClipChildren(false);
            topBar.setClipToPadding(false);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            TextView summary =
                    a.text(entries.size() + " 部观看记录 · 确认继续观看，长按确认或按菜单键管理", 13, MainActivity.MUTED);
            topBar.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
            if (!a.privateMode) {
                Button syncBtn =
                        a.navButton(
                                "记录管理",
                                "history-cloud-sync",
                                () -> CloudSyncDialog.show(a, a::refresh));
                LinearLayout.LayoutParams syncLp = new LinearLayout.LayoutParams(-2, a.dp(36));
                syncLp.rightMargin = a.dp(8);
                topBar.addView(syncBtn, syncLp);
            }
            Button clearBtn = a.navButton("清空观看历史", "history-clear", () -> confirmClearHistory(a));
            topBar.addView(clearBtn, new LinearLayout.LayoutParams(-2, a.dp(36)));
            a.body.addView(topBar, new LinearLayout.LayoutParams(-1, -2));
            a.gap(a.body, 10);

            float screen = a.windowWidth() / a.getResources().getDisplayMetrics().density;
            int columns = Math.max(4, Math.min(6, a.prefs.getInt(Prefs.HOME_COLUMNS, 6)));
            int width = Math.max(108, (int) ((screen - 92) / columns) - 20);
            int height = Math.round(width * 1.5f);
            LinearLayout row = null;
            for (int i = 0; i < entries.size(); i++) {
                final WatchHistory.Entry e = entries.get(i);
                if (i % columns == 0) {
                    row = a.row();
                    row.setGravity(Gravity.TOP);
                    row.setClipChildren(false);
                    row.setClipToPadding(false);
                    a.body.addView(row);
                }
                LinearLayout card = a.vertical();
                card.setPadding(a.dp(5), a.dp(5), a.dp(5), a.dp(8));
                card.setGravity(Gravity.CENTER_HORIZONTAL);
                card.setClipChildren(false);
                card.setClipToPadding(false);
                card.setId(View.generateViewId());
                card.setTag("history:" + e.key());
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                card.setClickable(true);
                TvFocusFrame.attachCard(card, "history-grid");

                FrameLayout art = new FrameLayout(a);
                GradientDrawable artBg =
                        new GradientDrawable(
                                GradientDrawable.Orientation.TL_BR,
                                new int[] {0xff282d38, 0xff171a22});
                artBg.setCornerRadius(a.dp(10));
                art.setBackground(artBg);
                art.setClipToOutline(true);

                TextView fallback =
                        a.text(
                                e.title == null || e.title.isEmpty() ? "影片" : e.title,
                                13,
                                0x55ffffff);
                fallback.setGravity(Gravity.CENTER);
                fallback.setMaxLines(2);
                fallback.setEllipsize(TextUtils.TruncateAt.END);
                fallback.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(28));
                art.addView(fallback, new FrameLayout.LayoutParams(-1, -1));

                ImageView poster = new ImageView(a);
                poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
                art.addView(poster, new FrameLayout.LayoutParams(-1, -1));
                a.poster(e.poster, poster);

                String ep = e.episode == null ? "" : e.episode.trim();
                if (!ep.isEmpty()) {
                    TextView epBadge = a.text(ep, 10.5f, 0xffedf1f7);
                    epBadge.setSingleLine(true);
                    epBadge.setEllipsize(TextUtils.TruncateAt.END);
                    epBadge.setMaxWidth(a.dp(Math.max(48, width - 16)));
                    epBadge.setPadding(a.dp(7), a.dp(2.5f), a.dp(7), a.dp(2.5f));
                    GradientDrawable badgeBg = new GradientDrawable();
                    badgeBg.setColor(0xd214171f);
                    badgeBg.setCornerRadius(a.dp(6));
                    badgeBg.setStroke(Math.max(1, a.dp(.8f)), 0x24ffffff);
                    epBadge.setBackground(badgeBg);
                    FrameLayout.LayoutParams bp =
                            new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                    bp.setMargins(a.dp(6), a.dp(6), a.dp(6), 0);
                    art.addView(epBadge, bp);
                }

                LinearLayout overlay = a.vertical();
                overlay.setGravity(Gravity.BOTTOM);
                overlay.setPadding(a.dp(8), a.dp(14), a.dp(8), a.dp(7));
                GradientDrawable scrim =
                        new GradientDrawable(
                                GradientDrawable.Orientation.TOP_BOTTOM,
                                new int[] {0x00000000, 0xaa0e1016, 0xeb0b0d12});
                overlay.setBackground(scrim);

                TextView progLabel = a.text(historyProgressBadge(e), 10.5f, 0xfff3f5f9);
                progLabel.setTypeface(null, Typeface.BOLD);
                progLabel.setSingleLine(true);
                progLabel.setEllipsize(TextUtils.TruncateAt.END);
                overlay.addView(progLabel, new LinearLayout.LayoutParams(-1, -2));

                FrameLayout track = new FrameLayout(a);
                track.setBackground(a.bg(0x3affffff, 2));
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, a.dp(3.5f));
                tp.topMargin = a.dp(4);
                float ratio =
                        e.complete()
                                ? 1f
                                : e.duration > 0
                                        ? Math.max(
                                                .04f, Math.min(1f, (float) e.position / e.duration))
                                        : (e.position > 0 ? .18f : 0f);
                if (ratio > 0f) {
                    View fill = new View(a);
                    fill.setBackground(a.bg(0xfff5f7fb, 2));
                    int barInnerPx = Math.max(a.dp(6), a.dp(width - 16));
                    int fillPx = Math.max(a.dp(4), Math.round(barInnerPx * ratio));
                    track.addView(fill, new FrameLayout.LayoutParams(fillPx, -1, Gravity.LEFT));
                }
                overlay.addView(track, tp);
                art.addView(overlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

                card.addView(art, new LinearLayout.LayoutParams(a.dp(width), a.dp(height)));

                TextView title =
                        a.text(
                                e.title == null || e.title.isEmpty() ? "未命名影片" : e.title,
                                13,
                                MainActivity.WHITE);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                title.setPadding(a.dp(2), a.dp(8), a.dp(2), 0);
                card.addView(title, new LinearLayout.LayoutParams(-1, -2));

                TextView sub = a.text(historyTimeSummary(e), 11, MainActivity.MUTED);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                sub.setPadding(a.dp(2), a.dp(2), a.dp(2), 0);
                card.addView(sub, new LinearLayout.LayoutParams(-1, -2));

                card.setOnClickListener(v -> resumeHistory(a, e));
                card.setOnLongClickListener(
                        v -> {
                            manageHistoryEntry(a, e);
                            return true;
                        });
                a.pressFeedback(card);
                card.setOnKeyListener(
                        (v, key, event) -> {
                            if (key == KeyEvent.KEYCODE_MENU) {
                                if (event.getAction() == KeyEvent.ACTION_UP)
                                    manageHistoryEntry(a, e);
                                return true;
                            }
                            return false;
                        });
                card.setOnFocusChangeListener(
                        (v, f) ->
                                FocusMotion.style(
                                        a,
                                        card,
                                        f,
                                        0,
                                        0xff29292f,
                                        14,
                                        MainActivity.WHITE,
                                        MainActivity.WHITE,
                                        true,
                                        1.035f));
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
                size.setMargins(a.dp(4), a.dp(5), a.dp(4), a.dp(16));
                row.addView(card, size);
                if (i == 0 && a.current != null && a.current.focus == null)
                    a.ui.post(card::requestFocus);
            }
            if (row != null)
                for (int i = entries.size() % columns; i > 0 && i < columns; i++) {
                    LinearLayout.LayoutParams blank = new LinearLayout.LayoutParams(0, 1, 1);
                    blank.setMargins(a.dp(4), a.dp(5), a.dp(4), a.dp(16));
                    row.addView(new View(a), blank);
                }
            return;
        }
        LinearLayout topActions = a.row();
        if (!a.privateMode) {
            a.addButton(
                    topActions,
                    a.navButton(
                            "记录管理",
                            "history-cloud-sync",
                            () -> CloudSyncDialog.show(a, a::refresh)));
        }
        a.addButton(
                topActions, a.navButton("清空观看历史", "history-clear", () -> confirmClearHistory(a)));
        a.body.addView(topActions);
        for (WatchHistory.Entry e : entries) {
            LinearLayout line = a.row();
            line.setClipChildren(false);
            line.setClipToPadding(false);
            line.setPadding(0, a.dp(6), 0, a.dp(6));
            Button item =
                    a.button(
                            e.title + " · " + historyLabel(e),
                            "history:" + e.key(),
                            () -> resumeHistory(a, e));
            item.setSingleLine(true);
            item.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(item, new LinearLayout.LayoutParams(0, a.dp(52), 1));
            a.addButton(
                    line,
                    a.navButton(
                            "移除",
                            "history-remove:" + e.key(),
                            () -> {
                                List<Cms.Site> avail = a.config != null ? a.config.sites : null;
                                List<String> keys =
                                        CrossSourceHistoryMerger.matchingKeysForRemoval(
                                                a.watchHistory(),
                                                e,
                                                avail,
                                                CrossSourceHistoryMerger.isEnabled(a));
                                CloudSyncDialog.removeHistoriesWithTombstone(a, keys, a::refresh);
                            }));
            a.body.addView(line);
            a.gap(a.body, 8);
        }
    }
}
