package com.cloud.movie;

public final class MobilePlaybackPolicyChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static Cms.Line line(String id, String... labels) {
        Cms.Line line = new Cms.Line();
        line.lineId = line.name = id;
        for (String label : labels) {
            Cms.Episode episode = new Cms.Episode();
            episode.name = label;
            episode.url = "video";
            line.episodes.add(episode);
        }
        return line;
    }

    private static void recoveryTarget() {
        Cms.Line current = line("current", "第2集");
        Cms.Episode selected = current.episodes.get(0);
        Cms.Line tried = line("tried", "EP02");
        Cms.Line blocked = line("blocked", "2");
        Cms.Line preferred = line("preferred", "1", "EP02");
        Cms.Line backup = line("backup", "第2集");
        java.util.List<Cms.Line> ranked =
                java.util.Arrays.asList(
                        null,
                        current,
                        tried,
                        line("wrong", "第3集"),
                        line("ambiguous", "2", "EP02"),
                        blocked,
                        preferred,
                        backup);
        java.util.Set<String> seen = java.util.Collections.singleton("tried");
        java.util.List<Cms.Line> checked = new java.util.ArrayList<>();
        MobileRecoveryTarget result =
                MobileRecoveryTarget.first(
                        current,
                        selected,
                        seen,
                        ranked,
                        (candidate, episode) -> {
                            checked.add(candidate);
                            return candidate != blocked;
                        });
        check(checked.equals(java.util.Arrays.asList(blocked, preferred)));
        check(
                result != null
                        && result.line == preferred
                        && result.episode == preferred.episodes.get(1));
        check(MobileRecoveryTarget.first(current, selected, seen, ranked, (l, e) -> false) == null);
        check(
                MobileRecoveryTarget.first(current, selected, seen, ranked, (l, e) -> l == backup)
                                .line
                        == backup);
        check(
                !result.episode.media.has("_lineHopCount")
                        && !result.episode.media.has("_triedLines"));

        // The resolver may have renamed the failed media. Use its attempted lines
        // but continue matching against the user's original episode selection.
        Cms.Video video = new Cms.Video();
        video.lines.addAll(java.util.Arrays.asList(current, tried, preferred, backup));
        Cms.Episode resolved = new Cms.Episode();
        resolved.name = "resolved";
        PlaybackLineSelection.markHop(null, tried, resolved);
        MobileRecoveryTarget retry =
                MobileRecoveryTarget.afterError(null, null, video, current, resolved, selected);
        check(
                retry != null
                        && retry.line == preferred
                        && retry.episode == preferred.episodes.get(1));
        check(
                resolved.media.optInt("_lineHopCount") == 1
                        && !retry.episode.media.has("_lineHopCount"));
    }

    public static void main(String[] args) throws Exception {
        recoveryTarget();
        for (int mode = 0; mode <= 2; mode++) {
            check(MobilePlaybackPolicy.detailTapMode(mode, false) == mode);
            check(MobilePlaybackPolicy.detailTapMode(mode, true) == (mode == 2 ? 0 : mode));
        }
        for (int api : new int[] {24, 26, 29, 30, 31, 35}) {
            for (int flags = 0; flags < 8; flags++) {
                boolean eligible =
                        MobilePlaybackPolicy.autoPip(
                                api, (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0);
                check(eligible == (api >= 26 && flags == 3));
                check(MobilePlaybackPolicy.enterOnLeave(api, eligible) == (eligible && api < 31));
            }
        }
        check(MobilePlaybackPolicy.windowBrightness(false, .6f) == -1f);
        check(MobilePlaybackPolicy.windowBrightness(true, .6f) == .6f);
        for (float level : new float[] {-1f, 0f, Float.NaN, 1.1f})
            check(MobilePlaybackPolicy.windowBrightness(true, level) == -1f);
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        int[] latest = {0}, delivered = {0};
        MpvOutputRefresh[] gate = new MpvOutputRefresh[1];
        gate[0] =
                new MpvOutputRefresh(
                        jobs::offer,
                        () -> {
                            delivered[0] = latest[0];
                            if (delivered[0] == 1000) {
                                latest[0]++;
                                gate[0].request();
                            }
                        });
        for (int i = 1; i <= 1000; i++) {
            latest[0] = i;
            gate[0].request();
        }
        check(jobs.size() == 1);
        jobs.remove().run();
        check(delivered[0] == 1000 && jobs.size() == 1);
        jobs.remove().run();
        check(delivered[0] == 1001 && jobs.isEmpty());
        check(VideoOutput.shouldRequestWindowHdrColorMode(35, false, true, true, true));
        check(!VideoOutput.shouldRequestWindowHdrColorMode(35, false, false, true, true));
        check(!VideoOutput.shouldRequestWindowHdrColorMode(35, false, true, false, true));
        VideoTrackOption.SwitchState paused =
                VideoTrackOption.SwitchState.capture(false, true, 34222, false);
        check(paused.startPaused && paused.resumePositionMs == 34222);
        System.out.println("MobilePlaybackPolicyChecks OK");
    }
}
