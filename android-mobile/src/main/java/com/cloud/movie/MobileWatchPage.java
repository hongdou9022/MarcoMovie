package com.cloud.movie;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;

/** A single watch destination for cards, search, recommendations and resume.
 * The existing detail resolver still owns matching and history. No view owns a second decoder. */
final class MobileWatchPage {
    private final MainActivity a;
    private final MainActivity.Screen screen;
    private final int generation;
    private final MobileTheme.Palette colors;
    private final LinearLayout page, body, lines, episodes;
    private final ScrollView scroll;
    private final FrameLayout stage, slot, leave;
    private final ScrollView resolver;
    private final TextView title, facts, status, busy, lineCount, episodeTotal, season, episodeNote;
    private final TextView favoriteText, currentEpisode, nextEpisode, alternative;
    private final LinearLayout note, noteHeader, epBar, sources;
    private final MobileIcons.IconView star, danmu, follow;
    private final Runnable route;
    private final View source, retry, showAll, sort;
    private final HorizontalScrollView lineScroll;
    private final List<Integer> validLines = new ArrayList<>();
    private Cms.Site site;
    private Cms.Video video;
    private Cms.Line line;
    private Cms.Episode episode;
    private int at, columns = 6, width, height;
    private boolean started, landscape, descending;
    private Runnable advanced;
    private final boolean restoring;
    private final int tint;

    MobileWatchPage(
            MainActivity host,
            Cms.Site origin,
            Cms.Video listing,
            FrameLayout output,
            TextView loading,
            HorizontalScrollView ratings,
            View favorite,
            Runnable pick,
            Runnable synopsis,
            View scrape) {
        a = host;
        screen = a.current;
        generation = a.generation;
        restoring = a.restoringWatchPlayer;
        colors = MobileTheme.of(a);
        tint = colors.isDark && colors.accent == 0xff007aff ? 0xff4ba5ff : colors.accent;
        site = origin;
        video = listing;
        route = pick;
        status = loading;
        slot = output;
        page = a.vertical();
        page.setTag("watch-page");
        page.setBackgroundColor(colors.bgCanvas);
        a.root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        stage = new FrameLayout(a);
        stage.setBackgroundColor(0xff07090c);
        stage.setTag("watch-stage");
        page.addView(stage, box(-1, px(218)));
        LinearLayout waiting = a.vertical();
        busy = text(clean(video.title), 15, Color.WHITE, true);
        busy.setGravity(Gravity.CENTER);
        waiting.addView(busy, box(-1, -2));
        status.setTextColor(0xffb8c3d5);
        status.setTextSize(13);
        status.setMaxLines(3);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(px(18), px(7), px(18), px(2));
        waiting.addView(status, box(-1, -2));
        LinearLayout alternatives = row();
        alternatives.setGravity(Gravity.CENTER);
        retry =
                stageButton(
                        "重试",
                        () -> {
                            if (alive()) {
                                a.resumeAt = 0;
                                a.refresh();
                            }
                        });
        retry.setVisibility(View.GONE);
        alternatives.addView(retry, box(px(70), px(38)));
        alternative = stageButton("切换线路", pick);
        alternatives.addView(alternative, box(px(116), px(38)));
        waiting.addView(alternatives, box(-1, -2));
        resolver = new ScrollView(a);
        resolver.setFillViewport(true);
        waiting.setGravity(Gravity.CENTER);
        resolver.addView(waiting, new ScrollView.LayoutParams(-1, -2));
        stage.addView(resolver, new FrameLayout.LayoutParams(-1, -1));
        View back = MobileIcons.view(a, MobileIcons.IC_BACK, 19, Color.WHITE);
        leave = new FrameLayout(a);
        leave.addView(back, new FrameLayout.LayoutParams(px(20), px(20), Gravity.CENTER));
        leave.setContentDescription("返回");
        leave.setOnClickListener(v -> a.onBackPressed());
        FrameLayout.LayoutParams corner =
                new FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP | Gravity.LEFT);
        corner.topMargin = a.statusBarHeight();
        stage.addView(leave, corner);
        // The inline player owns all controls while mounted. Its video surface may be
        // transparent during decoder handoff. Keep the resolver and its buttons out
        // of both the visible stack and accessibility navigation until it unmounts.
        slot.setOnHierarchyChangeListener(
                new ViewGroup.OnHierarchyChangeListener() {
                    private void sync() {
                        int visibility = slot.getChildCount() == 0 ? View.VISIBLE : View.GONE;
                        resolver.setVisibility(visibility);
                        leave.setVisibility(visibility);
                    }

                    @Override
                    public void onChildViewAdded(View parent, View child) {
                        sync();
                    }

                    @Override
                    public void onChildViewRemoved(View parent, View child) {
                        sync();
                    }
                });
        stage.addView(slot, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        body = a.vertical();
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        a.scroll = scroll;
        a.body = body;

        LinearLayout heading = row();
        title = text(clean(video.title), 21, colors.textPrimary, true);
        heading.addView(title, weight());
        TextView info = link("简介  ›", synopsis);
        info.setTag("watch-intro");
        heading.addView(info, box(px(59), px(46)));
        body.addView(heading, box(-1, -2));
        facts = text("", 13, colors.textSecondary, false);
        facts.setPadding(0, 0, 0, px(5));
        body.addView(facts, box(-1, -2));
        ratings.setPadding(0, px(2), 0, px(7));
        body.addView(ratings, box(-1, -2));
        divider();
        LinearLayout actions = row();
        star = tool(actions, MobileIcons.IC_STAR, "收藏", favorite::performClick);
        favoriteText = (TextView) ((LinearLayout) star.getParent()).getChildAt(1);
        follow = tool(actions, MobileIcons.IC_TIMER, "追剧", this::followSeries);
        ((View) follow.getParent()).setTag("watch-follow");
        ((View) follow.getParent()).setVisibility(View.GONE);
        MobileIcons.IconView down = tool(actions, MobileIcons.IC_DOWNLOAD, "缓存", this::download);
        ((View) down.getParent()).setTag("episodes-download");
        tool(actions, MobileIcons.IC_SLIDERS, "倍速", this::speeds);
        danmu = tool(actions, MobileIcons.IC_DANMAKU, "弹幕", this::toggleDanmu);
        danmu.setTint(DanmuSettingsPanel.loadConfig(a, false).enabled ? tint : colors.textPrimary);
        MobileIcons.IconView extra =
                tool(actions, MobileIcons.IC_MORE, "更多", () -> options(scrape));
        ((View) extra.getParent()).setTag("watch-options");
        body.addView(actions, box(-1, -2));
        divider();
        sources = row();
        sources.addView(text("线路", 16, colors.textPrimary, true));
        lineCount = text("", 12, colors.textSecondary, false);
        lineCount.setPadding(px(8), 0, 0, 0);
        sources.addView(lineCount, weight());
        source = link("切换线路  ›", route);
        source.setTag("detail-source-pill");
        sources.addView(source, box(px(100), px(45)));
        body.addView(sources, box(-1, -2));
        lineScroll = new HorizontalScrollView(a);
        lineScroll.setHorizontalScrollBarEnabled(false);
        lines = row();
        lineScroll.addView(lines);
        body.addView(lineScroll, box(-1, -2));

        epBar = row();
        season = text("选集", 16, colors.textPrimary, true);
        season.setOnClickListener(
                v -> {
                    if (advanced != null) advanced.run();
                });
        epBar.addView(season);
        episodeTotal = text("", 12, colors.textSecondary, false);
        episodeTotal.setPadding(px(8), 0, 0, 0);
        epBar.addView(episodeTotal, weight());
        sort =
                link(
                        "⇅  正序",
                        () -> {
                            descending = !descending;
                            redrawEpisodes();
                        });
        sort.setTag("episodes-order");
        epBar.addView(sort, box(px(68), px(46)));
        showAll = link("全部  ›", this::allEpisodes);
        showAll.setTag("episodes-all-grid");
        epBar.addView(showAll, box(-2, px(46)));
        body.addView(epBar, box(-1, -2));
        episodes = a.vertical();
        episodes.setTag("detail-episodes");
        body.addView(episodes, box(-1, -2));
        note = a.vertical();
        note.setPadding(px(14), px(4), px(10), px(5));
        note.setBackground(a.bg(colors.bgCard, 15));
        noteHeader = row();
        currentEpisode = text("", 14, colors.textPrimary, true);
        noteHeader.addView(currentEpisode, weight());
        nextEpisode =
                link(
                        "下一集  ›",
                        () -> {
                            if (line != null && at >= 0 && at + 1 < line.episodes.size())
                                choose(line, at + 1, 0, false);
                        });
        nextEpisode.setTextColor(tint);
        nextEpisode.setTag("watch-next");
        noteHeader.addView(nextEpisode, box(px(79), px(40)));
        noteHeader.setMinimumHeight(px(40));
        note.addView(noteHeader, box(-1, -2));
        episodeNote = text("", 13, colors.textSecondary, false);
        episodeNote.setSingleLine(false);
        episodeNote.setMaxLines(4);
        episodeNote.setLineSpacing(px(3), 1);
        episodeNote.setPadding(0, 0, px(5), px(8));
        note.setOnClickListener(v -> synopsis.run());
        note.addView(episodeNote, box(-1, -2));
        body.addView(note, box(-1, -2));
        sources.setVisibility(View.GONE);
        lineScroll.setVisibility(View.GONE);
        epBar.setVisibility(View.GONE);
        metadata();
    }

    private int px(float dp) {
        return a.dp(dp);
    }

    private static LinearLayout.LayoutParams box(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private String clean(String value) {
        return value == null || MobileDetailScreen.isPlaceholderMeta(value) ? "" : value.trim();
    }

    private boolean alive() {
        return !a.isDestroyed()
                && !a.isFinishing()
                && a.current == screen
                && a.generation == generation
                && page.getParent() == a.root;
    }

    private LinearLayout row() {
        LinearLayout view = a.row();
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setBaselineAligned(false);
        return view;
    }

    private TextView text(String value, float size, int color, boolean bold) {
        TextView result = a.text(value, size, color);
        if (bold) result.setTypeface(Typeface.DEFAULT_BOLD);
        result.setSingleLine(true);
        result.setIncludeFontPadding(false);
        result.setEllipsize(TextUtils.TruncateAt.END);
        return result;
    }

    private void divider() {
        View rule = new View(a);
        rule.setBackgroundColor(colors.hairline);
        body.addView(rule, box(-1, Math.max(1, px(.5f))));
    }

    private TextView link(String label, Runnable action) {
        TextView v = text(label, 13, colors.textSecondary, false);
        v.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        v.setPadding(px(4), 0, px(4), 0);
        v.setOnClickListener(
                view -> {
                    if (alive()) action.run();
                });
        MobileMotion.bindPress(v, .95f);
        return v;
    }

    private TextView stageButton(String name, Runnable task) {
        TextView v = link(name, task);
        v.setTextColor(0xff80bcff);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    private MobileIcons.IconView tool(LinearLayout parent, int icon, String label, Runnable work) {
        LinearLayout v = a.vertical();
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, px(8), 0, px(8));
        MobileIcons.IconView image = MobileIcons.create(a, icon, 20, colors.textPrimary);
        v.addView(image, box(px(21), px(21)));
        TextView name = text(label, 12, colors.textPrimary, false);
        name.setPadding(0, px(3), 0, 0);
        name.setGravity(Gravity.CENTER);
        v.addView(name, box(-2, -2));
        v.setOnClickListener(
                view -> {
                    if (alive()) work.run();
                });
        MobileMotion.bindPress(v, .93f);
        parent.addView(v, weight());
        return image;
    }

    // Keep the normal 16:9 cap. In a short window share the usable space between
    // the controls and at least one scrollable row, even on return from fullscreen.
    static int inlineHeight(
            MainActivity a, int width, int height, int top, int bottom, boolean watch) {
        int preferred =
                Math.min(
                        Math.round(width * 9f / 16) + top,
                        Math.round(height * (watch ? .52f : .48f)));
        int room = Math.max(0, height - top - bottom);
        int reserved = Math.min(a.dp(48), Math.max(0, room - a.dp(44)));
        int minimum = watch ? top + a.dp(96) : Math.max(a.dp(180), top + a.dp(96));
        return Math.min(Math.max(preferred, minimum), top + room - reserved);
    }

    void layout(MobilePostureLayout.Spec spec) {
        if (spec == null || !alive()) return;
        width = spec.windowWidthPx;
        height = spec.windowHeightPx;
        int inset = Math.max(a.statusBarHeight(), spec.combinedSafeInsetsPx.top);
        int bottom = a.navigationBarHeight();
        landscape = width > height && !restoring;
        int mediaHeight =
                landscape && a.inlinePlayer == null
                        ? height
                        : inlineHeight(a, width, height, inset, bottom, true);
        FrameLayout.LayoutParams corner = (FrameLayout.LayoutParams) leave.getLayoutParams();
        if (corner.topMargin != inset) {
            corner.topMargin = inset;
            leave.setLayoutParams(corner);
        }
        resolver.setPadding(
                px(48),
                inset,
                Math.min(px(48), Math.max(0, width - px(236))),
                mediaHeight == height ? bottom : 0);
        ViewGroup.LayoutParams lp = stage.getLayoutParams();
        if (lp.height != mediaHeight) {
            lp.height = mediaHeight;
            stage.setLayoutParams(lp);
        }
        int side = Math.max(px(16), (width - px(710)) / 2);
        body.setPadding(side, px(6), side, px(16) + bottom);
        int cells = Math.max(3, Math.min(10, (width - 2 * side + px(7)) / px(56)));
        if (columns != cells) {
            columns = cells;
            redrawEpisodes();
        }
        if (a.inlinePlayer != null && !a.inlinePlayer.isClosed())
            a.inlinePlayer.rebindHostSlot(slot, width, mediaHeight, inset);
    }

    void bind(
            Cms.Site selected,
            Cms.Video data,
            MobileDetailScreen.PrimaryPlayAction target,
            int initialLine,
            Runnable more) {
        site = selected;
        video = data;
        advanced = more;
        validLines.clear();
        for (int i = 0; i < video.lines.size(); i++) {
            Cms.Line l = video.lines.get(i);
            if (l != null && !l.episodes.isEmpty()) validLines.add(i);
        }
        line = null;
        episode = null;
        at = -1;
        if (target != null
                && !target.requiresReselection
                && target.line != null
                && validLines.contains(data.lines.indexOf(target.line))) {
            line = target.line;
            episode = target.episode;
            at = target.episodeIndex;
        } else if (!validLines.isEmpty()) {
            line =
                    data.lines.get(
                            validLines.contains(initialLine) ? initialLine : validLines.get(0));
        }
        if (a.inlinePlayer != null
                && !a.inlinePlayer.isClosed()
                && video.lines.contains(a.activeLine)) {
            line = a.activeLine;
            episode = a.activeEpisode;
            at = MobileDetailScreen.resolveEpisodeIndexInLine(line, episode);
        }
        busy.setText(clean(video.title));
        status.setText(line == null ? "未找到可播放的剧集" : episode == null ? "请重新选择剧集" : "正在准备播放…");
        retry.setVisibility(line == null ? View.VISIBLE : View.GONE);
        boolean select = line != null && episode == null;
        alternative.setText(select ? "选集" : "切换线路");
        alternative.setOnClickListener(
                v -> {
                    if (select) allEpisodes();
                    else route.run();
                });
        if (!a.privateMode) {
            MobileSeries series = new MobileSeries(a);
            series.observed(site, video);
            followState(series);
        }
        redrawLines();
        redrawEpisodes();
    }

    void failure(String message) {
        if (!alive()) return;
        started = false;
        retry.setVisibility(View.VISIBLE);
        status.setVisibility(View.VISIBLE);
        status.setText(
                TextUtils.isEmpty(message) || message.contains("下方网页")
                        ? "未获取到播放地址，请重试或切换线路"
                        : message);
    }

    void accountRequired(boolean signedIn) {
        alternative.setText(signedIn ? "刷新网站线路" : "登录大会员账号");
        alternative.setOnClickListener(
                view -> {
                    if (!alive()) return;
                    if (signedIn) CloudTvMobilePanel.refresh(a, true);
                    else CloudTvMobilePanel.show(a);
                });
    }

    void playWhenReady(MobileDetailScreen.PrimaryPlayAction action) {
        if (started
                || restoring
                || action == null
                || action.requiresReselection
                || action.line == null
                || action.episode == null
                || line != action.line) return;
        // Post once, after the resolver has finished binding every action. A later scraper or
        // catalogue callback must never restart a running session or override a manual pick.
        final Cms.Video expected = video;
        page.post(
                () -> {
                    if (started
                            || !alive()
                            || video != expected
                            || a.inlinePlayer != null
                            || a.player != null) return;
                    choose(action.line, action.episodeIndex, action.resumePositionMs, false);
                });
    }

    int lineIndex() {
        return video.lines.indexOf(line);
    }

    boolean playing(Cms.Line selected, Cms.Episode current) {
        if (!alive() || !video.lines.contains(selected)) return false;
        started = true;
        line = selected;
        episode = current;
        at = MobileDetailScreen.resolveEpisodeIndexInLine(line, current);
        redrawLines();
        redrawEpisodes();
        return true;
    }

    private void choose(Cms.Line next, int index, int position, boolean switchLine) {
        if (!alive() || !video.lines.contains(next) || index < 0 || index >= next.episodes.size())
            return;
        if (!CloudTvManagedSites.playable(a, site)) {
            a.toast("线路已更新，请重新选择");
            return;
        }
        started = true;
        retry.setVisibility(View.GONE);
        line = next;
        at = index;
        episode = next.episodes.get(index);
        MobileDetailScreen.playSelection(
                a, site, video, line, episode, index, position, landscape, switchLine);
    }

    private void followSeries() {
        MobileSeries series = new MobileSeries(a);
        MobileLibraryPage.editSchedule(
                a,
                series,
                series.followed(video),
                site,
                video,
                () -> {
                    if (alive()) followState(series);
                });
    }

    private void followState(MobileSeries series) {
        LinearLayout button = (LinearLayout) follow.getParent();
        boolean on = series.followed(video) != null;
        button.setVisibility(
                !validLines.isEmpty() && (!singleFeature() || on) ? View.VISIBLE : View.GONE);
        follow.setTint(on ? tint : colors.textPrimary);
        ((TextView) button.getChildAt(1)).setText(on ? "在追" : "追剧");
    }

    void favorite(boolean on) {
        star.setIcon(on ? MobileIcons.IC_HEART_FILLED : MobileIcons.IC_STAR);
        star.setTint(on ? 0xffff5866 : colors.textPrimary);
        favoriteText.setText(on ? "已收藏" : "收藏");
    }

    void metadata() {
        title.setText(clean(video.title));
        List<String> info = new ArrayList<>();
        for (String value : new String[] {video.year, video.area, video.genre, video.remarks}) {
            String item = clean(value);
            if (!item.isEmpty() && !info.contains(item)) info.add(item);
        }
        facts.setText(TextUtils.join("   ·   ", info));
        facts.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        String overview = "", caption = "";
        if (episode != null && at >= 0 && !singleFeature()) {
            caption = MobileEpisodeLabel.issue(video, episode.name);
            String label = episode.name == null ? "" : episode.name.trim();
            currentEpisode.setSingleLine(caption.isEmpty());
            if (caption.isEmpty()) {
                caption = MobileDetailScreen.resolveActiveEpisodeTitle(a, site, video, episode, at);
                if (TextUtils.isEmpty(caption) || caption.equals(label))
                    caption = WatchSpecs.episode(label);
                else if (!caption.contains(label))
                    caption = WatchSpecs.episode(label) + "   " + caption;
                else caption = WatchSpecs.episode(caption);
            } else currentEpisode.setMaxLines(3);
            overview = MobileDetailScreen.episodeSynopsis(a, site, video, episode, at);
        }
        if (TextUtils.isEmpty(overview))
            overview = MobileDetailScreen.sanitizeSynopsisText(video.description);
        boolean hasNext = line != null && at >= 0 && at + 1 < line.episodes.size();
        currentEpisode.setText(caption);
        nextEpisode.setVisibility(hasNext ? View.VISIBLE : View.GONE);
        boolean header = hasNext || !TextUtils.isEmpty(caption);
        noteHeader.setVisibility(header ? View.VISIBLE : View.GONE);
        episodeNote.setText(overview);
        episodeNote.setPadding(0, header ? 0 : px(8), px(5), px(8));
        episodeNote.setVisibility(TextUtils.isEmpty(overview) ? View.GONE : View.VISIBLE);
        note.setVisibility(header || !TextUtils.isEmpty(overview) ? View.VISIBLE : View.GONE);
    }

    private TextView chip(String label, boolean on, Runnable task) {
        TextView v = text(label, 14, on ? tint : colors.textPrimary, on);
        v.setGravity(Gravity.CENTER);
        v.setMinimumHeight(px(43));
        v.setBackground(a.bg(on ? colors.accentSoft : colors.bgCard, 12));
        v.setSelected(on);
        v.setOnClickListener(view -> task.run());
        MobileMotion.bindPress(v, .95f);
        return v;
    }

    // A movie often has a single "正片" on each line. The line chip itself is
    // the play action. Keep episode controls for a series with a partial line.
    private boolean singleFeature() {
        if (validLines.isEmpty()
                || (!TextUtils.isEmpty(video.tmdbSeriesId) && !"0".equals(video.tmdbSeriesId)))
            return false;
        for (int i : validLines) {
            Cms.Line candidate = video.lines.get(i);
            if (candidate.episodes.size() != 1
                    || !MobileEpisodeLabel.issue(video, candidate.episodes.get(0).name).isEmpty())
                return false;
        }
        return true;
    }

    private void redrawLines() {
        lines.removeAllViews();
        boolean feature = singleFeature();
        sources.setVisibility(validLines.isEmpty() ? View.GONE : View.VISIBLE);
        lineScroll.setVisibility(validLines.isEmpty() ? View.GONE : View.VISIBLE);
        lineScroll.setPadding(0, 0, 0, feature ? px(14) : 0);
        lineCount.setText(
                feature ? "正片  ·  " + validLines.size() + " 条可选" : validLines.size() + " 条");
        for (int index : validLines) {
            Cms.Line candidate = video.lines.get(index);
            String raw = clean(candidate.name);
            String label = raw.isEmpty() ? site.name + " " + (index + 1) : raw;
            boolean active = candidate == line && episode != null;
            String title = label;
            if (feature) {
                String version = clean(candidate.episodes.get(0).name);
                if (version.length() <= 12
                        && !version.isEmpty()
                        && !version.equals(label)
                        && !version.equals(video.title)
                        && !version.matches("正片|播放正片|0*1|第0*1集")) title += " · " + version;
                if (active) title = "▶  " + title;
            }
            TextView button =
                    chip(
                            title,
                            candidate == line,
                            () -> {
                                if (feature
                                        && (candidate == line || line == null || episode == null)) {
                                    if (active
                                            && a.inlinePlayer != null
                                            && !a.inlinePlayer.isClosed())
                                        a.inlinePlayer.watchReplayOrToggle();
                                    else choose(candidate, 0, 0, candidate != line);
                                    return;
                                }
                                if (candidate == line && episode != null) {
                                    route.run();
                                    return;
                                }
                                switchLine(candidate);
                            });
            button.setTag("watch-line-" + index);
            button.setContentDescription((feature ? "正片 · " : "") + "线路 " + label);
            button.setPadding(px(13), 0, px(13), 0);
            button.setMaxWidth(px(200));
            LinearLayout.LayoutParams lp = box(-2, -2);
            if (lines.getChildCount() > 0) lp.leftMargin = px(7);
            lines.addView(button, lp);
            if (candidate == line)
                button.post(
                        () -> {
                            if (button.getParent() == lines)
                                lineScroll.scrollTo(Math.max(0, button.getLeft()), 0);
                        });
        }
    }

    private void switchLine(Cms.Line candidate) {
        Cms.Episode target =
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(
                        video, line, episode, candidate);
        if (target == null) {
            showGrid(candidate);
            return;
        }
        int position =
                a.inlinePlayer != null
                        ? a.inlinePlayer.captureResumePosition()
                        : a.activeLine == line && a.activeEpisode == episode ? a.resumeAt : 0;
        choose(candidate, candidate.episodes.indexOf(target), Math.max(0, position), true);
    }

    private void redrawEpisodes() {
        episodes.removeAllViews();
        int total = line == null ? 0 : line.episodes.size();
        boolean display = total > 0 && !singleFeature();
        epBar.setVisibility(display ? View.VISIBLE : View.GONE);
        episodes.setVisibility(display ? View.VISIBLE : View.GONE);
        if (!display) {
            metadata();
            return;
        }
        ((TextView) sort).setText(descending ? "⇅  倒序" : "⇅  正序");
        sort.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
        showAll.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
        ((TextView) showAll).setText("全部 " + total + " 集  ›");
        episodeTotal.setText(total == 0 ? "" : total + " 集");
        season.setText("选集");
        if (total > 0) {
            int offset = at < 0 ? 0 : descending ? total - 1 - at : at;
            int start =
                    Math.max(
                            0,
                            Math.min(
                                    (offset / columns) * columns,
                                    Math.max(0, total - 2 * columns)));
            start = (start / columns) * columns;
            if (offset - start >= 2 * columns) start += columns;
            grid(episodes, line, start, Math.min(total, start + columns * 2), null);
        }
        metadata();
    }

    private void grid(LinearLayout target, Cms.Line candidate, int start, int end, Dialog[] sheet) {
        int total = candidate.episodes.size();
        final boolean reverse = descending;
        int perRow =
                total == 1
                        ? 1
                        : MobileEpisodeLabel.columns(
                                video,
                                candidate,
                                start,
                                end,
                                reverse,
                                columns,
                                Math.min(columns * 56, sheet == null ? 710 : 480));
        // Keep two preview rows around the active episode, even after reversing a long series.
        if (sheet == null && perRow < columns) {
            int offset = at < 0 ? 0 : reverse ? total - 1 - at : at;
            start =
                    Math.max(
                            start,
                            Math.min(start + (offset - start) / perRow * perRow, end - 2 * perRow));
            end = Math.min(end, start + 2 * perRow);
        }
        for (int r = start; r < end; r += perRow) {
            LinearLayout row = new WatchEpisodeRow(a, perRow);
            for (int col = 0; col < perRow; col++) {
                int offset = r + col;
                LinearLayout.LayoutParams lp = weight();
                if (col > 0) lp.leftMargin = px(7);
                if (offset >= end) {
                    row.addView(new Space(a), lp);
                    continue;
                }
                int index = reverse ? total - 1 - offset : offset;
                Cms.Episode ep = candidate.episodes.get(index);
                boolean active = candidate == line && index == at;
                String name = ep.name == null ? "" : ep.name.trim();
                String label = MobileEpisodeLabel.cell(video, name, index, total == 1 ? 0 : 5);
                TextView choice =
                        chip(
                                (active ? "▸ " : "") + label,
                                active,
                                () -> {
                                    if (sheet != null && sheet[0] != null) sheet[0].dismiss();
                                    if (candidate == line
                                            && index == at
                                            && a.inlinePlayer != null
                                            && !a.inlinePlayer.isClosed()) {
                                        a.inlinePlayer.watchReplayOrToggle();
                                        return;
                                    }
                                    choose(candidate, index, 0, candidate != line);
                                });
                if (perRow < columns) WatchEpisodeRow.wrapLabel(choice, px(7), px(43));
                if (sheet != null && !active) choice.setBackground(a.bg(colors.bgCanvas, 12));
                choice.setTag("watch-episode-" + index);
                choice.setContentDescription(
                        (active ? "正在播放 " : "")
                                + (name.isEmpty() ? "第" + (index + 1) + "集" : name));
                row.addView(choice, lp);
            }
            LinearLayout.LayoutParams rp = box(-1, -2);
            rp.bottomMargin = px(8);
            target.addView(row, rp);
        }
    }

    private void allEpisodes() {
        if (line != null) showGrid(line);
    }

    private void showGrid(Cms.Line candidate) {
        if (!alive() || candidate.episodes.isEmpty()) return;
        Dialog[] sheet = {null};
        LinearLayout content = a.vertical();
        content.setPadding(px(14), px(5), px(14), px(8));
        int count = candidate.episodes.size();
        int size = columns * 10;
        HorizontalScrollView range = new HorizontalScrollView(a);
        range.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = row(), cells = a.vertical();
        range.addView(tabs);
        LinearLayout summary = row();
        summary.addView(text("共 " + count + " 集", 13, colors.textSecondary, false), weight());
        TextView order =
                link(
                        descending ? "⇅  倒序" : "⇅  正序",
                        () -> {
                            if (sheet[0] != null) sheet[0].dismiss();
                            descending = !descending;
                            redrawEpisodes();
                            page.post(
                                    () -> {
                                        if (alive()) showGrid(candidate);
                                    });
                        });
        summary.addView(order, box(px(74), px(44)));
        content.addView(summary, box(-1, -2));
        content.addView(range, box(-1, -2));
        content.addView(cells, box(-1, -2));
        int selected = candidate == line && at >= 0 ? (descending ? count - 1 - at : at) / size : 0;
        for (int first = 0; first < count; first += size) {
            final int begin = first, end = Math.min(count, first + size);
            int number = first / size;
            String label =
                    descending
                            ? (count - first) + "–" + (count - end + 1)
                            : (first + 1) + "–" + end;
            TextView tab =
                    chip(
                            label,
                            number == selected,
                            () -> {
                                for (int i = 0; i < tabs.getChildCount(); i++) {
                                    TextView item = (TextView) tabs.getChildAt(i);
                                    item.setTextColor(i == number ? tint : colors.textPrimary);
                                    item.setBackground(
                                            a.bg(
                                                    i == number ? colors.accentSoft : colors.bgCard,
                                                    12));
                                }
                                cells.removeAllViews();
                                grid(cells, candidate, begin, end, sheet);
                            });
            LinearLayout.LayoutParams lp = box(px(91), px(42));
            lp.rightMargin = px(8);
            lp.bottomMargin = px(12);
            tabs.addView(tab, lp);
            if (number == selected) {
                grid(cells, candidate, begin, end, sheet);
                tab.post(() -> range.scrollTo(Math.max(0, tab.getLeft() - px(10)), 0));
            }
        }
        range.setVisibility(count > size ? View.VISIBLE : View.GONE);
        sheet[0] = MobileBottomSheet.show(a, "选集", content);
    }

    private boolean playerReady() {
        if (a.inlinePlayer != null && !a.inlinePlayer.isClosed()) return true;
        a.toast("视频加载后可用");
        return false;
    }

    private void download() {
        if (line == null || line.episodes.isEmpty()) {
            a.toast("请先选择线路");
            return;
        }
        Cms.Episode current = episode == null ? line.episodes.get(0) : episode;
        MobileDownloads.pick(a, site, video, line, current, Math.max(0, at), current.name, false);
    }

    private void toggleDanmu() {
        if (playerReady()) a.inlinePlayer.watchDanmu();
    }

    void danmuState(boolean enabled) {
        danmu.setTint(enabled ? tint : colors.textPrimary);
    }

    private void speeds() {
        if (!playerReady()) return;
        float[] speeds = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f};
        String[] options = new String[speeds.length];
        int selected = -1;
        for (int i = 0; i < options.length; i++) {
            options[i] = Float.toString(speeds[i]) + "×";
            if (Math.abs(speeds[i] - a.prefs.getFloat(Prefs.PLAY_SPEED, 1f)) < .01f) selected = i;
        }
        MobileBottomSheet.showPicker(
                a,
                "播放倍速",
                "",
                options,
                selected,
                i -> {
                    if (alive() && playerReady()) a.inlinePlayer.watchSpeed(speeds[i]);
                });
    }

    private void options(View scrape) {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        names.add("切换线路");
        actions.add(route);
        if (advanced != null) {
            names.add("剧集详情与分季");
            actions.add(advanced);
        }
        if (!a.privateMode && video.title != null && !validLines.isEmpty()) {
            names.add("管理追剧排期");
            actions.add(this::followSeries);
        }
        if (scrape.getVisibility() == View.VISIBLE && scrape.hasOnClickListeners()) {
            names.add("作品刮削与分集校正");
            actions.add(scrape::performClick);
        }
        if (a.inlinePlayer != null) {
            Runnable mini = a.inlinePlayer.compactWindowAction();
            if (mini != null) {
                names.add("悬浮小窗");
                actions.add(mini);
            }
            if (!a.privateMode && !a.isCast()) {
                names.add("推送与投屏");
                actions.add(a.inlinePlayer::castActiveEpisode);
            }
            names.add("静音 / 恢复声音");
            actions.add(a.inlinePlayer::watchMute);
            names.add("短剧模式");
            actions.add(a.inlinePlayer::watchShortDrama);
            names.add("外部播放");
            actions.add(a.inlinePlayer::watchExternal);
        }
        MobileBottomSheet.showPicker(
                a,
                "更多",
                site.name,
                names.toArray(new String[0]),
                -1,
                i -> {
                    if (alive()) actions.get(i).run();
                });
    }
}
