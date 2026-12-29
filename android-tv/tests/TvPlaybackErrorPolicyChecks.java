package com.cloud.movie.tv;

import static com.cloud.movie.tv.TvPlaybackErrorPolicy.*;

public final class TvPlaybackErrorPolicyChecks {
    private static int checks;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        check(resumePosition(1200, false, 7000) == 7000, "not prepared");
        check(resumePosition(1200, true, 7000) == 1200, "prepared");
        check(resumePosition(1200, false, -1) == 1200, "explicit restart");
        check(resumePosition(0, true, 7000) == 7000, "position missing");
        check(resumePosition(-1, false, -1) == 0, "no checkpoint");

        check(allowOriginalRefresh(false, false, false), "original source");
        check(!allowOriginalRefresh(true, false, false), "unavailable");
        check(allowOriginalRefresh(true, true, false), "plugin exception");
        check(!allowOriginalRefresh(true, true, true), "history already recovering");
        check(beforeFailover(true, true) == BeforeFailover.REFRESH_CMS, "rejection first");
        check(beforeFailover(false, true) == BeforeFailover.ADVANCE, "no format probe");
        check(beforeFailover(false, false) == BeforeFailover.CHECK_ISO, "probe eligible");

        for (int code : new int[] {1003, 1999, 2000, 2003, 2004, 2999, 3000, 3001, 4001}) {
            boolean io = code == 2000 || code == 2004 || code == 2999;
            check(canReconnect(code, false, false, false, 1) == io, "IO " + code);
            check(canReconnect(code, true, false, false, 1), "stuck " + code);
            check(!canReconnect(code, true, true, false, 1), "unavailable " + code);
            check(!canReconnect(code, true, false, true, 1), "live " + code);
            check(!canReconnect(code, true, false, false, 0), "no position " + code);
        }
        Reconnect first = reconnect(0, 0, true, 8000);
        check(first.attempt == 1 && first.tryDirect && first.position == 8000, "direct");
        Reconnect second = reconnect(0, 1, true, 8000);
        check(second.attempt == 2 && !second.tryDirect && second.position == 3000, "rewind");
        check(reconnect(1, 0, true, 4999).position == 0, "clamp");
        check(reconnect(1, 0, false, 8000).position == 8000, "ordinary IO");
        check(!reconnect(0, 0, false, 8000).tryDirect, "ordinary IO must refresh");
        check(reconnect(2, 0, false, 8000) == null, "resolved exhausted");
        check(reconnect(0, 2, true, 8000) == null, "original exhausted");

        check(retryHardware(5000, false, false, false, false), "threshold");
        check(!retryHardware(4999, false, false, false, false), "below threshold");
        check(!retryHardware(5000, true, false, false, false), "once only");
        check(!retryHardware(5000, false, true, false, false), "software");
        check(!retryHardware(5000, false, false, true, false), "system");
        check(!retryHardware(5000, false, false, false, true), "DV5");

        check(useAlternativeBookmark(true, false, 0, false, false), "exact bookmark");
        check(!useAlternativeBookmark(false, false, 0, false, false), "source available");
        check(!useAlternativeBookmark(true, false, -1, false, false), "restart");
        check(!useAlternativeBookmark(true, true, 0, false, false), "prepared");
        check(!useAlternativeBookmark(true, false, 0, true, false), "history in progress");
        check(!useAlternativeBookmark(true, false, 0, false, true), "history bookmark");
        System.out.println("PASS TV error policy (" + checks + " checks)");
    }
}
