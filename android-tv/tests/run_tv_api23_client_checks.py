"""CT-109. Race TV client initialization and verify TLS against loopback-only fixtures."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import ROOT, SUFFIX, compile_real_android_sources, resolve_jdk_bin
from run_tv_dual_stack_tls_checks import generate_fixture_p12
from run_tv_round20_checks import RUNTIME_STUBS

BASE = "7754becc57ed7e3e4fdcede1eed619190aab3899"
SRC = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
STUBS = {
    "android/util/LruCache.java": RUNTIME_STUBS["android/util/LruCache.java"],
    "android/os/Build.java": """package android.os;
public final class Build {
    public static class VERSION {
        public static final int SDK_INT = Integer.getInteger("fixture.sdk");
    }
}""",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also run the CT-109 baseline")
    args = parser.parse_args()
    jdk = resolve_jdk_bin()
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct109-clients-") as folder:
        work = Path(folder)
        test = Path(__file__).with_name("TvApi23ClientChecks.java")
        cp = compile_real_android_sources(work / "classes", work, [test], extra_runtime_stubs=STUBS)
        hosts = work / "hosts"
        hosts.write_text("127.0.0.1 localhost\n", encoding="ascii")
        trusted, other = work / "trusted.p12", work / "other.p12"
        for store in (trusted, other):
            generate_fixture_p12(jdk, store, "tv", "library.ct109.test")

        def run(mode, overrides=()):
            for sdk in (23, 24, 35):
                # One JVM per API and revision. Only the first fixture is a system anchor.
                subprocess.run([
                    jdk / ("java" + SUFFIX), f"-Dfixture.sdk={sdk}", f"-Djdk.net.hosts.file={hosts}",
                    f"-Djavax.net.ssl.trustStore={trusted}", "-Djavax.net.ssl.trustStoreType=PKCS12",
                    "-Djavax.net.ssl.trustStorePassword=fixture-only", "-cp",
                    os.pathsep.join(map(str, [*overrides, *cp])),
                    "com.cloud.movie.tv.TvApi23ClientChecks", mode, trusted, other,
                ], check=True, cwd=work, timeout=35)

        if args.compare_base:
            base = work / "base"
            base.mkdir()
            for name in ("Cms", "TvDualStackHttp", "TvArtworkHttp", "TvTmdbArtworkClient"):
                path = SRC / (name + ".java")
                (base / path.name).write_bytes(subprocess.check_output(
                    ["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()], cwd=ROOT))
            subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-source", "8",
                            "-target", "8", "-Xlint:-options", "-d", base, "-cp",
                            os.pathsep.join(map(str, [cp[0], *cp[2:]])), *sorted(base.glob("*.java"))],
                           check=True, cwd=work)
            run("base", [base])
        run("current")


if __name__ == "__main__":
    main()
