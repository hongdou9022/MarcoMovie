"""Synthetic transcript contract tests only. Never launch adb or emit a device result."""
import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from check_log import FIXTURE, SAMPLES, SHORT, check, validate


def synthetic(short=True, crossing=False):
    """Make in-memory counter examples, independent of Android and the validator's grid."""
    records = []

    def status(body):
        records.append(f"INSTRUMENTATION_STATUS: stream=CT136 {body}\n\nINSTRUMENTATION_STATUS_CODE: 1\n")

    status("READY assetUs=2010 canvas=1920x1080 software=true synthetic=true source=legacy accelerated=true hidden=true")
    hz = 10 if short else 60
    for name, sample in zip(SAMPLES, json.loads(FIXTURE.read_text(encoding="utf-8"))):
        if short and name not in SHORT:
            continue
        minute = sample["minuteMs"]
        width = "historicalPx" if name.endswith("px") else "estimatedEm"
        for profile in (("default",) if short else ("default", "classic")):
            for speed, frames, limit in (("1.0", hz * 60, 700 if short else 617),
                                         ("1.5", hz * 40, 750 if short else 626)):
                key = f"sample={name} profile={profile} speed={speed} hz={hz}"
                status(f"BEGIN {key}")
                admissions = 0
                for i, valid in enumerate(sample["valid"]):
                    start = i * 30000
                    times = [r[0] for r in sample["rows"] if start <= r[0] < start + 30000]
                    tail = sum(t >= 60000 - limit for t in times)
                    at, wait, slots, ink = 600, start + 600 - min(times), 20, 19
                    if crossing and i == 0:
                        at, wait, slots, ink = 30000, 30000 - max(times), 1, 1
                    admissions += slots
                    status(f"WINDOW {key} startMs={minute+start} valid={valid} slots={slots} ink={ink} "
                           f"missing={valid-ink} noSlot={valid-slots} noInk={slots-ink} tailMissing={tail} "
                           f"firstSlotMs={at} firstInkMs={at} early=0 late={int(wait > limit)} maxWaitMs={wait}")
                status(f"COST {key} widthInput={width} textPx=42.0 meanErrPx=0.25 maxErrPx=1.5 frames={frames} "
                       f"minRowCap=8 peak=8 admissions={admissions} lateLimitMs={limit} prepUs=110 firstDrawUs=11 "
                       "firstInkUs=300 firstInkDrawUs=29 totalDrawUs=10100 elapsedUs=20400")
                status(f"HIDDEN {key} ink=0 restoredAtMs={minute+19000}")
    records.append(f"INSTRUMENTATION_RESULT: stream=CT136 COMPLETE runs={8 if short else 40}\n\nINSTRUMENTATION_CODE: -1\n")
    return records


class LogChecks(unittest.TestCase):
    def test_full_and_short(self):
        full = "".join(synthetic(False))
        short = "".join(synthetic())
        self.assertEqual(len(validate(full)), 80)
        self.assertEqual(len(validate(short, short=True)), 16)
        for text, expect_short in ((full, True), (short, False)):
            with self.assertRaises(ValueError):
                validate(text, expect_short)

    def test_first_window_can_be_seen_after_30s(self):
        rows = validate("".join(synthetic(crossing=True)), short=True)
        self.assertEqual(rows[0]["firstInkMs"], "30000")
        self.assertEqual(rows[-2]["startMs"], "1800000")
        self.assertEqual(rows[-1]["startMs"], "1830000")
        self.assertEqual(rows[-1]["restoredAtMs"], "1819000")

    def test_truncated_duplicate_and_reordered(self):
        r = synthetic()
        for broken in (r[1:], r[:-1], r[:3] + r[4:], r[:3] + [r[2]] + r[4:],
                       r[:5] + r[6:], r[:6] + r[1:6] + r[11:], r[:2] + [r[3], r[2]] + r[4:],
                       r + r, r + ["INSTRUMENTATION_FAILED: process crashed"]):
            with self.assertRaises(ValueError):
                validate("".join(broken), short=True)

    def test_bad_metrics_and_status(self):
        original = "".join(synthetic())
        cases = [
            ("synthetic=true", "synthetic=false"), ("hidden=true", "hidden=false"),
            ("sample=upper", "sample=lower"), ("speed=1.0", "speed=1.5"), ("hz=10", "hz=60"),
            ("startMs=1830000", "startMs=30000"), ("valid=176", "valid=175"),
            ("ink=19 ", ""), ("ink=19 ", "ink=19 ink=19 "), ("slots=20", "slots=21"),
            ("slots=20 ink=19 missing=157 noSlot=156 noInk=1", "slots=20 ink=0 missing=176 noSlot=156 noInk=20"),
            ("tailMissing=0", "tailMissing=1"), ("noInk=1 ", "noInk=0 "), ("early=0", "early=1"),
            ("firstInkMs=600", "firstInkMs=550"), ("firstSlotMs=600", "firstSlotMs=601"),
            ("late=0", "late=1"), ("late=0 maxWaitMs=600", "late=1 maxWaitMs=99999"),
            ("frames=600", "frames=599"), ("lateLimitMs=750", "lateLimitMs=700"),
            ("widthInput=estimatedEm", "widthInput=historicalPx"), ("meanErrPx=0.25", "meanErrPx=NaN"),
            ("admissions=40", "admissions=41"), ("peak=8", "peak=65"), ("firstInkUs=300", "firstInkUs=10"),
            ("ink=0 restoredAtMs", "ink=1 restoredAtMs"), ("restoredAtMs=1819000", "restoredAtMs=19000"),
            ("COMPLETE runs=8", "FAIL runs=8"), ("COMPLETE runs=8", "COMPLETE runs=40"),
            ("STATUS_CODE: 1", "STATUS_CODE: 0"), ("INSTRUMENTATION_CODE: -1", ""),
            ("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: 0"),
        ]
        for old, new in cases:
            with self.subTest(old=old, new=new):
                self.assertIn(old, original)
                with self.assertRaises(ValueError):
                    validate(original.replace(old, new, 1), short=True)

    def test_csv_is_written_only_for_complete_input(self):
        text = "".join(synthetic()).replace("late=0 maxWaitMs=600", "late=1 maxWaitMs=900", 1)
        with tempfile.TemporaryDirectory() as folder:
            source, target = Path(folder) / "capture.log", Path(folder) / "report.csv"
            source.write_text(text[:-10], encoding="utf-8")
            with self.assertRaises(ValueError):
                check(source, short=True, output=target)
            self.assertFalse(target.exists())
            source.write_text(text, encoding="utf-16")
            actual = check(source, short=True, output=target)
            with target.open(encoding="utf-8-sig", newline="") as handle:
                self.assertEqual(list(csv.DictReader(handle)), actual)
            self.assertEqual([actual[0][k] for k in ("slots", "ink", "late", "hiddenInk", "firstInkUs")],
                             ["20", "19", "1", "0", "300"])
            with self.assertRaises(FileExistsError):
                check(source, short=True, output=target)

    def test_cli_requires_the_selected_matrix(self):
        script = Path(__file__).with_name("check_log.py")
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "synthetic.log"
            output = Path(folder) / "synthetic.csv"
            source.write_text("".join(synthetic()), encoding="utf-8-sig")
            command = [sys.executable, "-B", "-X", "utf8", script, source, "--csv", output]
            failed = subprocess.run(command, capture_output=True, timeout=10)
            self.assertEqual(failed.returncode, 1)
            self.assertIn(b"FAIL CT136", failed.stderr)
            self.assertFalse(output.exists())
            result = subprocess.run([*command, "--short"], capture_output=True, check=True, timeout=10)
            self.assertIn(b"short runs=8 windows=16", result.stdout)
            self.assertEqual(len(output.read_text(encoding="utf-8-sig").splitlines()), 17)


if __name__ == "__main__":
    unittest.main()
