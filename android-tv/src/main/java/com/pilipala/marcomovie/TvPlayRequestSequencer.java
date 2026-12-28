// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Monotonic play-request sequence tracker.
 *
 * <p>Every episode selection, line switch, or player teardown advances the sequence token so slow
 * asynchronous URL/spider/parser resolutions from an older request can never race and overwrite a
 * newer active playback target.
 */
final class TvPlayRequestSequencer {
    private final AtomicLong sequence = new AtomicLong(0L);
    private volatile String activeTargetKey = "";

    long next(String targetKey) {
        activeTargetKey = targetKey == null ? "" : targetKey;
        return sequence.incrementAndGet();
    }

    long current() {
        return sequence.get();
    }

    boolean isCurrent(long token) {
        return token > 0L && sequence.get() == token;
    }

    long invalidate() {
        activeTargetKey = "";
        return sequence.incrementAndGet();
    }

    String activeTargetKey() {
        return activeTargetKey;
    }

    static String targetKeyFor(Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep) {
        String sKey = site != null && site.key != null ? site.key : "";
        String vId = video != null && video.id != null ? video.id : "";
        String lName = line != null && line.name != null ? line.name : "";
        String eName = ep != null && ep.name != null ? ep.name : "";
        String eUrl = ep != null && ep.url != null ? ep.url : "";
        return sKey + "|" + vId + "|" + lName + "|" + eName + "|" + eUrl;
    }
}
