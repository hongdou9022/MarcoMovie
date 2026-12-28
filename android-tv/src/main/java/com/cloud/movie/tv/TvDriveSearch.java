package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Search eligibility only. No credentials are retained or granted to a source here. */
final class TvDriveSearch implements SearchVariants.VideoMatch, SearchVariants.VideoRanker {
    // UC TV accelerates an ordinary UC session. Bilibili and AList have independent access.
    private static final String[] KEYS = {
        "quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak"
    };
    private static final Pattern[] LABELS = {
        Pattern.compile("夸克|夸父|quark|kuake|qkpan|qk4k|(?<![a-z0-9])qk(?![a-z0-9])"),
        Pattern.compile(
                "优汐|优视|優視|神马网盘|(?<![a-z])uc(?:tv|pan|drive|search|4k|go|云盘|网盘|盘|(?![a-z]))"),
        Pattern.compile("百度|百盘|摆渡|嘟嘟|baidu|bdpan|bdwp"),
        Pattern.compile("阿里|阿狸|阿盘|阿雲|阿盤|alipan|aliyun|alydrive|(?<![a-z])ali(?![a-z])"),
        numbered("115", ""),
        numbered("189", "天翼|tianyi"),
        numbered("139", "移动云|移动网盘|移动原画|和彩云|ydyun"),
        numbered("123", ""),
        Pattern.compile("迅雷|xunlei|thunder"),
        Pattern.compile("光鸭|光雅|派克网盘|pikpak|guangya")
    };

    // Plain numbers count only as whole provider flags, never as counts, years or durations.
    private static Pattern numbered(String digits, String aliases) {
        String boundary = "[.$_|┃/、,，-]";
        return Pattern.compile(
                (aliases.isEmpty() ? "" : aliases + "|")
                        + "pan"
                        + digits
                        + "(?![0-9])|(?<![0-9])"
                        + digits
                        + "(?=pan|云|网盘|盘|原画|超清)|(?:^|"
                        + boundary
                        + ")\\s*"
                        + digits
                        + "\\s*(?=$|"
                        + boundary
                        + ")");
    }

    private static final Pattern AGGREGATE =
            Pattern.compile(
                    "网盘|云盘|盘搜|搜盘|四盘|多盘|盘源|玩偶|木偶|聚剧|wogg|mogg|muou|pansearch|pansou|panso|mypan|seedhub|s_zps");
    private static final Pattern DIRECT_LABEL = Pattern.compile("直链|直连播放|秒播|免登|免授权|非网盘");
    private static final Pattern TITLE_BADGE =
            Pattern.compile("[【\\[(（「┃|]([^】\\])）」┃|]{1,36})(?:[】\\])）」]|$)");

    // Only a worker opens the vault. Preferences notify on the main thread after a write;
    // the listener reads just the changed, already resident value. No Activity is captured.
    private static volatile int local;
    private static volatile boolean observing;
    private static volatile long revision;
    private static final SharedPreferences.OnSharedPreferenceChangeListener CHANGES =
            (prefs, key) -> {
                if (key != null && !key.startsWith(NetdiskCookieSync.KEY_CRED_PREFIX)) return;
                synchronized (TvDriveSearch.class) {
                    int updated = local;
                    for (int i = 0; i < KEYS.length; i++) {
                        String field = NetdiskCookieSync.KEY_CRED_PREFIX + KEYS[i];
                        if (key != null && !field.equals(key)) continue;
                        boolean present = false;
                        try {
                            present =
                                    NetdiskCookieSync.isValidCredentialForDrive(
                                            KEYS[i], prefs.getString(field, ""));
                        } catch (ClassCastException malformed) {
                            // A malformed vault value is not a configured login.
                        }
                        if (present) updated |= 1 << i;
                        else updated &= ~(1 << i);
                    }
                    if (updated != local) {
                        local = updated;
                        revision++;
                    }
                }
            };

    static long localRevision() {
        return revision;
    }

    private static void observeVault(MainActivity a) {
        if (observing) return;
        Context app = a.getApplicationContext();
        SharedPreferences prefs =
                app.getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
        synchronized (TvDriveSearch.class) {
            if (observing) return;
            prefs.registerOnSharedPreferenceChangeListener(CHANGES);
            local = mask(NetdiskCookieSync.readVaultMap(app).keySet(), null);
            observing = true;
        }
    }

    static int mask(Set<String> keys, TvWebsiteDrives website) {
        int result = 0;
        for (int i = 0; i < KEYS.length; i++) {
            if ((website != null && website.has(KEYS[i])) || keys.contains(KEYS[i]))
                result |= 1 << i;
        }
        return result;
    }

    static int current(MainActivity a) {
        return local | mask(java.util.Collections.emptySet(), TvWebsiteDriveAccess.profile(a));
    }

    static TvDriveSearch matching(MainActivity a, Cms.Site site, String query) {
        observeVault(a);
        return new TvDriveSearch(site, current(a), TvSearchMatcher.queryRelevantMatcher(query));
    }

    static void filter(MainActivity a, Cms.Site site, List<Cms.Video> videos) {
        if (videos == null || videos.isEmpty()) return;
        observeVault(a);
        TvDriveSearch policy = new TvDriveSearch(site, current(a), null);
        for (Iterator<Cms.Video> it = videos.iterator(); it.hasNext(); )
            if (!policy.test(it.next())) it.remove();
    }

    private final boolean independent;
    private final int configured, siteDrives;
    private final boolean aggregate;
    private final SearchVariants.VideoMatch match;

    TvDriveSearch(Cms.Site site, int configured, SearchVariants.VideoMatch match) {
        this.configured = configured;
        this.match = match;
        String name = site == null ? "" : clean(site.name);
        String api = site == null ? "" : clean(site.api);
        independent =
                api.startsWith("alist://")
                        || api.startsWith("emby://")
                        || api.startsWith("jellyfin://")
                        || api.startsWith("plex://");
        // A numeric station id (including ct@123) is not evidence of a drive.
        String key = site == null ? "" : clean(site.originalKey);
        if (key.isEmpty() && site != null && !clean(site.key).startsWith("ct@"))
            key = clean(site.key);
        if (key.matches("[0-9]+")) key = "";
        String adapter = (api.contains("://") ? "" : api) + " " + key;
        boolean direct = DIRECT_LABEL.matcher(name).find() || name.contains("直连");
        int named = providers(name);
        siteDrives = direct ? 0 : named != 0 ? named : providers(adapter);
        aggregate = !direct && AGGREGATE.matcher(name + " " + adapter).find();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static int providers(String text) {
        if (text == null || text.isEmpty()) return 0;
        String lower = clean(text);
        int bits = 0;
        for (int i = 0; i < LABELS.length; i++) if (LABELS[i].matcher(lower).find()) bits |= 1 << i;
        return bits;
    }

    private static int share(String url) {
        if (url.startsWith("mmshare://") || url.startsWith("push://")) {
            int start = url.indexOf("://") + 3;
            int end = url.indexOf('/', start);
            return providers(url.substring(start, end < 0 ? url.length() : end));
        }
        if (!Cms.isNetdiskSharePage(url)) return 0;
        // Cms already checked the authority and path. Ignore query/header provider names.
        String host = clean(url);
        int start = host.indexOf("://") + 3;
        int end = host.indexOf('/', start);
        if (end <= start) return 0;
        host = host.substring(start, end);
        host = host.substring(host.lastIndexOf('@') + 1);
        if (host.startsWith("115") || host.startsWith("anxia.")) return providers("115");
        if (host.startsWith("123") || host.startsWith("www.123")) return providers("123");
        return providers(host);
    }

    private boolean allowed(int mask) {
        return (mask & configured) != 0;
    }

    /** A visible direct route or any configured provider is sufficient for a mixed result. */
    @Override
    public boolean test(Cms.Video video) {
        if (video == null || (match != null && !match.test(video))) return false;
        if (independent) return true;
        boolean urlId = video.id != null && video.id.contains("://");
        int sharedId = urlId ? share(video.id) : 0;
        if (urlId && sharedId == 0 && Cms.isDirectStreamUrl(video.id)) return true;
        int explicit = 0;
        boolean generic = false;
        for (Cms.Line line : video.lines) {
            if (line == null) continue;
            int named = providers(line.name);
            boolean shared = false;
            for (Cms.Episode episode : line.episodes) {
                if (episode == null || episode.url == null || episode.url.isEmpty()) continue;
                String url = episode.url;
                // Opaque episode identifiers are common on large shows. Do not attempt
                // URL construction for every identifier when only the flag is meaningful.
                if (!url.contains("://") && !url.startsWith("magnet:?")) continue;
                int provider = share(url);
                if (provider != 0) {
                    explicit |= provider;
                    shared = true;
                } else if (Cms.isDirectStreamUrl(url)) return true;
            }
            if (!shared) {
                if (line.name != null && DIRECT_LABEL.matcher(line.name).find()) return true;
                explicit |= named;
                generic |= line.name != null && AGGREGATE.matcher(line.name).find();
            }
        }
        if (explicit != 0) return allowed(explicit);
        if (sharedId != 0) return allowed(sharedId);
        String hints = clean(video.remarks) + " " + clean(video.tag);
        if (DIRECT_LABEL.matcher(hints).find() || DIRECT_LABEL.matcher(video.searchPlayFrom).find())
            return true;
        int specific = providers(video.searchPlayFrom);
        if (specific == 0) specific = providers(hints);
        if (specific == 0 && video.title != null) {
            java.util.regex.Matcher badge = TITLE_BADGE.matcher(video.title);
            while (badge.find()) specific |= providers(badge.group(1));
        }
        if (specific != 0) return allowed(specific);
        if (siteDrives != 0) return allowed(siteDrives);
        return configured != 0
                || !(generic
                        || aggregate
                        || AGGREGATE.matcher(hints).find()
                        || AGGREGATE.matcher(video.searchPlayFrom).find());
    }

    @Override
    public void rank(List<Cms.Video> videos, String siteName) {
        if (match instanceof SearchVariants.VideoRanker)
            ((SearchVariants.VideoRanker) match).rank(videos, siteName);
    }
}
