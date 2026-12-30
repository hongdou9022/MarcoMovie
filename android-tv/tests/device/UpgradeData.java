package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

/** A synthetic TV station in the disposable package's own Android Keystore scope. */
final class UpgradeData {
    static final boolean MOBILE = false;

    static String account(Context app, boolean seed) throws Exception {
        SharedPreferences station = app.getSharedPreferences("cloudtv_tv_v2", 0);
        SharedPreferences settings = app.getSharedPreferences(Prefs.FILE, 0);
        if (seed) {
            JSONObject user =
                    new JSONObject()
                            .put("url", "https://tv.invalid")
                            .put("id", "ct66")
                            .put("name", "fixture")
                            .put("deviceId", "synthetic")
                            .put("access", "dummy")
                            .put("refresh", "dummy");
            UpgradeProbe.check(
                    station.edit()
                                    .putString("session", SecureStorage.encrypt(user.toString()))
                                    .commit()
                            && settings.edit().putInt(Prefs.TV_NAVIGATION_MODE, 1).commit(),
                    "tv_seed");
        }
        CloudTvTvStation current = CloudTvTvStation.of(app);
        UpgradeProbe.check(
                current.persisted()
                        && "fixture".equals(current.name())
                        && "https://tv.invalid".equals(current.service())
                        && settings.getInt(Prefs.TV_NAVIGATION_MODE, -1) == 1,
                "tv_restore");
        String site = "ct@" + current.accountScope() + "@sample";
        UpgradeProbe.check(
                TvScopedLibrary.visible(site, current.accountScope())
                        && !TvScopedLibrary.visible(site, "another"),
                "tv_owner");
        return site;
    }
}
