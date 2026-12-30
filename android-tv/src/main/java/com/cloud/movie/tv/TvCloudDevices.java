package com.cloud.movie.tv;

import org.json.JSONArray;
import org.json.JSONObject;

/** Snapshot of devices, filtered by the session for which the account page opened. */
final class TvCloudDevices {
    final JSONArray rows;
    final String self;
    final int active;

    TvCloudDevices(MainActivity a, long generation) throws Exception {
        CloudTvTvStation session = CloudTvTvStation.of(a);
        session.assertGeneration(generation);
        rows = session.devices(a, generation);
        session.assertGeneration(generation);
        self = session.deviceId();
        int n = 0;
        for (int i = 0; i < rows.length(); i++) if (!revoked(rows.getJSONObject(i))) n++;
        active = n;
    }

    static boolean revoked(JSONObject item) {
        return item.optInt("revoked") == 1 || item.optBoolean("revoked");
    }

    static String label(JSONObject item) {
        String kind = item.optString("kind"), id = item.optString("id");
        String label =
                "android_tv".equals(kind)
                        ? "电视"
                        : "android_phone".equals(kind)
                                ? "手机"
                                : "android_pad".equals(kind)
                                        ? "平板"
                                        : "windows".equals(kind) ? "电脑" : "其他设备";
        return label + " · " + id.substring(Math.max(0, id.length() - 6));
    }

    static String seen(JSONObject item) {
        long stamp = item.optLong("last_seen", 0);
        return stamp <= 0
                ? "暂无活动记录"
                : new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                        .format(new java.util.Date(stamp));
    }
}
