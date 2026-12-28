package com.cloud.movie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.json.JSONObject;

import static com.cloud.movie.OnlineSubtitleDanmakuService.*;

/** Android runs offline. These checks never create model sessions, keys or network traffic. */
public final class MobileAiRetirementChecks {
    private static int checks;

    private static void check(boolean pass, String name) {
        if (!pass) throw new AssertionError(name);
        checks++;
    }

    private static void checkProduction(Path root) throws Exception {
        String[] removed = {
            "AiAssistantService",
            "AiBetaGate",
            "AiAuthManager",
            "AiCinemaCopilot",
            "AiSubtitleTranslator",
            "chat/completions",
            "api.openai.com",
            "openrouter.ai",
            "AI 实验室",
            "AI 找片",
            "AI 双语",
            "AI 净化",
            "SECRET_AI_API_KEY"
        };
        for (String src :
                new String[] {"android-mobile/src/main", "android-tv/src/main", "shared/java"}) {
            try (Stream<Path> walk = Files.walk(root.resolve(src))) {
                for (Path path : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    String name = path.getFileName().toString();
                    if (!name.endsWith(".java") && !name.endsWith(".xml") && !name.endsWith(".kt"))
                        continue;
                    String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                    for (String token : removed) {
                        if (name.contains(token) || text.contains(token)) {
                            throw new AssertionError(path + " still contains " + token);
                        }
                    }
                }
            }
            checks++;
        }
    }

    private static void checkPreferences() {
        List<String> keys = Arrays.asList(Prefs.MOBILE_KEYS);
        for (String old :
                new String[] {
                    "ai_enabled",
                    "ai_provider",
                    "ai_model",
                    "ai_base_url",
                    "ai_translate_sub",
                    "ai_py_security_check",
                    "ai_api_key",
                    "subtitle_bilingual"
                }) {
            check(
                    !keys.contains(old)
                            && Prefs.sanitizeMobileSetting(old, true) == null
                            && Prefs.sanitizeMobileSetting(old, "legacy") == null,
                    "retired preference exposed: " + old);
        }
        check(
                keys.contains("ai_clean_search")
                        && Boolean.FALSE.equals(
                                Prefs.sanitizeMobileSetting(Prefs.CLEAN_SEARCH_TITLE, false)),
                "preserve local search cleanup preference");
        check(
                "decoder,online-sub".equals(Prefs.sanitizeButtonOrder("decoder,ai-sub,online-sub"))
                        && !Prefs.DEFAULT_PLAYER_BUTTON_ORDER.contains("ai-sub"),
                "remove obsolete player button and preserve neighbours");
        for (String q : new String[] {"AI 实验室", "大模型", "OpenAI", "AI 找片"}) {
            check(
                    MobileSettingsIndex.search(q, false).isEmpty()
                            && MobileSettingsIndex.search(q, true).isEmpty(),
                    "retired search result on phone/tablet: " + q);
        }
        check(!MobileSettingsIndex.search("字幕").isEmpty(), "ordinary subtitle settings");
        check(
                Integer.valueOf(0).equals(Prefs.sanitizeMobileSetting(Prefs.EPISODE_CLEAN_MODE, 2))
                        && Prefs.sanitizeMobileSetting(Prefs.EPISODE_CLEAN_MODE, 3) == null,
                "old mode falls back to local cleanup on backup import");
        String raw = "测试剧.S01E02.1080p.WEB-DL.mkv";
        String local = MobileDetailScreen.parseEpisodeDisplay(raw, 2, 0).cleanTitle;
        check(
                !local.isEmpty()
                        && !raw.equals(local)
                        && raw.equals(MobileDetailScreen.parseEpisodeDisplay(raw, 2, 1).cleanTitle)
                        && local.equals(
                                MobileDetailScreen.parseEpisodeDisplay(raw, 2, 2).cleanTitle),
                "fallback on device, original title remains selectable");
        check(
                MobileDetailScreen.nextEpisodeCleanMode(2) == 1
                        && MobileDetailScreen.nextEpisodeCleanMode(1) == 0
                        && MobileDetailScreen.nextEpisodeCleanMode(0) == 1,
                "two mode toggle");
        check(
                UiWidgets.staticSafetyScanPython("print(1)") == null
                        && UiWidgets.staticSafetyScanPython("subprocess.run(args)") != null,
                "keep local warnings for imported scripts");
    }

    private static final class Probe implements PlaybackStateProbe {
        boolean exiting;
        int generation = 6;
        String episode = "episode2";

        public boolean isExiting() {
            return exiting;
        }

        public int currentGeneration() {
            return generation;
        }

        public String currentEpisodeIdentity() {
            return episode;
        }
    }

    private static void checkSubtitleSelection() {
        Probe p = new Probe();
        SubtitleSelectionToken a = beginSubtitleSelection(p.generation, p.episode);
        check(isSelectionStillActive(a, p), "active download");
        SubtitleSelectionToken b = beginSubtitleSelection(p.generation, p.episode);
        check(!isSelectionStillActive(a, p) && isSelectionStillActive(b, p), "new selection");
        p.episode = "episode3";
        check(!isSelectionStillActive(b, p), "changed episode");
        p.episode = "episode2";
        p.generation++;
        check(!isSelectionStillActive(b, p), "changed player");
        p.generation--;
        p.exiting = true;
        check(!isSelectionStillActive(b, p), "exiting");
        p.exiting = false;
        cancelPendingSelection();
        check(!isSelectionStillActive(b, p), "manual cancellation");
    }

    private static void checkExternalTracks() throws Exception {
        JSONObject options = new JSONObject();
        String file = "file:///caption.srt";
        String mime = "application/x-subrip";
        check(MoviePlayer.upsertSubtitleTrackJson(options, file, "字幕", mime, "first"), "insert");
        check(
                !MoviePlayer.upsertSubtitleTrackJson(options, file, "中文字幕", mime, "updated")
                        && "updated"
                                .equals(
                                        options.getJSONArray("subtitles")
                                                .getJSONObject(0)
                                                .getString("id")),
                "same URL updates the track");
        check(
                MoviePlayer.upsertSubtitleTrackJson(
                                options, "file:///another.srt", "中文字幕", mime, "new")
                        && options.getJSONArray("subtitles").length() == 2,
                "same title alone never replaces another subtitle");
        JSONObject external =
                new JSONObject().put("id", 2).put("external", true).put("external-filename", file);
        JSONObject embedded =
                new JSONObject().put("id", 1).put("external", false).put("external-filename", file);
        List<String[]> commands =
                MpvPlayer.planExternalSubtitleUpsertCommands(
                        Arrays.asList(embedded, external), file, "字幕");
        check(
                commands.size() == 2
                        && Arrays.equals(commands.get(0), new String[] {"sub-remove", "2"})
                        && Arrays.equals(
                                commands.get(1), new String[] {"sub-add", file, "select", "字幕"}),
                "MPV keeps embedded subtitles and only replaces the matched external file");
    }

    public static void main(String[] args) throws Exception {
        checkProduction(Paths.get(args[0]));
        checkPreferences();
        checkSubtitleSelection();
        checkExternalTracks();
        System.out.println(
                "ALL PASS (" + checks + " Android retirement and local playback checks)");
    }
}
