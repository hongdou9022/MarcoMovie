package com.cloud.movie.tv;

import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** The TV library only lists usable directories. AccountPanel remains the settings editor. */
final class TvPersonalDrives {
    private TvPersonalDrives() {}

    static final class Entry {
        final String key, label;
        final Cms.Site plugin;
        final String mountId;

        Entry(String key, String label, Cms.Site plugin, String mountId) {
            this.key = key;
            this.label = label;
            this.plugin = plugin;
            this.mountId = mountId;
        }
    }

    private static boolean active(MainActivity a) {
        return a != null
                && !a.privateMode
                && !a.switchingPrivacy
                && !a.isFinishing()
                && !a.isDestroyed();
    }

    private static boolean nativeDrive(String key) {
        return "quark".equals(key) || "uc".equals(key);
    }

    static boolean personalSite(Cms.Site site) {
        if (site == null) return false;
        String api = String.valueOf(site.api).toLowerCase(Locale.ROOT);
        String name = String.valueOf(site.name);
        return api.contains("mydrive")
                || name.contains("我的网盘")
                || name.contains("我的云盘")
                || name.contains("我的┃网盘")
                || name.contains("我的丨网盘");
    }

    private static Cms.Site grantedFolder(MainActivity a, TvWebsiteDrives profile, String key) {
        if (a.config == null || !a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) return null;
        for (Cms.Site site : a.config.sites) {
            if (!personalSite(site)
                    || !CloudTvManagedSites.managed(a, site)
                    || !CloudTvManagedSites.csp(site)) continue;
            if (profile.has(key)
                    ? profile.selected(key) == site
                    : NetdiskCookieSync.approvedCredentials(a, a.config, site).containsKey(key))
                return site;
        }
        return null;
    }

    static List<Entry> entries(MainActivity a) {
        if (!active(a)) return Collections.emptyList();
        TvWebsiteDrives profile = TvWebsiteDriveAccess.profile(a);
        Set<String> connected = new HashSet<>();
        for (AccountPanel.DriveSpec drive : AccountPanel.DRIVES) {
            if (profile.has(drive.key) || NetdiskCookieSync.hasVaultCredential(a, drive.key))
                connected.add(drive.key);
        }
        return collect(connected, key -> grantedFolder(a, profile, key), AlistAccounts.list(a));
    }

    interface Directory {
        Cms.Site forDrive(String key);
    }

    static List<Entry> collect(
            Set<String> connected, Directory directory, List<AlistEngine.MountConfig> mounts) {
        List<Entry> out = new ArrayList<>();
        for (AccountPanel.DriveSpec drive : AccountPanel.DRIVES) {
            String key = drive.key;
            // UC TV is an acceleration credential, not a separate file library.
            if ("uc_tv".equals(key) || !connected.contains(key)) continue;
            Cms.Site plugin = nativeDrive(key) ? null : directory.forDrive(key);
            if (nativeDrive(key) || plugin != null)
                out.add(new Entry(key, drive.providerName, plugin, null));
        }
        Set<String> seen = new HashSet<>();
        for (AlistEngine.MountConfig mount : mounts) {
            if (mount == null || mount.baseUrl.isEmpty()) continue;
            try {
                java.net.URI origin = java.net.URI.create(mount.baseUrl);
                if (origin.getHost() == null || origin.getUserInfo() != null || !seen.add(mount.id))
                    continue;
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            out.add(new Entry(mount.siteKey(), "AList · " + mount.name, null, mount.id));
        }
        return out;
    }

    static void show(MainActivity a) {
        List<Entry> drives = entries(a);
        if (drives.isEmpty()) {
            a.notice("暂无可浏览的网盘。可在设置中配置网盘与账号，或挂载 AList。");
            return;
        }
        long account = CloudTvTvStation.of(a).generation();
        if (drives.size() == 1) {
            open(a, drives.get(0), account);
            return;
        }
        String[] labels = new String[drives.size()];
        for (int i = 0; i < labels.length; ++i) labels[i] = drives.get(i).label;
        new AppDialog.Builder(a)
                .setTitle("我的网盘")
                .wrapChoices()
                .setItems(labels, (dialog, which) -> open(a, drives.get(which), account))
                .setNegativeButton("返回", null)
                .show();
    }

    private static void open(MainActivity a, Entry entry, long account) {
        if (!active(a) || account != CloudTvTvStation.of(a).generation()) return;
        if (entry.mountId != null) {
            AlistEngine.MountConfig mount = AlistAccounts.find(a, entry.mountId);
            if (mount != null) AlistAccounts.openMountInApp(a, mount);
            else a.toast("该 AList 挂载已移除");
            return;
        }
        Access access = new Access(a, entry, account);
        openFolder(a, access, "", entry.label, 1, true);
    }

    /** Recheck both the website profile and the local vault when the player uses a lease. */
    private static final class Access implements TvCloudShareResolver.AccessGuard {
        final WeakReference<MainActivity> owner;
        final Entry entry;
        final long account;
        final TvWebsiteDrives profile;
        final String credential;

        Access(MainActivity a, Entry entry, long account) {
            owner = new WeakReference<>(a);
            this.entry = entry;
            this.account = account;
            profile = TvWebsiteDriveAccess.profile(a);
            credential = entry.plugin != null ? null : cookie(a);
        }

        private String cookie(MainActivity a) {
            return profile.has(entry.key)
                    ? profile.direct(entry.key)
                    : NetdiskCookieSync.vaultCredential(a, entry.key);
        }

        @Override
        public boolean isCurrent() {
            MainActivity a = owner.get();
            if (!active(a)
                    || account != CloudTvTvStation.of(a).generation()
                    || profile != TvWebsiteDriveAccess.profile(a)) return false;
            return entry.plugin == null
                    ? credential != null && credential.equals(cookie(a))
                    : entry.plugin == grantedFolder(a, profile, entry.key);
        }
    }

    static final class Item {
        final String id, title;
        final boolean folder;
        final long size;
        final Cms.Video pluginVideo;

        Item(String id, String title, boolean folder, long size, Cms.Video pluginVideo) {
            this.id = id;
            this.title = title;
            this.folder = folder;
            this.size = size;
            this.pluginVideo = pluginVideo;
        }
    }

    static final class Page {
        final List<Item> items = new ArrayList<>();
        boolean more;
    }

    static Page parsePage(JSONObject response, int number) throws IOException {
        JSONObject data = response.optJSONObject("data");
        JSONArray rows = data == null ? null : data.optJSONArray("list");
        if (rows == null) throw new IOException("网盘目录无效");
        Page page = new Page();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.isNull("fid") || row.isNull("file_name")) continue;
            String id = row.optString("fid").trim(), title = row.optString("file_name").trim();
            if (id.isEmpty() || title.isEmpty() || !seen.add(id)) continue;
            boolean directory = row.optBoolean("dir") || row.optInt("file_type", 1) == 0;
            if (!directory
                    && !AlistEngine.isVideoFile(title)
                    && !"video".equalsIgnoreCase(row.optString("category"))) continue;
            page.items.add(new Item(id, title, directory, row.optLong("size", 0), null));
        }
        JSONObject meta = response.optJSONObject("metadata");
        long total = meta == null ? -1 : meta.optLong("_total", -1);
        int size = TvCloudShareResolver.PERSONAL_PAGE_SIZE;
        page.more =
                total < 0
                        ? rows.length() >= size
                        : rows.length() > 0 && (long) number * size < total;
        return page;
    }

    // A Pan grant authorizes exactly one plugin. Never discover or authorize a replacement.
    static String rootFolder(String home, String key) throws Exception {
        for (Cms.Category category : Cms.categories(home)) {
            if (key.equals(PluginDialogStyler.detectDriveKeyFromLabel(category.name))
                    && category.id != null
                    && !category.id.isEmpty()) return category.id;
        }
        for (Cms.Video v : Cms.listing(home).videos) {
            if ("folder".equalsIgnoreCase(v.tag)
                    && v.id != null
                    && !v.id.isEmpty()
                    && key.equals(PluginDialogStyler.detectDriveKeyFromLabel(v.title))) return v.id;
        }
        return "";
    }

    private static Page pluginPage(MainActivity a, Access access, String id, int page)
            throws Exception {
        Cms.Site site = access.entry.plugin;
        SourceEngine engine = a.engine(site);
        if (id.isEmpty()) {
            id = rootFolder(engine.home(), access.entry.key);
            if (id.isEmpty() && access.isCurrent())
                id = rootFolder(engine.homeVideos(), access.entry.key);
        }
        if (id.isEmpty() || !access.isCurrent()) throw new IOException("该线路未提供个人目录");
        Cms.Listing listing = Cms.listing(engine.category(id, page));
        Page result = new Page();
        result.more = listing.pageCount > page;
        for (Cms.Video v : listing.videos) {
            if (v.id == null
                    || v.id.isEmpty()
                    || v.title == null
                    || v.title.isEmpty()
                    || "action".equalsIgnoreCase(v.tag)
                    || v.id.startsWith("msearch:")
                    || (v.action != null && !v.action.trim().isEmpty())
                    || SourceController.isConfigOrNetdiskActionCard(site, v)) continue;
            boolean folder = "folder".equalsIgnoreCase(v.tag);
            if (!folder
                    && !Cms.hasReadyLines(v)
                    && !SourceController.looksLikePersonalNetdiskMediaFile(
                            v.title, v.remarks, v.id)) continue;
            result.items.add(new Item(v.id, v.title, folder, 0, v));
        }
        return result;
    }

    private static void openFolder(
            MainActivity a, Access access, String id, String title, int number, boolean history) {
        a.open(
                new MainActivity.Screen(
                        () -> {
                            a.renderPage(title, number > 1 ? "我的网盘 · 第 " + number + " 页" : "我的网盘");
                            a.load(
                                    "正在读取目录…",
                                    () -> {
                                        if (!access.isCurrent()) throw new IOException("网盘配置已变更");
                                        try {
                                            if (access.entry.plugin != null)
                                                return pluginPage(a, access, id, number);
                                            JSONObject response =
                                                    TvCloudShareResolver.listPersonalFolder(
                                                            access.entry.key,
                                                            access.credential,
                                                            id.isEmpty() ? "0" : id,
                                                            number,
                                                            access);
                                            return parsePage(response, number);
                                        } catch (Exception ignored) {
                                            throw new IOException("读取网盘目录失败，请在设置中检查授权和文件浏览支持");
                                        }
                                    },
                                    page -> {
                                        if (!access.isCurrent()) {
                                            a.paragraph("网盘配置已变更，请返回重新打开");
                                            return;
                                        }
                                        int index = 0;
                                        for (Item item : page.items) {
                                            row(
                                                    a,
                                                    (item.folder ? "目录　" : "视频　") + item.title,
                                                    index++,
                                                    () -> {
                                                        if (!access.isCurrent()) {
                                                            a.toast("网盘配置已变更");
                                                            return;
                                                        }
                                                        if (item.folder)
                                                            openFolder(
                                                                    a,
                                                                    access,
                                                                    item.id,
                                                                    item.title,
                                                                    1,
                                                                    true);
                                                        else if (item.pluginVideo != null)
                                                            a.openListing(
                                                                    access.entry.plugin,
                                                                    item.pluginVideo);
                                                        else play(a, access, item);
                                                    });
                                        }
                                        if (index == 0) a.paragraph("此页没有可播放的视频或子目录");
                                        if (number > 1)
                                            row(
                                                    a,
                                                    "上一页",
                                                    index++,
                                                    () ->
                                                            openFolder(
                                                                    a,
                                                                    access,
                                                                    id,
                                                                    title,
                                                                    number - 1,
                                                                    false));
                                        if (page.more)
                                            row(
                                                    a,
                                                    "下一页",
                                                    index++,
                                                    () ->
                                                            openFolder(
                                                                    a,
                                                                    access,
                                                                    id,
                                                                    title,
                                                                    number + 1,
                                                                    false));
                                        if (index == 0) row(a, "刷新", index, a::refresh);
                                    });
                        }),
                history);
    }

    private static void row(MainActivity a, String text, int index, Runnable onTap) {
        Button b = a.button(text, "personal-drive-row-" + index, onTap);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setMaxLines(2);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(a.dp(12), a.dp(4), a.dp(12), a.dp(4));
        a.body.addView(b, lp);
        if (index == 0 || (a.current != null && b.getTag().equals(a.current.focus))) {
            boolean restore = index > 0;
            b.post(
                    () -> {
                        if (b.isAttachedToWindow() && (restore || !a.body.hasFocus()))
                            b.requestFocus();
                    });
        }
    }

    private static void play(MainActivity a, Access access, Item item) {
        a.open(
                new MainActivity.Screen(
                        () -> {
                            a.renderPage(item.title, access.entry.label);
                            a.load(
                                    "正在获取播放地址…",
                                    () -> {
                                        if (!access.isCurrent()) throw new IOException("网盘配置已变更");
                                        try {
                                            SourceController.ensureProxy(a, a.config);
                                            return TvCloudShareResolver.playPersonalFile(
                                                    access.entry.key,
                                                    access.credential,
                                                    item.id,
                                                    item.size,
                                                    TvCloudShareResolver.leaseGuard(access));
                                        } catch (Exception ignored) {
                                            throw new IOException("该文件暂时无法播放，请在设置中检查网盘授权");
                                        }
                                    },
                                    url -> {
                                        if (!access.isCurrent()) {
                                            a.paragraph("网盘配置已变更");
                                            return;
                                        }
                                        Cms.Site site = new Cms.Site();
                                        site.key = "personal_" + access.entry.key;
                                        site.name = access.entry.label;
                                        site.api = "cloudlib://" + access.entry.key;
                                        site.type = 0;
                                        site.searchable = false;
                                        Cms.Video video = new Cms.Video();
                                        video.id = site.key + "_" + item.id;
                                        video.title = item.title;
                                        Cms.Line line = new Cms.Line();
                                        line.name = site.name;
                                        Cms.Episode ep = new Cms.Episode();
                                        ep.name = item.title;
                                        ep.url = url;
                                        line.episodes.add(ep);
                                        video.lines.add(line);
                                        a.open(
                                                new MainActivity.Screen(
                                                        () ->
                                                                TvDetailHost.watch(
                                                                        a, site, video, video)),
                                                false);
                                    });
                        }),
                true);
    }
}
