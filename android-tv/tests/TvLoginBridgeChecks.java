package com.cloud.movie.tv;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Socket;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocket;

/** Uses production TLS on both sides. Only the website ticket issuer is synthetic. */
public final class TvLoginBridgeChecks {
    private static final String LOCAL = "127.0.0.1";
    private static final String WEBSITE = "https://fixture.invalid:18443";
    private static final String TICKET = MarcoRemoteCodec.sha256Hex("fixture");
    private static final Pattern FORMAT =
            Pattern.compile(
                    "cloudtv://login[?]host=127[.]0[.]0[.]1&port=([0-9]{1,5})&fp=([a-f0-9]{64})&nonce=([a-zA-Z0-9_-]{43})");
    private static int checked;

    private static void check(boolean value, String error) {
        if (!value) throw new AssertionError(error);
        checked++;
    }

    private static String issue(String server) throws Exception {
        if (!WEBSITE.equals(server)) throw new AssertionError("unexpected website");
        return "cloudtv://login?server=" + URLEncoder.encode(server, "UTF-8") + "&ticket=" + TICKET;
    }

    // The app packages remain independent. Use the real phone client without adding public APIs.
    private static Method phone(String name, Class<?>... types) throws Exception {
        Method method =
                Class.forName("com.cloud.movie.MobileMarcoClient").getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    private static String scan(String qr) throws Exception {
        try {
            return (String)
                    phone("loginTicket", String.class, String.class, boolean.class)
                            .invoke(null, qr, WEBSITE, true);
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof IOException) return null;
            throw ex;
        }
    }

    private static void reject(Matcher fields, String field, Object value) throws Exception {
        int port = Integer.parseInt(fields.group(1));
        try (SSLSocket socket =
                (SSLSocket)
                        phone("connect", String.class, int.class, String.class)
                                .invoke(null, LOCAL, port, fields.group(2))) {
            Map<String, Object> body = new HashMap<>(), frame = new HashMap<>();
            body.put("server", WEBSITE);
            body.put("nonce", fields.group(3));
            frame.put("v", 1);
            frame.put("type", "login.start");
            frame.put("seq", "1");
            frame.put("payload", body);
            if (body.containsKey(field)) body.put(field, value);
            else frame.put(field, value);
            MarcoRemoteCodec.writeFrame(socket.getOutputStream(), frame);
            socket.setSoTimeout(2000);
            check(socket.getInputStream().read() < 0, "accepted invalid " + field);
        }
    }

    public static void main(String[] args) throws Exception {
        for (String bad :
                new String[] {LOCAL, "0.0.0.0", "::1", "fixture.invalid", "169.254.1.1"}) {
            try (TvLoginBridge unused = TvLoginBridge.open(bad, TvLoginBridgeChecks::issue)) {
                throw new AssertionError("must require private IPv4");
            } catch (IOException | MarcoRemoteCodec.ProtocolException expected) {
                checked++;
            }
        }
        AtomicInteger calls = new AtomicInteger();
        TvLoginBridge.Starter starter =
                server -> {
                    calls.incrementAndGet();
                    return issue(server);
                };
        String old;
        try (TvLoginBridge bridge = TvLoginBridge.open(LOCAL, starter, true, 30000)) {
            old = bridge.qr();
            Matcher fields = FORMAT.matcher(old);
            check(fields.matches(), "unexpected QR fields");
            check(
                    !old.contains(WEBSITE) && !old.contains(TICKET),
                    "website or ticket in bootstrap");
            check(
                    scan(old.replace(fields.group(2), MarcoRemoteCodec.sha256Hex("bad"))) == null,
                    "wrong pin");
            reject(fields, "v", 2);
            reject(fields, "seq", 1);
            reject(fields, "type", "pair.request");
            reject(fields, "extra", true);
            reject(fields, "server", "http://fixture.invalid");
            reject(fields, "server", WEBSITE + "/path");
            reject(fields, "nonce", MarcoRemoteCodec.generateToken32b());
            check(calls.get() == 0, "invalid frame reached website");
            try (Socket stalled = new Socket(LOCAL, Integer.parseInt(fields.group(1)))) {
                check(TICKET.equals(scan(old)), "valid phone blocked by an idle connection");
            }
            check(scan(old) == null && calls.get() == 1, "ticket replay");
        }
        try (TvLoginBridge bridge = TvLoginBridge.open(LOCAL, starter, true, 100)) {
            check(
                    !old.substring(old.indexOf("&fp="))
                            .equals(bridge.qr().substring(bridge.qr().indexOf("&fp="))),
                    "refreshed QR reused identity and nonce");
            Thread.sleep(250);
            check(scan(bridge.qr()) == null && calls.get() == 1, "accepted expired scan");
        }
        try (TvLoginBridge bridge =
                TvLoginBridge.open(LOCAL, s -> issue(s) + "&secret=invalid", true, 8000)) {
            check(scan(bridge.qr()) == null, "returned extra secret field");
        }
        try (TvLoginBridge bridge =
                TvLoginBridge.open(LOCAL, s -> issue(s).replace("fixture", "other"), true, 8000)) {
            check(scan(bridge.qr()) == null, "returned other website");
        }
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        TvLoginBridge pending =
                TvLoginBridge.open(
                        LOCAL,
                        server -> {
                            calls.incrementAndGet();
                            entered.countDown();
                            try {
                                release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException cancelled) {
                            }
                            return issue(server);
                        },
                        true,
                        10000);
        FutureTask<String> slow = new FutureTask<>(() -> scan(pending.qr()));
        new Thread(slow).start();
        try {
            check(entered.await(4, TimeUnit.SECONDS), "phone did not reach issuer");
            check(
                    scan(pending.qr()) == null && calls.get() == 2,
                    "second phone claimed pending request");
            long start = System.nanoTime();
            pending.close();
            pending.close();
            check(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(500), "blocking close");
        } finally {
            pending.close();
            release.countDown();
        }
        check(slow.get(4, TimeUnit.SECONDS) == null, "late callback published after close");
        System.out.println(
                "PASS " + checked + " TV login bridge checks with production mobile TLS client");
    }
}
