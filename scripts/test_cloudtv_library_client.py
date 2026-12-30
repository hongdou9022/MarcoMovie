"""Run both Android library writers and projections against disposable JDBC databases.

Only the test driver comes from Maven Central (pinned digest, optional local jar).
All viewing data and all server replies are synthetic. No Android device required.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import tempfile
import urllib.request

from test_cloudtv_library_storage import ROOT, records

BIN = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"
FIXTURES = ROOT / "scripts/fixtures/ct55"
SHA256 = "a3f53a2aa15ae9425a9e793bbe9c8e5288febeb4b65ef5c1a4e80d4c2045cf08"
MAVEN = "https://repo.maven.apache.org/maven2/org/xerial/sqlite-jdbc/3.50.3.0/sqlite-jdbc-3.50.3.0.jar"


def driver(work, local):
    jar = local.resolve() if local else work / "sqlite-jdbc.jar"
    if not local:
        with urllib.request.urlopen(MAVEN, timeout=60) as response:
            jar.write_bytes(response.read())
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SHA256:
        raise ValueError("Unexpected SQLite driver")
    return jar


def compile_client(work, edition, baseline, jar):
    tv = edition == "tv"
    package = "com.cloud.movie" + (".tv" if tv else "")
    android = ROOT / f"android-{edition}"
    src = android / "src/main/java" / package.replace(".", "/")
    lib = src / "ViewingLibrary.java"

    def source(path):
        if not baseline:
            return path.read_text("utf8")
        ref = baseline + ":" + path.relative_to(ROOT).as_posix()
        return subprocess.check_output(["git", "show", ref], cwd=ROOT).decode("utf8")

    code = source(lib)

    def section(start, end):
        left = code.index("    " + start)
        return code[left:code.index(end, left)]

    def short_method(start):
        # Baseline revisions used one-line methods. The formatter expands them.
        header = section(start, "\n")
        if header.rstrip().endswith("}"):
            return header
        return section(start, "\n    }") + "\n    }"

    binding = ("Tv" if tv else "") + "ManagedResumeBindings"
    methods = [
        short_method("private String sampleKey("),
        section("private boolean currentScreen(", "\n    }") + "\n    }",
        section("private boolean enabled(", "    private static JSONObject sampleRow("),
        section("private static JSONObject sampleRow(", "    private boolean needsResumeRead("),
        section("private boolean needsResumeRead(", "\n    }") + "\n    }",
        section("static List<WatchHistory.Entry> continuing(", "\n    }") + "\n    }",
        section("private void shapeV2(", "    private void negotiate("),
        section("private void noteOwnCheckpoint(", "\n    }") + "\n    }",
        section("static void foreground(", "    static boolean pinned("),
        section("private void submitCurrentSample(", "    private void syncNow("),
        section("private void syncNow(", "\n    }") + "\n    }",
        section("private void runAndNotify(", "    static String accountStatus("),
        section("private static final class Rejected ", "    private JSONObject request("),
        section("private void open()", "    // Resolve a cloud episode"),
        section("private String editionOption(", "    static void chooseOtherEdition("),
        section("private void recordEdition(", "    private JSONObject find("),
        section("private static String conflictReason(", "    private void showProgressChoices(" if tv
                else "    private static String otherChoiceLabel("),
        section("private static String[] localTarget(", "    private static boolean plainActive("),
        section("private JSONObject find(", "    private static volatile "),
        section("private static boolean plainActive(", "    private String knownSeries("),
        section("private JSONObject scoped(", "    // One bounded, account-scoped checkpoint."),
        short_method("private JSONObject envelope("),
        code[code.index("    private long seq;"):code.rindex("\n}")],
    ]
    # The harness owns one activity and serial writer per JVM, and controls the clock.
    body = "\n".join(methods).replace("new ViewingLibrary(a)", "active")
    body = body.replace("System.currentTimeMillis()", "nowMs()")
    body = body.replace("android.database.sqlite.SQLiteStatement", "SQLiteStatement")
    target = work / (edition + ("-point" if baseline else "-batch"))
    target.mkdir()
    fixture = (FIXTURES / "LibraryClient.java").read_text("utf8")
    fixture = fixture.replace("    // SYNC_SCENARIOS", (FIXTURES / "SyncScenarios.java").read_text("utf8"))
    history = (FIXTURES / "HistoryOrder.java").read_text("utf8")
    checkpoint = ("markTvResume(a, entry); return entry.tvCheckpoint;" if tv else
                  "return mobileResumeAnchor(a, site, id, entry.episode, entry.index, position);")
    fixture = fixture.replace("    // HISTORY_SCENARIOS", history.replace("// CHECKPOINT", checkpoint))
    fixture = fixture.replace("BIND", binding).replace("DEVICE", edition).replace("    // CLIENT", body)
    if not baseline and not tv:
        shell = (src / "MobileRootShell.java").read_text("utf8")
        page = (src / "MobileLibraryPage.java").read_text("utf8")
        assert "ViewingLibrary.foreground(" not in page and "shell.bindLibraryList(this)" in page
        assert "MobileHistorySettings.showFromLibrary(a, shell::refreshVisibleLibrary)" in page
        assert "libraryEntered(prevTab, targetTab)" in shell  # committed swipe
        assert shell.count("libraryEntered(prevTab, index)") == 2  # classic and cached slots
        assert "libraryEntered(-1, activeTab)" in shell  # retained shell
        handlers = shell[shell.index("    void selectLibrarySubTab("):shell.index("    private boolean isPrimarySlotDirty(")]
        shelf = (FIXTURES / "MobileShelf.java").read_text("utf8").replace("        // HANDLERS", handlers)
        fixture = fixture.replace("    // MOBILE_SHELF", shelf)
        fixture = fixture.replace("        // MOBILE_ENTRY",
                                  '        if(args[0].equals("shelf")){active.new Shelf().test();return;}')
    header = f"package {package};\n"
    (target / "ViewingLibrary.java").write_text(header + fixture, "utf8")
    activity = (src / "MainActivity.java").read_text("utf8")
    rows = activity[activity.index("    Runnable libraryRows("):activity.index("    void releasePlayer()")]
    favorites = (src / "FavoritesScreen.java").read_text("utf8")
    show = favorites[favorites.index("    void show()"):favorites.index("    private void renderRows()")]
    host = (FIXTURES / "Host.java").read_text("utf8").replace("    // ROWS", rows)
    (target / "Host.java").write_text(header + host.replace("        // FAVORITES", show), "utf8")
    names = (["TvSourceEdition", "TvOpeningBatch", "TvHistoryRowTarget", "TvActualTransition"] if tv else
             ["MobileEpisodeScope", "MobileEpisodeBatch", "MobileHistorySelection"])
    # Compile only collaborators used at this revision, including pre-extraction references.
    components = ("TvViewingEvent", "TvViewingReceipt", "TvHistoryProjection") if tv else (
        "MobileViewingEvent", "MobileViewingReceipt", "MobileHistoryProjection")
    names.extend(name for name in components if name in code)
    deps = []
    for name in ("LibraryWire", "WatchResumeGate", binding, *names):
        java = target / (name + ".java")
        java.write_text(source(src / java.name), "utf8")
        deps.append(java)
    cp = os.pathsep.join(map(str, (target, jar, android / "tests/lib/json-20240303.jar")))
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", cp, "-d", target,
                    target / "Host.java", target / "ViewingLibrary.java", *deps], cwd=work, check=True)

    point = baseline and "class ProjectionBatch " not in code
    version = "baseline" if point else "reference" if baseline else "current"

    def run(task, arg=""):
        # Only the pre-CT55 client skipped a recent foreground and queried per card.
        if task == "baseline" and not point:
            return
        with tempfile.TemporaryDirectory(dir=target) as folder:
            path = Path(folder) / "library-same-account.db"
            if task in ("bench", "cached"):
                seed(path, code, arg)
                size = path.stat().st_size
            subprocess.run([BIN / "java", "-Xms512m", "-Xmx512m", "-XX:+UseSerialGC",
                            "-Djava.io.tmpdir=" + folder, "-cp", cp, package + ".ViewingLibrary",
                            task, version, str(arg)], check=True, cwd=folder, timeout=120)
            if task == "mixed":
                return (Path(folder) / "mixed.txt").read_bytes()
            if task in ("bench", "cached"):
                print(f"{edition} old DB={size} B, indexed DB={path.stat().st_size} B", flush=True)
                return (Path(folder) / "projection.json").read_bytes()

    return run


def seed(path, code, count):
    statements = re.findall(r'db\.execSQL\(\s*"([^"\n]*)"\s*\)', code)
    db = sqlite3.connect(path)
    try:
        # Start with an old store lacking media_key. Let the client's open() upgrade it.
        for prefix in ("CREATE TABLE IF NOT EXISTS entity", "CREATE INDEX IF NOT EXISTS lookup"):
            db.execute(next(sql for sql in statements if sql.startswith(prefix)))
        for kind, key, media, ref, rev, value in records(count, 1):
            item = json.loads(value)
            n = int(media.split("-")[1])
            if kind == "progress":
                item["positionMs"] += n
                if item["editionId"] == "main":
                    item["positionMs"] += 50000
            if kind == "source" and n % 3:
                item["editionId"] = "cut"
                ref = ref.replace("\nmain", "\ncut")
                if n % 3 == 2 or item["lineId"] == "line-0":
                    item["status"] = "disputed"
            db.execute("INSERT INTO entity VALUES(?,?,?,?,?,?)",
                       (kind, key, media, ref, rev, json.dumps(item, ensure_ascii=False, separators=(",", ":"))))
        db.commit()
    finally:
        db.close()


def release_queue(work, edition, jar):
    """Use the actual application's storage executor and card readers on the projected JSON."""
    compile_client(work, edition, None, jar)("history-local", work / "peer.json")
    sys.path.insert(0, str(ROOT / f"android-{edition}/tests"))
    from android_compile_support import compile_real_android_sources

    tv = edition == "tv"
    package = "com.cloud.movie" + (".tv" if tv else "")
    probe = (FIXTURES / "HistoryQueue.java").read_text("utf8")
    probe = probe.replace("FIELD", "tvCheckpoint" if tv else "resumeAnchor")
    probe = probe.replace("CURRENT", "currentCheckpoint" if tv else "writingAnchor")
    probe = probe.replace("MERGER", ("Tv" if tv else "") + "CrossSourceHistoryMerger")
    start = "PlaybackController.cloneBookmark(card)"
    if not tv:
        start = ('inline ? WatchHistory.buildPlaybackEntry(card.site,card.id,card.title,"","line","","",'
                 'card.episode,"",card.index,card.position,card.duration,card.updated,card) : ' + start)
        probe = probe.replace("// INLINE", "new HistoryQueue().release(rows,true);")
    java = work / "HistoryQueue.java"
    java.write_text(f"package {package};\n" + probe.replace("PLAYING", start), "utf8")
    cp = compile_real_android_sources(work / "classes", work, [java])
    subprocess.run([BIN / "java", "-cp", os.pathsep.join(map(str, cp)), package + ".HistoryQueue",
                    work / "preferences.json"], cwd=work, check=True, timeout=30)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdbc", type=Path)
    parser.add_argument("--compare-ref", help="also compile the previous ViewingLibrary from this Git ref")
    parser.add_argument("--media", nargs="+", type=int, default=[1, 99, 100, 101, 1000, 5000])
    parser.add_argument("--cached", action="store_true", help="also compare refreshes with populated preferences")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--history-queue", choices=("mobile", "tv"), help="CT-88 full Java release and display probe")
    mode.add_argument("--history-only", action="store_true",
                      help="run CT-88 only, optionally reproduce the regression with --compare-ref 60587fa9")
    mode.add_argument("--sync-only", action="store_true", help="only run the CT-67 host scenarios")
    args = parser.parse_args()
    if any(n < 1 or n > 10000 for n in args.media):
        parser.error("media counts must be between 1 and 10000")
    build = ROOT / "android-mobile/build"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct55-", dir=build) as folder:
        work = Path(folder)
        jar = driver(work, args.jdbc)
        if args.history_queue:
            release_queue(work, args.history_queue, jar)
            return
        clients = {e: compile_client(work, e, None, jar) for e in ("mobile", "tv")}
        transfer = work / "peer.json"
        if not args.sync_only:
            def history(sides):
                for a, b in (("mobile", "tv"), ("tv", "mobile")):
                    sides[a]("history-local", transfer)
                    sides[a]("history-restart", transfer)
                    sides[b]("history-read", transfer)
                    sides[a]("history-seed", transfer)
                    sides[b]("history-peer", transfer)
                    sides[b]("history-restart", transfer)
                    sides[a]("history-read", transfer)
                    sides[a]("history-v2", transfer)

            if args.history_only and args.compare_ref:
                history({e: compile_client(work, e, args.compare_ref, jar) for e in clients})
            history(clients)
            for run in clients.values():
                run("history-guards")
            if args.history_only:
                return
        for a, b in (("mobile", "tv"), ("tv", "mobile")):
            clients[a]("conflicted", transfer)
            clients[b]("peer", transfer)
            clients[a]("recheck", transfer)
            for scenario in ("disorder", "receipt", "isolation", "editions", "switch", "collision"):
                clients[a](scenario)
        if args.sync_only:
            return
        clients["mobile"]("shelf")
        for a, b in (("mobile", "tv"), ("tv", "mobile")):
            clients[a]("publish", transfer)
            clients[b]("exchange", transfer)
            clients[a]("receive", transfer)
        for edition, run in clients.items():
            run("pages")
            run("alarm-manual")
            run("alarm-boundary")
            run("visible-history")
            run("visible-favorites")
            old = compile_client(work, edition, args.compare_ref, jar) if args.compare_ref else None
            if old:
                old("baseline", transfer)
            mixed = run("mixed")
            if old:
                reference = old("mixed")
                assert reference == mixed, f"{edition} mixed projection or preference keys changed"
            for size in args.media:
                for task in (("bench", "cached") if args.cached else ("bench",)):
                    reference = old(task, size) if old else None
                    current = run(task, size)
                    if old:
                        assert reference == current, f"{edition} {task} {size} projection changed"
                        print(f"{edition} {task} {size}: identical history and favorites ({len(current)} bytes)")
        print("PASS both clients, synthetic pages, two-way automatic and manual sync, SQLite projection")


if __name__ == "__main__":
    main()
