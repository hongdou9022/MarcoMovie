"""Build an unsigned, self-instrumenting CT-138 APK using only local tools."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
TV = HERE.parents[1]
SRC = TV / "src/main/java/com/cloud/movie/tv"
OUT = TV / "build/ct138"
sys.path.insert(0, str(HERE.parent))
from run_tv_viewing_sync_checks import snapshot


def sources(work):
    """Compile verbatim sections of the current TV client, without the app or host shims."""
    def read(name):
        return (SRC / (name + ".java")).read_text("utf8")

    def section(text, start, stop="\n"):
        marker = "\n    " + start
        if text.count(marker) != 1:
            raise ValueError(f"Expected one TV source marker: {start}")
        i = text.index(marker) + 1
        return text[i:text.index(stop, i)]

    for name in ("LibraryWire", "TvHistoryProjection", "TvManagedResumeBindings",
                 "TvSourceEdition", "WorkerPreferences"):
        body = read(name).replace("package com.cloud.movie.tv;", "package local.ct138.tv;", 1)
        (work / (name + ".java")).write_text(body, "utf8")

    client = read("ViewingLibrary")
    host = (HERE.parent / "TvViewingSyncProbe.java.in").read_text("utf8")
    methods = [
        section(client, "private static final String PROCESS"),
        section(client, "private final MainActivity a;", "    static boolean identityReady("),
        section(client, "private boolean enabled()"),
        section(client, "private String key(", "    private static Map<String,JSONObject> managed("),
        section(client, "private static final class Rejected ", "    // Resolve a cloud episode"),
        section(client, "private JSONObject find(", "    private void refresh("),
        section(client, "private static volatile TvManagedResumeBindings resumeBindings;"),
        section(client, "private static boolean plainActive(", "    private String knownSeries("),
        section(client, "private int wireVersion="),
        section(client, "private JSONObject envelope("),
        section(client, "private static final class IdentityHold "),
        section(client, "private JSONObject scopedSource(", "    // One bounded, account-scoped"),
        section(client, "private boolean readBack;"),
        section(client, "private void sortProjectedCards(", "    private void notifyLibraryPage("),
        section(client, "private boolean projectHidden(", "\n    }") + "\n    }",
    ]
    template = (HERE / "StorageProbe.java.in").read_text("utf8")
    for marker, code in (
        ("// TV_CLIENT", "\n".join(methods)),
        ("// TV_KEYS", "\n".join(section(read("Prefs"), "static final String " + key + " =")
                                for key in ("FILE", "FAVORITES", "WATCH_HISTORY"))),
        ("// TV_POSTER", section(read("LibraryPoster"), "private static String cacheKey(", "    interface PosterReady")),
        ("// TV_HTTP", section(read("Cms"), "public static boolean isHttp(", "\n    }") + "\n    }"),
        ("// TV_CARD_CHECKS", section(host, "    JSONArray history=cards(Prefs.WATCH_HISTORY), favorites=", "\n    }")),
    ):
        if template.count(marker) != 1:
            raise ValueError(marker)
        template = template.replace(marker, code)
    (work / "StorageProbe.java").write_text(template, "utf8")


def fixtures(assets):
    assets.mkdir()
    pages = assets / "pages.jsonl"
    snapshot(pages)
    with pages.open(encoding="utf8") as stream:
        first = json.loads(next(stream))["changes"]
        if sum(1 for _ in stream) != 899:
            raise ValueError("Expected 900 snapshot pages")
    # Reuse the exact keys and JSON values used by the TV volume case.
    changes = []
    for kind, key in (("progress", "work-00000\ncut\ns02-e6"), ("favorite", "work-00001"),
                      ("history", "work-00002")):
        row = next(item for item in first if item["kind"] == kind and item["key"] == key)
        row["revision"] = 90001 + len(changes)
        if kind == "progress":
            row["value"]["positionMs"] = 57321
        else:
            row["deleted"] = True
            del row["value"]
        changes.append(row)
    delta = dict(schemaVersion=2, changes=changes, revision=90003, nextCursor=90003, hasMore=False)
    (assets / "delta.json").write_text(json.dumps(delta, separators=(",", ":")), "utf8")


def main():
    def exe(folder, name):
        return folder / (name + (".exe" if os.name == "nt" else ""))

    jdk = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    android = TV.parent / "tools/android-36/android.jar"
    apk = OUT / "tv-storage-unsigned.apk"
    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT) as folder:
        work = Path(folder)
        classes, dex = work / "classes", work / "dex"
        classes.mkdir()
        dex.mkdir()

        def run(*args):
            subprocess.run(args, cwd=work, check=True)

        sources(work)
        jvm = ["-XX:ActiveProcessorCount=2", "-Djava.io.tmpdir=" + str(work)]
        run(exe(jdk, "javac"), *["-J" + opt for opt in jvm], "-encoding", "UTF-8",
            "--release", "8", "-classpath", android,
            "-d", classes, *sorted(work.glob("*.java")))
        with zipfile.ZipFile(work / "probe.jar", "w") as jar:
            for item in sorted(classes.rglob("*.class")):
                jar.write(item, item.relative_to(classes).as_posix())
        run(exe(jdk, "java"), *jvm, "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
            "--min-api", "23", "--lib", android, "--output", dex, "probe.jar")
        fixtures(work / "assets")
        run(exe(sdk, "aapt2"), "link", "-I", android, "--manifest", HERE / "AndroidManifest.xml",
            "-A", "assets", "-o", "probe.apk")
        with zipfile.ZipFile(work / "probe.apk", "a") as out:
            out.writestr(zipfile.ZipInfo("classes.dex"), (dex / "classes.dex").read_bytes())
        run(exe(sdk, "zipalign"), "-f", "4", "probe.apk", apk)
        run(exe(sdk, "zipalign"), "-c", "4", apk)
        run(exe(sdk, "aapt2"), "dump", "permissions", apk)
    print(apk, "sha256=" + hashlib.sha256(apk.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
