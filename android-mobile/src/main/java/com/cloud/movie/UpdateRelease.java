// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import java.io.IOException;
import org.json.JSONObject;

/** Edition-bound metadata shared by the Android updater and offline behavior checks. */
class UpdateRelease {
    final int code, minSdk;
    final long size;
    final String version, url, sha, notes, abi;
    final boolean preview;
    final String[] downloads;

    // JSONObject.getInt/getLong may silently coerce strings or truncate large values.
    private static int integer(JSONObject data, String key) throws Exception {
        Object value = data.get(key);
        if (!(value instanceof Integer || value instanceof Long)
                || ((Number) value).longValue() < 1
                || ((Number) value).longValue() > Integer.MAX_VALUE)
            throw new IOException("Invalid update field: " + key);
        return ((Number) value).intValue();
    }

    // Only called for the individually validated platform/channel in a signed website index.
    UpdateRelease(JSONObject item, String abi, String[] routes) throws Exception {
        this.abi = abi;
        version = item.getString("versionName");
        code = integer(item, "build");
        minSdk = integer(item, "minOS");
        preview = "preview".equals(item.getString("channel"));
        notes = item.getString("notes");
        JSONObject artifact = item.getJSONObject("artifacts").getJSONObject(abi);
        size = integer(artifact, "size");
        sha = artifact.getString("sha256");
        url = artifact.getString("url");
        downloads = routes.clone();
        if (!"android-mobile".equals(item.getString("platform"))
                || size > UpdatePolicy.MAX_APK
                || !url.equals(downloads[downloads.length - 1]))
            throw new IOException("invalid release");
    }

    UpdateRelease(JSONObject data, String channel, boolean mobile, String abi) throws Exception {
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
        if (!UpdatePolicy.artifact(version, mobile, abi).equals(url))
            throw new IOException("安装包不匹配当前设备架构");
        UpdatePolicy.validate(code, version, minSdk, size, sha, url, preview, channel, mobile);
        downloads = new String[] {url};
    }
}
