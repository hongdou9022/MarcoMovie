"""Build a test-only copy of the former local-subscription settings path.

Production sources remain untouched. The normal production class is exercised
separately by the website-only test before this class is placed on the classpath.
"""
from pathlib import Path
import os
import subprocess


def compile_legacy_settings(root: Path, work: Path, javac: Path, classpath: str) -> Path:
    source = root / "android-tv/src/main/java/com/pilipala/marcomovie/SettingsScreen.java"
    text = source.read_text(encoding="utf-8")
    gate = "TvWebsiteSources.websiteOnly()"
    factory = "ConfigLibrary.forWebsiteClient("
    if text.count(gate) != 1 or text.count(factory) != 2:
        raise RuntimeError("SettingsScreen website gates changed; review the legacy fixture")
    text = text.replace(gate, "false").replace(factory, "new ConfigLibrary(")
    # The current streaming exporter intentionally omits subscriptions. Use
    # the retained legacy JSON exporter for the archive round-trip fixtures.
    start = text.index("    static byte[] exportBackupBytes(MainActivity a)")
    end = text.index("    interface BackupExportDestination", start)
    text = (text[:start] + """    static byte[] exportBackupBytes(MainActivity a) throws Exception {
        return encodeBackupBytes(buildBackupJson(a));
    }

""" + text[end:])
    target = work / "legacy-src/com/pilipala/marcomovie/SettingsScreen.java"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    classes = work / "legacy-classes"
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [str(javac), "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-Xlint:-options", "-classpath", classpath, "-d", str(classes), str(target)],
        cwd=root, check=True,
    )
    return classes
