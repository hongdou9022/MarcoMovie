// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/**
 * Android TV dialogs for configuring online subtitle APIs (ASSRT / 射手网, OpenSubtitles REST v1,
 * Custom JSON Subtitle API) and searching/mounting online subtitles inside the TV player.
 */
final class TvOnlineSubtitleDialog {

    private TvOnlineSubtitleDialog() {}

    static void showConfigDialog(final MainActivity a, final Runnable onSaved) {
        if (a == null) return;
        if (a.privateMode) {
            a.toast("隐私空间模式下不可配置或使用在线字幕服务");
            return;
        }
        final TvOnlineSubtitleService.Config existing = TvOnlineSubtitleService.loadConfig(a);

        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        TextView intro =
                a.text(
                        "配置射手网 (ASSRT) Token、OpenSubtitles API Key 或自定义字幕 API 后，可在播放器「字幕」菜单中一键搜索并挂载中英字幕。",
                        12.5f,
                        0xffd0d6e2);
        intro.setLineSpacing(a.dp(3), 1f);
        intro.setPadding(a.dp(2), 0, a.dp(2), a.dp(10));
        body.addView(intro, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] holder = {null};

        // Top QR Web Console button for effortless phone paste
        final LinearLayout qrRow =
                buildActionRow(a, "📱 微信扫码配置在线字幕 API（手机粘贴 Token 更省事）", "推荐", true);
        qrRow.setOnClickListener(
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    TvRemoteConfigDialog.show(a, "danmu", onSaved);
                });
        LinearLayout.LayoutParams qrlp = new LinearLayout.LayoutParams(-1, -2);
        qrlp.bottomMargin = a.dp(12);
        body.addView(qrRow, qrlp);

        // 1. ASSRT (射手网)
        body.addView(fieldLabel(a, "射手网 (ASSRT) API Token（前往 assrt.net 注册免费获取）"), labelLp(a));
        final EditText assrtInput =
                createField(
                        a,
                        existing.hasAssrt()
                                ? "已配置 · 留空保持不变，输入新 Token 可替换"
                                : "输入 ASSRT Token（如 32 位字符串）",
                        true);
        body.addView(
                TvQrInputHelper.wrap(a, assrtInput, "射手网 ASSRT Token", false, true, false, null),
                inputLp(a));

        // 2. OpenSubtitles REST v1
        body.addView(fieldLabel(a, "OpenSubtitles REST v1 API Key（可选，适合外语/英文字幕）"), labelLp(a));
        final EditText osInput =
                createField(
                        a,
                        existing.hasOpenSubtitles()
                                ? "已配置 · 留空保持不变，输入新 API Key 可替换"
                                : "输入 OpenSubtitles API Key",
                        true);
        body.addView(
                TvQrInputHelper.wrap(a, osInput, "OpenSubtitles API Key", false, true, false, null),
                inputLp(a));

        // 3. Custom JSON Subtitle API
        body.addView(fieldLabel(a, "自定义字幕 API 地址（可选，支持 {query} 占位符或自动附加 ?q=）"), labelLp(a));
        final EditText customUrlInput =
                createField(a, "输入自定义字幕接口地址（支持 {query} 占位符或自动附加 ?q=）", false);
        if (existing.hasCustom()) {
            customUrlInput.setText(existing.customApiUrl);
            customUrlInput.setSelection(existing.customApiUrl.length());
        }
        body.addView(TvQrInputHelper.wrap(a, customUrlInput, "自定义字幕 API 地址"), inputLp(a));

        body.addView(fieldLabel(a, "自定义字幕 API Key（可选，留空不修改）"), labelLp(a));
        final EditText customKeyInput =
                createField(
                        a,
                        !existing.customApiKey.isEmpty()
                                ? "已配置 · 留空保持不变"
                                : "可选，将通过 Authorization Bearer / X-API-Key 发送",
                        true);
        body.addView(
                TvQrInputHelper.wrap(a, customKeyInput, "自定义字幕 API Key", false, true, false, null),
                inputLp(a));

        final TextView probeStatus = a.text("", 12f, 0xff9ad1ff);
        probeStatus.setVisibility(View.GONE);
        probeStatus.setLineSpacing(a.dp(2), 1f);
        probeStatus.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(8));
        body.addView(probeStatus, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout testRow = buildActionRow(a, "⚡ 一键测试当前字幕 API 连通性", "测试", false);
        testRow.setOnClickListener(
                v -> {
                    TvOnlineSubtitleService.Config candidateCfg =
                            mergeInputConfig(
                                    existing,
                                    assrtInput.getText().toString(),
                                    osInput.getText().toString(),
                                    customUrlInput.getText().toString(),
                                    customKeyInput.getText().toString());
                    if (!candidateCfg.hasAnyProvider()) {
                        a.toast("请先填写至少一个字幕 API 凭据或地址");
                        return;
                    }
                    probeStatus.setVisibility(View.VISIBLE);
                    probeStatus.setTextColor(0xff9ad1ff);
                    probeStatus.setText("正在测试字幕 API 连通性…");
                    final int ticket = a.generation;
                    a.worker.execute(
                            () -> {
                                final List<TvOnlineSubtitleService.ProbeResult> probes =
                                        TvOnlineSubtitleService.testConnectivitySync(candidateCfg);
                                final StringBuilder sb = new StringBuilder();
                                boolean allOk = !probes.isEmpty();
                                for (TvOnlineSubtitleService.ProbeResult p : probes) {
                                    if (sb.length() > 0) sb.append('\n');
                                    sb.append(p.ok ? "✓ " : "✕ ")
                                            .append(p.provider)
                                            .append("：")
                                            .append(p.message);
                                    if (p.latencyMs > 0)
                                        sb.append(" (").append(p.latencyMs).append("ms)");
                                    if (!p.ok) allOk = false;
                                }
                                final boolean okFinal = allOk;
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing() || ticket != a.generation) return;
                                            probeStatus.setVisibility(View.VISIBLE);
                                            probeStatus.setTextColor(
                                                    okFinal ? 0xff4ade80 : 0xffff9f43);
                                            probeStatus.setText(sb.toString());
                                        });
                            });
                });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.bottomMargin = a.dp(6);
        body.addView(testRow, tlp);

        if (existing.hasAnyProvider()) {
            final LinearLayout clearRow = buildActionRow(a, "🗑 清空已保存的全部字幕 API 配置", "清空", false);
            clearRow.setOnClickListener(
                    v -> {
                        TvOnlineSubtitleService.clearConfig(a);
                        a.toast("已清空在线字幕 API 配置");
                        if (holder[0] != null) holder[0].dismiss();
                        if (onSaved != null) onSaved.run();
                    });
            body.addView(clearRow, new LinearLayout.LayoutParams(-1, -2));
        }

        holder[0] =
                new AppDialog.Builder(a)
                        .setTitle("在线字幕 API 配置")
                        .setWide(true)
                        .setView(body)
                        .setPositiveButton(
                                "保存配置",
                                (d, w) -> {
                                    TvOnlineSubtitleService.Config merged =
                                            mergeInputConfig(
                                                    existing,
                                                    assrtInput.getText().toString(),
                                                    osInput.getText().toString(),
                                                    customUrlInput.getText().toString(),
                                                    customKeyInput.getText().toString());
                                    TvOnlineSubtitleService.saveConfig(
                                            a,
                                            merged.assrtToken,
                                            merged.openSubtitlesKey,
                                            merged.customApiUrl,
                                            merged.customApiKey,
                                            merged.customApiName);
                                    a.toast(
                                            merged.hasAnyProvider()
                                                    ? ("已保存：" + merged.summaryLabel())
                                                    : "已保存（当前未启用在线字幕源）");
                                    if (onSaved != null) onSaved.run();
                                })
                        .setNegativeButton("取消", null)
                        .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                        .show();
    }

    private static TvOnlineSubtitleService.Config mergeInputConfig(
            TvOnlineSubtitleService.Config existing,
            String assrtRaw,
            String osRaw,
            String customUrlRaw,
            String customKeyRaw) {
        String assrt = TvOnlineSubtitleService.cleanSecret(assrtRaw);
        if (assrt.isEmpty()) assrt = existing.assrtToken;
        String osKey = TvOnlineSubtitleService.cleanSecret(osRaw);
        if (osKey.isEmpty()) osKey = existing.openSubtitlesKey;
        String customUrl = customUrlRaw == null ? "" : customUrlRaw.trim();
        String customKey = TvOnlineSubtitleService.cleanSecret(customKeyRaw);
        if (customKey.isEmpty() && !customUrl.isEmpty()) customKey = existing.customApiKey;
        return new TvOnlineSubtitleService.Config(
                assrt, osKey, customUrl, customKey, existing.customApiName);
    }

    static void showSearchDialog(final MainActivity a, final PlaybackControls controls) {
        if (a == null) return;
        if (a.privateMode) {
            a.toast("隐私空间模式下不可在线搜索字幕");
            return;
        }
        if (a.player == null || !a.prepared) {
            a.toast("请等待视频开始播放后再挂载在线字幕");
            return;
        }
        final TvOnlineSubtitleService.Config cfg = TvOnlineSubtitleService.loadConfig(a);
        if (!cfg.hasAnyProvider()) {
            showNotConfiguredPrompt(a, controls);
            return;
        }

        final Cms.Video playingVideo = controls != null ? controls.video : null;
        final Cms.Episode playingEp =
                controls != null && controls.resolved != null ? controls.resolved : a.activeEpisode;
        final String rawTitle =
                playingVideo != null && playingVideo.title != null
                        ? playingVideo.title
                        : (a.playingBookmark != null && a.playingBookmark.title != null
                                ? a.playingBookmark.title
                                : "");
        final String epName = playingEp != null && playingEp.name != null ? playingEp.name : "";
        final int episodeNumber = TvOnlineSubtitleService.extractEpisodeNumber(epName);
        final String defaultQuery = TvOnlineSubtitleService.defaultSubtitleQuery(rawTitle, epName);
        final String episodeIdentity =
                (playingVideo != null && playingVideo.id != null ? playingVideo.id : "")
                        + "|"
                        + (playingEp != null && playingEp.url != null ? playingEp.url : "");

        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        TextView sourceTip = a.text(cfg.summaryLabel(), 12f, 0xff9ad1ff);
        sourceTip.setPadding(a.dp(2), 0, a.dp(2), a.dp(8));
        body.addView(sourceTip, new LinearLayout.LayoutParams(-1, -2));

        final EditText queryInput = createField(a, "输入剧名或英文片名（可附带 S01E01 / 年份）", false);
        queryInput.setText(defaultQuery);
        queryInput.setSelection(defaultQuery.length());
        body.addView(TvQrInputHelper.wrap(a, queryInput, "在线字幕搜索词"), inputLp(a));

        final AppDialog[] dialogHolder = {null};
        final TextView statusTv = a.text("正在搜索在线字幕…", 12.5f, 0xffd0d6e2);
        statusTv.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(8));
        body.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout resultsBox = a.vertical();
        resultsBox.setClipChildren(false);
        resultsBox.setClipToPadding(false);
        body.addView(resultsBox, new LinearLayout.LayoutParams(-1, -2));

        final int[] searchSeq = {0};
        final Runnable runSearch =
                () -> {
                    final String q =
                            TvOnlineSubtitleService.normalizeManualQuery(
                                    queryInput.getText().toString());
                    if (q.isEmpty()) {
                        statusTv.setText("请输入影片或剧集名称后再搜索");
                        resultsBox.removeAllViews();
                        return;
                    }
                    final int mySeq = ++searchSeq[0];
                    final int ticket = a.generation;
                    statusTv.setText("正在从已配置字幕源检索「" + q + "」…");
                    resultsBox.removeAllViews();

                    a.worker.execute(
                            () -> {
                                final TvOnlineSubtitleService.Config liveCfg =
                                        TvOnlineSubtitleService.loadConfig(a);
                                final List<TvOnlineSubtitleService.SubtitleCandidate> list =
                                        TvOnlineSubtitleService.searchSubtitlesSync(
                                                liveCfg, q, episodeNumber);
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || ticket != a.generation
                                                    || mySeq != searchSeq[0]) return;
                                            resultsBox.removeAllViews();
                                            if (list.isEmpty()) {
                                                statusTv.setText(
                                                        "未找到「"
                                                                + q
                                                                + "」的相关字幕，可尝试缩短关键词、去掉集号或改用英文片名重试。");
                                                return;
                                            }
                                            statusTv.setText(
                                                    "共找到 "
                                                            + list.size()
                                                            + " 条字幕（已按中文/双语与集号优先排序），按确认下载并挂载：");
                                            int limit = Math.min(20, list.size());
                                            for (int i = 0; i < limit; i++) {
                                                final TvOnlineSubtitleService.SubtitleCandidate
                                                        cand = list.get(i);
                                                LinearLayout row = buildCandidateRow(a, cand);
                                                row.setOnClickListener(
                                                        v ->
                                                                mountCandidateAsync(
                                                                        a,
                                                                        controls,
                                                                        liveCfg,
                                                                        cand,
                                                                        episodeNumber,
                                                                        ticket,
                                                                        episodeIdentity,
                                                                        dialogHolder[0]));
                                                LinearLayout.LayoutParams rlp =
                                                        new LinearLayout.LayoutParams(-1, -2);
                                                rlp.bottomMargin = a.dp(6);
                                                resultsBox.addView(row, rlp);
                                            }
                                        });
                            });
                };

        LinearLayout actionBar = a.row();
        LinearLayout searchBtn = buildActionRow(a, "🔍 重新搜索", "搜索", true);
        searchBtn.setOnClickListener(v -> runSearch.run());
        LinearLayout cfgBtn = buildActionRow(a, "⚙ 配置 API", "设置", false);
        cfgBtn.setOnClickListener(
                v -> {
                    if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                    showConfigDialog(a, () -> showSearchDialog(a, controls));
                });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        slp.rightMargin = a.dp(8);
        actionBar.addView(searchBtn, slp);
        actionBar.addView(cfgBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.bottomMargin = a.dp(10);
        body.addView(actionBar, 2, alp);

        dialogHolder[0] =
                new AppDialog.Builder(a)
                        .setTitle("在线搜索与拉取字幕")
                        .setWide(true)
                        .setView(body)
                        .setNegativeButton("关闭", null)
                        .show();

        if (!defaultQuery.isEmpty()) {
            runSearch.run();
        } else {
            statusTv.setText("请输入影片名后点击「重新搜索」");
        }
    }

    private static void showNotConfiguredPrompt(
            final MainActivity a, final PlaybackControls controls) {
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        TextView msg =
                a.text(
                        "当前尚未配置在线字幕 API。\n\n支持配置射手网 (ASSRT) Token、OpenSubtitles API Key 或自定义字幕接口，配置后即可在播放时一键搜索并挂载中英字幕。",
                        13.5f,
                        0xffd0d6e2);
        msg.setLineSpacing(a.dp(3), 1f);
        msg.setPadding(a.dp(4), 0, a.dp(4), a.dp(12));
        body.addView(msg, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] holder = {null};
        LinearLayout qrBtn = buildActionRow(a, "📱 微信扫码配置字幕 API（推荐）", "扫码", true);
        qrBtn.setOnClickListener(
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    TvRemoteConfigDialog.show(a, "danmu", () -> showSearchDialog(a, controls));
                });
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.bottomMargin = a.dp(8);
        body.addView(qrBtn, qlp);

        LinearLayout tvBtn = buildActionRow(a, "⚙ 在电视上直接填写字幕 API", "配置", false);
        tvBtn.setOnClickListener(
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showConfigDialog(a, () -> showSearchDialog(a, controls));
                });
        body.addView(tvBtn, new LinearLayout.LayoutParams(-1, -2));

        holder[0] =
                new AppDialog.Builder(a)
                        .setTitle("尚未配置在线字幕 API")
                        .setWide(true)
                        .setView(body)
                        .setNegativeButton("取消", null)
                        .show();
    }

    private static void mountCandidateAsync(
            final MainActivity a,
            final PlaybackControls controls,
            final TvOnlineSubtitleService.Config cfg,
            final TvOnlineSubtitleService.SubtitleCandidate cand,
            final int episodeNumber,
            final int ticket,
            final String expectedEpisodeIdentity,
            final AppDialog dialogToDismiss) {
        a.toast("正在下载字幕「" + cand.title + "」…");
        a.worker.execute(
                () -> {
                    try {
                        final TvOnlineSubtitleService.StagedSubtitle staged =
                                TvOnlineSubtitleService.downloadAndStageSubtitleSync(
                                        cfg, cand, a.getCacheDir(), episodeNumber);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || a.player == null
                                            || !a.prepared) {
                                        return;
                                    }
                                    Cms.Video liveVideo = controls != null ? controls.video : null;
                                    Cms.Episode liveEp =
                                            controls != null && controls.resolved != null
                                                    ? controls.resolved
                                                    : a.activeEpisode;
                                    String currentIdentity =
                                            (liveVideo != null && liveVideo.id != null
                                                            ? liveVideo.id
                                                            : "")
                                                    + "|"
                                                    + (liveEp != null && liveEp.url != null
                                                            ? liveEp.url
                                                            : "");
                                    if (!expectedEpisodeIdentity.equals(currentIdentity)) {
                                        return;
                                    }
                                    if (a.player instanceof SystemPlayer
                                            && !"application/x-subrip".equals(staged.mime)) {
                                        a.toast(
                                                "系统内核仅原生支持 SRT 字幕，建议切换 Media3 或 MPV 内核挂载 ASS/VTT 字幕");
                                    }
                                    try {
                                        a.player.addExternalSubtitle(
                                                Uri.fromFile(staged.file),
                                                staged.displayName,
                                                staged.mime);
                                        if (dialogToDismiss != null) dialogToDismiss.dismiss();
                                        a.toast("已挂载在线字幕：" + staged.displayName);
                                    } catch (Throwable err) {
                                        AppLog.w("TvOnlineSubtitleDialog", "mount failed", err);
                                        a.toast("挂载在线字幕失败：" + err.getMessage());
                                    }
                                });
                    } catch (Throwable err) {
                        AppLog.w("TvOnlineSubtitleDialog", "download subtitle failed", err);
                        final String msg =
                                err.getMessage() != null && !err.getMessage().isEmpty()
                                        ? err.getMessage()
                                        : "下载失败，请换一条字幕或检查 API 凭据";
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing()) a.toast("拉取字幕失败：" + msg);
                                });
                    }
                });
    }

    private static LinearLayout buildCandidateRow(
            MainActivity a, TvOnlineSubtitleService.SubtitleCandidate cand) {
        final LinearLayout card = a.vertical();
        card.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(card, false);

        final TextView badgeTv = a.text(cand.displayBadge(), 11f, 0xff4ade80);
        badgeTv.setTypeface(null, Typeface.BOLD);
        card.addView(badgeTv, new LinearLayout.LayoutParams(-1, -2));

        final TextView titleTv = a.text(cand.title, 13.5f, MainActivity.WHITE);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = a.dp(3);
        card.addView(titleTv, tlp);

        styleCandidateRow(a, card, badgeTv, titleTv, false);
        card.setOnFocusChangeListener((v, f) -> styleCandidateRow(a, card, badgeTv, titleTv, f));
        return card;
    }

    private static void styleCandidateRow(
            MainActivity a,
            LinearLayout card,
            TextView badgeTv,
            TextView titleTv,
            boolean focused) {
        card.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : 0x18ffffff,
                        a.dp(12),
                        focused ? 0xffffffff : 0x26ffffff,
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        card.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        card.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        badgeTv.setTextColor(focused ? 0xff0d7a3e : 0xff4ade80);
        titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
        titleTv.setTypeface(null, focused ? Typeface.BOLD : Typeface.NORMAL);
    }

    private static LinearLayout buildActionRow(
            MainActivity a, String title, String badge, boolean highlight) {
        final LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        row.setMinimumHeight(a.dp(44));
        row.setFocusable(true);
        row.setFocusableInTouchMode(false);
        row.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(row, false);

        final TextView titleTv = a.text(title, 13f, MainActivity.WHITE);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView badgeTv = a.text(badge, 11.5f, 0xffd0d6e2);
        badgeTv.setTypeface(null, Typeface.BOLD);
        badgeTv.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.leftMargin = a.dp(8);
        row.addView(badgeTv, blp);

        styleActionRow(a, row, titleTv, badgeTv, false, highlight);
        row.setOnFocusChangeListener(
                (v, f) -> styleActionRow(a, row, titleTv, badgeTv, f, highlight));
        return row;
    }

    private static void styleActionRow(
            MainActivity a,
            LinearLayout row,
            TextView titleTv,
            TextView badgeTv,
            boolean focused,
            boolean highlight) {
        row.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xfff5f5f7 : (highlight ? 0x2430d158 : 0x18ffffff),
                        a.dp(12),
                        focused ? 0xffffffff : (highlight ? 0x6630d158 : 0x26ffffff),
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
        row.setScaleX(focused && !a.reduced ? 1.012f : 1f);
        row.setScaleY(focused && !a.reduced ? 1.012f : 1f);
        titleTv.setTextColor(focused ? MainActivity.DARK : MainActivity.WHITE);
        titleTv.setTypeface(null, focused ? Typeface.BOLD : Typeface.NORMAL);
        if (focused) {
            badgeTv.setBackground(TvV17Surface.rounded(0x1f000000, a.dp(999), 0x33000000, 1));
            badgeTv.setTextColor(MainActivity.DARK);
        } else if (highlight) {
            badgeTv.setBackground(TvV17Surface.rounded(0x3330d158, a.dp(999), 0x7330d158, 1));
            badgeTv.setTextColor(0xff4ade80);
        } else {
            badgeTv.setBackground(TvV17Surface.rounded(0x1effffff, a.dp(999), 0x26ffffff, 1));
            badgeTv.setTextColor(0xffd0d6e2);
        }
    }

    private static TextView fieldLabel(MainActivity a, String label) {
        TextView tv = a.text(label, 12f, 0xffd0d6e2);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private static LinearLayout.LayoutParams labelLp(MainActivity a) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = a.dp(4);
        lp.bottomMargin = a.dp(4);
        return lp;
    }

    private static LinearLayout.LayoutParams inputLp(MainActivity a) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(10);
        return lp;
    }

    private static EditText createField(MainActivity a, String hint, boolean secret) {
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint(hint);
        if (secret) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        input.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        input.setBackground(a.bg(0x28ffffff, 12));
        return input;
    }
}
