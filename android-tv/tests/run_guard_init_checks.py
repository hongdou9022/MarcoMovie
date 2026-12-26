"""Exercise both clients' production Guard locks and request cancellation on a host JDK."""
from pathlib import Path
import subprocess
import tempfile

from run_danmu_checks import tool

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = """
package com.github.catvod.spider;
class BaseSpiderGuard {}
class First extends BaseSpiderGuard {}
class Second extends First {}
class OrdinaryGuard {}
"""


def write_bridge(work, name, native):
    # A signature-only parent fixture. Resolving the lock must not run its class initializer.
    folder = work / name
    folder.mkdir()
    source = folder / "DexNative.java"
    method = ("static native Object getSpider(Object input, String name);" if native else
              "static Object getSpider(Object input, String name) { return null; }")
    source.write_text("""
package com.github.catvod.spider;
public final class DexNative {
    static { System.setProperty("guard.fixture.initialized", "unexpected"); }
    """ + method + """
}
""", encoding="utf-8")
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-Xlint:-options", "-d", folder, source], check=True)
    return folder


def check_client(client):
    tv = client == "android-tv"
    package = "com.cloud.movie.tv" if tv else "com.cloud.movie"
    source = ROOT / client / "src/main/java" / package.replace(".", "/")
    engine = (source / "CspEngine.java").read_text(encoding="utf-8")
    # Check that production holds this exact lock across both JNI entry points.
    phases = [
        "guardInit = CspGuardInit.acquire(spiderType);",
        "!grant.valid()" if tv else "!websiteGrant.valid()",
        "restoreFtyBaiduSession(" if tv else "FtyBaiduSession.restore(",
        "!grant.valid()" if tv else "!websiteGrant.valid()",
        "CspGuardInit.checkBudget();",
        'AppLog.i("CspGuardInit", "constructor enter")',
        "spiderType.getDeclaredConstructor().newInstance()",
        'AppLog.i("CspGuardInit", "constructor leave")',
        "spider.init(app, extStr)" if tv else "spider.init(spiderScopedApp,",
        "} finally {\n                if (guardInit != null) guardInit.unlock();",
    ]
    end = 0
    for phase in phases:
        end = engine.index(phase, end) + len(phase)
    assert engine.count("guardInit.unlock()") == 1

    with tempfile.TemporaryDirectory(prefix="guard-init-") as temp:
        work = Path(temp)
        fixture = work / "GuardSites.java"
        fixture.write_text(FIXTURE, encoding="utf-8")
        test = work / "GuardInitChecks.java"
        java = Path(__file__).with_name("GuardInitChecks.java").read_text(encoding="utf-8")
        if not tv:
            java = java.replace("package com.cloud.movie.tv;", "package com.cloud.movie;")
            java = java.replace("RequestScope.configureSearchBudget(50L, true)",
                                "budget.configureSearchBudget(50L)")
        test.write_text(java, encoding="utf-8")
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-Xlint:-options", "-d", work, source / "CspGuardInit.java",
                        source / "RequestScope.java", fixture, test], check=True)
        native = write_bridge(work, "native-bridge", True)
        ordinary = write_bridge(work, "java-bridge", False)
        subprocess.run([tool("java"), "-cp", work, package + ".GuardInitChecks", native, ordinary],
                       timeout=15, check=True)


if __name__ == "__main__":
    for module in ("android-tv", "android-mobile"):
        check_client(module)
