package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Round 20 behavioral regression checks targeting Codex device-8d4f303f findings:
 * 1. P1/P2: Constrained TV (MiTV-ASTP0, 1280 home hero = 3.52-3.74 MiB ARGB_8888) uses an 8 MiB
 *    WIDE_MEM_CACHE budget (2 full slots, strictly between 3 MiB severe low-RAM and 10 MiB standard
 *    TV) so ping-pong card/hero switches reuse the same Bitmap & HWUI TextureCache entry instead of
 *    re-decoding from disk every switch and bloating TextureCache to 33.77 MB.
 * 2. ImmersivePoster.hasWideBackdropInCache() recognizes home-slot wideMemoryCacheKey entries, and
 *    background prewarm (prewarmOnly=true) never evicts active Hero bitmaps from WIDE_MEM_CACHE.
 * 3. P2: HomeScreen Hero swipeHint uses FixedBoundsTextView with !TextUtils.equals guard in
 *    syncHeroLeftEdge so top-Hero switches emit ZERO upward TvScrollView.requestLayout() calls,
 *    while preserving all Round 16-19 fixes and full visual fidelity.
 */
public final class TvRound20Checks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static void setField(Object target, String name, Object val) throws Exception {
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, val);
                return;
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static int getIntField(Object target, String name) throws Exception {
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(target);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    public static void main(String[] args) throws Exception {
        testConstrainedBudgetFitsTwoFullHeroBitmaps();
        testPrewarmEvictionGuardAndHomeSlotCacheRecognition();
        testSwipeHintFixedBoundsZeroUpwardRelayout();
        testHeroBackdropAfterTextStaggerPolicy();
        testProductionSourceWiring();
        System.out.println("ALL ROUND 20 CHECKS PASSED (" + passed + " checks)");
    }

    private static void testConstrainedBudgetFitsTwoFullHeroBitmaps() {
        TvMemoryBudget.Profile severe =
                TvMemoryBudget.resolve(true, 256, 384L * 1024 * 1024, 2048L * 1024 * 1024, 0);
        TvMemoryBudget.Profile xiaomi =
                TvMemoryBudget.resolve(false, 256, 384L * 1024 * 1024, 1537844L * 1024L, 0);
        TvMemoryBudget.Profile standard =
                TvMemoryBudget.resolve(false, 512, 512L * 1024 * 1024, 3072L * 1024 * 1024, 0);

        check(
                severe.wideMemCacheBytes == 3 * 1024 * 1024
                        && xiaomi.wideMemCacheBytes == 8 * 1024 * 1024
                        && standard.wideMemCacheBytes == ImmersivePoster.WIDE_MEM_CACHE_MAX_BYTES
                        && severe.wideMemCacheBytes < xiaomi.wideMemCacheBytes
                        && xiaomi.wideMemCacheBytes < standard.wideMemCacheBytes,
                "TvMemoryBudget preserves strict 3-tier wide cache hierarchy (3 MiB < 8 MiB < 10 MiB)");

        // Real MiTV-ASTP0 1280x765 ARGB_8888 hero bitmap = 3,916,800 bytes (observed in B-row-2)
        int realHeroBytes = 1280 * 765 * 4;
        check(
                xiaomi.wideMemCacheBytes >= realHeroBytes * 2
                        && xiaomi.homeWideMaxWidth == 1280
                        && xiaomi.detailWideMaxWidth == 1920,
                "Constrained 8 MiB budget fits 2 full-quality 1280x765 ARGB_8888 hero bitmaps (7.47 MiB <= 8 MiB) without lowering resolution");

        int est1280 = ImmersivePoster.estimatedHomeHeroBitmapBytes(1280);
        int est1152 = ImmersivePoster.estimatedHomeHeroBitmapBytes(1152);
        int est1920 = ImmersivePoster.estimatedHomeHeroBitmapBytes(1920);
        check(
                est1280 == 1280 * 720 * 4
                        && est1152 == 1152 * 648 * 4
                        && est1920 == 1920 * 1080 * 4,
                "estimatedHomeHeroBitmapBytes matches exact ARGB_8888 16:9 pixel footprint across all 3 tiers");
    }

    private static void testPrewarmEvictionGuardAndHomeSlotCacheRecognition() throws Exception {
        int eightMiB = 8 * 1024 * 1024;
        int threeMiB = 3 * 1024 * 1024;
        int tenMiB = 10 * 1024 * 1024;
        int heroBytes = 1280 * 765 * 4; // 3,916,800 bytes

        // Pure policy checks: interactive loads always cache; prewarm never evicts active working
        // set
        check(
                ImmersivePoster.shouldStoreWideInMemCache(
                        false, 2 * heroBytes, eightMiB, heroBytes),
                "Interactive hero load (prewarmOnly=false) always caches via normal LRU");
        check(
                ImmersivePoster.shouldStoreWideInMemCache(true, 0, eightMiB, heroBytes)
                        && ImmersivePoster.shouldStoreWideInMemCache(
                                true, heroBytes, eightMiB, heroBytes),
                "Prewarm into empty or 1-slot 8 MiB cache succeeds when free headroom exists");
        check(
                !ImmersivePoster.shouldStoreWideInMemCache(
                        true, 2 * heroBytes, eightMiB, heroBytes),
                "Prewarm refuses to evict active 2-hero working set (7.47 MiB + 3.74 MiB > 8 MiB)");
        check(
                !ImmersivePoster.hasRamHeadroomForWidePrewarm(2 * heroBytes, eightMiB, 1280)
                        && ImmersivePoster.hasRamHeadroomForWidePrewarm(heroBytes, eightMiB, 1280),
                "hasRamHeadroomForWidePrewarm allows 2nd hero slot on 8 MiB TV and protects 2-hero working set from 3rd-hero eviction");
        check(
                !ImmersivePoster.hasRamHeadroomForWidePrewarm(
                        ImmersivePoster.estimatedHomeHeroBitmapBytes(1152), threeMiB, 1152),
                "Severe low-RAM 3 MiB tier never lets prewarm evict the displayed hero");
        check(
                !ImmersivePoster.hasRamHeadroomForWidePrewarm(
                        ImmersivePoster.estimatedHomeHeroBitmapBytes(1920), tenMiB, 1920),
                "Standard 10 MiB tier never lets prewarm evict a displayed 1920x1080 hero");

        // Real ImmersivePoster.WIDE_MEM_CACHE behavioral exercise under MiTV-ASTP0 constrained
        // profile
        TvMemoryBudget.Profile xiaomi =
                TvMemoryBudget.resolve(false, 256, 384L * 1024 * 1024, 1537844L * 1024L, 0);
        ImmersivePoster.applyMemoryBudget(xiaomi);
        ImmersivePoster.clearArtworkCaches();

        Method wideCacheKeyMethod =
                ImmersivePoster.class.getDeclaredMethod("wideCacheKey", String.class, String.class);
        wideCacheKeyMethod.setAccessible(true);
        Method wideMemKeyMethod =
                ImmersivePoster.class.getDeclaredMethod(
                        "wideMemoryCacheKey", String.class, boolean.class);
        wideMemKeyMethod.setAccessible(true);
        Method putIfAllowedMethod =
                ImmersivePoster.class.getDeclaredMethod(
                        "putWideMemCacheIfAllowed", String.class, Bitmap.class, boolean.class);
        putIfAllowedMethod.setAccessible(true);

        Cms.Video hero0 = new Cms.Video();
        hero0.title = "以他人之名";
        hero0.year = "2026";
        Cms.Video hero1 = new Cms.Video();
        hero1.title = "云初令";
        hero1.year = "2026";
        Cms.Video hero2 = new Cms.Video();
        hero2.title = "幻视任务";
        hero2.year = "2026";

        String key0 =
                (String)
                        wideMemKeyMethod.invoke(
                                null,
                                wideCacheKeyMethod.invoke(null, hero0.title, hero0.year),
                                true);
        String key1 =
                (String)
                        wideMemKeyMethod.invoke(
                                null,
                                wideCacheKeyMethod.invoke(null, hero1.title, hero1.year),
                                true);
        String key2 =
                (String)
                        wideMemKeyMethod.invoke(
                                null,
                                wideCacheKeyMethod.invoke(null, hero2.title, hero2.year),
                                true);
        check(
                key0.endsWith("|h1280") && key1.endsWith("|h1280"),
                "Constrained profile tags home hero memory keys with |h1280");

        Bitmap bmp0 = Bitmap.createBitmap(1280, 765, Bitmap.Config.ARGB_8888);
        Bitmap bmp1 = Bitmap.createBitmap(1280, 765, Bitmap.Config.ARGB_8888);
        Bitmap bmp2 = Bitmap.createBitmap(1280, 765, Bitmap.Config.ARGB_8888);

        // Load hero0 interactively, then prewarm hero1 into slot 2 -> BOTH stay cached!
        putIfAllowedMethod.invoke(null, key0, bmp0, false);
        putIfAllowedMethod.invoke(null, key1, bmp1, true);
        check(
                ImmersivePoster.hasWideBackdropInCache(hero0)
                        && ImmersivePoster.hasWideBackdropInCache(hero1),
                "hasWideBackdropInCache recognizes home-slot |h1280 entries for both hero0 and hero1 in 8 MiB cache");

        // Prewarm hero2 (3rd bitmap) MUST NOT evict hero0 or hero1!
        putIfAllowedMethod.invoke(null, key2, bmp2, true);
        check(
                ImmersivePoster.hasWideBackdropInCache(hero0)
                        && ImmersivePoster.hasWideBackdropInCache(hero1)
                        && !ImmersivePoster.hasWideBackdropInCache(hero2),
                "Background prewarm of 3rd hero does NOT evict active 2-hero working set (hero0 & hero1 stay hot)");

        // Interactive switch to hero2 (prewarmOnly=false) cleanly replaces LRU (hero0) while
        // keeping hero1
        ImmersivePoster.hasWideBackdropInCache(hero1); // touch hero1 as MRU
        putIfAllowedMethod.invoke(null, key2, bmp2, false);
        check(
                ImmersivePoster.hasWideBackdropInCache(hero1)
                        && ImmersivePoster.hasWideBackdropInCache(hero2)
                        && !ImmersivePoster.hasWideBackdropInCache(hero0),
                "Interactive load of hero2 replaces LRU (hero0) while preserving MRU (hero1)");

        ImmersivePoster.clearArtworkCaches();
    }

    private static void testSwipeHintFixedBoundsZeroUpwardRelayout() throws Exception {
        HomeScreen.FixedBoundsTextView hint = new HomeScreen.FixedBoundsTextView((Context) null);
        setField(hint, "testLaidOut", true);
        setField(hint, "testWidth", 170);
        setField(hint, "testHeight", 20);
        setField(hint, "testAttached", true);

        // Even when left-dock mode switches hint text between two strings, requestLayout stays
        // local
        hint.requestLayout();
        hint.flushLocalRelayout();
        check(
                getIntField(hint, "testRequestLayoutCount") == 0
                        && getIntField(hint, "testMeasureCount") == 1
                        && getIntField(hint, "testLayoutCount") == 1
                        && getIntField(hint, "testInvalidateCount") == 1,
                "FixedBoundsTextView swipeHint confines relayout locally with ZERO upward TvScrollView.requestLayout() calls");
    }

    private static void testHeroBackdropAfterTextStaggerPolicy() {
        // Android 9 (API 28) top-Hero switch with 120ms text slide + RAM-cached backdrop MUST
        // defer backdrop commit past 120ms so dual-1280x720 crossfade + ambient morph never collide
        // with 60fps text ViewPropertyAnimators (eliminating QueueBuffer 20-24ms GPU stalls).
        long delayApi28Hit = HomeScreen.heroBackdropAfterTextDelayMs(28, true, false, true);
        check(
                delayApi28Hit >= HomeScreen.HERO_TEXT_SLIDE_DURATION_MS + 16L,
                "API 28 animated top-Hero RAM hit defers backdrop commit past 120ms text slide ("
                        + delayApi28Hit
                        + "ms)");
        // Cache miss on API 28 starts immediately (0ms) so background disk/network decode runs in
        // parallel
        check(
                HomeScreen.heroBackdropAfterTextDelayMs(28, true, false, false) == 0L,
                "API 28 cache miss starts background decode immediately (0ms)");
        // Preview switches skip text animators on API 28 anyway -> 0ms delay
        check(
                HomeScreen.heroBackdropAfterTextDelayMs(28, true, true, true) == 0L,
                "API 28 card-preview switch does not add backdrop delay (0ms)");
        // Non-animated switch (e.g. reduced motion) -> 0ms delay
        check(
                HomeScreen.heroBackdropAfterTextDelayMs(28, false, false, true) == 0L,
                "API 28 non-animated Hero switch applies cached backdrop immediately (0ms)");
        // Modern API 29+ (Skia/Vulkan HWUI) -> 0ms delay
        check(
                HomeScreen.heroBackdropAfterTextDelayMs(29, true, false, true) == 0L
                        && HomeScreen.heroBackdropAfterTextDelayMs(34, true, false, true) == 0L,
                "API 29+ keeps immediate 0ms RAM-cache Hero commit");
    }

    private static void testProductionSourceWiring() throws Exception {
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        String posterSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("ImmersivePoster.java")),
                        StandardCharsets.UTF_8);
        String budgetSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvMemoryBudget.java")),
                        StandardCharsets.UTF_8);
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);

        check(
                homeSrc.contains(
                                "final FixedBoundsTextView swipeHint = new FixedBoundsTextView(a);")
                        && homeSrc.contains("if (!TextUtils.equals(swipeHint.getText(), nextHint))")
                        && homeSrc.contains("swipeHint.flushLocalRelayout();")
                        && homeSrc.contains("if (Math.abs(heroDotsRow.getAlpha() - 1f) > 0.005f)")
                        && homeSrc.contains(
                                "if (heroSwipeHint != null && Math.abs(heroSwipeHint.getAlpha() - 1f) > 0.005f)")
                        && homeSrc.contains("heroBackdropAfterTextDelayMs(")
                        && homeSrc.contains("pendingHeroLoadAfterText"),
                "HomeScreen wires FixedBoundsTextView swipeHint, alpha guards, and post-text RAM backdrop stagger on Hero switch");

        check(
                posterSrc.contains("static boolean shouldStoreWideInMemCache(")
                        && posterSrc.contains("static boolean hasRamHeadroomForWidePrewarm(")
                        && posterSrc.contains("private static Bitmap peekWideMemCache(")
                        && posterSrc.contains("putWideMemCacheIfAllowed(")
                        && budgetSrc.contains("wideCacheBytes = 8 * 1024 * 1024;"),
                "ImmersivePoster and TvMemoryBudget wire 8 MiB 2-slot constrained hero cache, home-slot cache lookup, and non-evicting prewarm");

        // Confirm Round 17, 18, and 19 fixes remain completely intact
        check(
                ambientSrc.contains("boolean tryAcquireFresh(long nowMs)")
                        && ambientSrc.contains("backdropFramePacer.tryAcquireFresh(")
                        && ambientSrc.contains(
                                "return morphProgress < 1f || tvTerminalWaitTicks > 0;")
                        && homeSrc.contains("boolean needsFocusedCuratedArt()")
                        && homeSrc.contains(
                                "private boolean posterNeedsFocusedLoad(ImageView image)")
                        && homeSrc.contains("return childCount > 0;")
                        && homeSrc.contains("PorterDuff.Mode.DST_IN"),
                "Round 17-19 animation, curated 10s retry, strip culling, tryAcquireFresh, and DST_IN feather mask remain intact");
    }
}
