package com.cloud.movie.tv;

import android.app.Application;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Runs inside a fresh local directory. The native method returns a controlled JSON envelope. */
public final class TvPythonCacheChecks {
    private static final Path ASSETS = Paths.get("python-native");
    private static final Path VERSION = ASSETS.resolve("runtime-version.txt");
    private static final Path ROOT = Paths.get("files/python311");
    private static final Path MARKER = ROOT.resolve(".version");
    private static final Path SPIDER = ROOT.resolve("runner/base/spider.py");
    private static final Path SSL = ROOT.resolve("lib-dynload/_ssl.cpython-311.so");
    private static final Path SENTINEL = ROOT.resolve("runner/cache-probe");
    private static final String ARM32 = "armeabi-v7a";
    private static final String ARM64 = "arm64-v8a";
    private static int calls;
    private static boolean failNative;

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static byte[] init(byte[][] paths) {
        calls++;
        check(paths.length == 6, "JNI paths");
        if (failNative && !Files.exists(SENTINEL)) {
            check(!Files.exists(MARKER), "new marker published before JNI success");
        }
        return (failNative ? "{\"ok\":false}" : "{\"ok\":true}").getBytes(StandardCharsets.UTF_8);
    }

    private static void start(String abi) throws Exception {
        System.setProperty("fixture.64", String.valueOf(abi.equals(ARM64)));
        Field ready = NativePythonEngine.class.getDeclaredField("runtimeReady");
        ready.setAccessible(true);
        ready.setBoolean(null, false);
        Method method =
                NativePythonEngine.class.getDeclaredMethod(
                        "ensureRuntimeInitialized", Application.class);
        method.setAccessible(true);
        int before = calls;
        try {
            method.invoke(null, new Application());
            method.invoke(null, new Application());
        } catch (InvocationTargetException e) {
            check(!ready.getBoolean(null), "failed init set runtimeReady");
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw e;
        }
        check(ready.getBoolean(null) && calls == before + 1, "expected one JNI init per process");
    }

    private static String marker() throws IOException {
        return new String(Files.readAllBytes(MARKER), StandardCharsets.UTF_8);
    }

    private static Path archive(String abi) {
        return ASSETS.resolve("lib-dynload-" + abi + ".zip");
    }

    private static void checkAbi(String abi) throws IOException {
        try (ZipFile zip = new ZipFile(archive(abi).toFile())) {
            byte[] bytes =
                    zip.getInputStream(zip.getEntry(SSL.getFileName().toString())).readAllBytes();
            check(Arrays.equals(bytes, Files.readAllBytes(SSL)), "wrong _ssl for " + abi);
        }
    }

    private static void baseline() throws Exception {
        check(marker().equals("v1"), "expected old bare version");
        Files.delete(SPIDER);
        start(ARM32);
        check(!Files.exists(SPIDER), "baseline should miss deleted spider");
        Files.createFile(SPIDER);
        start(ARM32);
        check(Files.size(SPIDER) == 0, "baseline should miss empty spider");
        start(ARM64);
        checkAbi(ARM32);
        Files.delete(SSL);
        start(ARM32);
        check(!Files.exists(SSL), "baseline should miss deleted _ssl");
        System.out.println(
                "BASE reproduced missing/empty spider, stale 32-bit _ssl on 64-bit, missing _ssl");
    }

    private static void reused(String abi) throws Exception {
        Files.write(SENTINEL, new byte[0]);
        Files.setLastModifiedTime(MARKER, FileTime.fromMillis(123456000L));
        FileTime time = Files.getLastModifiedTime(MARKER);
        System.setProperty("fixture.hit", "true");
        try {
            start(abi);
        } finally {
            System.clearProperty("fixture.hit");
        }
        check(
                Files.exists(SENTINEL) && Files.getLastModifiedTime(MARKER).equals(time),
                "cache or marker rewritten on hit: " + abi);
    }

    private static void rebuilt(String abi) throws Exception {
        start(abi);
        check(!Files.exists(SENTINEL), "stale runtime survived rebuild");
        String version = new String(Files.readAllBytes(VERSION), StandardCharsets.UTF_8).trim();
        check(marker().equals(version + ":" + abi), "wrong marker: " + marker());
        checkAbi(abi);
        reused(abi);
    }

    private static void damageChecks(String[] probes) throws Exception {
        for (String path : probes) {
            Path file = ROOT.resolve(path);
            byte[] original = Files.readAllBytes(file);
            check(original.length > 0, path);
            Files.delete(file);
            rebuilt(ARM32);
            check(Arrays.equals(original, Files.readAllBytes(file)), "missing " + path);
            Files.write(file, new byte[0]);
            rebuilt(ARM32);
            check(Arrays.equals(original, Files.readAllBytes(file)), "empty " + path);
        }
        Path baseInit = ROOT.resolve("runner/base/__init__.py");
        Files.delete(baseInit);
        rebuilt(ARM32);
        check(
                Files.isRegularFile(baseInit) && Files.size(baseInit) == 0,
                "generated package initializer");
        Files.delete(SSL);
        Files.createDirectory(SSL);
        rebuilt(ARM32);
        System.out.println("PASS deleted and zero-length probes: " + probes.length + " paths each");
    }

    private static void rejected(String what) throws Exception {
        int before = calls;
        try {
            start(ARM32);
            throw new AssertionError("accepted " + what);
        } catch (IOException expected) {
            check(calls == before + (failNative ? 1 : 0), "unexpected JNI calls for " + what);
            check(!Files.exists(MARKER), "left success marker after " + what);
        }
    }

    private static void failureChecks() throws Exception {
        Path dyn = archive(ARM32);
        byte[] original = Files.readAllBytes(dyn);
        Files.delete(SSL);
        Files.delete(dyn);
        rejected("only opposite ABI packaged");
        Files.write(dyn, Arrays.copyOf(original, 64));
        rejected("truncated dynload ZIP");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(dyn))) {
            zip.putNextEntry(new ZipEntry("_ssl.cpython-311.so"));
            zip.write(1);
        }
        rejected("incomplete dynload ZIP");
        Files.write(dyn, original);
        rebuilt(ARM32);

        Path spider = ASSETS.resolve("base/spider.py");
        byte[] source = Files.readAllBytes(spider);
        Files.write(spider, new byte[0]);
        Files.delete(SPIDER);
        rejected("empty packaged spider");
        Files.write(spider, source);
        rebuilt(ARM32);

        Files.write(VERSION, new byte[0]);
        rejected("empty version");
        Files.write(VERSION, "v3".getBytes(StandardCharsets.UTF_8));
        failNative = true;
        rejected("JNI failure during rebuild");
        failNative = false;
        rebuilt(ARM32);
        failNative = true;
        rejected("JNI failure on cache hit");
        failNative = false;
        rebuilt(ARM32);
    }

    public static void main(String[] args) throws Exception {
        Files.write(VERSION, "v1\n".getBytes(StandardCharsets.UTF_8));
        if ("current".equals(args[0])) {
            Files.createDirectories(ROOT.getParent());
            Files.createFile(ROOT);
        }
        start(ARM32);
        checkAbi(ARM32);
        Files.createFile(SENTINEL);
        start(ARM32);
        check(Files.exists(SENTINEL), "complete cache not reused");
        if ("base".equals(args[0])) {
            baseline();
            return;
        }
        check(marker().contains(ARM32), "version must bind process ABI");
        Path data = Paths.get("files/py-cache/shared_cookies.json");
        Files.createDirectories(data.getParent());
        Files.write(data, new byte[] {42});
        Path other = Files.createFile(ROOT.resolve("unrelated"));
        Files.write(MARKER, "v1".getBytes(StandardCharsets.UTF_8));
        rebuilt(ARM32);
        Files.delete(MARKER);
        rebuilt(ARM32);
        Files.write(MARKER, new byte[0]);
        rebuilt(ARM32);
        rebuilt(ARM64);
        rebuilt(ARM32);
        Files.write(VERSION, "v2\n".getBytes(StandardCharsets.UTF_8));
        rebuilt(ARM32);
        Files.write(VERSION, "v1\n".getBytes(StandardCharsets.UTF_8));
        rebuilt(ARM32);
        damageChecks(Arrays.copyOfRange(args, 1, args.length));
        failureChecks();
        check(Arrays.equals(Files.readAllBytes(data), new byte[] {42}), "sibling data changed");
        check(Files.isRegularFile(other), "unrelated file in Python home changed");
        System.out.println(
                "PASS TV Python cache reuse, legacy/version/ABI changes, missing and empty files,"
                        + " failed extraction and init, recovery and sibling isolation");
    }
}
