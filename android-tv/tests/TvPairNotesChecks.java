package com.cloud.movie.tv;

import static com.cloud.movie.tv.MarcoRemoteProtocolV1Checks.authHelloFrame;
import static com.cloud.movie.tv.MarcoRemoteProtocolV1Checks.connectPinned;
import static com.cloud.movie.tv.MarcoRemoteProtocolV1Checks.pairClient;

import android.content.SharedPreferences;
import com.cloud.movie.tv.MarcoRemoteServer.PairedClient;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLSocket;
import org.json.JSONArray;
import org.json.JSONObject;

/** Three separate JVMs share only fixture preferences. All credentials are ephemeral. */
public final class TvPairNotesChecks implements MarcoRemoteServer.CommandHandler {
    static final String A = "00000000-0000-4000-8000-000000111111";
    static final String B = "00000000-0000-4000-8000-000000222222";
    final MainActivity a;
    final MarcoRemoteManager manager;
    final CloudTvTvStation station;
    int checks;

    TvPairNotesChecks(Path work) throws Exception {
        a = new MainActivity(work);
        station = a.station;
        manager = new MarcoRemoteManager(a);
    }

    public Map<String, Object> getStatePayload() {
        return Collections.emptyMap();
    }

    public Map<String, Object> execute(String type, Map<String, Object> data, long deadline) {
        throw new AssertionError("unexpected remote command");
    }

    public void clientRevoked(String id) {
        CloudTvLanBridge.revoke(a, id);
    }

    void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
        checks++;
    }

    void start() throws Exception {
        manager.server =
                new MarcoRemoteServer(
                        "00000000-0000-4000-8000-000000333333",
                        "marcomovie",
                        "test",
                        "android-tv",
                        MarcoRemoteCert.createEphemeral("CT76"),
                        this,
                        manager.credentialStore,
                        (id, name, timeout) -> true,
                        null,
                        0,
                        0,
                        0,
                        0);
        manager.server.start(InetAddress.getByName("127.0.0.1"), 0);
    }

    String pair(String id) throws Exception {
        MarcoRemoteServer s = manager.server;
        return pairClient(s, s.getPort(), s.getFingerprintSha256(), id, "同名手机");
    }

    SSLSocket connect(String id, String credential, boolean allowed) throws Exception {
        MarcoRemoteServer s = manager.server;
        SSLSocket sock = connectPinned("127.0.0.1", s.getPort(), s.getFingerprintSha256());
        MarcoRemoteCodec.writeFrame(
                sock.getOutputStream(), authHelloFrame(id, credential, "同名手机", "android"));
        String type = (String) MarcoRemoteCodec.readFrame(sock.getInputStream()).get("type");
        check((allowed ? "hello.ack" : "auth.rejected").equals(type), "credential result");
        if (allowed) MarcoRemoteCodec.readFrame(sock.getInputStream());
        return sock;
    }

    String cloud(TvPairNotes notes, String id) {
        return CloudTvLanBridge.phoneLabel(a, notes, station.accountScope(), id);
    }

    void first() throws Exception {
        start();
        pair(A);
        pair(B);
        TvPairNotes n = manager.pairNotes();
        PairedClient one = n.find(A), two = n.find(B);
        check(!n.label(one).equals(n.label(two)), "unlabelled phones distinguishable");
        String grants = a.prefs.getString(MarcoRemoteManager.KEY_CLIENTS_JSON, "");
        check(n.save(one, "  客厅  ") && n.save(two, "书房"), "save two");
        check(n.label(one).equals("111111 · 客厅（同名手机）"), "tail and original");
        check(n.save(one, "家人") && n.read(one).equals("家人"), "edit");
        check(n.save(one, "  \u3000") && n.read(one).isEmpty(), "clear");
        check(n.read(two).equals("书房") && n.label(one).equals("111111 · 同名手机"), "clear isolated");
        check(n.save(one, "妈\n妈\u202e") && n.read(one).equals("妈 妈"), "single line");
        check(
                TvPairNotes.clean("12345678901234567890123😀", 24).length() == 23,
                "no split surrogate");
        a.prefs.fail = true;
        check(!n.save(one, "丢失") && n.read(one).equals("妈 妈"), "failed commit rolled back");
        a.prefs.fail = false;
        check(
                grants.equals(a.prefs.getString(MarcoRemoteManager.KEY_CLIENTS_JSON, "")),
                "unchanged grants");
        check(station.calls.isEmpty() && a.links.getAll().isEmpty(), "no network or link mutation");
        check(!cloud(n, A).contains("妈 妈"), "unlinked cloud row uses tail only");
        CloudTvLanBridge.issue(a, A, station.service());
        CloudTvLanBridge.issue(a, B, station.service());
        check(
                cloud(n, A).equals(n.label(one)) && cloud(n, B).equals(n.label(two)),
                "linked cloud labels");

        String firstScope = station.accountScope();
        a.prefs.during = () -> station.change("one", "other");
        check(!n.save(one, "切换中"), "account switched during commit");
        TvPairNotes other = manager.pairNotes();
        check(!n.save(one, "过期") && n.read(one).isEmpty(), "stale dialog");
        check(other.read(one).isEmpty() && other.save(one, "另一账号"), "other owner");
        check(
                CloudTvLanBridge.phoneLabel(a, other, firstScope, A).equals("手机 · 111111"),
                "stale cloud response does not borrow the new account label");
        station.change("two", "first");
        TvPairNotes site = manager.pairNotes();
        check(site.read(one).isEmpty() && site.save(one, "另一网站"), "other origin");
        station.change("one", "first");
        check(!n.canEdit() && manager.pairNotes().read(one).equals("妈 妈"), "return to first owner");
        a.privateMode = true;
        check(
                !manager.pairNotes().save(one, "私有") && manager.pairNotes().read(one).isEmpty(),
                "blocked scope");
        a.privateMode = false;
        station.change("one", "");
        check(!manager.pairNotes().save(one, "匿名"), "no shared signed-out namespace");
    }

    void offline() throws Exception {
        TvPairNotes n = manager.pairNotes();
        PairedClient one = n.find(A);
        check(n.read(one).equals("妈 妈") && n.read(n.find(B)).equals("书房"), "cold process reload");
        station.offline = true;
        // Revoke in the middle of the preference commit with the LAN listener stopped.
        a.prefs.during = () -> manager.revokeClient(A);
        check(!n.save(one, "不应复活") && n.find(A) == null, "revocation wins");
        check(!n.save(one, "旧弹窗") && n.read(one).isEmpty(), "retired grant cannot write");
        check(
                a.cancels == 1 && CloudTvLanBridge.hasPending(a, station.gen),
                "queued and push cancelled");
        try {
            CloudTvLanBridge.flush(a, station.gen);
            throw new AssertionError("offline flush succeeded");
        } catch (IOException expected) {
            check(CloudTvLanBridge.hasPending(a, station.gen), "offline retry retained");
        }
        check(
                !a.prefs.getAll().toString().contains("另一") && n.read(n.find(B)).equals("书房"),
                "all owners of A removed, B kept");
        check(cloud(n, A).equals("手机 · 111111"), "no stale cloud alias");
    }

    void reconnect() throws Exception {
        check(CloudTvLanBridge.hasPending(a, station.gen), "restart keeps pending revoke");
        station.change("one", "other");
        check(
                CloudTvLanBridge.flush(a, station.gen) && station.calls.isEmpty(),
                "no cross-owner delete");
        start();
        String old = pair(A);
        TvPairNotes n = manager.pairNotes();
        PairedClient prior = n.find(A);
        check(n.read(prior).isEmpty() && n.save(prior, "新账号"), "fresh same ID");
        CloudTvLanBridge.issue(a, A, station.service());
        try (SSLSocket live = connect(A, old, true)) {
            String fresh = pair(A);
            check(live.getInputStream().read() == -1, "same ID pairing terminates previous lease");
            check(
                    !n.paired(prior) && !n.save(prior, "过期") && n.read(n.find(A)).isEmpty(),
                    "new grant");
            check(
                    CloudTvLanBridge.hasPending(a, station.gen),
                    "replacement retires previous cloud link");
            connect(A, old, false).close();
            connect(A, fresh, true).close();
            manager.revokeClient(A);
            connect(A, fresh, false).close();
        }
        check(CloudTvLanBridge.flush(a, station.gen), "new account retry");
        station.change("one", "first");
        check(CloudTvLanBridge.hasPending(a, station.gen), "first owner still pending");
        station.calls.clear();
        pair(A);
        check(
                manager.pairNotes().read(manager.pairNotes().find(A)).isEmpty(),
                "no inherited first note");
        CloudTvLanBridge.issue(a, A, station.service());
        check(
                station.calls.size() == 2
                        && station.calls.get(0).equals("DELETE lan-pairs/" + A)
                        && station.calls.get(1).equals("POST lan-pair-tickets"),
                "delete before relinking");
        check(!CloudTvLanBridge.hasPending(a, station.gen), "retry settled");
        check(cloud(manager.pairNotes(), B).contains("书房"), "B untouched");
        manager.revokeAllClients();
        check(
                manager.listPairedClients().isEmpty()
                        && !a.prefs.getAll().toString().contains("书房"),
                "clear all removes notes");

        // The old JSON has no localPairId. A later pairing with the same ID must not reuse it.
        manager.server.stop();
        manager.server = null;
        JSONObject legacy =
                new JSONObject()
                        .put("clientId", A)
                        .put("clientName", "旧手机")
                        .put("credentialSha256", MarcoRemoteCodec.sha256Hex("fixture"))
                        .put("pairedAtEpochSec", 1);
        a.prefs
                .edit()
                .putString(
                        MarcoRemoteManager.KEY_CLIENTS_JSON, new JSONArray().put(legacy).toString())
                .apply();
        TvPairNotes upgraded = manager.pairNotes();
        check(
                upgraded.save(upgraded.find(A), "旧记录")
                        && upgraded.read(upgraded.find(A)).equals("旧记录"),
                "legacy record readable");
        start();
        pair(A);
        check(upgraded.read(upgraded.find(A)).isEmpty(), "legacy replacement");
        String other = "00000000-0000-4000-9000-000000111111";
        pair(other);
        check(
                !upgraded.label(upgraded.find(A)).equals(upgraded.label(upgraded.find(other))),
                "same name and suffix show different identifiers");
        check(
                upgraded.save(upgraded.find(other), "同尾号")
                        && upgraded.read(upgraded.find(A)).isEmpty(),
                "matching suffix is not an identity");
    }

    public static void main(String[] args) throws Exception {
        TvPairNotesChecks t = new TvPairNotesChecks(Paths.get(args[0]));
        try {
            if (args[1].equals("pair")) t.first();
            else if (args[1].equals("offline")) t.offline();
            else t.reconnect();
            System.out.println("PASS TV pair notes " + args[1] + " (" + t.checks + ")");
        } finally {
            if (t.manager.server != null) t.manager.server.stop();
        }
    }
}

final class MainActivity {
    final CloudTvTvStation station = new CloudTvTvStation();
    final SharedPreferences prefs, links;
    boolean privateMode, foreground = true;
    int cancels;

    MainActivity(Path work) throws Exception {
        prefs = new SharedPreferences(work.resolve("remote"));
        links = new SharedPreferences(work.resolve("links"));
    }

    SharedPreferences getSharedPreferences(String name, int mode) {
        if (name.equals("cloudtv_tv_lan_links")) return links;
        if (name.equals("marco_remote_v1")) return prefs;
        throw new AssertionError(name);
    }

    void runOnUiThread(Runnable job) {
        job.run();
    }

    void toast(String message) {}
}

final class CloudTvTvReceiver {
    static void cancelForPairRevocation(MainActivity a) {
        a.cancels++;
    }
}

final class CloudTvTvStation {
    String site = "one", user = "first";
    int gen = 1;
    boolean offline;
    final List<String> calls = new ArrayList<>();

    static CloudTvTvStation of(MainActivity a) {
        return a.station;
    }

    void change(String origin, String owner) {
        site = origin;
        user = owner;
        gen++;
    }

    long generation() {
        return gen;
    }

    String accountScope() {
        if (user.isEmpty()) throw new IllegalStateException();
        return MarcoRemoteCodec.sha256Hex(site + "\n" + user);
    }

    static String checkedOrigin(String value) {
        return value;
    }

    String service() {
        return site;
    }

    void assertGeneration(long expected) {
        if (gen != expected) throw new IllegalStateException();
    }

    CloudTvTvStation api(long g, String path, String method, JSONObject body, Object unused)
            throws IOException {
        assertGeneration(g);
        if (offline) throw new IOException();
        if (body != null && (body.length() != 1 || !body.has("clientId")))
            throw new AssertionError("extra data");
        calls.add(method + " " + path);
        return this;
    }

    void ok() {}

    JSONObject object() {
        return new JSONObject()
                .put("expiresAt", Long.MAX_VALUE)
                .put("code", "fixture")
                .put("tvId", "fixture");
    }
}
