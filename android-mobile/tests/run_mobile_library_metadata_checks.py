"""Compile real mobile sources and check metadata language with synthetic profiles only."""
import os
import re
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
TESTS = Path(__file__).resolve().parent


def check_display_wiring():
    source = ROOT / "android-mobile/src/main/java/com/cloud/movie"
    discovery = (source / "MobileCuratedDiscovery.java").read_text("utf-8")
    section = (source / "MobileCuratedSection.java").read_text("utf-8")
    wall = (source / "MobileCuratedWallScreen.java").read_text("utf-8")
    calls = re.findall(r"MobileCuratedDiscovery\.peekModule\(([^)]*)\)", section)
    assert calls and all(call.strip().startswith("a,") for call in calls), "home must read with account context"
    calls = re.findall(r"MobileCuratedDiscovery\.peekById\(([^)]*)\)", wall)
    assert calls and all(call.strip().startswith("a,") for call in calls), "wall must read with account context"
    fingerprint = section.split("private static String buildCuratedRenderFingerprint(", 1)[1].split("    /**", 1)[0]
    assert "MobileCuratedDiscovery.moduleFingerprint(list)" in fingerprint, "home must compare full content"
    refresh = wall.split("final String initialContent", 1)[1].split("static boolean needsContentRefresh", 1)[0]
    assert "needsContentRefresh(initialContent, latest)" in refresh, "wall must refresh same-count content"
    batch = discovery.split("private static void runModuleBatch(", 1)[1].split("static String normalizePosterUrl", 1)[0]
    assert "moduleUpdated(before, after)" in batch and "fetchedAtMs" not in batch, "batch must notify replacement and eviction"
    assert batch.index("fetchModuleSync(") < batch.index("peekModule(a, spec)") < batch.index("CacheEntry after"), "batch must recheck policy after a request before comparing caches"
    context = discovery.split("static List<Cms.Video> peekModule(MainActivity a, ModuleSpec spec)", 1)[1].split("static List<Cms.Video> peekModule(ModuleSpec spec, boolean", 1)[0]
    assert ("TmdbService.isAllowedForArtwork(a)" in context
            and "return peekModule(spec, allowed, metadata.language)" in context), "context must pass policy and its language snapshot"
    print("PASS mobile home/wall metadata display wiring (7 checks)")


def main():
    check_display_wiring()
    with tempfile.TemporaryDirectory(prefix="mobile-library-metadata-", dir=TESTS.parent / "build") as temp:
        work = Path(temp)
        cp = compile_real_android_sources(
            classes_dir=work / "classes", work_dir=work,
            test_sources=[TESTS / "MobileLibraryMetadataChecks.java",
                          TESTS / "MobileStrictTmdbChecks.java",
                          TESTS / "MobileScopedFavoriteChecks.java"])
        for check in ("MobileLibraryMetadataChecks", "MobileStrictTmdbChecks", "MobileScopedFavoriteChecks"):
            subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)),
                            "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, cp)),
                            "com.cloud.movie." + check], cwd=ROOT, check=True, timeout=45)


if __name__ == "__main__":
    (TESTS.parent / "build").mkdir(exist_ok=True)
    main()
