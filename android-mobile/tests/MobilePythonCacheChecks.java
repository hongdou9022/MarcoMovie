package com.cloud.movie;

import android.app.Application;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

/** Host-only cache transitions. The runner supplies private assets and a fresh working directory. */
public final class MobilePythonCacheChecks {
    private static final Application APP = new Application();
    private static final Path ROOT = APP.getFilesDir().toPath().resolve("python311");
    private static final Path STAMP = ROOT.resolve(".version");
    private static final Path SPIDER = ROOT.resolve("runner/base/spider.py");
    private static final Path SSL = ROOT.resolve("lib-dynload/_ssl.cpython-311.so");
    private static final Path BASE_INIT = ROOT.resolve("runner/base/__init__.py");
    private static final Path ASSETS = Paths.get("python-native");
    private static Method init;
    private static Field ready;
    private static int opens, extracts, calls;
    private static boolean failNative;

    public static InputStream openAsset(String path) throws IOException {
        opens++;
        if (path.equals("python-native/stdlib-pyc.zip")) extracts++;
        return Files.newInputStream(Paths.get(path));
    }

    static byte[] nativeResult() {
        calls++;
        return (failNative ? "{\"ok\":false,\"error\":\"import\"}" : "{\"ok\":true}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String text(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).trim();
    }

    private static void checkPermissions() throws IOException {
        check(SSL.toFile().canRead() && SSL.toFile().canExecute(), "unusable extension");
        if (java.io.File.separatorChar == '\\') {
            check((Boolean) Files.getAttribute(SSL, "dos:readonly"), "writable extension");
        } else {
            check(
                    !Files.getPosixFilePermissions(SSL).contains(PosixFilePermission.OWNER_WRITE),
                    "writable extension");
        }
    }

    private static void initialize() throws Exception {
        try {
            init.invoke(null, APP);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw e;
        }
    }

    private static void restart(boolean rebuild) throws Exception {
        ready.setBoolean(null, false);
        int before = extracts;
        int beforeCalls = calls;
        initialize();
        check(ready.getBoolean(null) && calls == beforeCalls + 1, "initialize once");
        check(extracts == before + (rebuild ? 1 : 0), "expected rebuild=" + rebuild);
    }

    private static void recover(Path file, boolean empty, boolean baseline) throws Exception {
        byte[] original = Files.readAllBytes(file);
        NativePythonEngine.makeWritableRecursive(file.toFile());
        if (empty) Files.write(file, new byte[0]);
        else Files.delete(file);
        restart(!baseline);
        if (baseline) {
            check(file.toFile().length() == 0, "baseline unexpectedly repaired " + file);
            NativePythonEngine.makeWritableRecursive(file.toFile());
            Files.write(file, original);
        } else {
            check(Arrays.equals(original, Files.readAllBytes(file)), "content mismatch " + file);
            restart(false);
        }
    }

    private static void expectFailure(boolean reachesNative) throws Exception {
        ready.setBoolean(null, false);
        int before = calls;
        try {
            initialize();
            throw new AssertionError("accepted failed initialization");
        } catch (IOException expected) {
            check(!ready.getBoolean(null) && !Files.exists(STAMP), "published failed cache");
            check(calls == before + (reachesNative ? 1 : 0), "unexpected JNI call count");
        }
        failNative = false;
    }

    private static void checkFailures() throws Exception {
        Path source = ASSETS.resolve("base/spider.py");
        byte[] original = Files.readAllBytes(source);
        Files.delete(SPIDER);
        Files.delete(source);
        expectFailure(false);
        checkPermissions();
        Files.write(source, new byte[0]);
        expectFailure(false);
        Files.write(source, original);
        Path archive = ASSETS.resolve("lib-dynload-armeabi-v7a.zip");
        byte[] complete = Files.readAllBytes(archive);
        Files.write(archive, new byte[0]);
        expectFailure(false);
        Files.write(archive, complete);
        initialize();
        check(
                Arrays.equals(original, Files.readAllBytes(SPIDER)) && Files.size(SSL) > 0,
                "repair after asset failure");

        failNative = true;
        expectFailure(true);
        int before = extracts;
        initialize();
        check(extracts == before + 1 && ready.getBoolean(null), "retry after failed import");
        restart(false);
    }

    private static void checkConcurrentInit() throws Exception {
        ready.setBoolean(null, false);
        Files.delete(SPIDER);
        int before = extracts;
        int beforeCalls = calls;
        CountDownLatch start = new CountDownLatch(1);
        FutureTask<Void> other =
                new FutureTask<>(
                        () -> {
                            start.await();
                            initialize();
                            return null;
                        });
        new Thread(other, "mobile-python-cache-reentry").start();
        start.countDown();
        initialize();
        other.get();
        check(extracts == before + 1 && calls == beforeCalls + 1, "concurrent rebuild");
    }

    public static void main(String[] args) throws Exception {
        boolean baseline = "baseline".equals(args[0]);
        String abi = args[1];
        System.setProperty("test.process64", Boolean.toString("arm64-v8a".equals(abi)));
        init =
                NativePythonEngine.class.getDeclaredMethod(
                        "ensureRuntimeInitialized", Application.class);
        init.setAccessible(true);
        ready = NativePythonEngine.class.getDeclaredField("runtimeReady");
        ready.setAccessible(true);
        String version = text(ASSETS.resolve("runtime-version.txt"));
        Path sibling = Files.createDirectories(ROOT.getParent()).resolve("unrelated");
        Files.write(sibling, new byte[] {9});
        try {
            restart(true);
            check((version + ":" + abi).equals(text(STAMP)), "ABI stamp");
            check(Files.size(BASE_INIT) == 0, "empty package marker");
            restart(false);
            int before = opens;
            initialize();
            check(before == opens && calls == 2, "ready path touched assets or JNI");
            Files.write(STAMP, "old".getBytes(StandardCharsets.UTF_8));
            restart(true);
            recover(SPIDER, false, baseline);
            recover(SPIDER, true, baseline);
            recover(SSL, false, baseline);
            if (baseline) {
                System.out.println(
                        "BASE reproduced reuse of missing/empty base/spider.py and missing _ssl");
                return;
            }
            recover(SSL, true, false);
            checkPermissions();
            if ("current".equals(args[0])) {
                for (String relative :
                        new String[] {
                            ".version",
                            "stdlib-pyc.zip",
                            "runner/android_runner.py",
                            "site-packages/certifi/cacert.pem",
                            "site-packages/requests/__init__.py",
                            "site-packages/urllib3/__init__.py",
                            "lib-dynload/_hashlib.cpython-311.so",
                            "lib-dynload/_json.cpython-311.so",
                            "lib-dynload/_sqlite3.cpython-311.so",
                            "lib-dynload/_ctypes.cpython-311.so",
                            "lib-dynload/zlib.cpython-311.so",
                            "lib-dynload/_socket.cpython-311.so"
                        }) {
                    recover(ROOT.resolve(relative), false, false);
                    recover(ROOT.resolve(relative), true, false);
                }
                recover(BASE_INIT, false, false);
                Files.delete(SPIDER);
                Files.createDirectory(SPIDER);
                restart(true);
                check(Files.isRegularFile(SPIDER), "directory accepted as script");
                checkFailures();
                checkConcurrentInit();
                System.setProperty("test.process64", "true");
                restart(true);
                check("arm64-v8a".equals(text(SSL)), "wrong 64-bit extension");
                restart(false);
                System.setProperty("test.process64", "false");
                restart(true);
                check("armeabi-v7a".equals(text(SSL)), "wrong 32-bit extension");
            }
            check(Files.readAllBytes(sibling)[0] == 9, "touched unrelated file");
            System.out.println(
                    "PASS " + args[0] + " " + abi + " extracts=" + extracts + " init=" + calls);
        } finally {
            NativePythonEngine.makeWritableRecursive(ROOT.toFile());
        }
    }
}
