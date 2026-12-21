"""Exercise production episode progress calculation and SQL on the host."""
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "src/main/java/com/pilipala/marcomovie"
SOURCE = (JAVA / "EpisodeProgressMarks.java").read_text(encoding="utf-8")


def block(start):
    begin = SOURCE.index(start)
    opening = SOURCE.index("{", begin)
    depth = 0
    for i in range(opening, len(SOURCE)):
        if SOURCE[i] == "{":
            depth += 1
        elif SOURCE[i] == "}":
            depth -= 1
            if depth == 0:
                return SOURCE[begin:i + 1]
    raise AssertionError("Unclosed Java block")


class EpisodeMarksTests(unittest.TestCase):
    def test_production_progress(self):
        javac = shutil.which("javac")
        if not javac and os.environ.get("JAVA_HOME"):
            javac = str(Path(os.environ["JAVA_HOME"]) / "bin" / "javac.exe")
        self.assertTrue(javac, "JDK required")
        java = str(Path(javac).with_name("java.exe" if os.name == "nt" else "java"))
        source = "public class MarksTest {\n" + block("static final class Progress") + "\n"
        source += block("static Progress progress(") + r"""
        static void check(boolean test) { if (!test) throw new AssertionError(); }
        public static void main(String[] args) {
            check(progress(false, 0, 100) == null);
            check(progress(false, -1, 100) == null);
            check(progress(true, 0, 0).complete);
            check(progress(true, 0, 0).fraction == 1f);
            check(!progress(false, 25, 100).complete);
            check(progress(false, 25, 100).fraction == .25f);
            check(progress(false, 120, 100).fraction == 1f);
            check(progress(false, 25, 0).fraction == 0f);
        }
        }
        """
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "MarksTest.java"
            path.write_text(source, encoding="utf-8")
            subprocess.run([javac, str(path)], check=True)
            subprocess.run([java, "-cp", temp, "MarksTest"], check=True)

    def test_production_query_is_scoped_to_source(self):
        declaration = re.search(r'String sql = (.*?);', SOURCE, re.S)
        self.assertIsNotNone(declaration)
        sql = "".join(json.loads(s) for s in re.findall(r'"(?:\\.|[^"\\])*"', declaration.group(1)))
        with sqlite3.connect(":memory:") as db:
            db.execute("CREATE TABLE entity(kind TEXT,k TEXT,media TEXT,ref TEXT,value TEXT)")
            db.executemany("INSERT INTO entity VALUES(?,?,?,?,?)", [
                ("source", "s1", "m1", "line1\nvod1\nmain", "{}"),
                ("source", "s2", "m2", "line1\nvod2\nmain", "{}"),
                ("progress", "p1", "m1", "", "episode1"),
                ("progress", "p2", "m1", "", "episode2"),
                ("progress", "p3", "m2", "", "other"),
            ])
            self.assertEqual({r[0] for r in db.execute(sql, ("line1\nvod1\nmain",))},
                             {"episode1", "episode2"})
            self.assertEqual(list(db.execute(sql, ("line2\nvod1\nmain",))), [])

    def test_isolation_and_background_integration(self):
        self.assertIn("IO.execute(", SOURCE)
        self.assertIn("account.assertGeneration(gen)", SOURCE)
        self.assertIn("!a.privateMode", SOURCE)
        self.assertIn("LibraryWire.line(site, owner)", SOURCE)
        self.assertIn('edit.optBoolean("remove")', SOURCE)
        self.assertIn("TOKENS.get(v) != b.token", SOURCE)
        screen = JAVA / ("MobileDetailScreen.java" if "mobile" in ROOT.name else "DetailScreen.java")
        self.assertIn("EpisodeProgressMarks.bind(", screen.read_text(encoding="utf-8"))
        self.assertNotIn("rawQuery(", block("static void bind("))


if __name__ == "__main__":
    unittest.main()
