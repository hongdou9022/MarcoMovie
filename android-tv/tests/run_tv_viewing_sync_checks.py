"""CT-138 TV-only replay with synthetic accounts and disposable SQLite mirrors."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

TESTS = Path(__file__).resolve().parent
TV = TESTS.parent
ROOT = TV.parent
sys.path.insert(0, str(ROOT / "scripts"))
import test_cloudtv_library_client as client


def compile_tv(work, jar, ref):
    # Keep CT55's extraction, schema, clock and actual production collaborators.
    # Extend only the temporary fixture, including its three omitted TV methods.
    def source(name):
        src = TV / "src/main/java/com/cloud/movie/tv" / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", ref + ":" + src.relative_to(ROOT).as_posix()],
                                           cwd=ROOT).decode("utf8")
        return src.read_text("utf8")

    code = source("ViewingLibrary")

    def method(start, stop):
        begin = code.index("    private " + start)
        return code[begin:code.index(stop, begin)]

    original = client.FIXTURES
    fixtures = work / "fixtures"
    fixtures.mkdir()
    for path in original.glob("*.java"):
        (fixtures / path.name).write_bytes(path.read_bytes())
    fixture = fixtures / "LibraryClient.java"
    body = fixture.read_text("utf8")
    for marker, replacement in (
        ('owner="same-account"', 'owner=testOwner'),
        ('raw=new SharedPreferences();', 'raw=shared==null?new SharedPreferences():shared;'),
        ('PROCESS="fixture"', 'PROCESS=UUID.randomUUID().toString()'),
        ('    void check() throws IOException {if(a.privateMode||login!=generation)throw new IOException();}',
         method("void check()", "    static boolean identityReady(")),
        ('    JSONObject favoriteBinding(String s,String v,String ed){throw new AssertionError();}',
         method("JSONObject favoriteBinding(", "    private JSONObject scoped(")),
        ('    JSONObject request(String path,JSONObject body) throws Exception {',
         method("JSONObject request(", "    private void open()") +
         '    JSONObject synthetic(String path,JSONObject body) throws Exception {'),
        ('    // MOBILE_SHELF', (TESTS / "TvViewingSyncProbe.java.in").read_text("utf8")),
        ('        active=new ViewingLibrary();\n        boolean baseline=',
         '        if(args[0].equals("ct138")){probe(args[1]);return;}\n'
         '        active=new ViewingLibrary();\n        boolean baseline='),
    ):
        assert body.count(marker) == 1, marker
        body = body.replace(marker, replacement)
    fixture.write_text(body, "utf8")
    host = fixtures / "Host.java"
    shim = host.read_text("utf8")
    # CT55 normally supplies an empty poster stub. Measure only the extra hashes
    # and URL checks inside the TV poster lookup, including on the reference tree.
    poster = source("LibraryPoster")
    poster = poster[poster.index("    private static String cacheKey("):poster.index("    interface PosterReady")]
    cms = source("Cms")
    start = cms.index("    public static boolean isHttp(")
    http = cms[start:cms.index("\n    }", start) + 6]
    poster = poster.replace("LibraryWire.label(", "hash(").replace("Cms.isHttp(", "checked(")
    stub = 'static class LibraryPoster {static String cached(Object... args){return "";}}'
    assert shim.count(stub) == 1
    instrumented = """
    static class LibraryPoster {
        static int hashes, checks;
        static String hash(String key){hashes++;return LibraryWire.label(key);}
        static boolean checked(String url){checks++;return isHttp(url);}
    """ + http + "\n" + poster + "}"
    shim = "import java.net.URL;\n" + shim.replace(stub, instrumented)
    opening = "SQLiteDatabase store=new SQLiteDatabase(new File(path));"
    assert shim.count(opening) == 1
    shim = shim.replace(opening, opening + " ViewingLibrary.readOpens++;")
    boundary = "connection.setAutoCommit(true);"
    assert shim.count(boundary) == 1
    # SQLITE_FULL can roll back implicitly. CT55's subsequent JDBC rollback then
    # reports "no transaction", so capture the original error at execSQL.
    assert shim.count("s.execute(sql);") == 1
    shim = shim.replace("s.execute(sql);", "try{s.execute(sql);}catch(SQLException e){"
                        "ViewingLibrary.sqlCode=e.getErrorCode();throw e;}")
    host.write_text(shim.replace(boundary, "ViewingLibrary.sampleSize(); " + boundary +
                                 " ViewingLibrary.sampleSize();"), "utf8")
    client.FIXTURES = fixtures
    try:
        return client.compile_client(work, "tv", ref, jar)
    finally:
        client.FIXTURES = original


def snapshot(path):
    # Stream CT55's 18 entities per title through the TV's real 100-row paging path.
    with path.open("w", encoding="utf8", newline="\n") as output:
        changes = []
        for kind, key, media, _, rev, value in client.records(5000, 1):
            item = json.loads(value)
            if kind == "progress":
                item["positionMs"] += int(media.split("-")[1])
                if item["editionId"] == "main":
                    item["positionMs"] += 50000
            if kind == "source" and item["lineId"] != "line-0":
                item["editionId"] = "cut"
                if item["lineId"] == "line-2":
                    item["status"] = "disputed"
            changes.append(dict(kind=kind, key=key, revision=rev, deleted=False, value=item))
            if len(changes) == 100:
                page = dict(changes=changes, schemaVersion=2, revision=90000, nextCursor=90000,
                            hasMore=rev < 90000, nextPage=f"page.{rev}")
                print(json.dumps(page, ensure_ascii=False, separators=(",", ":")), file=output)
                changes.clear()
        assert rev == 90000 and not changes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdbc", type=Path, default=os.getenv("CT55_JDBC"))
    parser.add_argument("--ref", help="read production sources from a local commit")
    groups = ["rebind", "legacy", "withdraw", "edition", "source", "explicit", "pinned",
              "pinned-sample", "preview", "held", "cold", "cleared", "cleared-v1", "account", "full",
              "sequence", "overlap", "recovery", "timers", "recheck", "posters", "existing", "volume"]
    parser.add_argument("--case", action="append", choices=groups)
    args = parser.parse_args()
    if not args.jdbc:
        parser.error("supply a cached sqlite-jdbc 3.50.3.0 via --jdbc or CT55_JDBC")
    build = TV / "build"
    build.mkdir(exist_ok=True)
    cases = args.case or groups
    with tempfile.TemporaryDirectory(prefix="ct138-", dir=build) as tmp:
        work = Path(tmp)
        jar = client.driver(work, args.jdbc)
        run = compile_tv(work, jar, args.ref)
        target = work / ("tv-point" if args.ref else "tv-batch")
        cp = os.pathsep.join(map(str, (target, jar, TESTS / "lib/json-20240303.jar")))
        for case in cases:
            folder = work / case
            folder.mkdir()
            if case == "existing":
                for test in ("disorder", "receipt", "isolation", "editions", "switch", "collision",
                             "history-guards", "mixed", "pages"):
                    run(test)
                continue
            if case == "volume":
                snapshot(folder / "pages.jsonl")
            steps = {"cold": ["sample", "cold"], "cleared": ["clear", "cleared"],
                     "cleared-v1": ["clear-v1", "cleared"],
                     "account": ["account", "retry", "restart"],
                     "recovery": ["commit", "recover"],
                     "volume": ["delete", "wal"]}
            for step in steps.get(case, [case]):
                cwd = folder
                if case == "volume":
                    cwd = folder / step
                    cwd.mkdir()
                subprocess.run([client.BIN / "java", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC",
                                "-Xmx256m", "-Djava.io.tmpdir=" + str(cwd), "-cp", cp,
                                "com.cloud.movie.tv.ViewingLibrary", "ct138", step],
                               cwd=cwd, check=True, timeout=120)


if __name__ == "__main__":
    main()
