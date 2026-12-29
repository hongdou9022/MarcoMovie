"""CT-138. Run the mobile writer on disposable SQLite mirrors, with no network or device."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

MOBILE = Path(__file__).resolve().parents[1]
ROOT = MOBILE.parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / "scripts"))
from test_cloudtv_library_client import BIN, compile_client, driver, records


def prepare(work, jar, ref):
    # Reuse CT-55's extraction and Android/JDBC adapters unchanged. Only edit the
    # temporary fixture. Restore production generation checks around the fake reply.
    compile_client(work, "mobile", ref, jar)
    target = work / ("mobile-point" if ref else "mobile-batch")
    path = target / "ViewingLibrary.java"
    src = MOBILE / "src/main/java/com/cloud/movie/ViewingLibrary.java"
    actual = (subprocess.check_output(["git", "show", ref + ":" + src.relative_to(ROOT).as_posix()],
                                      cwd=ROOT).decode("utf8") if ref else src.read_text("utf8"))

    def method(signature):
        start = actual.index(signature)
        return actual[start:actual.index("\n    }", start) + 6]

    fixture = path.read_text("utf8")
    for old, new in [
        ('PROCESS="fixture"', 'PROCESS=UUID.randomUUID().toString()'),
        ('owner="same-account"', 'owner=selected'),
        ('final SharedPreferences raw=new SharedPreferences()', 'final SharedPreferences raw=shared'),
        ('final long generation=1', 'final long generation=epoch'),
        ('void check() throws IOException {if(a.privateMode||login!=generation)throw new IOException();}',
         method('private void check()') + '\n    ' + method('private JSONObject request(')),
        ('JSONObject request(String path,JSONObject body) throws Exception {',
         'JSONObject simulate(String path,JSONObject body) throws Exception {'),
        ('    public static void main(String[] args) throws Exception {',
         (MOBILE / "tests/MobileSyncRecovery.java.in").read_text("utf8") +
         '\n    static void originalMain(String[] args) throws Exception {'),
    ]:
        if fixture.count(old) != 1:
            raise ValueError("CT-55 fixture changed: " + old)
        fixture = fixture.replace(old, new)
    path.write_text(fixture, "utf8")
    host = target / "Host.java"
    adapter = host.read_text("utf8")
    marker = "static final int OPEN_READONLY=1;"
    opening = "SQLiteDatabase store=new SQLiteDatabase(new File(path));"
    if adapter.count(marker) != 1 or adapter.count(opening) != 1:
        raise ValueError("CT-55 database adapter changed")
    host.write_text(adapter.replace(marker, marker+" static int readsOpened;")
                    .replace(opening, "readsOpened++; "+opening), "utf8")
    cp = os.pathsep.join(map(str, (target, jar, MOBILE / "tests/lib/json-20240303.jar")))
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", cp, "-d", target, path, host],
                   cwd=work, check=True)
    return cp


def snapshot(folder):
    with (folder / "snapshot.ndjson").open("w", encoding="utf8") as out:
        changes = []
        for kind, key, media, _, rev, value in records(5000, 1):
            row = json.loads(value)
            if kind == "source" and row["lineId"] == "line-0":
                row["editionId"] = "cut"
            if kind == "progress":
                row["positionMs"] += int(media.split("-")[1])
                if row["editionId"] == "main":
                    row["positionMs"] += 50000
            changes.append(dict(kind=kind, key=key, value=row, revision=rev, deleted=False))
            if len(changes) == 100:
                print(json.dumps(changes, ensure_ascii=False, separators=(",", ":")), file=out)
                changes.clear()
        assert rev == 90000 and not changes


def run(folder, cp, task):
    command = [BIN / "java", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC", "-Xmx512m",
               "-Djava.io.tmpdir=" + str(folder), "-cp", cp, "com.cloud.movie.ViewingLibrary", task]
    if task != "scale":
        subprocess.run(command, cwd=folder, check=True, timeout=40)
        return
    snapshot(folder)
    # Same-instant file sizes (not the sum of independent maxima).
    paths = [folder / ("library-A.db" + suffix) for suffix in ("", "-wal", "-shm")]
    peak = [0] * 4
    with subprocess.Popen(command, cwd=folder) as proc:
        started = time.monotonic()
        while proc.poll() is None:
            if time.monotonic() - started > 180:
                proc.kill()
                raise TimeoutError(task)
            try:
                sizes = [path.stat().st_size for path in paths]
                peak = list(map(max, peak, [*sizes, sum(sizes)]))
            except FileNotFoundError:
                pass
            time.sleep(0.005)
        if proc.returncode:
            raise subprocess.CalledProcessError(proc.returncode, command)
    print("sampled peak B (db, wal, shm, simultaneous total)", peak,
          "closed db B", paths[0].stat().st_size, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdbc", type=Path, default=os.getenv("CT55_JDBC"), required=not os.getenv("CT55_JDBC"))
    parser.add_argument("--ref", help="test mobile code at this local Git revision")
    parser.add_argument("--scale", action="store_true", help="also exercise 5,000 titles")
    args = parser.parse_args()
    os.environ["JAVA_TOOL_OPTIONS"] = os.getenv("JAVA_TOOL_OPTIONS", "") + " -XX:ActiveProcessorCount=2"
    build = MOBILE / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct138-") as tmp:
        work = Path(tmp)
        cp = prepare(work, driver(work, args.jdbc), args.ref)
        groups = [["routing"], ["cut"], ["source"], ["edition"], ["pinned"], ["pinned-sample"], ["sample", "peer"],
                  ["offline", "late", "ack"], ["commit", "recover"], ["sequence"], ["overlap"]]
        for version in ("1", "2"):
            groups += [[case+version] for case in ("rebind", "withdraw", "unsent", "pinmove", "addmove")]
            groups += [[case+version, "read-"+case+version] for case in ("cleared", "rewind")]
        groups.append(["timers"])
        groups += [["recheck"], ["recheck-held"], ["recheck-account"], ["recheck-save", "recheck-cold"]]
        if args.scale:
            groups.append(["scale"])
        failed = []
        for tasks in groups:
            folder = work / tasks[0]
            folder.mkdir()
            for task in tasks:
                try:
                    run(folder, cp, task)
                except subprocess.CalledProcessError:
                    failed.append(task)
                    break
        if failed:
            sys.exit("Failed mobile CT-138 scenarios: " + ", ".join(failed))


if __name__ == "__main__":
    main()
