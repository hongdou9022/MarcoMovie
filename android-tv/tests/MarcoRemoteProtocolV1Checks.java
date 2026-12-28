package com.cloud.movie.tv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Pure-JVM verification suite for MarcoMovie Android TV Protocol v1.0 implementation.
 *
 * <p>Covers frozen framing & strict JSON rules (14 cases), pairing URI validation (16 cases),
 * deterministic MarcoMovie session golden fixtures (10 steps + privacy/blocked guards), real
 * TLS 1.2/1.3 loopback server security invariants (pin mismatch 0 frames, 5x failure circuit
 * breaker, single lease busy, dedup/conflict/replay, 12 cmd/s rate limit, single-device revocation
 * isolation, idle timeout), and TvSettingsRegistry / storage isolation wiring.
 */
public final class MarcoRemoteProtocolV1Checks {
    private static int passed;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAIL: " + label);
        }
        passed++;
    }

    private static String lan4(int a, int b, int c, int d) {
        return a + "." + b + "." + c + "." + d;
    }

    public static void main(String[] args) throws Exception {
        testFramingAndStrictJson();
        testPairingUriVectors();
        testMarcoMovieSessionFixtures();
        testCertAndFileFallback();
        testRealTlsServerLoopback();
        testSettingsAndIsolationWiring();
        System.out.println("PASS MarcoRemoteProtocolV1Checks (" + passed + " checks)");
    }

    private static void testFramingAndStrictJson() throws Exception {
        // 1. Valid minimal object
        byte[] empty = frameOf("{}");
        check(MarcoRemoteCodec.decodeFrameBytes(empty).isEmpty(), "framing: valid_empty_object");

        // 2. Valid UTF-8 + CJK + emoji
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("v", Integer.valueOf(1));
        msg.put("query", "流浪地球2 🚀");
        byte[] encoded = MarcoRemoteCodec.encodeFrame(msg);
        Map<String, Object> decoded = MarcoRemoteCodec.decodeFrameBytes(encoded);
        check("流浪地球2 🚀".equals(decoded.get("query")), "framing: valid_utf8_cjk_emoji");

        // 3. Length 0 rejected
        expectFrameError(new byte[] {0, 0, 0, 0}, "frame_length_out_of_range", "len_0");
        // 4. Length 1 rejected
        expectFrameError(new byte[] {0, 0, 0, 1, '{'}, "frame_length_out_of_range", "len_1");
        // 5. Length 16385 rejected
        byte[] tooBig = new byte[4 + 16385];
        tooBig[2] = (byte) ((16385 >>> 8) & 0xff);
        tooBig[3] = (byte) (16385 & 0xff);
        expectFrameError(tooBig, "frame_length_out_of_range", "len_16385");
        // 6. Truncated frame rejected
        expectFrameError(new byte[] {0, 0, 0, 10, '{', '}'}, "truncated_frame", "truncated");
        // 7. Invalid UTF-8 rejected
        byte[] badUtf8 = new byte[] {0, 0, 0, 6, '{', '"', 'a', '"', (byte) 0xff, '}'};
        expectFrameError(badUtf8, "invalid_utf8", "invalid_utf8");
        // 8. Top-level array rejected
        expectFrameError(frameOf("[1,2,3]"), "top_level_not_object", "top_level_array");
        // 9. Top-level duplicate key rejected
        expectFrameError(frameOf("{\"a\":1,\"a\":2}"), "duplicate_key", "dup_key_top");
        // 10. Nested duplicate key rejected
        expectFrameError(frameOf("{\"x\":{\"k\":1,\"k\":2}}"), "duplicate_key", "dup_key_nested");
        // 11. Depth 8 accepted
        String d8 = "{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{\"f\":{\"g\":{\"h\":1}}}}}}}}";
        check(MarcoRemoteCodec.decodeFrameBytes(frameOf(d8)) != null, "framing: depth_8_valid");
        // 12. Depth 9 rejected
        String d9 = "{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{\"f\":{\"g\":{\"h\":{\"i\":1}}}}}}}}}";
        expectFrameError(frameOf(d9), "depth_limit_exceeded", "depth_9_rejected");
        // 13. Non-finite NaN / Infinity rejected
        expectFrameError(frameOf("{\"x\":NaN}"), "invalid_json", "nan_rejected");
        expectFrameError(frameOf("{\"x\":Infinity}"), "invalid_json", "inf_rejected");
        // 14. Unescaped control character rejected
        expectFrameError(frameOf("{\"a\":\"x\ny\"}"), "invalid_json", "control_char_rejected");
    }

    private static byte[] frameOf(String utf8) {
        byte[] body = utf8.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[4 + body.length];
        out[0] = (byte) ((body.length >>> 24) & 0xff);
        out[1] = (byte) ((body.length >>> 16) & 0xff);
        out[2] = (byte) ((body.length >>> 8) & 0xff);
        out[3] = (byte) (body.length & 0xff);
        System.arraycopy(body, 0, out, 4, body.length);
        return out;
    }

    private static void expectFrameError(byte[] data, String expectedCode, String label) {
        try {
            MarcoRemoteCodec.decodeFrameBytes(data);
            throw new AssertionError("FAIL expected " + expectedCode + " for " + label);
        } catch (MarcoRemoteCodec.ProtocolException e) {
            check(expectedCode.equals(e.code), "framing " + label + " got " + e.code);
        }
    }

    private static void testPairingUriVectors() throws Exception {
        String devId = "550e8400-e29b-41d4-a716-446655440000";
        String fp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String ticket = "_-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcde";
        String lan = lan4(192, 168, 1, 24);
        String linkLocal = lan4(169, 254, 12, 34);
        String pub4 = lan4(8, 8, 8, 8);

        // 1. Valid IPv4 RFC1918
        String u1 =
                MarcoRemoteCodec.buildPairingUri(
                        devId, "marcomovie", lan, 19528, fp, ticket, false);
        MarcoRemoteCodec.PairingUri p1 = MarcoRemoteCodec.parsePairingUri(u1, false);
        check("marcomovie".equals(p1.app) && p1.port == 19528, "uri: valid_marcomovie_rfc1918");

        // 2. Valid IPv6 ULA
        String u2 =
                MarcoRemoteCodec.buildPairingUri(
                        devId, "marcomovie", "fd12:3456:789a::1", 8443, fp, ticket, false);
        check(
                MarcoRemoteCodec.parsePairingUri(u2, false).port == 8443,
                "uri: valid_marcomovie_ipv6_ula");

        // 3. Valid IPv4 link-local
        String u3 =
                MarcoRemoteCodec.buildPairingUri(
                        devId, "marcotv", linkLocal, 19527, fp, ticket, false);
        check(
                MarcoRemoteCodec.parsePairingUri(u3, false).app.equals("marcotv"),
                "uri: valid_link_local");

        // 4. Loopback rejected in prod, allowed in loopback mode
        String uLoop =
                "marco-remote://pair/v1?deviceId="
                        + devId
                        + "&app=marcomovie&host=127.0.0.1&port=19528&fp="
                        + fp
                        + "&ticket="
                        + ticket;
        expectUriError(uLoop, false, "invalid_host", "loopback_disallowed_prod");
        check(
                MarcoRemoteCodec.parsePairingUri(uLoop, true).port == 19528,
                "uri: loopback_allowed_test");

        // 5..16 Negative URI vectors
        expectUriError(u1.replace("marco-remote://", "http://"), false, "invalid_scheme", "scheme");
        expectUriError(
                "marco-remote://pair/v1?deviceId="
                        + devId
                        + "&app=marcomovie&host="
                        + lan
                        + "&port=19528&fp="
                        + fp,
                false,
                "missing_param",
                "missing_ticket");
        expectUriError(u1 + "&extra=1", false, "unknown_param", "unknown_param");
        expectUriError(u1 + "&app=marcomovie", false, "duplicate_param", "duplicate_param");
        expectUriError(u1.replace(lan, pub4), false, "invalid_host", "public_ipv4");
        expectUriError(u1.replace(lan, "2001:4860:4860::8888"), false, "invalid_host", "public_v6");
        expectUriError(u1.replace(lan, "tv.local"), false, "invalid_host", "hostname");
        expectUriError(u1.replace("port=19528", "port=0"), false, "invalid_port", "port_zero");
        expectUriError(u1.replace("port=19528", "port=08443"), false, "invalid_port", "port_lead0");
        expectUriError(
                u1.replace(fp, fp.toUpperCase(java.util.Locale.US)),
                false,
                "invalid_fp",
                "fp_upper");
        expectUriError(u1.replace(ticket, "shortticket"), false, "invalid_ticket", "ticket_short");
        expectUriError(u1 + "#frag", false, "invalid_uri", "fragment");
        expectUriError(u1.replace("pair/v1", "user@pair/v1"), false, "invalid_uri", "userinfo");
        StringBuilder longUri = new StringBuilder(u1);
        while (longUri.length() <= 512) longUri.append('a');
        expectUriError(longUri.toString(), false, "invalid_uri", "uri_too_long");
    }

    private static void expectUriError(
            String uri, boolean allowLoopback, String expectedCode, String label) {
        try {
            MarcoRemoteCodec.parsePairingUri(uri, allowLoopback);
            throw new AssertionError("FAIL expected " + expectedCode + " for " + label);
        } catch (MarcoRemoteCodec.ProtocolException e) {
            check(expectedCode.equals(e.code), "uri " + label + " got " + e.code);
        }
    }

    @SuppressWarnings("unchecked")
    private static void testMarcoMovieSessionFixtures() {
        Map<String, Object> initPrompt = new LinkedHashMap<String, Object>();
        initPrompt.put("kind", "search");
        initPrompt.put("title", "全局搜索");
        initPrompt.put("hint", "输入片名、演员或拼音首字母");
        initPrompt.put("initialValue", "");
        initPrompt.put("maxChars", Integer.valueOf(80));
        initPrompt.put("allowSubmit", Boolean.TRUE);

        Map<String, Object> initMedia = new LinkedHashMap<String, Object>();
        initMedia.put("title", "Demo Series");
        initMedia.put("playing", Boolean.FALSE);
        initMedia.put("positionMs", Integer.valueOf(12000));
        initMedia.put("durationMs", Integer.valueOf(2700000));
        initMedia.put("speed", Double.valueOf(1.0));
        initMedia.put("episodeIndex", Integer.valueOf(0));
        initMedia.put("episodeCount", Integer.valueOf(12));
        initMedia.put("channelIndex", Integer.valueOf(0));
        initMedia.put("channelCount", Integer.valueOf(8));

        Map<String, Object> init = new LinkedHashMap<String, Object>();
        init.put("surface", "search");
        init.put("focusRevision", Integer.valueOf(1));
        init.put("layoutRevision", Integer.valueOf(1));
        init.put("stateRevision", Integer.valueOf(1));
        init.put("inputPrompt", initPrompt);
        init.put("mediaState", initMedia);

        MarcoRemoteMovieModel model = new MarcoRemoteMovieModel(init);
        long dl = MarcoRemoteServer.monotonicMs() + 5000L;

        // Step 1: search_commit_chinese_and_emoji
        Map<String, Object> p1 = new LinkedHashMap<String, Object>();
        p1.put("query", "流浪地球2 🚀");
        p1.put("autoSearch", Boolean.TRUE);
        p1.put("expectedFocusRevision", Integer.valueOf(1));
        Map<String, Object> r1 = model.execute("media.searchCommit", p1, dl);
        check("applied".equals(r1.get("result")), "fixture 1 result");
        check(Integer.valueOf(2).equals(r1.get("focusRevision")), "fixture 1 focusRevision");
        check(
                "流浪地球2 🚀".equals(((Map<String, Object>) r1.get("data")).get("lastSearchQuery")),
                "fixture 1 query");

        // Step 2: text_commit_with_password_prompt_redacts_initial_value
        Map<String, Object> pwPrompt = new LinkedHashMap<String, Object>();
        pwPrompt.put("kind", "password");
        pwPrompt.put("title", "网盘访问密码");
        pwPrompt.put("hint", "请输入提取码");
        pwPrompt.put("initialValue", "SHOULD_NEVER_LEAK");
        pwPrompt.put("maxChars", Integer.valueOf(32));
        pwPrompt.put("allowSubmit", Boolean.TRUE);
        Map<String, Object> ev2 = new LinkedHashMap<String, Object>();
        ev2.put("kind", "set_input_prompt");
        ev2.put("surface", "input");
        ev2.put("prompt", pwPrompt);
        model.injectEvent(ev2);
        Map<String, Object> promptSnap = model.getInputPromptSnapshot();
        check(
                "".equals(promptSnap.get("initialValue")),
                "fixture 2 password initialValue redacted");
        Map<String, Object> p2 = new LinkedHashMap<String, Object>();
        p2.put("text", "aB34");
        p2.put("submit", Boolean.TRUE);
        p2.put("expectedFocusRevision", Integer.valueOf(3));
        Map<String, Object> r2 = model.execute("text.commit", p2, dl);
        check("applied".equals(r2.get("result")), "fixture 2 result");
        check(Integer.valueOf(4).equals(r2.get("focusRevision")), "fixture 2 focusRevision");
        check(
                "aB34".equals(((Map<String, Object>) r2.get("data")).get("lastCommittedText")),
                "fixture 2 text");

        // Step 3: media_command_rejected_outside_player_surface
        Map<String, Object> p3 = new LinkedHashMap<String, Object>();
        p3.put("op", "play");
        Map<String, Object> r3 = model.execute("media.command", p3, dl);
        check("rejected".equals(r3.get("result")), "fixture 3 rejected");
        check("unsupported_surface".equals(r3.get("errorCode")), "fixture 3 unsupported_surface");

        // Step 4: switch_to_player_and_toggle_play
        Map<String, Object> ev4 = new LinkedHashMap<String, Object>();
        ev4.put("kind", "set_surface");
        ev4.put("surface", "player");
        model.injectEvent(ev4);
        Map<String, Object> p4 = new LinkedHashMap<String, Object>();
        p4.put("op", "toggle");
        Map<String, Object> r4 = model.execute("media.command", p4, dl);
        check("applied".equals(r4.get("result")), "fixture 4 applied");
        check(
                Boolean.TRUE.equals(((Map<String, Object>) r4.get("data")).get("playing")),
                "fixture 4 playing true");

        // Step 5: seek_to_valid_position
        Map<String, Object> p5 = new LinkedHashMap<String, Object>();
        p5.put("op", "seekTo");
        p5.put("value", Integer.valueOf(95000));
        Map<String, Object> r5 = model.execute("media.command", p5, dl);
        check("applied".equals(r5.get("result")), "fixture 5 applied");
        check(
                Integer.valueOf(95000)
                        .equals(((Map<String, Object>) r5.get("data")).get("positionMs")),
                "fixture 5 positionMs");

        // Step 6: set_speed_out_of_range_rejected
        Map<String, Object> p6 = new LinkedHashMap<String, Object>();
        p6.put("op", "setSpeed");
        p6.put("value", Double.valueOf(8.0));
        Map<String, Object> r6 = model.execute("media.command", p6, dl);
        check("rejected".equals(r6.get("result")), "fixture 6 rejected");
        check("invalid_payload".equals(r6.get("errorCode")), "fixture 6 invalid_payload");

        // Step 7: set_speed_valid
        Map<String, Object> p7 = new LinkedHashMap<String, Object>();
        p7.put("op", "setSpeed");
        p7.put("value", Double.valueOf(1.5));
        Map<String, Object> r7 = model.execute("media.command", p7, dl);
        check("applied".equals(r7.get("result")), "fixture 7 applied");
        check(
                Double.valueOf(1.5).equals(((Map<String, Object>) r7.get("data")).get("speed")),
                "fixture 7 speed 1.5");

        // Step 8: select_episode_matching_state_revision
        Map<String, Object> p8 = new LinkedHashMap<String, Object>();
        p8.put("episodeIndex", Integer.valueOf(4));
        p8.put("expectedStateRevision", Integer.valueOf(8));
        Map<String, Object> r8 = model.execute("media.selectEpisode", p8, dl);
        check("applied".equals(r8.get("result")), "fixture 8 applied");
        check(Integer.valueOf(9).equals(r8.get("stateRevision")), "fixture 8 stateRevision 9");
        check(
                Integer.valueOf(4)
                        .equals(((Map<String, Object>) r8.get("data")).get("episodeIndex")),
                "fixture 8 episodeIndex 4");

        // Step 9: switch_to_live_and_next_channel
        Map<String, Object> ev9 = new LinkedHashMap<String, Object>();
        ev9.put("kind", "set_surface");
        ev9.put("surface", "live");
        model.injectEvent(ev9);
        Map<String, Object> p9 = new LinkedHashMap<String, Object>();
        p9.put("delta", Integer.valueOf(1));
        p9.put("expectedStateRevision", Integer.valueOf(10));
        Map<String, Object> r9 = model.execute("media.switchChannel", p9, dl);
        check("applied".equals(r9.get("result")), "fixture 9 applied");
        check(Integer.valueOf(11).equals(r9.get("stateRevision")), "fixture 9 stateRevision 11");
        check(
                Integer.valueOf(1)
                        .equals(((Map<String, Object>) r9.get("data")).get("channelIndex")),
                "fixture 9 channelIndex 1");

        // Step 10: switch_channel_stale_state_rejected
        Map<String, Object> p10 = new LinkedHashMap<String, Object>();
        p10.put("delta", Integer.valueOf(1));
        p10.put("expectedStateRevision", Integer.valueOf(10));
        Map<String, Object> r10 = model.execute("media.switchChannel", p10, dl);
        check("rejected".equals(r10.get("result")), "fixture 10 rejected");
        check("stale_state".equals(r10.get("errorCode")), "fixture 10 stale_state");
        check(
                Integer.valueOf(1)
                        .equals(((Map<String, Object>) r10.get("data")).get("channelIndex")),
                "fixture 10 unchanged channelIndex");

        // Extra guards: pin redaction, tv.* unsupported_capability, blocked surface
        Map<String, Object> pinPrompt =
                MarcoRemoteMovieModel.sanitizeInputPrompt("pin", "PIN", "", "9876", 4, true, 5);
        check("".equals(pinPrompt.get("initialValue")), "guard: pin initialValue redacted");
        Map<String, Object> tvRes =
                model.execute("tv.focus.snapshot", new LinkedHashMap<String, Object>(), dl);
        check(
                "unsupported_capability".equals(tvRes.get("errorCode")),
                "guard: tv.* unsupported_capability");
        Map<String, Object> evBlock = new LinkedHashMap<String, Object>();
        evBlock.put("kind", "set_surface");
        evBlock.put("surface", "blocked");
        model.injectEvent(evBlock);
        Map<String, Object> blockRes =
                model.execute("media.snapshot", new LinkedHashMap<String, Object>(), dl);
        check(
                "unsupported_surface".equals(blockRes.get("errorCode")),
                "guard: blocked rejects media.snapshot");
    }

    private static void testCertAndFileFallback() throws Exception {
        File tmpDir = Files.createTempDirectory("marco-remote-cert-").toFile();
        try {
            File ks = new File(tmpDir, "identity.p12");
            char[] pw = "test-passphrase-1234".toCharArray();
            MarcoRemoteCert.Identity id1 =
                    MarcoRemoteCert.loadOrCreateFileIdentity(ks, pw, "MarcoMovie-Test");
            MarcoRemoteCert.Identity id2 =
                    MarcoRemoteCert.loadOrCreateFileIdentity(ks, pw, "MarcoMovie-Test");
            check(
                    id1.fingerprintSha256.equals(id2.fingerprintSha256),
                    "cert: PKCS12 reload keeps identical SHA-256 fingerprint");
            check(MarcoRemoteCodec.isValidFp(id1.fingerprintSha256), "cert: valid 64-hex fp");
        } finally {
            for (File f : tmpDir.listFiles()) f.delete();
            tmpDir.delete();
        }
    }

    @SuppressWarnings("unchecked")
    private static void testRealTlsServerLoopback() throws Exception {
        MarcoRemoteCert.Identity id = MarcoRemoteCert.createEphemeral("MarcoMovie-Loopback");
        MarcoRemoteMovieModel model = new MarcoRemoteMovieModel();
        MarcoRemoteServer.InMemoryCredentialStore store =
                new MarcoRemoteServer.InMemoryCredentialStore();
        final AtomicBoolean approve = new AtomicBoolean(true);

        MarcoRemoteServer server =
                new MarcoRemoteServer(
                        "550e8400-e29b-41d4-a716-446655440000",
                        "marcomovie",
                        "0.7.19",
                        "android-tv",
                        id,
                        model,
                        store,
                        new MarcoRemoteServer.ApprovalCallback() {
                            @Override
                            public boolean requestApproval(
                                    String clientId, String clientName, int timeoutMs) {
                                return approve.get();
                            }
                        },
                        null,
                        1500, // short idle timeout for watchdog verification
                        500,
                        120000,
                        5000);
        server.start(InetAddress.getByName("127.0.0.1"), 0);
        try {
            int port = server.getPort();
            String fp = server.getFingerprintSha256();

            // 1. Pin mismatch disconnects before any business frame reaches server
            String wrongFp = (fp.charAt(0) == '0' ? '1' : '0') + fp.substring(1);
            boolean pinFailed = false;
            try {
                connectPinned("127.0.0.1", port, wrongFp).close();
            } catch (SecurityException expected) {
                pinFailed = true;
            }
            check(pinFailed, "tls: pin_mismatch detected locally");
            check(
                    server.getBusinessFramesReceived() == 0,
                    "tls: 0 business frames received on pin_mismatch");

            // 2. 5 wrong tickets trip circuit breaker
            server.openPairWindow("127.0.0.1", true);
            String badTicket = MarcoRemoteCodec.generateToken32b();
            for (int i = 1; i <= 5; i++) {
                SSLSocket s = connectPinned("127.0.0.1", port, fp);
                try {
                    Map<String, Object> req = pairRequestFrame(badTicket, randomUuid(), "Phone");
                    MarcoRemoteCodec.writeFrame(s.getOutputStream(), req);
                    Map<String, Object> resp = MarcoRemoteCodec.readFrame(s.getInputStream());
                    Map<String, Object> rp = (Map<String, Object>) resp.get("payload");
                    String expected = i == 5 ? "rate_limited" : "unauthorized";
                    check(expected.equals(rp.get("errorCode")), "tls: wrong ticket #" + i);
                } finally {
                    s.close();
                }
            }
            check(!server.isPairWindowOpen(), "tls: pair window closed after 5 failures");

            // 3. Pair Client A and Client B cleanly
            String clientA = randomUuid();
            String credA = pairClient(server, port, fp, clientA, "iPhone A");
            String clientB = randomUuid();
            String credB = pairClient(server, port, fp, clientB, "Android B");
            check(server.listPairedClients().size() == 2, "tls: 2 clients paired");
            // Verify plaintext credential is NOT stored
            for (MarcoRemoteServer.PairedClient pc : store.loadPairedClients()) {
                check(!credA.equals(pc.credentialSha256), "tls: credA not plaintext in store");
                check(!credB.equals(pc.credentialSha256), "tls: credB not plaintext in store");
            }

            // 4. Connect Client A -> hello.ack + state.update
            SSLSocket sockA = connectPinned("127.0.0.1", port, fp);
            try {
                MarcoRemoteCodec.writeFrame(
                        sockA.getOutputStream(), authHelloFrame(clientA, credA, "iPhone A", "ios"));
                Map<String, Object> hello = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check("hello.ack".equals(hello.get("type")), "tls: hello.ack received");
                String sid = (String) hello.get("sessionId");
                long epoch = ((Number) hello.get("epoch")).longValue();
                Map<String, Object> state = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check("state.update".equals(state.get("type")), "tls: immediate state.update");

                // 5. Concurrent Client B rejected as busy
                SSLSocket sockB = connectPinned("127.0.0.1", port, fp);
                try {
                    MarcoRemoteCodec.writeFrame(
                            sockB.getOutputStream(),
                            authHelloFrame(clientB, credB, "Android B", "android"));
                    Map<String, Object> rej = MarcoRemoteCodec.readFrame(sockB.getInputStream());
                    Map<String, Object> rp = (Map<String, Object>) rej.get("payload");
                    check("busy".equals(rp.get("errorCode")), "tls: concurrent client busy");
                } finally {
                    sockB.close();
                }

                // 6. Ping / pong
                Map<String, Object> pingPayload = new LinkedHashMap<String, Object>();
                pingPayload.put("clientMonoMs", Integer.valueOf(12345));
                MarcoRemoteCodec.writeFrame(
                        sockA.getOutputStream(),
                        cmdFrame(sid, epoch, "2", null, "ping", pingPayload));
                Map<String, Object> pong = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check("pong".equals(pong.get("type")), "tls: pong received");

                // 7. Dedup idempotency, conflict_id, and replay
                String cid3 = randomUuid();
                Map<String, Object> snapFrame =
                        cmdFrame(
                                sid,
                                epoch,
                                "3",
                                cid3,
                                "media.snapshot",
                                new LinkedHashMap<String, Object>());
                MarcoRemoteCodec.writeFrame(sockA.getOutputStream(), snapFrame);
                Map<String, Object> ack3a = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check(
                        "applied"
                                .equals(((Map<String, Object>) ack3a.get("payload")).get("result")),
                        "tls: media.snapshot applied");
                // Identical retry -> cached ack
                MarcoRemoteCodec.writeFrame(sockA.getOutputStream(), snapFrame);
                Map<String, Object> ack3b = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check(
                        "applied"
                                .equals(((Map<String, Object>) ack3b.get("payload")).get("result")),
                        "tls: idempotent dedup retry");
                // Same commandId with different payload -> conflict_id
                Map<String, Object> stepPayload = new LinkedHashMap<String, Object>();
                stepPayload.put("dir", "right");
                MarcoRemoteCodec.writeFrame(
                        sockA.getOutputStream(),
                        cmdFrame(sid, epoch, "4", cid3, "nav.step", stepPayload));
                Map<String, Object> conflict = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check(
                        "conflict_id"
                                .equals(
                                        ((Map<String, Object>) conflict.get("payload"))
                                                .get("errorCode")),
                        "tls: conflict_id detected");
                // Old seq with new commandId -> replay
                MarcoRemoteCodec.writeFrame(
                        sockA.getOutputStream(),
                        cmdFrame(sid, epoch, "3", randomUuid(), "nav.step", stepPayload));
                Map<String, Object> replay = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                check(
                        "replay"
                                .equals(
                                        ((Map<String, Object>) replay.get("payload"))
                                                .get("errorCode")),
                        "tls: replay detected");

                // 8. Rate limiter (12 cmd/s; seq 3 already used 1 slot -> next 11 pass, 12th hits
                // rate_limited)
                int seqNum = 4;
                boolean hitLimit = false;
                for (int k = 0; k < 14; k++) {
                    MarcoRemoteCodec.writeFrame(
                            sockA.getOutputStream(),
                            cmdFrame(
                                    sid,
                                    epoch,
                                    String.valueOf(seqNum++),
                                    randomUuid(),
                                    "media.snapshot",
                                    new LinkedHashMap<String, Object>()));
                    Map<String, Object> a = MarcoRemoteCodec.readFrame(sockA.getInputStream());
                    if ("rate_limited"
                            .equals(((Map<String, Object>) a.get("payload")).get("errorCode"))) {
                        hitLimit = true;
                        break;
                    }
                }
                check(hitLimit, "tls: 12 cmd/s rate_limited enforced");

                // 9. Single-device revoke drops Client A while keeping Client B valid
                check(server.revokeClient(clientA), "tls: revoke clientA succeeded");
                // Reconnecting clientA must return credential_revoked
                SSLSocket sockARetry = connectPinned("127.0.0.1", port, fp);
                try {
                    MarcoRemoteCodec.writeFrame(
                            sockARetry.getOutputStream(),
                            authHelloFrame(clientA, credA, "iPhone A", "ios"));
                    Map<String, Object> revResp =
                            MarcoRemoteCodec.readFrame(sockARetry.getInputStream());
                    check(
                            "credential_revoked"
                                    .equals(
                                            ((Map<String, Object>) revResp.get("payload"))
                                                    .get("errorCode")),
                            "tls: revoked clientA gets credential_revoked");
                } finally {
                    sockARetry.close();
                }
            } finally {
                sockA.close();
            }

            // Client B still works AND idle watchdog closes it after 1.5s
            SSLSocket sockB2 = connectPinned("127.0.0.1", port, fp);
            try {
                MarcoRemoteCodec.writeFrame(
                        sockB2.getOutputStream(),
                        authHelloFrame(clientB, credB, "Android B", "android"));
                Map<String, Object> helloB = MarcoRemoteCodec.readFrame(sockB2.getInputStream());
                check(
                        "hello.ack".equals(helloB.get("type")),
                        "tls: clientB unaffected by A revoke");
                MarcoRemoteCodec.readFrame(sockB2.getInputStream()); // state.update
                sockB2.setSoTimeout(3500);
                int eof = sockB2.getInputStream().read();
                check(eof < 0, "tls: idle timeout watchdog closed inactive session");
            } finally {
                sockB2.close();
            }
        } finally {
            server.stop();
        }
    }

    @SuppressWarnings("unchecked")
    static String pairClient(
            MarcoRemoteServer server, int port, String fp, String clientId, String clientName)
            throws Exception {
        MarcoRemoteServer.PairWindowInfo win = server.openPairWindow("127.0.0.1", true);
        SSLSocket s = connectPinned("127.0.0.1", port, fp);
        try {
            MarcoRemoteCodec.writeFrame(
                    s.getOutputStream(), pairRequestFrame(win.ticket, clientId, clientName));
            Map<String, Object> resp = MarcoRemoteCodec.readFrame(s.getInputStream());
            check("pair.approved".equals(resp.get("type")), "tls: pair.approved for " + clientName);
            Map<String, Object> p = (Map<String, Object>) resp.get("payload");
            return (String) p.get("clientCredential");
        } finally {
            s.close();
        }
    }

    static SSLSocket connectPinned(String host, int port, String expectedFp) throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(
                null,
                new TrustManager[] {
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] c, String a) {}

                        @Override
                        public void checkServerTrusted(X509Certificate[] c, String a) {}

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }
                },
                new SecureRandom());
        SSLSocket sock = (SSLSocket) ctx.getSocketFactory().createSocket(host, port);
        sock.setSoTimeout(5000);
        sock.startHandshake();
        X509Certificate leaf = (X509Certificate) sock.getSession().getPeerCertificates()[0];
        String actualFp = MarcoRemoteCert.sha256Fingerprint(leaf);
        if (!MarcoRemoteCodec.constantTimeEquals(expectedFp, actualFp)) {
            sock.close();
            throw new SecurityException("pin_mismatch");
        }
        return sock;
    }

    private static Map<String, Object> pairRequestFrame(
            String ticket, String clientId, String clientName) {
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("ticket", ticket);
        p.put("clientId", clientId);
        p.put("clientName", clientName);
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("v", Integer.valueOf(1));
        f.put("seq", "1");
        f.put("type", "pair.request");
        f.put("payload", p);
        return f;
    }

    static Map<String, Object> authHelloFrame(
            String clientId, String cred, String clientName, String platform) {
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("clientId", clientId);
        p.put("clientCredential", cred);
        p.put("clientName", clientName);
        p.put("clientPlatform", platform);
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("v", Integer.valueOf(1));
        f.put("seq", "1");
        f.put("type", "auth.hello");
        f.put("payload", p);
        return f;
    }

    private static Map<String, Object> cmdFrame(
            String sessionId,
            long epoch,
            String seq,
            String commandId,
            String type,
            Map<String, Object> payload) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("v", Integer.valueOf(1));
        f.put("sessionId", sessionId);
        f.put("epoch", Long.valueOf(epoch));
        f.put("seq", seq);
        if (commandId != null) {
            f.put("commandId", commandId);
        }
        f.put("type", type);
        f.put("payload", payload);
        return f;
    }

    private static String randomUuid() {
        return UUID.randomUUID().toString().toLowerCase(java.util.Locale.US);
    }

    private static void testSettingsAndIsolationWiring() throws Exception {
        Path tvSrcDir = Paths.get("android-tv/src/main/java/com/cloud/movie/tv");
        String regSrc =
                new String(
                        Files.readAllBytes(tvSrcDir.resolve("TvSettingsRegistry.java")),
                        StandardCharsets.UTF_8);
        check(
                regSrc.contains("\"settings-marco-remote\""),
                "wiring: settings-marco-remote registered in TvSettingsRegistry");
        String settingsSrc =
                new String(
                        Files.readAllBytes(tvSrcDir.resolve("SettingsScreen.java")),
                        StandardCharsets.UTF_8);
        check(
                settingsSrc.contains("\"settings-marco-remote\"")
                        && settingsSrc.contains("a.marcoRemote.show()"),
                "wiring: SettingsScreen wires MarcoRemote entry");

        List<String> newFiles =
                Arrays.asList(
                        "MarcoRemoteCodec.java",
                        "MarcoRemoteCert.java",
                        "MarcoRemoteServer.java",
                        "MarcoRemoteMovieModel.java",
                        "MarcoRemoteMovieAdapter.java",
                        "MarcoRemotePairingDialog.java",
                        "TvPairNotes.java",
                        "MarcoRemoteManager.java");
        for (String name : newFiles) {
            String src =
                    new String(Files.readAllBytes(tvSrcDir.resolve(name)), StandardCharsets.UTF_8);
            check(
                    !src.contains("import java.util.function."),
                    "api23: no java.util.function import in " + name);
            check(
                    !src.contains("import java.util.stream."),
                    "api23: no java.util.stream import in " + name);
            check(
                    !src.contains("import java.util.Base64") && !src.contains("Base64.get"),
                    "api23: no java.util.Base64 usage in " + name);
        }

        String mgrSrc =
                new String(
                        Files.readAllBytes(tvSrcDir.resolve("MarcoRemoteManager.java")),
                        StandardCharsets.UTF_8);
        check(
                mgrSrc.contains("PREFS_FILE = \"marco_remote_v1\""),
                "isolation: isolated marco_remote_v1 prefs file");
        check(!mgrSrc.contains("Prefs.FILE"), "isolation: manager does not write to Prefs.FILE");

        String adapterSrc =
                new String(
                        Files.readAllBytes(tvSrcDir.resolve("MarcoRemoteMovieAdapter.java")),
                        StandardCharsets.UTF_8);
        check(
                !adapterSrc.contains("PrivacySpace.")
                        && adapterSrc.contains("isPairingOrApprovalDialogShowing()"),
                "security: adapter protects pairing and has no hidden unlock");
        check(
                adapterSrc.contains("MarcoRemoteMovieModel.sanitizeInputPrompt("),
                "security: adapter uses hard redaction helper");
    }
}
