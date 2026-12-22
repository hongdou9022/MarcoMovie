package com.pilipala.marcomovie;

import java.io.IOException;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** Published catalogs are identified by content. Revisions belong to a publishing target. */
final class CloudTvSnapshot {
    final String raw, etag;
    final long revision, savedAt;
    final int count, liveCount;

    CloudTvSnapshot(JSONObject saved) throws Exception {
        raw = saved.getString("raw");
        etag = saved.getString("etag");
        revision = saved.getLong("revision");
        savedAt = saved.optLong("savedAt", saved.optLong("checked"));
        if (etag.isEmpty() || revision <= 0) throw new IOException("无效订阅版本");
        JSONObject root = new JSONObject(raw);
        JSONArray sites = root.getJSONArray("sites");
        JSONArray lives = root.has("lives") ? root.getJSONArray("lives") : new JSONArray();
        liveCount = lives.length();
        count = sites.length();
        HashSet<String> keys = new HashSet<>();
        for (int i = 0; i < count; i++) {
            String key = sites.getJSONObject(i).getString("key");
            if (!key.startsWith("ct_") || key.length() == 3 || !keys.add(key))
                throw new IOException("托管线路身份无效");
        }
        for (int i = 0; i < liveCount; i++) {
            JSONObject live = lives.getJSONObject(i);
            String key = live.getString("key");
            java.net.URI url = new java.net.URI(live.getString("url"));
            if (!key.startsWith("ct_") || key.length() == 3 || !keys.add(key)
                    || live.getString("name").trim().isEmpty() || url.getHost() == null
                    || !("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))
                    || url.getUserInfo() != null || url.getRawQuery() != null || url.getFragment() != null
                    || live.has("api") || live.has("jar") || live.has("header") || live.has("headers")
                    || live.has("channels") || live.has("groups"))
                throw new IOException("托管直播源无效");
        }
    }

    boolean empty() { return count == 0 && liveCount == 0; }

    String summary() {
        if (empty()) return "此账号暂无已启用线路";
        return liveCount == 0 ? "已更新" : "点播 " + count + " 条 · 直播 " + liveCount + " 个源";
    }

    String cacheLabel() {
        if (savedAt <= 0) return "本地缓存";
        return "缓存于 " + java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(savedAt));
    }

    static final class AccessDenied extends IOException {
        AccessDenied() { super("无法访问托管订阅，请重新登录"); }
    }

    static final class Unavailable extends IOException {
        Unavailable() { this(false); }
        Unavailable(boolean pending) { super(pending?"网站正在准备订阅，等待发布":"托管订阅暂不可用，请稍后刷新"); }
    }

    static CloudTvSnapshot receive(CloudTvSnapshot old, int status, String body,
                                   String tag, long revision) throws Exception {
        if (status == 401 || status == 403) throw new AccessDenied();
        if (status == 503) throw new Unavailable("pending".equals(body));
        if (status == 304) {
            if (old == null || !old.etag.equals(tag)) throw new IOException("订阅缓存不匹配");
            // Switching between personal and inherited catalogs can lower the revision.
            if (old.revision == revision) return old;
            body = old.raw;
        } else if (status != 200) {
            throw new IOException("CloudTV 请求失败（" + status + "）");
        }
        return new CloudTvSnapshot(new JSONObject().put("raw", body)
                .put("etag", tag).put("revision", revision).put("savedAt", System.currentTimeMillis()));
    }

    byte[] encode() throws Exception {
        return new JSONObject().put("raw", raw).put("etag", etag).put("revision", revision).put("savedAt", savedAt)
                .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
