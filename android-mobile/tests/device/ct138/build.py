"""Build the unsigned, self-targeting CT-138 Android SQLite probe. Never runs adb."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
TESTS = HERE.parents[1]
MOBILE = TESTS.parent
ROOT = MOBILE.parent
SRC = MOBILE / "src/main/java/com/cloud/movie"
PACKAGE = "local.ct138.mobile"
ENTRY = "com.cloud.movie.Sync138"
sys.dont_write_bytecode = True
sys.path.insert(0, str(TESTS))


def require(ok, message):
    if not ok:
        raise ValueError(message)


def cut(src, start, end="\n"):
    pos = src.index("    " + start)
    return src[pos:src.index(end, pos)]


def method(src, start):
    return cut(src, start, "\n    }") + "\n    }"


def replace_once(src, old, new):
    require(src.count(old) == 1, "unexpected source marker " + old)
    return src.replace(old, new)


def extract(out):
    def source(name):
        return (SRC / (name + ".java")).read_text(encoding="utf8")

    # Same section boundaries as scripts/test_cloudtv_library_client.py. Keep Android
    # database, cursor, statement, editor and durability calls exactly as shipped.
    lib = source("ViewingLibrary")
    methods = [
        cut(lib, "private static final String PROCESS"),
        cut(lib, "private final MainActivity a;", "    static boolean identityReady("),
        cut(lib, "private boolean enabled("), cut(lib, "private String key("),
        method(lib, "private static String cardKey("),
        method(lib, "private boolean currentScreen("),
        cut(lib, "private static final class Rejected ", "    // Resolve a cloud episode"),
        cut(lib, "private JSONObject find(", "    private void refresh("),
        cut(lib, "private static volatile ManagedResumeBindings resumeBindings"),
        method(lib, "private static boolean plainActive("),
        cut(lib, "private int wireVersion="),
        cut(lib, "private JSONObject envelope("),
        cut(lib, "private static final class IdentityHold "),
        method(lib, "private JSONObject scopedSource("),
        cut(lib, "private boolean readBack;"),
        cut(lib, "private static void sortProjectedCards(", "    /** Adopt old outbox safely:"),
    ]
    body = replace_once("\n".join(methods), "account=CloudTvSession.get(a);", "account=new CloudTvSession();")
    for signature in ("private void pages(", "private void project(", "private void open()",
                      "private JSONObject request(", "private void check()"):
        require(method(lib, signature) in body, "changed production method " + signature)
    print("Production extraction SHA256", hashlib.sha256(body.encode()).hexdigest(), flush=True)

    recovery = (TESTS / "MobileSyncRecovery.java.in").read_text(encoding="utf8")
    fixture = (ROOT / "scripts/fixtures/ct55/LibraryClient.java").read_text(encoding="utf8")
    session = method(recovery, "class CloudTvSession {")
    session = replace_once(session, "return selected;", "return a.run + a.run;")
    session = replace_once(session, "return active.device;", 'return "ct138-" + a.run;')
    session = replace_once(session, "class Reply {", "long generation() { return epoch; }\n        class Reply {")
    # The host JSON library has unchecked exceptions. Android's JSONException is checked.
    replies = [session]
    for src, signature in ((fixture, "JSONObject change("), (fixture, "JSONObject page("),
                           (recovery, "JSONObject delta(")):
        code = method(src, signature)
        replies.append(code.replace("{", " throws JSONException {", 1))

    history = source("WatchHistory")
    scoped = source("MobileScopedLibrary")
    poster = source("LibraryPoster")
    support = {
        "PREF_KEYS": "\n".join(cut(source("Prefs"), "static final String " + key + " =")
                                for key in ("FILE", "WATCH_HISTORY", "FAVORITES")),
        "LOCK": cut(scoped, "private static final Object LEGACY_MOVIE_LOCK", "    private String activeOwner()"),
        "POSTER": method(poster, "private static String cacheKey(") + "\n" + method(poster, "static String cached("),
        "HTTP_TEST": method(source("Cms"), "public static boolean isHttp("),
        "REVISION": cut(history, "private static final java.util.concurrent.atomic.AtomicLong REVISION",
                        "    private static volatile Thread storageThread;") + method(history, "static void bumpRevision("),
        "REPLIES": "\n".join(replies),
        "PRODUCTION": body,
    }
    code = (HERE / "ViewingLibrary.java.in").read_text(encoding="utf8")
    for mark, section in support.items():
        code = replace_once(code, "// " + mark, section)
    require("java.sql." not in code and "jdbc:" not in code, "host adapter")
    out.write_text(code, encoding="utf8")
    return [out, HERE / "Sync138.java", *(SRC / (name + ".java") for name in
            ("LibraryWire", "ManagedResumeBindings", "MobileEpisodeScope", "MobileHistoryProjection",
             "WorkerPreferences"))]


def snapshot(assets):
    from run_mobile_sync_recovery_checks import snapshot as generate
    generate(assets)
    revision = pages = 0
    history, favorites, progress = set(), set(), set()
    with (assets / "snapshot.ndjson").open(encoding="utf8") as f:
        for line in f:
            items = json.loads(line)
            require(len(items) == 100, "page size")
            pages += 1
            for item in items:
                revision += 1
                require(item["revision"] == revision and not item["deleted"], "fixture ordering")
                value, kind = item["value"], item["kind"]
                media = value["mediaId"]
                if kind == "history":
                    require((value["editionId"], value["episodeId"], value["lineId"]) ==
                            ("cut", "s02-e6", "line-0"), "history binding")
                    history.add(media)
                elif kind == "favorite":
                    favorites.add(media)
                elif kind == "progress" and value["episodeId"] == "s02-e6":
                    edition = value["editionId"]
                    require(value["positionMs"] == 7000 + int(media[5:]) + (50000 if edition == "main" else 0),
                            "version position")
                    progress.add((media, edition))
    require((pages, revision) == (900, 90000), "incomplete fixture")
    ids = {f"work-{n:05d}" for n in range(5000)}
    require(history == favorites == ids and progress == {(m, e) for m in ids for e in ("main", "cut")},
            "missing titles, cards or edition controls")
    print("Fixture pages=900 rows=90000", flush=True)


def build(output):
    from android_compile_support import SUFFIX, resolve_jdk_bin

    def offline(event, _):
        if event in {"urllib.Request", "socket.connect", "sqlite3.connect"}:
            raise RuntimeError("offline fixture generation only")

    sys.addaudithook(offline)
    jdk = resolve_jdk_bin()
    sdk = Path(os.environ["MARCOMOVIE_BUILD_TOOLS"])
    android = Path(os.environ["MARCOMOVIE_ANDROID_JAR"])
    require(output.suffix == ".apk" and android.is_file(), "supply an .apk path and cached SDK")
    root = MOBILE / "build"
    root.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root, prefix="ct138-local-") as tmp:
        work = Path(tmp)

        def run(*cmd, read=False):
            result = subprocess.run(cmd, check=True, cwd=work, timeout=180,
                                    stdout=subprocess.PIPE if read else None)
            if read:
                return result.stdout.decode("utf8", "replace")

        classes = work / "classes"
        classes.mkdir()
        sources = extract(work / "ViewingLibrary.java")
        run(jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8", "-target", "8",
            "-Xlint:-options", "-cp", android, "-d", classes, *sources)
        with zipfile.ZipFile(work / "probe.jar", "w") as jar:
            for file in sorted(classes.rglob("*.class")):
                jar.write(file, file.relative_to(classes).as_posix())
        run(jdk / ("java" + SUFFIX), "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
            "--min-api", "23", "--lib", android, "--output", work, "probe.jar")
        assets = work / "assets"
        assets.mkdir()
        snapshot(assets)
        manifest = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="{PACKAGE}" android:versionCode="1">
            <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/>
            <application android:testOnly="true" android:allowBackup="false" android:largeHeap="true"/>
            <instrumentation android:name="{ENTRY}" android:targetPackage="{PACKAGE}"/>
        </manifest>"""
        (work / "AndroidManifest.xml").write_text(manifest, encoding="utf8")
        aapt, align = sdk / ("aapt2" + SUFFIX), sdk / ("zipalign" + SUFFIX)
        run(aapt, "link", "--manifest", "AndroidManifest.xml", "-I", android, "-A", "assets", "-o", "raw.apk")
        with zipfile.ZipFile(work / "raw.apk", "a") as apk:
            apk.write(work / "classes.dex", "classes.dex")
        run(align, "4", "raw.apk", "unsigned.apk")
        run(align, "-c", "4", "unsigned.apk")
        tree = run(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", "unsigned.apk", read=True)
        require("uses-permission" not in tree and tree.count("E: instrumentation") == 1
                and "targetPackage" in tree and ENTRY in tree and tree.count(PACKAGE) >= 2
                and not re.search(r"E: (activity|service|provider|receiver)", tree), "manifest")
        with zipfile.ZipFile(work / "unsigned.apk") as apk:
            require(set(apk.namelist()) == {"AndroidManifest.xml", "resources.arsc", "classes.dex",
                                           "assets/snapshot.ndjson"}, "unexpected package entries")
            require(apk.read("assets/snapshot.ndjson") == (assets / "snapshot.ndjson").read_bytes(), "asset")
            dex = apk.read("classes.dex")
            for marker in (b"Landroid/database/sqlite/SQLiteDatabase;", b"Landroid/content/SharedPreferences;",
                           b"Lcom/cloud/movie/ViewingLibrary;", b"Lcom/cloud/movie/Sync138;"):
                require(marker in dex, str(marker))
            require(b"Ljava/sql/" not in dex and b"jdbc:" not in dex, "unexpected host access")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(work / "unsigned.apk", output)
        print(f"UNSIGNED {output} self={PACKAGE} permissions=0 sha256={hashlib.sha256(output.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True, help="aligned unsigned instrumentation APK")
    build(parser.parse_args().apk)
