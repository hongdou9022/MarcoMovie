#!/usr/bin/env python3
"""Permanent offline behavioral regression for Round 19 Android TV fixes (Codex device-a94afb63):
1. Curated poster 10-second failure retry (source-extracted directly from HomeScreen.java):
   - Already-loaded cards never reload regardless of age or navigation state.
   - Failed empty cards never re-request within 10s (both idle and busy->settle).
   - Failed empty cards at >= 10s retry ONCE on focus (idle) or on settle (when focus stops there).
   - Immediate second re-focus after a retry does not double-request.
   - Rapid navigation (navigationBusy) keeps RAM memory-cache hit priority with zero network traffic.
   - Passing over a >=10s failed card during rapid navigation does NOT retry it on settle and does
     NOT dirty viewportPostersDeferred; only the final focused card retries.
   - Ordinary visible-range backfill scans (posterNeedsLoad) never retry >=10s failed cards.
   - Deferred portrait fallback (<10s), visibility guards, non-curated posters, and generation
     changes remain intact.
2. Horizontal strip viewport culling stays enabled for all populated strips (recovering Android 9
   FrameBuilder +0.7-1.1 ms IssueDrawCommands regression in row & wide-settle).
3. HomeAmbient.TvBackdropFramePacer.tryAcquireFresh() blocks 0..6ms post-draw coalescing from
   async field commits, preventing back-to-back 16.7ms frames behind Hero's f=0 texture upload.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
HOME_SRC = ROOT / "android-tv/src/main/java/com/pilipala/marcomovie/HomeScreen.java"

RUNTIME_STUBS = {
    "android/util/LruCache.java": """package android.util;
import java.util.LinkedHashMap;
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>();
    public LruCache(int maxSize) {}
    public synchronized V get(K key) { return map.get(key); }
    public synchronized V put(K key, V value) { return map.put(key, value); }
    public synchronized V remove(K key) { return map.remove(key); }
    public synchronized void evictAll() { map.clear(); }
}
""",
    "android/os/SystemClock.java": """package android.os;
public final class SystemClock {
    public static long testNowMs = 0L;
    public static long uptimeMillis() { return testNowMs; }
}
""",
    "android/content/Context.java": """package android.content;
public class Context {}
""",
    "android/view/View.java": """package android.view;
import android.content.Context;
public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;
    public View(Context context) {}
}
""",
}


def cut_method(source: str, header: str, indent: int = 4) -> str:
    idx = source.index(header)
    end_marker = "\n" + (" " * indent) + "}"
    end = source.index(end_marker, idx) + len(end_marker)
    return source[idx:end]


def build_curated_retry_harness(home_src: str) -> str:
    focus_marker = "if (itemIdx >= initialCount - 2)"
    focus_tail = home_src[home_src.index(focus_marker) :]
    assert "triggerFocusedCuratedPosterOnFocus(v, art);" in focus_tail, (
        "HomeScreen curated focus listener must invoke triggerFocusedCuratedPosterOnFocus(v, art)"
    )

    settle_head = "if (focusedPoster != null && posterNeedsFocusedLoad(focusedPoster))"
    assert settle_head in home_src, (
        "HomeScreen settleNavigation Priority 1 must check posterNeedsFocusedLoad(focusedPoster)"
    )
    settle_slice = home_src[home_src.index(settle_head) :]
    brace_start = settle_slice.index("{")
    depth = 1
    pos = brace_start + 1
    while depth > 0 and pos < len(settle_slice):
        ch = settle_slice[pos]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
        pos += 1
    settle_block = settle_slice[:pos]

    ambient_slice = home_src[home_src.index("final class AmbientPoster extends") :]
    ambient_methods = "\n".join(
        cut_method(ambient_slice, hdr, indent=8)
        for hdr in (
            "boolean needsCuratedArt()",
            "boolean needsFocusedCuratedArt()",
            "void requestFocusedCuratedArt()",
            "void requestCuratedArt()",
            "private void requestVisibleFallback(",
        )
    )

    load_methods = "\n".join(
        cut_method(home_src, hdr, indent=4)
        for hdr in (
            "private boolean posterNeedsLoad(",
            "private boolean posterNeedsFocusedLoad(",
            "private void triggerPosterLoad(",
            "private void triggerFocusedCuratedPosterOnFocus(",
        )
    )

    return f"""public class CuratedRetryHarness {{
    static long now;
    static android.graphics.Bitmap memCacheBitmap = null;
    static int memCacheLookups = 0;
    static int boundCallbackCount = 0;
    static int passed = 0;

    int posters, fallbacks, viewportDirtyMarks;
    boolean navigationBusy, viewportPostersDeferred;

    static void check(boolean cond, String label) {{
        if (!cond) throw new AssertionError("FAIL: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }}

    static class View {{
        static final int VISIBLE = 0;
        static final int INVISIBLE = 4;
        static final int GONE = 8;
    }}

    class ImageView extends View {{
        Object drawable;
        Object tag;
        int visibility = VISIBLE;
        boolean shown = true;
        boolean visibleRectOk = true;
        Runnable task;

        int getVisibility() {{ return visibility; }}
        Object getDrawable() {{ return drawable; }}
        Object getTag() {{ return tag; }}
        int getWidth() {{ return 150; }}
        int getHeight() {{ return 230; }}
        android.view.ViewGroup.LayoutParams getLayoutParams() {{ return null; }}
        boolean isShown() {{ return shown; }}
        boolean getGlobalVisibleRect(Object o) {{ return visibleRectOk; }}
        void postDelayed(Runnable r, long t) {{ task = r; }}
        void setImageBitmap(Object bm) {{ drawable = bm; }}
    }}

    static class android {{
        static class graphics {{
            static class Bitmap {{
                boolean recycled = false;
                boolean isRecycled() {{ return recycled; }}
            }}
        }}
        static class view {{
            static class ViewGroup {{
                static class LayoutParams {{ int width, height; }}
            }}
        }}
        static class os {{
            static class SystemClock {{
                static long uptimeMillis() {{ return now; }}
            }}
        }}
    }}

    static class Item {{
        String poster = "https://example.invalid/poster.jpg";
    }}

    class Host {{
        int generation = 1;
        boolean isTvDevice() {{ return true; }}
        void poster(String s, ImageView art) {{ posters++; }}
    }}

    Host a = new Host();

    static class ImageLoader {{
        static android.graphics.Bitmap peekMemoryCachedPoster(Host h, String s, int w, int y) {{
            memCacheLookups++;
            return memCacheBitmap;
        }}
    }}

    static class TvV17PosterCard {{
        static void onPosterBitmapBound(ImageView im, Object b) {{
            boundCallbackCount++;
        }}
    }}

    class Fill {{
        void markViewportChanged() {{ viewportDirtyMarks++; }}
    }}

    Fill backfillState = new Fill();

    class Portrait {{
        void loadCuratedPortrait(Host h, Item i, ImageView v, int g) {{ fallbacks++; }}
    }}

    Portrait ImmersivePoster = new Portrait();

    class AmbientPoster extends ImageView {{
        int requestedGeneration = Integer.MIN_VALUE;
        long requestedAt;
        boolean portraitFallbackDeferred;
        Object visibleRect = new Object();
        Item curatedItem = new Item();
{ambient_methods}
    }}

{load_methods}

    void focusCurated(View v, AmbientPoster art) {{
        triggerFocusedCuratedPosterOnFocus(v, art);
    }}

    void settleFocused(ImageView focusedPoster) {{
{settle_block}
    }}

    private AmbientPoster makeFailedCard(long t0, boolean loaded) {{
        now = t0;
        AmbientPoster art = new AmbientPoster();
        art.requestCuratedArt();
        now = t0 + 1600L;
        if (art.task != null) art.task.run();
        if (loaded) art.drawable = new Object();
        return art;
    }}

    public static void main(String[] args) {{
        // 1. Full 16-case Codex retry.csv matrix: age in {{2000,10000,12000,60000}} x busy x loaded
        int[] ages = new int[] {{2000, 10000, 12000, 60000}};
        for (int age : ages) {{
            for (boolean busy : new boolean[] {{false, true}}) {{
                for (boolean loaded : new boolean[] {{false, true}}) {{
                    memCacheBitmap = null;
                    CuratedRetryHarness h = new CuratedRetryHarness();
                    AmbientPoster art = h.makeFailedCard(100_000L, loaded);
                    check(h.posters == 1 && h.fallbacks == 1,
                            "initial fail baseline age=" + age + " busy=" + busy + " loaded=" + loaded);
                    now = 100_000L + age;
                    h.navigationBusy = busy;
                    h.focusCurated(new View(), art);
                    int afterFocus = h.posters;
                    if (busy) {{
                        h.navigationBusy = false;
                        now += 300L;
                        h.settleFocused(art);
                    }}
                    int afterSettle = h.posters;
                    boolean shouldRetry = !loaded && age >= 10_000;
                    int expectAfterFocus = (shouldRetry && !busy) ? 2 : 1;
                    int expectAfterSettle = shouldRetry ? 2 : 1;
                    check(
                            afterFocus == expectAfterFocus && afterSettle == expectAfterSettle,
                            "matrix age=" + age + " busy=" + busy + " loaded=" + loaded
                                    + " -> focus=" + afterFocus + " settle=" + afterSettle);
                    // Ordinary visible-range backfill scan must NEVER retry failed cards
                    check(
                            !h.posterNeedsLoad(art),
                            "visible backfill posterNeedsLoad stays false for age=" + age
                                    + " busy=" + busy + " loaded=" + loaded);
                }}
            }}
        }}

        // 2. Boundary timing: 9999ms idle (no retry), 9000ms busy + 300ms settle (no retry),
        //    9800ms busy + 300ms settle = 10100ms (retries at settle)
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster art = h.makeFailedCard(100_000L, false);
            now = 109_999L;
            h.navigationBusy = false;
            h.focusCurated(new View(), art);
            check(h.posters == 1, "age=9999ms idle does not retry prematurely");
        }}
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster art = h.makeFailedCard(100_000L, false);
            now = 109_000L;
            h.navigationBusy = true;
            h.focusCurated(new View(), art);
            h.navigationBusy = false;
            now += 300L; // 109,300 -> age 9300ms
            h.settleFocused(art);
            check(h.posters == 1, "age=9000ms busy + 300ms settle (9300ms) does not retry");
        }}
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster art = h.makeFailedCard(100_000L, false);
            now = 109_800L;
            h.navigationBusy = true;
            h.focusCurated(new View(), art);
            check(h.posters == 1, "age=9800ms busy does not fire network during navigation");
            h.navigationBusy = false;
            now += 300L; // 110,100 -> age 10100ms
            h.settleFocused(art);
            check(h.posters == 2, "age=9800ms busy + 300ms settle (10100ms) retries once on settle");
        }}

        // 3. Immediate repeat-focus deduplication after retry, then single retry again after next 10s
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster art = h.makeFailedCard(100_000L, false);
            now = 110_000L;
            h.focusCurated(new View(), art);
            check(h.posters == 2, "first >=10s focus retries once (posters=2)");
            now = 110_050L;
            h.focusCurated(new View(), art);
            check(h.posters == 2, "immediate re-focus +50ms after retry does not duplicate");
            now = 119_999L;
            h.focusCurated(new View(), art);
            check(h.posters == 2, "re-focus 9999ms after retry still blocked");
            now = 120_000L;
            h.focusCurated(new View(), art);
            check(h.posters == 3, "re-focus 10000ms after failed retry permits one fresh attempt");
        }}

        // 4. RAM memory-cache hit priority during navigationBusy on a >=10s failed card
        {{
            memCacheLookups = 0;
            boundCallbackCount = 0;
            memCacheBitmap = new android.graphics.Bitmap();
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster art = h.makeFailedCard(100_000L, false);
            now = 115_000L;
            h.navigationBusy = true;
            h.focusCurated(new View(), art);
            check(
                    memCacheLookups == 1
                            && art.drawable == memCacheBitmap
                            && boundCallbackCount == 1
                            && h.posters == 1
                            && !h.viewportPostersDeferred,
                    "navigationBusy hits RAM cache first on >=10s empty card with zero network requests");
            h.navigationBusy = false;
            now += 300L;
            h.settleFocused(art);
            check(h.posters == 1, "settle skips already RAM-bound card without re-requesting");
            memCacheBitmap = null;
        }}

        // 5. Passed-over >=10s failed card during rapid navigation must NOT retry at settle or dirty backfill
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster passedOver = h.makeFailedCard(100_000L, false);
            AmbientPoster finalLoaded = h.makeFailedCard(100_000L, true);
            now = 120_000L;
            h.navigationBusy = true;
            h.focusCurated(new View(), passedOver);
            h.focusCurated(new View(), finalLoaded);
            check(
                    h.posters == 2 && !h.viewportPostersDeferred && h.viewportDirtyMarks == 0,
                    "passing over >=10s failed card during navigationBusy avoids network and avoids dirtying viewport backfill");
            h.navigationBusy = false;
            now += 300L;
            h.settleFocused(finalLoaded);
            check(
                    h.posters == 2 && !h.posterNeedsLoad(passedOver),
                    "after settle on another card, passed-over >=10s failed card is not retried by settle or visible backfill");
        }}

        // 6. Deferred portrait fallback (<10s) still marks viewport deferred during busy and resumes fallback only
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            now = 100_000L;
            AmbientPoster art = h.new AmbientPoster();
            art.requestCuratedArt();
            h.navigationBusy = true;
            now = 101_600L;
            art.task.run(); // sets portraitFallbackDeferred=true because navigationBusy=true
            check(
                    art.portraitFallbackDeferred && h.fallbacks == 0 && art.needsCuratedArt(),
                    "portrait fallback deferred while navigationBusy");
            h.viewportPostersDeferred = false;
            h.viewportDirtyMarks = 0;
            now = 102_000L;
            h.focusCurated(new View(), art);
            check(
                    h.viewportPostersDeferred && h.viewportDirtyMarks == 1 && h.posters == 1,
                    "focusing deferred-portrait card during busy keeps viewportPostersDeferred=true");
            h.navigationBusy = false;
            now = 102_300L;
            h.settleFocused(art);
            check(
                    h.posters == 1 && h.fallbacks == 1 && !art.portraitFallbackDeferred,
                    "settle runs deferred portrait fallback without restarting primary image");
        }}

        // 7. Visibility, non-curated poster, null curatedItem, and page generation-change guards
        {{
            memCacheBitmap = null;
            CuratedRetryHarness h = new CuratedRetryHarness();
            AmbientPoster hidden = h.makeFailedCard(100_000L, false);
            hidden.visibility = View.INVISIBLE;
            now = 120_000L;
            check(!h.posterNeedsFocusedLoad(hidden), "INVISIBLE poster is skipped by posterNeedsFocusedLoad");

            AmbientPoster noItem = h.makeFailedCard(100_000L, false);
            noItem.curatedItem = null;
            check(!noItem.needsFocusedCuratedArt(), "null curatedItem returns false from needsFocusedCuratedArt");

            ImageView nonCurated = h.new ImageView();
            nonCurated.tag = "https://example.invalid/lib.jpg";
            check(h.posterNeedsFocusedLoad(nonCurated), "non-curated empty poster with URL tag needs focused load");
            h.settleFocused(nonCurated);
            check(h.posters == 3, "settleFocused dispatches triggerPosterLoad for non-curated empty poster");

            AmbientPoster genCard = h.makeFailedCard(100_000L, false);
            now = 100_200L; // only 200ms later
            check(!genCard.needsFocusedCuratedArt(), "same generation <10s does not need load");
            h.a.generation = 2;
            check(genCard.needsCuratedArt() && genCard.needsFocusedCuratedArt(),
                    "new page generation reloads empty card even within 10s");
        }}

        System.out.println("ALL CURATED RETRY HARNESS CHECKS PASSED (" + passed + " checks)");
    }}
}}
"""


def main() -> None:
    jdk_bin = resolve_jdk_bin()
    home_src = HOME_SRC.read_text(encoding="utf-8")

    with tempfile.TemporaryDirectory(prefix="tv-round19-") as tmp:
        work = Path(tmp)

        # Part A: Compile real HomeScreen + HomeAmbient bytecode and run TvRound19Checks
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvRound19Checks.java"],
            extra_runtime_stubs=RUNTIME_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvRound19Checks",
            ],
            cwd=str(ROOT),
            check=True,
        )

        # Part B: Compile & execute source-extracted real curated retry harness
        harness_dir = work / "retry_harness"
        harness_dir.mkdir(parents=True, exist_ok=True)
        harness_java = harness_dir / "CuratedRetryHarness.java"
        harness_java.write_text(build_curated_retry_harness(home_src), encoding="utf-8")
        subprocess.run(
            [
                str(jdk_bin / ("javac" + SUFFIX)),
                "-encoding",
                "UTF-8",
                str(harness_java),
            ],
            cwd=str(ROOT),
            check=True,
        )
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                str(harness_dir),
                "CuratedRetryHarness",
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
