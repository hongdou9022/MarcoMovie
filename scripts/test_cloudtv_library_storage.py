"""Measure synthetic Android library SQL reads, index upgrade and snapshot replacement.

Uses each client's literal SQL with host SQLite. Only temporary files below that
client's build directory are opened. Timings and allocation are host observations,
not Android device, Java heap or production database measurements.
"""
import argparse
import json
from pathlib import Path
import re
import sqlite3
import statistics
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
BATCH = 100


def projection_reads(db, query, point_query, batched):
    """Replay the SQL/JSON portion only, including each history's exact progress.

    The candidate uses bounded IN queries, without requiring SQLite JSON functions
    or loading progress for episodes that are not in the visible history. It is a
    measurement candidate, not a replacement for either Android implementation.
    """
    rows = [(kind, media, json.loads(value)) for kind, media, value in db.execute(query)]
    refs = ["\n".join((media, value.get("editionId", "main"), value["episodeId"]))
            for kind, media, value in rows if kind == "history"]
    result = {}
    queries, read = 1, len(rows)
    if batched:
        unique = list(dict.fromkeys(refs))
        for start in range(0, len(unique), BATCH):
            group = unique[start:start + BATCH]
            sql = "SELECT ref,value,rev FROM entity WHERE kind='progress' AND ref IN (" + ",".join("?" * len(group)) + ")"
            queries += 1
            for ref, value, revision in db.execute(sql, group):
                # A duplicate ref is ambiguous: don't claim equivalence by silently
                # replacing a different progress row with the last returned row.
                assert ref not in result, "ambiguous canonical progress reference"
                result[ref] = (json.loads(value), revision)
                read += 1
    else:
        for ref in refs:
            queries += 1
            found = db.execute(point_query, ("progress", ref)).fetchone()
            if found is not None:
                result[ref] = (json.loads(found[0]), found[1])
                read += 1
    # Missing progress stays missing; neither path borrows a different edition.
    return refs, {ref: result.get(ref) for ref in refs}, queries, read


def compare_projection_reads(db, query, point_query, count):
    measured = {}
    reference = None
    paths = (("point_lookup", False), ("bounded_batch_candidate", True))
    timings = {name: [] for name, _ in paths}
    for run in range(4):
        # Alternate which path sees the first read in each pair.
        for name, batched in (paths if run % 2 == 0 else reversed(paths)):
            started = time.perf_counter()
            refs, progress, queries, read = projection_reads(db, query, point_query, batched)
            timings[name].append((time.perf_counter() - started) * 1000)
            assert len(refs) == count and len(progress) == count
            assert queries == 1 + ((count + BATCH - 1) // BATCH if batched else count)
            assert read == count * 7
            assert all("\ncut\ns02-e6" in ref and value[0]["positionMs"] == 7000
                       for ref, value in progress.items())
            if reference is None:
                reference = progress
            assert progress == reference, "batch changed exact edition/episode progress"
            measured[name] = {"queries": queries, "rows_read": read,
                              "median_ms": round(statistics.median(timings[name]), 2)}
    # Exercise absent exact progress while another edition's same episode exists.
    db.execute("SAVEPOINT missing_progress")
    try:
        db.execute("DELETE FROM entity WHERE kind='progress' AND ref=?", ("work-00000\ncut\ns02-e6",))
        point = projection_reads(db, query, point_query, False)[1]
        batch = projection_reads(db, query, point_query, True)[1]
        assert point == batch and point["work-00000\ncut\ns02-e6"] is None
    finally:
        db.execute("ROLLBACK TO missing_progress")
        db.execute("RELEASE missing_progress")
    measured.update({"equivalent": True, "missing_exact_progress_stays_missing": True,
                     "batch_size": BATCH})
    return measured


def records(count, revision):
    rev = 0
    for i in range(count):
        media = f"work-{i:05d}"
        title = {"mediaId": media, "title": f"受控剧集 {i}", "year": 2026,
                 "season": i % 5 + 1, "mediaType": "series", "externalIds": {},
                 "profile": {"editions": [{"id": "main"}, {"id": "cut"}]}}
        rows = [("media", media, media, title)]
        for line in range(3):
            key = f"source-{line}-{i:05d}"
            rows.append(("source", key, f"line-{line}\nvod-{i}\nmain",
                         {"mediaId": media, "sourceId": key, "lineId": f"line-{line}",
                          "vodId": f"vod-{i}", "editionId": "main", "status": "active"}))
        rows += [("favorite", media, media, {"mediaId": media, "addedAt": i, "pinnedRank": 0}),
                 ("history", media, media, {"mediaId": media, "episodeId": "s02-e6",
                    "editionId": "cut", "lineId": "line-0", "watchedAt": i + revision})]
        for edition in ("main", "cut"):
            for episode in range(1, 7):
                ref = f"{media}\n{edition}\ns02-e{episode}"
                rows.append(("progress", ref, ref, {"mediaId": media, "editionId": edition,
                             "episodeId": f"s02-e{episode}", "positionMs": 1000 * (episode + revision),
                             "durationMs": 1800000}))
        for kind, key, ref, value in rows:
            rev += 1
            yield kind, key, media, ref, rev, json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def measure(edition, count):
    src = ROOT / f"android-{edition}/src/main/java/com/cloud/movie"
    if edition == "tv":
        src /= "tv"
    code = (src / "ViewingLibrary.java").read_text("utf8")
    statements = re.findall(r'db\.execSQL\(\s*"([^"\n]*)"\s*\)', code)
    table = next(s for s in statements if s.startswith("CREATE TABLE IF NOT EXISTS entity"))
    lookup = next(s for s in statements if s.startswith("CREATE INDEX IF NOT EXISTS lookup"))
    media_key = next(s for s in statements if s.startswith("CREATE INDEX IF NOT EXISTS media_key"))
    staging = next(s for s in statements if s.startswith("CREATE TEMP TABLE pages"))
    replace = next(s for s in statements if s.startswith("INSERT OR REPLACE INTO entity SELECT"))
    find = code.split("private JSONObject find(String kind, String ref)", 1)[1]
    point_query = re.search(r'db\.rawQuery\(\s*"([^"]+)"', find)[1]
    query = re.search(r'db\.rawQuery\(\s*"(SELECT kind,media,value FROM entity[^"\n]+)"', code)[1]
    base = ROOT / f"android-{edition}/build"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct48-storage-", dir=base) as folder:
        path = Path(folder) / "synthetic.db"
        db = sqlite3.connect(path)
        try:
            # This host-only pragma keeps SQLite's FILE-backed TEMP objects in the
            # same disposable client build folder as the main synthetic database.
            quoted_folder = str(folder).replace("'", "''")
            db.execute("PRAGMA temp_store_directory='" + quoted_folder + "'")
            assert db.execute("PRAGMA temp_store_directory").fetchone()[0] == str(folder)
            db.execute("PRAGMA journal_mode=DELETE")
            db.execute("PRAGMA temp_store=FILE")
            db.execute(table)
            db.execute(lookup)
            db.executemany("INSERT INTO entity VALUES(?,?,?,?,?,?)", records(count, 0))
            db.commit()
            before_index = path.stat().st_size

            def allocation():
                # Temp files may be unlinked by SQLite. PRAGMA counts their allocated
                # pages even when the VFS does not expose a directory entry.
                page_size = db.execute("PRAGMA page_size").fetchone()[0]
                main = max(path.stat().st_size, db.execute("PRAGMA page_count").fetchone()[0] * page_size)
                temp = db.execute("PRAGMA temp.page_count").fetchone()[0] * db.execute("PRAGMA temp.page_size").fetchone()[0]
                # TEMP is counted from its allocated pages above, even if its file
                # is visible on this host. Only count the main database's journals.
                journal = sum(p.stat().st_size for p in Path(folder).iterdir()
                              if p.name.startswith(path.name + "-"))
                return {"main": main, "temp_allocated": temp, "journal": journal,
                        "total_allocated": main + temp + journal}

            db.execute("BEGIN IMMEDIATE")
            db.execute(media_key)
            index_peak = allocation()
            db.commit()
            steady = path.stat().st_size
            db.execute(staging)
            db.executemany("INSERT INTO pages VALUES(?,?,?,?,?,?)", records(count, 1))
            db.commit()
            stage_peak = allocation()
            old_position = db.execute("SELECT value FROM entity WHERE kind='progress' LIMIT 1").fetchone()[0]
            started = time.perf_counter()
            db.execute("BEGIN IMMEDIATE")
            db.execute("DELETE FROM entity")
            db.execute(replace)
            replacement_peak = allocation()
            db.rollback()
            rollback_ms = (time.perf_counter() - started) * 1000
            assert db.execute("SELECT value FROM entity WHERE kind='progress' LIMIT 1").fetchone()[0] == old_position
            started = time.perf_counter()
            db.execute("BEGIN IMMEDIATE")
            db.execute("DELETE FROM entity")
            db.execute(replace)
            db.commit()
            replace_ms = (time.perf_counter() - started) * 1000
            assert db.execute("SELECT count(*) FROM entity").fetchone()[0] == count * 18
            parsed, timings = 0, []
            for _ in range(3):
                started = time.perf_counter()
                parsed = sum(bool(json.loads(row[2])) for row in db.execute(query))
                timings.append((time.perf_counter() - started) * 1000)
            assert parsed == count * 6
            exact = db.execute("SELECT value FROM entity WHERE kind='progress' AND ref=?",
                               ("work-00000\ncut\ns02-e6",)).fetchone()
            assert json.loads(exact[0])["positionMs"] == 7000
            plan = [r[3] for r in db.execute("EXPLAIN QUERY PLAN SELECT value FROM entity WHERE kind='progress' AND ref=?",
                                            ("work-00000\ncut\ns02-e6",))]
            assert any("lookup" in step for step in plan)
            projection = compare_projection_reads(db, query, point_query, count)

            # One existing canonical progress changes through the literal staging
            # and replacement SQL. Timings exclude request/JSON generation/staging.
            # SQLite may retain pages from a dropped TEMP table for this connection.
            # An ordinary later synchronization opens a new connection, so isolate
            # its delta rather than attribute the prior full snapshot's temp pages.
            db.execute("DROP TABLE temp.pages")
            retained_temp = allocation()["temp_allocated"]
            db.close()
            db = sqlite3.connect(path)
            db.execute("PRAGMA journal_mode=DELETE")
            db.execute("PRAGMA temp_store=FILE")
            db.execute(staging)
            ref = "work-00000\ncut\ns02-e6"
            original = db.execute("SELECT * FROM entity WHERE kind='progress' AND ref=?", (ref,)).fetchone()
            delta = list(original)
            value = json.loads(delta[5])
            value["positionMs"] = 8000
            delta[4], delta[5] = count * 18 + 1, json.dumps(value, ensure_ascii=False, separators=(",", ":"))
            db.execute("INSERT INTO pages VALUES(?,?,?,?,?,?)", delta)
            db.commit()
            delta_staging = allocation()
            started = time.perf_counter()
            db.execute("BEGIN IMMEDIATE")
            before = db.total_changes
            db.execute(replace)
            delta_rollback_peak = allocation()
            assert db.total_changes - before == 1
            db.rollback()
            delta_rollback_ms = (time.perf_counter() - started) * 1000
            assert db.execute("SELECT * FROM entity WHERE kind='progress' AND ref=?", (ref,)).fetchone() == original
            started = time.perf_counter()
            db.execute("BEGIN IMMEDIATE")
            before = db.total_changes
            db.execute(replace)
            delta_commit_peak = allocation()
            assert db.total_changes - before == 1
            db.commit()
            delta_commit_ms = (time.perf_counter() - started) * 1000
            changed = db.execute("SELECT value,rev FROM entity WHERE kind='progress' AND ref=?", (ref,)).fetchone()
            assert json.loads(changed[0])["positionMs"] == 8000 and changed[1] == count * 18 + 1
            assert db.execute("SELECT count(*) FROM entity").fetchone()[0] == count * 18
            return {"edition": edition, "media": count, "rows": count * 18,
                    "projection_read_rows": parsed, "read_parse_median_ms": round(statistics.median(timings), 2),
                    "before_media_index_bytes": before_index, "steady_bytes": steady,
                    "index_upgrade_peak": index_peak, "snapshot_staging": stage_peak,
                    "snapshot_replace_peak": replacement_peak,
                    "rollback_and_replace_ms": round(rollback_ms + replace_ms, 2),
                    "snapshot_rollback_ms": round(rollback_ms, 2),
                    "snapshot_replace_ms": round(replace_ms, 2),
                    "history_progress_projection": projection,
                    "single_progress_delta": {"entity_rows_written": 1, "staging": delta_staging,
                        "isolated_new_connection": True,
                        "prior_snapshot_connection_retained_temp_bytes": retained_temp,
                        "rollback_transaction_sample": delta_rollback_peak,
                        "commit_transaction_sample": delta_commit_peak,
                        "rollback_ms": round(delta_rollback_ms, 2),
                        "commit_ms": round(delta_commit_ms, 2),
                        "rollback_preserved_old_progress": True,
                        "commit_preserved_other_rows": True},
                    "final_bytes": path.stat().st_size, "rollback_preserved_old_snapshot": True,
                    "edition_progress_lookup": plan}
        finally:
            db.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--media", nargs="+", type=int, default=[1000, 5000])
    args = parser.parse_args()
    if any(n < 1 or n > 10000 for n in args.media):
        parser.error("--media must be between 1 and 10000")
    print(json.dumps({"sqlite": sqlite3.sqlite_version, "journal": "DELETE", "temp_store": "FILE"}))
    for edition in ("mobile", "tv"):
        for size in args.media:
            print(json.dumps(measure(edition, size), ensure_ascii=False), flush=True)
