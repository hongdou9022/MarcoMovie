package com.cloud.movie.tv;

import android.app.ActivityManager;
import android.content.Context;

/**
 * Single device-memory probe with separate per-task budgets for Android TV.
 *
 * <p>CPU core count alone never downgrades image quality: only genuine memory limits (low-RAM flag,
 * physical RAM, memory class, and max heap) separate severe low-RAM ({@code 1152} wide cap),
 * constrained TV ({@code 1280} home hero cap while keeping detail/poster/logo/playback untouched),
 * and standard TV ({@code 1920} wide cap).
 */
final class TvMemoryBudget {
    static final int TIER_STANDARD = 0;
    static final int TIER_CONSTRAINED = 1;
    static final int TIER_SEVERE_LOW_RAM = 2;

    static final int SEVERE_WIDE_MAX_W = 1152;
    static final int CONSTRAINED_HOME_WIDE_MAX_W = 1280;
    static final int STANDARD_WIDE_MAX_W = 1920;

    static final long SEVERE_TOTAL_MEM_BYTES = 1024L * 1024L * 1024L;
    static final long CONSTRAINED_TOTAL_MEM_BYTES = 1800L * 1024L * 1024L;

    static final class Profile {
        final boolean amLowRam;
        final int memoryClassMb;
        final long maxHeapBytes;
        final long totalMemBytes;
        final int tier;
        final int artworkPoolCap;
        final int imageCacheBytes;
        final int wideMemCacheBytes;
        final int portraitMemCacheBytes;
        final int homeWideMaxWidth;
        final int detailWideMaxWidth;

        Profile(
                boolean amLowRam,
                int memoryClassMb,
                long maxHeapBytes,
                long totalMemBytes,
                int tier,
                int artworkPoolCap,
                int imageCacheBytes,
                int wideMemCacheBytes,
                int portraitMemCacheBytes,
                int homeWideMaxWidth,
                int detailWideMaxWidth) {
            this.amLowRam = amLowRam;
            this.memoryClassMb = memoryClassMb;
            this.maxHeapBytes = maxHeapBytes;
            this.totalMemBytes = totalMemBytes;
            this.tier = tier;
            this.artworkPoolCap = artworkPoolCap;
            this.imageCacheBytes = imageCacheBytes;
            this.wideMemCacheBytes = wideMemCacheBytes;
            this.portraitMemCacheBytes = portraitMemCacheBytes;
            this.homeWideMaxWidth = homeWideMaxWidth;
            this.detailWideMaxWidth = detailWideMaxWidth;
        }

        boolean isLowRamTv() {
            return tier != TIER_STANDARD;
        }

        boolean isSevereLowRam() {
            return tier == TIER_SEVERE_LOW_RAM;
        }
    }

    private static volatile Profile cachedProfile;

    private TvMemoryBudget() {}

    /**
     * Pure-JVM tier & per-task budget resolver. Keeps severe low-RAM at {@code 1152} (never raised)
     * and only caps the home hero slot at {@code 1280} on constrained TVs (detail, posters, logos,
     * and playback resolution stay untouched). Optional {@code homeWideOverride} supports instant
     * A/B quality comparison or rollback ({@code 1920} / {@code 1280} / {@code 1152}).
     */
    static Profile resolve(
            boolean amLowRam,
            int memoryClassMb,
            long maxHeapBytes,
            long totalMemBytes,
            int homeWideOverride) {
        boolean severe =
                amLowRam
                        || (memoryClassMb > 0 && memoryClassMb <= 128)
                        || (totalMemBytes > 0L && totalMemBytes <= SEVERE_TOTAL_MEM_BYTES);
        boolean constrained =
                !severe
                        && ((memoryClassMb > 0 && memoryClassMb <= 256)
                                || (maxHeapBytes > 0L && maxHeapBytes <= 256L * 1024L * 1024L)
                                || (totalMemBytes > 0L
                                        && totalMemBytes <= CONSTRAINED_TOTAL_MEM_BYTES));
        int tier =
                severe
                        ? TIER_SEVERE_LOW_RAM
                        : (constrained ? TIER_CONSTRAINED : TIER_STANDARD);
        int artworkPoolCap = tier == TIER_STANDARD ? 12 : 8;
        int imageCacheBytes = ImageDecodePolicy.cacheBytes(memoryClassMb > 0 ? memoryClassMb : 192);
        int wideCacheBytes;
        int portraitCacheBytes;
        int homeWideMaxW;
        int detailWideMaxW;
        if (tier == TIER_SEVERE_LOW_RAM) {
            wideCacheBytes = 3 * 1024 * 1024;
            portraitCacheBytes = 2 * 1024 * 1024;
            homeWideMaxW = SEVERE_WIDE_MAX_W;
            detailWideMaxW = SEVERE_WIDE_MAX_W;
        } else if (tier == TIER_CONSTRAINED) {
            // A 1280-wide ARGB_8888 hero bitmap occupies ~3.52-3.74 MiB; 8 MiB fits a 2-slot
            // active working set (e.g., current + previous hero/card) without self-thrashing
            // HWUI TextureCache, while staying strictly below the 10 MiB standard TV tier.
            wideCacheBytes = 8 * 1024 * 1024;
            portraitCacheBytes = 4 * 1024 * 1024;
            homeWideMaxW = CONSTRAINED_HOME_WIDE_MAX_W;
            detailWideMaxW = STANDARD_WIDE_MAX_W;
        } else {
            wideCacheBytes = ImmersivePoster.WIDE_MEM_CACHE_MAX_BYTES;
            portraitCacheBytes = ImmersivePoster.PORTRAIT_HD_MEM_CACHE_MAX_BYTES;
            homeWideMaxW = STANDARD_WIDE_MAX_W;
            detailWideMaxW = STANDARD_WIDE_MAX_W;
        }
        if (homeWideOverride > 0 && tier != TIER_SEVERE_LOW_RAM) {
            int clamped = Math.max(SEVERE_WIDE_MAX_W, Math.min(STANDARD_WIDE_MAX_W, homeWideOverride));
            homeWideMaxW = clamped;
        }
        return new Profile(
                amLowRam,
                memoryClassMb,
                maxHeapBytes,
                totalMemBytes,
                tier,
                artworkPoolCap,
                imageCacheBytes,
                wideCacheBytes,
                portraitCacheBytes,
                homeWideMaxW,
                detailWideMaxW);
    }

    static Profile current(Context context) {
        Profile existing = cachedProfile;
        if (existing != null) return existing;
        boolean amLowRam = false;
        int memClass = 0;
        long totalMem = 0L;
        if (context != null) {
            try {
                ActivityManager am =
                        (ActivityManager)
                                context.getApplicationContext()
                                        .getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    amLowRam = am.isLowRamDevice();
                    memClass = am.getMemoryClass();
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    totalMem = mi.totalMem;
                }
            } catch (Throwable ignored) {
            }
        }
        Profile resolved =
                resolve(
                        amLowRam,
                        memClass,
                        Runtime.getRuntime().maxMemory(),
                        totalMem,
                        readDiagnosticHomeWideOverride());
        cachedProfile = resolved;
        return resolved;
    }

    static void resetForTest() {
        cachedProfile = null;
    }

    private static int readDiagnosticHomeWideOverride() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String raw =
                    (String)
                            sp.getMethod("get", String.class, String.class)
                                    .invoke(null, "debug.marco.home_wide_max_w", "");
            if (raw != null && !raw.trim().isEmpty()) {
                return Integer.parseInt(raw.trim());
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }
}
