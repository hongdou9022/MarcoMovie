// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TV & D-pad friendly manual danmaku search dialog for long/decorated PanSou cloud filenames.
 * Searches `/api/v2/search/anime` directly, lets users pick anime -> episode cleanly using two
 * independent {@link TvScrollView} columns with persistent selected-anime highlight, and attaches a
 * QR phone-input button beside the query field.
 */
final class TvDanmuSearchDialog {

    interface SelectionCallback {
        void onEpisodeSelected(DanmuProvider.Candidate candidate);
    }

    interface QuerySelection {
        void select(String keyword, DanmuProvider.Candidate candidate);
    }

    private interface IndexAction {
        void run(int index);
    }

    private TvDanmuSearchDialog() {}

    static int computePaneHeightPx(MainActivity a) {
        Rect visibleRect = new Rect();
        if (a.getWindow() != null && a.getWindow().getDecorView() != null) {
            a.getWindow().getDecorView().getWindowVisibleDisplayFrame(visibleRect);
        }
        int visibleH =
                visibleRect.height() > 0
                        ? Math.min(a.windowHeight(), visibleRect.height())
                        : a.windowHeight();
        int outerMarginY = Math.min(a.dp(48), Math.max(0, visibleH / 10));
        int avail = Math.max(0, visibleH - outerMarginY - a.dp(248));
        int minPreferred = Math.min(a.dp(140), avail);
        return Math.max(minPreferred, Math.min(a.dp(270), avail));
    }

    static Dialog show(
            final MainActivity a,
            final DandanplayProvider provider,
            final String rawTitle,
            final String episodeName,
            final int currentEpisodeNumber,
            final SelectionCallback callback) {
        return show(
                a,
                provider,
                rawTitle,
                episodeName,
                currentEpisodeNumber,
                0,
                (query, item) -> {
                    if (callback != null) callback.onEpisodeSelected(item);
                },
                null);
    }

    static Dialog show(
            final MainActivity a,
            final DanmuProvider provider,
            final String rawTitle,
            final String episodeName,
            final int currentEpisodeNumber,
            final int releaseYear,
            final QuerySelection callback,
            final android.content.DialogInterface.OnDismissListener onDismiss) {
        if (a == null || provider == null) return null;
        if (provider instanceof DandanplayProvider
                && ((DandanplayProvider) provider).getConfiguredOrigins().isEmpty()) {
            a.toast("尚未配置弹幕服务源，请先在「弹幕偏好设置」中填写服务地址");
            return null;
        }

        final boolean builtin = provider instanceof TvDanmuProvider;
        final String defaultQuery =
                builtin
                        ? (TvDanmuProvider.searchable(rawTitle) ? TvDanmuMatch.query(rawTitle) : "")
                        : TvSeriesScraper.cleanNetdiskDanmuQuery(rawTitle, episodeName);
        final String[] submitted = {""};
        final java.util.concurrent.ExecutorService lookup =
                builtin
                        ? java.util.concurrent.Executors.newSingleThreadExecutor(
                                r -> new Thread(r, "tv-danmu-manual"))
                        : null;
        final java.util.concurrent.Executor searchExecutor = lookup != null ? lookup : a.worker;

        LinearLayout root = a.vertical();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setLayoutParams(new ViewGroup.LayoutParams(-1, -2));

        LinearLayout searchRow = a.row();
        searchRow.setClipChildren(false);
        searchRow.setClipToPadding(false);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(defaultQuery);
        if (!defaultQuery.isEmpty()) input.setSelection(defaultQuery.length());
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(0x88ffffff);
        input.setHint(builtin ? "输入节目名称" : "输入剧名（支持网盘加长文件名自动精简）");
        input.setTextSize(13.5f);
        input.setMinHeight(a.dp(42));
        input.setMinimumHeight(a.dp(42));
        input.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        input.setBackground(a.bg(0x28ffffff, 10));

        final List<DanmuProvider.AnimeHit> animeHits = new ArrayList<>();
        final List<String> animeLabels = new ArrayList<>();
        final List<DanmuProvider.Candidate> epHits = new ArrayList<>();
        final List<String> epLabels = new ArrayList<>();
        final List<TextView> animeRowViews = new ArrayList<>();
        final List<TextView> epRowViews = new ArrayList<>();
        final int[] selectedAnimeIndex = {-1};
        final int[] matchedEpisodeIndex = {-1};
        final AtomicInteger searchSeq = new AtomicInteger(0);
        final AtomicInteger episodeSeq = new AtomicInteger(0);
        final DanmuProvider.CancellationToken[] activeSearchToken = {null};
        final DanmuProvider.CancellationToken[] activeEpisodeToken = {null};

        final TextView statusLabel =
                a.text(
                        defaultQuery.isEmpty()
                                ? "请输入影片或番剧关键词后点击「搜索」（右侧支持手机扫码输入）"
                                : "已自动清理网盘关键词，按「搜索」可修改片名并选择剧集",
                        12f,
                        MainActivity.MUTED);
        statusLabel.setPadding(0, a.dp(8), 0, a.dp(6));

        final TvScrollView animeScroll = new TvScrollView(a);
        final TvScrollView epScroll = new TvScrollView(a);
        stylePaneScroll(a, animeScroll);
        stylePaneScroll(a, epScroll);

        final LinearLayout animeRows = a.vertical();
        animeRows.setClipChildren(false);
        animeRows.setClipToPadding(false);
        animeScroll.addView(animeRows, new ScrollView.LayoutParams(-1, -2));

        final LinearLayout epRows = a.vertical();
        epRows.setClipChildren(false);
        epRows.setClipToPadding(false);
        epScroll.addView(epRows, new ScrollView.LayoutParams(-1, -2));

        final Dialog[] dialogHolder = {null};

        final Runnable refreshAnimeStyles =
                () -> {
                    for (int i = 0; i < animeRowViews.size(); i++) {
                        TextView tv = animeRowViews.get(i);
                        String baseLabel = i < animeLabels.size() ? animeLabels.get(i) : "";
                        applyAnimeRowStyle(
                                a, tv, tv.hasFocus(), i == selectedAnimeIndex[0], baseLabel);
                    }
                };

        final int[] first = {0};
        final int[] cursor = {0};
        final int pageSize = 48;
        final Runnable[] redraw = new Runnable[1];
        final Runnable renderEpisodeRows =
                redraw[0] =
                        () -> {
                            // Rebind a fixed set of views. Removing the focused row during a burst
                            // of
                            // DPAD events lets Android hand subsequent events to the programme
                            // pane.
                            epRowViews.clear();
                            int limit = Math.min(epHits.size(), first[0] + pageSize);
                            for (int i = first[0]; i < limit; i++) {
                                final int pos = i;
                                final String baseLabel = i < epLabels.size() ? epLabels.get(i) : "";
                                final boolean isMatched = (i == matchedEpisodeIndex[0]);
                                final int slot = i - first[0];
                                final TextView row;
                                if (slot < epRows.getChildCount()) {
                                    row = (TextView) epRows.getChildAt(slot);
                                    row.setVisibility(View.VISIBLE);
                                } else {
                                    row = new TextView(a);
                                    row.setId(View.generateViewId());
                                    row.setFocusable(true);
                                    row.setFocusableInTouchMode(false);
                                    row.setClickable(true);
                                    row.setTextSize(13f);
                                    row.setMaxLines(2);
                                    row.setEllipsize(TextUtils.TruncateAt.END);
                                    row.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
                                    UiCompat.setDefaultFocusHighlightEnabled(row, false);
                                    LinearLayout.LayoutParams lp =
                                            new LinearLayout.LayoutParams(-1, -2);
                                    lp.bottomMargin = a.dp(4);
                                    epRows.addView(row, lp);
                                }
                                applyEpisodeRowStyle(a, row, row.hasFocus(), isMatched, baseLabel);
                                row.setOnFocusChangeListener(
                                        (v, hasFocus) ->
                                                applyEpisodeRowStyle(
                                                        a, row, hasFocus, isMatched, baseLabel));
                                row.setOnClickListener(
                                        v -> {
                                            if (pos < 0 || pos >= epHits.size()) return;
                                            DanmuProvider.Candidate chosen = epHits.get(pos);
                                            if (activeSearchToken[0] != null)
                                                activeSearchToken[0].cancel();
                                            if (activeEpisodeToken[0] != null)
                                                activeEpisodeToken[0].cancel();
                                            if (callback != null)
                                                callback.select(submitted[0], chosen);
                                            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                                        });
                                row.setOnKeyListener(
                                        (v, keyCode, event) -> {
                                            if (event.getAction() == KeyEvent.ACTION_DOWN
                                                    && (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                                            || keyCode
                                                                    == KeyEvent.KEYCODE_DPAD_UP)) {
                                                // Android's geometric focus search can jump to the
                                                // other
                                                // scroll pane while a newly created page is laying
                                                // out.
                                                int dest =
                                                        pos
                                                                + (keyCode
                                                                                == KeyEvent
                                                                                        .KEYCODE_DPAD_DOWN
                                                                        ? 1
                                                                        : -1);
                                                if (dest < 0 || dest >= epHits.size()) return true;
                                                cursor[0] = dest;
                                                if (dest < first[0] || dest >= limit) {
                                                    first[0] = dest / pageSize * pageSize;
                                                    redraw[0].run();
                                                }
                                                TextView target = epRowViews.get(dest - first[0]);
                                                target.requestFocus();
                                                epScroll.post(
                                                        () -> {
                                                            if (target.hasFocus())
                                                                epScroll.reveal(target);
                                                        });
                                                return true;
                                            }
                                            if (event.getAction() == KeyEvent.ACTION_DOWN
                                                    && keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                    && !animeRowViews.isEmpty()) {
                                                cursor[0] = pos;
                                                int targetIdx =
                                                        selectedAnimeIndex[0] >= 0
                                                                        && selectedAnimeIndex[0]
                                                                                < animeRowViews
                                                                                        .size()
                                                                ? selectedAnimeIndex[0]
                                                                : 0;
                                                TextView target = animeRowViews.get(targetIdx);
                                                target.requestFocus();
                                                animeScroll.reveal(target);
                                                return true;
                                            }
                                            return false;
                                        });
                                epRowViews.add(row);
                            }
                            if (epRows.hasFocus() && !epRowViews.isEmpty())
                                epRowViews.get(cursor[0] - first[0]).requestFocus();
                            for (int i = epRowViews.size(); i < epRows.getChildCount(); ++i) {
                                View unused = epRows.getChildAt(i);
                                unused.setOnClickListener(null);
                                unused.setOnFocusChangeListener(null);
                                unused.setOnKeyListener(null);
                                unused.setVisibility(View.GONE);
                            }
                        };

        final IndexAction loadEpisodesForIndex =
                idx -> {
                    if (idx < 0 || idx >= animeHits.size()) return;
                    selectedAnimeIndex[0] = idx;
                    refreshAnimeStyles.run();
                    final DanmuProvider.AnimeHit hit = animeHits.get(idx);
                    final int epTicket = episodeSeq.incrementAndGet();
                    if (activeEpisodeToken[0] != null) activeEpisodeToken[0].cancel();
                    final DanmuProvider.CancellationToken token =
                            new DanmuProvider.CancellationToken();
                    activeEpisodeToken[0] = token;
                    epHits.clear();
                    epLabels.clear();
                    matchedEpisodeIndex[0] = -1;
                    renderEpisodeRows.run();
                    statusLabel.setText("正在读取「" + hit.animeTitle + "」分集弹幕列表…");
                    // Built-in details read the in-memory catalogue. They must not
                    // queue behind a slow supplementary search on the single JS lane.
                    a.worker.execute(
                            () -> {
                                try {
                                    List<DanmuProvider.Candidate> eps =
                                            provider.listEpisodes(
                                                    hit.sourceOrigin, hit.animeId, token);
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || epTicket != episodeSeq.get()
                                                        || token.isCancelled()) {
                                                    return;
                                                }
                                                epHits.clear();
                                                epLabels.clear();
                                                int selectPos = -1;
                                                if (eps != null) {
                                                    for (int i = 0; i < eps.size(); i++) {
                                                        DanmuProvider.Candidate c = eps.get(i);
                                                        if (c == null) continue;
                                                        epHits.add(c);
                                                        String label =
                                                                builtin
                                                                        ? TvDanmuMatch.episodeLabel(
                                                                                hit.animeTitle,
                                                                                c.episodeTitle)
                                                                        : c.episodeTitle;
                                                        if (label.isEmpty()
                                                                || (builtin
                                                                        && "未标集号".equals(label)))
                                                            label =
                                                                    builtin
                                                                            ? "未标集号 · 条目 " + (i + 1)
                                                                            : "第" + (i + 1) + "集";
                                                        epLabels.add(label);
                                                        if (!builtin
                                                                && selectPos < 0
                                                                && currentEpisodeNumber > 0) {
                                                            int parsed =
                                                                    DandanplayProvider
                                                                            .extractEpisodeNum(
                                                                                    c.episodeTitle);
                                                            if (parsed == currentEpisodeNumber) {
                                                                selectPos = epHits.size() - 1;
                                                            }
                                                        }
                                                    }
                                                }
                                                if (builtin) {
                                                    int season =
                                                            TvDanmuMatch.season(
                                                                    hit.animeTitle, episodeName);
                                                    String wanted =
                                                            TvDanmuMatch.episodeLabel(
                                                                    rawTitle, episodeName);
                                                    if (season >= 0)
                                                        selectPos =
                                                                TvDanmuMatch.episode(
                                                                        wanted, season, 0,
                                                                        epLabels);
                                                }
                                                matchedEpisodeIndex[0] = selectPos;
                                                cursor[0] = Math.max(0, selectPos);
                                                first[0] = cursor[0] / pageSize * pageSize;
                                                renderEpisodeRows.run();
                                                if (epHits.isEmpty()) {
                                                    statusLabel.setText(
                                                            "「" + hit.animeTitle + "」暂无可用分集弹幕");
                                                } else {
                                                    statusLabel.setText(
                                                            "已列出「"
                                                                    + hit.animeTitle
                                                                    + "」共 "
                                                                    + epHits.size()
                                                                    + " 集 · 确认选择即可加载弹幕");
                                                    if (selectPos >= 0
                                                            && selectPos - first[0]
                                                                    < epRowViews.size()) {
                                                        final TextView matchedView =
                                                                epRowViews.get(
                                                                        selectPos - first[0]);
                                                        epScroll.post(
                                                                () -> epScroll.reveal(matchedView));
                                                    }
                                                }
                                            });
                                } catch (Exception err) {
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || epTicket != episodeSeq.get()
                                                        || token.isCancelled()) {
                                                    return;
                                                }
                                                statusLabel.setText(
                                                        builtin
                                                                ? "分集暂不可用，请重新搜索"
                                                                : "读取分集失败：" + a.message(err));
                                            });
                                }
                            });
                };

        final Runnable renderAnimeRows =
                () -> {
                    if (animeHits.isEmpty()) {
                        animeRows.removeAllViews();
                        animeRowViews.clear();
                    }
                    for (int i = animeRowViews.size(); i < animeHits.size(); i++) {
                        final int pos = i;
                        final String baseLabel = i < animeLabels.size() ? animeLabels.get(i) : "";
                        final TextView row = new TextView(a);
                        row.setId(View.generateViewId());
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(false);
                        row.setClickable(true);
                        row.setTextSize(13f);
                        row.setMaxLines(2);
                        row.setEllipsize(TextUtils.TruncateAt.END);
                        row.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
                        UiCompat.setDefaultFocusHighlightEnabled(row, false);
                        applyAnimeRowStyle(a, row, false, pos == selectedAnimeIndex[0], baseLabel);
                        row.setOnFocusChangeListener(
                                (v, hasFocus) ->
                                        applyAnimeRowStyle(
                                                a,
                                                row,
                                                hasFocus,
                                                pos == selectedAnimeIndex[0],
                                                baseLabel));
                        row.setOnClickListener(v -> loadEpisodesForIndex.run(pos));
                        row.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (event.getAction() == KeyEvent.ACTION_DOWN
                                            && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                            && pos == selectedAnimeIndex[0]
                                            && !epRowViews.isEmpty()) {
                                        int targetIdx =
                                                Math.max(
                                                        0,
                                                        Math.min(
                                                                epRowViews.size() - 1,
                                                                cursor[0] - first[0]));
                                        TextView target = epRowViews.get(targetIdx);
                                        target.requestFocus();
                                        epScroll.reveal(target);
                                        return true;
                                    }
                                    return false;
                                });
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                        rlp.bottomMargin = a.dp(4);
                        animeRows.addView(row, rlp);
                        animeRowViews.add(row);
                    }
                };

        final Runnable runSearch =
                () -> {
                    if (dialogHolder[0] == null || !dialogHolder[0].isShowing()) return;
                    String rawQ = input.getText() == null ? "" : input.getText().toString().trim();
                    final String q = rawQ.isEmpty() ? defaultQuery : rawQ;
                    if (q.isEmpty()) {
                        statusLabel.setText("请先输入搜索关键词");
                        return;
                    }
                    if (builtin && !TvDanmuProvider.searchable(q)) {
                        statusLabel.setText("请输入节目名称，请勿输入网址或路径");
                        return;
                    }
                    submitted[0] = q;
                    first[0] = 0;
                    final int ticket = searchSeq.incrementAndGet();
                    episodeSeq.incrementAndGet();
                    if (activeSearchToken[0] != null) activeSearchToken[0].cancel();
                    if (activeEpisodeToken[0] != null) activeEpisodeToken[0].cancel();
                    final DanmuProvider.CancellationToken token =
                            new DanmuProvider.CancellationToken();
                    activeSearchToken[0] = token;
                    animeHits.clear();
                    animeLabels.clear();
                    epHits.clear();
                    epLabels.clear();
                    selectedAnimeIndex[0] = -1;
                    matchedEpisodeIndex[0] = -1;
                    renderAnimeRows.run();
                    renderEpisodeRows.run();
                    statusLabel.setText("正在搜索弹幕库「" + q + "」…");
                    final TvDanmuProvider.FirstHits publish =
                            hits ->
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || ticket != searchSeq.get()
                                                        || token.isCancelled()) {
                                                    return;
                                                }
                                                int start = animeHits.size();
                                                if (hits != null) {
                                                    for (int i = start; i < hits.size(); i++) {
                                                        DanmuProvider.AnimeHit h = hits.get(i);
                                                        if (h == null) continue;
                                                        animeHits.add(h);
                                                        StringBuilder sb =
                                                                new StringBuilder(h.animeTitle);
                                                        if (!h.typeDescription.isEmpty()) {
                                                            sb.append(" · ")
                                                                    .append(h.typeDescription);
                                                        }
                                                        if (h.episodeCount > 0) {
                                                            sb.append(" (")
                                                                    .append(h.episodeCount)
                                                                    .append("集)");
                                                        }
                                                        animeLabels.add(sb.toString());
                                                    }
                                                }
                                                renderAnimeRows.run();
                                                if (start > 0)
                                                    return; // Preserve the selection, D-pad focus
                                                // and episode list.
                                                if (animeHits.isEmpty()) {
                                                    statusLabel.setText(
                                                            "未搜到「" + q + "」，请尝试缩短关键词或去掉年份后重试");
                                                } else {
                                                    statusLabel.setText(
                                                            "找到 "
                                                                    + animeHits.size()
                                                                    + " 个匹配作品，请点击左侧作品查看分集");
                                                    if (!animeRowViews.isEmpty()) {
                                                        animeRowViews.get(0).requestFocus();
                                                    }
                                                    loadEpisodesForIndex.run(0);
                                                }
                                            });
                    searchExecutor.execute(
                            () -> {
                                try {
                                    List<DanmuProvider.AnimeHit> hits =
                                            builtin
                                                    ? ((TvDanmuProvider) provider)
                                                            .searchAnimes(
                                                                    q,
                                                                    q.equals(defaultQuery)
                                                                            ? releaseYear
                                                                            : 0,
                                                                    token,
                                                                    publish)
                                                    : provider.searchAnimes(q, token);
                                    publish.ready(hits);
                                } catch (Exception err) {
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || ticket != searchSeq.get()
                                                        || token.isCancelled()) {
                                                    return;
                                                }
                                                statusLabel.setText(
                                                        builtin
                                                                ? "内置弹幕搜索失败，请重试"
                                                                : "搜索弹幕失败：" + a.message(err));
                                            });
                                }
                            });
                };

        View wrappedInput =
                TvQrInputHelper.wrap(a, input, "搜索弹幕剧名", false, false, false, runSearch);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, -2, 1f);
        searchRow.addView(wrappedInput, inputLp);

        Button searchBtn = a.button("搜索", "danmu-manual-search-btn", runSearch);
        searchBtn.setMinHeight(a.dp(42));
        searchBtn.setMinimumHeight(a.dp(42));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-2, a.dp(42));
        btnLp.leftMargin = a.dp(8);
        searchRow.addView(searchBtn, btnLp);
        root.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));
        root.addView(statusLabel, new LinearLayout.LayoutParams(-1, -2));

        int paneH = computePaneHeightPx(a);
        LinearLayout panes = a.row();
        panes.setClipChildren(true);
        panes.setClipToPadding(true);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, paneH, 1f);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, paneH, 1.05f);
        rightLp.leftMargin = a.dp(10);
        panes.addView(animeScroll, leftLp);
        panes.addView(epScroll, rightLp);
        root.addView(panes, new LinearLayout.LayoutParams(-1, -2));

        Dialog dlg =
                new AppDialog.Builder(a)
                        .setTitle(builtin ? "手动搜索弹幕 · 内置平台" : "手动搜索匹配弹幕")
                        .setWide(true)
                        .setDisableContentScroll(true)
                        .setView(root)
                        .setNegativeButton("关闭", null)
                        .show();
        dlg.setOnDismissListener(
                d -> {
                    searchSeq.incrementAndGet();
                    episodeSeq.incrementAndGet();
                    if (activeSearchToken[0] != null) activeSearchToken[0].cancel();
                    if (activeEpisodeToken[0] != null) {
                        activeEpisodeToken[0].cancel();
                    }
                    if (lookup != null) lookup.shutdownNow();
                    dialogHolder[0] = null;
                    TvQrInputHelper.dismissActive();
                    if (onDismiss != null) onDismiss.onDismiss(d);
                });
        dialogHolder[0] = dlg;

        if (!defaultQuery.isEmpty()) {
            searchBtn.post(runSearch);
        } else {
            input.post(input::requestFocus);
        }
        return dlg;
    }

    private static void stylePaneScroll(MainActivity a, TvScrollView sv) {
        sv.setBackground(
                TvV17Surface.rounded(0x36141a24, a.dp(10), 0x28ffffff, Math.max(1, a.dp(1))));
        sv.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6));
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setVerticalScrollBarEnabled(false);
    }

    static void applyAnimeRowStyle(
            MainActivity a, TextView tv, boolean focused, boolean selected, String baseLabel) {
        String prefix = selected ? "▸ " : "";
        tv.setText(prefix + (baseLabel == null ? "" : baseLabel));
        if (focused) {
            tv.setBackground(
                    TvV17Surface.rounded(0xfff5f5f7, a.dp(8), 0xffffffff, Math.max(1, a.dp(1.5f))));
            tv.setTextColor(MainActivity.DARK);
            tv.setTypeface(null, Typeface.BOLD);
        } else if (selected) {
            tv.setBackground(
                    TvV17Surface.rounded(0x380a84ff, a.dp(8), 0xff5ac8fa, Math.max(1, a.dp(1.5f))));
            tv.setTextColor(Color.WHITE);
            tv.setTypeface(null, Typeface.BOLD);
        } else {
            tv.setBackground(TvV17Surface.rounded(0x12ffffff, a.dp(8), 0, 0));
            tv.setTextColor(0xffd8e0ea);
            tv.setTypeface(null, Typeface.NORMAL);
        }
    }

    private static void applyEpisodeRowStyle(
            MainActivity a, TextView tv, boolean focused, boolean isPreMatched, String baseLabel) {
        String prefix = isPreMatched ? "✓ " : "";
        tv.setText(prefix + (baseLabel == null ? "" : baseLabel));
        if (focused) {
            tv.setBackground(
                    TvV17Surface.rounded(0xfff5f5f7, a.dp(8), 0xffffffff, Math.max(1, a.dp(1.5f))));
            tv.setTextColor(MainActivity.DARK);
            tv.setTypeface(null, Typeface.BOLD);
        } else if (isPreMatched) {
            tv.setBackground(
                    TvV17Surface.rounded(0x2e30d158, a.dp(8), 0x7330d158, Math.max(1, a.dp(1))));
            tv.setTextColor(0xffe8fff0);
            tv.setTypeface(null, Typeface.BOLD);
        } else {
            tv.setBackground(TvV17Surface.rounded(0x12ffffff, a.dp(8), 0, 0));
            tv.setTextColor(0xffd8e0ea);
            tv.setTypeface(null, Typeface.NORMAL);
        }
    }
}
