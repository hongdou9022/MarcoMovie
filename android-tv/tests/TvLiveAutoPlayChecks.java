package com.cloud.movie.tv;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * Pure-JVM behavioral verification suite covering Codex plan L5 and L6:
 *
 * <ul>
 *   <li>L5: Confirmed-success-only atomic versioned {@link LiveLineMemory.LastSuccessRecord},
 *       browsing isolation, failing channel non-overwrite, preferred succeeding line selection
 *       (across volatile token rotation and same-URL distinct headers), OFF switch list-only,
 *       legacy unverified non-autoplay, privacy mode, catchup exclusion, deleted/disabled source,
 *       hidden group, ambiguity refusal, source edit migration, merge-mode toggle survival, and
 *       audio-only vs unrendered-video {@link PlaybackOutputState} gating.
 *   <li>L6: Consume-once {@link LiveAutoPlayPolicy.AutoPlayIntent}, full return-to-list /
 *       refresh / settings / EPG / back-to-home / re-click lifecycle, cancel-during-load, rapid
 *       double-click suppression, terminal-failure exit to actionable list, and dual-entry
 *       settings + restart persistence contracts.
 * </ul>
 */
public final class TvLiveAutoPlayChecks {
    static int checks;

    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAILED: " + name);
        checks++;
        System.out.println("PASS " + name);
    }

    static String readTvSrc(String fileName) throws Exception {
        Path p = Paths.get("android-tv/src/main/java/com/cloud/movie/tv/" + fileName);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static LiveCatalog.Source mkSource(String name, String url) {
        LiveCatalog.Source s = new LiveCatalog.Source();
        s.name = name;
        s.url = url;
        s.origin = url;
        return s;
    }

    private static LiveCatalog.Stream mkStream(String url, String referer) {
        LiveCatalog.Stream st = new LiveCatalog.Stream();
        st.url = url;
        if (referer != null && !referer.isEmpty()) st.headers.put("Referer", referer);
        return st;
    }

    private static LiveCatalog.Catalog mkTwoLineSourceCatalog(
            String url1, String url2, String ref1, String ref2) {
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        LiveCatalog.Group g = new LiveCatalog.Group();
        g.name = "央视";
        LiveCatalog.Channel c1 = new LiveCatalog.Channel();
        c1.name = "CCTV-1";
        c1.streams.add(mkStream(url1, ref1));
        c1.streams.add(mkStream(url2, ref2));
        LiveCatalog.Channel c2 = new LiveCatalog.Channel();
        c2.name = "CCTV-2";
        c2.streams.add(mkStream("http://example.invalid/c2.m3u8", ""));
        g.channels.add(c1);
        g.channels.add(c2);
        cat.groups.add(g);
        return cat;
    }

    public static void main(String[] args) throws Exception {
        testL5ConfirmedSuccessAndGuards();
        testL6IntentLifecycleAndContracts();
        testFourSwitchCombinationMatrix();
        System.out.println(
                "OK " + checks + " TV live auto-play checks (L5-L6 + 4-combo matrix) passed");
    }

    private static void testL5ConfirmedSuccessAndGuards() throws Exception {
        Map<String, String> backing = new HashMap<>();
        LiveLineMemory.Store store =
                new LiveLineMemory.Store() {
                    @Override
                    public String read(String k) {
                        return backing.getOrDefault(k, "");
                    }

                    @Override
                    public void write(String k, String v) {
                        backing.put(k, v);
                    }
                };
        LiveLineMemory memory = new LiveLineMemory(store);
        LiveCatalog.Source srcA = mkSource("源A", "http://example.invalid/a.m3u?token=secretSrcA");
        LiveCatalog.Source srcB = mkSource("源B", "http://example.invalid/b.m3u");
        List<LiveCatalog.Source> sources = Arrays.asList(srcA, srcB);

        // Legacy record (channel.<uuid> only, no last_success_v1) MUST NOT trigger auto-play
        memory.autoPlayLastChannel(true);
        memory.rememberChannel(srcA.selectionKey(), "cctv-1");
        check(
                memory.lastSuccessRecord() == null
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                        sources, memory.lastSuccessRecord(), true, false)
                                == -1,
                "L5 legacy unverified lastChannel never triggers auto-play without confirmed last_success_v1");

        // Confirmed success on Source A, channel CCTV-1, line 2 (same URL with distinct Referer +
        // secret token)
        LiveCatalog.Catalog rawA =
                mkTwoLineSourceCatalog(
                        "http://example.invalid/cctv1.m3u8?ch=1&token=secret1",
                        "http://example.invalid/cctv1.m3u8?ch=1&token=secret2",
                        "https://ref1.example.invalid",
                        "https://ref2.example.invalid");
        LiveCatalog.Channel ch1 = rawA.groups.get(0).channels.get(0);
        LiveCatalog.Stream line2 = ch1.streams.get(1);
        List<LiveCatalog.Source> shared =
                LiveCatalog.sources(
                        "{\"lives\":[{\"name\":\"同名\",\"key\":\"ct_a\",\"url\":\"https://list.test/live\",\"ua\":\"A\"},"
                                + "{\"name\":\"同名\",\"key\":\"ct_b\",\"url\":\"https://list.test/live\",\"ua\":\"B\"}]}",
                        "https://list.test/config");
        LiveCatalog.Source firstFeed = shared.get(0), secondFeed = shared.get(1);
        List<LiveCatalog.Source> reversed = Arrays.asList(secondFeed.copy(), firstFeed.copy());
        reversed.get(0).name = "已改名";
        check(
                LiveCatalog.findSourceIndex(shared, "ct_b") == 1
                        && LiveCatalog.findSourceIndex(reversed, "ct_b") == 0
                        && "B".equals(reversed.get(0).headers.get("User-Agent"))
                        && LiveCatalog.findSourceIndex(Collections.singletonList(firstFeed), "ct_b")
                                == -1,
                "CT-31 same URL and name keep the requested website source and headers after reorder or rename");
        check(
                LiveCatalog.findSourceIndex(shared, firstFeed.url) == -1
                        && LiveCatalog.findSourceIndex(
                                        Collections.singletonList(secondFeed), secondFeed.url)
                                == 0,
                "CT-31 only an unambiguous legacy URL can identify a source");
        check(
                LiveCatalog.loadFailure(new java.io.IOException("直播列表返回 HTTP 502")).contains("502")
                        && LiveCatalog.loadFailure(new java.net.SocketTimeoutException())
                                .contains("超时")
                        && LiveCatalog.loadFailure(
                                        new javax.net.ssl.SSLHandshakeException("secret"))
                                .contains("证书")
                        && !LiveCatalog.loadFailure(
                                        new java.io.IOException("直播列表返回 HTTP 502 secret"))
                                .contains("secret"),
                "CT-31 live failures identify HTTP, TLS and timeouts without leaking provider data");
        LiveLineMemory.LastSuccessRecord websiteRec =
                LiveLineMemory.buildRecord(
                        secondFeed.selectionKey(), "央视", ch1, line2, "", true, 1_700_000_000_000L);
        LiveLineMemory.LastSuccessRecord oldRec =
                LiveLineMemory.buildRecord(
                        secondFeed.legacySelectionKey(),
                        "央视",
                        ch1,
                        line2,
                        "",
                        true,
                        1_700_000_000_000L);
        check(
                LiveAutoPlayPolicy.resolveTargetSourceIndex(shared, websiteRec, true, false) == 1
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                        reversed, websiteRec, true, false)
                                == 0
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(shared, oldRec, true, false)
                                == 1
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                        Collections.singletonList(firstFeed),
                                        websiteRec,
                                        true,
                                        false)
                                == -1
                        && LivePreferences.resolveInitialSourceIndex(
                                        shared, secondFeed.legacySelectionKey())
                                == 1,
                "CT-31 TV restores scoped channel success with stable and legacy feed keys only");
        check(
                !LiveController.liveFeedId(firstFeed).equals(LiveController.liveFeedId(secondFeed))
                        && LiveController.disabledFeedKeys(shared, Collections.singleton("ct_b"))
                                .equals(Collections.singleton("ct_b")),
                "CT-31 disabling one website feed does not disable its same-URL sibling");
        LiveLineMemory.LastSuccessRecord rec =
                LiveLineMemory.buildRecord(
                        srcA.selectionKey(), "央视", ch1, line2, "", true, 1_700_000_000_000L);
        memory.recordLastSuccess(rec);

        // Verify persisted JSON contains ZERO raw URLs, tokens, Cookies, or Referer headers
        String rawSavedJson = backing.get(LiveLineMemory.LAST_SUCCESS);
        check(
                rawSavedJson != null
                        && !rawSavedJson.contains("secretSrcA")
                        && !rawSavedJson.contains("secret2")
                        && !rawSavedJson.contains("ref2.example.invalid")
                        && !rawSavedJson.contains("http://"),
                "L5 persisted last_success_v1 stores only source-scoped digests and never leaks tokens, headers, or URLs");

        // Browsing Source B and trying a failing channel must NOT overwrite LastSuccessRecord
        boolean failedAttemptAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, false, 10, 10, 5, 5, true, 1, 1);
        boolean catchupAttemptAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, false, true, false, false, true, 10, 10, 5, 5, true, 1, 1);
        boolean privateAttemptAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, true, true, 10, 10, 5, 5, true, 1, 1);
        boolean staleGenAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, true, 11, 10, 5, 5, true, 1, 1);
        boolean staleSessionAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, true, 10, 10, 6, 5, true, 1, 1);
        boolean staleAttemptAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, true, 10, 10, 5, 5, true, 2, 1);
        boolean validSuccessAllowed =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, true, 10, 10, 5, 5, true, 1, 1);
        check(
                !failedAttemptAllowed
                        && !catchupAttemptAllowed
                        && !privateAttemptAllowed
                        && !staleGenAllowed
                        && !staleSessionAllowed
                        && !staleAttemptAllowed
                        && validSuccessAllowed,
                "L5 canCommitPlaybackSuccess rejects failure, catchup, privacy mode, stale generation/session/attempt and accepts confirmed live success");

        // PlaybackOutputState: video track with 0 rendered frames MUST NOT record; first frame &
        // audio-only DO
        PlaybackOutputState videoUnrendered = new PlaybackOutputState(1, false, true);
        videoUnrendered.onDecoderPrepared(100L, true);
        videoUnrendered.onVideoTrackPresence(true, 110L);
        PlaybackOutputState videoRendered = new PlaybackOutputState(2, false, true);
        videoRendered.onSurfaceAttached(1, true, 90L);
        videoRendered.onDecoderPrepared(100L, true);
        videoRendered.onVideoTrackPresence(true, 110L);
        videoRendered.onFirstFrameRendered(1, 200L);
        PlaybackOutputState audioOnly = new PlaybackOutputState(3, false, true);
        audioOnly.onDecoderPrepared(100L, true);
        audioOnly.onVideoTrackPresence(false, 110L);
        check(
                !videoUnrendered.shouldRecordLiveSuccess()
                        && videoRendered.shouldRecordLiveSuccess()
                        && audioOnly.shouldRecordLiveSuccess(),
                "L5 PlaybackOutputState confirms first-frame video or confirmed audio-only radio, never unrendered video");

        // Re-open memory (simulated restart) and resolve target source & line 2 (even with rotated
        // volatile token!)
        LiveLineMemory reopened = new LiveLineMemory(store);
        LiveLineMemory.LastSuccessRecord restored = reopened.lastSuccessRecord();
        int resolvedSrcIdx =
                LiveAutoPlayPolicy.resolveTargetSourceIndex(sources, restored, true, false);
        check(
                reopened.autoPlayLastChannel() && resolvedSrcIdx == 0,
                "L5 auto-play ON resolves Source A (not browsed Source B) and persists across restart");

        LiveCatalog.Catalog rotatedTokenA =
                mkTwoLineSourceCatalog(
                        "http://example.invalid/cctv1.m3u8?ch=1&token=newToken1",
                        "http://example.invalid/cctv1.m3u8?ch=1&token=newToken2",
                        "https://ref1.example.invalid",
                        "https://ref2.example.invalid");
        LiveSession sessionA = new LiveSession(srcA, rotatedTokenA);
        LiveAutoPlayPolicy.ResolvedTarget target =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        srcA, 0, sessionA, Collections.emptySet(), restored, "", u -> u);
        check(
                target != null
                        && "CCTV-1".equals(target.channel.name)
                        && target.streamIndex == 1
                        && "https://ref2.example.invalid"
                                .equals(target.stream.headers.get("Referer")),
                "L5 resolves Source A CCTV-1 and prefers succeeding line 2 even after volatile token rotation");

        // Switch OFF, Privacy Mode, Deleted Source, Hidden Group all refuse auto-play (never guess
        // channel 1)
        check(
                LiveAutoPlayPolicy.resolveTargetSourceIndex(sources, restored, false, false) == -1
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                        sources, restored, true, true)
                                == -1
                        && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                        Collections.singletonList(srcB), restored, true, false)
                                == -1,
                "L5 switch OFF, privacy mode, and deleted/disabled source return -1 without guessing");

        LiveSession hiddenSession =
                new LiveSession(
                        srcA,
                        rotatedTokenA,
                        Collections.singleton("cctv-1"),
                        Collections.singleton("央视"),
                        Collections.emptyMap());
        LiveAutoPlayPolicy.ResolvedTarget hiddenTarget =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        srcA, 0, hiddenSession, Collections.singleton("央视"), restored, "", u -> u);
        check(
                hiddenTarget == null,
                "L5 hidden group refuses auto-play even if channel was favorited");

        // Ambiguous duplicate channels with unmatching streams refuse to guess
        LiveCatalog.Catalog ambigCat = new LiveCatalog.Catalog();
        LiveCatalog.Group ag = new LiveCatalog.Group();
        ag.name = "央视";
        LiveCatalog.Channel dup1 = new LiveCatalog.Channel();
        dup1.name = "CCTV-1";
        dup1.streams.add(mkStream("http://example.invalid/other1.m3u8", ""));
        LiveCatalog.Channel dup2 = new LiveCatalog.Channel();
        dup2.name = "CCTV-1";
        dup2.streams.add(mkStream("http://example.invalid/other2.m3u8", ""));
        ag.channels.add(dup1);
        ag.channels.add(dup2);
        ambigCat.groups.add(ag);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                srcA,
                                0,
                                new LiveSession(srcA, ambigCat),
                                Collections.emptySet(),
                                restored,
                                "",
                                u -> u)
                        == null,
                "L5 ambiguous channel match refuses to guess wrong channel");

        // Survives merge ON <-> OFF toggle via mergeKey + stream disambiguation
        LiveCatalog.Catalog splitRaw = new LiveCatalog.Catalog();
        LiveCatalog.Group sg = new LiveCatalog.Group();
        sg.name = "央视";
        LiveCatalog.Channel row1 = new LiveCatalog.Channel();
        row1.name = "CCTV-1";
        row1.streams.add(
                mkStream(
                        "http://example.invalid/cctv1.m3u8?ch=1&token=tA",
                        "https://ref1.example.invalid"));
        LiveCatalog.Channel row2 = new LiveCatalog.Channel();
        row2.name = "CCTV-1 高清";
        row2.streams.add(
                mkStream(
                        "http://example.invalid/cctv1.m3u8?ch=1&token=tB",
                        "https://ref2.example.invalid"));
        sg.channels.add(row1);
        sg.channels.add(row2);
        splitRaw.groups.add(sg);
        LiveCatalog.Catalog unmergedSplit =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        splitRaw,
                        "源A",
                        srcA.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Catalog mergedSplit =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        splitRaw,
                        "源A",
                        srcA.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        // Recorded in merged mode -> turn merge OFF -> disambiguates exact raw row2 holding line 2!
        LiveAutoPlayPolicy.ResolvedTarget afterUnmerge =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        srcA,
                        0,
                        new LiveSession(srcA, unmergedSplit),
                        Collections.emptySet(),
                        restored,
                        "",
                        u -> u);
        // Recorded on row2 in unmerged mode -> turn merge ON -> resolves merged channel & line 2!
        LiveLineMemory.LastSuccessRecord unmergedRec =
                LiveLineMemory.buildRecord(
                        srcA.selectionKey(),
                        "央视",
                        unmergedSplit.groups.get(0).channels.get(1),
                        unmergedSplit.groups.get(0).channels.get(1).streams.get(0),
                        "",
                        false,
                        1_700_000_000_100L);
        LiveAutoPlayPolicy.ResolvedTarget afterMerge =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        srcA,
                        0,
                        new LiveSession(srcA, mergedSplit),
                        Collections.emptySet(),
                        unmergedRec,
                        "",
                        u -> u);
        check(
                afterUnmerge != null
                        && "CCTV-1 高清".equals(afterUnmerge.channel.name)
                        && afterMerge != null
                        && "CCTV-1".equals(afterMerge.channel.name)
                        && "https://ref2.example.invalid"
                                .equals(afterMerge.stream.headers.get("Referer")),
                "L5 target resolution survives single-source merge ON <-> OFF toggle in both directions");

        // Source URL edit migration preserves auto-play resolution
        String editedUrl = "http://example.invalid/a-renamed.m3u";
        reopened.migrateSourceScope(srcA.selectionKey(), editedUrl);
        LiveCatalog.Source editedSrc = mkSource("源A", editedUrl);
        check(
                LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                Arrays.asList(srcB, editedSrc),
                                reopened.lastSuccessRecord(),
                                true,
                                false)
                        == 1,
                "L5 editing a live source URL migrates LastSuccessRecord source scope cleanly");

        // Item 1: Strict stable-ID conflict rejection & cross-group name-only refusal
        String m3uHead = "#EXTM3U\n";
        LiveCatalog.Source idSrc = mkSource("身份测试源", "https://example.invalid/id-feed");
        LiveCatalog.Catalog origN1Cat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel origN1 = origN1Cat.groups.get(0).channels.get(0);
        LiveLineMemory.LastSuccessRecord recN1 =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(), "A", origN1, origN1.streams.get(0), "", true, 1000L);
        String[][] conflictingCases = {
            {"A", "N2", "n2"},
            {"B", "N2", "n2"},
            {"A", "N2", "n1"} // same URL, different stable ID!
        };
        for (String[] tc : conflictingCases) {
            LiveCatalog.Catalog repCat =
                    LiveQualityPolicy.deriveSingleSourceCatalog(
                            LiveCatalog.parse(
                                    m3uHead
                                            + "#EXTINF:-1 group-title=\""
                                            + tc[0]
                                            + "\" tvg-id=\""
                                            + tc[1]
                                            + "\",新闻\nhttps://example.invalid/"
                                            + tc[2]
                                            + "\n",
                                    idSrc.url,
                                    Collections.emptyMap()),
                            idSrc.name,
                            idSrc.selectionKey(),
                            "",
                            false,
                            Collections.emptyMap(),
                            true,
                            true);
            LiveAutoPlayPolicy.ResolvedTarget wrongHit =
                    LiveAutoPlayPolicy.resolveTargetChannel(
                            idSrc,
                            0,
                            new LiveSession(idSrc, repCat),
                            Collections.emptySet(),
                            recN1,
                            "",
                            u -> u);
            check(
                    wrongHit == null,
                    "L5 stable ID conflict ("
                            + tc[0]
                            + "/"
                            + tc[1]
                            + "/"
                            + tc[2]
                            + ") strictly refuses auto-play");
        }
        // Legitimate group rename with matching stable ID still resolves uniquely
        LiveCatalog.Catalog movedN1Cat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A改名\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1_new\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveAutoPlayPolicy.ResolvedTarget movedN1Hit =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        idSrc,
                        0,
                        new LiveSession(idSrc, movedN1Cat),
                        Collections.emptySet(),
                        recN1,
                        "",
                        u -> u);
        check(
                movedN1Hit != null
                        && "N1".equals(movedN1Hit.channel.id)
                        && "A改名".equals(movedN1Hit.groupName),
                "L5 moved group with identical stable ID resolves uniquely");

        // Deleted group A with ID-less channel MUST NOT match unrelated group B with same display
        // name and different URL
        LiveCatalog.Catalog noIdA =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel noIdCh = noIdA.groups.get(0).channels.get(0);
        LiveLineMemory.LastSuccessRecord noIdRec =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(), "A", noIdCh, noIdCh.streams.get(0), "", true, 1000L);
        LiveCatalog.Catalog unrelatedB =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"\",新闻\nhttps://example.invalid/other\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Catalog movedSameStreamB =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, unrelatedB),
                                        Collections.emptySet(),
                                        noIdRec,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, movedSameStreamB),
                                        Collections.emptySet(),
                                        noIdRec,
                                        "",
                                        u -> u)
                                != null,
                "L5 deleted group refuses name-only cross-group guess when URL differs, and allows only verified stream match");

        // Item 4: Production manual line preference resolver distinguishes same-URL different
        // Referer / playerType
        String twoHeadersM3u =
                m3uHead
                        + "#EXTINF:-1 group-title=\"A\",新闻\n"
                        + "#EXTVLCOPT:http-referrer=https://one.example.invalid/\n"
                        + "https://example.invalid/n1\n"
                        + "#EXTINF:-1 group-title=\"A\",新闻\n"
                        + "#EXTVLCOPT:http-referrer=https://two.example.invalid/\n"
                        + "https://example.invalid/n1\n";
        LiveCatalog.Catalog hdrCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(twoHeadersM3u, idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel hdrCh = hdrCat.groups.get(0).channels.get(0);
        LiveCatalog.Stream hdrSecond = hdrCh.streams.get(1);
        List<LiveQualityPolicy.QualityLine> hdrLines =
                LiveQualityPolicy.selectableLines(hdrCh.streams, "", u -> u);
        LiveLineMemory.LastSuccessRecord hdrRec =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(), "A", hdrCh, hdrSecond, "", true, 1000L);
        Map<String, String> prefMap = new HashMap<>();
        LiveLineMemory prefMem =
                new LiveLineMemory(
                        new LiveLineMemory.Store() {
                            @Override
                            public String read(String k) {
                                return prefMap.getOrDefault(k, "");
                            }

                            @Override
                            public void write(String k, String v) {
                                prefMap.put(k, v);
                            }
                        });
        // Legacy URL-only preference on same-URL lines must NOT blindly return wrong line 0
        prefMem.rememberStream(hdrRec.channelKey, hdrRec.streamMetricKey);
        LiveCatalog.Stream legacyAmbiguous =
                prefMem.resolvePreferredStream(idSrc.selectionKey(), "A", hdrCh, hdrLines, "");
        // Scoped full-line manual preference MUST restore exact line 2 (Referer two) for ordinary
        // play
        prefMem.rememberPreferredStream(
                idSrc.selectionKey(), "A", hdrRec.channelKey, hdrRec.lineDigest);
        LiveCatalog.Stream resolvedManual =
                prefMem.resolvePreferredStream(idSrc.selectionKey(), "A", hdrCh, hdrLines, "");
        // Group B must NOT inherit group A's scoped manual preference
        LiveCatalog.Stream resolvedOtherGroup =
                prefMem.resolvePreferredStream(idSrc.selectionKey(), "B", hdrCh, hdrLines, "");
        check(
                legacyAmbiguous == null
                        && resolvedManual == hdrSecond
                        && "https://two.example.invalid/"
                                .equals(resolvedManual.headers.get("Referer"))
                        && resolvedOtherGroup == null,
                "L5 production LiveLineMemory.resolvePreferredStream restores exact same-URL Referer line independently per source+group");

        // Round 4 P0-2: Legacy v1 JSON missing "cid" but having "ck": "N1|新闻" MUST NOT misplay
        // A/N2/n2
        String legacyV1Json =
                "{\"mm\":true,\"cd\":\"9d3ed130cabd65a35a6c8e588dcab21b52e5e9257cec6020d7aa9737f7705497\","
                        + "\"s\":\""
                        + LiveLineMemory.sourceScopeDigest(idSrc.selectionKey())
                        + "\",\"v\":1,\"g\":\"A\",\"ck\":\"N1|新闻\","
                        + "\"ld\":\"bef4bad6931a0099c95c0034c9074de086e8bd030f77dfb906a80047ac18c03d\","
                        + "\"sm\":\"9ab11ce9e850ebaa70cdc75c\",\"mk\":\"新闻\",\"ts\":1000}";
        LiveLineMemory.LastSuccessRecord v1Rec =
                LiveLineMemory.LastSuccessRecord.fromJson(legacyV1Json);
        LiveCatalog.Catalog n2OnlyCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N2\",新闻\nhttps://example.invalid/n2\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Catalog n1RotatedCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1_new\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        check(
                v1Rec != null
                        && "n1".equals(v1Rec.stableChannelId)
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, n2OnlyCat),
                                        Collections.emptySet(),
                                        v1Rec,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, n1RotatedCat),
                                        Collections.emptySet(),
                                        v1Rec,
                                        "",
                                        u -> u)
                                != null,
                "L5 Round4 legacy v1 record missing cid infers N1 from ck, stops on N2, and still resolves N1");

        // Round 4 P0-2: Merge OFF, watched ID-less n2 removed while unrelated same-name n1 remains
        // -> MUST stop
        LiveCatalog.Catalog twoUnmerged =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n"
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n2\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Channel unmergedN2 = twoUnmerged.groups.get(0).channels.get(1);
        LiveLineMemory.LastSuccessRecord recUnmergedN2 =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(),
                        "A",
                        unmergedN2,
                        unmergedN2.streams.get(0),
                        "",
                        false,
                        1000L);
        LiveCatalog.Catalog onlyN1Unmerged =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Catalog rotatedN2Unmerged =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n2?token=rotated999\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, onlyN1Unmerged),
                                        Collections.emptySet(),
                                        recUnmergedN2,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, rotatedN2Unmerged),
                                        Collections.emptySet(),
                                        recUnmergedN2,
                                        "",
                                        u -> u)
                                != null,
                "L5 Round4 merge OFF stops when watched ID-less n2 is removed (never plays n1) while still allowing volatile token rotation on n2");

        // Round 4 P0-2: ID-less A -> B same URL different Referer MUST stop (never relax digest
        // mismatch to metricKey)
        LiveCatalog.Catalog grpARef1 =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\",新闻\n"
                                        + "#EXTVLCOPT:http-referrer=https://one.example.invalid/\n"
                                        + "https://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel chARef1 = grpARef1.groups.get(0).channels.get(0);
        LiveLineMemory.LastSuccessRecord recARef1 =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(),
                        "A",
                        chARef1,
                        chARef1.streams.get(0),
                        "",
                        true,
                        1000L);
        LiveCatalog.Catalog grpBRef2 =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"B\",新闻\n"
                                        + "#EXTVLCOPT:http-referrer=https://two.example.invalid/\n"
                                        + "https://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                idSrc,
                                0,
                                new LiveSession(idSrc, grpBRef2),
                                Collections.emptySet(),
                                recARef1,
                                "",
                                u -> u)
                        == null,
                "L5 Round4 ID-less cross-group same URL with different Referer strictly stops without relaxing to URL metricKey");

        // Round 4 P1-4: New manual preference saved on Feed A MUST NOT leak onto Feed B sharing
        // channelKey + one URL
        LiveCatalog.Catalog feedAB =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n"
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n2\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel chAB = feedAB.groups.get(0).channels.get(0);
        LiveLineMemory.LastSuccessRecord prefRecA =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(), "A", chAB, chAB.streams.get(1), "", true, 1000L);
        prefMem.rememberPreferredStream(
                idSrc.selectionKey(), "A", prefRecA.channelKey, prefRecA.lineDigest);
        prefMem.rememberStream(prefRecA.channelKey, prefRecA.streamMetricKey);
        String feedBUrl = "https://example.invalid/feed-b";
        LiveCatalog.Catalog feedBCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/otherFirst\n"
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n2\n",
                                feedBUrl,
                                Collections.emptyMap()),
                        "second",
                        feedBUrl,
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Channel chFeedB = feedBCat.groups.get(0).channels.get(0);
        LiveCatalog.Stream leakedToB =
                prefMem.resolvePreferredStream(
                        feedBUrl,
                        "A",
                        chFeedB,
                        LiveQualityPolicy.selectableLines(chFeedB.streams, "", u -> u),
                        "");
        LiveCatalog.Stream intactOnA =
                prefMem.resolvePreferredStream(
                        idSrc.selectionKey(),
                        "A",
                        chAB,
                        LiveQualityPolicy.selectableLines(chAB.streams, "", u -> u),
                        "");
        check(
                leakedToB == null && intactOnA == chAB.streams.get(1),
                "L5 Round4 v2 manual preference on Feed A does not leak onto Feed B sharing N1 and one URL");

        // Round 4 P0-1: 2,000-channel unmatched lookup with old group present AND deleted must stay
        // sub-millisecond/fast
        StringBuilder bigM3u = new StringBuilder(m3uHead);
        for (int i = 0; i < 2000; i++) {
            bigM3u.append("#EXTINF:-1 group-title=\"B\" tvg-id=\"\",Station ")
                    .append(i)
                    .append("\nhttps://example.invalid/n")
                    .append(i)
                    .append('\n');
        }
        LiveCatalog.Catalog bigUnmatched =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(bigM3u.toString(), idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveSession bigSession = new LiveSession(idSrc, bigUnmatched);
        for (int w = 0; w < 3; w++) {
            LiveAutoPlayPolicy.resolveTargetChannel(
                    idSrc, 0, bigSession, Collections.emptySet(), noIdRec, "", u -> u);
        }
        long lookupStart = System.nanoTime();
        LiveAutoPlayPolicy.ResolvedTarget bigMiss =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        idSrc, 0, bigSession, Collections.emptySet(), noIdRec, "", u -> u);
        long lookupMs = (System.nanoTime() - lookupStart) / 1_000_000L;
        check(
                bigMiss == null && lookupMs < 15L,
                "L5 Round4 2,000-channel deleted-group lookup pre-filters cheaply without hashing unrelated rows ("
                        + lookupMs
                        + " ms)");

        // Round 5 P0-3 Case 1: Cross-group ambiguity must stop uniformly regardless of group order
        // (B has 2 rows of N1 + C has 1 row of N1 -> MUST stop in BOTH B-then-C and C-then-B
        // order!)
        LiveCatalog.Catalog origN1UnmergedCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Channel origN1Unmerged = origN1UnmergedCat.groups.get(0).channels.get(0);
        LiveLineMemory.LastSuccessRecord recN1Unmerged =
                LiveLineMemory.buildRecord(
                        idSrc.selectionKey(),
                        "A",
                        origN1Unmerged,
                        origN1Unmerged.streams.get(0),
                        "",
                        false,
                        1000L);
        String ambBC =
                m3uHead
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/b1\n"
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/b2\n"
                        + "#EXTINF:-1 group-title=\"C\" tvg-id=\"N1\",新闻\nhttps://example.invalid/c1\n";
        String ambCB =
                m3uHead
                        + "#EXTINF:-1 group-title=\"C\" tvg-id=\"N1\",新闻\nhttps://example.invalid/c1\n"
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/b1\n"
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/b2\n";
        String mirrorBC =
                m3uHead
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/b1\n"
                        + "#EXTINF:-1 group-title=\"C\" tvg-id=\"N1\",新闻\nhttps://example.invalid/c1\n";
        String uniqueMovedB =
                m3uHead
                        + "#EXTINF:-1 group-title=\"B\" tvg-id=\"N1\",新闻\nhttps://example.invalid/n1\n";
        LiveCatalog.Catalog ambBCCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(ambBC, idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Catalog ambCBCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(ambCB, idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Catalog mirrorBCCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(mirrorBC, idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveCatalog.Catalog uniqueMovedBCat =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(uniqueMovedB, idSrc.url, Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        false);
        LiveAutoPlayPolicy.ResolvedTarget uniqueMovedHit =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        idSrc,
                        0,
                        new LiveSession(idSrc, uniqueMovedBCat),
                        Collections.emptySet(),
                        recN1Unmerged,
                        "",
                        u -> u);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, ambBCCat),
                                        Collections.emptySet(),
                                        recN1Unmerged,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, ambCBCat),
                                        Collections.emptySet(),
                                        recN1Unmerged,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, mirrorBCCat),
                                        Collections.emptySet(),
                                        recN1Unmerged,
                                        "",
                                        u -> u)
                                == null
                        && uniqueMovedHit != null
                        && "B".equals(uniqueMovedHit.groupName),
                "L5 Round5 cross-group ambiguity (B[2]+C[1], swapped C[1]+B[2], and B[1]+C[1]) strictly stops while unique moved N1 still resolves");

        // Round 5 P0-3 Case 2: Merge ALWAYS ON, old ID-less channel replaced by new stable ID N2 +
        // new URL MUST stop
        // while volatile token rotation on the same ID-less stream and same-ID URL swap both remain
        // playable.
        LiveCatalog.Catalog idlessReplacedByN2 =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"N2\",新闻\nhttps://example.invalid/other\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Catalog idlessReplacedOtherUrl =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/other\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        LiveCatalog.Catalog idlessTokenRotated =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        LiveCatalog.parse(
                                m3uHead
                                        + "#EXTINF:-1 group-title=\"A\" tvg-id=\"\",新闻\nhttps://example.invalid/n1?token=fresh123\n",
                                idSrc.url,
                                Collections.emptyMap()),
                        idSrc.name,
                        idSrc.selectionKey(),
                        "",
                        false,
                        Collections.emptyMap(),
                        true,
                        true);
        check(
                LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, idlessReplacedByN2),
                                        Collections.emptySet(),
                                        noIdRec,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, idlessReplacedOtherUrl),
                                        Collections.emptySet(),
                                        noIdRec,
                                        "",
                                        u -> u)
                                == null
                        && LiveAutoPlayPolicy.resolveTargetChannel(
                                        idSrc,
                                        0,
                                        new LiveSession(idSrc, idlessTokenRotated),
                                        Collections.emptySet(),
                                        noIdRec,
                                        "",
                                        u -> u)
                                != null,
                "L5 Round5 merged ID-less channel stops on new stable ID or unrelated URL replacement while keeping volatile token rotation playable");
    }

    private static void testL6IntentLifecycleAndContracts() throws Exception {
        // 1. One-shot consume-once semantics across explicit click -> player -> back -> refresh ->
        // re-click
        LiveAutoPlayPolicy.AutoPlayIntent click1 = new LiveAutoPlayPolicy.AutoPlayIntent(1L, 10);
        check(
                click1.isActive(10)
                        && !click1.isActive(11)
                        && click1.consume(10)
                        && !click1.consume(10)
                        && !click1.isActive(10),
                "L6 AutoPlayIntent consumes at most once on matching generation and rejects repeat consumption");

        // 2. Back during cold load / user action invalidates intent before late callback arrives
        LiveAutoPlayPolicy.AutoPlayIntent loadingIntent =
                new LiveAutoPlayPolicy.AutoPlayIntent(2L, 20);
        loadingIntent.invalidate();
        check(
                !loadingIntent.isActive(20) && !loadingIntent.consume(20),
                "L6 Back or user action during cold load invalidates intent so late callbacks never hijack playback");

        // 3. Return focus round-trip: save return focus before play -> Back pops list to exact
        // group & channel
        TvLiveReturnFocus.clearReturnFocus();
        LiveCatalog.Catalog cat =
                mkTwoLineSourceCatalog(
                        "http://example.invalid/c1a.m3u8",
                        "http://example.invalid/c1b.m3u8",
                        "",
                        "");
        LiveCatalog.Channel c2 = cat.groups.get(0).channels.get(1);
        TvLiveReturnFocus.rememberReturnFocus("src://a", "央视", "cctv-2", c2);
        TvV17LiveScreen.ReturnFocusState st = TvLiveReturnFocus.peekReturnFocus();
        TvV17LiveScreen.ReturnFocusMatch match =
                TvLiveReturnFocus.resolveReturnFocus(cat.groups, st);
        check(
                match != null
                        && match.groupIndex == 0
                        && "央视".equals(match.groupName)
                        && match.channelIndex == 1
                        && "cctv-2".equals(match.channelOrderKey),
                "L6 return focus restores exact source, group, and channel on first Back from player");
        TvLiveReturnFocus.clearReturnFocus();

        // 3b. Item 6: PrePlayerRecovery single-shot generation+attempt guarded recovery for
        // WebView/Emby pre-player failures
        final int[] restoreCount = {0};
        LiveAutoPlayPolicy.PrePlayerRecovery recOk =
                new LiveAutoPlayPolicy.PrePlayerRecovery(42, 7, () -> restoreCount[0]++);
        check(
                !recOk.trigger(41, 7)
                        && !recOk.trigger(42, 8)
                        && restoreCount[0] == 0
                        && recOk.trigger(42, 7)
                        && restoreCount[0] == 1
                        && !recOk.trigger(42, 7)
                        && restoreCount[0] == 1,
                "L6 PrePlayerRecovery rejects stale generation/attempt and restores channel list exactly once");
        LiveAutoPlayPolicy.PrePlayerRecovery recCancelled =
                new LiveAutoPlayPolicy.PrePlayerRecovery(42, 9, () -> restoreCount[0]++);
        recCancelled.cancel();
        check(
                !recCancelled.trigger(42, 9) && restoreCount[0] == 1,
                "L6 cancelled PrePlayerRecovery (after player opens or Back) never restores late");

        // 4. Source contracts across HomeDock, TvAccountPage, MainActivity, LiveController,
        // PlaybackController, TvV17LiveScreen
        String dockSrc = readTvSrc("HomeDock.java");
        String accountSrc = readTvSrc("TvAccountPage.java");
        String mainSrc = readTvSrc("MainActivity.java");
        String liveCtrlSrc = readTvSrc("LiveController.java");
        String playCtrlSrc = readTvSrc("PlaybackController.java");
        String liveScreenSrc = readTvSrc("TvV17LiveScreen.java");
        check(
                dockSrc.contains("a::openLiveFromEntryClick")
                        && dockSrc.contains("actions[i] = liveAction;")
                        && accountSrc.contains(
                                "a.openWebsiteLive(live.optString(\"key\"), live.optString(\"url\"))")
                        && mainSrc.contains(
                                "target.websiteLiveKey = sources.get(index).selectionKey();")
                        && liveScreenSrc.contains("a.current.websiteLiveKey = null;")
                        && liveScreenSrc.contains(
                                "websiteKey == null ? LiveController.sourcesFor(a) : LiveController.rawSourcesFor(a)")
                        && liveScreenSrc.contains(
                                "requestedIndex = LiveCatalog.findSourceIndex(sources, websiteKey)")
                        && liveScreenSrc.contains("activeSourceIdx = requestedIndex;")
                        && mainSrc.contains("void openLiveFromEntryClick()")
                        && mainSrc.contains("new Screen(this::liveSources)")
                        && mainSrc.contains("invalidateLiveAutoPlayIntents()")
                        && mainSrc.contains("consumeLiveAutoPlayIntent()"),
                "L6 HomeDock auto-play and explicit account source are separate one-shot intents");
        check(
                liveCtrlSrc.contains("commitConfirmedLiveSuccess(")
                        && liveCtrlSrc.contains("onLiveFailoverAdvanced(")
                        && liveCtrlSrc.contains("handleAutoPlayTerminalFailure(")
                        && playCtrlSrc.contains("LiveController.commitConfirmedLiveSuccess(")
                        && playCtrlSrc.contains("LiveController.onLiveFailoverAdvanced(")
                        && playCtrlSrc.contains("LiveController.handleAutoPlayTerminalFailure("),
                "L6 PlaybackController and LiveController gate recording on confirmed output, preserve manual preference across failover, and exit to list on terminal failure");
        String controlsSrc = readTvSrc("PlaybackControls.java");
        String switcherSrc = readTvSrc("TvInPlayerSourceSwitcher.java");
        check(
                liveScreenSrc.contains("loadAutoPlayTargetSource()")
                        && liveScreenSrc.contains("finishAutoPlayTargetLoad(")
                        && liveScreenSrc.contains("recoverListAfterAutoPlayFailure(")
                        && liveScreenSrc.contains("prepareCatalogOffUi(")
                        && liveScreenSrc.contains("setLiveAutoPlayRecovery(")
                        && liveScreenSrc.contains("正在直达上次频道")
                        && liveScreenSrc.contains("cancelAutoPlayIntent()")
                        && liveCtrlSrc.contains("rememberPreferredStream(")
                        && liveCtrlSrc.contains("resolvePreferredStream(")
                        && !liveCtrlSrc.contains("memory.rememberStream(")
                        && liveCtrlSrc.contains("CatalogCache")
                        && playCtrlSrc.contains("a.pendingLiveAttempt = null;")
                        && controlsSrc.contains(
                                "LiveController.tuneLive(a, a.liveSession.index, qChoice)")
                        && switcherSrc.contains(
                                "LiveController.tuneLive(a, a.liveSession.index, qChoice)")
                        && !liveScreenSrc.contains(
                                "if (initial && !returning && last != null && LiveController.lineMemory(a).autoPlayLastChannel())"),
                "L6 TvV17LiveScreen, LiveController, PlaybackController, PlaybackControls, and TvInPlayerSourceSwitcher wire unified tuneLive, off-UI session prep, pre-player recovery, and exit cleanup");
    }

    /**
     * End-to-end pure-JVM behavioral verification of all 4 combinations of the two independent TV
     * live switches: (mergeSameName: OFF/ON) x (autoPlayLastChannel: OFF/ON), covering first-ever
     * entry, confirmed playback & line-2 persistence, Back-from-player non-looping focus restore,
     * Home re-entry, switch toggling cross-mode survival, channel deletion/ambiguity recovery, and
     * playback failover without clobbering manual stream preference.
     */
    private static void testFourSwitchCombinationMatrix() throws Exception {
        final String rawM3u =
                "#EXTM3U\n"
                        + "#EXTINF:-1 tvg-id=\"cctv11\" group-title=\"央视\",CCTV-11（1080P）\n"
                        + "#EXTVLCOPT:http-referrer=https://ref-a.example.invalid\n"
                        + "http://stream.example.invalid/cctv11_l1.m3u8?token=t1\n"
                        + "#EXTINF:-1 tvg-id=\"cctv11\" group-title=\"央视\",CCTV-11（720P）\n"
                        + "#EXTVLCOPT:http-referrer=https://ref-b.example.invalid\n"
                        + "http://stream.example.invalid/cctv11_l2.m3u8?token=t2\n"
                        + "#EXTINF:-1 tvg-id=\"cctv1\" group-title=\"央视\",CCTV-1\n"
                        + "http://stream.example.invalid/cctv1.m3u8\n";
        final LiveCatalog.Source src = mkSource("实测源", "http://feed.example.invalid/tv.m3u");
        final List<LiveCatalog.Source> sources = Collections.singletonList(src);

        boolean[][] combos = {
            {false, false}, // Combo 1: merge=OFF, autoPlay=OFF
            {false, true}, // Combo 2: merge=OFF, autoPlay=ON
            {true, false}, // Combo 3: merge=ON,  autoPlay=OFF
            {true, true} // Combo 4: merge=ON,  autoPlay=ON
        };

        for (boolean[] combo : combos) {
            final boolean mergeOn = combo[0];
            final boolean autoOn = combo[1];
            final String label =
                    "[merge="
                            + (mergeOn ? "ON" : "OFF")
                            + ", auto="
                            + (autoOn ? "ON" : "OFF")
                            + "]";
            Map<String, String> backing = new HashMap<>();
            LiveLineMemory memory =
                    new LiveLineMemory(
                            new LiveLineMemory.Store() {
                                @Override
                                public String read(String k) {
                                    return backing.getOrDefault(k, "");
                                }

                                @Override
                                public void write(String k, String v) {
                                    backing.put(k, v);
                                }
                            });
            memory.mergeSameName(mergeOn);
            memory.autoPlayLastChannel(autoOn);

            LiveCatalog.Catalog cat =
                    LiveQualityPolicy.deriveSingleSourceCatalog(
                            LiveCatalog.parse(rawM3u, src.url, Collections.emptyMap()),
                            src.name,
                            src.selectionKey(),
                            "",
                            false,
                            Collections.emptyMap(),
                            true,
                            mergeOn);
            LiveSession session = new LiveSession(src, cat);
            LiveCatalog.Group cctvGroup = session.displayGroups.get(0);

            // (a) Verify catalog channel layout matches merge switch
            check(
                    mergeOn
                            ? (cctvGroup.channels.size() == 2
                                    && cctvGroup.channels.get(0).streams.size() == 2)
                            : (cctvGroup.channels.size() == 3
                                    && cctvGroup.channels.get(0).streams.size() == 1
                                    && cctvGroup.channels.get(1).streams.size() == 1),
                    label
                            + " catalog structure honors mergeSameName setting without dropping lines");

            // (b) First-ever entry with no saved LastSuccessRecord: never auto-plays in any combo
            check(
                    memory.lastSuccessRecord() == null
                            && LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                            sources,
                                            memory.lastSuccessRecord(),
                                            memory.autoPlayLastChannel(),
                                            false)
                                    == -1,
                    label + " first-ever Live entry opens channel list cleanly with no auto-play");

            // (c) Simulate selecting CCTV-11 Line 2 (or Row 2 when unmerged) and confirming
            // playback
            LiveCatalog.Channel playedChannel =
                    mergeOn ? cctvGroup.channels.get(0) : cctvGroup.channels.get(1);
            LiveCatalog.Stream playedStream =
                    mergeOn ? playedChannel.streams.get(1) : playedChannel.streams.get(0);
            String playedOrderKey =
                    LivePreferences.channelOrderKeyAt(cctvGroup.channels, mergeOn ? 0 : 1);

            // Pre-confirmation (outputShouldRecord=false) MUST NOT commit LastSuccessRecord
            check(
                    !LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                                    true, true, false, false, false, false, 10, 10, 1, 1, true, 1,
                                    1)
                            && LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                                    true, true, false, false, false, true, 10, 10, 1, 1, true, 1,
                                    1),
                    label + " LastSuccessRecord commits strictly after confirmed playback output");

            LiveLineMemory.LastSuccessRecord rec =
                    LiveLineMemory.buildRecord(
                            src.selectionKey(),
                            cctvGroup.name,
                            playedChannel,
                            playedStream,
                            "",
                            mergeOn,
                            1_700_000_100_000L);
            memory.recordLastSuccess(rec);
            memory.rememberPreferredStream(
                    src.selectionKey(), cctvGroup.name, rec.channelKey, rec.lineDigest);

            // (d) BACK from player -> NO new AutoPlayIntent, return focus restores exact group &
            // row
            TvLiveReturnFocus.clearReturnFocus();
            TvLiveReturnFocus.rememberReturnFocus(
                    src.selectionKey(), cctvGroup.name, playedOrderKey, playedChannel);
            TvV17LiveScreen.ReturnFocusMatch backFocus =
                    TvLiveReturnFocus.resolveReturnFocus(
                            session.displayGroups, TvLiveReturnFocus.peekReturnFocus());
            check(
                    backFocus != null
                            && backFocus.groupIndex == 0
                            && backFocus.channelIndex == (mergeOn ? 0 : 1)
                            && playedOrderKey.equals(backFocus.channelOrderKey),
                    label
                            + " Back from player restores exact group & channel focus without auto-play");
            TvLiveReturnFocus.clearReturnFocus();

            // (e) Fresh Home click into Live: auto-plays exact Line 2 ONLY when autoOn==true;
            //     when autoOn==false, opens list (sourceIdx==-1) while still able to locate focus
            LiveAutoPlayPolicy.AutoPlayIntent homeClick =
                    new LiveAutoPlayPolicy.AutoPlayIntent(100L, 5);
            int targetSrc =
                    LiveAutoPlayPolicy.resolveTargetSourceIndex(
                            sources,
                            memory.lastSuccessRecord(),
                            memory.autoPlayLastChannel(),
                            false);
            LiveAutoPlayPolicy.ResolvedTarget resolved =
                    LiveAutoPlayPolicy.resolveTargetChannel(
                            src,
                            0,
                            session,
                            Collections.emptySet(),
                            memory.lastSuccessRecord(),
                            "",
                            u -> u);
            if (autoOn) {
                check(
                        targetSrc == 0
                                && homeClick.consume(5)
                                && !homeClick.consume(5)
                                && resolved != null
                                && resolved.channel == playedChannel
                                && resolved.stream == playedStream
                                && playedStream.url.contains("cctv11_l2.m3u8"),
                        label + " Home click auto-enters exact saved channel and Line 2 once");
            } else {
                check(
                        targetSrc == -1
                                && resolved != null
                                && resolved.channel == playedChannel
                                && resolved.stream == playedStream,
                        label
                                + " Home click stays on list (no auto-play) while still resolving remembered focus target");
            }

            // (f) Toggle mergeSameName to opposite state and verify cross-mode resolution
            // continuity
            boolean flippedMerge = !mergeOn;
            LiveCatalog.Catalog flippedCat =
                    LiveQualityPolicy.deriveSingleSourceCatalog(
                            LiveCatalog.parse(rawM3u, src.url, Collections.emptyMap()),
                            src.name,
                            src.selectionKey(),
                            "",
                            false,
                            Collections.emptyMap(),
                            true,
                            flippedMerge);
            LiveSession flippedSession = new LiveSession(src, flippedCat);
            LiveAutoPlayPolicy.ResolvedTarget crossModeTarget =
                    LiveAutoPlayPolicy.resolveTargetChannel(
                            src,
                            0,
                            flippedSession,
                            Collections.emptySet(),
                            memory.lastSuccessRecord(),
                            "",
                            u -> u);
            check(
                    crossModeTarget != null
                            && crossModeTarget.stream != null
                            && crossModeTarget.stream.url.contains("cctv11_l2.m3u8")
                            && (flippedMerge
                                    ? (crossModeTarget.channel.streams.size() == 2
                                            && crossModeTarget.streamIndex == 1)
                                    : (crossModeTarget.channel.streams.size() == 1)),
                    label
                            + " flipping mergeSameName preserves exact Line 2 continuity on re-entry");

            // (g) Last channel deleted from refreshed feed -> returns null (never guesses CCTV-1)
            String deletedM3u =
                    "#EXTM3U\n"
                            + "#EXTINF:-1 tvg-id=\"cctv1\" group-title=\"央视\",CCTV-1\n"
                            + "http://stream.example.invalid/cctv1.m3u8\n";
            LiveCatalog.Catalog deletedCat =
                    LiveQualityPolicy.deriveSingleSourceCatalog(
                            LiveCatalog.parse(deletedM3u, src.url, Collections.emptyMap()),
                            src.name,
                            src.selectionKey(),
                            "",
                            false,
                            Collections.emptyMap(),
                            true,
                            mergeOn);
            LiveAutoPlayPolicy.ResolvedTarget deletedTarget =
                    LiveAutoPlayPolicy.resolveTargetChannel(
                            src,
                            0,
                            new LiveSession(src, deletedCat),
                            Collections.emptySet(),
                            memory.lastSuccessRecord(),
                            "",
                            u -> u);
            check(
                    deletedTarget == null,
                    label + " deleted saved channel falls back to list without guessing CCTV-1");

            // (h) Merge=ON failover check: Line 2 manual preference survives Line 1 -> Line 2
            // auto-failover
            if (mergeOn) {
                List<LiveQualityPolicy.QualityLine> lines =
                        LiveQualityPolicy.selectableLines(playedChannel.streams, "", u -> u);
                org.json.JSONObject media = new org.json.JSONObject();
                org.json.JSONArray qualities = new org.json.JSONArray();
                for (LiveQualityPolicy.QualityLine ql : lines) {
                    qualities.put(new org.json.JSONObject().put("url", ql.url));
                }
                media.put("qualities", qualities);
                media.put("_qualityIdx", 0);
                media.put("_liveTried", new org.json.JSONArray().put(0));
                int failoverNext = LiveQualityPolicy.nextLiveQuality(media);
                media.put("_liveTried", new org.json.JSONArray().put(0).put(1));
                int failoverExhausted = LiveQualityPolicy.nextLiveQuality(media);
                LiveCatalog.Stream manualPrefBefore =
                        memory.resolvePreferredStream(
                                src.selectionKey(), cctvGroup.name, playedChannel, lines, "");
                // Simulate failover advancing to line 0 -> manualSelection cleared;
                // confirmed failover updates LastSuccessRecord without overwriting manual
                // preference
                LiveLineMemory.LastSuccessRecord failRec =
                        LiveLineMemory.buildRecord(
                                src.selectionKey(),
                                cctvGroup.name,
                                playedChannel,
                                lines.get(0).stream,
                                "",
                                true,
                                1_700_000_200_000L);
                memory.recordLastSuccess(failRec);
                LiveCatalog.Stream manualPrefAfter =
                        memory.resolvePreferredStream(
                                src.selectionKey(), cctvGroup.name, playedChannel, lines, "");
                check(
                        failoverNext == 1
                                && failoverExhausted == -1
                                && manualPrefBefore == playedStream
                                && manualPrefAfter == playedStream
                                && memory.lastSuccessRecord().lineDigest.equals(failRec.lineDigest),
                        label
                                + " bounded failover advances to healthy backup line, stops once exhausted, and updates LastSuccessRecord without clobbering manual preferred stream");
            }
        }
    }
}
