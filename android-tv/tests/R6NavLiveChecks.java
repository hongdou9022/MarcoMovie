package com.cloud.movie.tv;

import android.view.KeyEvent;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure-JVM regression checks for M5-R6 (Home Nav Dual-Mode, Live Drawer/Ordering & 10-Foot UI). */
public final class R6NavLiveChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readSrc(String name) throws Exception {
        Path p = Paths.get("android-tv/src/main/java/com/cloud/movie/tv").resolve(name);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static LiveCatalog.Channel makeChannel(String id, String name, String url) {
        LiveCatalog.Channel ch = new LiveCatalog.Channel();
        ch.id = id;
        ch.name = name;
        LiveCatalog.Stream st = new LiveCatalog.Stream();
        st.url = url;
        st.label = "主线";
        ch.streams.add(st);
        return ch;
    }

    private static LiveCatalog.Catalog sampleCatalog() {
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        LiveCatalog.Group g1 = new LiveCatalog.Group();
        g1.name = "央视频道";
        g1.channels.add(makeChannel("c1", "CCTV-1", "http://example.invalid/cctv1.m3u8"));
        g1.channels.add(makeChannel("c2", "CCTV-2", "http://example.invalid/cctv2.m3u8"));
        g1.channels.add(makeChannel("c5", "CCTV-5", "http://example.invalid/cctv5.m3u8"));

        LiveCatalog.Group g2 = new LiveCatalog.Group();
        g2.name = "卫视频道";
        g2.channels.add(makeChannel("hn", "湖南卫视", "http://example.invalid/hunan.m3u8"));
        g2.channels.add(makeChannel("zj", "浙江卫视", "http://example.invalid/zhejiang.m3u8"));

        LiveCatalog.Group g3 = new LiveCatalog.Group();
        g3.name = "测试隐藏";
        g3.channels.add(makeChannel("hd1", "测试台", "http://example.invalid/test.m3u8"));

        cat.groups.add(g1);
        cat.groups.add(g2);
        cat.groups.add(g3);
        return cat;
    }

    private static void testNavConfigAndHomeDock() throws Exception {
        List<TvNavConfig.Module> defs = TvNavConfig.defaultModules();
        check(defs.size() == 10, "TvNavConfig.defaultModules includes push and sources");
        check(
                TvNavConfig.isDefault(defs)
                        && TvNavConfig.visibleModules(defs).size() == 9
                        && !TvNavConfig.keysOf(TvNavConfig.visibleModules(defs))
                                .contains("nav-accounts"),
                "Home hides only the cloud tab by default");
        List<TvNavConfig.Module> enabled = TvNavConfig.setVisible(defs, "nav-accounts", true);
        check(
                !TvNavConfig.isDefault(enabled)
                        && TvNavConfig.visibleModules(
                                                TvNavConfig.parseJson(TvNavConfig.toJson(enabled)))
                                        .size()
                                == 10,
                "Explicitly showing cloud is a saved choice");
        check(
                TvNavConfig.visibleModules(TvNavConfig.parseJson("[{\"key\":\"nav-accounts\"}]"))
                                        .size()
                                == 9
                        && TvNavConfig.visibleModules(
                                                TvNavConfig.parseJson(
                                                        "[{\"key\":\"nav-accounts\",\"visible\":true}]"))
                                        .size()
                                == 10,
                "Legacy order-only data uses new defaults, explicit visibility survives");
        boolean hasSources = false;
        for (TvNavConfig.Module m : defs) {
            if ("nav-sources".equals(m.key)
                    && "片源".equals(m.label)
                    && m.iconKind == HomeDock.ICON_SOURCES) {
                hasSources = true;
            }
        }
        check(hasSources, "TvNavConfig has nav-sources ('片源', HomeDock.ICON_SOURCES)");

        List<TvNavConfig.Module> moved = TvNavConfig.move(defs, 9, 1);
        List<TvNavConfig.Module> renamed = TvNavConfig.rename(moved, "nav-sources", "换片源");
        String json = TvNavConfig.toJson(renamed);
        List<TvNavConfig.Module> roundtrip = TvNavConfig.parseJson(json);
        check(
                roundtrip.size() == 10
                        && "nav-settings".equals(roundtrip.get(1).key)
                        && "换片源".equals(roundtrip.get(2).label),
                "TvNavConfig roundtrips custom order and nav-sources rename");

        List<TvNavConfig.Module> hidden = roundtrip;
        for (TvNavConfig.Module m : roundtrip)
            hidden = TvNavConfig.setVisible(hidden, m.key, false);
        hidden = TvNavConfig.parseJson(TvNavConfig.toJson(hidden));
        List<TvNavConfig.Module> fixed = TvNavConfig.visibleModules(hidden);
        check(
                fixed.size() == 2
                        && "nav-home".equals(fixed.get(0).key)
                        && "nav-settings".equals(fixed.get(1).key)
                        && TvNavConfig.tabPreview(hidden).contains("2/10")
                        && !TvNavConfig.tabPreview(hidden).contains("换片源"),
                "Only Home and Settings stay fixed when optional tabs are hidden");
        check(
                TvNavConfig.toJson(TvNavConfig.showAll(hidden))
                                .equals(
                                        TvNavConfig.toJson(
                                                TvNavConfig.setVisible(
                                                        roundtrip, "nav-accounts", true)))
                        && TvNavConfig.visibleModules(TvNavConfig.showAll(hidden)).size() == 10
                        && TvNavConfig.tabPreview(TvNavConfig.showAll(hidden)).contains("换片源"),
                "Show all preserves custom names and order");

        List<TvNavConfig.Module> repaired =
                TvNavConfig.parseJson(
                        "{\"items\":[{\"key\":\"nav-home\",\"label\":\"首页\"},{\"key\":\"bogus\",\"label\":\"X\"}]}");
        boolean restoredSources = false;
        for (TvNavConfig.Module m : repaired) {
            if ("nav-sources".equals(m.key)) restoredSources = true;
        }
        check(
                repaired.size() == 10 && restoredSources,
                "TvNavConfig.parseJson restores missing nav-sources module from partial JSON");

        String emojiTrunc = TvNavConfig.sanitizeLabel("一二三四五六七\uD83C\uDFAC", "默认");
        check(
                "一二三四五六七".equals(emojiTrunc)
                        && !Character.isHighSurrogate(emojiTrunc.charAt(emojiTrunc.length() - 1)),
                "TvNavConfig.sanitizeLabel does not split UTF-16 surrogate pairs at boundary");

        String multiEmoji =
                TvNavConfig.sanitizeLabel(
                        "\uD83C\uDFAC\uD83C\uDFAC\uD83C\uDFAC\uD83C\uDFAC\uD83C\uDFAC", "默认");
        check(
                multiEmoji.length() == 8 && multiEmoji.codePointCount(0, multiEmoji.length()) == 4,
                "TvNavConfig.sanitizeLabel preserves complete surrogate pairs up to MAX_LABEL_LEN");

        String[] labels = HomeDock.tvNavLabels();
        String[] keys = HomeDock.tvNavKeys();
        check(
                labels.length == 10
                        && keys.length == 10
                        && "nav-sources".equals(keys[1])
                        && "片源".equals(labels[1]),
                "HomeDock.tvNavLabels and tvNavKeys align with push and sources");

        HomeDock.AdaptiveTopMetrics m1080 =
                HomeDock.computeAdaptiveTopMetrics(1920, 1080, 2.0f, 1.0f, 1.0f, 9);
        HomeDock.AdaptiveTopMetrics m720 =
                HomeDock.computeAdaptiveTopMetrics(1280, 720, 1.5f, 1.0f, 1.0f, 9);
        HomeDock.AdaptiveTopMetrics m120 =
                HomeDock.computeAdaptiveTopMetrics(1920, 1080, 2.4f, 1.0f, 1.0f, 9);
        check(
                m1080.fitScale >= 0.85f
                        && m720.fitScale > 0.60f
                        && m120.fitScale > 0.60f
                        && m120.topSafeInsetDp >= m120.topMarginDp + m120.crossDp + 16,
                "HomeDock.computeAdaptiveTopMetrics scales cleanly for 9 items across 720p/1080p/120%");

        String dockSrc = readSrc("HomeDock.java");
        String customizerSrc = readSrc("TvNavCustomizeDialog.java");
        String welcomeSrc = readSrc("TvV17WelcomeHomeScreen.java");
        check(
                dockSrc.contains("int contentLeftInsetPx()")
                        && dockSrc.contains("int topOverlayInsetDp()")
                        && dockSrc.contains("void handleSourceNav()")
                        && dockSrc.contains("void revealTopBarFromUp()")
                        && dockSrc.contains("rail.setBackground(null)")
                        && dockSrc.contains("DockLens")
                        && dockSrc.contains("warehouseStatusView")
                        && customizerSrc.contains(".setWide(true)")
                        && customizerSrc.contains("HorizontalScrollView")
                        && welcomeSrc.contains("a.homeDock.leftEdge(")
                        && welcomeSrc.contains("revealTopBarFromUp()"),
                "HomeDock, TvNavCustomizeDialog, and TvV17WelcomeHomeScreen wire dual-mode nav cleanly");
    }

    private static void testLivePreferencesFavoritesAndOrdering() {
        check(Prefs.KEYS.length == 46, "Prefs.KEYS remains strictly at 46 keys");
        check(
                !LivePreferences.ORDER_PREF_FILE.equals(Prefs.FILE),
                "LivePreferences uses dedicated SharedPreferences file outside Prefs.FILE");

        LiveCatalog.Catalog raw = sampleCatalog();
        Set<String> favs = new LinkedHashSet<>();
        favs = LivePreferences.toggleFavorite(favs, "湖南卫视");
        favs = LivePreferences.toggleFavorite(favs, "CCTV-1");
        Set<String> blocked = new LinkedHashSet<>(Collections.singletonList("测试隐藏"));

        List<LiveCatalog.Group> groups = LivePreferences.buildDisplayGroups(raw, favs, blocked, "");
        check(groups.size() == 3, "Blocked group excluded and ★ 收藏频道 prepended");
        LiveCatalog.Group favGroup = groups.get(0);
        check(
                LivePreferences.FAVORITES_GROUP_NAME.equals(favGroup.name)
                        && favGroup.channels.size() == 2
                        && "湖南卫视".equals(favGroup.channels.get(0).name)
                        && "CCTV-1".equals(favGroup.channels.get(1).name),
                "★ 收藏频道 preserves user insertion order instead of M3U catalog order");

        // Custom ordering: UP / DOWN / TOP / BOTTOM / RESET on both ★ 收藏频道 and regular group
        Map<String, List<String>> orders = Collections.emptyMap();
        orders =
                LivePreferences.reorderChannelInGroup(
                        orders,
                        LivePreferences.FAVORITES_GROUP_NAME,
                        favGroup.channels,
                        1,
                        LivePreferences.ORDER_UP);
        List<LiveCatalog.Group> afterFavUp =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", orders);
        check(
                "CCTV-1".equals(afterFavUp.get(0).channels.get(0).name)
                        && "湖南卫视".equals(afterFavUp.get(0).channels.get(1).name),
                "ORDER_UP reorders channel inside ★ 收藏频道");

        // Boundary no-op UP at 0
        orders =
                LivePreferences.reorderChannelInGroup(
                        orders,
                        LivePreferences.FAVORITES_GROUP_NAME,
                        afterFavUp.get(0).channels,
                        0,
                        LivePreferences.ORDER_UP);
        List<LiveCatalog.Group> afterBoundaryUp =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", orders);
        check(
                "CCTV-1".equals(afterBoundaryUp.get(0).channels.get(0).name),
                "ORDER_UP at index 0 is safe boundary no-op");

        // Regular group TOP & BOTTOM
        LiveCatalog.Group cctvGroup = afterBoundaryUp.get(1);
        orders =
                LivePreferences.reorderChannelInGroup(
                        orders, "央视频道", cctvGroup.channels, 2, LivePreferences.ORDER_TOP);
        List<LiveCatalog.Group> afterCctvTop =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", orders);
        check(
                "CCTV-5".equals(afterCctvTop.get(1).channels.get(0).name)
                        && "CCTV-1".equals(afterCctvTop.get(1).channels.get(1).name)
                        && "CCTV-2".equals(afterCctvTop.get(1).channels.get(2).name),
                "ORDER_TOP moves regular-group channel to index 0");

        orders =
                LivePreferences.reorderChannelInGroup(
                        orders,
                        "央视频道",
                        afterCctvTop.get(1).channels,
                        0,
                        LivePreferences.ORDER_BOTTOM);
        List<LiveCatalog.Group> afterCctvBottom =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", orders);
        check(
                "CCTV-1".equals(afterCctvBottom.get(1).channels.get(0).name)
                        && "CCTV-5".equals(afterCctvBottom.get(1).channels.get(2).name),
                "ORDER_BOTTOM moves channel to last position");

        // JSON roundtrip
        String serialized = LivePreferences.serializeGroupOrders(orders);
        Map<String, List<String>> parsed = LivePreferences.readGroupOrders(serialized);
        List<LiveCatalog.Group> fromJson =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", parsed);
        check(
                "CCTV-1".equals(fromJson.get(0).channels.get(0).name)
                        && "CCTV-5".equals(fromJson.get(1).channels.get(2).name),
                "Group custom orders survive JSON serialization roundtrip");

        // ORDER_RESET only resets target group, keeping ★ 收藏频道 custom order intact
        orders =
                LivePreferences.reorderChannelInGroup(
                        parsed, "央视频道", null, 0, LivePreferences.ORDER_RESET);
        List<LiveCatalog.Group> afterReset =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "", orders);
        check(
                "CCTV-1".equals(afterReset.get(0).channels.get(0).name)
                        && "CCTV-1".equals(afterReset.get(1).channels.get(0).name)
                        && "CCTV-2".equals(afterReset.get(1).channels.get(1).name)
                        && "CCTV-5".equals(afterReset.get(1).channels.get(2).name),
                "ORDER_RESET resets only target group while keeping other custom orders");

        // Verify rawCatalog was never mutated
        check(
                "CCTV-1".equals(raw.groups.get(0).channels.get(0).name)
                        && "CCTV-2".equals(raw.groups.get(0).channels.get(1).name)
                        && "CCTV-5".equals(raw.groups.get(0).channels.get(2).name),
                "buildDisplayGroups never mutates rawCatalog");

        // Duplicate channel names & URLs disambiguation
        LiveCatalog.Channel d1 = makeChannel("", "体育台", "http://example.invalid/sport1.m3u8");
        LiveCatalog.Channel d2 = makeChannel("", "体育台", "http://example.invalid/sport2.m3u8");
        LiveCatalog.Channel d3 = makeChannel("", "体育台", "http://example.invalid/sport1.m3u8");
        List<LiveCatalog.Channel> dupList = Arrays.asList(d1, d2, d3);
        List<String> dupKeys = LivePreferences.assignGroupChannelKeys(dupList);
        check(
                dupKeys.size() == 3 && new LinkedHashSet<>(dupKeys).size() == 3,
                "assignGroupChannelKeys generates 3 distinct keys for duplicate channel names/URLs");
        Map<String, List<String>> dupOrders =
                LivePreferences.reorderChannelInGroup(
                        Collections.emptyMap(), "体育", dupList, 2, LivePreferences.ORDER_TOP);
        List<LiveCatalog.Channel> reorderedDups =
                LivePreferences.applyGroupChannelOrder(dupList, dupOrders.get("体育"));
        check(
                reorderedDups.get(0) == d3
                        && reorderedDups.get(1) == d1
                        && reorderedDups.get(2) == d2,
                "Duplicate channel entries reorder cleanly without collapsing or swapping wrong item");
    }

    private static void testLiveSessionAndActiveGroupStability() throws Exception {
        LiveCatalog.Source src = new LiveCatalog.Source();
        src.name = "默认源";
        src.url = "http://example.invalid/live.m3u";
        LiveCatalog.Catalog raw = sampleCatalog();
        LiveCatalog.Channel c1 = raw.groups.get(0).channels.get(0);
        LiveCatalog.Channel c2 = raw.groups.get(0).channels.get(1);
        LiveCatalog.Channel hn = raw.groups.get(1).channels.get(0);
        LiveCatalog.Channel hidden = raw.groups.get(2).channels.get(0);

        Set<String> favs = new LinkedHashSet<>();
        favs = LivePreferences.toggleFavorite(favs, "湖南卫视");
        favs = LivePreferences.toggleFavorite(favs, "CCTV-1");
        Set<String> blocked = new LinkedHashSet<>(Collections.singletonList("测试隐藏"));

        LiveSession session = new LiveSession(src, raw, favs, blocked, Collections.emptyMap());
        LiveCatalog.Channel c5 = raw.groups.get(0).channels.get(2);
        LiveCatalog.Channel zj = raw.groups.get(1).channels.get(1);
        check(
                session.groups.size() == 3
                        && LiveSession.FAVORITES_GROUP_NAME.equals(session.groups.get(0).name)
                        && session.groups.get(0).channels.get(0) == hn
                        && session.groups.get(0).channels.get(1) == c1
                        && session.channels.size() == 5
                        && !session.channels.contains(hidden)
                        && session.channels.get(0) == c1
                        && session.channels.get(1) == c2
                        && session.channels.get(2) == c5
                        && session.channels.get(3) == hn
                        && session.channels.get(4) == zj,
                "LiveSession places ★ 收藏频道 first in groups while keeping natural real-group order in channels");

        testFavoriteChannelSteppingNoSkip();

        session.index = session.channels.indexOf(c2);
        LiveEpgService.Guide fakeGuide = new LiveEpgService.Guide();
        session.epgGuide = fakeGuide;
        session.digit(3);

        // Move CCTV-5 to top of 央视频道 and refresh while watching CCTV-2
        Map<String, List<String>> orders =
                LivePreferences.reorderChannelInGroup(
                        Collections.emptyMap(),
                        "央视频道",
                        raw.groups.get(0).channels,
                        2,
                        LivePreferences.ORDER_TOP);
        session.refresh(favs, blocked, orders);
        check(
                session.epgGuide == fakeGuide
                        && "3".equals(session.digits)
                        && session.channels.get(session.index) == c2,
                "LiveSession.refresh preserves epgGuide, digits, and follows playing channel to new index");

        // Backward-compatibility of 2-arg and 3-arg constructors
        LiveSession legacy = new LiveSession(src, raw);
        LiveSession legacyPick = LiveSession.forChannel(src, raw, hn);
        check(
                legacy.channels.size() == 6 && legacyPick.channels.get(legacyPick.index) == hn,
                "2-arg LiveSession and 3-arg LiveSession.forChannel remain backward-compatible");

        // TvV17LiveScreen.resolveActiveGroupIndex stability across first/last favorite toggles
        List<LiveCatalog.Group> noFavGroups =
                LivePreferences.buildDisplayGroups(raw, Collections.emptySet(), blocked, "");
        List<LiveCatalog.Group> withFavGroups =
                LivePreferences.buildDisplayGroups(raw, favs, blocked, "");
        check(
                TvV17LiveScreen.resolveActiveGroupIndex(withFavGroups, "央视频道", 0) == 1
                        && TvV17LiveScreen.resolveActiveGroupIndex(noFavGroups, "卫视频道", 2) == 1
                        && TvV17LiveScreen.resolveActiveGroupIndex(
                                        noFavGroups, LivePreferences.FAVORITES_GROUP_NAME, 0)
                                == 0
                        && TvV17LiveScreen.resolveActiveGroupIndex(
                                        Collections.emptyList(), "央视频道", 3)
                                == 0,
                "TvV17LiveScreen.resolveActiveGroupIndex eliminates activeGroupIdx jump on first/last favorite");

        // Favorite channel with empty streams in group 1 must not shadow playable duplicate in
        // group 2
        LiveCatalog.Catalog shadowCat = new LiveCatalog.Catalog();
        LiveCatalog.Group emptyGrp = new LiveCatalog.Group();
        emptyGrp.name = "组1";
        LiveCatalog.Channel unplayableCctv1 = new LiveCatalog.Channel();
        unplayableCctv1.id = "empty-1";
        unplayableCctv1.name = "CCTV-1";
        emptyGrp.channels.add(unplayableCctv1);

        LiveCatalog.Group playableGrp = new LiveCatalog.Group();
        playableGrp.name = "组2";
        LiveCatalog.Channel playableCctv1 =
                makeChannel("ok-1", "CCTV-1", "http://example.invalid/cctv1-ok.m3u8");
        playableGrp.channels.add(playableCctv1);

        shadowCat.groups.add(emptyGrp);
        shadowCat.groups.add(playableGrp);
        Set<String> shadowFavs = LivePreferences.toggleFavorite(Collections.emptySet(), "CCTV-1");
        List<LiveCatalog.Group> shadowDisplay =
                LiveSession.buildDisplayGroups(shadowCat, shadowFavs, null, "", null);
        check(
                !shadowDisplay.isEmpty()
                        && LiveSession.FAVORITES_GROUP_NAME.equals(shadowDisplay.get(0).name)
                        && shadowDisplay.get(0).channels.size() == 1
                        && shadowDisplay.get(0).channels.get(0) == playableCctv1,
                "LiveSession.buildDisplayGroups prefers playable channel over earlier empty-streams duplicate");
        LiveSession shadowSession = new LiveSession(src, shadowCat, shadowFavs, null, null);
        check(
                shadowSession.groups.size() == 2
                        && LiveSession.FAVORITES_GROUP_NAME.equals(shadowSession.groups.get(0).name)
                        && shadowSession.groups.get(0).channels.get(0) == playableCctv1,
                "LiveSession retains ★ 收藏频道 with playable channel when shadowed by empty-streams entry");
    }

    private static void testFavoriteChannelSteppingNoSkip() throws Exception {
        LiveCatalog.Source src = new LiveCatalog.Source();
        src.name = "央视卫视";
        src.url = "http://example.invalid/cctv.m3u";
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        LiveCatalog.Group cctv = new LiveCatalog.Group();
        cctv.name = "央视频道";
        LiveCatalog.Channel c4 = makeChannel("c4", "CCTV5", "http://example.invalid/cctv5.m3u8");
        LiveCatalog.Channel c5 = makeChannel("c5", "CCTV6", "http://example.invalid/cctv6.m3u8");
        LiveCatalog.Channel c6 = makeChannel("c6", "CCTV7", "http://example.invalid/cctv7.m3u8");
        cctv.channels.add(c4);
        cctv.channels.add(c5);
        cctv.channels.add(c6);
        LiveCatalog.Group ws = new LiveCatalog.Group();
        ws.name = "卫视频道";
        LiveCatalog.Channel hn = makeChannel("hn", "湖南卫视", "http://example.invalid/hn.m3u8");
        LiveCatalog.Channel zj = makeChannel("zj", "浙江卫视", "http://example.invalid/zj.m3u8");
        ws.channels.add(hn);
        ws.channels.add(zj);
        cat.groups.add(cctv);
        cat.groups.add(ws);

        // 1. Single favorite CCTV6 between CCTV5 and CCTV7 must NOT be skipped when stepping
        // UP/DOWN
        Set<String> singleFav = LivePreferences.toggleFavorite(Collections.emptySet(), "CCTV6");
        LiveSession session =
                new LiveSession(
                        src, cat, singleFav, Collections.emptySet(), Collections.emptyMap());
        check(
                session.channels.size() == 5
                        && session.channels.get(0) == c4
                        && session.channels.get(1) == c5
                        && session.channels.get(2) == c6,
                "Favoriting CCTV6 keeps CCTV5 -> CCTV6 -> CCTV7 strictly adjacent with stable channel numbers");
        session.setActiveGroup("央视频道");
        session.index = session.channels.indexOf(c4);
        check(
                session.step(1) == 1 && session.channels.get(session.step(1)) == c5,
                "Stepping down from CCTV5 lands on favorited CCTV6 (never skips to CCTV7)");
        session.index = 1;
        check(
                session.step(1) == 2
                        && session.channels.get(session.step(1)) == c6
                        && session.step(-1) == 0
                        && session.channels.get(session.step(-1)) == c4,
                "Stepping down/up from favorited CCTV6 in 央视频道 goes to CCTV7 / CCTV5");
        session.index = 2;
        check(
                session.step(-1) == 1 && session.channels.get(session.step(-1)) == c5,
                "Stepping up from CCTV7 lands on favorited CCTV6 (never skips to CCTV5)");

        // Queued burst stepping from CCTV5 (+1 -> CCTV6, +1 -> CCTV7, -1 -> CCTV6)
        session.index = 0;
        check(
                session.queueStep(1)
                        && session.peekQueuedTarget() == 1
                        && session.queueStep(1)
                        && session.peekQueuedTarget() == 2
                        && session.queueStep(-1)
                        && session.takeQueuedStep() == 1,
                "Queued burst stepping visits favorited CCTV6 in both forward and reverse directions");

        // preferredGroupFor respects 央视频道 instead of hijacking to ★ 收藏频道
        LiveCatalog.Group prefReal = session.preferredGroupFor(session.groups, c5);
        check(
                prefReal != null && "央视频道".equals(prefReal.name),
                "Drawer preferredGroupFor stays in 央视频道 when watching favorited CCTV6 from 央视频道");

        // 1-channel favorites group fallback: entering ★ 收藏频道 with only 1 favorite must not trap
        // stepping
        session.setActiveGroup(LiveSession.FAVORITES_GROUP_NAME);
        session.index = 1;
        check(
                session.step(1) == 2 && session.step(-1) == 0,
                "Single-channel ★ 收藏频道 falls back to natural channel stepping instead of trapping on 1 channel");
        session.syncActiveGroupForChannel(c6);
        check(
                session.activeGroupName().isEmpty(),
                "syncActiveGroupForChannel exits ★ 收藏频道 once stepped onto a non-favorite channel");

        // 2. Multi-favorite group: explicitly entering ★ 收藏频道 cycles favorites in user order
        Set<String> twoFavs = new LinkedHashSet<>();
        twoFavs = LivePreferences.toggleFavorite(twoFavs, "湖南卫视");
        twoFavs = LivePreferences.toggleFavorite(twoFavs, "CCTV6");
        session.refresh(twoFavs, Collections.emptySet(), Collections.emptyMap());
        session.setActiveGroup(LiveSession.FAVORITES_GROUP_NAME);
        session.index = session.channels.indexOf(hn);
        check(
                session.step(1) == session.channels.indexOf(c5)
                        && session.step(-1) == session.channels.indexOf(c5),
                "Explicitly watching from ★ 收藏频道 (>=2 items) steps through favorite channels");
        check(
                session.queueStep(1)
                        && session.peekQueuedTarget() == session.channels.indexOf(c5)
                        && session.queueStep(1)
                        && session.takeQueuedStep() == session.channels.indexOf(hn),
                "Queued burst stepping in ★ 收藏频道 wraps cleanly across favorite order");
        LiveCatalog.Group prefFav = session.preferredGroupFor(session.groups, c5);
        check(
                prefFav != null && LiveSession.FAVORITES_GROUP_NAME.equals(prefFav.name),
                "preferredGroupFor preserves ★ 收藏频道 when explicitly browsing favorites");

        // Unfavoriting current channel while in ★ 收藏频道 exits favorites context cleanly
        session.index = session.channels.indexOf(c5);
        session.refresh(
                LivePreferences.toggleFavorite(twoFavs, "CCTV6"),
                Collections.emptySet(),
                Collections.emptyMap());
        check(
                session.activeGroupName().isEmpty()
                        && session.channels.get(session.index) == c5
                        && session.step(1) == session.channels.indexOf(c6),
                "Unfavoriting current channel in ★ 收藏频道 cleanly falls back to natural adjacent stepping");

        // fixedNumbersForGroup: ★ 收藏频道 freezes global numbers while 央视频道 allows swapping across
        // favorites
        session.refresh(twoFavs, Collections.emptySet(), Collections.emptyMap());
        check(
                session.fixedNumbersForGroup(LiveSession.FAVORITES_GROUP_NAME).contains(c5)
                        && session.fixedNumbersForGroup("央视频道").isEmpty(),
                "fixedNumbersForGroup preserves global numbers inside ★ 收藏频道 and unlocks consecutive swap in 央视频道");

        // TvLiveReturnFocus crossing group boundary onto a favorited channel stays on real group
        // 卫视频道
        session.setActiveGroup("央视频道");
        TvLiveReturnFocus.clearReturnFocus();
        TvLiveReturnFocus.rememberReturnFocus(src.selectionKey(), "央视频道", "", c6);
        session.syncActiveGroupForChannel(hn);
        TvLiveReturnFocus.rememberLiveChannel(src, session, hn);
        TvV17LiveScreen.ReturnFocusState ret = TvLiveReturnFocus.peekReturnFocus();
        check(
                ret != null && "卫视频道".equals(ret.groupName),
                "TvLiveReturnFocus selects real group 卫视频道 instead of ★ 收藏频道 when crossing group boundary");

        // Red-team P1-3: rememberLiveChannel must NOT resurrect stale prev ★ 收藏频道 when sessionGroup
        // is empty
        session.setActiveGroup("");
        TvLiveReturnFocus.rememberReturnFocus(
                src.selectionKey(), LiveSession.FAVORITES_GROUP_NAME, "", hn);
        TvLiveReturnFocus.rememberLiveChannel(src, session, c5);
        TvV17LiveScreen.ReturnFocusState afterExitFav = TvLiveReturnFocus.peekReturnFocus();
        check(
                afterExitFav != null && "央视频道".equals(afterExitFav.groupName),
                "TvLiveReturnFocus.rememberLiveChannel never resurrects stale ★ 收藏频道 when session activeGroup is empty");

        // Red-team P1-3: resolveReturnFocus two-pass fallback prefers real group over ★ 收藏频道
        TvV17LiveScreen.ReturnFocusState missingGroupState =
                new TvV17LiveScreen.ReturnFocusState(
                        src.selectionKey(),
                        "已删除分组",
                        "",
                        c5.name,
                        c5.id,
                        "http://example.invalid/cctv6.m3u8");
        TvV17LiveScreen.ReturnFocusMatch resolvedFallback =
                TvLiveReturnFocus.resolveReturnFocus(session.groups, missingGroupState);
        check(
                resolvedFallback != null
                        && resolvedFallback.groupIndex == 1
                        && "央视频道".equals(resolvedFallback.groupName),
                "TvLiveReturnFocus.resolveReturnFocus prefers real group 央视频道 over ★ 收藏频道 on fallback");

        // Red-team P2-4: sanitizePendingStep drops unfavorited queued target in ★ 收藏频道
        Set<String> threeFavs = new LinkedHashSet<>();
        threeFavs = LivePreferences.toggleFavorite(threeFavs, "湖南卫视");
        threeFavs = LivePreferences.toggleFavorite(threeFavs, "CCTV6");
        threeFavs = LivePreferences.toggleFavorite(threeFavs, "CCTV7");
        session.refresh(threeFavs, Collections.emptySet(), Collections.emptyMap());
        session.setActiveGroup(LiveSession.FAVORITES_GROUP_NAME);
        session.index = session.channels.indexOf(hn);
        check(
                session.queueStep(1) && session.peekQueuedTarget() == session.channels.indexOf(c5),
                "Queued step in 3-item ★ 收藏频道 targets CCTV6");
        session.refresh(
                LivePreferences.toggleFavorite(threeFavs, "CCTV6"),
                Collections.emptySet(),
                Collections.emptyMap());
        check(
                session.peekQueuedTarget() == -1
                        && LiveSession.FAVORITES_GROUP_NAME.equals(session.activeGroupName()),
                "Unfavoriting a queued target clears stale pendingStep in ★ 收藏频道");

        // Red-team P2-5: untrimmed group-title whitespace matches cleanly in LiveSession &
        // TvLiveReturnFocus
        LiveCatalog.Catalog paddedCat = new LiveCatalog.Catalog();
        LiveCatalog.Group paddedGrp = new LiveCatalog.Group();
        paddedGrp.name = " 央视频道 ";
        LiveCatalog.Channel p1 = makeChannel("p1", "CCTV-1", "http://example.invalid/p1.m3u8");
        paddedGrp.channels.add(p1);
        paddedCat.groups.add(paddedGrp);
        LiveSession paddedSession =
                new LiveSession(
                        src,
                        paddedCat,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        Collections.emptyMap());
        paddedSession.setActiveGroup("央视频道");
        LiveCatalog.Group matchedPadded = paddedSession.preferredGroupFor(paddedSession.groups, p1);
        check(
                matchedPadded == paddedSession.groups.get(0)
                        && "央视频道".equals(paddedSession.activeGroupName()),
                "LiveSession normalizes untrimmed group-title whitespace consistently");
        TvLiveReturnFocus.clearReturnFocus();

        // Red-team P1-1 / P1-2 / P1-4 / P2-1 / P2-2 / P2-3 source wiring invariants
        String osdSrc = readSrc("TvLiveOsd.java");
        String quickSrc = readSrc("TvLiveQuickPanel.java");
        String ctrlSrc = readSrc("LiveController.java");
        String drawerSrc = readSrc("TvLiveChannelDrawer.java");
        String adapterSrc = readSrc("TvLiveChannelAdapter.java");
        String liveScreenSrc = readSrc("TvV17LiveScreen.java");
        String osdCompact = osdSrc.replaceAll("\\s+", "");
        check(
                osdCompact.contains(
                                "LiveController.tuneLive(a,index,LiveController.AUTO_QUALITY,\"\")")
                        && osdSrc.contains("void refreshActiveGroup()")
                        && osdSrc.contains("preferredGroupFor("),
                "TvLiveOsd clears favorites context on numeric tune and refreshes banner group");
        check(
                quickSrc.contains("LivePreferences.refreshSession(a, session)")
                        && quickSrc.contains("a.liveOsd.refreshActiveGroup()"),
                "TvLiveQuickPanel refreshes LiveSession and OSD when toggling favorite");
        check(
                ctrlSrc.contains("String explicitGroupName")
                        && ctrlSrc.contains("LivePreferences.refreshSession(a, a.liveSession)")
                        && ctrlSrc.contains("a.liveOsd.refreshActiveGroup()"),
                "LiveController commits explicitGroupName after validation and refreshes OSD on KEYCODE_BOOKMARK");
        check(
                drawerSrc.contains("if (!reorderMode && numberInput.handle(session, event))")
                        && adapterSrc.contains("boolean flushOrder()")
                        && adapterSrc.contains("old.favorite")
                        && liveScreenSrc.contains(
                                "if (!reordering && numberInput != null && numberInput.handle("),
                "Drawer/LiveScreen guard digit input during reorder and adapter preserves favorite state on EPG refresh");
    }

    private static Object unsafeInstance() throws Exception {
        Class<?> cls = Class.forName("sun.misc.Unsafe");
        Field f = cls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return f.get(null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T alloc(Class<T> cls) throws Exception {
        Object unsafe = unsafeInstance();
        Method m = unsafe.getClass().getMethod("allocateInstance", Class.class);
        return (T) m.invoke(unsafe, cls);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static KeyEvent makeKeyEvent(int action, int keyCode) {
        return new KeyEvent(action, keyCode);
    }

    private static boolean stackContains(Throwable t, String classSuffix, String methodName) {
        for (StackTraceElement el : t.getStackTrace()) {
            if (el.getClassName().endsWith(classSuffix) && methodName.equals(el.getMethodName())) {
                return true;
            }
        }
        return false;
    }

    /** The desktop Android API jar cannot draw. Only this visibility read is needed for cancellation. */
    private static final class HiddenBanner extends android.widget.FrameLayout {
        HiddenBanner() {
            super(null);
        }

        @Override
        public int getVisibility() {
            return android.view.View.GONE;
        }
    }

    private static void testLiveHudRemote() throws Exception {
        check(
                TvLiveHudPolicy.programmeCardWidth(960, 36, 416) == 416
                        && TvLiveHudPolicy.programmeCardWidth(1280, 36, 416) == 416,
                "live programme card stays a compact 416dp on ordinary and wide TV viewports");
        int inset = TvLiveHudPolicy.programmeCardInset(320, 36);
        check(
                TvLiveHudPolicy.programmeCardWidth(320, inset, 416) + 2 * inset <= 320
                        && TvLiveHudPolicy.programmeCardWidth(1, 0, 416) == 1,
                "short window keeps safe margins without an upper bound overflow");
        String osd = readSrc("TvLiveOsd.java");
        String card = readSrc("TvLiveEpgCard.java");
        check(
                osd.contains("live-banner-programme-card")
                        && osd.contains("contents.setFocusable(false)")
                        && !osd.contains("buildHudBadgeLabels(")
                        && card.contains("vm.browseMeta()")
                        && !card.contains("LIVE_STREAM_METRICS"),
                "TV live overlays keep programme text in a non-interactive compact card without badges");
        check(
                TvLiveHudPolicy.state(true, true, true, true) == TvLiveHudPolicy.State.PREVIEW,
                "a held channel preview cannot claim LIVE or report the old route's error");
        check(
                TvLiveHudPolicy.state(false, true, false, true) == TvLiveHudPolicy.State.ERROR,
                "an error takes priority over stale buffering");
        check(
                TvLiveHudPolicy.state(false, false, true, true) == TvLiveHudPolicy.State.CONNECTING
                        && TvLiveHudPolicy.state(false, false, false, true)
                                == TvLiveHudPolicy.State.BUFFERING
                        && TvLiveHudPolicy.state(false, false, false, false)
                                == TvLiveHudPolicy.State.LIVE,
                "startup, rebuffer and recovery have distinct HUD states");
        check(
                TvLiveHudPolicy.display("https://example.invalid/live?token=x", "线路 1")
                                .equals("线路 1")
                        && TvLiveHudPolicy.display("  综合高清  ", "").equals("综合高清"),
                "HUD does not display raw stream addresses in place of labels");
        check(
                TvLiveHudPolicy.logoAddress(" //example.invalid/logo.png ")
                                .equals("https://example.invalid/logo.png")
                        && TvLiveHudPolicy.logoAddress("file:///private/logo.png").isEmpty()
                        && TvLiveHudPolicy.logoAddress(
                                        "https://example.invalid/logo\nHeader: value")
                                .isEmpty(),
                "network logos support scheme-relative addresses but reject local files and line breaks");

        MainActivity a = alloc(MainActivity.class);
        a.formFactor = TvLayoutPolicy.FORM_TV;
        a.current = new MainActivity.Screen(() -> {});
        a.current.player = true;
        a.liveSession = new LiveSession(new LiveCatalog.Source(), sampleCatalog());
        a.liveSession.index = 0;
        a.playbackControls = alloc(PlaybackControls.class);
        Cms.Site site = new Cms.Site();
        site.key = "live";
        setField(a.playbackControls, "site", site);
        setField(a, "ui", new android.os.Handler());
        setField(a, "liveStepInput", new TvLiveInputPolicy.Step());
        a.liveOsd = alloc(TvLiveOsd.class);
        setField(a.liveOsd, "a", a);
        setField(a.liveOsd, "session", a.liveSession);
        setField(a.liveOsd, "previewBack", -1L);
        setField(a.liveOsd, "banner", alloc(HiddenBanner.class));
        setField(a.liveOsd, "previewing", true);
        a.liveSession.queueStep(1);
        a.liveStepInput.press(KeyEvent.KEYCODE_CHANNEL_UP, false, 0L);
        Method schedule =
                LiveController.class.getDeclaredMethod(
                        "scheduleLiveStep", MainActivity.class, LiveSession.class, long.class);
        schedule.setAccessible(true);
        schedule.invoke(null, a, a.liveSession, 1500L);
        Runnable superseded = a.pendingLiveStep;
        schedule.invoke(null, a, a.liveSession, 400L);
        Runnable current = a.pendingLiveStep;
        superseded.run();
        check(
                a.pendingLiveStep == current && a.liveSession.peekQueuedTarget() == 1,
                "superseded step cannot take the replacement callback's channel");
        check(
                a.liveKey(makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                        && a.pendingLiveStep == null
                        && a.liveSession.peekQueuedTarget() < 0,
                "MainActivity.liveKey BACK down cancels a pending TV preview immediately");
        current.run();
        check(
                a.liveKey(makeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                        && a.current.player
                        && a.liveSession.index == 0
                        && a.playbackSessionId == 0,
                "BACK release and a stale timeout cannot exit or restart playback");
    }

    private static void testLiveControllerTerminalErrorAndDrawerDispatch() throws Exception {
        LiveCatalog.Source src = new LiveCatalog.Source();
        src.name = "默认源";
        src.url = "http://example.invalid/live.m3u";

        MainActivity a = alloc(MainActivity.class);
        a.formFactor = TvLayoutPolicy.FORM_TV;
        a.miniMode = false;
        a.controlsVisible = false;
        a.liveSession = new LiveSession(src, sampleCatalog());
        // Unsafe allocation skips the production handler and step-state initializers.
        setField(a, "ui", new android.os.Handler());
        setField(a, "liveStepInput", new TvLiveInputPolicy.Step());

        PlaybackControls controls = alloc(PlaybackControls.class);
        Cms.Site liveSite = new Cms.Site();
        liveSite.key = "live";
        setField(controls, "site", liveSite);
        controls.dialogOpen = false;
        a.playbackControls = controls;

        PlayerChrome chrome = alloc(PlayerChrome.class);
        chrome.terminalError = true;
        a.playerChrome = chrome;

        check(
                !LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)),
                "LiveController.liveKey yields DPAD_LEFT during terminalError");
        check(
                !LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)),
                "LiveController.liveKey yields DPAD_CENTER during terminalError");
        check(
                !LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)),
                "LiveController.liveKey yields ENTER during terminalError");
        check(
                !LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)),
                "LiveController.liveKey yields DPAD_UP during terminalError");
        check(
                !LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)),
                "LiveController.liveKey yields DPAD_DOWN during terminalError");

        a.playerChrome = null;
        check(
                LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT)),
                "LiveController.liveKey intercepts DPAD_LEFT when !terminalError && !controlsVisible");
        check(
                LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)),
                "LiveController.liveKey intercepts DPAD_CENTER when !terminalError && !controlsVisible");

        boolean leftOpenedDrawer = false;
        try {
            LiveController.liveKey(
                    a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT));
        } catch (RuntimeException stubHit) {
            leftOpenedDrawer =
                    stackContains(stubHit, "LiveController", "chooseLiveChannel")
                            && stackContains(stubHit, "TvLiveChannelDrawer", "show");
        }
        check(
                leftOpenedDrawer,
                "LiveController.liveKey DPAD_LEFT opens TvLiveChannelDrawer when !terminalError");

        boolean centerOpenedDrawer = false;
        try {
            LiveController.liveKey(
                    a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        } catch (RuntimeException stubHit) {
            centerOpenedDrawer =
                    stackContains(stubHit, "LiveController", "chooseLiveChannel")
                            && stackContains(stubHit, "TvLiveChannelDrawer", "show");
        }
        check(
                centerOpenedDrawer,
                "LiveController.liveKey DPAD_CENTER opens TvLiveChannelDrawer when !terminalError");

        // KEYCODE_MENU opens translucent quick channel drawer during live playback (even when
        // controls visible)
        a.controlsVisible = true;
        check(
                LiveController.liveKey(
                        a, makeKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)),
                "LiveController.liveKey consumes KEYCODE_MENU ACTION_DOWN cleanly without leaking");
        boolean menuOpenedDrawer = false;
        try {
            LiveController.liveKey(a, makeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU));
        } catch (RuntimeException stubHit) {
            menuOpenedDrawer =
                    stackContains(stubHit, "LiveController", "chooseLiveChannel")
                            && stackContains(stubHit, "TvLiveChannelDrawer", "show");
        }
        check(
                menuOpenedDrawer,
                "LiveController.liveKey KEYCODE_MENU short-press opens TvLiveChannelDrawer during live playback");
        a.playerChrome = chrome; // terminalError = true
        check(
                !LiveController.liveKey(a, makeKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU)),
                "LiveController.liveKey yields KEYCODE_MENU during terminalError");
        a.playerChrome = null;
        a.controlsVisible = false;

        // Live return focus persistence across same-group entry & cross-group channel zapping
        LiveCatalog.Catalog cat = sampleCatalog();
        LiveCatalog.Channel targetCh = cat.groups.get(1).channels.get(1); // 浙江卫视 in 卫视频道
        List<String> g2Keys = LivePreferences.assignGroupChannelKeys(cat.groups.get(1).channels);
        TvV17LiveScreen.clearReturnFocus();
        TvV17LiveScreen.rememberReturnFocus(src.url, "卫视频道", g2Keys.get(1), targetCh);
        TvV17LiveScreen.ReturnFocusMatch matchSame =
                TvV17LiveScreen.resolveReturnFocus(cat.groups, TvV17LiveScreen.peekReturnFocus());
        check(
                matchSame != null
                        && matchSame.groupIndex == 1
                        && "卫视频道".equals(matchSame.groupName)
                        && matchSame.channelIndex == 1
                        && g2Keys.get(1).equals(matchSame.channelOrderKey),
                "TvV17LiveScreen.resolveReturnFocus restores exact entered group & channel card");

        LiveCatalog.Channel zappedCh = cat.groups.get(0).channels.get(2); // CCTV-5
        TvV17LiveScreen.ReturnFocusState staleGroupState =
                new TvV17LiveScreen.ReturnFocusState(
                        src.url,
                        "卫视频道",
                        "",
                        zappedCh.name,
                        zappedCh.id,
                        zappedCh.streams.get(0).url);
        TvV17LiveScreen.ReturnFocusMatch matchZapped =
                TvV17LiveScreen.resolveReturnFocus(cat.groups, staleGroupState);
        check(
                matchZapped != null
                        && matchZapped.groupIndex == 0
                        && "央视频道".equals(matchZapped.groupName)
                        && matchZapped.channelIndex == 2,
                "TvV17LiveScreen.resolveReturnFocus follows zapped channel across groups");
        TvV17LiveScreen.clearReturnFocus();

        // Time-slot EPG formatting for translucent drawer channel subtitle
        long baseMs = 1700000000000L;
        LiveEpgService.Program nowP =
                new LiveEpgService.Program("新闻联播", "", baseMs, baseMs + 1800000L);
        LiveEpgService.Program nextP =
                new LiveEpgService.Program("焦点访谈", "", baseMs + 1800000L, baseMs + 3600000L);
        String nowSlot = TvLiveChannelDrawer.formatRecentTimeSlotEpg(nowP, nextP, "", "");
        String nextSlot = TvLiveChannelDrawer.formatRecentTimeSlotEpg(null, nextP, "", "");
        check(
                nowSlot.contains(nowP.timeRangeLabel())
                        && nowSlot.contains("新闻联播")
                        && nextSlot.startsWith("即将 ")
                        && nextSlot.contains(nextP.timeRangeLabel())
                        && nextSlot.contains("焦点访谈"),
                "TvLiveChannelDrawer.formatRecentTimeSlotEpg formats current and upcoming time-slot EPG");
    }

    private static void testFavoritesScalingAndLiveDrawer() throws Exception {
        int[] widths = {1280, 1920};
        float[] scales = {1.0f, 1.1f, 1.2f};
        int[] reqCols = {4, 5, 6};
        for (int w : widths) {
            for (float s : scales) {
                float density = (w == 1280 ? 1.5f : 2.0f) * s;
                int padHPx = Math.round(48f * density) * 2;
                int availPx = w - padHPx;
                for (int c : reqCols) {
                    FavoritesScreen.CardLayout layout =
                            FavoritesScreen.computeCardLayout(w, density, padHPx, c);
                    int rowWidth =
                            layout.columns
                                    * (layout.posterWidthPx
                                            + layout.cardPadHPx * 2
                                            + layout.cellMarginHPx * 2);
                    check(
                            layout.posterWidthPx > 0
                                    && layout.posterHeightPx
                                            == Math.round(layout.posterWidthPx * 1.5f)
                                    && rowWidth <= availPx,
                            "FavoritesScreen.computeCardLayout fits cleanly ("
                                    + w
                                    + "px scale="
                                    + s
                                    + " req="
                                    + c
                                    + " -> cols="
                                    + layout.columns
                                    + ")");
                }
            }
        }

        // Source wiring checks for LiveController, TvLiveChannelDrawer, and R6.3 UI hierarchy
        String liveCtrlSrc = readSrc("LiveController.java");
        String drawerSrc = readSrc("TvLiveChannelDrawer.java");
        String searchSrc = readSrc("GlobalSearchScreen.java");
        String catSrc = readSrc("CatalogScreen.java");
        String favSrc = readSrc("FavoritesScreen.java");
        String castSrc = readSrc("CastScreen.java");
        String mineSrc = readSrc("TvV17MineScreen.java");

        check(
                liveCtrlSrc.contains("!a.controlsVisible")
                        && liveCtrlSrc.contains("digits.isEmpty()")
                        && liveCtrlSrc.contains("KEYCODE_DPAD_LEFT")
                        && liveCtrlSrc.contains("KEYCODE_DPAD_CENTER")
                        && liveCtrlSrc.contains("TvLiveChannelDrawer.show(a)"),
                "LiveController.liveKey intercepts OK/LEFT to open TvLiveChannelDrawer");

        String liveScreenSrc = readSrc("TvV17LiveScreen.java");
        String liveStyleSrc = readSrc("TvLiveStyle.java");
        String liveRowSrc = readSrc("TvLiveChannelRowView.java");
        String liveAdapterSrc = readSrc("TvLiveChannelAdapter.java");
        String liveProgressSrc = readSrc("TvLiveProgressView.java");
        String liveVmSrc = readSrc("ChannelVm.java");
        int focusListenerStart = drawerSrc.indexOf("private void onGroupFocused(int index)");
        int focusListenerEnd =
                drawerSrc.indexOf("private void enterGroup(int index)", focusListenerStart);
        String focusListenerBody =
                focusListenerStart >= 0 && focusListenerEnd > focusListenerStart
                        ? drawerSrc.substring(focusListenerStart, focusListenerEnd)
                        : "";
        int renderListStart =
                drawerSrc.indexOf("private void renderChannelList(boolean moveFocus)");
        int renderListEnd =
                drawerSrc.indexOf("private void bindPendingInspector()", renderListStart);
        String renderListBody =
                renderListStart >= 0 && renderListEnd > renderListStart
                        ? drawerSrc.substring(renderListStart, renderListEnd)
                        : "";
        check(
                drawerSrc.contains("FLAG_FULLSCREEN")
                        && drawerSrc.contains("FLAG_LAYOUT_IN_SCREEN")
                        && !drawerSrc.contains("setSystemUiVisibility")
                        && drawerSrc.contains("new TvLiveEpgCard(a, TvLiveEpgCard.Mode.DRAWER)")
                        && liveVmSrc.contains(
                                "computeProgress(current.startMs, current.stopMs, nowMs)")
                        && drawerSrc.contains("key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1")
                        && drawerSrc.contains("adapter.moveInGroup(group, position, direction)")
                        && liveAdapterSrc.contains("notifyItemMoved(position, target)")
                        && !drawerSrc.contains("a.dp(150) * epgPct")
                        && liveRowSrc.contains("progress.bind(vm.progress, vm.hasProgress)")
                        && liveProgressSrc.contains("fill.setLevel(")
                        && liveStyleSrc.contains(
                                "new ClipDrawable(fill, Gravity.LEFT, ClipDrawable.HORIZONTAL)")
                        && drawerSrc.contains("syncReorderUi()")
                        && liveScreenSrc.contains("updateHeaderStatus()"),
                "TvLiveChannelDrawer uses width-independent EPG fill, syncReorderUi, and TvV17LiveScreen syncs header status");

        check(
                drawerSrc.contains("panel.setBackground(TvLiveStyle.drawerBackdrop(a))")
                        && liveStyleSrc.contains("DRAWER_CLEAR = 0x000a1222")
                        && liveStyleSrc.contains(
                                "GradientDrawable.Orientation.LEFT_RIGHT, new int[] {SCRIM_DARK, DRAWER_CLEAR}")
                        && !drawerSrc.contains("programme.setBackground(")
                        && liveRowSrc.contains(
                                "TvLiveStyle.styleRow(a, content, focused, selectedGroup)")
                        && liveStyleSrc.contains("return FOCUS;")
                        && !drawerSrc.contains("auroraFocusRibbon(")
                        && !drawerSrc.contains("TvV17Surface.focusPill("),
                "TvLiveChannelDrawer keeps the frameless fade scrim and uses shared white focus");
        String drawerCompact = drawerSrc.replaceAll("\\s+", "");
        check(
                drawerSrc.contains("private void renderChannelList(boolean moveFocus)")
                        && drawerCompact.contains("newTvLiveChannelAdapter(a,true,")
                        && liveAdapterSrc.contains("new TvLiveChannelRowView(a, compact)")
                        && drawerSrc.contains("else onGroupFocused(index);")
                        && focusListenerBody.contains("if (opening) return;")
                        && focusListenerBody.contains("renderChannelList(false);")
                        && !focusListenerBody.contains("renderChannelList(true)")
                        && !focusListenerBody.contains("renderChannelList()")
                        && renderListBody.contains(
                                "a.ui.postDelayed(settleGroup, TvLiveStyle.GROUP_SETTLE_MS)")
                        && drawerSrc.contains("settleGroup = () -> bindChannelGroup(false)")
                        && renderListBody.lastIndexOf("if (moveFocus)") >= 0
                        && renderListBody.lastIndexOf("if (moveFocus)")
                                < renderListBody.indexOf(
                                        "adapter.focusChannel(target, centerFirst)")
                        && renderListBody.contains("boolean centerFirst = opening;")
                        && renderListBody.contains("opening = false;")
                        && renderListBody.contains("adapter.focusChannel(target, centerFirst)")
                        && liveAdapterSrc.contains(
                                "centerOnFirstLayout = center && list.getHeight() == 0")
                        && liveAdapterSrc.contains(
                                "scrollToPositionWithOffset(pendingFocus, centeredOffset(getHeight()))")
                        && liveAdapterSrc.contains(
                                "layout.scrollToPositionWithOffset(position, offset)"),
                "Drawer group focus uses debounced renderChannelList(false) without moving focus; entry reveals the recycled row");

        check(
                TvV17Theme.BACKGROUND == 0xff0d0f14
                        && searchSrc.contains("TvV17Theme.BACKGROUND")
                        && !searchSrc.contains("0xff0a84ff")
                        && !searchSrc.contains("0xff5fa8ff")
                        && !searchSrc.contains("82b0e8")
                        && !searchSrc.contains("8ab4e8")
                        && !searchSrc.contains("7dd3fc"),
                "TvV17Theme and GlobalSearchScreen unify canvas background and eliminate blue focus strokes");

        check(
                !catSrc.contains("TvFocusFrame")
                        && !catSrc.contains("CONTINUE WATCHING")
                        && !catSrc.contains("CHOOSE A CATEGORY")
                        && !catSrc.contains("EXPLORE THE LIBRARY")
                        && !catSrc.contains("addBack(")
                        && catSrc.contains("TvV17PosterCard.attachDoubanBadge(a, art, v)")
                        && catSrc.contains("a.tvInitialFocus = card")
                        && !favSrc.contains("YOUR COLLECTION")
                        && !castSrc.contains("WIRELESS CAST RECEIVER")
                        && mineSrc.contains("setHorizontalFadingEdgeEnabled(true)")
                        && mineSrc.contains("requestChildRectangleOnScreen")
                        && mineSrc.contains("mine-actions-scroll-hint"),
                "Legacy screens modernized with Chinese headers, TvV17PosterCard, and Mine shelf focus margins");

        // Loopback HTTP check for LiveOrderServer (including /reset returning default items)
        LiveCatalog.Catalog cat = sampleCatalog();
        List<LiveCatalog.Channel> defaultGroupChs = cat.groups.get(0).channels;
        List<LiveCatalog.Channel> customGroupChs =
                Arrays.asList(
                        defaultGroupChs.get(2), defaultGroupChs.get(0), defaultGroupChs.get(1));
        final AtomicReference<List<String>> savedKeys = new AtomicReference<>();
        final AtomicBoolean resetCalled = new AtomicBoolean(false);
        try (TvLiveChannelDrawer.LiveOrderServer srv =
                new TvLiveChannelDrawer.LiveOrderServer(
                        "127.0.0.1",
                        "央视频道",
                        customGroupChs,
                        defaultGroupChs,
                        new TvLiveChannelDrawer.LiveOrderServer.Listener() {
                            @Override
                            public void onOrderSaved(List<String> orderedKeys) {
                                savedKeys.set(orderedKeys);
                            }

                            @Override
                            public void onOrderReset() {
                                resetCalled.set(true);
                            }
                        })) {
            HttpURLConnection getConn = (HttpURLConnection) new URL(srv.url()).openConnection();
            getConn.setRequestMethod("GET");
            String editorHtml = readAll(getConn.getInputStream());
            check(
                    getConn.getResponseCode() == 200
                            && editorHtml.contains("data.items")
                            && editorHtml.contains("render()"),
                    "LiveOrderServer GET editor returns HTTP 200 with reset DOM refresh JS");

            HttpURLConnection saveConn =
                    (HttpURLConnection) new URL(srv.url() + "/save").openConnection();
            saveConn.setRequestMethod("POST");
            saveConn.setDoOutput(true);
            saveConn.setRequestProperty("Content-Type", "application/json");
            byte[] payload =
                    "{\"keys\":[\"cctv-5\",\"cctv-1\",\"cctv-2\"]}"
                            .getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = saveConn.getOutputStream()) {
                os.write(payload);
            }
            check(
                    saveConn.getResponseCode() == 200
                            && savedKeys.get() != null
                            && Arrays.asList("cctv-5", "cctv-1", "cctv-2").equals(savedKeys.get()),
                    "LiveOrderServer POST /save delivers custom channel order");

            HttpURLConnection resetConn =
                    (HttpURLConnection) new URL(srv.url() + "/reset").openConnection();
            resetConn.setRequestMethod("POST");
            resetConn.setDoOutput(true);
            try (OutputStream os = resetConn.getOutputStream()) {
                os.write(new byte[0]);
            }
            String resetBody = readAll(resetConn.getInputStream());
            JSONObject resetJson = new JSONObject(resetBody);
            JSONArray resetItems = resetJson.optJSONArray("items");
            check(
                    resetConn.getResponseCode() == 200
                            && resetCalled.get()
                            && resetJson.optBoolean("ok", false)
                            && resetItems != null
                            && resetItems.length() == 3
                            && "cctv-1".equals(resetItems.getJSONObject(0).getString("key"))
                            && "cctv-2".equals(resetItems.getJSONObject(1).getString("key"))
                            && "cctv-5".equals(resetItems.getJSONObject(2).getString("key")),
                    "LiveOrderServer POST /reset returns default items array and triggers reset callback");

            HttpURLConnection getAfterReset =
                    (HttpURLConnection) new URL(srv.url()).openConnection();
            getAfterReset.setRequestMethod("GET");
            String htmlAfterReset = readAll(getAfterReset.getInputStream());
            int idx1 = htmlAfterReset.indexOf("\"key\":\"cctv-1\"");
            int idx2 = htmlAfterReset.indexOf("\"key\":\"cctv-2\"");
            int idx5 = htmlAfterReset.indexOf("\"key\":\"cctv-5\"");
            check(
                    idx1 > 0 && idx1 < idx2 && idx2 < idx5,
                    "LiveOrderServer GET editor after /reset reflects default order");
        }
    }

    private static void testDefaultGroupChannelsAndOrderServerConcurrency() throws Exception {
        // defaultGroupChannels(..., true) excludes empty-stream channels
        LiveCatalog.Catalog catWithEmpty = new LiveCatalog.Catalog();
        LiveCatalog.Group grp = new LiveCatalog.Group();
        grp.name = "央视频道";
        grp.channels.add(makeChannel("c1", "CCTV-1", "http://example.invalid/cctv1.m3u8"));
        LiveCatalog.Channel emptyCh = new LiveCatalog.Channel();
        emptyCh.id = "empty";
        emptyCh.name = "CCTV-空流";
        grp.channels.add(emptyCh);
        grp.channels.add(makeChannel("c2", "CCTV-2", "http://example.invalid/cctv2.m3u8"));
        catWithEmpty.groups.add(grp);

        MainActivity dummyActivity = alloc(MainActivity.class);
        List<LiveCatalog.Channel> allDefaults =
                TvLiveChannelDrawer.defaultGroupChannels(dummyActivity, catWithEmpty, "央视频道");
        List<LiveCatalog.Channel> playableDefaults =
                TvLiveChannelDrawer.defaultGroupChannels(dummyActivity, catWithEmpty, "央视频道", true);
        check(
                allDefaults != null
                        && allDefaults.size() == 3
                        && playableDefaults != null
                        && playableDefaults.size() == 2
                        && "CCTV-1".equals(playableDefaults.get(0).name)
                        && "CCTV-2".equals(playableDefaults.get(1).name),
                "TvLiveChannelDrawer.defaultGroupChannels(..., true) excludes empty-stream channels");

        // LiveOrderServer validation: empty/unknown keys return 400 and do not fire onOrderSaved
        LiveCatalog.Catalog cat = sampleCatalog();
        List<LiveCatalog.Channel> defaultGroupChs = cat.groups.get(0).channels;
        List<LiveCatalog.Channel> customGroupChs =
                Arrays.asList(
                        defaultGroupChs.get(2), defaultGroupChs.get(0), defaultGroupChs.get(1));
        final AtomicReference<List<String>> savedKeys = new AtomicReference<>();
        final AtomicReference<String> lastEvent = new AtomicReference<>("");
        try (TvLiveChannelDrawer.LiveOrderServer srv =
                new TvLiveChannelDrawer.LiveOrderServer(
                        "127.0.0.1",
                        "央视频道",
                        customGroupChs,
                        defaultGroupChs,
                        new TvLiveChannelDrawer.LiveOrderServer.Listener() {
                            @Override
                            public void onOrderSaved(List<String> orderedKeys) {
                                savedKeys.set(orderedKeys);
                                lastEvent.set("SAVE");
                            }

                            @Override
                            public void onOrderReset() {
                                lastEvent.set("RESET");
                            }
                        })) {
            HttpURLConnection emptyConn =
                    (HttpURLConnection) new URL(srv.url() + "/save").openConnection();
            emptyConn.setRequestMethod("POST");
            emptyConn.setDoOutput(true);
            emptyConn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = emptyConn.getOutputStream()) {
                os.write("{\"keys\":[]}".getBytes(StandardCharsets.UTF_8));
            }
            int emptyCode = emptyConn.getResponseCode();
            if (emptyConn.getErrorStream() != null) readAll(emptyConn.getErrorStream());
            emptyConn.disconnect();

            HttpURLConnection getAfterEmpty =
                    (HttpURLConnection) new URL(srv.url()).openConnection();
            getAfterEmpty.setRequestMethod("GET");
            String htmlAfterEmpty = readAll(getAfterEmpty.getInputStream());
            getAfterEmpty.disconnect();
            int eIdx5 = htmlAfterEmpty.indexOf("\"key\":\"cctv-5\"");
            int eIdx1 = htmlAfterEmpty.indexOf("\"key\":\"cctv-1\"");
            check(
                    emptyCode == 400 && savedKeys.get() == null && eIdx5 > 0 && eIdx1 > eIdx5,
                    "LiveOrderServer POST /save with empty keys returns 400, keeps custom order, and skips onOrderSaved");

            HttpURLConnection bogusConn =
                    (HttpURLConnection) new URL(srv.url() + "/save").openConnection();
            bogusConn.setRequestMethod("POST");
            bogusConn.setDoOutput(true);
            bogusConn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = bogusConn.getOutputStream()) {
                os.write(
                        "{\"keys\":[\"unknown-1\",\"unknown-2\"]}"
                                .getBytes(StandardCharsets.UTF_8));
            }
            int bogusCode = bogusConn.getResponseCode();
            if (bogusConn.getErrorStream() != null) readAll(bogusConn.getErrorStream());
            bogusConn.disconnect();
            check(
                    bogusCode == 400 && savedKeys.get() == null,
                    "LiveOrderServer POST /save with unknown-only keys returns 400 and skips onOrderSaved");

            // Partial + unknown key normalizes to canonical nextKeys rather than raw keys
            HttpURLConnection partialConn =
                    (HttpURLConnection) new URL(srv.url() + "/save").openConnection();
            partialConn.setRequestMethod("POST");
            partialConn.setDoOutput(true);
            partialConn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = partialConn.getOutputStream()) {
                os.write("{\"keys\":[\"cctv-2\",\"bogus-key\"]}".getBytes(StandardCharsets.UTF_8));
            }
            int partialCode = partialConn.getResponseCode();
            readAll(partialConn.getInputStream());
            partialConn.disconnect();
            check(
                    partialCode == 200
                            && Arrays.asList("cctv-2", "cctv-5", "cctv-1").equals(savedKeys.get()),
                    "LiveOrderServer POST /save delivers normalized nextKeys instead of raw keys");

            // Concurrent /save + /reset stress check: final GET order always matches final listener
            // event
            boolean allMatched = true;
            String mismatchDetail = "";
            for (int round = 0; round < 40; round++) {
                final CyclicBarrier barrier = new CyclicBarrier(2);
                final AtomicReference<Throwable> threadErr = new AtomicReference<>();
                Thread tSave =
                        new Thread(
                                () -> {
                                    try {
                                        barrier.await();
                                        HttpURLConnection c =
                                                (HttpURLConnection)
                                                        new URL(srv.url() + "/save")
                                                                .openConnection();
                                        c.setRequestMethod("POST");
                                        c.setDoOutput(true);
                                        c.setRequestProperty("Content-Type", "application/json");
                                        try (OutputStream os = c.getOutputStream()) {
                                            os.write(
                                                    "{\"keys\":[\"cctv-5\",\"cctv-1\",\"cctv-2\"]}"
                                                            .getBytes(StandardCharsets.UTF_8));
                                        }
                                        c.getResponseCode();
                                        readAll(c.getInputStream());
                                        c.disconnect();
                                    } catch (Throwable t) {
                                        threadErr.compareAndSet(null, t);
                                    }
                                });
                Thread tReset =
                        new Thread(
                                () -> {
                                    try {
                                        barrier.await();
                                        HttpURLConnection c =
                                                (HttpURLConnection)
                                                        new URL(srv.url() + "/reset")
                                                                .openConnection();
                                        c.setRequestMethod("POST");
                                        c.setDoOutput(true);
                                        try (OutputStream os = c.getOutputStream()) {
                                            os.write(new byte[0]);
                                        }
                                        c.getResponseCode();
                                        readAll(c.getInputStream());
                                        c.disconnect();
                                    } catch (Throwable t) {
                                        threadErr.compareAndSet(null, t);
                                    }
                                });
                tSave.start();
                tReset.start();
                tSave.join();
                tReset.join();
                if (threadErr.get() != null) {
                    throw new AssertionError("Concurrent request failed", threadErr.get());
                }

                HttpURLConnection g = (HttpURLConnection) new URL(srv.url()).openConnection();
                g.setRequestMethod("GET");
                String html = readAll(g.getInputStream());
                g.disconnect();
                int i1 = html.indexOf("\"key\":\"cctv-1\"");
                int i5 = html.indexOf("\"key\":\"cctv-5\"");
                boolean isDefaultOrder = i1 > 0 && i5 > 0 && i1 < i5;
                String ev = lastEvent.get();
                if (isDefaultOrder != "RESET".equals(ev)) {
                    allMatched = false;
                    mismatchDetail =
                            "round=" + round + " isDefaultOrder=" + isDefaultOrder + " event=" + ev;
                    break;
                }
            }
            check(
                    allMatched,
                    "LiveOrderServer concurrent /save + /reset keeps GET order aligned with final listener event"
                            + (mismatchDetail.isEmpty() ? "" : " (" + mismatchDetail + ")"));
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        testNavConfigAndHomeDock();
        testLivePreferencesFavoritesAndOrdering();
        testLiveSessionAndActiveGroupStability();
        testLiveControllerTerminalErrorAndDrawerDispatch();
        testLiveHudRemote();
        testFavoritesScalingAndLiveDrawer();
        testDefaultGroupChannelsAndOrderServerConcurrency();
        System.out.println("ALL R6 CHECKS PASSED (" + passed + " assertions)");
    }
}
