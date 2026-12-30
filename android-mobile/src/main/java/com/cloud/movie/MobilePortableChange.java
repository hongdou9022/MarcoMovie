package com.cloud.movie;

/** Only keys actually read by the phone/pad settings adapter may schedule a network sync. */
final class MobilePortableChange {
    static boolean relevant(String key, boolean app, boolean theme, boolean danmu) {
        if (key == null)
            return app || theme || danmu; // prefs clear: recapture actual portable values
        return theme && Prefs.THEME_MODE.equals(key)
                || app
                        && ("cloudtv.resume".equals(key)
                                || Prefs.PLAYER_ENGINE.equals(key)
                                || Prefs.DECODER_MODE.equals(key)
                                || Prefs.PLAY_SPEED.equals(key)
                                || Prefs.SKIP_INTRO.equals(key)
                                || Prefs.SKIP_OUTRO.equals(key)
                                || Prefs.SUBTITLE_SIZE.equals(key)
                                || Prefs.DANMAKU_DEFAULT.equals(key)
                                || Prefs.DANMAKU_OPACITY.equals(key))
                || danmu
                        && (DanmuSettingsPanel.KEY_ENABLED.equals(key)
                                || DanmuSettingsPanel.KEY_OPACITY.equals(key)
                                || DanmuSettingsPanel.KEY_DISPLAY_AREA.equals(key)
                                || DanmuSettingsPanel.KEY_FONT_SIZE.equals(key)
                                || DanmuSettingsPanel.KEY_BLOCK_RULES.equals(key));
    }
}
