// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

/** Manual binding is always a programme choice followed by an explicit episode tap. */
final class MobileDanmuPicker {
    interface Callback {
        void selected(String keyword, Candidate item);

        void clear();
    }

    static void show(
            MainActivity a,
            MobileDanmuProvider provider,
            String keyword,
            boolean hasBinding,
            Callback cb) {
        if (a.isFinishing() || a.isDestroyed()) return;
        new MobileDanmuPicker(a, provider, cb).open(keyword, hasBinding);
    }

    private final MainActivity a;
    private final MobileDanmuProvider provider;
    private final Callback callback;
    private final MobileTheme.Palette palette;
    private final CloudTvSession session;
    private final long account;
    private final int generation;
    private final Cms.Line line;
    private final Cms.Episode episode;

    private MobileBottomSheet.SheetHandle sheet;
    private final EditText input;
    private final LinearLayout searchRow, programRow;
    private final TextView heading, programTitle, status;
    private final ListView list;
    private String keyword;
    private List<Candidate> programs;
    private int programPosition;
    private CancellationToken catalogRequest;
    private CancellationToken request;
    private boolean closed;

    private MobileDanmuPicker(MainActivity activity, MobileDanmuProvider provider, Callback cb) {
        a = activity;
        this.provider = provider;
        callback = cb;
        palette = MobileTheme.of(a);
        session = CloudTvSession.get(a);
        account = session.generation();
        generation = a.generation;
        line = a.activeLine;
        episode = a.activeEpisode;
        input = new EditText(a);
        searchRow = a.row();
        programRow = a.row();
        heading = a.text("选择弹幕节目", 17, palette.textPrimary);
        programTitle = a.text("", 14, palette.textPrimary);
        status = a.text("", 14, palette.textSecondary);
        list = new ListView(a);
    }

    private TextView button(String caption, int color, Runnable action) {
        TextView view = a.text(caption, 14, color);
        view.setGravity(Gravity.CENTER);
        view.setMinimumHeight(a.dp(44));
        view.setPadding(a.dp(10), 0, a.dp(10), 0);
        view.setTypeface(null, Typeface.BOLD);
        MobileMotion.bindPress(view, 0.94f);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void open(String initial, boolean hasBinding) {
        LinearLayout body = a.vertical();
        body.setFocusableInTouchMode(true);
        LinearLayout header = a.row();
        heading.setTypeface(null, Typeface.BOLD);
        heading.setSingleLine();
        heading.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (hasBinding) {
            header.addView(
                    button(
                            "解除绑定",
                            palette.danger,
                            () -> {
                                if (!active()) return;
                                close();
                                callback.clear();
                            }));
        }
        header.addView(button("取消", palette.textSecondary, this::close));
        body.addView(header);

        input.setSaveEnabled(false);
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(120)});
        if (MobileDanmuProvider.searchable(initial)) input.setText(initial.trim());
        input.setSelection(input.length());
        searchRow.addView(
                MobileSectionGroup.searchBar(a, input, "输入节目名称", null),
                new LinearLayout.LayoutParams(0, -2, 1));
        searchRow.addView(button("搜索", palette.accent, () -> search(true)));
        body.addView(searchRow);
        input.setOnEditorActionListener(
                (v, action, key) -> {
                    if (action != EditorInfo.IME_ACTION_SEARCH
                            && (key == null
                                    || key.getKeyCode() != KeyEvent.KEYCODE_ENTER
                                    || key.getAction() != KeyEvent.ACTION_DOWN)) {
                        return false;
                    }
                    search(true);
                    return true;
                });
        input.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        if (closed) return;
                        cancelRequest();
                        programs = null;
                        message("输入节目名称后点搜索", null);
                    }
                });

        programRow.addView(
                button(
                        "返回节目",
                        palette.accent,
                        () -> {
                            if (!active()) return;
                            cancelEpisodes();
                            showRows(programs, true);
                        }));
        programTitle.setMaxLines(2);
        programTitle.setEllipsize(TextUtils.TruncateAt.END);
        programRow.addView(programTitle, new LinearLayout.LayoutParams(0, -2, 1));
        programRow.setVisibility(View.GONE);
        body.addView(programRow);
        a.gap(body, 6);

        FrameLayout results = new FrameLayout(a);
        results.setMinimumHeight(a.dp(300));
        list.setDivider(new ColorDrawable(palette.hairline));
        list.setDividerHeight(MobileTheme.hairlinePx(a));
        // The sheet's drag gesture recognises ScrollView only. Keep swipes inside this ListView.
        list.setOnTouchListener(
                (v, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return false;
                });
        results.addView(list, new FrameLayout.LayoutParams(-1, -1));
        status.setGravity(Gravity.CENTER);
        status.setMinimumHeight(a.dp(48));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        results.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        body.addView(results, new LinearLayout.LayoutParams(-1, -2));

        sheet = MobileBottomSheet.showHandle(a, null, null, null, null, body, false);
        if (sheet.dialog == null) return;
        sheet.setOnUserDismissInitiated(this::stop);
        sheet.dialog.setOnDismissListener(d -> stop());
        body.requestFocus();
        a.ui.postDelayed(checkContext, 500);
        search(false);
    }

    private void search(boolean refresh) {
        if (!active()) return;
        keyword = input.getText().toString().trim();
        cancelRequest();
        if (!MobileDanmuProvider.searchable(keyword)) {
            message("请输入节目名称", null);
            return;
        }
        input.clearFocus();
        InputMethodManager ime =
                (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (ime != null) ime.hideSoftInputFromWindow(input.getWindowToken(), 0);
        programPosition = 0;
        load(null, refresh);
    }

    private void load(Candidate program, boolean refresh) {
        if (!active()) return;
        if (program == null) {
            cancelRequest();
            programs = null;
        } else cancelEpisodes();
        if (program != null) {
            heading.setText("选择本集弹幕");
            searchRow.setVisibility(View.GONE);
            programRow.setVisibility(View.VISIBLE);
            programTitle.setText(origin(program) + " · " + title(program));
        }
        message(program == null ? "正在搜索节目…" : "正在获取分集…", null);
        final String term = keyword;
        final CancellationToken token = new CancellationToken();
        if (program == null) catalogRequest = token;
        else request = token;
        try {
            a.worker.execute(
                    () -> {
                        if (token.isCancelled() || account != session.generation()) return;
                        try {
                            List<Candidate> rows =
                                    program == null
                                            ? provider.programs(
                                                    term,
                                                    token,
                                                    refresh,
                                                    first ->
                                                            a.ui.post(
                                                                    () ->
                                                                            receivePrograms(
                                                                                    token, first,
                                                                                    false)))
                                            : provider.listEpisodes(
                                                    program.sourceOrigin, program.animeId, token);
                            a.ui.post(() -> receive(token, program, rows));
                        } catch (IOException | RuntimeException failed) {
                            a.ui.post(() -> receive(token, program, null));
                        }
                    });
        } catch (RejectedExecutionException unavailable) {
            receive(token, program, null);
        }
    }

    private void receivePrograms(CancellationToken token, List<Candidate> rows, boolean done) {
        if (catalogRequest != token || token.isCancelled() || !active()) return;
        if (done) catalogRequest = null;
        if (programs != null) {
            // Append in place. The user may have scrolled or already opened the
            // episode list, in which case the new choices are ready on return.
            if (rows != null && rows.size() > programs.size()) {
                programs.addAll(rows.subList(programs.size(), rows.size()));
                if (searchRow.getVisibility() == View.VISIBLE
                        && list.getAdapter() instanceof ArrayAdapter)
                    ((ArrayAdapter<?>) list.getAdapter()).notifyDataSetChanged();
            }
            return;
        }
        if (rows == null || rows.isEmpty()) {
            message((rows == null ? "加载失败" : "没有找到节目") + "，点此重试", () -> load(null, true));
            return;
        }
        programs = rows;
        showRows(programs, true);
    }

    private void receive(CancellationToken token, Candidate program, List<Candidate> rows) {
        if (program == null) {
            receivePrograms(token, rows, true);
            return;
        }
        if (request != token || token.isCancelled() || !active()) return;
        request = null;
        if (rows == null || rows.isEmpty()) {
            String error = rows == null ? "加载失败" : "暂无可选分集";
            message(error + "，点此重试", () -> load(program, true));
            return;
        }
        showRows(rows, false);
    }

    private void message(String text, Runnable retry) {
        list.setVisibility(View.GONE);
        list.setOnItemClickListener(null);
        list.setAdapter(null);
        status.setText(text);
        status.setTextColor(retry == null ? palette.textSecondary : palette.accent);
        status.setOnClickListener(retry == null ? null : v -> retry.run());
        status.setClickable(retry != null);
        status.setVisibility(View.VISIBLE);
    }

    private void showRows(List<Candidate> rows, boolean choosingProgram) {
        if (choosingProgram) {
            heading.setText("选择弹幕节目");
            programRow.setVisibility(View.GONE);
            searchRow.setVisibility(View.VISIBLE);
        }
        status.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        list.setAdapter(
                new ArrayAdapter<Candidate>(a, 0, rows) {
                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        LinearLayout row = (LinearLayout) convertView;
                        if (row == null) {
                            row = a.row();
                            row.setMinimumHeight(a.dp(50));
                            row.setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(10));
                            TextView label = a.text("", 15, palette.textPrimary);
                            label.setMaxLines(3);
                            label.setEllipsize(TextUtils.TruncateAt.END);
                            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                            TextView badge = a.text("", 12, palette.accent);
                            badge.setBackground(MobileTheme.subtleBg(a, 8));
                            badge.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4));
                            row.addView(badge);
                        }
                        Candidate item = getItem(position);
                        String label =
                                choosingProgram
                                        ? title(item)
                                        : MobileDanmuMatch.episodeLabel(
                                                item.animeTitle, item.episodeTitle);
                        if (label.isEmpty() || (!choosingProgram && "未标集号".equals(label))) {
                            label = "未标注集名（列表第 " + (position + 1) + " 项）";
                        }
                        ((TextView) row.getChildAt(0)).setText(label);
                        ((TextView) row.getChildAt(1))
                                .setText(choosingProgram ? origin(item) : "选用");
                        return row;
                    }
                });
        list.setSelection(choosingProgram ? programPosition : 0);
        list.setOnItemClickListener(
                (parent, view, position, id) -> {
                    if (!active() || position < 0 || position >= rows.size()) return;
                    Candidate selected = rows.get(position);
                    if (choosingProgram) {
                        programPosition = list.getFirstVisiblePosition();
                        load(selected, false);
                    } else {
                        close();
                        callback.selected(keyword, selected);
                    }
                });
    }

    private static String title(Candidate item) {
        int suffix = item.animeTitle.lastIndexOf("】from ");
        return suffix < 0 ? item.animeTitle : item.animeTitle.substring(0, suffix + 1);
    }

    private static String origin(Candidate item) {
        switch (item.sourceOrigin) {
            case "builtin:qq":
            case "builtin:tencent":
                return "腾讯视频";
            case "builtin:qiyi":
            case "builtin:iqiyi":
                return "爱奇艺";
            case "builtin:youku":
                return "优酷";
            case "builtin:imgo":
            case "builtin:mgtv":
                return "芒果TV";
            case "builtin:bilibili":
            case "builtin:bili":
                return "哔哩哔哩";
            case "builtin:360":
                return "360 影视";
            case "builtin:sohu":
                return "搜狐视频";
            case "builtin:leshi":
                return "乐视视频";
            case "builtin:migu":
                return "咪咕视频";
            case "builtin:hanjutv":
                return "韩剧TV";
            case "builtin:renren":
                return "人人视频";
            case "builtin:aiyifan":
                return "爱壹帆";
            case "builtin:douban-tencent":
                return "豆瓣 · 腾讯视频";
            case "builtin:douban-iqiyi":
                return "豆瓣 · 爱奇艺";
            case "builtin:douban-youku":
                return "豆瓣 · 优酷";
            case "builtin:douban-bilibili":
                return "豆瓣 · 哔哩哔哩";
            default:
                return item.sourceOrigin.replace("builtin:", "");
        }
    }

    // Dismiss even when playback advances while the user is reading an already-loaded list.
    private final Runnable checkContext =
            new Runnable() {
                @Override
                public void run() {
                    if (active()) a.ui.postDelayed(this, 500);
                }
            };

    private boolean active() {
        if (closed) return false;
        if (a.isFinishing()
                || a.isDestroyed()
                || !sheet.dialog.isShowing()
                || account != session.generation()
                || generation != a.generation
                || episode != a.activeEpisode
                || line != a.activeLine) {
            close();
            return false;
        }
        return true;
    }

    private void cancelRequest() {
        if (catalogRequest != null) catalogRequest.cancel();
        catalogRequest = null;
        cancelEpisodes();
    }

    private void cancelEpisodes() {
        if (request != null) request.cancel();
        request = null;
    }

    private void stop() {
        closed = true;
        cancelRequest();
        a.ui.removeCallbacks(checkContext);
    }

    private void close() {
        if (closed) return;
        stop();
        sheet.dismiss();
    }
}
