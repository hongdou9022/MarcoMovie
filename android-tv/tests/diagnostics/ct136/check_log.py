"""Check a complete CT-136 TV 'am instrument -w -r' transcript and optionally export its measured rows."""
import argparse
import csv
from functools import lru_cache
import json
import math
from pathlib import Path
import re
import sys

FIXTURE = Path(__file__).resolve().parents[2] / "fixtures/ct136-tv.json"
SAMPLES = ("issue1", "issue2", "upper", "lower", "issue1px",
           "drama0", "drama10", "drama20", "drama30", "drama0px")
SHORT = ("upper", "lower", "drama0", "drama30")
READY = dict(canvas="1920x1080", software="true", synthetic="true", source="legacy",
             accelerated="true", hidden="true")
WINDOW = ("valid slots ink missing noSlot noInk tailMissing firstSlotMs firstInkMs "
          "early late maxWaitMs").split()
COST = ("frames minRowCap peak admissions lateLimitMs prepUs firstDrawUs firstInkUs firstInkDrawUs "
        "totalDrawUs elapsedUs").split()
WIDTH = ("textPx", "meanErrPx", "maxErrPx")


def require(condition, message):
    if not condition:
        raise ValueError(message)


class Transcript:
    """Consume exactly one successful -r status/result pair for each expected probe record."""

    def __init__(self, text):
        self.lines = iter((i, line.strip()) for i, line in enumerate(text.splitlines(), 1) if line.strip())
        self.number = 0

    def line(self):
        self.number, data = next(self.lines, (self.number + 1, ""))
        return data

    def record(self, name, fixed, fields=()):
        final = name == "COMPLETE"
        tag = "RESULT" if final else "STATUS"
        prefix = f"INSTRUMENTATION_{tag}: stream=CT136 {name} "
        line = self.line()
        require(line.startswith(prefix), f"expected CT136 {name}, got {line[:100] or 'EOF'}")
        values = {}
        for part in line[len(prefix):].split():
            key, sep, value = part.partition("=")
            require(sep and value and key not in values, f"{name} invalid or duplicate field {key}")
            values[key] = value
        mismatch = set(values) ^ (set(fixed) | set(fields))
        require(not mismatch, f"{name} missing or extra fields {sorted(mismatch)}")
        for key, expected in fixed.items():
            require(values[key] == expected, f"{name} expected {key}={expected}, got {values[key]}")
        code = "INSTRUMENTATION_CODE: -1" if final else "INSTRUMENTATION_STATUS_CODE: 1"
        record_line = self.number
        require(self.line() == code, f"expected {code}")
        self.number = record_line
        return values


def integer(record, field):
    value = record[field]
    require(re.fullmatch("[0-9]+", value), f"invalid {field}={value}")
    return int(value)


@lru_cache(maxsize=4)
def grid(hz, speed):
    # Match Ct136Data.mediaMs (Java rounds twice, half up). Only check possible
    # media positions. Never generate a visibility count or a measured time.
    rate = 2 if speed == "1.0" else 3
    wall = ((2000 * frame + hz) // (2 * hz) for frame in range(120 * hz // rate))
    ticks = frozenset((ms * rate + 1) // 2 for ms in wall)
    return ticks, 600 + math.ceil(math.ceil(1000 / hz) * rate / 2)


def check_window(record, offset, stamps, ticks, limit):
    w = {name: integer(record, name) for name in WINDOW}
    valid, slots, ink = w["valid"], w["slots"], w["ink"]
    require(valid == len(stamps) and 0 < ink <= slots <= valid, "invalid valid/slots/ink")
    require(w["missing"] == valid - ink and w["noSlot"] == valid - slots and w["noInk"] == slots - ink,
            "missing/noSlot/noInk disagree with observed counts")
    require(w["early"] == 0, "early admission")
    # A first-half row may reach the screen during the second half. The observation
    # stops at 60 s, not at the 30 s attribution boundary.
    first_slot = offset + w["firstSlotMs"]
    first_ink = offset + w["firstInkMs"]
    require(min(stamps) <= first_slot <= first_ink and first_slot in ticks and first_ink in ticks,
            "firstSlotMs/firstInkMs outside source window timing or media grid")
    tail = sum(stamp >= 60000 - limit for stamp in stamps)
    end = max(ticks)
    unobservable = sum(stamp > end for stamp in stamps)
    require(unobservable <= w["noSlot"] and unobservable <= w["tailMissing"] <= min(tail, w["missing"])
            and w["missing"] - w["tailMissing"] <= valid - tail, "impossible tailMissing or end of replay")
    wait = w["maxWaitMs"]
    require(w["late"] <= min(ink, valid - tail) and (w["late"] > 0) == (wait > limit),
            "late/maxWaitMs inconsistent")
    require(any(first_ink - wait <= stamp <= first_ink for stamp in stamps)
            and any(stamp + wait >= first_ink and stamp + wait in ticks for stamp in stamps),
            "maxWaitMs impossible for timestamps and observed firstInkMs")
    return slots


def check_cost(record, slots, frames, limit):
    widths = []
    for name in WIDTH:
        value = record[name]
        require(re.fullmatch(r"[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?", value)
                and math.isfinite(float(value)), f"invalid {name}")
        widths.append(float(value))
    text, mean, maximum = widths
    # The probe accumulates the mean in a float before printing it.
    require(text > 0 and mean <= maximum * 1.0001, "inconsistent text/width measurements")
    c = {name: integer(record, name) for name in COST}
    require(c["frames"] == frames and c["lateLimitMs"] == limit, "wrong frames or lateLimitMs")
    require(c["admissions"] == slots and 0 < c["peak"] <= min(slots, 64) and 1 <= c["minRowCap"] <= 12,
            "admissions, peak or row cap inconsistent")
    first = max(c["firstDrawUs"], c["firstInkDrawUs"])
    require(0 < first <= c["totalDrawUs"] and c["prepUs"] + c["totalDrawUs"] <= c["elapsedUs"]
            and c["prepUs"] + first <= c["firstInkUs"] <= c["elapsedUs"], "inconsistent device timings")


def validate(text, short=False):
    fixtures = json.loads(FIXTURE.read_text(encoding="utf-8"))
    require(len(fixtures) == len(SAMPLES), "unexpected fixture count")
    hz, profiles = (10, ("default",)) if short else (60, ("default", "classic"))
    log = Transcript(text)
    rows = []
    group = "setup"
    try:
        ready = log.record("READY", READY, ["assetUs"])
        integer(ready, "assetUs")
        for name, sample in zip(SAMPLES, fixtures):
            if short and name not in SHORT:
                continue
            minute = sample["minuteMs"]
            source = "historicalPx" if len(sample["rows"][0]) == 3 else "estimatedEm"
            for profile in profiles:
                for speed in ("1.0", "1.5"):
                    key = dict(sample=name, profile=profile, speed=speed, hz=str(hz))
                    group = f"{name}/{profile}/{speed}x"
                    log.record("BEGIN", key)
                    ticks, limit = grid(hz, speed)
                    pair = []
                    slots = 0
                    for offset in (0, 30000):
                        start = minute + offset
                        window = log.record("WINDOW", dict(key, startMs=str(start)), WINDOW)
                        stamps = [row[0] for row in sample["rows"] if offset <= row[0] < offset + 30000]
                        slots += check_window(window, offset, stamps, ticks, limit)
                        pair.append(window)
                    cost = log.record("COST", dict(key, widthInput=source), [*WIDTH, *COST])
                    check_cost(cost, slots, len(ticks), limit)
                    hidden = log.record("HIDDEN", dict(key, ink="0", restoredAtMs=str(minute + 19000)))
                    for window in pair:
                        rows.append({**key, **window, **cost, **ready, "hiddenInk": hidden["ink"],
                                     "restoredAtMs": hidden["restoredAtMs"]})
        group = "finish"
        log.record("COMPLETE", {"runs": "8" if short else "40"})
        require(not log.line(), "extra output after final instrumentation code")
    except ValueError as error:
        raise ValueError(f"line {log.number} ({group}): {error}") from error
    return rows


def check(path, short=False, output=None):
    data = path.read_bytes()
    encoding = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
    rows = validate(data.decode(encoding), short)
    if output:
        require(output.suffix.lower() == ".csv", "expected a new .csv output")
        with output.open("x", encoding="utf-8-sig", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=rows[0].keys())
            writer.writeheader()
            writer.writerows(rows)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="complete raw stdout, UTF-8 or BOM-marked UTF-16")
    parser.add_argument("--short", action="store_true", help="expect upper,lower,drama0,drama30 at 10 Hz, default profile")
    parser.add_argument("--csv", type=Path, help="write a new CSV only after successful validation")
    args = parser.parse_args()
    try:
        rows = check(args.log, args.short, args.csv)
    except (OSError, ValueError) as error:
        print(f"FAIL CT136 {args.log}: {error}", file=sys.stderr)
        return 1
    totals = " ".join(f"{key}={sum(int(r[key]) for r in rows)}"
                      for key in ("valid", "slots", "ink", "missing", "early", "late"))
    print(f"PASS CT136 {'short' if args.short else 'full'} runs={len(rows)//2} windows={len(rows)} {totals}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
