package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** UI-thread bindings survive returning from playback but never an identity change. */
final class TvRatingBinding implements View.OnAttachStateChangeListener {
    interface Display {
        void show(TvRatingBinding binding, TvRatingLookup.Result result);
    }

    private static final Set<TvRatingBinding> active =
            Collections.newSetFromMap(new WeakHashMap<TvRatingBinding, Boolean>());
    private static WeakReference<TvWebsiteMetadata> cachedProfile = new WeakReference<>(null);
    private static TvRatingLookup.Cache cache = new TvRatingLookup.Cache();

    private final MainActivity host;
    private final View view;
    private final Display display;
    private final long account;
    private volatile int ticket;
    private Cms.Video video;
    private TvRatingLookup.Result latest = TvRatingLookup.Result.EMPTY;
    private ImmersivePoster.Ratings local;
    private boolean legacyRow;

    TvRatingBinding(MainActivity host, View view, Display display) {
        this.host = host;
        this.view = view;
        this.display = display;
        account = CloudTvTvStation.of(host).generation();
        view.addOnAttachStateChangeListener(this);
        if (view.isAttachedToWindow()) active.add(this);
    }

    static void refresh(MainActivity host) {
        cachedProfile.clear();
        cache = new TvRatingLookup.Cache();
        for (TvRatingBinding b : new ArrayList<>(active)) if (b != null && b.host == host) b.load();
    }

    void bind(Cms.Video next) {
        video = next;
        local = null;
        load();
    }

    @Override
    public void onViewAttachedToWindow(View v) {
        active.add(this);
        load();
    }

    @Override
    public void onViewDetachedFromWindow(View v) {
        active.remove(this);
        ++ticket;
    }

    private boolean current(int request, TvWebsiteMetadata profile) {
        return request == ticket
                && account == CloudTvTvStation.of(host).generation()
                && !host.isFinishing()
                && profile == TvTmdbArtworkClient.website(host);
    }

    private void load() {
        int request = ++ticket;
        latest = TvRatingLookup.Result.EMPTY;
        display.show(this, latest);
        Cms.Video item = video;
        if (item == null || !view.isAttachedToWindow() || host.privateMode || host.isDestroyed())
            return;
        TvWebsiteMetadata profile = TvTmdbArtworkClient.website(host);
        if (!current(request, profile)) return;
        if (legacyRow) {
            ImmersivePoster.resolveMediaRatings(
                    host,
                    item,
                    r -> {
                        if (!current(request, profile)) return;
                        local = r;
                        display.show(this, latest);
                    });
        }
        if (profile.credential.isEmpty() && profile.mdbCredential.isEmpty()) return;
        if (cachedProfile.get() != profile) {
            cache = new TvRatingLookup.Cache();
            cachedProfile = new WeakReference<>(profile);
        }
        TvRatingLookup.Cache scoped = cache;
        TvRatingLookup.Target target = TvRatingLookup.Target.from(item);
        if (target == null) return;
        host.artwork.execute(
                () -> {
                    if (!current(request, profile)) return;
                    try {
                        TvRatingLookup lookup =
                                new TvRatingLookup(
                                        profile,
                                        (url, bearer) -> {
                                            // A flight can serve a second screen after the first
                                            // has detached.
                                            if (profile != TvTmdbArtworkClient.website(host)
                                                    || account
                                                            != CloudTvTvStation.of(host)
                                                                    .generation()) return null;
                                            return fetch(url, bearer);
                                        });
                        TvRatingLookup.Result result = scoped.get(target, lookup);
                        host.ui.post(
                                () -> {
                                    if (current(request, profile) && view.isAttachedToWindow()) {
                                        latest = result;
                                        display.show(this, result);
                                    }
                                });
                    } catch (Exception unavailable) {
                        // A rating failure never blocks opening details or starting playback.
                    }
                });
    }

    private static JSONObject fetch(String url, String bearer) throws Exception {
        Request.Builder request =
                new Request.Builder()
                        .url(url)
                        .header("Accept", "application/json")
                        .header("User-Agent", Cms.USER_AGENT);
        if (!bearer.isEmpty()) request.header("Authorization", "Bearer " + bearer);
        try (Response response =
                TvTmdbArtworkClient.getTmdbOkHttpClient()
                        .newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(4, TimeUnit.SECONDS)
                        .readTimeout(5, TimeUnit.SECONDS)
                        .callTimeout(7, TimeUnit.SECONDS)
                        .build()
                        .newCall(request.build())
                        .execute()) {
            if (!response.isSuccessful() || response.body() == null) return null;
            if (response.body().source().request(2 * 1024 * 1024 + 1)) return null;
            return new JSONObject(response.body().string());
        }
    }

    private static TextView badge(
            MainActivity a, LinearLayout row, int index, String tag, int color) {
        TextView label = a.text("", 12, color);
        label.setTag(tag);
        label.setSingleLine(true);
        label.setTypeface(null, Typeface.BOLD);
        label.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
        label.setBackground(MobileDetailScreen.glassBg(a, 0x38235363, 0x6652aab5, 999));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = a.dp(7);
        row.addView(label, index, lp);
        return label;
    }

    private static void show(TextView view, String value) {
        view.setText(value);
        view.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    static TvRatingBinding row(
            MainActivity a, LinearLayout row, TextView douban, TextView rt, Cms.Video video) {
        TextView tmdb = badge(a, row, 1, "detail-tmdb-rating", 0xff70e3ee);
        TextView mdb = badge(a, row, 2, "detail-mdblist-rating", 0xffffdc83);
        TvRatingBinding badges =
                new TvRatingBinding(
                        a,
                        row,
                        (binding, result) -> {
                            TvWebsiteMetadata profile = TvTmdbArtworkClient.website(a);
                            ImmersivePoster.Ratings r = binding.local;
                            MobileDetailScreen.updateRatingBadges(
                                    douban,
                                    rt,
                                    binding.video,
                                    r == null ? 0 : r.douban,
                                    r == null ? -1 : r.rtPercent);
                            if (!profile.showDouban) douban.setVisibility(View.GONE);
                            show(tmdb, result.tmdbLabel());
                            show(mdb, result.mdbLabel());
                            if (profile.managed) show(rt, result.rottenLabel());
                            DetailScreen.syncRatingRowVisibility(row);
                        });
        badges.legacyRow = true;
        badges.bind(video);
        return badges;
    }
}
