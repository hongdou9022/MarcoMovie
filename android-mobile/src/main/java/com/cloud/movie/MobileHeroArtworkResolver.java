package com.cloud.movie;

import android.content.ComponentCallbacks2;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Slot-bounded hero artwork & ambient palette resolver for Android Mobile / Foldable / Tablet.
 *
 * <p>Resolves genuine landscape backdrops ({@code w1280}/{@code w780}) on wide/landscape stages
 * when available, and gracefully falls back to the complete portrait poster ({@code
 * isLandscape = false}) so {@link MobileImmersiveBackdropView} engages portrait ambient extension
 * without stretching or cropping subjects.
 */
final class MobileHeroArtworkResolver {
    static final int MEMORY_CACHE_MAX_BYTES = 24 * 1024 * 1024;
    static final int MEMORY_CACHE_LOW_RAM_BYTES = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 14 * 1024 * 1024;
    private static final int MAX_PIXELS_STANDARD = 4_608_000; // crisp 2.5K+ for tablets without halving
    private static final int MAX_PIXELS_LOW_RAM = 921_600;
    private static final long MAX_TRANSIENT_DECODE_PIXELS = 16_777_216L;
    private static final float LANDSCAPE_RATIO_THRESHOLD = 1.15f;
    private static final float SLOT_ORIENTATION_HYSTERESIS = 1.12f;

    static final class DecodePlan {
        final int sampleSize;
        final int targetWidth;
        final int targetHeight;

        DecodePlan(int sampleSize, int targetWidth, int targetHeight) {
            this.sampleSize = sampleSize;
            this.targetWidth = targetWidth;
            this.targetHeight = targetHeight;
        }
    }

    /**
     * Pure-JVM slot-bounded decode plan: avoids power-of-2 halving of 2.6K-3.8K tablet backdrops
     * down to ~1300px (which looks blurry when upscaled back to 2560-3000px tablets). Instead keeps
     * {@code inSampleSize} coarse-safe against OOM and computes exact aspect-preserving downscale
     * dimensions when needed.
     */
    static DecodePlan computeDecodePlan(
            int srcW, int srcH, int slotWidthPx, int slotHeightPx, boolean lowMemoryDecode) {
        if (srcW <= 0 || srcH <= 0) return new DecodePlan(1, 0, 0);
        int maxEdge = lowMemoryDecode ? 1440 : 2560;
        long pixelCap = lowMemoryDecode ? MAX_PIXELS_LOW_RAM : MAX_PIXELS_STANDARD;
        int desiredW = slotWidthPx > 0 ? Math.min(maxEdge, Math.max(480, slotWidthPx)) : 1280;
        int desiredH = slotHeightPx > 0 ? Math.min(maxEdge, Math.max(480, slotHeightPx)) : 1280;

        int targetW = srcW;
        int targetH = srcH;
        double scale = 1.0d;
        if (targetW > maxEdge) scale = Math.min(scale, maxEdge / (double) targetW);
        if (targetH > maxEdge) scale = Math.min(scale, maxEdge / (double) targetH);
        long scaledPixels =
                (long) Math.max(1, Math.round(targetW * scale))
                        * (long) Math.max(1, Math.round(targetH * scale));
        if (scaledPixels > pixelCap) {
            scale *= Math.sqrt(pixelCap / (double) scaledPixels);
        }
        if (scale < 0.995d) {
            targetW = Math.max(1, (int) Math.round(srcW * scale));
            targetH = Math.max(1, (int) Math.round(srcH * scale));
        }

        int sampleFloorW = Math.max(desiredW, targetW);
        int sampleFloorH = Math.max(desiredH, targetH);
        int sample = 1;
        while ((srcW / (sample * 2)) >= sampleFloorW && (srcH / (sample * 2)) >= sampleFloorH) {
            sample *= 2;
        }
        long transientCap = lowMemoryDecode ? MAX_PIXELS_LOW_RAM : MAX_TRANSIENT_DECODE_PIXELS;
        while ((long) Math.max(1, srcW / sample) * (long) Math.max(1, srcH / sample)
                > transientCap) {
            sample *= 2;
        }
        return new DecodePlan(sample, targetW, targetH);
    }

    static boolean isCrispLandscapeForSlot(int bmpW, int bmpH, int slotWidthPx) {
        if (bmpW <= 0 || bmpH <= 0 || bmpW <= bmpH * LANDSCAPE_RATIO_THRESHOLD) return false;
        if (slotWidthPx <= 0) return true;
        return bmpW >= MobileImmersiveBackdropView.minCrispLandscapeWidth(slotWidthPx)
                && bmpH >= MobileImmersiveBackdropView.minCrispLandscapeHeight(slotWidthPx);
    }

    /**
     * Resolves whether an immersive hero slot should fetch a 16:9 landscape backdrop or a 2:3
     * portrait poster based on the live rendered slot geometry, seamlessly switching when foldables
     * unfold/fold or tablets rotate.
     */
    static boolean shouldPreferLandscapeForSlot(
            boolean posturePreferLandscape, int slotWidthPx, int slotHeightPx) {
        if (slotWidthPx > 0 && slotHeightPx > 0) {
            float aspect = (float) slotWidthPx / (float) slotHeightPx;
            if (aspect >= SLOT_ORIENTATION_HYSTERESIS) return true;
            if (aspect <= 1f / SLOT_ORIENTATION_HYSTERESIS) return false;
        }
        return posturePreferLandscape;
    }

    /** Selects the TMDB landscape backdrop tier matched to the live physical pixel width. */
    static String selectTmdbBackdropSize(int slotWidthPx, boolean lowRam) {
        if (lowRam) return "w780";
        if (slotWidthPx >= 1440) return "original";
        if (slotWidthPx >= 860) return "w1280";
        return "w780";
    }

    /** Selects the TMDB portrait poster tier matched to the live physical hero slot size. */
    static String selectTmdbPosterSize(int slotWidthPx, int slotHeightPx, boolean lowRam) {
        if (lowRam) return "w500";
        if (slotWidthPx >= 860 || slotHeightPx >= 1260) return "original";
        if (slotWidthPx >= 520 || slotHeightPx >= 780) return "w780";
        return "w500";
    }

    /**
     * Upgrades a direct poster/backdrop URL to the high-resolution tier appropriate for the target
     * device hero slot (e.g., TMDB w500/w780 -> w1280/original on tablets & foldables).
     */
    static String upgradeUrlForHeroSlot(
            String rawUrl,
            boolean preferLandscape,
            int slotWidthPx,
            int slotHeightPx,
            boolean lowRam) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        String upgraded = ImageLoader.upgradePosterUrl(rawUrl, true);
        if (upgraded.isEmpty()) upgraded = rawUrl.trim();
        int tpIdx = upgraded.indexOf("/t/p/");
        if (tpIdx >= 0) {
            String tier =
                    preferLandscape
                            ? selectTmdbBackdropSize(slotWidthPx, lowRam)
                            : selectTmdbPosterSize(slotWidthPx, slotHeightPx, lowRam);
            upgraded =
                    upgraded.replaceAll(
                            "/t/p/(?:w185|w300|w342|w500|w780|w1280)/", "/t/p/" + tier + "/");
        }
        return upgraded;
    }

    static final class HeroArtRequest {
        final int boundTmdbId;
        final String mediaType;
        final String title;
        final String year;
        final String posterUrl;
        final String backdropUrl;
        final boolean preferLandscape;
        final boolean isPrivate;
        final int slotWidthPx;
        final int slotHeightPx;

        HeroArtRequest(
                int boundTmdbId,
                String mediaType,
                String title,
                String year,
                String posterUrl,
                String backdropUrl,
                boolean preferLandscape,
                boolean isPrivate,
                int slotWidthPx,
                int slotHeightPx) {
            this.boundTmdbId = Math.max(0, boundTmdbId);
            this.mediaType = MobileClearLogoAudit.normalizeMediaType(mediaType);
            this.title = title == null ? "" : title.trim();
            this.year = MobileClearLogoAudit.extractFourDigitYear(year);
            this.posterUrl = posterUrl == null ? "" : posterUrl.trim();
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl.trim();
            this.preferLandscape = preferLandscape;
            this.isPrivate = isPrivate;
            this.slotWidthPx = Math.max(0, slotWidthPx);
            this.slotHeightPx = Math.max(0, slotHeightPx);
        }

        String cacheKey() {
            String scope = isPrivate ? "priv" : "pub";
            String orient = preferLandscape ? "land" : "port";
            String idPart;
            if (boundTmdbId > 0 && !mediaType.isEmpty()) {
                idPart = "tmdb:" + mediaType + ":" + boundTmdbId;
                // A later metadata response may supply a real backdrop after a poster fallback.
                if (preferLandscape && !backdropUrl.isEmpty()) idPart += "|bd:" + backdropUrl;
            } else if (preferLandscape && !backdropUrl.isEmpty()) {
                idPart = "bd:" + backdropUrl;
            } else if (!posterUrl.isEmpty()) {
                idPart = "ps:" + posterUrl;
            } else {
                idPart = "t:" + MobileClearLogoAudit.normalizeForStrictCompare(title) + ":" + year;
            }
            int bucketW = slotWidthPx > 0 ? ((slotWidthPx + 159) / 160) * 160 : 0;
            int bucketH = slotHeightPx > 0 ? ((slotHeightPx + 159) / 160) * 160 : 0;
            return scope + "|" + orient + "|" + idPart + "|" + bucketW + "x" + bucketH;
        }
    }

    static final class ResolvedHeroArt {
        final Bitmap bitmap;
        final boolean isLandscape;
        final int dominantColor;
        final int secondaryColor;
        final int bottomEdgeColor;
        final float highKeyFactor;
        final String sourceTag;
        final boolean fromCache;

        ResolvedHeroArt(
                Bitmap bitmap,
                boolean isLandscape,
                int dominantColor,
                int secondaryColor,
                int bottomEdgeColor,
                float highKeyFactor,
                String sourceTag,
                boolean fromCache) {
            this.bitmap = bitmap;
            this.isLandscape = isLandscape;
            this.dominantColor = dominantColor;
            this.secondaryColor = secondaryColor;
            this.bottomEdgeColor = bottomEdgeColor;
            this.highKeyFactor = Math.max(0f, Math.min(1f, highKeyFactor));
            this.sourceTag = sourceTag == null ? "" : sourceTag;
            this.fromCache = fromCache;
        }

        boolean isValid() {
            if (bitmap == null) return false;
            try {
                return !bitmap.isRecycled() && bitmap.getWidth() > 0 && bitmap.getHeight() > 0;
            } catch (Throwable ignored) {
                return true;
            }
        }

        ResolvedHeroArt asFromCache() {
            if (fromCache) return this;
            return new ResolvedHeroArt(
                    bitmap,
                    isLandscape,
                    dominantColor,
                    secondaryColor,
                    bottomEdgeColor,
                    highKeyFactor,
                    sourceTag,
                    true);
        }

        int estimatedBytes() {
            if (bitmap == null) return 1;
            try {
                return bitmap.isRecycled() ? 1 : Math.max(1, bitmap.getByteCount());
            } catch (Throwable ignored) {
                return 64 * 1024;
            }
        }
    }

    static final class PaletteMetrics {
        final int dominantColor;
        final int secondaryColor;
        final int bottomEdgeColor;
        final float highKeyFactor;

        PaletteMetrics(
                int dominantColor, int secondaryColor, int bottomEdgeColor, float highKeyFactor) {
            this.dominantColor = dominantColor;
            this.secondaryColor = secondaryColor;
            this.bottomEdgeColor = bottomEdgeColor;
            this.highKeyFactor = Math.max(0f, Math.min(1f, highKeyFactor));
        }
    }

    interface Callback {
        void onResolved(ResolvedHeroArt art);
    }

    private static final class FixtureArt {
        final Bitmap portrait;
        final Bitmap landscape;

        FixtureArt(Bitmap portrait, Bitmap landscape) {
            this.portrait = portrait;
            this.landscape = landscape;
        }
    }

    private static final class ByteLruCache {
        private final LinkedHashMap<String, ResolvedHeroArt> map =
                new LinkedHashMap<>(16, 0.75f, true);
        private int maxBytes;
        private int currentBytes;

        ByteLruCache(int maxBytes) {
            this.maxBytes = Math.max(512 * 1024, maxBytes);
        }

        synchronized ResolvedHeroArt get(String key) {
            return key == null ? null : map.get(key);
        }

        synchronized void put(String key, ResolvedHeroArt value) {
            if (key == null || value == null) return;
            ResolvedHeroArt prev = map.put(key, value);
            if (prev != null) currentBytes = Math.max(0, currentBytes - prev.estimatedBytes());
            currentBytes += value.estimatedBytes();
            trimLocked(maxBytes);
        }

        synchronized void remove(String key) {
            if (key == null) return;
            ResolvedHeroArt prev = map.remove(key);
            if (prev != null) currentBytes = Math.max(0, currentBytes - prev.estimatedBytes());
        }

        synchronized void resize(int newMaxBytes) {
            maxBytes = Math.max(512 * 1024, newMaxBytes);
            trimLocked(maxBytes);
        }

        synchronized void trimToSize(int targetBytes) {
            trimLocked(Math.max(0, targetBytes));
        }

        synchronized void evictAll() {
            map.clear();
            currentBytes = 0;
        }

        synchronized int maxBytes() {
            return maxBytes;
        }

        private void trimLocked(int limit) {
            Iterator<Map.Entry<String, ResolvedHeroArt>> it = map.entrySet().iterator();
            while (currentBytes > limit && it.hasNext()) {
                Map.Entry<String, ResolvedHeroArt> eldest = it.next();
                it.remove();
                currentBytes = Math.max(0, currentBytes - eldest.getValue().estimatedBytes());
            }
        }
    }

    private static final ByteLruCache MEMORY_CACHE = new ByteLruCache(MEMORY_CACHE_MAX_BYTES);
    private static final ConcurrentHashMap<String, FixtureArt> FIXTURE_ARTWORK =
            new ConcurrentHashMap<>();
    private static final SingleFlight<ResolvedHeroArt> IN_FLIGHT = new SingleFlight<>();
    private static volatile boolean lowRamBudget = false;
    private static final ExecutorService ART_POOL = createArtPool();

    private static ExecutorService createArtPool() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        4,
                        4,
                        20L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t =
                                    new Thread(
                                            () -> {
                                                try {
                                                    android.os.Process.setThreadPriority(
                                                            android.os.Process
                                                                    .THREAD_PRIORITY_BACKGROUND);
                                                } catch (Throwable ignored) {
                                                }
                                                r.run();
                                            },
                                            "mobile-hero-artwork");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private MobileHeroArtworkResolver() {}

    static void applyMemoryBudget(int memoryClassMb) {
        if (memoryClassMb > 0 && memoryClassMb <= 128) {
            lowRamBudget = true;
            MEMORY_CACHE.resize(MEMORY_CACHE_LOW_RAM_BYTES);
        }
    }

    static ResolvedHeroArt peekMemory(HeroArtRequest req) {
        if (req == null) return null;
        String key = req.cacheKey();
        ResolvedHeroArt hit = MEMORY_CACHE.get(key);
        if (hit == null) return null;
        if (!hit.isValid()) {
            MEMORY_CACHE.remove(key);
            return null;
        }
        return hit.asFromCache();
    }

    static void resolveAsync(final MainActivity a, final HeroArtRequest req, final Callback cb) {
        if (req == null) {
            deliverResult(a, cb, null);
            return;
        }
        final String key = req.cacheKey();

        ResolvedHeroArt memHit = peekMemory(req);
        if (memHit != null) {
            deliverResult(a, cb, memHit);
            return;
        }

        final FixtureArt fixture = findFixture(req, key);
        if (fixture != null) {
            ART_POOL.execute(
                    () -> {
                        Bitmap chosen;
                        boolean isLand;
                        if (req.preferLandscape) {
                            if (fixture.landscape != null && !fixture.landscape.isRecycled()) {
                                chosen = fixture.landscape;
                                isLand = isLandscapeBitmap(chosen);
                            } else {
                                chosen = fixture.portrait;
                                isLand = chosen != null && isLandscapeBitmap(chosen);
                            }
                        } else {
                            if (fixture.portrait != null && !fixture.portrait.isRecycled()) {
                                chosen = fixture.portrait;
                                isLand = isLandscapeBitmap(chosen);
                            } else {
                                chosen = fixture.landscape;
                                isLand = chosen != null && isLandscapeBitmap(chosen);
                            }
                        }
                        if (chosen == null || chosen.isRecycled()) {
                            deliverResult(a, cb, null);
                            return;
                        }
                        PaletteMetrics pm = analyzeBitmap(chosen, req.title);
                        ResolvedHeroArt art =
                                new ResolvedHeroArt(
                                        chosen,
                                        isLand,
                                        pm.dominantColor,
                                        pm.secondaryColor,
                                        pm.bottomEdgeColor,
                                        pm.highKeyFactor,
                                        "fixture",
                                        false);
                        MEMORY_CACHE.put(key, art);
                        deliverResult(a, cb, art);
                    });
            return;
        }

        if (a == null) {
            deliverResult(null, cb, null);
            return;
        }

        final boolean effectivePrivate = req.isPrivate || a.privateMode;
        final int ticket = a.generation;
        ART_POOL.execute(
                () -> {
                    if (a.isFinishing() || ticket != a.generation) return;
                    ResolvedHeroArt resolved = null;
                    try {
                        resolved =
                                IN_FLIGHT.get(
                                        key,
                                        () -> resolveSyncInternal(a, req, key, effectivePrivate));
                    } catch (Throwable e) {
                        AppLog.w("MobileHeroArtworkResolver", "resolveAsync failed", e);
                    }
                    if (a.isFinishing() || ticket != a.generation) return;
                    deliverResult(a, cb, resolved);
                });
    }

    private static void deliverResult(
            final MainActivity a, final Callback cb, final ResolvedHeroArt art) {
        if (cb == null) return;
        if (a == null) {
            cb.onResolved(art);
            return;
        }
        a.ui.post(
                () -> {
                    if (!a.isFinishing()) {
                        cb.onResolved(art);
                    }
                });
    }

    private static ResolvedHeroArt resolveSyncInternal(
            MainActivity a, HeroArtRequest req, String key, boolean effectivePrivate) {
        ResolvedHeroArt warm = peekMemory(req);
        if (warm != null) return warm;

        Bitmap bmp = null;
        String sourceTag = "";

        if (req.preferLandscape) {
            // 1. Direct landscape backdrop URL upgraded to slot-matched HD tier (w1280/original).
            if (!req.backdropUrl.isEmpty() && Cms.isHttp(req.backdropUrl)) {
                String upgradedBd =
                        upgradeUrlForHeroSlot(
                                req.backdropUrl,
                                true,
                                req.slotWidthPx,
                                req.slotHeightPx,
                                lowRamBudget);
                Bitmap directBd =
                        downloadAndDecodeSlotBounded(
                                a, upgradedBd, req.slotWidthPx, req.slotHeightPx);
                if (directBd != null
                        && isCrispLandscapeForSlot(
                                directBd.getWidth(), directBd.getHeight(), req.slotWidthPx)) {
                    bmp = directBd;
                    sourceTag = "direct_backdrop";
                } else if (directBd != null) {
                    directBd.recycle();
                }
            }

            // 2. TMDB landscape backdrop (w780 / w1280 / original) when allowed & non-private.
            if (bmp == null && !effectivePrivate && TmdbService.isAllowedForArtwork(a)) {
                String tmdbBdUrl = resolveTmdbBackdropUrl(a, req);
                if (!tmdbBdUrl.isEmpty()) {
                    Bitmap tmdbBd =
                            downloadAndDecodeSlotBounded(
                                    a, tmdbBdUrl, req.slotWidthPx, req.slotHeightPx);
                    if (tmdbBd != null
                            && isCrispLandscapeForSlot(
                                    tmdbBd.getWidth(), tmdbBd.getHeight(), req.slotWidthPx)) {
                        bmp = tmdbBd;
                        sourceTag = "tmdb_backdrop";
                    } else if (tmdbBd != null) {
                        tmdbBd.recycle();
                    }
                }
            }

            // 3. Graceful fallback to complete HD portrait poster -> triggers portrait ambient
            // extension mode on wide stages instead of stretching or cropping subjects. Never
            // downgrade a blurry CMS thumbnail over a crisp HD portrait: upgrade via TMDB portrait
            // whenever the source poster is smaller than HD.
            if (bmp == null) {
                Bitmap fallbackPoster = null;
                if (!req.posterUrl.isEmpty()) {
                    String upgraded =
                            upgradeUrlForHeroSlot(
                                    req.posterUrl,
                                    false,
                                    req.slotWidthPx,
                                    req.slotHeightPx,
                                    lowRamBudget);
                    Bitmap cand =
                            downloadAndDecodeSlotBounded(
                                    a,
                                    upgraded.isEmpty() ? req.posterUrl : upgraded,
                                    req.slotWidthPx,
                                    req.slotHeightPx);
                    if (cand != null) {
                        boolean crispPortrait =
                                !isLandscapeBitmap(cand)
                                        && cand.getWidth() >= 680
                                        && cand.getHeight() >= 960;
                        if (crispPortrait
                                || effectivePrivate
                                || !TmdbService.isAllowedForArtwork(a)) {
                            bmp = cand;
                            sourceTag = "poster_fallback";
                        } else {
                            fallbackPoster = cand;
                        }
                    }
                }
                if (bmp == null && !effectivePrivate && TmdbService.isAllowedForArtwork(a)) {
                    String tmdbPortraitUrl = resolveTmdbPortraitUrl(a, req);
                    if (!tmdbPortraitUrl.isEmpty()) {
                        Bitmap tmdbPoster =
                                downloadAndDecodeSlotBounded(
                                        a, tmdbPortraitUrl, req.slotWidthPx, req.slotHeightPx);
                        if (tmdbPoster != null && !isLandscapeBitmap(tmdbPoster)) {
                            bmp = tmdbPoster;
                            sourceTag = "tmdb_portrait_fallback";
                            if (fallbackPoster != null && !fallbackPoster.isRecycled()) {
                                fallbackPoster.recycle();
                                fallbackPoster = null;
                            }
                        } else if (tmdbPoster != null) {
                            tmdbPoster.recycle();
                        }
                    }
                }
                if (bmp == null && fallbackPoster != null && !fallbackPoster.isRecycled()) {
                    bmp = fallbackPoster;
                    sourceTag = "poster_fallback";
                }
            }
        } else {
            // Portrait-preferred stage (phone, wide foldable cover, book/dual-cabin vertical art):
            // 1. Try slot-upgraded poster first; accept immediately if already crisp HD portrait.
            Bitmap fallbackPoster = null;
            if (!req.posterUrl.isEmpty()) {
                String upgraded =
                        upgradeUrlForHeroSlot(
                                req.posterUrl,
                                false,
                                req.slotWidthPx,
                                req.slotHeightPx,
                                lowRamBudget);
                Bitmap cand =
                        downloadAndDecodeSlotBounded(
                                a,
                                upgraded.isEmpty() ? req.posterUrl : upgraded,
                                req.slotWidthPx,
                                req.slotHeightPx);
                if (cand != null) {
                    boolean crispPortrait =
                            !isLandscapeBitmap(cand)
                                    && cand.getWidth() >= 680
                                    && cand.getHeight() >= 960;
                    if (crispPortrait || effectivePrivate || !TmdbService.isAllowedForArtwork(a)) {
                        bmp = cand;
                        sourceTag = "poster";
                    } else {
                        fallbackPoster = cand;
                    }
                }
            }
            // 2. Upgrade blurry/small/landscape source poster via TMDB HD portrait poster.
            if (bmp == null && !effectivePrivate && TmdbService.isAllowedForArtwork(a)) {
                String tmdbPortraitUrl = resolveTmdbPortraitUrl(a, req);
                if (!tmdbPortraitUrl.isEmpty()) {
                    Bitmap tmdbPoster =
                            downloadAndDecodeSlotBounded(
                                    a, tmdbPortraitUrl, req.slotWidthPx, req.slotHeightPx);
                    if (tmdbPoster != null && !isLandscapeBitmap(tmdbPoster)) {
                        bmp = tmdbPoster;
                        sourceTag = "tmdb_portrait";
                        if (fallbackPoster != null && !fallbackPoster.isRecycled()) {
                            fallbackPoster.recycle();
                            fallbackPoster = null;
                        }
                    } else if (tmdbPoster != null) {
                        tmdbPoster.recycle();
                    }
                }
            }
            // 3. Fall back to decoded source poster or upgraded backdrop if needed.
            if (bmp == null && fallbackPoster != null && !fallbackPoster.isRecycled()) {
                bmp = fallbackPoster;
                sourceTag = "poster";
            }
            if (bmp == null && !req.backdropUrl.isEmpty()) {
                String upgradedBd =
                        upgradeUrlForHeroSlot(
                                req.backdropUrl,
                                true,
                                req.slotWidthPx,
                                req.slotHeightPx,
                                lowRamBudget);
                bmp =
                        downloadAndDecodeSlotBounded(
                                a, upgradedBd, req.slotWidthPx, req.slotHeightPx);
                if (bmp != null) {
                    sourceTag = "direct_backdrop";
                }
            }
        }

        if (bmp == null || bmp.isRecycled()) return null;
        boolean isLandscape = isLandscapeBitmap(bmp);
        PaletteMetrics pm = analyzeBitmap(bmp, req.title);
        ResolvedHeroArt art =
                new ResolvedHeroArt(
                        bmp,
                        isLandscape,
                        pm.dominantColor,
                        pm.secondaryColor,
                        pm.bottomEdgeColor,
                        pm.highKeyFactor,
                        sourceTag,
                        false);
        MEMORY_CACHE.put(key, art);
        return art;
    }

    private static final class TmdbWorkIdentity {
        final int tmdbId;
        final String mediaType;

        TmdbWorkIdentity(int tmdbId, String mediaType) {
            this.tmdbId = tmdbId;
            this.mediaType = mediaType;
        }
    }

    private static TmdbWorkIdentity resolveTmdbWorkIdentity(MainActivity a, HeroArtRequest req) {
        int tmdbId = req.boundTmdbId;
        String mediaType = req.mediaType;
        if (tmdbId > 0 && !mediaType.isEmpty()) {
            return new TmdbWorkIdentity(tmdbId, mediaType);
        }
        SeasonParser.SeasonMeta sm = SeasonParser.parseSeasonMeta(req.title);
        String cleanQuery = EpisodeNameCleaner.cleanSearchTitle(sm.baseTitle);
        if (cleanQuery == null || cleanQuery.trim().isEmpty()) return null;
        JSONObject searchJson = TmdbService.searchMultiSync(a, cleanQuery.trim());
        if (searchJson == null) return null;
        JSONArray results = searchJson.optJSONArray("results");
        if (results == null || results.length() == 0) return null;
        int bestScore = MobileClearLogoAudit.MIN_WORK_MATCH_SCORE - 1;
        JSONObject best = null;
        for (int i = 0; i < Math.min(10, results.length()); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String mt =
                    MobileClearLogoAudit.normalizeMediaType(item.optString("media_type", ""));
            if (mt.isEmpty()) {
                if (item.has("first_air_date") || item.has("name")) mt = "tv";
                else if (item.has("release_date") || item.has("title")) mt = "movie";
                else continue;
            }
            if (item.optInt("id", 0) <= 0) continue;
            String candTitle =
                    "tv".equals(mt) ? item.optString("name", "") : item.optString("title", "");
            String candOrig =
                    "tv".equals(mt)
                            ? item.optString("original_name", "")
                            : item.optString("original_title", "");
            String candDate =
                    "tv".equals(mt)
                            ? item.optString("first_air_date", "")
                            : item.optString("release_date", "");
            String candYear = candDate.length() >= 4 ? candDate.substring(0, 4) : "";
            int score =
                    MobileClearLogoAudit.scoreTmdbWorkMatch(
                            req.title,
                            req.year,
                            req.mediaType,
                            candTitle,
                            candOrig,
                            candYear,
                            mt);
            if (score > bestScore) {
                bestScore = score;
                best = item;
                mediaType = mt;
            }
        }
        if (best == null) return null;
        tmdbId = best.optInt("id", 0);
        return (tmdbId > 0 && !mediaType.isEmpty())
                ? new TmdbWorkIdentity(tmdbId, mediaType)
                : null;
    }

    private static String resolveTmdbBackdropUrl(MainActivity a, HeroArtRequest req) {
        TmdbWorkIdentity work = resolveTmdbWorkIdentity(a, req);
        if (work == null) return "";

        JSONObject images =
                TmdbService.fetchImagesJsonSync(a, work.tmdbId, "tv".equals(work.mediaType));
        if (images == null) return "";
        JSONArray backdrops = images.optJSONArray("backdrops");
        if (backdrops == null || backdrops.length() == 0) return "";

        String bestPath = "";
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < backdrops.length(); i++) {
            JSONObject b = backdrops.optJSONObject(i);
            if (b == null) continue;
            String fp = Cms.optSafeString(b, "file_path", "").trim();
            if (fp.isEmpty() || fp.toLowerCase(Locale.ROOT).endsWith(".svg")) continue;
            int w = b.optInt("width", 0);
            int h = b.optInt("height", 0);
            double ar = h > 0 ? ((double) w / h) : b.optDouble("aspect_ratio", 0.0d);
            if (w > 0 && w < 780) continue;
            if (ar < 1.45d || ar > 2.45d) continue;

            String lang = MobileClearLogoAudit.safeIso(Cms.optSafeString(b, "iso_639_1", ""));
            double score = 0.0d;
            if (lang.isEmpty()) score += 45.0d; // Clean textless backdrop preferred
            else if ("zh".equals(lang) || "cn".equals(lang) || lang.startsWith("zh-"))
                score += 32.0d;
            else if ("en".equals(lang)) score += 18.0d;
            else score += 5.0d;

            if (w >= 1920) score += 28.0d;
            else if (w >= 1280) score += 22.0d;
            else score += 10.0d;

            if (Math.abs(ar - 1.778d) <= 0.10d) score += 15.0d;
            score += Math.min(20.0d, b.optDouble("vote_average", 0.0d) * 2.0d);
            score += Math.min(10.0d, b.optInt("vote_count", 0) * 0.5d);

            if (score > bestScore) {
                bestScore = score;
                bestPath = fp;
            }
        }
        if (bestPath.isEmpty()) return "";
        String size = selectTmdbBackdropSize(req.slotWidthPx, lowRamBudget);
        return TmdbService.imageUrl(a, bestPath, size);
    }

    private static String resolveTmdbPortraitUrl(MainActivity a, HeroArtRequest req) {
        TmdbWorkIdentity work = resolveTmdbWorkIdentity(a, req);
        if (work == null) return "";

        JSONObject images =
                TmdbService.fetchImagesJsonSync(a, work.tmdbId, "tv".equals(work.mediaType));
        if (images == null) return "";
        JSONArray posters = images.optJSONArray("posters");
        if (posters == null || posters.length() == 0) return "";

        String bestPath = "";
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < posters.length(); i++) {
            JSONObject p = posters.optJSONObject(i);
            if (p == null) continue;
            String fp = Cms.optSafeString(p, "file_path", "").trim();
            if (fp.isEmpty() || fp.toLowerCase(Locale.ROOT).endsWith(".svg")) continue;
            int w = p.optInt("width", 0);
            int h = p.optInt("height", 0);
            double ar = h > 0 ? ((double) w / h) : p.optDouble("aspect_ratio", 0.0d);
            if (w > 0 && w < 500) continue;
            if (ar < 0.54d || ar > 0.78d) continue;

            String lang = MobileClearLogoAudit.safeIso(Cms.optSafeString(p, "iso_639_1", ""));
            double score = 0.0d;
            if ("zh".equals(lang) || "cn".equals(lang) || lang.startsWith("zh-")) score += 42.0d;
            else if (lang.isEmpty()) score += 38.0d;
            else if ("en".equals(lang)) score += 22.0d;
            else score += 6.0d;

            if (w >= 1400) score += 28.0d;
            else if (w >= 1000) score += 22.0d;
            else score += 10.0d;

            if (Math.abs(ar - 0.667d) <= 0.06d) score += 14.0d;
            score += Math.min(18.0d, p.optDouble("vote_average", 0.0d) * 2.0d);
            score += Math.min(10.0d, p.optInt("vote_count", 0) * 0.5d);

            if (score > bestScore) {
                bestScore = score;
                bestPath = fp;
            }
        }
        if (bestPath.isEmpty()) return "";
        String size = selectTmdbPosterSize(req.slotWidthPx, req.slotHeightPx, lowRamBudget);
        return TmdbService.imageUrl(a, bestPath, size);
    }

    private static Bitmap downloadAndDecodeSlotBounded(
            MainActivity a, String rawUrl, int slotWidthPx, int slotHeightPx) {
        try {
            byte[] bytes = TmdbService.fetchImageBytesSync(a, rawUrl, 4500, 6500, MAX_IMAGE_BYTES);
            if (bytes == null || bytes.length <= 128) return null;
            return decodeRgb565SlotBounded(bytes, slotWidthPx, slotHeightPx);
        } catch (IOException ignored) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeRgb565SlotBounded(byte[] bytes, int slotWidthPx, int slotHeightPx) {
        if (bytes == null || bytes.length <= 128) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            int srcW = opts.outWidth;
            int srcH = opts.outHeight;
            if (srcW <= 0 || srcH <= 0) return null;

            int sdk = 0;
            try {
                sdk = Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null);
            } catch (Throwable ignored) {
            }
            boolean lowMemoryDecode = lowRamBudget || (sdk >= 14 && sdk <= 23);
            DecodePlan plan =
                    computeDecodePlan(srcW, srcH, slotWidthPx, slotHeightPx, lowMemoryDecode);
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = plan.sampleSize;
            opts.inPreferredConfig =
                    lowMemoryDecode ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (decoded == null || decoded.isRecycled()) return null;
            if (plan.targetWidth > 0
                    && plan.targetHeight > 0
                    && (decoded.getWidth() > plan.targetWidth + 24
                            || decoded.getHeight() > plan.targetHeight + 24)) {
                Bitmap scaled =
                        Bitmap.createScaledBitmap(
                                decoded, plan.targetWidth, plan.targetHeight, true);
                if (scaled != null && scaled != decoded) {
                    decoded.recycle();
                    return scaled;
                }
            }
            return decoded;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isLandscapeBitmap(Bitmap bmp) {
        return bmp != null
                && !bmp.isRecycled()
                && bmp.getHeight() > 0
                && bmp.getWidth() > bmp.getHeight() * LANDSCAPE_RATIO_THRESHOLD;
    }

    private static PaletteMetrics analyzeBitmap(Bitmap bmp, String fallbackTitle) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 4 || bmp.getHeight() < 4) {
            int def = SeasonParser.defaultAmbientForTitle(fallbackTitle);
            return new PaletteMetrics(def, darkenRgb(def, 0.72f), def, 0.25f);
        }
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int cols = Math.min(24, w);
            int rows = Math.min(24, h);
            int[] grid = new int[cols * rows];
            for (int ry = 0; ry < rows; ry++) {
                int sy = Math.min(h - 1, (int) ((ry + 0.5f) * h / rows));
                int dstRow = ry * cols;
                for (int rx = 0; rx < cols; rx++) {
                    int sx = Math.min(w - 1, (int) ((rx + 0.5f) * w / cols));
                    grid[dstRow + rx] = bmp.getPixel(sx, sy);
                }
            }
            return analyzePixels(grid, cols, rows);
        } catch (Throwable ignored) {
            int def = SeasonParser.defaultAmbientForTitle(fallbackTitle);
            return new PaletteMetrics(def, darkenRgb(def, 0.72f), def, 0.25f);
        }
    }

    /**
     * Pure-JVM sampled pixel palette & high-key analyzer (zero RenderScript / Android dependencies).
     */
    static PaletteMetrics analyzePixels(int[] pixels, int w, int h) {
        if (pixels == null || w <= 0 || h <= 0 || pixels.length < (long) w * (long) h) {
            return new PaletteMetrics(0xFF182232, 0xFF101622, 0xFF0E121B, 0.25f);
        }
        long domR = 0, domG = 0, domB = 0, domW = 0;
        long secR = 0, secG = 0, secB = 0, secW = 0;
        long botR = 0, botG = 0, botB = 0, botCount = 0;
        double keyLumaSum = 0.0d;
        int keySamples = 0;

        int bottomBandStart = Math.max(0, (int) (h * 0.80f));
        int textZoneStartY = Math.max(0, (int) (h * 0.50f));
        int leftZoneEndX = Math.max(1, (int) (w * 0.55f));

        float[] hsv = new float[3];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int argb = pixels[row + x];
                int a = (argb >>> 24) & 0xff;
                if (a < 64) continue;
                int r = (argb >>> 16) & 0xff;
                int g = (argb >>> 8) & 0xff;
                int b = argb & 0xff;
                rgbToHsv(r, g, b, hsv);

                long weight = 1L + (long) (hsv[1] * 8.0f);
                if (hsv[2] > 0.12f && hsv[2] < 0.90f) weight += 3L;

                domR += r * weight;
                domG += g * weight;
                domB += b * weight;
                domW += weight;

                if (x >= w / 2 || y < h / 2) {
                    secR += r * weight;
                    secG += g * weight;
                    secB += b * weight;
                    secW += weight;
                }

                if (y >= bottomBandStart) {
                    botR += r;
                    botG += g;
                    botB += b;
                    botCount++;
                }

                if (y >= textZoneStartY || x < leftZoneEndX) {
                    double luma = (0.2126d * r + 0.7152d * g + 0.0722d * b) / 255.0d;
                    keyLumaSum += luma;
                    keySamples++;
                }
            }
        }

        int domColor =
                domW > 0
                        ? clampAmbientTone(
                                (int) (domR / domW),
                                (int) (domG / domW),
                                (int) (domB / domW),
                                0.18f,
                                0.34f)
                        : 0xFF182232;
        int secColor =
                secW > 0
                        ? clampAmbientTone(
                                (int) (secR / secW),
                                (int) (secG / secW),
                                (int) (secB / secW),
                                0.13f,
                                0.26f)
                        : darkenRgb(domColor, 0.72f);
        int botColor =
                botCount > 0
                        ? clampAmbientTone(
                                (int) (botR / botCount),
                                (int) (botG / botCount),
                                (int) (botB / botCount),
                                0.10f,
                                0.22f)
                        : darkenRgb(domColor, 0.62f);

        float avgKeyLuma = keySamples > 0 ? (float) (keyLumaSum / keySamples) : 0.25f;
        // Map raw luma smoothly into highKeyFactor [0..1] (dark scenes < 0.25 -> ~0, bright > 0.75
        // -> ~1)
        float highKey = Math.max(0f, Math.min(1f, (avgKeyLuma - 0.18f) / 0.62f));
        return new PaletteMetrics(domColor, secColor, botColor, highKey);
    }

    private static int clampAmbientTone(int r, int g, int b, float minV, float maxV) {
        float[] hsv = new float[3];
        rgbToHsv(r, g, b, hsv);
        if (hsv[1] > 0.04f && hsv[1] < 0.24f) {
            hsv[1] = 0.26f;
        } else {
            hsv[1] = Math.min(0.62f, hsv[1] * 1.12f);
        }
        hsv[2] = Math.max(minV, Math.min(maxV, hsv[2] * 0.48f + 0.04f));
        return hsvToRgb(hsv[0], hsv[1], hsv[2]);
    }

    private static int darkenRgb(int argb, float factor) {
        int r = Math.max(0, Math.min(255, Math.round(((argb >>> 16) & 0xff) * factor)));
        int g = Math.max(0, Math.min(255, Math.round(((argb >>> 8) & 0xff) * factor)));
        int b = Math.max(0, Math.min(255, Math.round((argb & 0xff) * factor)));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static void rgbToHsv(int r, int g, int b, float[] out) {
        float rf = r / 255.0f;
        float gf = g / 255.0f;
        float bf = b / 255.0f;
        float max = Math.max(rf, Math.max(gf, bf));
        float min = Math.min(rf, Math.min(gf, bf));
        float delta = max - min;
        float h = 0f;
        if (delta > 1e-5f) {
            if (max == rf) {
                h = 60f * (((gf - bf) / delta) % 6f);
            } else if (max == gf) {
                h = 60f * (((bf - rf) / delta) + 2f);
            } else {
                h = 60f * (((rf - gf) / delta) + 4f);
            }
            if (h < 0f) h += 360f;
        }
        float s = max > 1e-5f ? (delta / max) : 0f;
        out[0] = h;
        out[1] = s;
        out[2] = max;
    }

    private static int hsvToRgb(float h, float s, float v) {
        float c = v * s;
        float x = c * (1f - Math.abs(((h / 60f) % 2f) - 1f));
        float m = v - c;
        float rf = 0f, gf = 0f, bf = 0f;
        if (h < 60f) {
            rf = c;
            gf = x;
        } else if (h < 120f) {
            rf = x;
            gf = c;
        } else if (h < 180f) {
            gf = c;
            bf = x;
        } else if (h < 240f) {
            gf = x;
            bf = c;
        } else if (h < 300f) {
            rf = x;
            bf = c;
        } else {
            rf = c;
            bf = x;
        }
        int r = Math.max(0, Math.min(255, Math.round((rf + m) * 255f)));
        int g = Math.max(0, Math.min(255, Math.round((gf + m) * 255f)));
        int b = Math.max(0, Math.min(255, Math.round((bf + m) * 255f)));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static FixtureArt findFixture(HeroArtRequest req, String cacheKey) {
        if (FIXTURE_ARTWORK.isEmpty() || req == null) return null;
        FixtureArt hit = FIXTURE_ARTWORK.get(cacheKey);
        if (hit != null) return hit;
        if (req.boundTmdbId > 0 && !req.mediaType.isEmpty()) {
            hit = FIXTURE_ARTWORK.get("tmdb:" + req.mediaType + ":" + req.boundTmdbId);
            if (hit != null) return hit;
        }
        if (!req.title.isEmpty()) {
            hit = FIXTURE_ARTWORK.get(req.title);
            if (hit != null) return hit;
            hit = FIXTURE_ARTWORK.get(req.title.toLowerCase(Locale.ROOT));
            if (hit != null) return hit;
        }
        if (!req.backdropUrl.isEmpty()) {
            hit = FIXTURE_ARTWORK.get(req.backdropUrl);
            if (hit != null) return hit;
        }
        if (!req.posterUrl.isEmpty()) {
            hit = FIXTURE_ARTWORK.get(req.posterUrl);
            if (hit != null) return hit;
        }
        return null;
    }

    static void trimMemory(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            MEMORY_CACHE.evictAll();
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            MEMORY_CACHE.trimToSize(MEMORY_CACHE.maxBytes() / 2);
        }
    }

    static void clearAllCaches() {
        MEMORY_CACHE.evictAll();
    }

    static void registerFixtureArtwork(String key, Bitmap portrait, Bitmap landscape) {
        if (key == null || key.trim().isEmpty()) return;
        FIXTURE_ARTWORK.put(key.trim(), new FixtureArt(portrait, landscape));
        MEMORY_CACHE.evictAll();
    }

    static void clearFixtureArtwork() {
        FIXTURE_ARTWORK.clear();
        MEMORY_CACHE.evictAll();
    }
}
