// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.IOException;
import org.json.JSONObject;

/** Edition-bound metadata shared by the Android updater and offline behavior checks. */
class UpdateRelease {
    final int code, minSdk;
    final long size;
    final String version, url, sha, notes;
    final boolean preview;
    final String[] downloads;

    UpdateRelease(JSONObject data, String channel, boolean mobile, String abi) throws Exception {
        if (data.getInt("schema") != 2 || !UpdatePolicy.platform(mobile).equals(data.getString("platform"))
                || !channel.equals(data.getString("channel")))
            throw new IOException("更新信息与当前版本或渠道不匹配");
        JSONObject artifact = data.getJSONObject("artifacts").getJSONObject(abi);
        code = data.getInt("versionCode");
        version = data.getString("versionName");
        minSdk = data.getInt("minSdk");
        preview = "preview".equals(channel);
        notes = data.optString("notes", "");
        if (notes.length() > 8000) throw new IOException("Notes too long");
        sha = artifact.getString("sha256");
        size = artifact.getLong("size");
        url = artifact.getString("url");
        if (!UpdatePolicy.artifact(version, mobile, abi).equals(url))
            throw new IOException("安装包不匹配当前设备架构");
        UpdatePolicy.validate(code, version, minSdk, size, sha, url, preview, channel, mobile);
        downloads = new String[] { url };
    }
}
