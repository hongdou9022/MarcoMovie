package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.widget.EditText;
import java.io.File;
import java.math.BigInteger;
import java.net.InetAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.security.auth.x500.X500Principal;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Android TV lifecycle owner for Marco Application Remote Protocol v1.0 in {@code MarcoMovie}.
 *
 * <p>Storage isolation: stores all pairing state exclusively in {@link #PREFS_FILE}
 * ({@code "marco_remote_v1"}) and TLS identity in AndroidKeyStore (with {@code no_backup} PKCS12
 * fallback). Never mixes credentials into {@link Prefs#FILE}, {@code movie-private}, or cloud/local
 * backup payloads.
 */
final class MarcoRemoteManager {
    static final String PREFS_FILE = "marco_remote_v1";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_DEVICE_ID = "device_id";
    static final String KEY_CLIENTS_JSON = "paired_clients_v1";
    static final String KEY_REVOKED_JSON = "revoked_clients_v1";
    static final String KEY_FALLBACK_PW = "fallback_ks_pw";
    static final String KEYSTORE_ALIAS = "marco_remote_v1_identity";
    static final String MDNS_SERVICE_TYPE = "_marco-tv-remote._tcp.";
    static final int PREFERRED_PORT = 19528;

    private final MainActivity a;
    private final SharedPreferences remotePrefs;
    private final MarcoRemoteMovieAdapter adapter;
    private final MarcoRemotePairingDialog dialogs;
    private final PrefsCredentialStore credentialStore;

    private MarcoRemoteCert.Identity identity;
    private MarcoRemoteServer server;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdListener;
    private boolean nsdRegistered;
    private boolean destroyed;

    MarcoRemoteManager(MainActivity activity) {
        this.a = activity;
        this.remotePrefs =
                activity.getApplicationContext()
                        .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
        this.credentialStore = new PrefsCredentialStore(remotePrefs);
        this.adapter = new MarcoRemoteMovieAdapter(activity, this);
        this.dialogs = new MarcoRemotePairingDialog(activity, this);
    }

    boolean isEnabled() {
        return remotePrefs.getBoolean(KEY_ENABLED, true);
    }

    void setEnabled(boolean enabled) {
        remotePrefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
        if (enabled) {
            startIfEnabled();
        } else {
            stopServer();
        }
    }

    boolean isServerRunning() {
        return server != null && server.isRunning();
    }

    int getPort() {
        return server != null ? server.getPort() : 0;
    }

    String getFingerprintSha256() {
        return identity != null ? identity.fingerprintSha256 : "";
    }

    String getActiveClientId() {
        return server != null ? server.getActiveClientId() : null;
    }

    String getActiveClientName() {
        String id = getActiveClientId();
        if (id == null) return null;
        for (MarcoRemoteServer.PairedClient c : listPairedClients()) {
            if (id.equals(c.clientId))
                return TvPairNotes.tail(id) + " · " + TvPairNotes.clean(c.clientName, 64);
        }
        return null;
    }

    TvPairNotes pairNotes() {
        return new TvPairNotes(a, remotePrefs, credentialStore);
    }

    List<MarcoRemoteServer.PairedClient> listPairedClients() {
        if (server != null) return server.listPairedClients();
        return credentialStore.loadPairedClients();
    }

    String settingsSummary() {
        if (!isEnabled()) return "已关闭";
        int count = listPairedClients().size();
        String active = getActiveClientName();
        if (active != null && !active.isEmpty()) {
            return "已连接 " + active + " · 已配对 " + count + " 台";
        }
        return count > 0 ? "已启用 · 已配对 " + count + " 台手机" : "已启用 · 扫码配对手机遥控";
    }

    boolean isPairingOrApprovalDialogShowing() {
        return dialogs.isAnyDialogShowing();
    }

    void show() {
        if (!a.isTvDevice() || destroyed) return;
        dialogs.showDashboard();
    }

    synchronized void startIfEnabled() {
        if (destroyed || !a.isTvDevice() || !isEnabled()) return;
        if (server != null && server.isRunning()) {
            ensureMdnsRegistered();
            return;
        }
        try {
            String deviceId = ensureDeviceId();
            if (identity == null) {
                identity = loadOrCreateIdentity(deviceId);
            }
            String appVersion = resolveAppVersion();
            server =
                    new MarcoRemoteServer(
                            deviceId,
                            "marcomovie",
                            appVersion,
                            "android-tv",
                            identity,
                            adapter,
                            credentialStore,
                            new MarcoRemoteServer.ApprovalCallback() {
                                @Override
                                public boolean requestApproval(
                                        String clientId, String clientName, int timeoutMs) {
                                    return dialogs.requestApprovalBlocking(clientName, timeoutMs);
                                }
                            },
                            new MarcoRemoteServer.SessionListener() {
                                @Override
                                public void onSessionStateChanged(
                                        final boolean connected,
                                        String clientId,
                                        final String clientName) {
                                    a.ui.post(
                                            new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (destroyed || a.isFinishing()) return;
                                                    if (connected) {
                                                        a.toast(
                                                                "手机遥控已连接："
                                                                        + TvPairNotes.tail(clientId)
                                                                        + " · "
                                                                        + TvPairNotes.clean(
                                                                                clientName, 64));
                                                    }
                                                }
                                            });
                                }

                                @Override
                                public void onPairWindowClosed(String reason) {
                                    if ("rate_limited".equals(reason)) {
                                        a.ui.post(
                                                new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (!destroyed && !a.isFinishing()) {
                                                            a.toast("配对失败次数过多，已自动关闭配对窗口");
                                                        }
                                                    }
                                                });
                                    }
                                }

                                @Override
                                public void onPairedClientsChanged(
                                        List<MarcoRemoteServer.PairedClient> clients) {}
                            },
                            MarcoRemoteCodec.DEFAULT_IDLE_TIMEOUT_MS,
                            MarcoRemoteCodec.DEFAULT_HEARTBEAT_MS,
                            MarcoRemoteCodec.DEFAULT_PAIR_WINDOW_MS,
                            28000);
            server.start(InetAddress.getByName("0.0.0.0"), PREFERRED_PORT);
            ensureMdnsRegistered();
        } catch (Throwable e) {
            AppLog.w("MarcoRemote", "start server failed", e);
        }
    }

    synchronized void stopServer() {
        unregisterMdns();
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    MarcoRemoteServer.PairWindowInfo openPairWindow(String hostIp)
            throws MarcoRemoteCodec.ProtocolException {
        MarcoRemoteServer s = server;
        if (s == null || !s.isRunning()) {
            throw new MarcoRemoteCodec.ProtocolException("unauthorized", "server not running");
        }
        return s.openPairWindow(hostIp, false);
    }

    void closePairWindow(String reason) {
        MarcoRemoteServer s = server;
        if (s != null) s.closePairWindow(reason);
    }

    long getPairWindowRemainingMs() {
        MarcoRemoteServer s = server;
        return s != null ? s.getPairWindowRemainingMs() : 0L;
    }

    void revokeClient(String clientId) {
        MarcoRemoteServer s = server;
        if (s != null) {
            s.revokeClient(clientId);
        } else {
            List<MarcoRemoteServer.PairedClient> list = credentialStore.loadPairedClients();
            Set<String> revoked = credentialStore.loadRevokedClientIds();
            List<MarcoRemoteServer.PairedClient> kept =
                    new ArrayList<MarcoRemoteServer.PairedClient>();
            for (MarcoRemoteServer.PairedClient c : list) {
                if (c.clientId.equals(clientId)) {
                    revoked.add(clientId);
                } else {
                    kept.add(c);
                }
            }
            credentialStore.saveState(kept, revoked);
        }
        CloudTvLanBridge.revoke(a, clientId);
    }

    void revokeAllClients() {
        List<MarcoRemoteServer.PairedClient> former = listPairedClients();
        MarcoRemoteServer s = server;
        if (s != null) {
            s.revokeAllClients();
        } else {
            List<MarcoRemoteServer.PairedClient> list = credentialStore.loadPairedClients();
            Set<String> revoked = credentialStore.loadRevokedClientIds();
            for (MarcoRemoteServer.PairedClient c : list) {
                revoked.add(c.clientId);
            }
            credentialStore.saveState(
                    Collections.<MarcoRemoteServer.PairedClient>emptyList(), revoked);
        }
        for (MarcoRemoteServer.PairedClient client : former)
            CloudTvLanBridge.revoke(a, client.clientId);
    }

    void registerActiveInput(
            EditText edit,
            String fieldLabel,
            boolean multiline,
            boolean password,
            boolean numericPin,
            Runnable onSubmitted) {
        if (destroyed || !a.isTvDevice()) return;
        adapter.registerActiveInput(edit, fieldLabel, multiline, password, numericPin, onSubmitted);
    }

    void clearActiveInput(EditText edit) {
        if (destroyed || !a.isTvDevice()) return;
        adapter.clearActiveInput(edit);
    }

    void notifyStateChanged() {
        if (destroyed) return;
        MarcoRemoteServer s = server;
        if (s != null && s.isRunning()) {
            s.pushStateUpdate();
        }
    }

    void onScreenChanged() {
        adapter.noteLocalUiChange(true, true);
        notifyStateChanged();
    }

    void onResume() {
        if (destroyed || !a.isTvDevice()) return;
        if (isEnabled() && a.layoutReady && !isServerRunning()) {
            a.worker.execute(
                    new Runnable() {
                        @Override
                        public void run() {
                            startIfEnabled();
                        }
                    });
        }
        notifyStateChanged();
    }

    void onWindowFocusChanged(boolean hasFocus) {
        if (destroyed || !a.isTvDevice()) return;
        adapter.noteLocalUiChange(true, false);
        notifyStateChanged();
    }

    void onStop() {
        if (destroyed || !a.isTvDevice()) return;
        dialogs.dismissAll();
        MarcoRemoteServer s = server;
        if (s != null) {
            s.closePairWindow("activity_stopped");
            s.dropActiveSession();
        }
        unregisterMdns();
    }

    void onDestroy() {
        destroyed = true;
        dialogs.dismissAll();
        stopServer();
    }

    private String ensureDeviceId() {
        String existing = remotePrefs.getString(KEY_DEVICE_ID, "");
        if (MarcoRemoteCodec.isValidUuid(existing)) {
            return existing;
        }
        String fresh = UUID.randomUUID().toString().toLowerCase(Locale.US);
        remotePrefs.edit().putString(KEY_DEVICE_ID, fresh).apply();
        return fresh;
    }

    private String resolveAppVersion() {
        try {
            android.content.pm.PackageInfo pi =
                    a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                return pi.versionName.trim();
            }
        } catch (Throwable ignored) {
        }
        return "0.7.19";
    }

    private MarcoRemoteCert.Identity loadOrCreateIdentity(String deviceId) throws Exception {
        String cn = "MarcoMovie-" + deviceId.substring(0, 8);
        try {
            MarcoRemoteCert.Identity ksId = loadOrCreateAndroidKeyStoreIdentity(cn);
            if (ksId != null) return ksId;
        } catch (Throwable ignored) {
            // Fall through to app-private no_backup PKCS12 keystore on boxes with broken KeyStore.
        }
        File dir =
                Build.VERSION.SDK_INT >= 21
                        ? a.getApplicationContext().getNoBackupFilesDir()
                        : a.getApplicationContext().getFilesDir();
        File ksFile = new File(dir, "marco_remote_v1.p12");
        String pw = remotePrefs.getString(KEY_FALLBACK_PW, "");
        if (pw.length() < 16) {
            pw = MarcoRemoteCodec.generateToken32b();
            remotePrefs.edit().putString(KEY_FALLBACK_PW, pw).apply();
        }
        return MarcoRemoteCert.loadOrCreateFileIdentity(ksFile, pw.toCharArray(), cn);
    }

    private static MarcoRemoteCert.Identity loadOrCreateAndroidKeyStoreIdentity(String cn)
            throws Exception {
        if (Build.VERSION.SDK_INT < 23) return null;
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(KEYSTORE_ALIAS)) {
            long now = System.currentTimeMillis();
            Date notBefore = new Date(now - 24L * 3600_000L);
            Date notAfter = new Date(now + 3650L * 24L * 3600_000L);
            KeyPairGenerator kpg =
                    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            KeyGenParameterSpec spec =
                    new KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_SIGN)
                            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                            .setDigests(
                                    KeyProperties.DIGEST_SHA256,
                                    KeyProperties.DIGEST_SHA384,
                                    KeyProperties.DIGEST_SHA512,
                                    KeyProperties.DIGEST_NONE)
                            .setCertificateSubject(new X500Principal("CN=" + cn))
                            .setCertificateSerialNumber(BigInteger.valueOf(Math.abs(now) + 1L))
                            .setCertificateNotBefore(notBefore)
                            .setCertificateNotAfter(notAfter)
                            .build();
            kpg.initialize(spec);
            KeyPair kp = kpg.generateKeyPair();
            if (kp == null) return null;
        }
        PrivateKey key = (PrivateKey) ks.getKey(KEYSTORE_ALIAS, null);
        Certificate cert = ks.getCertificate(KEYSTORE_ALIAS);
        if (key == null || !(cert instanceof X509Certificate)) return null;
        X509Certificate x509 = (X509Certificate) cert;
        if (x509.getNotAfter() == null
                || x509.getNotAfter().getTime() < System.currentTimeMillis() + 7L * 86400_000L) {
            ks.deleteEntry(KEYSTORE_ALIAS);
            return loadOrCreateAndroidKeyStoreIdentity(cn);
        }
        // Signing self-test: verify hardware/TEE keystore can actually sign TLS handshakes.
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(key);
        sig.update("marco-remote-self-test".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] out = sig.sign();
        if (out == null || out.length == 0) return null;
        return new MarcoRemoteCert.Identity(key, x509);
    }

    private void ensureMdnsRegistered() {
        MarcoRemoteServer s = server;
        if (s == null || !s.isRunning() || s.getPort() <= 0 || nsdRegistered) return;
        try {
            NsdManager mgr =
                    (NsdManager) a.getApplicationContext().getSystemService(Context.NSD_SERVICE);
            if (mgr == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("MarcoMovie-" + s.getDeviceId().substring(0, 8));
            info.setServiceType(MDNS_SERVICE_TYPE);
            info.setPort(s.getPort());
            if (Build.VERSION.SDK_INT >= 21) {
                info.setAttribute("v", "1");
                info.setAttribute("app", "marcomovie");
                info.setAttribute("deviceId", s.getDeviceId());
                info.setAttribute("fp", getFingerprintSha256());
                info.setAttribute("name", "Marco Movie");
            }
            NsdManager.RegistrationListener regListener =
                    new NsdManager.RegistrationListener() {
                        @Override
                        public void onServiceRegistered(NsdServiceInfo serviceInfo) {}

                        @Override
                        public void onRegistrationFailed(
                                NsdServiceInfo serviceInfo, int errorCode) {
                            nsdRegistered = false;
                        }

                        @Override
                        public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
                            nsdRegistered = false;
                        }

                        @Override
                        public void onUnregistrationFailed(
                                NsdServiceInfo serviceInfo, int errorCode) {
                            nsdRegistered = false;
                        }
                    };
            this.nsdManager = mgr;
            this.nsdListener = regListener;
            this.nsdRegistered = true;
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener);
        } catch (Throwable ignored) {
            nsdRegistered = false;
        }
    }

    private void unregisterMdns() {
        if (!nsdRegistered || nsdManager == null || nsdListener == null) return;
        try {
            nsdManager.unregisterService(nsdListener);
        } catch (Throwable ignored) {
        } finally {
            nsdRegistered = false;
            nsdListener = null;
        }
    }

    private static final class PrefsCredentialStore implements MarcoRemoteServer.CredentialStore {
        private final SharedPreferences prefs;

        PrefsCredentialStore(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public List<MarcoRemoteServer.PairedClient> loadPairedClients() {
            List<MarcoRemoteServer.PairedClient> out =
                    new ArrayList<MarcoRemoteServer.PairedClient>();
            String raw = prefs.getString(KEY_CLIENTS_JSON, "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) continue;
                    String cid = obj.optString("clientId", "");
                    String name = obj.optString("clientName", "");
                    String hash = obj.optString("credentialSha256", "");
                    long pairedAt = obj.optLong("pairedAtEpochSec", 0L);
                    if (MarcoRemoteCodec.isValidUuid(cid)
                            && !name.isEmpty()
                            && MarcoRemoteCodec.isValidFp(hash)) {
                        // Before local notes existed each stored client had only one grant.
                        String localId = obj.optString("localPairId", cid);
                        if (!localId.matches("[0-9a-f]{32}")) localId = cid;
                        out.add(
                                new MarcoRemoteServer.PairedClient(
                                        cid, name, hash, pairedAt, localId));
                    }
                }
            } catch (Throwable ignored) {
            }
            return out;
        }

        @Override
        public Set<String> loadRevokedClientIds() {
            Set<String> out = new HashSet<String>();
            String raw = prefs.getString(KEY_REVOKED_JSON, "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String cid = arr.optString(i, "");
                    if (MarcoRemoteCodec.isValidUuid(cid)) {
                        out.add(cid);
                    }
                }
            } catch (Throwable ignored) {
            }
            return out;
        }

        @Override
        public void saveState(
                List<MarcoRemoteServer.PairedClient> clients, Set<String> revokedClientIds) {
            try {
                JSONArray arr = new JSONArray();
                for (MarcoRemoteServer.PairedClient c : clients) {
                    JSONObject obj = new JSONObject();
                    obj.put("clientId", c.clientId);
                    obj.put("clientName", c.clientName);
                    obj.put("credentialSha256", c.credentialSha256);
                    obj.put("pairedAtEpochSec", c.pairedAtEpochSec);
                    obj.put("localPairId", c.localPairId);
                    arr.put(obj);
                }
                JSONArray rev = new JSONArray();
                int count = 0;
                for (String cid : revokedClientIds) {
                    if (count++ >= 64) break;
                    rev.put(cid);
                }
                SharedPreferences.Editor edit = prefs.edit();
                TvPairNotes.removeObsolete(prefs, edit, clients);
                edit.putString(KEY_CLIENTS_JSON, arr.toString())
                        .putString(KEY_REVOKED_JSON, rev.toString())
                        .apply();
            } catch (Throwable ignored) {
            }
        }
    }
}
