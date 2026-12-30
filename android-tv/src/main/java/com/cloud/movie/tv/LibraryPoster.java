package com.cloud.movie.tv;

import android.content.SharedPreferences;
import android.widget.ImageView;
import java.util.HashMap;
import java.util.Map;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/** Fills artwork for visible website-library cards using their own source. */
final class LibraryPoster {
    private LibraryPoster() {}

    private static final Map<String, Long> active = new HashMap<>();
    private static final Map<String, Long> failed = new HashMap<>();

    // Recheck recycled TV cards at both callbacks, including on API 23.
    interface PosterSlot {
        boolean isEmpty();
    }

    // A source can return a non-empty but expired artwork URL. Only visible cards
    // without a decoded image use the existing title artwork resolver.
    static void fallback(
            MainActivity a,
            String site,
            String id,
            android.view.View target,
            PosterSlot slot,
            MainActivity.Done<android.graphics.Bitmap> show) {
        if (!managed(a, site, id)) return;
        final long generation;
        try {
            generation = accountGeneration(a);
        } catch (Exception changed) {
            return;
        }
        target.postDelayed(
                () -> {
                    try {
                        if (!visible(target)
                                || !slot.isEmpty()
                                || !managed(a, site, id)
                                || generation != accountGeneration(a)) return;
                        SharedPreferences prefs = a.getSharedPreferences(Prefs.FILE, 0);
                        for (String field : new String[] {Prefs.WATCH_HISTORY, Prefs.FAVORITES}) {
                            JSONArray rows = new JSONArray(prefs.getString(field, "[]"));
                            for (int i = 0; i < rows.length(); i++) {
                                JSONObject row = rows.optJSONObject(i);
                                if (row == null
                                        || !site.equals(row.optString("site"))
                                        || !id.equals(row.optString("id"))) continue;
                                String title = row.optString("title").trim();
                                if (title.isEmpty()) return;
                                ImmersivePoster.resolveHdPortraitPoster(
                                        a,
                                        title,
                                        row.optString("mediaYear"),
                                        "",
                                        "",
                                        "",
                                        bitmap -> {
                                            if (bitmap != null
                                                    && !bitmap.isRecycled()
                                                    && visible(target)
                                                    && slot.isEmpty()
                                                    && managed(a, site, id)
                                                    && generation == accountGeneration(a))
                                                show.accept(bitmap);
                                        });
                                return;
                            }
                        }
                    } catch (Exception ignored) {
                        /* no longer in this account */
                    }
                },
                2500);
    }

    private static boolean visible(android.view.View target) {
        return target.isAttachedToWindow()
                && target.isShown()
                && target.getGlobalVisibleRect(new android.graphics.Rect());
    }

    private static String scope(MainActivity a) throws Exception {
        if (a == null || a.privateMode || a.isFinishing()) throw new IllegalStateException();
        final CloudTvTvStation account = CloudTvTvStation.of(a);
        String owner = account.accountScope();
        if (!owner.matches("[a-f0-9]{64}")) throw new IllegalStateException();
        return owner;
    }

    static boolean managed(MainActivity a, String site, String id) {
        try {
            String owner = scope(a);
            return site != null
                    && site.startsWith("ct@" + owner + "@ct_")
                    && LibraryWire.safe(LibraryWire.line(site, owner), 128)
                    && id != null
                    && LibraryWire.safe(id, 256);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static long accountGeneration(MainActivity a) throws Exception {
        return CloudTvTvStation.of(a).generation();
    }

    private static void expire(Map<String, Long> map, long now, long age) {
        Iterator<Map.Entry<String, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) if (now - it.next().getValue() > age) it.remove();
    }

    private static String cacheKey(String owner, String sourceLabel) {
        return owner + ".poster." + sourceLabel;
    }

    static String cached(SharedPreferences prefs, String owner, String site, String id) {
        return cached(prefs, owner, LibraryWire.label(site + "\n" + id));
    }

    static String cached(SharedPreferences prefs, String owner, String sourceLabel) {
        String url = prefs.getString("library." + cacheKey(owner, sourceLabel), "");
        if (url == null || url.isEmpty()) return "";
        return Cms.isHttp(url) ? url : "";
    }

    interface PosterReady {
        void accept(String url);

        default boolean valid() {
            return true;
        }
    }

    static void load(MainActivity a, String site, String id, ImageView image) {
        load(
                a,
                site,
                id,
                image,
                url -> {
                    if (image.isAttachedToWindow()) a.poster(url, image);
                });
    }

    static void load(
            MainActivity a, String site, String id, android.view.View target, PosterReady ready) {
        if (!ready.valid() || !managed(a, site, id)) return;
        try {
            String owner = scope(a);
            long generation = accountGeneration(a);
            SharedPreferences prefs = a.getSharedPreferences(Prefs.FILE, 0);
            String sourceLabel = LibraryWire.label(site + "\n" + id);
            String cached = cached(prefs, owner, sourceLabel);
            if (!cached.isEmpty()) {
                ready.accept(cached);
                return;
            }
            if (a.config == null || a.config.sites == null) return;
            Cms.Site source = null;
            for (Cms.Site candidate : a.config.sites) {
                if (site.equals(candidate.key)) {
                    source = candidate;
                    break;
                }
            }
            if (source == null) return;
            String key = cacheKey(owner, sourceLabel);
            long now = android.os.SystemClock.elapsedRealtime();
            synchronized (active) {
                expire(active, now, 60000);
                expire(failed, now, 300000);
                if (failed.containsKey(key)) return;
                if (active.containsKey(key) || active.size() >= 3) {
                    target.postDelayed(
                            () -> {
                                if (target.isAttachedToWindow()
                                        && target.isShown()
                                        && target.getGlobalVisibleRect(new android.graphics.Rect())
                                        && ready.valid()
                                        && managed(a, site, id)) load(a, site, id, target, ready);
                            },
                            1500);
                    return;
                }
                active.put(key, now);
            }
            final Cms.Site requested = source;
            a.loadDetail(
                    requested,
                    id,
                    video -> {
                        synchronized (active) {
                            active.remove(key);
                        }
                        if (!managed(a, site, id)
                                || !owner.equals(scope(a))
                                || generation != accountGeneration(a)) return;
                        if (video == null || !id.equals(video.id) || !Cms.isHttp(video.poster)) {
                            synchronized (active) {
                                failed.put(key, android.os.SystemClock.elapsedRealtime());
                            }
                            return;
                        }
                        String url = video.poster;
                        synchronized (prefs) {
                            SharedPreferences.Editor edit =
                                    prefs.edit().putString("library." + key, url);
                            for (String field :
                                    new String[] {Prefs.FAVORITES, Prefs.WATCH_HISTORY}) {
                                JSONArray rows = new JSONArray(prefs.getString(field, "[]"));
                                boolean changed = false;
                                for (int i = 0; i < rows.length(); i++) {
                                    JSONObject row = rows.optJSONObject(i);
                                    if (row != null
                                            && site.equals(row.optString("site"))
                                            && id.equals(row.optString("id"))
                                            && row.optString("poster").isEmpty()) {
                                        row.put("poster", url);
                                        changed = true;
                                    }
                                }
                                if (changed) edit.putString(field, rows.toString());
                            }
                            edit.apply();
                        }
                        if (target.isAttachedToWindow() && ready.valid()) ready.accept(url);
                    },
                    error -> {
                        synchronized (active) {
                            active.remove(key);
                            failed.put(key, android.os.SystemClock.elapsedRealtime());
                        }
                    });
        } catch (Exception ignored) {
            // A changed session or malformed local record leaves the placeholder intact.
        }
    }
}
