package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Persists connected fnOS ({@code trim.media} / 飞牛影视) servers in a dedicated {@link
 * SharedPreferences} file ({@code fnos.accounts}) without touching {@link Prefs#KEYS}.
 */
final class FnosAccounts {
    static final String PREFIX = "fnos://account/";
    private static final String PREFS_FILE = "fnos.accounts";
    private static final String KEY_ACCOUNTS_JSON = "accounts_json";

    private FnosAccounts() {}

    static final class Account {
        String id = "";
        String name = "";
        String baseUrl = "";
        String username = "";
        String password = "";
        String token = "";
        String fnId = "";
        long createdAtMs = 0L;

        String apiUri() {
            return PREFIX + id;
        }

        String siteKey() {
            return "fnos_" + id;
        }

        String displayName() {
            if (name != null && !name.trim().isEmpty()) return name.trim();
            if (fnId != null && !fnId.trim().isEmpty()) return "飞牛影视 · " + fnId.trim();
            try {
                URI uri = URI.create(baseUrl);
                if (uri.getHost() != null && !uri.getHost().isEmpty()) {
                    return "飞牛影视 · " + uri.getHost();
                }
            } catch (Throwable ignored) {
            }
            return "飞牛影视";
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("baseUrl", baseUrl);
            o.put("username", username);
            o.put("password", password);
            o.put("token", token);
            o.put("fnId", fnId);
            o.put("createdAtMs", createdAtMs);
            return o;
        }

        static Account fromJson(JSONObject o) {
            if (o == null) return null;
            Account a = new Account();
            a.id = o.optString("id", "").trim();
            if (a.id.isEmpty())
                a.id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            a.baseUrl = FnosClient.normalizeBaseUrl(o.optString("baseUrl", ""));
            if (a.baseUrl.isEmpty()) return null;
            a.name = o.optString("name", "").trim();
            a.username = o.optString("username", "").trim();
            a.password = o.optString("password", "");
            a.token = o.optString("token", "").trim();
            a.fnId = o.optString("fnId", "").trim();
            a.createdAtMs = o.optLong("createdAtMs", 0L);
            return a;
        }

        Cms.Site toSite() {
            Cms.Site s = new Cms.Site();
            s.key = siteKey();
            s.originalKey = s.key;
            s.name = displayName();
            s.api = apiUri();
            s.originalApi = s.api;
            s.group = "NAS 媒体库";
            s.type = 1;
            s.searchable = true;
            s.quickSearch = true;
            s.changeable = false;
            return s;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    static boolean isFnosApi(String api) {
        return api != null && api.startsWith(PREFIX) && api.length() > PREFIX.length();
    }

    static String extractIdFromApi(String api) {
        if (!isFnosApi(api)) return "";
        return api.substring(PREFIX.length()).trim();
    }

    static List<Account> list(Context ctx) {
        List<Account> out = new ArrayList<>();
        if (ctx == null) return out;
        String raw = prefs(ctx).getString(KEY_ACCOUNTS_JSON, "[]");
        try {
            JSONArray arr = new JSONArray(raw == null || raw.isEmpty() ? "[]" : raw);
            for (int i = 0; i < arr.length(); i++) {
                Account acct = Account.fromJson(arr.optJSONObject(i));
                if (acct != null) out.add(acct);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static void saveAll(Context ctx, List<Account> accounts) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        if (accounts != null) {
            for (Account acct : accounts) {
                if (acct == null) continue;
                try {
                    arr.put(acct.toJson());
                } catch (JSONException ignored) {
                }
            }
        }
        prefs(ctx).edit().putString(KEY_ACCOUNTS_JSON, arr.toString()).apply();
    }

    static Account getById(Context ctx, String id) {
        if (ctx == null || id == null || id.trim().isEmpty()) return null;
        String target = id.trim();
        for (Account acct : list(ctx)) {
            if (target.equals(acct.id)) return acct;
        }
        return null;
    }

    static Account getByApi(Context ctx, String api) {
        if (!isFnosApi(api)) return null;
        return getById(ctx, extractIdFromApi(api));
    }

    static Account save(Context ctx, Account account) {
        if (ctx == null || account == null) return account;
        if (account.id == null || account.id.trim().isEmpty()) {
            account.id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        account.baseUrl = FnosClient.normalizeBaseUrl(account.baseUrl);
        if (account.createdAtMs <= 0L) {
            account.createdAtMs = System.currentTimeMillis();
        }
        List<Account> existing = list(ctx);
        boolean replaced = false;
        for (int i = 0; i < existing.size(); i++) {
            if (account.id.equals(existing.get(i).id)) {
                existing.set(i, account);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            existing.add(account);
        }
        saveAll(ctx, existing);
        return account;
    }

    static void updateToken(Context ctx, String accountId, String newToken) {
        if (ctx == null || accountId == null || accountId.isEmpty() || newToken == null) return;
        List<Account> accounts = list(ctx);
        boolean changed = false;
        for (Account acct : accounts) {
            if (accountId.equals(acct.id)) {
                acct.token = newToken.trim();
                changed = true;
                break;
            }
        }
        if (changed) saveAll(ctx, accounts);
    }

    static void remove(Context ctx, String id) {
        if (ctx == null || id == null || id.trim().isEmpty()) return;
        String target = id.trim();
        List<Account> existing = list(ctx);
        List<Account> kept = new ArrayList<>(existing.size());
        for (Account acct : existing) {
            if (!target.equals(acct.id)) kept.add(acct);
        }
        saveAll(ctx, kept);
    }

    static List<Cms.Site> buildSites(Context ctx) {
        List<Account> accounts = list(ctx);
        List<Cms.Site> out = new ArrayList<>(accounts.size());
        for (Account acct : accounts) {
            out.add(acct.toSite());
        }
        return out;
    }

    /**
     * Resolves signed fnOS request headers for artwork URLs tagged with {@code #mm-fnos=<id>}. Only
     * attaches credentials when the image URL matches the saved account's origin.
     */
    static Map<String, String> resolveImageHeaders(Context ctx, String urlStr) {
        if (ctx == null || urlStr == null || urlStr.isEmpty()) {
            return Collections.emptyMap();
        }
        int fragIdx = urlStr.indexOf('#');
        if (fragIdx < 0) return Collections.emptyMap();
        String frag = urlStr.substring(fragIdx + 1);
        if (!frag.startsWith(FnosClient.IMAGE_ACCOUNT_FRAGMENT)) {
            return Collections.emptyMap();
        }
        String accountId = frag.substring(FnosClient.IMAGE_ACCOUNT_FRAGMENT.length()).trim();
        if (accountId.isEmpty()) return Collections.emptyMap();
        Account acct = getById(ctx, accountId);
        if (acct == null || acct.baseUrl.isEmpty() || acct.token.isEmpty()) {
            return Collections.emptyMap();
        }
        return resolveImageHeadersForAccount(acct, urlStr);
    }

    /** Pure-JVM helper for unit testing and origin-scoped header signing. */
    static Map<String, String> resolveImageHeadersForAccount(Account acct, String urlStr) {
        if (acct == null || acct.baseUrl.isEmpty() || acct.token.isEmpty() || urlStr == null) {
            return Collections.emptyMap();
        }
        try {
            URL parsed = new URL(urlStr);
            if (parsed.getUserInfo() != null) {
                return Collections.emptyMap();
            }
            URL base = new URL(acct.baseUrl);
            if (!sameOriginOrTrustedFnRelay(acct, parsed, base)) {
                return Collections.emptyMap();
            }
            String path = parsed.getPath();
            String query = parsed.getQuery();
            return FnosClient.buildSignedHeaders(acct.token, path, query, null);
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    static boolean sameOriginOrTrustedFnRelay(String baseUrl, String rawFnId, String targetUrl) {
        if (baseUrl == null || targetUrl == null) return false;
        try {
            URL req = new URL(targetUrl);
            if (req.getUserInfo() != null) return false;
            URL base = new URL(baseUrl);
            Account probe = new Account();
            probe.baseUrl = baseUrl;
            probe.fnId = rawFnId == null ? "" : rawFnId.trim();
            return sameOriginOrTrustedFnRelay(probe, req, base);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean sameOriginOrTrustedFnRelay(Account acct, URL req, URL base) {
        if (sameOrigin(req, base)) return true;
        if (acct == null || acct.fnId == null || acct.fnId.trim().isEmpty()) return false;
        if (req == null || base == null) return false;
        String reqProto =
                req.getProtocol() == null ? "" : req.getProtocol().toLowerCase(Locale.ROOT);
        if (!"https".equals(reqProto)) return false;
        String reqHost = req.getHost() == null ? "" : req.getHost().toLowerCase(Locale.ROOT);
        String fnId = acct.fnId.trim().toLowerCase(Locale.ROOT);
        return FnosClient.isFnosRelayHost(reqHost)
                && (reqHost.equals(fnId + ".fnos.net") || reqHost.startsWith(fnId + "."));
    }

    static boolean sameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        String pa = a.getProtocol() == null ? "" : a.getProtocol().toLowerCase(Locale.ROOT);
        String pb = b.getProtocol() == null ? "" : b.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(pa) && !"https".equals(pa)) return false;
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        if (ha.isEmpty() || hb.isEmpty()) return false;
        int portA = a.getPort() > 0 ? a.getPort() : ("https".equals(pa) ? 443 : 80);
        int portB = b.getPort() > 0 ? b.getPort() : ("https".equals(pb) ? 443 : 80);
        return pa.equals(pb) && ha.equals(hb) && portA == portB;
    }
}
