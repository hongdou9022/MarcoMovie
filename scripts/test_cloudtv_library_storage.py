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
    statements = re.findall(r'db.execSQL\("([^"\n]*)"\)', code)
    table = next(s for s in statements if s.startswith("CREATE TABLE IF NOT EXISTS entity"))
    lookup = next(s for s in statements if s.startswith("CREATE INDEX IF NOT EXISTS lookup"))
    media_key = next(s for s in statements if s.startswith("CREATE INDEX IF NOT EXISTS media_key"))
    staging = next(s for s in statements if s.startswith("CREATE TEMP TABLE pages"))
    replace = next(s for s in statements if s.startswith("INSERT OR REPLACE INTO entity SELECT"))
    query = re.search(r'db.rawQuery\("(SELECT kind,media,value FROM entity[^"\n]+)"', code)[1]
    base = ROOT / f"android-{edition}/build"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct43-storage-", dir=base) as folder:
        path = Path(folder) / "synthetic.db"
        db = sqlite3.connect(path)
        try:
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
                journal = sum(p.stat().st_size for p in Path(folder).iterdir() if p.name != path.name)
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
            assert db.execute("SELECT value FROM entity WHERE kind='progress' LIMIT 1").fetchone()[0] == old_position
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
            return {"edition": edition, "media": count, "rows": count * 18,
                    "projection_read_rows": parsed, "read_parse_median_ms": round(statistics.median(timings), 2),
                    "before_media_index_bytes": before_index, "steady_bytes": steady,
                    "index_upgrade_peak": index_peak, "snapshot_staging": stage_peak,
                    "snapshot_replace_peak": replacement_peak,
                    "rollback_and_replace_ms": round(replace_ms, 2),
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
