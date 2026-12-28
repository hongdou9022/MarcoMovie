package com.cloud.movie.tv;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** TV observes only fields represented by its native settings adapter; library/bookmark writes are not edits. */
final class TvFieldSignal {
    private static final Set<String> appFields =
            new HashSet<>(
                    Arrays.asList(
                            "cloudtv.resume",
                            Prefs.PLAYER_ENGINE,
                            Prefs.DECODER_MODE,
                            Prefs.PLAY_SPEED,
                            Prefs.SKIP_INTRO,
                            Prefs.SKIP_OUTRO,
                            Prefs.SUBTITLE_SIZE,
                            Prefs.DANMAKU_DEFAULT));
    private static final Set<String> screenFields =
            new HashSet<>(
                    Arrays.asList(
                            DanmuSettingsPanel.KEY_ENABLED,
                            DanmuSettingsPanel.KEY_OPACITY,
                            DanmuSettingsPanel.KEY_DISPLAY_AREA,
                            DanmuSettingsPanel.KEY_FONT_SIZE,
                            DanmuSettingsPanel.KEY_BLOCK_RULES));

    static boolean schedules(String key, boolean app, boolean panel) {
        return key == null
                ? (app || panel)
                : (app && appFields.contains(key) || panel && screenFields.contains(key));
    }
}
