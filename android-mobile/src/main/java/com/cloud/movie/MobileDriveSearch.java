package com.cloud.movie;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Worker-side search visibility. Checking configuration never grants a plugin access. */
final class MobileDriveSearch {
    interface Configured {
        boolean has(String key);
    }

    private static final String[] DRIVES = {
        "quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak", "guangya"
    };
    private static final int ANY = (1 << DRIVES.length) - 1;
    private static final Pattern PROVIDER =
            Pattern.compile(
                    "夸克|夸父|quark|kuake|qkpan|qk4k|优汐|优视|優視|神马网盘|uctv|ucpan|ucdrive|uc4k|ucsearch|"
                            + "百度|百盘|摆渡|baidu|bdpan|bdwp|阿里|阿狸|阿雲|阿盤|阿盘|alipan|aliyun|"
                            + "天翼|tianyi|移动云|移动网盘|移动原画|和彩云|迅雷|xunlei|thunder|pikpak|光鸭|guangya|"
                            + "pan(?:115|189|139|123)|(?<![a-z0-9])(?:115|189|139|123)(?=pan|网盘|云|盘|原画|超清)|"
                            + "(?<![a-z0-9])(?:qk|uc|ali)(?![a-z0-9])");
    private static final Pattern BADGE =
            Pattern.compile("[【\\[（(「┃|]([^】\\]）)」┃|]{1,36})(?:[】\\]）)」]|$)");
    private static final Pattern DIRECT = Pattern.compile("直链|直连播放|秒播|免登|免授权|非网盘");
    private static final Pattern CLOUD = Pattern.compile("网盘|云盘|盘搜|搜盘|四盘|多盘|盘源");
    private final Configured configured;
    private int checked;
    private int present;

    MobileDriveSearch(Configured configured) {
        this.configured = configured;
    }

    private static int bit(String key) {
        if (key == null || key.isEmpty()) return 0;
        for (int i = 0; i < DRIVES.length; i++) if (DRIVES[i].equals(key)) return 1 << i;
        return 0;
    }

    private boolean available(int mask) {
        if ((present & mask) != 0) return true;
        for (int unseen = mask & ~checked; unseen != 0; unseen &= unseen - 1) {
            int index = Integer.numberOfTrailingZeros(unseen);
            int flag = 1 << index;
            checked |= flag;
            if (configured.has(DRIVES[index])) {
                present |= flag;
                return true;
            }
        }
        return false;
    }

    private static int providers(String text) {
        if (text == null || text.isEmpty()) return 0;
        int mask = 0;
        Matcher m = PROVIDER.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String k = m.group();
            if (k.startsWith("pan")) k = k.substring(3);
            if (k.startsWith("uc") || "神马网盘".equals(k)) k = "uc";
            else if ("阿盘".equals(k)) k = "ali";
            else if (k.startsWith("qk")) k = "quark";
            else if ("天翼".equals(k) || "tianyi".equals(k)) k = "189";
            else if (k.startsWith("移动") || "和彩云".equals(k)) k = "139";
            else if ("迅雷".equals(k) || "xunlei".equals(k)) k = "thunder";
            else if ("光鸭".equals(k)) k = "guangya";
            int drive = bit(k);
            mask |= drive != 0 ? drive : bit(NetdiskStore.detectDriveKeyFromLineName(k));
        }
        return mask;
    }

    // A bare numeric service key is meaningful as a source or line, never as an episode count.
    private static int sourceLabel(String label) {
        if (label == null) return 0;
        int exact = bit(label.trim().toLowerCase(Locale.ROOT));
        return exact != 0 ? exact : providers(label);
    }

    private static int share(String id) {
        if (id == null || id.isEmpty()) return 0;
        if (id.indexOf("://") < 0) return 0;
        String drive = NetdiskStore.detectDriveKeyFromEpisodeUrl(id);
        if (drive.isEmpty()) drive = NetdiskStore.detectExtendedDriveKeyFromUrl(id);
        if (!drive.isEmpty()) return bit(drive);
        if (id.startsWith("mmshare://") || id.startsWith("push://")) {
            int start = id.indexOf("://") + 3;
            int end = id.indexOf('/', start);
            return sourceLabel(id.substring(start, end < 0 ? id.length() : end));
        }
        return 0;
    }

    private static int siteProviders(Cms.Site site) {
        if (site == null) return 0;
        String name = site.name == null ? "" : site.name;
        String api = site.api == null ? "" : site.api.toLowerCase(Locale.ROOT);
        if (DIRECT.matcher(name).find() || name.contains("直连")) return 0;
        int mask = sourceLabel(name) | providers(site.originalKey);
        if (site.key != null && !site.key.startsWith("ct@")) mask |= providers(site.key);
        if (mask != 0) return mask;
        if (api.startsWith("csp_")) {
            String adapter = api.substring(4).replaceFirst("guard$", "");
            mask = providers(adapter) | bit(adapter);
            if (mask != 0) return mask;
        }
        // Aggregator names alone (e.g. 二小) are not reliable evidence of a cloud drive.
        return site.isNetdiskSite()
                        || api.contains("mogg")
                        || api.contains("muou")
                        || name.contains("玩偶")
                        || name.contains("木偶")
                ? ANY
                : 0;
    }

    private boolean visible(int siteMask, Cms.Video video) {
        if (video == null) return false;
        if (NetdiskStore.isExplicitDirectStreamUrl(video.id)) return true;
        int lines = 0;
        for (Cms.Line line : video.lines) {
            if (line == null) continue;
            if (NetdiskStore.hasExplicitDirectMediaUrl(line)) return true;
            int urls = 0;
            for (Cms.Episode episode : line.episodes) {
                if (episode == null || episode.url == null || !episode.url.contains("://"))
                    continue;
                urls |= share(episode.url);
                if (urls == ANY) break;
            }
            if (urls != 0) {
                lines |= urls;
            } else {
                if (DIRECT.matcher(line.rawName()).find()
                        || (line.name != null && DIRECT.matcher(line.name).find())) return true;
                int labels = sourceLabel(line.rawName()) | sourceLabel(line.name);
                if (labels == 0) labels = bit(NetdiskStore.detectExtendedLineDriveKey(line));
                if (labels == 0 && NetdiskStore.isExtendedNetdiskLine(line)) labels = ANY;
                lines |= labels;
            }
        }
        if (lines != 0) return available(lines);
        int linked = share(video.id);
        if (linked != 0) return available(linked);
        if ((video.remarks != null && DIRECT.matcher(video.remarks).find())
                || DIRECT.matcher(video.searchPlayFrom).find()) return true;
        int playFrom = sourceLabel(video.searchPlayFrom);
        if (playFrom != 0) return available(playFrom);
        int remarks = providers(video.remarks) | providers(video.tag);
        if (remarks != 0) return available(remarks);
        if (video.title != null) {
            Matcher badge = BADGE.matcher(video.title);
            int marked = 0;
            while (badge.find()) marked |= sourceLabel(badge.group(1));
            if (marked != 0) return available(marked);
        }
        if (siteMask != 0) return available(siteMask);
        if (video.remarks != null && CLOUD.matcher(video.remarks).find()) return available(ANY);
        return true;
    }

    List<Cms.Video> filter(Cms.Site site, List<Cms.Video> videos) {
        if (videos == null || videos.isEmpty()) return videos;
        if (site != null
                && site.api != null
                && (site.api.startsWith("alist://")
                        || site.api.startsWith("emby://")
                        || site.api.startsWith("jellyfin://")
                        || site.api.startsWith("plex://"))) return videos;
        int siteMask = siteProviders(site);
        List<Cms.Video> kept = null;
        for (int i = 0; i < videos.size(); i++) {
            Cms.Video video = videos.get(i);
            if (!visible(siteMask, video)) {
                if (kept == null) kept = new ArrayList<>(videos.subList(0, i));
            } else if (kept != null) kept.add(video);
        }
        return kept == null ? videos : kept;
    }

    static List<Cms.Video> results(MainActivity a, Cms.Site site, List<Cms.Video> videos) {
        return new MobileDriveSearch(key -> MobileDetailRoutePicker.isDriveReadySafe(a, key))
                .filter(site, videos);
    }

    static boolean accepts(MainActivity a, Cms.Site site, Cms.Video video) {
        return !results(a, site, java.util.Collections.singletonList(video)).isEmpty();
    }

    static Cms.Listing listing(MainActivity a, Cms.Site site, String raw) throws Exception {
        Cms.Listing page = Cms.listing(raw);
        List<Cms.Video> kept = results(a, site, page.videos);
        if (kept != page.videos) {
            page.videos.clear();
            page.videos.addAll(kept);
        }
        return page;
    }
}
