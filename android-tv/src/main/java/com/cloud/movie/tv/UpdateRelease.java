// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.IOException;
import org.json.JSONObject;

/** Edition-bound metadata shared by the Android updater and offline behavior checks. */
class UpdateRelease {
    final int code, minSdk;
    final long size;
    final String version, url, sha, notes, abi;
    final boolean preview;
    final String[] downloads;
    final long expiresAt;

    // JSONObject.getInt/getLong may silently coerce strings or truncate large values.
    private static int integer(JSONObject data, String key) throws Exception {
        Object value = data.get(key);
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number) value).longValue() < 1
                || ((Number) value).longValue() > Integer.MAX_VALUE)
            throw new IOException("Invalid update field: " + key);
        return ((Number) value).intValue();
    }

    UpdateRelease(JSONObject data, String channel, boolean mobile, String abi) throws Exception {
        this(data, channel, mobile, abi, UpdatePolicy.REPO, new String[0], 0);
    }

    UpdateRelease(
            JSONObject data,
            String channel,
            boolean mobile,
            String abi,
            String repository,
            String[] proxies,
            long expiresAt)
            throws Exception {
        this.expiresAt = expiresAt;
        if (integer(data, "schema") != 2
                || !UpdatePolicy.platform(mobile).equals(data.getString("platform"))
                || !channel.equals(data.getString("channel")))
            throw new IOException("更新信息与当前版本或渠道不匹配");
        this.abi = abi;
        JSONObject artifact = data.getJSONObject("artifacts").getJSONObject(abi);
        code = integer(data, "versionCode");
        version = data.getString("versionName");
        minSdk = integer(data, "minSdk");
        preview = "preview".equals(channel);
        notes = data.optString("notes", "");
        if (notes.length() > 8000) throw new IOException("Notes too long");
        sha = artifact.getString("sha256");
        size = integer(artifact, "size");
        url = artifact.getString("url");
        if (!UpdatePolicy.artifact(repository, version, mobile, abi).equals(url))
            throw new IOException("安装包不匹配当前设备架构");
        UpdatePolicy.validate(
                code, version, minSdk, size, sha, url, preview, channel, mobile, repository);
        downloads = new String[proxies.length + 1];
        for (int i = 0; i < proxies.length; i++) downloads[i] = proxies[i] + url;
        downloads[proxies.length] = url;
    }
}
