"""Offline test of the Android gateway HTTP worker budget."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
pool = root / "src/main/java/com/cloud/movie/SpiderGatewayPool.java"
check = """package com.cloud.movie;
import java.util.concurrent.*;
public class GatewayPoolCheck {
    public static void main(String[] args) throws Exception {
        ThreadPoolExecutor pool = SpiderGatewayPool.create();
        CountDownLatch started = new CountDownLatch(6);
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 6; i++) {
                pool.execute(() -> {
                    started.countDown();
                    try { release.await(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
            }
            if (!started.await(3, TimeUnit.SECONDS)) throw new AssertionError("search queued");
            if (!pool.submit(() -> true).get(3, TimeUnit.SECONDS))
                throw new AssertionError("detail queued");
            if (!pool.allowsCoreThreadTimeOut() || pool.getMaximumPoolSize() > 8 ||
                    pool.getQueue().remainingCapacity() > 32) throw new AssertionError("unbounded");
        } finally {
            release.countDown();
            pool.shutdownNow();
            if (!pool.awaitTermination(3, TimeUnit.SECONDS)) throw new AssertionError("shutdown");
        }
        System.out.println("PASS gateway concurrent search, detail and worker bounds");
    }
}
"""

if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        source = Path(temp) / "GatewayPoolCheck.java"
        source.write_text(check, encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "--release", "8", "-d", temp,
                        str(pool), str(source)], check=True)
        subprocess.run(["java", "-cp", temp, "com.cloud.movie.GatewayPoolCheck"],
                       check=True, timeout=15)
