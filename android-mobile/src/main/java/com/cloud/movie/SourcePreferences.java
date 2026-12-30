package com.cloud.movie;

import java.util.ArrayList;
import java.util.List;

/** Explicit defaults remain separate from a one-time manual source switch. */
final class SourcePreferences {
    static String identity(Cms.Site site) {
        String baseApi =
                site.originalApi != null && !site.originalApi.isEmpty()
                        ? site.originalApi
                        : site.api;
        return site.key + "\n" + baseApi;
    }

    private static java.lang.ref.WeakReference<Object> samplePlayer =
            new java.lang.ref.WeakReference<>(null);
    private static String sampleKey = "";
    private static int samplePosition;

    private static String recentKey(Cms.Site site) {
        return "recent_play_line."
                + java.util.UUID.nameUUIDFromBytes(
                        identity(site).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String lineToken(Cms.Line line) {
        String name = PlaybackLineSelection.lineKey(line);
        return name.isEmpty()
                ? ""
                : java.util
                        .UUID
                        .nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                        .toString();
    }

    /** Save only after the active player advances. Never change an explicit in-session selection. */
    static void notePlayback(MainActivity a, Cms.Site site) {
        if (a == null
                || a.privateMode
                || a.prefs == null
                || site == null
                || "live".equals(site.key)
                || a.player == null
                || a.activeLine == null) return;
        try {
            if (!a.player.isPlaying()) return;
            String token = lineToken(a.activeLine);
            if (token.isEmpty()) return;
            String key = recentKey(site);
            String sample = key + token;
            int pos = a.player.getCurrentPosition();
            if (samplePlayer.get() != a.player
                    || !sample.equals(sampleKey)
                    || pos < samplePosition) {
                samplePlayer = new java.lang.ref.WeakReference<Object>(a.player);
                sampleKey = sample;
                samplePosition = pos;
                return;
            }
            if (pos - samplePosition >= 1000 && !token.equals(a.prefs.getString(key, "")))
                a.prefs.edit().putString(key, token).apply();
        } catch (Exception ignored) {
        }
    }

    private static void clearRecentDefaults(MainActivity a) {
        if (a == null || a.prefs == null) return;
        android.content.SharedPreferences.Editor edit = a.prefs.edit();
        for (String key : a.prefs.getAll().keySet())
            if (key.startsWith("recent_play_line.")) edit.remove(key);
        edit.apply();
    }

    static int recentLineIndex(MainActivity a, Cms.Site site, List<Cms.Line> lines) {
        if (a == null || a.privateMode || a.prefs == null || site == null || lines == null)
            return -1;
        String token = a.prefs.getString(recentKey(site), "");
        if (token.isEmpty()) return -1;
        int found = -1;
        for (int i = 0; i < lines.size(); i++) {
            Cms.Line line = lines.get(i);
            if (line == null || line.episodes.isEmpty() || !token.equals(lineToken(line))) continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }

    static boolean isPreferred(MainActivity a, Cms.Site site) {
        if (a == null || a.prefs == null || site == null) return false;
        String pref = a.prefs.getString(Prefs.PREFERRED_SITE, "");
        if (pref.isEmpty()) return false;
        return pref.equals(identity(site)) || pref.equals(site.key + "\n" + site.api);
    }

    static void restoreDefault(MainActivity a) {
        if (a.config == null) return;
        for (Cms.Site site : a.config.sites) {
            if (isPreferred(a, site) && a.available(site)) {
                a.prefs.edit().putString(Prefs.SELECTED_SITE, site.key).apply();
                return;
            }
        }
    }

    static void choose(MainActivity a) {
        if (a.config == null) return;
        List<Cms.Site> sites = new ArrayList<>();
        for (Cms.Site site : a.config.sites) if (a.available(site)) sites.add(site);
        String[] names = new String[sites.size() + 1];
        names[0] = "跟随上次选择";
        String curPref = a.prefs.getString(Prefs.PREFERRED_SITE, "");
        int selected = 0;
        for (int i = 0; i < sites.size(); i++) {
            boolean pref = isPreferred(a, sites.get(i));
            if (pref || (!curPref.isEmpty() && curPref.equals(identity(sites.get(i))))) {
                selected = i + 1;
            }
            names[i + 1] = (pref ? "★ " : "") + sites.get(i).name;
        }
        if (!a.isTvDevice()) {
            MobileBottomSheet.showPicker(
                    a,
                    "默认偏好源",
                    "启动或恢复时优先进入指定的偏好片源",
                    names,
                    selected,
                    index -> {
                        a.prefs
                                .edit()
                                .putString(
                                        Prefs.PREFERRED_SITE,
                                        index == 0 ? "" : identity(sites.get(index - 1)))
                                .apply();
                        a.toast(index == 0 ? "已取消默认偏好源" : "已保存默认偏好源");
                    });
            return;
        }
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle("默认偏好源")
                .setItems(
                        names,
                        (d, index) -> {
                            a.prefs
                                    .edit()
                                    .putString(
                                            Prefs.PREFERRED_SITE,
                                            index == 0 ? "" : identity(sites.get(index - 1)))
                                    .apply();
                            a.toast(index == 0 ? "已取消默认偏好源" : "已保存默认偏好源");
                            SourcePicker.show(a);
                        })
                .show();
    }

    static int lineIndex(MainActivity a, Cms.Video video) {
        return lineIndex(a, null, video);
    }

    static int lineIndex(MainActivity a, Cms.Site site, Cms.Video video) {
        if (video == null || video.lines == null || video.lines.size() <= 1) return 0;
        org.json.JSONObject siteRule =
                (a != null && site != null) ? PlaybackLineRules.loadRuleForSite(a, site) : null;
        String globalPref =
                (a != null && a.prefs != null) ? a.prefs.getString(Prefs.PREFERRED_LINE, "") : "";
        int resolved = resolveDefaultLineIndex(video.lines, siteRule, globalPref);
        if (a == null || PlaybackLineRules.preferredLineIndex(video.lines, siteRule) >= 0) {
            return resolved;
        }
        Cms.Line chosen = video.lines.get(resolved);
        if (!globalPref.trim().isEmpty()
                && chosen != null
                && PlaybackLineRules.matchesLine(chosen, globalPref)
                && !isUnconfiguredNetdiskLine(a, site, chosen)) return resolved;
        // Rank only automatic starts. Do not shuffle the episode picker or change manual choices.
        int recent = recentLineIndex(a, site, video.lines);
        List<Cms.Line> candidates = new ArrayList<>(video.lines);
        if (recent > 0) candidates.add(0, candidates.remove(recent));
        for (Cms.Line cand : MobileLineJournal.ranked(a, site, video, null, null, candidates)) {
            if (!isUnconfiguredNetdiskLine(a, site, cand)) return video.lines.indexOf(cand);
        }
        return resolved;
    }

    private static boolean isUnconfiguredNetdiskLine(MainActivity a, Cms.Site site, Cms.Line line) {
        if (a == null || line == null || line.episodes.isEmpty()) return false;
        if (NetdiskStore.hasExplicitDirectMediaUrl(line)) return false;
        String drive = NetdiskStore.detectLineDriveKey(line);
        if (drive.isEmpty() && !line.episodes.isEmpty() && line.episodes.get(0) != null) {
            drive = NetdiskStore.detectDriveKeyFromEpisodeUrl(line.episodes.get(0).url);
        }
        if (drive.isEmpty() && NetdiskStore.isExtendedNetdiskLine(line)) {
            drive = NetdiskStore.detectExtendedLineDriveKey(line);
            if (drive.isEmpty()) return true;
        }
        return !drive.isEmpty() && !AccountPanel.isDriveReadyForLine(a, site, drive);
    }

    /**
     * Pure-JVM default line selector: (1) explicit per-site default set via {@link
     * PlaybackLineRules#setPreferred} (works even after manual per-site reordering), (2) explicit
     * global preferred line, (3) first non-empty line (already ordered by per-site manual order and
     * global {@link NetdiskStore} drive priority).
     */
    static int resolveDefaultLineIndex(
            List<Cms.Line> lines, org.json.JSONObject siteRule, String globalPreferredLine) {
        if (lines == null || lines.isEmpty()) return 0;
        int sitePrefIdx = PlaybackLineRules.preferredLineIndex(lines, siteRule);
        if (sitePrefIdx >= 0) return sitePrefIdx;
        if (globalPreferredLine != null && !globalPreferredLine.trim().isEmpty()) {
            for (int i = 0; i < lines.size(); i++) {
                Cms.Line l = lines.get(i);
                if (l != null
                        && !l.episodes.isEmpty()
                        && PlaybackLineRules.matchesLine(l, globalPreferredLine)) {
                    return i;
                }
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            Cms.Line l = lines.get(i);
            if (l != null && !l.episodes.isEmpty()) return i;
        }
        return 0;
    }

    static List<Cms.Site> prioritized(MainActivity a, List<Cms.Site> sites) {
        List<Cms.Site> ordered = new ArrayList<>();
        for (Cms.Site site : sites) if (isPreferred(a, site)) ordered.add(site);
        for (Cms.Site site : sites) if (!isPreferred(a, site)) ordered.add(site);
        return ordered;
    }

    static void chooseLine(MainActivity a, Cms.Video video) {
        String[] names = new String[video.lines.size() + 1];
        names[0] = "自动选择";
        String preferred = a.prefs.getString(Prefs.PREFERRED_LINE, "");
        for (int i = 0; i < video.lines.size(); i++) {
            Cms.Line line = video.lines.get(i);
            names[i + 1] = (PlaybackLineRules.matchesLine(line, preferred) ? "★ " : "") + line.name;
        }
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle("默认播放线路")
                .setItems(
                        names,
                        (d, index) -> {
                            clearRecentDefaults(a);
                            a.prefs
                                    .edit()
                                    .putString(
                                            Prefs.PREFERRED_LINE,
                                            index == 0 ? "" : video.lines.get(index - 1).rawName())
                                    .apply();
                            a.toast("已保存，下次打开影片时优先选择；观看记录仍优先续播");
                        })
                .show();
    }
}
