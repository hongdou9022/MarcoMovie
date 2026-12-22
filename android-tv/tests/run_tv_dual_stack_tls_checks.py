#!/usr/bin/env python3
"""Permanent offline regression for Android TV dual-stack HTTPS / DoH TLS SNI & verification.

Compiles the REAL android-tv Java sources (including TvDualStackHttp, Cms, TvTmdbArtworkClient,
TvArtworkHttp, LiveCatalog, LiveEpgService, SourceController, and bundled OkHttp 5) and verifies
real loopback TLS ClientHello SNI, certificate chain & hostname validation, dual-stack IPv4
priority with IPv6 fallback, DoH host isolation & anti-recursion, cross-origin redirects,
POST/Cookie behavior, HTTP proxy direct fallback, RequestScope cancellation, and sanitized
error diagnostics.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]


def generate_fixture_p12(jdk_bin: Path, target: Path, alias: str, dns_name: str) -> None:
    keytool = jdk_bin / ("keytool" + SUFFIX)
    subprocess.run(
        [
            str(keytool),
            "-genkeypair",
            "-alias",
            alias,
            "-keystore",
            str(target),
            "-storetype",
            "PKCS12",
            "-storepass",
            "fixture-only",
            "-keypass",
            "fixture-only",
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "2",
            "-dname",
            f"CN={dns_name}",
            "-ext",
            f"SAN=dns:{dns_name}",
            "-noprompt",
        ],
        check=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )


def main() -> None:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-dualstack-tls-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvDualStackTlsChecks.java"],
            extra_runtime_stubs={
                "android/util/LruCache.java": """package android.util;
import java.util.LinkedHashMap;
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>();
    public LruCache(int maxSize) {}
    public synchronized V get(K key) { return map.get(key); }
    public synchronized V put(K key, V value) { return map.put(key, value); }
    public synchronized V remove(K key) { return map.remove(key); }
    public synchronized void evictAll() { map.clear(); }
}
"""
            },
        )
        p12_a = work / "fixture-a.p12"
        p12_b = work / "fixture-b.p12"
        generate_fixture_p12(jdk_bin, p12_a, "reviewa", "edge.review.test")
        generate_fixture_p12(jdk_bin, p12_b, "reviewb", "second.review.test")

        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.cloud.movie.tv.TvDualStackTlsChecks",
                str(p12_a),
                str(p12_b),
            ],
            cwd=str(ROOT),
            check=True,
        )


if __name__ == "__main__":
    main()
