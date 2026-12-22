// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.util.Locale;

/** Decisions shared by the non-interactive HUD and the two remote-control panels. */
final class TvLiveHudPolicy {
    private TvLiveHudPolicy() {}

    enum State {
        PREVIEW("待切换"),
        ERROR("播放中断"),
        CONNECTING("正在连接"),
        BUFFERING("正在缓冲"),
        LIVE("直播");
        final String label;

        State(String label) {
            this.label = label;
        }

        boolean waiting() {
            return this == CONNECTING || this == BUFFERING;
        }
    }

    static State state(boolean preview, boolean errored, boolean connecting, boolean buffering) {
        if (preview) return State.PREVIEW;
        if (errored) return State.ERROR;
        if (connecting) return State.CONNECTING;
        return buffering ? State.BUFFERING : State.LIVE;
    }

    static int programmeCardInset(int viewportWidth, int preferredInset) {
        return Math.max(0, Math.min(preferredInset, viewportWidth / 12));
    }

    static int programmeCardWidth(int viewportWidth, int inset, int maximum) {
        return Math.max(1, Math.min(maximum, viewportWidth - 2 * inset));
    }

    static String display(String supplied, String fallback) {
        String text = supplied == null ? "" : supplied.trim();
        String key = text.toLowerCase(Locale.ROOT);
        return key.isEmpty()
                        || key.contains("://")
                        || key.contains("token=")
                        || key.contains("password=")
                        || key.contains("authorization")
                        || key.contains("cookie=")
                        || key.contains("\n")
                        || key.contains("\r")
                ? fallback
                : text;
    }

    // A remote playlist must never turn a channel logo into a local-file request.
    static String logoAddress(String supplied) {
        String address = supplied == null ? "" : supplied.trim();
        if (address.length() > 8192
                || address.indexOf('\r') >= 0
                || address.indexOf('\n') >= 0
                || address.indexOf(0) >= 0) return "";
        if (address.startsWith("//")) address = "https:" + address;
        return address.startsWith("catpaw://")
                        || address.regionMatches(true, 0, "https://", 0, 8)
                        || address.regionMatches(true, 0, "http://", 0, 7)
                ? address
                : "";
    }
}
