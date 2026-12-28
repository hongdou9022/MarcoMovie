package com.cloud.movie;

import com.cloud.movie.tv.MobileTvLoginPeer;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.*;
import org.json.JSONObject;
import static com.cloud.movie.MobileMarcoClient.map;

/** Real mobile TLS transport and approval job, with only the Android UI and account mocked. */
public final class MobileTvLoginChecks {
    static final String ORIGIN = "https://fixture.invalid";
    static final String TICKET = new String(new char[64]).replace('\0', 'a');
    static final String LEGACY =
            "cloudtv://login?server=https%3A%2F%2Ffixture.invalid&ticket=" + TICKET;
    private static int count;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        count++;
    }

    private static void reject(String raw, String server, boolean loopback) {
        try {
            MobileMarcoClient.loginTicket(raw, server, loopback);
            throw new AssertionError("accepted invalid login");
        } catch (MobileMarcoClient.ConnectFailure connected) {
            throw new AssertionError("invalid code reached network");
        } catch (Exception expected) {
            count++;
        }
    }

    private static Map<String, Object> ready(String qr) {
        return map("v", 1, "seq", "1", "type", "login.ready", "payload", map("qr", qr));
    }

    private static void transport(ExecutorService worker) throws Exception {
        try (MobileTvLoginPeer peer = new MobileTvLoginPeer()) {
            String raw = peer.raw;
            check(TICKET.equals(MobileMarcoClient.loginTicket(LEGACY, ORIGIN)), "previous site QR");
            reject(LEGACY, "https://other.invalid", false);
            reject(LEGACY + "&ticket=" + TICKET, ORIGIN, false);
            reject(raw, ORIGIN, false);
            for (String host :
                    new String[] {
                        "0.0.0.0",
                        "8.8.8.8",
                        "169.254.169.254",
                        "172.32.1.1",
                        "10.01.1.1",
                        "127.1",
                        "localhost",
                        "[::1]",
                        "10.0.0.1%00",
                        "10.0.1.1:1@"
                    }) reject(raw.replace("127.0.0.1", host), ORIGIN, false);
            for (String port : new String[] {"0", "01", "65536", "443&port=44"})
                reject(raw.replaceFirst("port=[0-9]+", "port=" + port), ORIGIN, true);
            reject(raw + "&nonce=" + peer.nonce, ORIGIN, true);
            reject(raw.substring(0, raw.length() - 1), ORIGIN, true);
            reject(raw.substring(0, raw.length() - 1) + "B", ORIGIN, true);
            reject(raw + "#fragment", ORIGIN, true);
            reject(raw, "http://fixture.invalid", true);
            reject(raw, ORIGIN + "/path", true);
            reject(raw, "https://example@fixture.invalid", true);
            Future<Map<String, Object>> failed = worker.submit(() -> peer.respond(null));
            String wrong =
                    (peer.fingerprint.startsWith("0") ? "1" : "0") + peer.fingerprint.substring(1);
            try {
                MobileMarcoClient.loginTicket(raw.replace(peer.fingerprint, wrong), ORIGIN, true);
                throw new AssertionError("accepted wrong pin");
            } catch (MobileMarcoClient.ConnectFailure expected) {
                count++;
            }
            check(failed.get(6, TimeUnit.SECONDS) == null, "wrong pin sends no application data");
            Future<Map<String, Object>> received = worker.submit(() -> peer.respond(ready(LEGACY)));
            check(
                    TICKET.equals(
                            MobileMarcoClient.loginTicket(
                                    raw, "https://FIXTURE.invalid:443/", true)),
                    "ticket");
            Map<String, Object> request = received.get(6, TimeUnit.SECONDS);
            check(
                    request.size() == 4
                            && MobileMarcoCodec.asLong(request.get("v")) == 1
                            && "login.start".equals(request.get("type"))
                            && "1".equals(request.get("seq"))
                            && map("nonce", peer.nonce, "server", ORIGIN)
                                    .equals(request.get("payload")),
                    "only signed origin and nonce sent to TV");
            for (Map<String, Object> bad :
                    java.util.Arrays.asList(
                            ready(LEGACY.replace("fixture", "other")),
                            ready(raw),
                            map("v", 1, "seq", "1", "type", "login.expired", "payload", map()),
                            map(
                                    "v",
                                    1,
                                    "seq",
                                    "2",
                                    "type",
                                    "login.ready",
                                    "payload",
                                    map("qr", LEGACY)),
                            map(
                                    "v",
                                    2,
                                    "seq",
                                    "1",
                                    "type",
                                    "login.ready",
                                    "payload",
                                    map("qr", LEGACY)),
                            map(
                                    "v",
                                    1,
                                    "seq",
                                    "1",
                                    "type",
                                    "login.ready",
                                    "payload",
                                    map("qr", LEGACY, "extra", true)))) {
                Future<Map<String, Object>> reply = worker.submit(() -> peer.respond(bad));
                reject(raw, ORIGIN, true);
                check(reply.get(6, TimeUnit.SECONDS) != null, "processed negative response");
            }
        }
    }

    private static void approval() throws Exception {
        Field field = MobileTvCloud.class.getDeclaredField("IO");
        field.setAccessible(true);
        ExecutorService io = (ExecutorService) field.get(null);
        try {
            for (String mode :
                    new String[] {
                        "ok", "expired", "foreign", "changed", "closed", "out", "private"
                    }) {
                MainActivity a = new MainActivity();
                a.session.mode = mode;
                a.privateMode = mode.equals("private");
                String code = mode.equals("foreign") ? LEGACY.replace("fixture", "other") : LEGACY;
                MobileTvCloud.approve(a, code);
                io.submit(() -> {}).get(4, TimeUnit.SECONDS);
                boolean attempt = mode.equals("ok") || mode.equals("expired");
                check(
                        a.session.attempts == (attempt ? 1 : 0),
                        "wrong authorization count for " + mode);
                check(
                        a.message.startsWith("已授权电视登录") == mode.equals("ok"),
                        "approval result " + mode);
                if (mode.equals("expired")) check(a.message.contains("授权失败"), "website failure");
                if (mode.equals("changed") || mode.equals("closed"))
                    check(a.message.isEmpty(), "stale callback");
            }
        } finally {
            io.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            transport(worker);
        } finally {
            worker.shutdownNow();
        }
        approval();
        System.out.println("PASS mobile TV login transport and approval (" + count + " checks)");
    }
}

final class MainActivity {
    final CloudTvSession session = new CloudTvSession(this);
    boolean privateMode, closed;
    String message = "";

    boolean isDestroyed() {
        return closed;
    }

    boolean isFinishing() {
        return closed;
    }

    void toast(String text) {
        message = text;
    }

    void runOnUiThread(Runnable work) {
        work.run();
    }

    android.content.SharedPreferences getSharedPreferences(String key, int mode) {
        throw new AssertionError("pair store");
    }
}

final class CloudTvSession {
    final MainActivity host;
    String mode;
    long epoch = 1;
    int reads, attempts;

    CloudTvSession(MainActivity host) {
        this.host = host;
    }

    static CloudTvSession get(MainActivity a) {
        return a.session;
    }

    long generation() {
        return epoch;
    }

    String username() {
        return mode.equals("out") ? "" : "test-vip";
    }

    String service() {
        if (++reads == 2) {
            if (mode.equals("changed")) epoch += 2;
            if (mode.equals("closed")) host.closed = true;
        }
        return MobileTvLoginChecks.ORIGIN;
    }

    String owner() {
        throw new AssertionError("pair state");
    }

    void assertGeneration(long expected) throws IOException {
        if (epoch != expected) throw new IOException();
    }

    Reply call(long gen, String verb, String route, JSONObject data, String header, String value)
            throws IOException {
        attempts++;
        assertGeneration(gen);
        if (!"POST".equals(verb)
                || !"/api/v2/auth/tv/approve".equals(route)
                || data.length() != 1
                || !MobileTvLoginChecks.TICKET.equals(data.getString("ticket")))
            throw new AssertionError("unexpected request");
        if (mode.equals("expired")) throw new IOException("410");
        return new Reply();
    }

    static class Reply {
        String body;

        void ok() {}

        JSONObject json() {
            throw new AssertionError();
        }
    }
}

final class MobileWebsiteDialog {
    interface Callback {
        void press(Object d, int index);
    }

    MobileWebsiteDialog(MainActivity a) {
        throw new AssertionError("unexpected pairing dialog");
    }

    MobileWebsiteDialog setTitle(String s) {
        return this;
    }

    MobileWebsiteDialog setItems(String[] s, Callback c) {
        return this;
    }

    MobileWebsiteDialog setMessage(String s) {
        return this;
    }

    MobileWebsiteDialog setNegativeButton(String s, Callback c) {
        return this;
    }

    MobileWebsiteDialog setPositiveButton(String s, Callback c) {
        return this;
    }

    void show() {}
}
