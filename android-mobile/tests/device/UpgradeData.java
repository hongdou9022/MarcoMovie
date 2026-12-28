package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

/** Only for the random-package upgrade fixture, with no live login or account access. */
final class UpgradeData {
    static final boolean MOBILE = true;

    static String account(Context app, boolean seed) throws Exception {
        SharedPreferences vault = app.getSharedPreferences("cloudtv_mobile_session", 0);
        SharedPreferences ui = app.getSharedPreferences(Prefs.MOBILE_FILE, 0);
        if (seed) {
            JSONObject user =
                    new JSONObject()
                            .put("origin", "https://mobile.invalid")
                            .put("userId", "ct66")
                            .put("username", "fixture")
                            .put("kind", "android_phone")
                            .put("deviceId", "synthetic")
                            .put("access", "dummy")
                            .put("refresh", "dummy");
            UpgradeProbe.check(
                    vault.edit()
                                    .putString("sealed", SecureStorage.encrypt(user.toString()))
                                    .commit()
                            && ui.edit().putInt(Prefs.THEME_MODE, 2).commit(),
                    "mobile_seed");
        }
        CloudTvSession session = CloudTvSession.get(app);
        UpgradeProbe.check(
                session.persisted()
                        && "fixture".equals(session.username())
                        && "android_phone".equals(session.kind())
                        && "https://mobile.invalid".equals(session.service())
                        && ui.getInt(Prefs.THEME_MODE, -1) == 2,
                "mobile_restore");
        String site = "ct@" + session.owner() + "@sample";
        UpgradeProbe.check(
                MobileScopedLibrary.visible(site, session.owner())
                        && !MobileScopedLibrary.visible(site, "another"),
                "mobile_owner");
        return site;
    }
}
