#!/usr/bin/env python3
"""Permanent offline regression for Quark harvesting, ticket pairing, error taxonomy, and QR guards.

Suite A compiles the REAL TvFtyCredentialHarvester, NetdiskCookieSync, TvFtyQuarkSession, and
PlaybackFailure classes (no harvester stub) to cover all 5 Codex cross-storage mix cases,
same-pref separate-key isolation, legacy mis-paired ticket safe recovery, cold-restart continuity,
and post-logout stale write-back rejection.

Suite B compiles the REAL TvCloudShareResolver, CspEngine, PluginDialogStyler, and PlaybackFailure
classes via android_compile_support to cover 5-way Quark error classification and unsolicited
plugin QR suppression gates.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_netdisk_account_isolation_checks as base
from android_compile_support import compile_real_android_sources

ROOT = Path(__file__).resolve().parents[2]


def run_suite_a(jdk, json_jar):
    stubs = dict(base.STUBS)
    sp_key = "android/content/SharedPreferences.java"
    stubs[sp_key] = (
        stubs[sp_key]
        .replace(
            "public final class SharedPreferences {",
            "public final class SharedPreferences {\n    public static volatile Runnable onApplyHook;",
        )
        .replace(
            "public void apply() {",
            "public void apply() {\n            Runnable h = SharedPreferences.onApplyHook;\n            if (h != null) h.run();",
        )
    )
    deps_key = "com/cloud/movie/tv/FixtureDependencies.java"
    stubs[deps_key] = (
        stubs[deps_key]
        .replace(
            "class AppLog {",
            "class AppLog { static void i(String tag, String text) {}",
        )
        .replace(
            "final SourceEngine configEngine = new SourceEngine()",
            "final CspEngine configEngine = new CspEngine()",
        )
    )
    stubs["dalvik/system/DexClassLoader.java"] = (
        "package dalvik.system; public class DexClassLoader extends ClassLoader {}"
    )
    stubs["com/github/catvod/crawler/Spider.java"] = (
        "package com.github.catvod.crawler; public class Spider {}"
    )
    stubs["com/github/catvod/spider/Cloud_quark.java"] = (
        "package com.github.catvod.spider; public class Cloud_quark {}"
    )
    stubs["com/github/catvod/spider/Pan.java"] = (
        "package com.github.catvod.spider; public class Pan { public Cloud_quark cloud; }"
    )
    stubs["com/cloud/movie/tv/RealHarvesterFixtures.java"] = """package com.cloud.movie.tv;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

class QueuedSourceEngine extends SourceEngine {
    SourceEngine delegate;
}

class CspEngine extends SourceEngine {
    Object spider = new Object();
    File pluginArtifact;

    static Set<ClassLoader> collectPluginLoaders(ClassLoader cl, Object spider) {
        return new HashSet<>();
    }
}

class TvCloudShareResolver {
    static String refreshedUcCookie(String s) {
        return "";
    }
}

class TvNetdiskDirectQr {
    String[] exchangeQuarkServiceTicket(String s, Object o) {
        return null;
    }

    String exchangeUcServiceTicket(String s, Object o) {
        return "";
    }

    static byte[] decodeBase64(String s) {
        return null;
    }
}
"""
    with tempfile.TemporaryDirectory(prefix="tv-quark-session-a-") as tmp:
        work = Path(tmp)
        stub_files = []
        for rel, body in stubs.items():
            p = work / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body, encoding="utf-8")
            stub_files.append(str(p))

        subprocess.run(
            [
                str(jdk / ("javac" + base.SUFFIX)),
                "-encoding",
                "UTF-8",
                "-source",
                "8",
                "-target",
                "8",
                "-Xlint:-options",
                "-cp",
                str(json_jar),
                "-d",
                str(work),
                str(base.SOURCES / "NetdiskCookieSync.java"),
                str(base.SOURCES / "TvFtyQuarkSession.java"),
                str(base.SOURCES / "TvFtyCredentialHarvester.java"),
                str(base.SOURCES / "PlaybackFailure.java"),
                str(Path(__file__).resolve().parent / "TvQuarkSessionChecks.java"),
                *stub_files,
            ],
            check=True,
        )
        subprocess.run(
            [
                str(jdk / ("java" + base.SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-Dfixture.root=" + str(work / "data"),
                "-cp",
                os.pathsep.join([str(work), str(json_jar)]),
                "com.cloud.movie.tv.TvQuarkSessionChecks",
            ],
            check=True,
        )


def run_suite_b(jdk):
    with tempfile.TemporaryDirectory(prefix="tv-quark-session-b-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        classes.mkdir(parents=True, exist_ok=True)
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvQuarkPlaybackErrorChecks.java"],
        )
        run_cp = os.pathsep.join([str(p) for p in cp])
        subprocess.run(
            [
                str(jdk / ("java" + base.SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvQuarkPlaybackErrorChecks",
            ],
            cwd=str(ROOT),
            check=True,
        )


def main():
    jdk = base.resolve_jdk_bin()
    json_jar = base.ensure_json_jar()
    run_suite_a(jdk, json_jar)
    run_suite_b(jdk)


if __name__ == "__main__":
    main()
