"""CT-144. Run the actual direct-watch score callbacks with a deterministic UI queue and fake transports."""
import os
import re
from pathlib import Path
import subprocess
import tempfile
from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin

TESTS = Path(__file__).resolve().parent
SRC = TESTS.parent / "src/main/java/com/cloud/movie"


def between(text, start, stop):
    # AOSP formatting can wrap an assignment between the name and its value.
    # Locate both markers across line breaks, then copy the original Java verbatim.
    def locate(marker, offset):
        pattern = r"\s+".join(re.escape(word) for word in marker.split())
        match = re.compile(pattern).search(text, offset)
        if not match:
            raise ValueError(f"Java marker not found: {marker}")
        return match.start()

    first = locate(start, 0)
    return text[first:locate(stop, first)]


def watch_callbacks():
    detail = (SRC / "MobileDetailScreen.java").read_text("utf8")
    panel = (SRC / "CloudTvMobilePanel.java").read_text("utf8")
    watch = (SRC / "MobileWatchPage.java").read_text("utf8")
    overlay = (SRC / "MobilePlayerOverlay.java").read_text("utf8")
    chrome = (SRC / "PlayerChrome.java").read_text("utf8")
    playback = (SRC / "PlaybackController.java").read_text("utf8")
    assert "if (!drive) MobileDetailScreen.mediaSettingsReady(a)" in panel
    assert "a.mobilePlayerOverlay.mediaSettingsReady();" in panel
    assert "if (landscape && a.inlinePlayer == null)" in detail and "a.resolvePlayer(" in detail
    assert "a.mobilePlayerOverlay = new MobilePlayerOverlay(a, s, v, ep)" in playback
    assert "a.mobilePlayerOverlay.closeRatings()" in chrome
    assert "ratings.refresh();" in overlay and "ratings.close();" in overlay
    assert "TmdbService.enrichDetailAsync(" not in overlay
    assert "syncRatings();" in between(overlay, "void syncControlsVisibility()", "void setPipMode(")
    row = between(chrome, "private LinearLayout mobileTitleRow()", "void setWatchInfo(")
    assert "titleCol.addView(mobileTitleRow()" in chrome and "MobileFullscreenRatings.fits(" in row
    assert "OnClickListener" not in row and "OnTouchListener" not in row
    assert "host.refreshRatings.run()" in detail and "body.addView(ratings," in watch
    assert "MobileRatingBadges.renderDetailBar(" in detail
    assert "TmdbService.searchMultiSync(a, cleanTitle)" in (SRC / "ImageLoader.java").read_text("utf8")
    ready = detail[detail.index("MainActivity.Done<Cms.Video> bindWatchPage ="):]
    assert ready.index("refreshBinding.run();") < ready.index("watch.bind(")
    assert "present.accept(listing);" in ready and "bindWatchPage.accept(resolved);" in ready
    assert "ratingState.begin(TmdbService.website(a));" in ready and "enrichVerified.run();" in ready
    # Run the delayed work, identity guards, progress updates, fallback and final
    # callbacks verbatim. Omit unrelated artwork, episode and history updates.
    block = between(detail, "final Runnable triggerMdblistLookup =", "if (!isOfflineQaFixture && !a.privateMode)")
    block = block.replace(between(block, "final Runnable triggerKeylessAutoEpisodes =",
                                  "if (TmdbService.isConfigured(a))"),
                          "final Runnable triggerKeylessAutoEpisodes = () -> {};\n")
    block = block.replace(between(block, "activeTmdbId = meta.tmdbId;", "ratingState.tmdbMeta = meta;"),
                          "activeTmdbOriginalTitle = safeTrim(meta.originalTitle);\n")
    block = block.replace(between(block, "rebindArtworkAndLogo.run();", "onMeta = new TmdbService.DetailCallback"),
                          "};\n")
    refresh = between(detail, "retryRatings[0] = () ->", "final Runnable syncFavStyle =")
    return block + refresh


def main():
    harness = (TESTS / "MobileDirectRatingChecks.java.in").read_text("utf8")
    shims = {
        "android/content/Context.java": """package android.content;
public class Context {
    public java.io.File getCacheDir(){throw new AssertionError();}
    public Context getApplicationContext(){return this;}
}""",
        "android/app/Activity.java": """package android.app;
public class Activity extends android.content.Context {
    public boolean isFinishing(){return false;}
    public boolean isDestroyed(){return false;}
}""",
        "android/os/Handler.java": """package android.os;
public class Handler {
    public final java.util.ArrayDeque<Runnable> queue = new java.util.ArrayDeque<>();
    public boolean post(Runnable r){return queue.offer(r);}
    public boolean postDelayed(Runnable r,long ms){return queue.offer(r);}
    public void drain(){while(!queue.isEmpty())queue.remove().run();}
}""",
        "com/cloud/movie/MobileDirectRatingChecks.java": harness.replace("// WATCH_CALLBACKS", watch_callbacks()),
    }
    (TESTS.parent / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="rating-checks-", dir=TESTS.parent / "build") as tmp:
        work = Path(tmp)
        classes, stubs, *libs = compile_real_android_sources(work / "classes", work, [], shims)
        subprocess.run([resolve_jdk_bin() / ("java" + SUFFIX), "-Dfile.encoding=UTF-8", "-cp",
                        os.pathsep.join(map(str, [stubs, classes, *libs])),
                        "com.cloud.movie.MobileDirectRatingChecks", work],
                       check=True, timeout=40, cwd=ROOT)


if __name__ == "__main__":
    main()
