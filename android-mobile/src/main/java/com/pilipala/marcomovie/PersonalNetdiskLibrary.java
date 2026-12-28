package com.pilipala.marcomovie;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native 4-provider personal netdisk library client (Quark, UC, Baidu, Ali / Alipan).
 *
 * <p>Direct Java port of iOS 0.7.7 {@code lib/core/personal_netdisk_library.dart}:
 *
 * <ul>
 *   <li>Handles folder listing, pagination (page-indexed and Ali cursor-based), and playable stream
 *       resolution for all 4 personal drives.
 *   <li>Persists rotated Ali {@code refresh_token} automatically into {@link NetdiskStore}.
 *   <li>Encodes canonical credential-free {@code mmcloudlib://play?...&account=<accountId>} item
 *       IDs and enforces strict account isolation on {@link #resolveFile} and Favorites/WatchHistory
 *       opening so switching accounts NEVER opens a same-named file belonging to another account.
 *   <li>Distinguishes auth-expired failures ({@link PersonalCloudException#requiresReauth}) from
 *       transient errors so page-2 auth expiry preserves page-1 items and offers re-authorization.
 *   <li>Routes Quark/UC/Baidu authenticated streams through {@link CloudMediaProxy} with live
 *       {@link CloudMediaProxy.AccessGuard} account revocation.
 * </ul>
 */
final class PersonalNetdiskLibrary {
    static final String SCHEME_PLAY = "mmcloudlib://play";
    static final String SITE_PREFIX = "cloudlib_";

    private static final String QUARK_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";
    static final String QUARK_UA_V3 =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/3.14.2 Chrome/120.0.6099.291 Electron/28.2.11 Safari/537.36 Channel/pckk_other_ch";
    private static final String UC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) uc-cloud-drive/2.5.20 Chrome/100.0.4896.160 Safari/537.36";
    private static final String BAIDU_WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String BAIDU_MEDIA_UA = "netdisk;P2SP;2.2.91.136;android-android";
    private static final String ALI_CANARY = "client=Android,app=adrive,version=v4.1.4";

    private static final Set<String> VIDEO_EXTS = new HashSet<>();

    static {
        String[] exts = {
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "ts", "m2ts", "mts", "m4v", "mpg",
            "mpeg", "rmvb", "rm", "vob", "3gp", "f4v", "iso", "m3u8"
        };
        Collections.addAll(VIDEO_EXTS, exts);
    }

    static final class Endpoints {
        String quarkDriveBase = "https://drive-pc.quark.cn";
        String quarkReferer = "https://pan.quark.cn/";

        String ucApiBase = "https://pc-api.uc.cn";
        String ucOrigin = "https://drive.uc.cn";
        String ucTvApiBase = "https://open-api-drive.uc.cn";
        String ucTvTokenUrl = "https://api.extscreen.com/ucdrive/token";

        String baiduPanBase = "https://pan.baidu.com";
        String baiduPcsBase = "https://d.pcs.baidu.com";

        String aliShareBase = MobileShareReader.ALI_ORIGIN;
        String aliAuthBase = "https://auth.aliyundrive.com";
        String aliApiBase = "https://api.aliyundrive.com";
        String aliPdsBase = "https://bj29.api.aliyunpds.com";
        String aliReferer = "https://www.aliyundrive.com/";
    }

    static final class PersonalCloudException extends IOException {
        final String code;
        final boolean requiresReauth;
        String ucFileName = "";
        long ucFileSize;

        PersonalCloudException(String code, String message, boolean requiresReauth) {
            super(message);
            this.code = code == null ? "error" : code;
            this.requiresReauth = requiresReauth;
        }
    }

    static final class CloudItem {
        final String provider;
        final String fid;
        final String name;
        final String path;
        final String driveId;
        final String accountId;
        final boolean directory;
        final long sizeBytes;
        final String thumbnailUrl;

        CloudItem(
                String provider,
                String fid,
                String name,
                String path,
                String driveId,
                String accountId,
                boolean directory,
                long sizeBytes,
                String thumbnailUrl) {
            this.provider = provider;
            this.fid = fid == null ? "" : fid;
            this.name = name == null ? "" : name;
            this.path = path == null ? "" : path;
            this.driveId = driveId == null ? "" : driveId;
            this.accountId = accountId == null ? "" : accountId;
            this.directory = directory;
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.thumbnailUrl = thumbnailUrl == null ? "" : thumbnailUrl;
        }

        String canonicalPlayId() {
            return buildCanonicalPlayId(provider, accountId, driveId, fid, path, name);
        }

        Cms.Video toVideo() {
            Cms.Video v = new Cms.Video();
            v.id = canonicalPlayId();
            v.title = name;
            v.poster = thumbnailUrl;
            v.tag = directory ? "folder" : "cloud_file";
            v.remarks = directory ? "文件夹" : formatFileSize(sizeBytes);
            return v;
        }
    }

    static final class FolderPage {
        final String provider;
        final String folderId;
        final int page;
        final boolean hasMore;
        final String nextCursor;
        final String accountId;
        final String driveId;
        final List<CloudItem> items;

        FolderPage(
                String provider,
                String folderId,
                int page,
                boolean hasMore,
                String nextCursor,
                String accountId,
                String driveId,
                List<CloudItem> items) {
            this.provider = provider;
            this.folderId = folderId;
            this.page = page;
            this.hasMore = hasMore;
            this.nextCursor = nextCursor == null ? "" : nextCursor;
            this.accountId = accountId == null ? "" : accountId;
            this.driveId = driveId == null ? "" : driveId;
            this.items = items == null ? Collections.<CloudItem>emptyList() : items;
        }
    }

    static final class PlayVariant {
        final String name;
        final String url;
        final Map<String, String> headers;
        final boolean useProxy;

        PlayVariant(String name, String url, Map<String, String> headers, boolean useProxy) {
            this.name = name == null ? "原画" : name;
            this.url = url == null ? "" : url;
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : new LinkedHashMap<>(headers);
            this.useProxy = useProxy;
        }
    }

    static final class ResolvedMedia {
        final String provider;
        final String accountId;
        final String fileName;
        final String playUrl;
        final Map<String, String> headers;
        final List<PlayVariant> variants;
        final CloudMediaProxy.Lease proxyLease;
        TransferReceipt newTransfer;
        String ucSourceDimensions = "";

        ResolvedMedia(
                String provider,
                String accountId,
                String fileName,
                String playUrl,
                Map<String, String> headers,
                List<PlayVariant> variants,
                CloudMediaProxy.Lease proxyLease) {
            this.provider = provider;
            this.accountId = accountId;
            this.fileName = fileName;
            this.playUrl = playUrl;
            this.headers = headers;
            this.variants = variants;
            this.proxyLease = proxyLease;
        }

        void attachQualities(JSONObject media) throws org.json.JSONException {
            if ("uc".equals(provider)
                    && variants != null
                    && !variants.isEmpty()
                    && !variants.get(0).useProxy) {
                media.put("_ucLimited", variants.get(0).name);
                if (!ucSourceDimensions.isEmpty())
                    media.put("_ucSourceDimensions", ucSourceDimensions);
            }
            if (variants == null || variants.size() < 2) return;
            JSONArray qualities = new JSONArray();
            for (int i = 0; i < variants.size(); i++) {
                PlayVariant variant = variants.get(i);
                if (i > 0 && variant.useProxy) continue;
                Map<String, String> requestHeaders = i == 0 ? headers : variant.headers;
                JSONObject row =
                        new JSONObject()
                                .put("name", variant.name)
                                .put("url", i == 0 ? playUrl : variant.url);
                if (!requestHeaders.isEmpty()) row.put("headers", new JSONObject(requestHeaders));
                qualities.put(row);
            }
            if (qualities.length() > 1) media.put("qualities", qualities).put("_qualityIdx", 0);
        }
    }

    private static final class AliSession {
        final String accessToken;
        final String driveId;
        final String userId;
        final String sourceRefreshToken;
        final long expiresAtMs;

        AliSession(
                String accessToken,
                String driveId,
                String userId,
                String sourceRefreshToken,
                long expiresAtMs) {
            this.accessToken = accessToken;
            this.driveId = driveId;
            this.userId = userId;
            this.sourceRefreshToken = sourceRefreshToken;
            this.expiresAtMs = expiresAtMs;
        }

        boolean isValidFor(String refreshToken) {
            return accessToken != null
                    && !accessToken.isEmpty()
                    && sourceRefreshToken.equals(refreshToken)
                    && System.currentTimeMillis() < expiresAtMs - 60_000L;
        }
    }

    private static final class UcRuntimeSession {
        String sourceCredential = "";
        final Map<String, String> cookies = new ConcurrentHashMap<>();
        String ownerId = "";
        boolean warmed;
    }

    private final NetdiskStore.KeyValueStore store;
    private final Endpoints endpoints;
    private final CloudMediaProxy customProxy;
    private final UcRuntimeSession ucSession = new UcRuntimeSession();
    private volatile AliSession aliSession;

    PersonalNetdiskLibrary(Context context) {
        this(NetdiskStore.storeFor(context), new Endpoints(), null);
    }

    PersonalNetdiskLibrary(
            NetdiskStore.KeyValueStore store, Endpoints endpoints, CloudMediaProxy proxy) {
        this.store = store == null ? new NetdiskStore.MemoryStore() : store;
        this.endpoints = endpoints == null ? new Endpoints() : endpoints;
        this.customProxy = proxy;
    }

    static String rootFolderId(String provider) {
        String p = NetdiskStore.normalizeDriveKey(provider);
        if (NetdiskStore.DRIVE_BAIDU.equals(p)) return "/";
        if (NetdiskStore.DRIVE_ALI.equals(p)) return "root";
        return "0";
    }

    static String siteKeyFor(String provider, String accountId) {
        String p = NetdiskStore.normalizeDriveKey(provider);
        String acct = accountId == null ? "" : accountId.trim();
        return SITE_PREFIX + NetdiskStore.sha256Hex("cloudlib|" + p + "|" + acct).substring(0, 16);
    }

    static boolean isPersonalCloudSiteKey(String siteKey) {
        return siteKey != null && siteKey.startsWith(SITE_PREFIX);
    }

    static boolean isPersonalCloudPlayId(String id) {
        return id != null && id.startsWith(SCHEME_PLAY);
    }

    static Cms.Site buildVirtualSite(String provider, String accountId) {
        String p = NetdiskStore.normalizeDriveKey(provider);
        Cms.Site site = new Cms.Site();
        site.key = siteKeyFor(p, accountId);
        site.name = NetdiskStore.displayName(p) + " · 我的文件";
        site.type = 3;
        site.api = "cloudlib://" + p + "/" + (accountId == null ? "" : accountId);
        site.searchable = false;
        site.group = "我的云盘";
        return site;
    }

    static String buildCanonicalPlayId(
            String provider,
            String accountId,
            String driveId,
            String fid,
            String path,
            String name) {
        StringBuilder sb = new StringBuilder(SCHEME_PLAY);
        sb.append("?provider=").append(urlEncode(NetdiskStore.normalizeDriveKey(provider)));
        sb.append("&account=").append(urlEncode(accountId == null ? "" : accountId));
        if (driveId != null && !driveId.isEmpty()) {
            sb.append("&drive=").append(urlEncode(driveId));
        }
        sb.append("&fid=").append(urlEncode(fid == null ? "" : fid));
        if (path != null && !path.isEmpty()) {
            sb.append("&path=").append(urlEncode(path));
        }
        sb.append("&name=").append(urlEncode(name == null ? "" : name));
        return sb.toString();
    }

    static CloudItem parseCanonicalPlayId(String playId) {
        if (!isPersonalCloudPlayId(playId)) return null;
        int q = playId.indexOf('?');
        if (q < 0) return null;
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : playId.substring(q + 1).split("&")) {
            if (pair.isEmpty()) continue;
            String[] kv = pair.split("=", 2);
            try {
                String k = URLDecoder.decode(kv[0], "UTF-8");
                String v = kv.length == 2 ? URLDecoder.decode(kv[1], "UTF-8") : "";
                map.put(k, v);
            } catch (Exception ignored) {
            }
        }
        String provider = NetdiskStore.normalizeDriveKey(map.get("provider"));
        String fid = map.get("fid");
        String path = map.get("path");
        if (provider.isEmpty()
                || ((fid == null || fid.isEmpty()) && (path == null || path.isEmpty()))) {
            return null;
        }
        return new CloudItem(
                provider,
                fid == null ? "" : fid,
                map.get("name") == null ? "" : map.get("name"),
                path == null ? "" : path,
                map.get("drive") == null ? "" : map.get("drive"),
                map.get("account") == null ? "" : map.get("account"),
                false,
                0L,
                "");
    }

    /**
     * Strictly verifies that the currently logged-in account for {@code provider} matches {@code
     * expectedAccountId}. Throws {@link PersonalCloudException} with code {@code account_mismatch}
     * if another account is logged in — guaranteeing old Favorites / WatchHistory NEVER open a
     * same-named file from a different account.
     */
    void assertAccountMatches(String provider, String expectedAccountId)
            throws PersonalCloudException {
        String p = NetdiskStore.normalizeDriveKey(provider);
        String cred = NetdiskStore.getCredential(store, p);
        if (cred.isEmpty()) {
            throw new PersonalCloudException(
                    "auth_required", NetdiskStore.displayName(p) + "未登录，请先授权登录", true);
        }
        if (expectedAccountId == null || expectedAccountId.trim().isEmpty()) {
            return;
        }
        String expected = expectedAccountId.trim();
        Set<String> activeAliases = NetdiskStore.getAccountAliases(store, p);
        if (activeAliases.contains(expected)) {
            return;
        }
        // If current login has not yet fetched server owner ID, check whether current active ID
        // belongs to a DIFFERENT explicit server owner.
        String currentId = NetdiskStore.getAccountId(store, p);
        if (isExplicitOwnerId(expected)
                && isExplicitOwnerId(currentId)
                && !expected.equals(currentId)) {
            throw new PersonalCloudException(
                    "account_mismatch",
                    "当前登录的"
                            + NetdiskStore.displayName(p)
                            + "账号与该收藏/记录所属账号不一致，已阻止打开他人或新账号同名文件。请切回原账号。",
                    true);
        }
        throw new PersonalCloudException(
                "account_mismatch",
                "当前登录的" + NetdiskStore.displayName(p) + "账号与原收藏所属账号不匹配，请使用原账号重新登录。",
                true);
    }

    private static boolean isExplicitOwnerId(String id) {
        if (id == null) return false;
        return id.startsWith("quark:uid:")
                || id.startsWith("uc:uid:")
                || id.startsWith("baidu:uk:")
                || id.startsWith("ali:uid:");
    }

    FolderPage listFolder(String rawProvider, String folderId, int page, String cursor)
            throws IOException {
        String provider = NetdiskStore.normalizeDriveKey(rawProvider);
        int safePage = Math.max(1, page);
        String safeFolder =
                (folderId == null || folderId.trim().isEmpty())
                        ? rootFolderId(provider)
                        : folderId.trim();
        if (NetdiskStore.DRIVE_QUARK.equals(provider)) return listQuark(safeFolder, safePage);
        if (NetdiskStore.DRIVE_UC.equals(provider)) return listUc(safeFolder, safePage);
        if (NetdiskStore.DRIVE_BAIDU.equals(provider)) return listBaidu(safeFolder, safePage);
        if (NetdiskStore.DRIVE_ALI.equals(provider)) return listAli(safeFolder, safePage, cursor);
        throw new PersonalCloudException("unsupported", "不支持的个人网盘：" + rawProvider, false);
    }

    ResolvedMedia resolveFile(CloudItem item) throws IOException {
        if (item == null) {
            throw new PersonalCloudException("invalid_item", "文件信息无效", false);
        }
        String provider = NetdiskStore.normalizeDriveKey(item.provider);
        String expectedAccount = item.accountId == null ? "" : item.accountId.trim();
        // Verify active account matches item owner BEFORE calling download APIs.
        // If the user re-logged into the SAME account with a rotated cookie and we don't yet have
        // the server owner ID cached locally, probe owner identity first for UC/Baidu/Ali/Quark.
        ensureOwnerIdentityIfNeeded(provider, expectedAccount);
        assertAccountMatches(provider, expectedAccount);

        if (NetdiskStore.DRIVE_QUARK.equals(provider)) return resolveQuark(item);
        if (NetdiskStore.DRIVE_UC.equals(provider)) return resolveUc(item);
        if (NetdiskStore.DRIVE_BAIDU.equals(provider)) return resolveBaidu(item);
        if (NetdiskStore.DRIVE_ALI.equals(provider)) return resolveAli(item);
        throw new PersonalCloudException("unsupported", "不支持的个人网盘：" + item.provider, false);
    }

    /**
     * When a user re-logs into the SAME account with a brand new cookie (e.g. after logout or
     * expiry), the cookie hash changes, so we probe the server owner ID (uid/uk/user_id) once on
     * demand before enforcing {@link #assertAccountMatches}. If the server confirms the same owner
     * ID, favorites stay seamlessly playable; if it's a DIFFERENT account, ownership mismatch is
     * enforced strictly!
     */
    private void ensureOwnerIdentityIfNeeded(String provider, String expectedAccount)
            throws IOException {
        if (expectedAccount == null || expectedAccount.isEmpty()) return;
        if (!NetdiskStore.isLoggedIn(store, provider)) return;
        if (NetdiskStore.getAccountAliases(store, provider).contains(expectedAccount)) return;
        if (!isExplicitOwnerId(expectedAccount)) return;

        if (NetdiskStore.DRIVE_UC.equals(provider)) {
            prepareUcSession(requireCredential(NetdiskStore.DRIVE_UC));
        } else if (NetdiskStore.DRIVE_ALI.equals(provider)) {
            requireAliSession(requireCredential(NetdiskStore.DRIVE_ALI));
        } else if (NetdiskStore.DRIVE_BAIDU.equals(provider)) {
            probeBaiduOwner(requireCredential(NetdiskStore.DRIVE_BAIDU));
        } else if (NetdiskStore.DRIVE_QUARK.equals(provider)) {
            probeQuarkOwner(requireCredential(NetdiskStore.DRIVE_QUARK));
        }
    }

    private String requireCredential(String provider) throws PersonalCloudException {
        String cred = NetdiskStore.getCredential(store, provider);
        if (cred.isEmpty()) {
            throw new PersonalCloudException(
                    "auth_required", NetdiskStore.displayName(provider) + "未登录，请先授权登录", true);
        }
        return cred;
    }

    // =========================================================================
    // 1. QUARK
    // =========================================================================

    private void probeQuarkOwner(String cookie) throws IOException {
        String url =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true";
        HttpRes res = httpRequest("GET", url, quarkHeaders(cookie), null, null);
        if (res.code == 401 || res.code == 403) {
            throw new PersonalCloudException("auth_expired", "夸克网盘登录已过期，请重新授权", true);
        }
        JSONObject obj = parseJsonSafe(res.body);
        if (obj != null) {
            if (obj.optInt("status", 200) == 401) {
                throw new PersonalCloudException("auth_expired", "夸克网盘登录已过期，请重新授权", true);
            }
            JSONObject data = obj.optJSONObject("data");
            String uid = data != null ? data.optString("member_id", "").trim() : "";
            if (uid.isEmpty() && data != null) uid = data.optString("uid", "").trim();
            if (!uid.isEmpty()) {
                NetdiskStore.recordVerifiedOwner(
                        store, NetdiskStore.DRIVE_QUARK, "quark:uid:" + uid, cookie);
            }
        }
    }

    private FolderPage listQuark(String folderId, int page) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_QUARK);
        int pageSize = 50;
        String url =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&uc_param_str=&pdir_fid="
                        + urlEncode(folderId)
                        + "&_page="
                        + page
                        + "&_size="
                        + pageSize
                        + "&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,file_name:asc";
        HttpRes res = httpRequest("GET", url, quarkHeaders(cookie), null, null);
        JSONObject json = parseJsonOrThrow(res, "夸克网盘");
        if (res.code == 401 || json.optInt("status", 200) == 401) {
            throw new PersonalCloudException("auth_expired", "夸克网盘登录已过期，请重新授权", true);
        }
        if (res.code >= 400 || (json.has("status") && json.optInt("status", 200) != 200)) {
            throw new PersonalCloudException(
                    "list_failed",
                    "夸克目录读取失败：" + json.optString("message", "HTTP " + res.code),
                    false);
        }
        JSONObject data = json.optJSONObject("data");
        JSONArray list = data != null ? data.optJSONArray("list") : null;
        JSONObject meta = json.optJSONObject("metadata");
        int total = meta != null ? meta.optInt("_total", -1) : -1;
        String ownerUid = "";
        if (data != null) ownerUid = data.optString("owner_uid", "").trim();
        if (!ownerUid.isEmpty()) {
            NetdiskStore.recordVerifiedOwner(
                    store, NetdiskStore.DRIVE_QUARK, "quark:uid:" + ownerUid, cookie);
        }
        String accountId = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_QUARK);
        List<CloudItem> items = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                int cat = row.optInt("category", 0);
                String name = row.optString("file_name", "").trim();
                String fid = row.optString("fid", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                if (!isDir && cat != 1 && !isVideoFileName(name)) continue;
                long size = row.optLong("size", 0L);
                String thumb = row.optString("big_thumbnail", row.optString("preview_url", ""));
                items.add(
                        new CloudItem(
                                NetdiskStore.DRIVE_QUARK,
                                fid,
                                name,
                                "",
                                "",
                                accountId,
                                isDir,
                                size,
                                thumb));
            }
        }
        boolean hasMore =
                total >= 0
                        ? (page * pageSize < total)
                        : (list != null && list.length() >= pageSize);
        return new FolderPage(
                NetdiskStore.DRIVE_QUARK, folderId, page, hasMore, "", accountId, "", items);
    }

    private ResolvedMedia resolveQuark(CloudItem item) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_QUARK);
        Map<String, String> cookies = new LinkedHashMap<>(NetdiskStore.parseCookieMap(cookie));
        String downloadUa = QUARK_UA;
        Map<String, String> reqHeaders = quarkCookieHeaders(cookies, true, downloadUa);

        List<PlayVariant> variants = new ArrayList<>();

        // 1. Original download URL (原画)
        String dlUrl =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/file/download?pr=ucpro&fr=pc&uc_param_str=";
        JSONObject dlBody = new JSONObject();
        try {
            dlBody.put("fids", new JSONArray().put(item.fid));
        } catch (Exception ignored) {
        }
        HttpRes dlRes = httpRequest("POST", dlUrl, reqHeaders, dlBody.toString(), cookies);
        checkQuarkAuthFailure(dlRes);
        JSONObject dlJson = parseJsonSafe(dlRes.body);
        if (isQuarkPreconditionFailed(dlRes, dlJson)) {
            refreshQuarkPuus(cookies);
            downloadUa = QUARK_UA_V3;
            reqHeaders = quarkCookieHeaders(cookies, true, downloadUa);
            dlRes = httpRequest("POST", dlUrl, reqHeaders, dlBody.toString(), cookies);
            checkQuarkAuthFailure(dlRes);
            dlJson = parseJsonSafe(dlRes.body);
        }
        String refreshedCookie = NetdiskAuthService.formatCookieMap(cookies);
        Map<String, String> mediaHeaders = new LinkedHashMap<>();
        mediaHeaders.put("Cookie", refreshedCookie.isEmpty() ? cookie : refreshedCookie);
        mediaHeaders.put("User-Agent", downloadUa);
        mediaHeaders.put("Referer", endpoints.quarkReferer);
        mediaHeaders.put("Origin", quarkOrigin());
        if (dlJson != null) {
            JSONArray data = dlJson.optJSONArray("data");
            if (data != null && data.length() > 0) {
                JSONObject first = data.optJSONObject(0);
                String u = first != null ? first.optString("download_url", "").trim() : "";
                if (!u.isEmpty()) {
                    variants.add(new PlayVariant("原画", u, mediaHeaders, true));
                }
            }
        }

        // 2. Transcoded variants (/v2/play)
        String playApi = endpoints.quarkDriveBase + "/1/clouddrive/file/v2/play?pr=ucpro&fr=pc";
        JSONObject playBody = new JSONObject();
        try {
            playBody.put("fid", item.fid);
            playBody.put("resolutions", "normal,low,high,super,2k,4k");
            playBody.put("supports", "fmp4,m3u8");
        } catch (Exception ignored) {
        }
        try {
            reqHeaders = quarkCookieHeaders(cookies, true, downloadUa);
            if (reqHeaders.get("Cookie") == null || reqHeaders.get("Cookie").isEmpty()) {
                reqHeaders.put("Cookie", cookie);
            }
            HttpRes pRes = httpRequest("POST", playApi, reqHeaders, playBody.toString(), cookies);
            String postPlayCookie = NetdiskAuthService.formatCookieMap(cookies);
            Map<String, String> playHeaders = new LinkedHashMap<>(mediaHeaders);
            if (!postPlayCookie.isEmpty()) {
                playHeaders.put("Cookie", postPlayCookie);
            }
            JSONObject pJson = parseJsonSafe(pRes.body);
            JSONObject pData = pJson != null ? pJson.optJSONObject("data") : null;
            JSONArray vList = pData != null ? pData.optJSONArray("video_list") : null;
            appendTranscodes(variants, vList, playHeaders, false);
        } catch (IOException ignored) {
        }

        if (variants.isEmpty()) {
            if (isQuarkPreconditionFailed(dlRes, dlJson)) {
                throw new PersonalCloudException(
                        "quark_download_412", "夸克网盘下载校验失败(412)，请重新扫码登录夸克后重试", false);
            }
            throw new PersonalCloudException("resolve_failed", "未能获取夸克网盘播放地址", false);
        }
        return wrapWithLease(NetdiskStore.DRIVE_QUARK, item, variants);
    }

    static final class QuarkShareSpec {
        final String shareId;
        final String fid;
        final String shareToken;
        final String fileToken;
        final String pdirFid;
        final String passcode;
        final long expectedSize;
        final boolean allowTokenSwap;

        QuarkShareSpec(
                String shareId,
                String fid,
                String shareToken,
                String fileToken,
                String pdirFid,
                String passcode,
                long expectedSize,
                boolean allowTokenSwap) {
            this.shareId = shareId == null ? "" : shareId.trim();
            this.fid = fid == null ? "" : fid.trim();
            this.shareToken = shareToken == null ? "" : shareToken.trim();
            this.fileToken = fileToken == null ? "" : fileToken.trim();
            this.pdirFid = (pdirFid == null || pdirFid.trim().isEmpty()) ? "0" : pdirFid.trim();
            this.passcode = passcode == null ? "" : passcode.trim();
            this.expectedSize = Math.max(0L, expectedSize);
            this.allowTokenSwap = allowTokenSwap;
        }
    }

    private static boolean isHex32(String s) {
        return s != null && s.matches("[0-9a-fA-F]{32}");
    }

    private static boolean isQuarkFileToken(String s) {
        return s != null
                && s.matches("[A-Za-z0-9_+/=%-]{16,128}")
                && !s.regionMatches(true, 0, "http", 0, 4);
    }

    private static boolean isQuarkShareIdToken(String s) {
        return s != null && s.matches("[A-Za-z0-9]{10,16}");
    }

    private static String extractQuarkShareIdFromUrl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?i)pan\\.quark\\.cn/s/([A-Za-z0-9]{8,24})")
                        .matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    private static String optNonNullString(JSONObject obj, String... keys) {
        if (obj == null || keys == null) return "";
        for (String key : keys) {
            if (key == null || !obj.has(key) || obj.isNull(key)) continue;
            Object val = obj.opt(key);
            if (val instanceof String) {
                String s = ((String) val).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        }
        return "";
    }

    private static String decodeUrlTokenIfEncoded(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('%') < 0) return raw == null ? "" : raw;
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }

    /** Returns a non-secret structural summary of a raw plugin episode ID for diagnostics. */
    static String describeShareIdShape(String rawId) {
        if (rawId == null) return "null";
        String trimmed = rawId.trim();
        if (trimmed.isEmpty()) return "empty";
        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                StringBuilder sb = new StringBuilder("json:");
                java.util.Iterator<String> it = obj.keys();
                int count = 0;
                while (it.hasNext() && count < 10) {
                    if (count > 0) sb.append(',');
                    sb.append(it.next());
                    count++;
                }
                return sb.toString();
            } catch (Exception ignored) {
                return "json-invalid:len=" + trimmed.length();
            }
        }
        if (trimmed.contains("++")) {
            return "delim(++):parts=" + trimmed.split("\\+\\+", -1).length;
        }
        if (trimmed.contains("*")) {
            return "delim(*):parts=" + trimmed.split("\\*", -1).length;
        }
        if (trimmed.contains("|")) {
            return "delim(|):parts=" + trimmed.split("\\|", -1).length;
        }
        return "opaque:len=" + trimmed.length();
    }

    /**
     * Parses Quark share episode identifiers emitted by FTY {@code Pan}/{@code Cloud_quark} and
     * standard CatVod Quark adapters (JSON object, {@code ++}/{@code *}-delimited tuples, or {@code
     * mmquark://share?...} URIs).
     */
    static QuarkShareSpec parseQuarkShareSpec(String rawId) {
        if (rawId == null) return null;
        String trimmed = rawId.trim();
        if (trimmed.isEmpty()) return null;

        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                String fid = optNonNullString(obj, "fid", "file_id", "fileId");
                if (fid.isEmpty()) {
                    String candId = optNonNullString(obj, "id");
                    if (isHex32(candId)) fid = candId;
                }
                String shareId =
                        optNonNullString(
                                obj,
                                "sId",
                                "sid",
                                "pwd_id",
                                "pwdId",
                                "share_id",
                                "shareId",
                                "share");
                if (shareId.isEmpty()) {
                    shareId =
                            extractQuarkShareIdFromUrl(
                                    optNonNullString(obj, "url", "share_url", "shareUrl"));
                }
                String shareToken =
                        decodeUrlTokenIfEncoded(
                                optNonNullString(
                                        obj, "sToken", "stoken", "share_token", "shareToken"));
                String fileToken =
                        optNonNullString(
                                obj,
                                "share_fid_token",
                                "fid_token",
                                "fidToken",
                                "fileToken",
                                "file_token",
                                "token");
                String pdirFid =
                        optNonNullString(
                                obj, "pdir_fid", "pdirFid", "parent", "parent_fid", "pdir");
                String passcode = optNonNullString(obj, "passcode", "pwd", "share_pwd", "code");
                long size = obj.optLong("size", 0L);
                if (!shareId.isEmpty() && !fid.isEmpty()) {
                    return new QuarkShareSpec(
                            shareId, fid, shareToken, fileToken, pdirFid, passcode, size, false);
                }
            } catch (Exception ignored) {
                return null;
            }
            return null;
        }

        if (trimmed.regionMatches(true, 0, "mmquark://", 0, 10)
                || trimmed.regionMatches(true, 0, "quark://", 0, 8)) {
            try {
                java.net.URI u = java.net.URI.create(trimmed);
                String q = u.getRawQuery();
                if (q == null || q.isEmpty()) return null;
                Map<String, String> map = new LinkedHashMap<>();
                for (String pair : q.split("&")) {
                    if (pair.isEmpty()) continue;
                    String[] kv = pair.split("=", 2);
                    map.put(
                            URLDecoder.decode(kv[0], "UTF-8"),
                            kv.length == 2 ? URLDecoder.decode(kv[1], "UTF-8") : "");
                }
                String shareId = map.containsKey("pwd_id") ? map.get("pwd_id") : map.get("sId");
                String fid = map.get("fid");
                if (shareId != null && !shareId.isEmpty() && fid != null && !fid.isEmpty()) {
                    return new QuarkShareSpec(
                            shareId,
                            fid,
                            map.get("stoken"),
                            map.get("share_fid_token"),
                            map.get("pdir_fid"),
                            map.get("passcode"),
                            0L,
                            false);
                }
            } catch (Exception ignored) {
                return null;
            }
            return null;
        }

        String delimiterRegex = null;
        boolean isHttpPrefix =
                trimmed.regionMatches(true, 0, "http://", 0, 7)
                        || trimmed.regionMatches(true, 0, "https://", 0, 8);
        if (trimmed.contains("++")) {
            delimiterRegex = "\\+\\+";
        } else if (trimmed.contains("*")) {
            delimiterRegex = "\\*";
        } else if (trimmed.contains("|") && !isHttpPrefix) {
            delimiterRegex = "\\|";
        } else if (trimmed.contains("$") && !isHttpPrefix) {
            delimiterRegex = "\\$";
        } else if (trimmed.contains(",") && !isHttpPrefix) {
            delimiterRegex = ",";
        }
        if (delimiterRegex != null) {
            String[] rawParts = trimmed.split(delimiterRegex, -1);
            if (rawParts.length >= 3) {
                String[] parts = new String[rawParts.length];
                for (int i = 0; i < rawParts.length; i++) {
                    parts[i] = rawParts[i] == null ? "" : rawParts[i].trim();
                }
                // Pattern A: [optional prefix...] fid, share_fid_token, pwd_id, [stoken]
                for (int i = 0; i + 2 < parts.length; i++) {
                    if (isHex32(parts[i]) && isQuarkFileToken(parts[i + 1])) {
                        String sid =
                                isQuarkShareIdToken(parts[i + 2])
                                        ? parts[i + 2]
                                        : extractQuarkShareIdFromUrl(parts[i + 2]);
                        if (!sid.isEmpty()) {
                            String st =
                                    i + 3 < parts.length
                                            ? decodeUrlTokenIfEncoded(parts[i + 3])
                                            : "";
                            return new QuarkShareSpec(
                                    sid,
                                    parts[i],
                                    st,
                                    parts[i + 1],
                                    "0",
                                    "",
                                    0L,
                                    isHex32(parts[i + 1]));
                        }
                    }
                }
                // Pattern B: [optional prefix...] pwd_id, stoken/passcode, fid, share_fid_token
                for (int i = 0; i + 3 < parts.length; i++) {
                    String sid =
                            isQuarkShareIdToken(parts[i])
                                    ? parts[i]
                                    : extractQuarkShareIdFromUrl(parts[i]);
                    if (!sid.isEmpty() && isHex32(parts[i + 2]) && isQuarkFileToken(parts[i + 3])) {
                        String middle = decodeUrlTokenIfEncoded(parts[i + 1]);
                        String pass = middle.matches("[A-Za-z0-9]{4}") ? middle : "";
                        String st = pass.isEmpty() ? middle : "";
                        return new QuarkShareSpec(
                                sid,
                                parts[i + 2],
                                st,
                                parts[i + 3],
                                "0",
                                pass,
                                0L,
                                isHex32(parts[i + 3]));
                    }
                }
                // Pattern C: [optional prefix...] pwd_id, fid, share_fid_token, [stoken]
                for (int i = 0; i + 2 < parts.length; i++) {
                    String sid =
                            isQuarkShareIdToken(parts[i])
                                    ? parts[i]
                                    : extractQuarkShareIdFromUrl(parts[i]);
                    if (!sid.isEmpty() && isHex32(parts[i + 1]) && isQuarkFileToken(parts[i + 2])) {
                        String st =
                                i + 3 < parts.length ? decodeUrlTokenIfEncoded(parts[i + 3]) : "";
                        return new QuarkShareSpec(
                                sid,
                                parts[i + 1],
                                st,
                                parts[i + 2],
                                "0",
                                "",
                                0L,
                                isHex32(parts[i + 2]));
                    }
                }
            }
        }
        return null;
    }

    private static final class QuarkShareResolvedFile {
        final String fid;
        final String stoken;
        final String fileToken;
        final String parentFid;

        final String name;
        final long size;

        QuarkShareResolvedFile(
                String fid,
                String stoken,
                String fileToken,
                String parentFid,
                String name,
                long size) {
            this.name = name;
            this.size = size;
            this.fid = fid;
            this.stoken = stoken;
            this.fileToken = fileToken;
            this.parentFid = parentFid;
        }
    }

    private static JSONObject quarkOkData(HttpRes response) {
        JSONObject json = parseJsonSafe(response.body);
        return response.code == 200
                        && json != null
                        && json.optInt("status", 200) == 200
                        && json.optInt("code", 0) == 0
                ? json.optJSONObject("data")
                : null;
    }

    private static void checkQuarkAuthFailure(HttpRes response) throws PersonalCloudException {
        JSONObject json = parseJsonSafe(response.body);
        int status = json != null ? json.optInt("status", 200) : 200;
        int code = json != null ? json.optInt("code", 0) : 0;
        if (response.code == 401 || status == 401 || code == 31001) {
            throw new PersonalCloudException("auth_expired", "夸克网盘授权已失效，请在「我的云盘」重新扫码登录后同步", true);
        }
    }

    static String extractSavedQuarkFid(JSONObject data) {
        if (data == null) return "";
        JSONObject saveAs = data.optJSONObject("save_as");
        if (saveAs != null) {
            // ONLY read save_as_top_fids (the newly saved owned fid in user's drive).
            // NEVER read save_as_select_top_fids: Quark populates that with the unowned
            // source share fid while status==1, which causes file/download HTTP 404 code 21001.
            JSONArray fids = saveAs.optJSONArray("save_as_top_fids");
            if (fids != null && fids.length() > 0) {
                String f = fids.optString(0, "").trim();
                if (!f.isEmpty()) return f;
            }
        }
        JSONObject taskResp = data.optJSONObject("task_resp");
        if (taskResp != null) {
            return extractSavedQuarkFid(taskResp.optJSONObject("data"));
        }
        return "";
    }

    private static boolean isQuarkPreconditionFailed(HttpRes response, JSONObject json) {
        if (response == null) return false;
        if (response.code == 412) return true;
        return json != null && json.optInt("status", 200) == 412;
    }

    private static void removeCookieIgnoreCase(Map<String, String> cookies, String targetName) {
        if (cookies == null || targetName == null) return;
        List<String> matchingKeys = new ArrayList<>();
        for (String k : cookies.keySet()) {
            if (targetName.equalsIgnoreCase(k)) {
                matchingKeys.add(k);
            }
        }
        for (String k : matchingKeys) {
            cookies.remove(k);
        }
    }

    /**
     * Refreshes Quark's rotating {@code __puus} session cookie when a long-lived {@code __pus}
     * token is present. Mirrors {@link #prepareUcSession} without mutating {@link NetdiskStore}.
     */
    private boolean refreshQuarkPuus(Map<String, String> cookies) throws IOException {
        return refreshQuarkPuus(cookies, null);
    }

    private boolean refreshQuarkPuus(Map<String, String> cookies, CloudMediaProxy.AccessGuard guard)
            throws IOException {
        if (cookies == null || cookies.isEmpty()) return false;
        if (guard != null && !guard.isCurrent()) return false;
        String prevPuus = NetdiskStore.cookieValueIgnoreCase(cookies, "__puus");
        String pus = NetdiskStore.cookieValueIgnoreCase(cookies, "__pus");
        if (!pus.isEmpty()) {
            removeCookieIgnoreCase(cookies, "__puus");
        }
        String memberUrl =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true";
        try {
            HttpRes memberRes =
                    httpRequest(
                            "GET",
                            memberUrl,
                            quarkCookieHeaders(cookies, false, QUARK_UA_V3),
                            null,
                            cookies);
            if (guard != null && !guard.isCurrent()) return false;
            checkQuarkAuthFailure(memberRes);
        } catch (PersonalCloudException authErr) {
            if (NetdiskStore.cookieValueIgnoreCase(cookies, "__puus").isEmpty()
                    && !prevPuus.isEmpty()) {
                cookies.put("__puus", prevPuus);
            }
            throw authErr;
        } catch (IOException ignored) {
        }
        if (guard != null && !guard.isCurrent()) return false;
        if (NetdiskStore.cookieValueIgnoreCase(cookies, "__puus").isEmpty()) {
            String cfgUrl =
                    endpoints.quarkDriveBase + "/1/clouddrive/config?pr=ucpro&fr=pc&uc_param_str=";
            try {
                HttpRes cfgRes =
                        httpRequest(
                                "GET",
                                cfgUrl,
                                quarkCookieHeaders(cookies, false, QUARK_UA_V3),
                                null,
                                cookies);
                if (guard != null && !guard.isCurrent()) return false;
                checkQuarkAuthFailure(cfgRes);
            } catch (PersonalCloudException authErr) {
                if (NetdiskStore.cookieValueIgnoreCase(cookies, "__puus").isEmpty()
                        && !prevPuus.isEmpty()) {
                    cookies.put("__puus", prevPuus);
                }
                throw authErr;
            } catch (IOException ignored) {
            }
        }
        String freshPuus = NetdiskStore.cookieValueIgnoreCase(cookies, "__puus");
        if (freshPuus.isEmpty() && !prevPuus.isEmpty()) {
            cookies.put("__puus", prevPuus);
            return false;
        }
        return !freshPuus.isEmpty() && !freshPuus.equals(prevPuus);
    }

    String refreshedQuarkCookie(String granted) throws IOException {
        if (granted == null
                || granted.isEmpty()
                || !granted.equals(requireCredential(NetdiskStore.DRIVE_QUARK))) {
            return "";
        }
        Map<String, String> cookies = new LinkedHashMap<>(NetdiskStore.parseCookieMap(granted));
        refreshQuarkPuus(cookies);
        if (!granted.equals(requireCredential(NetdiskStore.DRIVE_QUARK))) {
            return "";
        }
        return NetdiskAuthService.formatCookieMap(cookies);
    }

    private Map<String, String> quarkCookieHeaders(
            Map<String, String> cookies, boolean jsonContentType) {
        return quarkCookieHeaders(cookies, jsonContentType, QUARK_UA);
    }

    private Map<String, String> quarkCookieHeaders(
            Map<String, String> cookies, boolean jsonContentType, String userAgent) {
        Map<String, String> h =
                quarkHeaders(NetdiskAuthService.formatCookieMap(cookies), userAgent);
        if (jsonContentType) {
            h.put("Content-Type", "application/json; charset=UTF-8");
        }
        return h;
    }

    private String fetchQuarkShareToken(
            String shareId,
            String passcode,
            Map<String, String> cookies,
            CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (guard != null && !guard.isCurrent()) return "";
        String url =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/share/sharepage/token?pr=ucpro&fr=pc&uc_param_str=";
        JSONObject body =
                new JSONObject()
                        .put("pwd_id", shareId)
                        .put("passcode", passcode == null ? "" : passcode);
        HttpRes res =
                httpRequest(
                        "POST", url, quarkCookieHeaders(cookies, true), body.toString(), cookies);
        if (guard != null && !guard.isCurrent()) return "";
        checkQuarkAuthFailure(res);
        JSONObject data = quarkOkData(res);
        return data == null ? "" : data.optString("stoken", "").trim();
    }

    private QuarkShareResolvedFile refreshQuarkShareFile(
            QuarkShareSpec spec, Map<String, String> cookies, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (!guard.isCurrent()) return null;
        String stoken = fetchQuarkShareToken(spec.shareId, spec.passcode, cookies, guard);
        if (stoken.isEmpty() || !guard.isCurrent()) return null;

        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        String initialParent = spec.pdirFid.isEmpty() ? "0" : spec.pdirFid;
        queue.add(initialParent);
        visited.add(initialParent);
        if (!"0".equals(initialParent)) {
            queue.add("0");
            visited.add("0");
        }

        int foldersChecked = 0;
        while (!queue.isEmpty() && foldersChecked < 16 && guard.isCurrent()) {
            String dirFid = queue.poll();
            foldersChecked++;
            for (int page = 1; page <= 3 && guard.isCurrent(); page++) {
                String url =
                        endpoints.quarkDriveBase
                                + "/1/clouddrive/share/sharepage/detail?pr=ucpro&fr=pc&uc_param_str="
                                + "&pwd_id="
                                + urlEncode(spec.shareId)
                                + "&stoken="
                                + urlEncode(stoken)
                                + "&pdir_fid="
                                + urlEncode(dirFid)
                                + "&_page="
                                + page
                                + "&_size=100&_fetch_banner=0&_fetch_share=0&_fetch_total=1";
                HttpRes res =
                        httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
                if (!guard.isCurrent()) return null;
                checkQuarkAuthFailure(res);
                JSONObject data = quarkOkData(res);
                JSONArray list = data == null ? null : data.optJSONArray("list");
                if (list == null || list.length() == 0) break;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject row = list.optJSONObject(i);
                    if (row == null) continue;
                    String rowFid = row.optString("fid", "").trim();
                    if (rowFid.isEmpty()) continue;
                    boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                    if (isDir) {
                        if (visited.size() < 24 && visited.add(rowFid)) {
                            queue.add(rowFid);
                        }
                        continue;
                    }
                    boolean matched =
                            spec.fid.equals(rowFid)
                                    || (spec.allowTokenSwap
                                            && !spec.fileToken.isEmpty()
                                            && spec.fileToken.equals(rowFid));
                    if (!matched) continue;
                    long actualSize = row.optLong("size", 0L);
                    if (spec.expectedSize > 0L
                            && actualSize > 0L
                            && actualSize != spec.expectedSize) {
                        return null;
                    }
                    String token = row.optString("share_fid_token", "").trim();
                    if (token.isEmpty()) return null;
                    return new QuarkShareResolvedFile(
                            rowFid, stoken, token, dirFid, row.optString("file_name"), actualSize);
                }
                if (list.length() < 100) break;
            }
        }
        return null;
    }

    private static final String QUARK_TEMP_FOLDER_NAME = "marco_temp";

    private String ensureQuarkTempFolder(
            Map<String, String> cookies, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        for (int page = 1; page <= 10 && guard.isCurrent(); page++) {
            String url =
                    endpoints.quarkDriveBase
                            + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=0&_page="
                            + page
                            + "&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res =
                    httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
            if (!guard.isCurrent()) return "";
            checkQuarkAuthFailure(res);
            if (page == 1 && isQuarkPreconditionFailed(res, parseJsonSafe(res.body))) {
                refreshQuarkPuus(cookies, guard);
                if (!guard.isCurrent()) return "";
                res =
                        httpRequest(
                                "GET",
                                url,
                                quarkCookieHeaders(cookies, false, QUARK_UA_V3),
                                null,
                                cookies);
                if (!guard.isCurrent()) return "";
                checkQuarkAuthFailure(res);
            }
            JSONObject data = quarkOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null) break;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir && QUARK_TEMP_FOLDER_NAME.equals(row.optString("file_name", ""))) {
                    String fid = row.optString("fid", "").trim();
                    if (!fid.isEmpty()) return fid;
                }
            }
            if (rows.length() < 100) break;
        }
        if (!guard.isCurrent()) return "";
        return createQuarkFolder(QUARK_TEMP_FOLDER_NAME, cookies, guard);
    }

    private String createQuarkFolder(
            String name, Map<String, String> cookies, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (!guard.isCurrent()) return "";
        String createUrl = endpoints.quarkDriveBase + "/1/clouddrive/file?pr=ucpro&fr=pc";
        JSONObject createBody =
                new JSONObject()
                        .put("pdir_fid", "0")
                        .put("file_name", name)
                        .put("dir_path", "")
                        .put("dir_init_lock", false);
        HttpRes created =
                httpRequest(
                        "POST",
                        createUrl,
                        quarkCookieHeaders(cookies, true),
                        createBody.toString(),
                        cookies);
        if (!guard.isCurrent()) return "";
        checkQuarkAuthFailure(created);
        JSONObject data = quarkOkData(created);
        return data == null ? "" : data.optString("fid", "").trim();
    }

    private String saveQuarkShareFile(
            String shareId,
            String fid,
            String stoken,
            String fileToken,
            String parentFid,
            String tempDirFid,
            long expectedSize,
            Map<String, String> cookies,
            CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (!guard.isCurrent()) return "";
        String saveUrl =
                endpoints.quarkDriveBase + "/1/clouddrive/share/sharepage/save?pr=ucpro&fr=pc";
        JSONObject body =
                new JSONObject()
                        .put("fid_list", new JSONArray().put(fid))
                        .put("fid_token_list", new JSONArray().put(fileToken))
                        .put("to_pdir_fid", tempDirFid)
                        .put("pwd_id", shareId)
                        .put("stoken", stoken)
                        .put("pdir_fid", parentFid == null || parentFid.isEmpty() ? "0" : parentFid)
                        .put("scene", "link");
        HttpRes res =
                httpRequest(
                        "POST",
                        saveUrl,
                        quarkCookieHeaders(cookies, true),
                        body.toString(),
                        cookies);
        if (!guard.isCurrent()) return "";
        checkQuarkAuthFailure(res);
        if (isQuarkPreconditionFailed(res, parseJsonSafe(res.body))) {
            refreshQuarkPuus(cookies, guard);
            if (!guard.isCurrent()) return "";
            res =
                    httpRequest(
                            "POST",
                            saveUrl,
                            quarkCookieHeaders(cookies, true, QUARK_UA_V3),
                            body.toString(),
                            cookies);
            if (!guard.isCurrent()) return "";
            checkQuarkAuthFailure(res);
        }
        JSONObject data = quarkOkData(res);
        if (data == null) {
            JSONObject rawJson = parseJsonSafe(res.body);
            int code = rawJson == null ? -1 : rawJson.optInt("code", -1);
            AppLog.i("CloudPlayback", "Quark share save HTTP " + res.code + " code " + code);
            return "";
        }
        String taskId = data.optString("task_id", "").trim();
        boolean finishedImmediately = data.optBoolean("finish", false) || taskId.isEmpty();
        String owned = finishedImmediately ? extractSavedQuarkFid(data) : "";
        if (owned.isEmpty() && !taskId.isEmpty()) {
            int lastStatus = -1;
            for (int i = 0; i < 15 && guard.isCurrent(); i++) {
                String taskUrl =
                        endpoints.quarkDriveBase
                                + "/1/clouddrive/task?pr=ucpro&fr=pc&task_id="
                                + urlEncode(taskId)
                                + "&retry_index="
                                + i;
                HttpRes taskRes =
                        httpRequest(
                                "GET", taskUrl, quarkCookieHeaders(cookies, false), null, cookies);
                if (!guard.isCurrent()) return "";
                checkQuarkAuthFailure(taskRes);
                JSONObject taskData = quarkOkData(taskRes);
                lastStatus = taskData == null ? -1 : taskData.optInt("status", -1);
                if (lastStatus == 2) {
                    owned = extractSavedQuarkFid(taskData);
                    break;
                }
                if (lastStatus != 0 && lastStatus != 1) {
                    break;
                }
                if (i < 14) {
                    try {
                        Thread.sleep(350L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return "";
                    }
                }
            }
            AppLog.i(
                    "CloudPlayback",
                    "Quark share task status="
                            + lastStatus
                            + " owned="
                            + !owned.isEmpty()
                            + " sameAsSource="
                            + fid.equals(owned));
        }
        return owned;
    }

    /**
     * Resolves the exact selected Quark share file via official {@code drive-pc.quark.cn} APIs
     * using the site-authorized Quark web cookie and streams original quality over {@link
     * CloudMediaProxy}.
     */
    CloudMediaProxy.Lease openQuarkShare(
            QuarkShareSpec spec, String granted, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (spec == null
                || spec.shareId.isEmpty()
                || spec.fid.isEmpty()
                || granted == null
                || granted.isEmpty()
                || guard == null
                || !guard.isCurrent()) {
            return null;
        }
        if (!granted.equals(NetdiskStore.getCredential(store, NetdiskStore.DRIVE_QUARK))) {
            return null;
        }
        Map<String, String> cookies = new LinkedHashMap<>(NetdiskStore.parseCookieMap(granted));
        String tempDirFid = ensureQuarkTempFolder(cookies, guard);
        if (tempDirFid.isEmpty() || !guard.isCurrent()) {
            AppLog.i("CloudPlayback", "Quark share recovery rejected: temp folder unavailable");
            return null;
        }

        String ownedFid = "";
        boolean usedRefreshed = false;
        if (!spec.shareToken.isEmpty() && !spec.fileToken.isEmpty()) {
            ownedFid =
                    saveQuarkShareFile(
                            spec.shareId,
                            spec.fid,
                            spec.shareToken,
                            spec.fileToken,
                            spec.pdirFid,
                            tempDirFid,
                            spec.expectedSize,
                            cookies,
                            guard);
        }
        if (ownedFid.isEmpty() && guard.isCurrent()) {
            QuarkShareResolvedFile refreshed = refreshQuarkShareFile(spec, cookies, guard);
            usedRefreshed = true;
            if (refreshed != null && guard.isCurrent()) {
                ownedFid =
                        saveQuarkShareFile(
                                spec.shareId,
                                refreshed.fid,
                                refreshed.stoken,
                                refreshed.fileToken,
                                refreshed.parentFid,
                                tempDirFid,
                                spec.expectedSize,
                                cookies,
                                guard);
            }
        }
        if (ownedFid.isEmpty() || !guard.isCurrent()) {
            AppLog.i(
                    "CloudPlayback",
                    "Quark share recovery rejected: save unavailable (refreshed="
                            + usedRefreshed
                            + ")");
            return null;
        }

        return streamSavedQuark(spec, ownedFid, cookies, guard);
    }

    private static final Object QUARK_SAVE_LOCK = new Object();

    JSONObject selectedQuarkFile(
            QuarkShareSpec spec, String grant, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        if (spec == null || !guard.isCurrent() || !grant.equals(requireCredential("quark")))
            return null;
        QuarkShareResolvedFile file =
                refreshQuarkShareFile(
                        spec, new LinkedHashMap<>(NetdiskStore.parseCookieMap(grant)), guard);
        if (file == null || !isVideoFileName(file.name) || file.size <= 0 || !guard.isCurrent())
            return null;
        return new JSONObject().put("name", file.name).put("size", file.size);
    }

    private String quarkTransferKey(QuarkShareSpec spec, long size) {
        return "quark_saved_"
                + NetdiskStore.sha256Hex(
                        new JSONArray()
                                .put(NetdiskStore.getAccountId(store, "quark"))
                                .put(spec.shareId)
                                .put(spec.fid)
                                .put(size)
                                .toString());
    }

    boolean hasQuarkDestination(String selection, long size) {
        QuarkShareSpec spec = parseQuarkShareSpec(selection);
        return spec != null && !store.getString(quarkTransferKey(spec, size), "").isEmpty();
    }

    ResolvedMedia openQuarkDestination(
            String selection,
            String name,
            long size,
            String grant,
            CloudMediaProxy.AccessGuard current,
            CloudMediaProxy.AccessGuard authorized,
            boolean allowSave)
            throws IOException, org.json.JSONException {
        synchronized (QUARK_SAVE_LOCK) {
            QuarkShareSpec spec = parseQuarkShareSpec(selection);
            if (spec == null || !current.isCurrent() || !grant.equals(requireCredential("quark")))
                return null;
            String owner = NetdiskStore.getAccountId(store, "quark");
            if (owner.isEmpty()) return null;
            String key = quarkTransferKey(spec, size);
            String folder = store.getString(key, "");
            String fid = store.getString(key + "_file", "");
            boolean fresh = folder.isEmpty();
            Map<String, String> cookies = new LinkedHashMap<>(NetdiskStore.parseCookieMap(grant));
            if (fresh) {
                if (!allowSave) return null;
                QuarkShareResolvedFile file = refreshQuarkShareFile(spec, cookies, current);
                if (file == null
                        || !name.equals(file.name)
                        || size != file.size
                        || !current.isCurrent()) return null;
                folder =
                        createQuarkFolder(
                                "MarcoMovie-"
                                        + java.util.UUID.randomUUID().toString().substring(0, 12),
                                cookies,
                                current);
                if (folder.isEmpty() || "0".equals(folder) || !current.isCurrent()) return null;
                store.putString(key, folder);
                fid =
                        saveQuarkShareFile(
                                spec.shareId,
                                file.fid,
                                file.stoken,
                                file.fileToken,
                                file.parentFid,
                                folder,
                                size,
                                cookies,
                                current);
                if (fid.equals(file.fid)) return null;
                if (!fid.isEmpty()) store.putString(key + "_file", fid);
            }
            if (!current.isCurrent()) return null;
            FolderPage page = listQuark(folder, 1);
            if (!owner.equals(page.accountId) || page.hasMore || page.items.size() != 1)
                return null;
            CloudItem file = page.items.get(0);
            if (file.directory
                    || !file.name.equals(name)
                    || file.sizeBytes != size
                    || file.fid.isEmpty()
                    || (!fid.isEmpty() && !fid.equals(file.fid))
                    || !current.isCurrent()) return null;
            store.putString(key + "_file", file.fid);
            CloudMediaProxy.Lease lease = streamSavedQuark(spec, file.fid, cookies, authorized);
            if (lease == null) return null;
            CloudMediaProxy proxy = customProxy == null ? CloudMediaProxy.shared() : customProxy;
            boolean hls = HlsStreamProxy.looksLikeHls(lease.upstreamUrl, "");
            ResolvedMedia media =
                    new ResolvedMedia(
                            "quark",
                            owner,
                            name,
                            hls ? lease.upstreamUrl : proxy.leaseUrl(lease),
                            hls ? lease.upstreamHeaders : java.util.Collections.emptyMap(),
                            java.util.Collections.emptyList(),
                            hls ? null : lease);
            if (hls) proxy.releaseLease(lease);
            if (fresh && !fid.isEmpty())
                media.newTransfer = new TransferReceipt(key, folder, file, grant);
            return media;
        }
    }

    private CloudMediaProxy.Lease streamSavedQuark(
            QuarkShareSpec spec,
            String ownedFid,
            Map<String, String> cookies,
            CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        String dlUrl =
                endpoints.quarkDriveBase
                        + "/1/clouddrive/file/download?pr=ucpro&fr=pc&uc_param_str=";
        JSONObject dlBody = new JSONObject().put("fids", new JSONArray().put(ownedFid));
        HttpRes dlRes = null;
        JSONObject dlJson = null;
        int dlCode = -1;
        String downloadUa = QUARK_UA;
        boolean refreshedFor412 = false;
        boolean sleptFor404 = false;
        for (int attempt = 0; attempt < 4 && guard.isCurrent(); attempt++) {
            dlRes =
                    httpRequest(
                            "POST",
                            dlUrl,
                            quarkCookieHeaders(cookies, true, downloadUa),
                            dlBody.toString(),
                            cookies);
            if (!guard.isCurrent()) return null;
            checkQuarkAuthFailure(dlRes);
            dlJson = parseJsonSafe(dlRes.body);
            dlCode = dlJson == null ? -1 : dlJson.optInt("code", 0);
            if (dlRes.code == 200
                    && dlJson != null
                    && dlJson.optInt("status", 200) == 200
                    && dlCode == 0) {
                break;
            }
            if (isQuarkPreconditionFailed(dlRes, dlJson) && !refreshedFor412 && guard.isCurrent()) {
                refreshedFor412 = true;
                AppLog.i(
                        "CloudPlayback",
                        "Quark share download hit HTTP 412; refreshing __puus and retrying with v3 UA");
                refreshQuarkPuus(cookies, guard);
                if (!guard.isCurrent()) return null;
                downloadUa = QUARK_UA_V3;
                continue;
            }
            if ((dlRes.code == 404 || dlCode == 21001) && guard.isCurrent()) {
                if (!sleptFor404) {
                    sleptFor404 = true;
                    try {
                        Thread.sleep(350L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    continue;
                }
            }
            break;
        }
        if (!guard.isCurrent()) return null;
        AppLog.i(
                "CloudPlayback",
                "Quark share download HTTP "
                        + (dlRes != null ? dlRes.code : -1)
                        + " code "
                        + dlCode);
        boolean dlOk =
                dlRes != null
                        && dlRes.code == 200
                        && dlJson != null
                        && dlJson.optInt("status", 200) == 200
                        && dlCode == 0;
        if (!dlOk) {
            boolean dlHit412 = isQuarkPreconditionFailed(dlRes, dlJson);
            if (dlHit412 || (dlRes != null && dlRes.code == 403) || dlCode == 23018) {
                String fallbackPlay = fetchQuarkTranscodedFmp4Url(ownedFid, cookies, downloadUa);
                if (!guard.isCurrent()) return null;
                String validatedFallback =
                        fallbackPlay.isEmpty() ? null : normalizeQuarkMediaAddress(fallbackPlay);
                if (validatedFallback != null) {
                    AppLog.i(
                            "CloudPlayback",
                            "Quark share download blocked (HTTP "
                                    + (dlRes != null ? dlRes.code : -1)
                                    + "); switched to transcoded playback stream");
                    CloudMediaProxy proxy =
                            customProxy != null ? customProxy : CloudMediaProxy.shared();
                    Map<String, String> fallbackHeaders =
                            buildQuarkMediaHeaders(validatedFallback, cookies, downloadUa);
                    CloudMediaProxy.Lease lease =
                            proxy.createLease(validatedFallback, fallbackHeaders, guard);
                    lease.discImageHint = false;
                    return lease;
                }
                if (dlHit412) {
                    throw new PersonalCloudException(
                            "quark_download_412",
                            "夸克网盘下载校验失败(412)，请在「我的云盘」重新扫码登录夸克并同步，或切换其他线路",
                            false);
                }
            }
            return null;
        }
        JSONArray rows = dlJson.optJSONArray("data");
        JSONObject row = rows == null || rows.length() == 0 ? null : rows.optJSONObject(0);
        if (row == null) return null;
        long actualSize = row.optLong("size", 0L);
        if (spec.expectedSize > 0L && actualSize > 0L && actualSize != spec.expectedSize) {
            AppLog.i("CloudPlayback", "Quark share rejected: different size");
            return null;
        }
        String address = row.optString("download_url", "").trim();
        String fileNameLower = row.optString("file_name", "").trim().toLowerCase(Locale.ROOT);
        boolean usedTranscoded = false;
        if (address.isEmpty()) {
            address = fetchQuarkTranscodedFmp4Url(ownedFid, cookies, downloadUa);
            if (!guard.isCurrent()) return null;
            usedTranscoded = !address.isEmpty();
        }
        if (address.isEmpty()) return null;
        String validatedAddress = normalizeQuarkMediaAddress(address);
        if (validatedAddress == null) return null;
        Map<String, String> media = buildQuarkMediaHeaders(validatedAddress, cookies, downloadUa);
        boolean isDiscImage = false;
        if (!usedTranscoded && fileNameLower.endsWith(".iso")) {
            MediaProbeResult headerProbe =
                    probeMediaRangeWithStatus(validatedAddress, media, 0L, 256);
            if (!guard.isCurrent()) return null;
            if (headerProbe.httpCode == 412 && !refreshedFor412) {
                refreshedFor412 = true;
                AppLog.i(
                        "CloudPlayback",
                        "Quark share .iso CDN returned HTTP 412; refreshing __puus and re-fetching download URL");
                refreshQuarkPuus(cookies, guard);
                if (!guard.isCurrent()) return null;
                downloadUa = QUARK_UA_V3;
                HttpRes retryDl =
                        httpRequest(
                                "POST",
                                dlUrl,
                                quarkCookieHeaders(cookies, true, downloadUa),
                                dlBody.toString(),
                                cookies);
                if (!guard.isCurrent()) return null;
                checkQuarkAuthFailure(retryDl);
                JSONObject retryJson = parseJsonSafe(retryDl.body);
                if (retryDl.code == 200
                        && retryJson != null
                        && retryJson.optInt("status", 200) == 200
                        && retryJson.optInt("code", 0) == 0) {
                    JSONArray retryRows = retryJson.optJSONArray("data");
                    JSONObject retryRow =
                            retryRows == null || retryRows.length() == 0
                                    ? null
                                    : retryRows.optJSONObject(0);
                    String retryAddr =
                            retryRow == null ? "" : retryRow.optString("download_url", "").trim();
                    String validatedRetry = normalizeQuarkMediaAddress(retryAddr);
                    if (validatedRetry != null) {
                        validatedAddress = validatedRetry;
                        media = buildQuarkMediaHeaders(validatedAddress, cookies, downloadUa);
                        headerProbe = probeMediaRangeWithStatus(validatedAddress, media, 0L, 256);
                        if (!guard.isCurrent()) return null;
                    }
                }
            }
            byte[] headerBytes = headerProbe.bytes;
            String magicHex = formatMagicPrefixHex(headerBytes, 8);
            if (headerProbe.httpCode == 412 || headerProbe.httpCode == 403) {
                if (!guard.isCurrent()) return null;
                String transcoded = fetchQuarkTranscodedFmp4Url(ownedFid, cookies, downloadUa);
                if (!guard.isCurrent()) return null;
                String validatedTranscoded =
                        transcoded.isEmpty() ? null : normalizeQuarkMediaAddress(transcoded);
                if (validatedTranscoded != null) {
                    AppLog.i(
                            "CloudPlayback",
                            "Quark share .iso CDN returned HTTP "
                                    + headerProbe.httpCode
                                    + "; switched to transcoded stream");
                    validatedAddress = validatedTranscoded;
                    media = buildQuarkMediaHeaders(validatedAddress, cookies, downloadUa);
                } else {
                    throw new PersonalCloudException(
                            "quark_download_412",
                            "夸克网盘原画下载被拒(" + headerProbe.httpCode + ")，请在「我的云盘」重新扫码登录夸克并同步，或切换其他线路",
                            false);
                }
            } else if (isPlayableContainerMagic(headerBytes, headerBytes.length)) {
                AppLog.i(
                        "CloudPlayback",
                        "Quark share .iso confirmed as disguised playable container (magic="
                                + magicHex
                                + "); streaming original quality");
            } else if (hasZeroIsoLeadIn(headerBytes)
                    && hasDiscImageVolumeDescriptors(validatedAddress, media, actualSize, guard)) {
                if (!guard.isCurrent()) return null;
                isDiscImage = true;
                AppLog.i(
                        "CloudPlayback",
                        "Quark share .iso confirmed as UDF/ISO9660 disc image (magic="
                                + magicHex
                                + "); streaming original quality for BlurayIsoProxy");
            } else {
                if (!guard.isCurrent()) return null;
                String fmp4 = fetchQuarkTranscodedFmp4Url(ownedFid, cookies, downloadUa);
                if (!guard.isCurrent()) return null;
                String validatedFmp4 = fmp4.isEmpty() ? null : normalizeQuarkMediaAddress(fmp4);
                if (validatedFmp4 != null) {
                    AppLog.i(
                            "CloudPlayback",
                            "Quark share .iso switched to transcoded fMP4 stream (magic="
                                    + magicHex
                                    + ")");
                    validatedAddress = validatedFmp4;
                    media = buildQuarkMediaHeaders(validatedAddress, cookies, downloadUa);
                } else {
                    isDiscImage = true;
                    AppLog.i(
                            "CloudPlayback",
                            "Quark share .iso has no transcoded fMP4 (magic="
                                    + magicHex
                                    + "); routing original stream through BlurayIsoProxy");
                }
            }
        }
        if (!guard.isCurrent()) return null;
        CloudMediaProxy proxy = customProxy != null ? customProxy : CloudMediaProxy.shared();
        AppLog.i("CloudPlayback", "Quark share recovered via CloudMediaProxy");
        CloudMediaProxy.Lease lease = proxy.createLease(validatedAddress, media, guard);
        lease.discImageHint = isDiscImage;
        return lease;
    }

    private String normalizeQuarkMediaAddress(String address) {
        if (address == null || address.trim().isEmpty()) return null;
        String clean = address.trim();
        java.net.URI uri;
        try {
            uri = java.net.URI.create(clean);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        boolean allowTestLoopback =
                customProxy != null && ProxyAddress.isLoopbackHost(uri.getHost());
        if (uri.getHost() == null
                || uri.getUserInfo() != null
                || (!allowTestLoopback
                        && uri.getPort() != -1
                        && uri.getPort() != 443
                        && uri.getPort() != 80)) {
            AppLog.i("CloudPlayback", "Quark share rejected: invalid media address");
            return null;
        }
        if (!allowTestLoopback && "http".equalsIgnoreCase(uri.getScheme())) {
            clean = "https" + clean.substring(clean.indexOf(':'));
        } else if (!"https".equalsIgnoreCase(uri.getScheme()) && !allowTestLoopback) {
            AppLog.i("CloudPlayback", "Quark share rejected: unsupported media scheme");
            return null;
        }
        return clean;
    }

    private Map<String, String> buildQuarkMediaHeaders(
            String address, Map<String, String> cookies, String userAgent) {
        Map<String, String> media = new LinkedHashMap<>();
        media.put("User-Agent", userAgent == null || userAgent.isEmpty() ? QUARK_UA : userAgent);
        media.put("Referer", endpoints.quarkReferer);
        media.put("Origin", quarkOrigin());
        try {
            java.net.URI uri = java.net.URI.create(address);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean allowTestLoopback = customProxy != null && ProxyAddress.isLoopbackHost(host);
            if (host.endsWith(".quark.cn") || allowTestLoopback) {
                String effectiveCookie = NetdiskAuthService.formatCookieMap(cookies);
                if (!effectiveCookie.isEmpty()) {
                    media.put("Cookie", effectiveCookie);
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        return media;
    }

    /**
     * Pure-JVM container magic-byte sniffer distinguishing disguised MKV/MP4/TS/AVI/FLV/MPEG-PS
     * videos renamed to {@code .iso} from real zero-padded ISO9660/UDF disc images.
     */
    static boolean isPlayableContainerMagic(byte[] header, int len) {
        if (header == null || len < 4) return false;
        int b0 = header[0] & 0xFF;
        int b1 = header[1] & 0xFF;
        int b2 = header[2] & 0xFF;
        int b3 = header[3] & 0xFF;
        // Matroska / MKV / WebM (EBML)
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return true;
        // MP4 / MOV / M4V ISO Base Media boxes (ftyp / moov / mdat / wide / free)
        if (len >= 8) {
            int f0 = header[4] & 0xFF;
            int f1 = header[5] & 0xFF;
            int f2 = header[6] & 0xFF;
            int f3 = header[7] & 0xFF;
            if ((f0 == 'f' && f1 == 't' && f2 == 'y' && f3 == 'p')
                    || (f0 == 'm' && f1 == 'o' && f2 == 'o' && f3 == 'v')
                    || (f0 == 'm' && f1 == 'd' && f2 == 'a' && f3 == 't')
                    || (f0 == 'w' && f1 == 'i' && f2 == 'd' && f3 == 'e')
                    || (f0 == 'f' && f1 == 'r' && f2 == 'e' && f3 == 'e')) {
                return true;
            }
        }
        // AVI / RIFF
        if (b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F') return true;
        // FLV
        if (b0 == 'F' && b1 == 'L' && b2 == 'V') return true;
        // Ogg
        if (b0 == 'O' && b1 == 'g' && b2 == 'g' && b3 == 'S') return true;
        // ASF / WMV
        if (b0 == 0x30 && b1 == 0x26 && b2 == 0xB2 && b3 == 0x75) return true;
        // MPEG-PS / elementary stream pack header
        if (b0 == 0x00 && b1 == 0x00 && b2 == 0x01 && (b3 == 0xBA || b3 == 0xB3)) return true;
        // MPEG-TS (188-byte packet sync 0x47) or BDAV M2TS (192-byte packet sync at +4 and +196)
        if (b0 == 0x47 && (len < 189 || (header[188] & 0xFF) == 0x47)) return true;
        if (len >= 197 && (header[4] & 0xFF) == 0x47 && (header[196] & 0xFF) == 0x47) {
            return true;
        }
        return false;
    }

    private static String formatMagicPrefixHex(byte[] buf, int maxBytes) {
        if (buf == null || buf.length == 0) return "none";
        int n = Math.min(buf.length, maxBytes);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.ROOT, "%02x", buf[i] & 0xFF));
        }
        return sb.toString();
    }

    private static boolean hasZeroIsoLeadIn(byte[] header) {
        if (header == null || header.length < 16) return false;
        for (int i = 0; i < 16; i++) {
            if (header[i] != 0) return false;
        }
        return true;
    }

    private boolean hasDiscImageVolumeDescriptors(
            String mediaUrl, Map<String, String> mediaHeaders, long fileSize) {
        return hasDiscImageVolumeDescriptors(mediaUrl, mediaHeaders, fileSize, null);
    }

    private boolean hasDiscImageVolumeDescriptors(
            String mediaUrl,
            Map<String, String> mediaHeaders,
            long fileSize,
            CloudMediaProxy.AccessGuard guard) {
        if (guard != null && !guard.isCurrent()) return false;
        byte[] avdp = probeMediaRangeBytes(mediaUrl, mediaHeaders, 256L * 2048L, 32);
        if (guard != null && !guard.isCurrent()) return false;
        if (avdp.length >= 2 && BlurayIsoProxy.IsoFilesystem.u16LE(avdp, 0) == 2) {
            return true;
        }
        byte[] pvd = probeMediaRangeBytes(mediaUrl, mediaHeaders, 16L * 2048L, 16);
        if (guard != null && !guard.isCurrent()) return false;
        if (BlurayIsoProxy.hasIsoMagicAtSector16(pvd)) {
            return true;
        }
        if (fileSize >= 258L * 2048L) {
            long totalSectors = fileSize / 2048L;
            long[] tailCandidates = new long[] {totalSectors - 257L, totalSectors - 1L};
            for (long sec : tailCandidates) {
                if (sec <= 256L) continue;
                if (guard != null && !guard.isCurrent()) return false;
                byte[] tailAvdp = probeMediaRangeBytes(mediaUrl, mediaHeaders, sec * 2048L, 32);
                if (guard != null && !guard.isCurrent()) return false;
                if (tailAvdp.length >= 2 && BlurayIsoProxy.IsoFilesystem.u16LE(tailAvdp, 0) == 2) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class MediaProbeResult {
        final byte[] bytes;
        final int httpCode;

        final long resourceSize;

        MediaProbeResult(byte[] bytes, int httpCode) {
            this(bytes, httpCode, null);
        }

        MediaProbeResult(byte[] bytes, int httpCode, String contentRange) {
            long size = -1;
            if (contentRange != null && contentRange.startsWith("bytes 0-")) {
                try {
                    size =
                            Long.parseLong(
                                    contentRange.substring(contentRange.lastIndexOf('/') + 1));
                } catch (NumberFormatException ignored) {
                }
            }
            this.resourceSize = size;
            this.bytes = bytes == null ? new byte[0] : bytes;
            this.httpCode = httpCode;
        }
    }

    private byte[] probeMediaRangeBytes(
            String mediaUrl, Map<String, String> mediaHeaders, long offset, int length) {
        return probeMediaRangeWithStatus(mediaUrl, mediaHeaders, offset, length).bytes;
    }

    private MediaProbeResult probeMediaRangeWithStatus(
            String mediaUrl, Map<String, String> mediaHeaders, long offset, int length) {
        if (offset < 0L || length <= 0 || mediaUrl == null || mediaUrl.trim().isEmpty()) {
            return new MediaProbeResult(new byte[0], -1);
        }
        String current = ProxyAddress.normalizeMediaHttpUrl(mediaUrl.trim());
        java.net.URI originUri;
        try {
            originUri = new URL(current).toURI();
        } catch (Exception invalid) {
            return new MediaProbeResult(new byte[0], -1);
        }
        boolean allowTestLoopback =
                customProxy != null && ProxyAddress.isLoopbackHost(originUri.getHost());
        boolean crossedOrigin = false;
        boolean leftVendorCloud = false;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(current);
                java.net.URI hopUri = url.toURI();
                String scheme =
                        hopUri.getScheme() == null
                                ? ""
                                : hopUri.getScheme().toLowerCase(Locale.ROOT);
                if ((!"http".equals(scheme) && !"https".equals(scheme))
                        || hopUri.getHost() == null
                        || hopUri.getHost().isEmpty()
                        || hopUri.getUserInfo() != null) {
                    return new MediaProbeResult(new byte[0], -1);
                }
                String host = hopUri.getHost().toLowerCase(Locale.ROOT);
                boolean targetIsTestLoopback =
                        allowTestLoopback && ProxyAddress.isLoopbackHost(host);
                if (!targetIsTestLoopback
                        && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(host)) {
                    return new MediaProbeResult(new byte[0], -1);
                }
                boolean sameOrigin =
                        !crossedOrigin && CloudMediaProxy.isSameOrigin(originUri, hopUri);
                if (!sameOrigin) {
                    crossedOrigin = true;
                }
                boolean isHttps = "https".equals(scheme);
                if (!targetIsTestLoopback
                        && (!isHttps
                                || !host.endsWith(".quark.cn")
                                || (hopUri.getPort() != -1 && hopUri.getPort() != 443))) {
                    leftVendorCloud = true;
                }
                boolean allowFullCookie =
                        targetIsTestLoopback
                                || (sameOrigin
                                        && isHttps
                                        && (host.endsWith(".quark.cn")
                                                || (host.endsWith(".uc.cn")
                                                        && mediaHeaders != null
                                                        && (endpoints.ucOrigin + "/")
                                                                .equals(
                                                                        mediaHeaders.get(
                                                                                "Referer")))));
                boolean allowScopedVendorCookie =
                        !allowFullCookie
                                && !leftVendorCloud
                                && isHttps
                                && host.endsWith(".quark.cn");
                conn = ProxyAddress.openHttpConnection(url);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(4000);
                conn.setRequestMethod("GET");
                if (mediaHeaders != null) {
                    for (Map.Entry<String, String> entry : mediaHeaders.entrySet()) {
                        String k = entry.getKey();
                        String v = entry.getValue();
                        if (k == null || v == null || k.isEmpty() || v.isEmpty()) continue;
                        if (CloudMediaProxy.isSensitiveHeader(k)) {
                            if ("cookie".equalsIgnoreCase(k)) {
                                if (allowFullCookie) {
                                    conn.setRequestProperty(k, v);
                                } else if (allowScopedVendorCookie) {
                                    String scoped =
                                            CloudMediaProxy.filterVendorRedirectCookie(hopUri, v);
                                    if (!scoped.isEmpty()) {
                                        conn.setRequestProperty(k, scoped);
                                    }
                                }
                            } else if (sameOrigin && (isHttps || targetIsTestLoopback)) {
                                conn.setRequestProperty(k, v);
                            }
                            continue;
                        }
                        conn.setRequestProperty(k, v);
                    }
                }
                conn.setRequestProperty("Range", "bytes=" + offset + "-" + (offset + length - 1L));
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        return new MediaProbeResult(new byte[0], code);
                    }
                    String nextStr =
                            ProxyAddress.normalizeMediaHttpUrl(new URL(url, loc.trim()).toString());
                    java.net.URI nextUri = java.net.URI.create(nextStr);
                    String nextScheme =
                            nextUri.getScheme() == null
                                    ? ""
                                    : nextUri.getScheme().toLowerCase(Locale.ROOT);
                    if ((!"http".equals(nextScheme) && !"https".equals(nextScheme))
                            || nextUri.getHost() == null
                            || nextUri.getHost().isEmpty()
                            || nextUri.getUserInfo() != null) {
                        return new MediaProbeResult(new byte[0], -1);
                    }
                    boolean nextIsTestLoopback =
                            allowTestLoopback
                                    && targetIsTestLoopback
                                    && ProxyAddress.isLoopbackHost(nextUri.getHost());
                    if (!nextIsTestLoopback
                            && BlurayIsoProxy.HttpRangeIsoReader.isPrivateOrLoopbackHost(
                                    nextUri.getHost())) {
                        return new MediaProbeResult(new byte[0], -1);
                    }
                    current = nextStr;
                    continue;
                }
                if (code != 200 && code != 206) {
                    return new MediaProbeResult(new byte[0], code);
                }
                if (code == 200 && offset > 0L) {
                    return new MediaProbeResult(new byte[0], code);
                }
                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[length];
                    int total = 0;
                    while (total < buf.length) {
                        int r = in.read(buf, total, buf.length - total);
                        if (r < 0) break;
                        total += r;
                    }
                    if (total == buf.length)
                        return new MediaProbeResult(
                                buf, code, conn.getHeaderField("Content-Range"));
                    byte[] trimmed = new byte[total];
                    System.arraycopy(buf, 0, trimmed, 0, total);
                    return new MediaProbeResult(
                            trimmed, code, conn.getHeaderField("Content-Range"));
                }
            } catch (Exception ignored) {
                return new MediaProbeResult(new byte[0], -1);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return new MediaProbeResult(new byte[0], -1);
    }

    private String fetchQuarkTranscodedFmp4Url(
            String fid, Map<String, String> cookies, String userAgent) {
        if (fid == null || fid.isEmpty()) return "";
        try {
            String playApi = endpoints.quarkDriveBase + "/1/clouddrive/file/v2/play?pr=ucpro&fr=pc";
            JSONObject playBody =
                    new JSONObject()
                            .put("fid", fid)
                            .put("resolutions", "4k,2k,super,high,normal,low")
                            .put("supports", "fmp4,m3u8");
            HttpRes pRes =
                    httpRequest(
                            "POST",
                            playApi,
                            quarkCookieHeaders(cookies, true, userAgent),
                            playBody.toString(),
                            cookies);
            checkQuarkAuthFailure(pRes);
            JSONObject pJson = parseJsonSafe(pRes.body);
            JSONObject pData = pJson != null ? pJson.optJSONObject("data") : null;
            JSONArray vList = pData != null ? pData.optJSONArray("video_list") : null;
            if (vList == null) return "";
            String bestUrl = "";
            int bestScore = -1;
            for (int i = 0; i < vList.length(); i++) {
                JSONObject v = vList.optJSONObject(i);
                if (v == null || !v.optBoolean("available", true)) continue;
                JSONObject vi = v.optJSONObject("video_info");
                if (vi == null || !vi.optBoolean("available", true)) continue;
                String u = vi.optString("url", "").trim();
                if (u.isEmpty()) continue;
                String res = v.optString("resolution", "").trim().toLowerCase(Locale.ROOT);
                int rank =
                        "4k".equals(res)
                                ? 6
                                : "2k".equals(res)
                                        ? 5
                                        : "super".equals(res)
                                                ? 4
                                                : "high".equals(res)
                                                        ? 3
                                                        : "normal".equals(res) ? 2 : 1;
                boolean isM3u8 = u.toLowerCase(Locale.ROOT).contains(".m3u8");
                int score = rank * 2 + (isM3u8 ? 0 : 1);
                if (score > bestScore) {
                    bestScore = score;
                    bestUrl = u;
                }
            }
            return bestUrl;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static Map<String, String> ucMediaHeaders(String address, Map<String, String> headers) {
        Map<String, String> scoped = new LinkedHashMap<>(headers);
        scoped.remove("Cookie");
        try {
            java.net.URI dest = java.net.URI.create(address);
            if ("https".equalsIgnoreCase(dest.getScheme())
                    && dest.getHost() != null
                    && dest.getHost().toLowerCase(Locale.ROOT).endsWith(".uc.cn")
                    && dest.getUserInfo() == null
                    && dest.getPort() == -1
                    && headers.containsKey("Cookie")) scoped.put("Cookie", headers.get("Cookie"));
        } catch (IllegalArgumentException ignored) {
        }
        return scoped;
    }

    private static int nominalWidth(String res) {
        if ("4k".equalsIgnoreCase(res)) return 3840;
        if ("2k".equalsIgnoreCase(res)) return 2560;
        if ("super".equalsIgnoreCase(res)) return 1920;
        if ("high".equalsIgnoreCase(res)) return 1280;
        if ("normal".equalsIgnoreCase(res)) return 854;
        if ("low".equalsIgnoreCase(res)) return 480;
        return 0;
    }

    // UC distinguishes a prepared rendition ("available") from a playable one
    // ("accessable" in the web response). A listed tier alone grants no access.
    private static boolean ucCanPlay(JSONObject row) {
        return row != null
                && row.optBoolean("accessable", true)
                && row.optBoolean("accessible", true)
                && row.optBoolean("available", true)
                && !ucPlaceholder(row);
    }

    // The service may list the smallest encode first. Keep verified originals ahead of
    // transcodes, and prefer actual dimensions over nominal tiers for cropped video.
    static void appendTranscodes(
            List<PlayVariant> variants, JSONArray list, Map<String, String> headers, boolean uc) {
        if (list == null) return;
        java.util.TreeMap<Long, PlayVariant> sorted =
                new java.util.TreeMap<>(Collections.reverseOrder());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (PlayVariant existing : variants) seen.add(existing.url);
        for (int i = 0; i < list.length(); i++) {
            JSONObject v = list.optJSONObject(i);
            JSONObject vi = v == null ? null : v.optJSONObject("video_info");
            if (vi == null
                    || !v.optBoolean("available", true)
                    || !vi.optBoolean("available", true)
                    || (uc && (!ucCanPlay(vi) || !ucCanPlay(v)))) continue;
            String url = vi.optString("url", "").trim();
            if (!(url.startsWith("https://") || url.startsWith("http://")) || !seen.add(url))
                continue;
            String tier = v.optString("resolution", "").trim();
            int width = vi.optInt("width", v.optInt("width"));
            int height = vi.optInt("height", v.optInt("height"));
            int nominal = nominalWidth(tier);
            int edge = Math.max(width, height);
            if (width <= 0 || height <= 0)
                edge = width > 0 ? width : height > 0 ? height * 16 / 9 : nominal;
            int rate =
                    Math.max(0, Math.min(100000000, vi.optInt("bitrate", vi.optInt("bit_rate"))));
            long score = 100000001L * edge + rate;
            if (uc)
                AppLog.i(
                        "CloudPlayback",
                        "UC stream tier="
                                + nominal
                                + " dimensions="
                                + width
                                + "x"
                                + height
                                + " bitrate="
                                + rate);
            String label =
                    width > 0 && height > 0 ? width + "×" + height : formatQuarkResLabel(tier);
            Map<String, String> scoped = uc ? ucMediaHeaders(url, headers) : headers;
            if (uc && v.optBoolean("_multiEnd"))
                scoped = Collections.singletonMap("User-Agent", NetdiskAuthService.UC_TV_UA);
            if (!sorted.containsKey(score))
                sorted.put(score, new PlayVariant(label, url, scoped, false));
        }
        variants.addAll(sorted.values());
    }

    private static String formatQuarkResLabel(String res) {
        if ("4k".equalsIgnoreCase(res)) return "4K";
        if ("2k".equalsIgnoreCase(res)) return "2K";
        if ("super".equalsIgnoreCase(res)) return "超清 1080P";
        if ("high".equalsIgnoreCase(res)) return "高清 720P";
        if ("low".equalsIgnoreCase(res)) return "标清";
        return res == null || res.isEmpty() ? "流畅" : res.toUpperCase(Locale.ROOT);
    }

    private String quarkOrigin() {
        String ref = endpoints.quarkReferer == null ? "" : endpoints.quarkReferer.trim();
        while (ref.endsWith("/")) {
            ref = ref.substring(0, ref.length() - 1);
        }
        return ref.isEmpty() ? "https://pan.quark.cn" : ref;
    }

    Map<String, String> quarkHeaders(String cookie) {
        return quarkHeaders(cookie, QUARK_UA);
    }

    private Map<String, String> quarkHeaders(String cookie, String userAgent) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("User-Agent", userAgent == null || userAgent.isEmpty() ? QUARK_UA : userAgent);
        h.put("Referer", endpoints.quarkReferer);
        h.put("Origin", quarkOrigin());
        h.put("Accept", "application/json");
        return h;
    }

    // =========================================================================
    // 2. UC
    // =========================================================================

    private synchronized void prepareUcSession(String credential) throws IOException {
        if (!credential.equals(ucSession.sourceCredential)) {
            ucSession.sourceCredential = credential;
            ucSession.cookies.clear();
            ucSession.ownerId = "";
            ucSession.warmed = false;
            Map<String, String> parsed = NetdiskStore.parseCookieMap(credential);
            // If __pus is present, strip stale __puus so /config refreshes it cleanly (iOS parity).
            boolean hasPus = !NetdiskStore.cookieValueIgnoreCase(parsed, "__pus").isEmpty();
            for (Map.Entry<String, String> e : parsed.entrySet()) {
                if (hasPus && "__puus".equalsIgnoreCase(e.getKey())) continue;
                ucSession.cookies.put(e.getKey(), e.getValue());
            }
        }
        if (ucSession.warmed) return;
        String url = endpoints.ucApiBase + "/1/clouddrive/config?pr=UCBrowser&fr=pc";
        HttpRes res = httpRequest("GET", url, ucHeaders(), null, ucSession.cookies);
        checkUcAuthError(res.code, parseJsonSafe(res.body));
        JSONObject obj = parseJsonSafe(res.body);
        if (obj != null) {
            JSONObject data = obj.optJSONObject("data");
            String uid = data != null ? data.optString("uid", "").trim() : "";
            if (uid.isEmpty() && data != null) uid = data.optString("member_id", "").trim();
            if (!uid.isEmpty()) {
                ucSession.ownerId = "uc:uid:" + uid;
                NetdiskStore.recordVerifiedOwner(
                        store, NetdiskStore.DRIVE_UC, ucSession.ownerId, credential);
            }
        }
        ucSession.warmed = true;
    }

    String refreshedUcCookie(String granted) throws IOException {
        if (granted == null || !granted.equals(requireCredential(NetdiskStore.DRIVE_UC))) return "";
        prepareUcSession(granted);
        if (!granted.equals(requireCredential(NetdiskStore.DRIVE_UC))) return "";
        return NetdiskAuthService.formatCookieMap(ucSession.cookies);
    }

    private Map<String, String> ucHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
        h.put("User-Agent", UC_UA);
        h.put("Referer", endpoints.ucOrigin + "/");
        h.put("Origin", endpoints.ucOrigin);
        h.put("Accept", "application/json");
        return h;
    }

    /** Resolve the exact file selected by the source using the user's existing UC share access. */
    CloudMediaProxy.Lease openUcShare(
            JSONObject item, String granted, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        String fid = item.optString("fid"), share = item.optString("sId");
        String shareToken = item.optString("sToken"), fileToken = item.optString("share_fid_token");
        if (fid.isEmpty()
                || share.isEmpty()
                || !guard.isCurrent()
                || refreshedUcCookie(granted).isEmpty()) return null;
        PersonalCloudException originalFailure = null;
        if (!shareToken.isEmpty() && !fileToken.isEmpty()) {
            try {
                CloudMediaProxy.Lease lease =
                        downloadUcShare(
                                fid, share, shareToken, fileToken, item.optLong("size"), guard);
                if (lease != null) return lease;
                // A stale share token can produce a non-success response without a login error.
                // Renew once below, keeping the exact folder, file ID and size checks.
            } catch (PersonalCloudException failure) {
                if (!"uc_share_placeholder".equals(failure.code)) throw failure;
                originalFailure = failure;
            }
        }
        JSONObject file = refreshUcFile(item, guard);
        if (file != null) {
            String renewed = file.optString("sToken");
            String nextToken = file.optString("share_fid_token");
            for (String client : new String[] {"h5", "pc"}) {
                CloudMediaProxy.Lease playback =
                        previewUcShare(
                                fid,
                                share,
                                renewed,
                                nextToken,
                                file.optLong("size"),
                                guard,
                                client);
                if (playback != null) return playback;
            }
            if (!renewed.equals(shareToken) || !nextToken.equals(fileToken)) {
                try {
                    CloudMediaProxy.Lease retried =
                            downloadUcShare(
                                    fid, share, renewed, nextToken, file.optLong("size"), guard);
                    if (retried != null) return retried;
                } catch (PersonalCloudException failure) {
                    if (!"uc_share_placeholder".equals(failure.code)) throw failure;
                    originalFailure = failure;
                }
            }
            if (originalFailure != null) {
                originalFailure.ucFileName = file.optString("file_name");
                originalFailure.ucFileSize = file.optLong("size");
            }
        }
        if (originalFailure != null) throw originalFailure;
        return null;
    }

    private JSONObject refreshUcFile(JSONObject item, CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        String fid = item.optString("fid"), share = item.optString("sId");
        if (fid.isEmpty() || share.isEmpty() || !guard.isCurrent()) return null;
        String base = endpoints.ucApiBase + "/1/clouddrive/share/sharepage/";
        String query = "?pr=UCBrowser&fr=pc";
        Map<String, String> headers = ucHeaders();
        headers.put("Content-Type", "application/json");
        JSONObject body =
                new JSONObject().put("pwd_id", share).put("passcode", item.optString("passcode"));
        JSONObject tokenData =
                ucShareData(
                        httpRequest(
                                "POST",
                                base + "token" + query,
                                headers,
                                body.toString(),
                                ucSession.cookies));
        String renewed = tokenData == null ? "" : tokenData.optString("stoken");
        String parent = item.optString("pdir_fid", "0");
        // Stay in the selected episode's folder. Never substitute a same-named file.
        for (int page = 1; !renewed.isEmpty() && page <= 3 && guard.isCurrent(); page++) {
            String url =
                    base
                            + "detail"
                            + query
                            + "&pwd_id="
                            + urlEncode(share)
                            + "&stoken="
                            + urlEncode(renewed)
                            + "&pdir_fid="
                            + urlEncode(parent.isEmpty() ? "0" : parent)
                            + "&_size=100&_page="
                            + page;
            JSONObject folder =
                    ucShareData(httpRequest("GET", url, ucHeaders(), null, ucSession.cookies));
            JSONArray files = folder == null ? null : folder.optJSONArray("list");
            if (files == null) break;
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.optJSONObject(i);
                if (file == null || !fid.equals(file.optString("fid"))) continue;
                long expected = item.optLong("size"), actual = file.optLong("size");
                String nextToken = file.optString("share_fid_token");
                if (nextToken.isEmpty()
                        || file.optBoolean("dir")
                        || file.optInt("file_type", 1) == 0
                        || (expected > 0 && actual != expected)) return null;
                AppLog.i("CloudPlayback", "UC refreshed selected share file");
                return file.put("sToken", renewed);
            }
            if (files.length() < 100) break;
        }
        return null;
    }

    private static final Object UC_SAVE_LOCK = new Object();

    static boolean matchesUcTransfer(JSONObject file, String name, long size) {
        return file != null
                && size > 0
                && size == file.optLong("size")
                && name != null
                && name.equals(file.optString("file_name"))
                && !file.optBoolean("dir")
                && file.optInt("file_type", 1) != 0
                && isVideoFileName(name);
    }

    private String ucTransferKey(JSONObject item, long size) {
        String owner = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_UC);
        return "uc_saved_"
                + NetdiskStore.sha256Hex(
                        new JSONArray()
                                .put(owner)
                                .put(item.optString("sId"))
                                .put(item.optString("fid"))
                                .put(size)
                                .toString());
    }

    boolean hasUcDestination(JSONObject item, long size) {
        return !store.getString(ucTransferKey(item, size), "").isEmpty();
    }

    // Only called after explicit approval. An uncertain write is reconciled by listing the
    // recorded destination on retry. A replay never grants new cleanup authority.
    ResolvedMedia openUcDestination(
            JSONObject item,
            String name,
            long size,
            String granted,
            CloudMediaProxy.AccessGuard guard,
            boolean allowSave)
            throws IOException, org.json.JSONException {
        synchronized (UC_SAVE_LOCK) {
            if (!guard.isCurrent() || refreshedUcCookie(granted).isEmpty()) return null;
            String owner = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_UC);
            if (owner.isEmpty()) return null;
            String key = ucTransferKey(item, size);
            String folder = store.getString(key, "");
            String base = endpoints.ucApiBase + "/1/clouddrive/";
            String query = "?pr=UCBrowser&fr=pc";
            String owned = store.getString(key + "_file", "");
            boolean createdHere = folder.isEmpty();
            if (folder.isEmpty()) {
                if (!allowSave) return null;
                JSONObject file = refreshUcFile(item, guard);
                if (!matchesUcTransfer(file, name, size) || !guard.isCurrent()) return null;
                String folderName =
                        "MarcoMovie-" + java.util.UUID.randomUUID().toString().substring(0, 12);
                JSONObject mkdir =
                        new JSONObject()
                                .put("pdir_fid", "0")
                                .put("file_name", folderName)
                                .put("dir_path", "")
                                .put("dir_init_lock", false);
                JSONObject created =
                        ucShareData(
                                quarkOrUcJsonPost(
                                        true,
                                        base + "file" + query,
                                        mkdir.toString(),
                                        ucSession.cookies));
                folder = created == null ? "" : created.optString("fid", "");
                if (folder.isEmpty() || "0".equals(folder) || !guard.isCurrent()) return null;
                JSONObject body =
                        new JSONObject()
                                .put("fid_list", new JSONArray().put(item.getString("fid")))
                                .put(
                                        "fid_token_list",
                                        new JSONArray().put(file.getString("share_fid_token")))
                                .put("to_pdir_fid", folder)
                                .put("pwd_id", item.getString("sId"))
                                .put("stoken", file.getString("sToken"))
                                .put(
                                        "pdir_fid",
                                        item.optString("pdir_fid").isEmpty()
                                                ? "0"
                                                : item.optString("pdir_fid"))
                                .put("scene", "link");
                if (!guard.isCurrent()) return null;
                store.putString(key, folder);
                HttpRes response =
                        quarkOrUcJsonPost(
                                true,
                                base + "share/sharepage/save" + query,
                                body.toString(),
                                ucSession.cookies);
                JSONObject data = ucShareData(response);
                JSONObject status = parseJsonSafe(response.body);
                AppLog.i(
                        "CloudPlayback",
                        "UC save HTTP "
                                + response.code
                                + " code "
                                + (status == null ? -1 : status.optInt("code")));
                String task = data == null ? "" : data.optString("task_id");
                for (int i = 0; !task.isEmpty() && guard.isCurrent() && i < 15; i++) {
                    try {
                        Thread.sleep(350);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    data =
                            ucShareData(
                                    httpRequest(
                                            "GET",
                                            base
                                                    + "task"
                                                    + query
                                                    + "&task_id="
                                                    + urlEncode(task)
                                                    + "&retry_index="
                                                    + i,
                                            ucHeaders(),
                                            null,
                                            ucSession.cookies));
                    if (data == null || data.optInt("status") >= 2) break;
                }
                owned = extractSavedQuarkFid(data);
                if (!owned.isEmpty()) store.putString(key + "_file", owned);
            }
            if (!guard.isCurrent()) return null;
            FolderPage page = listUc(folder, 1);
            if (page.hasMore || page.items.size() != 1 || !owner.equals(page.accountId))
                return null;
            CloudItem saved = page.items.get(0);
            if (saved.directory
                    || !name.equals(saved.name)
                    || saved.sizeBytes != size
                    || (!owned.isEmpty() && !owned.equals(saved.fid))
                    || !guard.isCurrent()) return null;
            store.putString(key + "_file", saved.fid);
            AppLog.i("CloudPlayback", "UC saved file verified, bytes=" + size);
            ResolvedMedia media = resolveUc(saved);
            if (createdHere
                    && media != null
                    && !owned.isEmpty()
                    && owned.equals(saved.fid)
                    && !owned.equals(item.optString("fid"))) {
                media.newTransfer = new TransferReceipt(key, folder, saved, granted);
            }
            return media;
        }
    }

    private static JSONObject ucShareData(HttpRes response) {
        JSONObject json = parseJsonSafe(response.body);
        return response.code == 200
                        && json != null
                        && json.optInt("status", 200) == 200
                        && json.optInt("code", 0) == 0
                ? json.optJSONObject("data")
                : null;
    }

    // Use only the current user's share playback grant. A preview must identify the
    // complete selected resource before it can replace a transfer or a saved copy.
    private CloudMediaProxy.Lease previewUcShare(
            String fid,
            String share,
            String token,
            String fileToken,
            long size,
            CloudMediaProxy.AccessGuard guard,
            String client) {
        if (size <= 0 || token.isEmpty() || fileToken.isEmpty() || !guard.isCurrent()) return null;
        try {
            String api =
                    endpoints.ucApiBase
                            + "/1/clouddrive/share/sharepage/video_preview?pr=UCBrowser&fr="
                            + client
                            + "&pwd_id="
                            + urlEncode(share)
                            + "&fid="
                            + urlEncode(fid)
                            + "&stoken="
                            + urlEncode(token)
                            + "&fid_token="
                            + urlEncode(fileToken);
            HttpRes response =
                    httpRequest(
                            "GET", api, ucHeaders(), null, new LinkedHashMap<>(ucSession.cookies));
            JSONObject data = ucShareData(response);
            JSONObject info = data == null ? null : data.optJSONObject("play_info");
            AppLog.i(
                    "CloudPlayback",
                    "UC preview "
                            + client
                            + " HTTP="
                            + response.code
                            + " bytes="
                            + (info == null ? -1 : info.optLong("size"))
                            + " duration="
                            + (info == null ? 0 : info.optLong("duration")));
            if (!ucCanPlay(info)
                    || !guard.isCurrent()
                    || !fid.equals(info.optString("fid", fid))
                    || (info.optLong("size") > 0 && info.optLong("size") != size)) return null;
            String address = ucOriginalAddress(info.optString("url"), customProxy != null);
            if (address.isEmpty()) return null;
            Map<String, String> headers = ucHeaders();
            headers.remove("Cookie");
            headers.remove("Accept");
            MediaProbeResult probe = probeMediaRangeWithStatus(address, headers, 0, 256);
            AppLog.i(
                    "CloudPlayback",
                    "UC preview range=" + probe.httpCode + " bytes=" + probe.resourceSize);
            if (probe.httpCode != 206
                    || probe.resourceSize != size
                    || probe.bytes.length < 32
                    || !guard.isCurrent()) return null;
            CloudMediaProxy proxy = customProxy == null ? CloudMediaProxy.shared() : customProxy;
            return proxy.createLease(address, headers, guard);
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private CloudMediaProxy.Lease downloadUcShare(
            String fid,
            String share,
            String shareToken,
            String fileToken,
            long expected,
            CloudMediaProxy.AccessGuard guard)
            throws IOException, org.json.JSONException {
        JSONObject body =
                new JSONObject()
                        .put("fids", new JSONArray().put(fid))
                        .put("pwd_id", share)
                        .put("stoken", shareToken)
                        .put("fids_token", new JSONArray().put(fileToken));
        Map<String, String> headers = ucHeaders();
        headers.put("Content-Type", "application/json");
        if (!guard.isCurrent()) return null;
        HttpRes response =
                httpRequest(
                        "POST",
                        endpoints.ucApiBase
                                + "/1/clouddrive/file/download?entry=ft&fr=pc&pr=UCBrowser",
                        headers,
                        body.toString(),
                        ucSession.cookies);
        JSONObject result = parseJsonSafe(response.body);
        int code = result == null ? -1 : result.optInt("code", 0);
        AppLog.i("CloudPlayback", "UC share response HTTP " + response.code + " code " + code);
        if (response.code != 200
                || code != 0
                || result == null
                || result.optInt("status", 200) != 200) return rejectUcShare("provider status");
        JSONArray rows = result.optJSONArray("data");
        JSONObject row = rows == null || rows.length() != 1 ? null : rows.optJSONObject(0);
        if (row == null) return rejectUcShare("no unique file");
        if (ucPlaceholder(row) && row.optString("download_url").isEmpty())
            throw new PersonalCloudException(
                    "uc_share_placeholder", "UC 网盘返回了占位文件，未提供所选视频。", false);
        String returnedFid = row.isNull("fid") ? "" : row.optString("fid");
        if (!returnedFid.isEmpty() && !fid.equals(returnedFid))
            return rejectUcShare("different file");
        long actual = row.optLong("size");
        if (actual > 0 && expected > 0 && actual != expected)
            return rejectUcShare("different size");
        if (returnedFid.isEmpty() && !(actual > 0 && actual == expected))
            return rejectUcShare("unidentified file");
        String address = ucOriginalAddress(row);
        if (address.isEmpty() || !guard.isCurrent()) return null;
        // A valid file ID and advertised size do not prove the CDN returned the file.
        // This also covers new substitute clips with an unfamiliar checksum.
        long size = expected > 0 ? expected : actual;
        if (size <= 0) return null;
        if (!verifiedUcOriginal(row, size))
            throw new PersonalCloudException("uc_share_placeholder", "UC 网盘未提供可验证的原文件。", false);
        if (!guard.isCurrent()) return null;
        CloudMediaProxy proxy = customProxy == null ? CloudMediaProxy.shared() : customProxy;
        return proxy.createLease(address, ucMediaHeaders(address, ucHeaders()), guard);
    }

    private static CloudMediaProxy.Lease rejectUcShare(String reason) {
        AppLog.i("CloudPlayback", "UC share rejected: " + reason);
        return null;
    }

    private void checkUcAuthError(int httpCode, JSONObject json) throws PersonalCloudException {
        if (httpCode == 401 || httpCode == 403) {
            ucSession.warmed = false;
            throw new PersonalCloudException("auth_expired", "UC 网盘登录已过期，请重新授权", true);
        }
        if (json == null) return;
        int st = json.optInt("status", 200);
        int code = json.optInt("code", 0);
        String msg = json.optString("message", "");
        if (st == 401
                || st == 403
                || code == 31001
                || code == 40100
                || code == 41001
                || msg.contains("未登录")
                || msg.contains("登录失效")
                || msg.toLowerCase(Locale.ROOT).contains("token")) {
            ucSession.warmed = false;
            throw new PersonalCloudException("auth_expired", "UC 网盘授权已失效，请重新登录", true);
        }
    }

    private FolderPage listUc(String folderId, int page) throws IOException {
        String cred = requireCredential(NetdiskStore.DRIVE_UC);
        prepareUcSession(cred);
        int pageSize = 50;
        String url =
                endpoints.ucApiBase
                        + "/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid="
                        + urlEncode(folderId)
                        + "&_page="
                        + page
                        + "&_size="
                        + pageSize
                        + "&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,file_name:asc";
        HttpRes res = httpRequest("GET", url, ucHeaders(), null, ucSession.cookies);
        JSONObject json = parseJsonOrThrow(res, "UC 网盘");
        checkUcAuthError(res.code, json);
        if (res.code >= 400 || (json.has("status") && json.optInt("status", 200) != 200)) {
            throw new PersonalCloudException(
                    "list_failed",
                    "UC 目录读取失败：" + json.optString("message", "HTTP " + res.code),
                    false);
        }
        JSONObject data = json.optJSONObject("data");
        JSONArray list = data != null ? data.optJSONArray("list") : null;
        JSONObject meta = json.optJSONObject("metadata");
        int total = meta != null ? meta.optInt("_total", -1) : -1;
        String accountId = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_UC);
        List<CloudItem> items = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                int cat = row.optInt("category", 0);
                String name = row.optString("file_name", "").trim();
                String fid = row.optString("fid", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                if (!isDir && cat != 1 && !isVideoFileName(name)) continue;
                long size = row.optLong("size", 0L);
                String thumb = row.optString("big_thumbnail", row.optString("preview_url", ""));
                items.add(
                        new CloudItem(
                                NetdiskStore.DRIVE_UC,
                                fid,
                                name,
                                "",
                                "",
                                accountId,
                                isDir,
                                size,
                                thumb));
            }
        }
        boolean hasMore =
                total >= 0
                        ? (page * pageSize < total)
                        : (list != null && list.length() >= pageSize);
        return new FolderPage(
                NetdiskStore.DRIVE_UC, folderId, page, hasMore, "", accountId, "", items);
    }

    static boolean ucPlaceholder(JSONObject row) {
        return row != null
                && "ffc6341c056de41cf4ab95343d9c22fe".equalsIgnoreCase(row.optString("md5"));
    }

    static String ucOriginalAddress(String url, boolean allowTestLoopback) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            if (uri.getHost() == null || uri.getUserInfo() != null) return "";
            if (allowTestLoopback
                    && "127.0.0.1".equals(uri.getHost())
                    && "http".equals(uri.getScheme())) return url;
            if (uri.getPort() != -1 && uri.getPort() != 443) return "";
            if ("http".equalsIgnoreCase(uri.getScheme()))
                return "https" + url.substring(url.indexOf(':'));
            return "https".equalsIgnoreCase(uri.getScheme()) ? url : "";
        } catch (IllegalArgumentException malformed) {
            return "";
        }
    }

    private String ucOriginalAddress(JSONObject row) {
        return ucOriginalAddress(row.optString("download_url").trim(), customProxy != null);
    }

    // File metadata sometimes describes the source even when the CDN sends a short preview.
    // Check the HTTP resource itself, without trusting the advertised size alone.
    private boolean verifiedUcOriginal(JSONObject row, long expected) {
        if (expected <= 0 || (row.optLong("size") > 0 && row.optLong("size") != expected))
            return false;
        String url = ucOriginalAddress(row);
        if (url.isEmpty()) return false;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", UC_UA);
        headers.put("Referer", endpoints.ucOrigin + "/");
        headers.put("Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
        MediaProbeResult result =
                probeMediaRangeWithStatus(url, ucMediaHeaders(url, headers), 0, 256);
        AppLog.i(
                "CloudPlayback",
                "UC original range=" + result.httpCode + " bytes=" + result.resourceSize);
        return result.httpCode == 206
                && result.resourceSize == expected
                && result.bytes.length == 256;
    }

    private ResolvedMedia resolveUc(CloudItem item) throws IOException {
        String cred = requireCredential(NetdiskStore.DRIVE_UC);
        prepareUcSession(cred);
        Map<String, String> reqHeaders = ucHeaders();
        reqHeaders.put("Content-Type", "application/json; charset=UTF-8");

        List<PlayVariant> variants = new ArrayList<>();
        // Multi-end acceleration: when UC TV Open-API token is configured, attempt the TV-end
        // high-speed download & streaming route first, then fall back seamlessly to PC Web API.
        JSONArray streams = new JSONArray();
        tryResolveUcViaTvApi(item.fid, item.sizeBytes, variants, streams);

        Map<String, String> mediaHeaders = new LinkedHashMap<>();
        mediaHeaders.put("Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
        mediaHeaders.put("User-Agent", UC_UA);
        mediaHeaders.put("Referer", endpoints.ucOrigin + "/");

        // Both requests address the same saved fid in the same authenticated account.
        // Some UC responses contain the selected file's metadata but a different CDN object.
        if (variants.isEmpty()) {
            for (String query : new String[] {"?pr=UCBrowser&fr=pc", ""}) {
                if (!cred.equals(requireCredential("uc"))) throw new IOException("UC 账号已变化");
                try {
                    String dlUrl = endpoints.ucApiBase + "/1/clouddrive/file/download" + query;
                    String body =
                            new JSONObject().put("fids", new JSONArray().put(item.fid)).toString();
                    reqHeaders.put("Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
                    // The optional endpoint can reject a valid web session. Never let it
                    // replace the authenticated PC cookie jar or invalidate the login.
                    HttpRes res =
                            httpRequest(
                                    "POST",
                                    dlUrl,
                                    reqHeaders,
                                    body,
                                    query.isEmpty()
                                            ? new LinkedHashMap<>(ucSession.cookies)
                                            : ucSession.cookies);
                    JSONObject reply = parseJsonSafe(res.body);
                    JSONArray files = reply == null ? null : reply.optJSONArray("data");
                    JSONObject row =
                            files != null && files.length() == 1 ? files.optJSONObject(0) : null;
                    AppLog.i(
                            "CloudPlayback",
                            "UC personal "
                                    + (query.isEmpty() ? "default" : "pc")
                                    + " HTTP="
                                    + res.code
                                    + " code="
                                    + (reply == null ? -1 : reply.optInt("code"))
                                    + " placeholder="
                                    + ucPlaceholder(row));
                    if (!query.isEmpty()) checkUcAuthError(res.code, reply);
                    if (res.code != 200
                            || row == null
                            || reply.optInt("code") != 0
                            || reply.optInt("status", 200) != 200
                            || !item.fid.equals(row.optString("fid", item.fid))) continue;
                    String address = ucOriginalAddress(row);
                    if (address.isEmpty() || !verifiedUcOriginal(row, item.sizeBytes)) continue;
                    mediaHeaders.put(
                            "Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
                    variants.add(
                            new PlayVariant(
                                    "原画", address, ucMediaHeaders(address, mediaHeaders), true));
                    break;
                } catch (PersonalCloudException auth) {
                    if (auth.requiresReauth) throw auth;
                } catch (IOException | org.json.JSONException unavailable) {
                    AppLog.i(
                            "CloudPlayback",
                            "UC download unavailable: " + unavailable.getClass().getSimpleName());
                }
            }
        }

        String sourceDimensions = "";
        for (String mode : new String[] {"pc", "h5", "project", "default"}) {
            String dimensions = collectUcStreams(item, mode, streams);
            if (sourceDimensions.isEmpty()) sourceDimensions = dimensions;
            if (!variants.isEmpty() || hasUcHighQuality(streams)) break;
        }
        mediaHeaders.put("Cookie", NetdiskAuthService.formatCookieMap(ucSession.cookies));
        appendTranscodes(variants, streams, mediaHeaders, true);

        if (variants.isEmpty()) {
            throw new PersonalCloudException("resolve_failed", "未能获取 UC 网盘播放地址", false);
        }
        ResolvedMedia media = wrapWithLease(NetdiskStore.DRIVE_UC, item, variants);
        media.ucSourceDimensions = sourceDimensions;
        return media;
    }

    private static boolean hasUcHighQuality(JSONArray streams) {
        for (int i = 0; i < streams.length(); i++) {
            JSONObject row = streams.optJSONObject(i);
            JSONObject info = row == null ? null : row.optJSONObject("video_info");
            if (ucCanPlay(row)
                    && ucCanPlay(info)
                    && !info.optString("url").isEmpty()
                    && info.optInt("width") >= 1920) return true;
        }
        return false;
    }

    // The source metadata and each playable encode have separate dimensions.
    // Never infer the source dimensions from an advertised quality or the filename.
    static String ucSourceDimensions(JSONObject data, long expected) {
        if (data == null || expected <= 0) return "";
        JSONObject meta = data.optJSONObject("meta");
        if (meta == null
                || data.optLong("size", expected) != expected
                || meta.optLong("size", data.optLong("size")) != expected) return "";
        int width = meta.optInt("width"), height = meta.optInt("height");
        return width > 0 && height > 0 && width <= 32768 && height <= 32768
                ? width + "×" + height
                : "";
    }

    private String collectUcStreams(CloudItem item, String mode, JSONArray out) {
        boolean project = "project".equals(mode);
        try {
            String url =
                    endpoints.ucApiBase
                            + "/1/clouddrive/file/v2/play"
                            + ("default".equals(mode)
                                    ? "/project"
                                    : (project ? "/project" : "")
                                            + "?pr=UCBrowser&fr="
                                            + (project ? "pc" : mode));
            JSONObject body =
                    new JSONObject()
                            .put("fid", item.fid)
                            .put("resolutions", "low,normal,high,super,2k,4k")
                            .put("supports", "fmp4_av,m3u8,dolby_vision");
            Map<String, String> headers = ucHeaders();
            headers.put("Content-Type", "application/json; charset=UTF-8");
            HttpRes res =
                    httpRequest(
                            "POST",
                            url,
                            headers,
                            body.toString(),
                            new LinkedHashMap<>(ucSession.cookies));
            JSONObject data = ucShareData(res);
            JSONArray list = data == null ? null : data.optJSONArray("video_list");
            JSONObject status = parseJsonSafe(res.body);
            AppLog.i(
                    "CloudPlayback",
                    "UC mode="
                            + mode
                            + " HTTP="
                            + res.code
                            + " code="
                            + (status == null ? -1 : status.optInt("code"))
                            + " streams="
                            + (list == null ? 0 : list.length()));
            if (list == null
                    || !item.fid.equals(data.optString("fid", item.fid))
                    || (item.sizeBytes > 0
                            && data.optLong("size") > 0
                            && data.optLong("size") != item.sizeBytes)) return "";
            String dimensions = ucSourceDimensions(data, item.sizeBytes);
            JSONObject meta = data.optJSONObject("meta");
            AppLog.i(
                    "CloudPlayback",
                    "UC source dimensions="
                            + dimensions
                            + " duration="
                            + (meta == null ? 0 : meta.optLong("duration"))
                            + " size="
                            + (meta == null ? 0 : meta.optLong("size")));
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) continue;
                JSONObject info = row.optJSONObject("video_info");
                AppLog.i(
                        "CloudPlayback",
                        "UC tier="
                                + nominalWidth(row.optString("resolution"))
                                + " memberTier="
                                + ucTierLabel(row.optString("member_right"))
                                + " right="
                                + ucTierLabel(row.optString("right"))
                                + " access="
                                + (row.has("accessable") ? row.optBoolean("accessable") : "unknown")
                                + " available="
                                + row.optBoolean("available", true)
                                + " hasMedia="
                                + (info != null && !info.optString("url").isEmpty())
                                + " width="
                                + (info == null ? 0 : info.optInt("width")));
                out.put(row);
            }
            return dimensions;
        } catch (IOException | org.json.JSONException ignored) {
            // Only optional renditions. Keep other valid addresses.
            return "";
        }
    }

    private static String ucTierLabel(String tier) {
        switch (tier) {
            case "VIP":
            case "SUPER_VIP":
            case "Z_VIP":
            case "NORMAL":
            case "FREE":
            case "SVIP":
            case "MEMBER":
            case "NON_MEMBER":
            case "LIMIT":
                return tier;
            default:
                return "unknown";
        }
    }

    private void tryResolveUcViaTvApi(
            String fid, long expected, List<PlayVariant> outVariants, JSONArray streams) {
        if (fid == null || fid.trim().isEmpty() || outVariants == null) return;
        NetdiskStore.UcTvCredential tvCred = NetdiskStore.getUcTvCredential(store);
        if (tvCred == null || !tvCred.isValid()) {
            AppLog.i("CloudPlayback", "UC multi-end not configured");
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (!tvCred.isAccessTokenFresh(now)) {
                tvCred = refreshUcTvTokenForLibrary(tvCred);
                if (tvCred == null || tvCred.accessToken.isEmpty()) return;
            }
            JSONObject dlJson = callUcTvFileApi(tvCred, "download", fid);
            if (isUcTvAccessTokenExpired(dlJson)) {
                tvCred = refreshUcTvTokenForLibrary(tvCred);
                if (tvCred == null || tvCred.accessToken.isEmpty()) return;
                dlJson = callUcTvFileApi(tvCred, "download", fid);
            }
            if (dlJson != null && dlJson.optInt("status", -1) == 0) {
                JSONObject data = dlJson.optJSONObject("data");
                String dlUrl = data != null ? data.optString("download_url", "").trim() : "";
                if (!dlUrl.isEmpty() && expected > 0) {
                    if (dlUrl.startsWith("http://")) dlUrl = "https://" + dlUrl.substring(7);
                    Map<String, String> tvHeaders = new LinkedHashMap<>();
                    tvHeaders.put("User-Agent", NetdiskAuthService.UC_TV_UA);
                    MediaProbeResult result = probeMediaRangeWithStatus(dlUrl, tvHeaders, 0, 256);
                    AppLog.i(
                            "CloudPlayback",
                            "UC multi-end range="
                                    + result.httpCode
                                    + " bytes="
                                    + result.resourceSize
                                    + " expected="
                                    + expected);
                    if (dlUrl.startsWith("https://")
                            && result.httpCode == 206
                            && result.resourceSize == expected
                            && result.bytes.length == 256) {
                        outVariants.add(new PlayVariant("原画 · TV多端加速", dlUrl, tvHeaders, true));
                        return;
                    }
                }
            }
            JSONObject play = callUcTvFileApi(tvCred, "play", fid);
            JSONObject data =
                    play != null && play.optInt("status", -1) == 0
                            ? play.optJSONObject("data")
                            : null;
            JSONArray list = data == null ? null : data.optJSONArray("video_list");
            AppLog.i(
                    "CloudPlayback",
                    "UC multi-end playback status="
                            + (play == null ? -1 : play.optInt("status"))
                            + " streams="
                            + (list == null ? 0 : list.length()));
            if (list != null)
                for (int i = 0; i < list.length(); i++) {
                    JSONObject row = list.optJSONObject(i);
                    JSONObject info = row == null ? null : row.optJSONObject("video_info");
                    if (!ucCanPlay(row) || !ucCanPlay(info) || info.optString("url").isEmpty())
                        continue;
                    // A successful response can still be the 60s membership trailer.
                    // Only accept a transcode when its length matches the provider's source
                    // metadata.
                    long original = data.optLong("duration");
                    long duration = info.optLong("duration");
                    AppLog.i(
                            "CloudPlayback",
                            "UC multi-end video width="
                                    + info.optInt("width")
                                    + " duration="
                                    + duration
                                    + " original="
                                    + original);
                    if (original > 61 && duration > 61 && Math.abs(original - duration) <= 1)
                        streams.put(row.put("_multiEnd", true));
                }
        } catch (Exception ignored) {
            // Fall through cleanly to the PC Web Cookie resolution path.
        }
    }

    private NetdiskStore.UcTvCredential refreshUcTvTokenForLibrary(
            NetdiskStore.UcTvCredential current) throws IOException {
        NetdiskAuthService.Endpoints authEp = new NetdiskAuthService.Endpoints();
        authEp.ucTvApiBase = endpoints.ucTvApiBase;
        authEp.ucTvTokenUrl = endpoints.ucTvTokenUrl;
        NetdiskAuthService svc = new NetdiskAuthService(authEp);
        NetdiskStore.UcTvCredential refreshed =
                svc.exchangeUcTvToken(current.refreshToken, current.deviceId, true);
        if (refreshed != null && refreshed.isValid()) {
            NetdiskStore.setUcTvCredential(
                    store,
                    refreshed.refreshToken,
                    refreshed.accessToken,
                    refreshed.deviceId,
                    refreshed.expiresAtMs);
        }
        return refreshed;
    }

    private JSONObject callUcTvFileApi(NetdiskStore.UcTvCredential cred, String method, String fid)
            throws IOException {
        String pathname = "/file";
        NetdiskAuthService.UcTvSign sign =
                NetdiskAuthService.signUcTvRequest(
                        "GET", pathname, cred.deviceId, System.currentTimeMillis());
        String url =
                endpoints.ucTvApiBase
                        + pathname
                        + "?"
                        + NetdiskAuthService.buildUcTvCommonQuery(
                                sign.reqId, cred.accessToken, cred.deviceId)
                        + "&method="
                        + urlEncode(method)
                        + "&group_by=source&fid="
                        + urlEncode(fid)
                        + "&resolution=low,normal,high,super,2k,4k&support=dolby_vision";
        HttpRes res =
                httpRequest("GET", url, NetdiskAuthService.buildUcTvHeaders(sign), null, null);
        return parseJsonSafe(res.body);
    }

    private static boolean isUcTvAccessTokenExpired(JSONObject json) {
        if (json == null) return false;
        int status = json.optInt("status", 0);
        int errno = json.optInt("errno", 0);
        if (status == -1 && (errno == 10001 || errno == 11001)) return true;
        String err = json.optString("error_info", "").toLowerCase(Locale.ROOT);
        return err.contains("access token")
                || err.contains("access_token")
                || err.contains("token无效")
                || err.contains("token 无效");
    }

    // =========================================================================
    // 3. BAIDU
    // =========================================================================

    private static String firstBaiduField(JSONObject item, String... names) {
        for (String name : names) {
            String value = item.optString(name, "").trim();
            if (!value.isEmpty() && !"null".equals(value)) return value;
        }
        return "";
    }

    private static String baiduShareCookie(JSONObject item, String grant) {
        String key =
                firstBaiduField(
                        item, "sekey", "seKey", "randsk", "BDCLND", "bdclnd", "share_sekey");
        if (!key.matches("[a-zA-Z0-9_%.+=/-]{1,512}")) return grant;
        if (key.contains("%25")) key = key.replace("%25", "%");
        if (!key.contains("%")) key = urlEncode(key);
        return grant + "; BDCLND=" + key;
    }

    private static String baiduShortLink(JSONObject item) {
        String surl = item.optString("surl").trim();
        if (surl.startsWith("https://pan.baidu.com/s/"))
            surl = surl.substring(surl.lastIndexOf('/') + 1);
        if (surl.contains("?")) surl = surl.substring(0, surl.indexOf('?'));
        if (!surl.matches("[a-zA-Z0-9_-]{4,80}")) return "";
        return surl.startsWith("1") ? surl : "1" + surl;
    }

    private static String baiduFid(JSONObject item) {
        return item.optString("fs_id", item.optString("fsid"));
    }

    private static String baiduShareId(JSONObject item) {
        return item.optString("shareid", item.optString("share_id"));
    }

    private static boolean validBaiduSelection(JSONObject item) {
        return baiduFid(item).matches("[0-9]{1,20}")
                && baiduShareId(item).matches("[0-9]{1,20}")
                && item.optString("uk").matches("[0-9]{1,20}")
                && item.optInt("isdir") == 0;
    }

    JSONObject selectedBaiduFile(JSONObject item, String grant, CloudMediaProxy.AccessGuard guard)
            throws IOException {
        if (!validBaiduSelection(item) || !guard.isCurrent()) return null;
        String path = item.optString("path");
        if (path.toLowerCase(Locale.ROOT).startsWith("%2f")) {
            try {
                path = java.net.URLDecoder.decode(path, "UTF-8");
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        int slash = path.lastIndexOf('/');
        String dir = slash > 0 ? path.substring(0, slash) : "/";
        String shortLink = baiduShortLink(item);
        Map<String, String> headers = baiduHeaders(baiduShareCookie(item, grant), BAIDU_WEB_UA);
        if (!shortLink.isEmpty())
            headers.put("Referer", endpoints.baiduPanBase + "/s/" + shortLink);
        String base =
                endpoints.baiduPanBase
                        + "/share/list?web=1&app_id=250528&clienttype=0"
                        + "&channel=chunlei&order=name&desc=0&showempty=0&num=100";
        String target = "/".equals(dir) ? "&root=1" : "&dir=" + urlEncode(dir).replace("+", "%20");
        String ids = "&uk=" + item.optString("uk") + "&shareid=" + baiduShareId(item);
        // Some adapters use a full /s/1… link, others expose only the short identifier.
        String selector = shortLink.isEmpty() ? ids : "&shorturl=" + shortLink.substring(1);
        String root = "&root=1";
        for (int pass = 0; pass < 2 && guard.isCurrent(); pass++) {
            if (pass == 1) {
                if (target.equals(root)) break;
                target = root;
            }
            for (int page = 1; page <= 5 && guard.isCurrent(); page++) {
                HttpRes response =
                        httpRequest(
                                "GET",
                                base + selector + target + "&page=" + page,
                                headers,
                                null,
                                null);
                JSONObject json = parseJsonSafe(response.body);
                if (page == 1
                        && !shortLink.isEmpty()
                        && json != null
                        && json.optInt("errno") != 0) {
                    AppLog.i("CloudPlayback", "Baidu short list errno=" + json.optInt("errno"));
                    selector = "&shorturl=" + shortLink;
                    response =
                            httpRequest(
                                    "GET",
                                    base + selector + target + "&page=1",
                                    headers,
                                    null,
                                    null);
                    json = parseJsonSafe(response.body);
                }
                JSONArray files = json == null ? null : json.optJSONArray("list");
                AppLog.i(
                        "CloudPlayback",
                        "Baidu list errno="
                                + (json == null ? -999 : json.optInt("errno"))
                                + " rows="
                                + (files == null ? 0 : files.length())
                                + " root="
                                + target.equals(root));
                if (response.code != 200 || files == null || json.optInt("errno") != 0) break;
                for (int i = 0; i < files.length(); i++) {
                    JSONObject file = files.optJSONObject(i);
                    if (file == null || !baiduFid(item).equals(baiduFid(file))) continue;
                    long size = file.optLong("size");
                    if (file.optInt("isdir") != 0
                            || size <= 0
                            || !isVideoFileName(file.optString("server_filename"))
                            || (item.optLong("size") > 0 && size != item.optLong("size")))
                        return null;
                    return file;
                }
                if (files.length() < 100) break;
            }
        }
        return null;
    }

    private String baiduTransferKey(JSONObject item, long size) {
        return "baidu_saved_"
                + NetdiskStore.sha256Hex(
                        new JSONArray()
                                .put(NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_BAIDU))
                                .put(item.optString("uk"))
                                .put(baiduShareId(item))
                                .put(baiduFid(item))
                                .put(size)
                                .toString());
    }

    boolean hasBaiduDestination(JSONObject item, long size) {
        return !store.getString(baiduTransferKey(item, size), "").isEmpty();
    }

    // A valid membership does not guarantee a web transfer session. Do not offer a write
    // that the current session cannot authorize, and never attach credentials to the result.
    boolean canTransferBaiduShare(
            JSONObject item, long size, String grant, CloudMediaProxy.AccessGuard guard)
            throws IOException {
        if (!validBaiduSelection(item)
                || size <= 0
                || !guard.isCurrent()
                || !grant.equals(requireCredential(NetdiskStore.DRIVE_BAIDU))) return false;
        if (hasBaiduDestination(item, size)) return true;
        try {
            return !baiduWebSession(NetdiskStore.parseCookieMap(grant), guard).isEmpty();
        } catch (PersonalCloudException unavailable) {
            if (unavailable.requiresReauth) return false;
            throw unavailable;
        }
    }

    static String baiduDiskRedirect(String origin, String from, String location) {
        if (location == null || location.isEmpty() || location.indexOf('\\') >= 0) return "";
        try {
            java.net.URI base = new java.net.URI(origin);
            java.net.URI next = new java.net.URI(from).resolve(location).normalize();
            String path = next.getRawPath();
            if (base.getHost() == null
                    || !base.getScheme().equalsIgnoreCase(next.getScheme())
                    || !base.getHost().equalsIgnoreCase(next.getHost())
                    || base.getPort() != next.getPort()
                    || next.getRawUserInfo() != null
                    || next.getRawFragment() != null
                    || !("/disk/home".equals(path) || "/disk/main".equals(path))) return "";
            return next.toASCIIString();
        } catch (java.net.URISyntaxException | IllegalArgumentException invalid) {
            return "";
        }
    }

    // Only the disk's own login redirect can initiate a first-party passport round trip.
    static String baiduPassportRedirect(String origin, String location) {
        if (!"https://pan.baidu.com".equals(origin) || location == null) return "";
        try {
            java.net.URI uri = new java.net.URI(location);
            if ("https".equals(uri.getScheme())
                    && "passport.baidu.com".equals(uri.getRawAuthority())
                    && uri.getRawFragment() == null
                    && uri.getRawPath().matches("/v3/login/(api|main)/auth/?"))
                return uri.toASCIIString();
        } catch (java.net.URISyntaxException ignored) {
        }
        return "";
    }

    private void warmBaiduDisk(
            Map<String, String> cookies,
            Map<String, String> headers,
            CloudMediaProxy.AccessGuard guard)
            throws IOException {
        String base = endpoints.baiduPanBase;
        Set<String> visited = new HashSet<>();
        for (String path : new String[] {"/disk/home", "/disk/main"}) {
            String url = base + path;
            while (!url.isEmpty() && visited.size() < 5 && visited.add(url) && guard.isCurrent()) {
                HttpRes page = httpRequest("GET", url, headers, null, cookies);
                String passport = baiduPassportRedirect(base, page.location);
                if (!passport.isEmpty() && visited.add(passport) && guard.isCurrent()) {
                    Map<String, String> login = new LinkedHashMap<>();
                    for (String field :
                            new String[] {
                                "BDUSS", "BDUSS_BFESS", "BAIDUID", "BAIDUID_BFESS", "PTOKEN"
                            }) {
                        if (cookies.containsKey(field)) login.put(field, cookies.get(field));
                    }
                    Map<String, String> auth =
                            baiduHeaders(NetdiskAuthService.formatCookieMap(login), BAIDU_WEB_UA);
                    Map<String, String> fresh = new LinkedHashMap<>();
                    page = httpRequest("GET", passport, auth, null, fresh);
                    AppLog.i(
                            "CloudPlayback",
                            "Baidu passport HTTP "
                                    + page.code
                                    + " renewed="
                                    + fresh.containsKey("STOKEN"));
                    for (String field : new String[] {"STOKEN", "STOKEN_BFESS"}) {
                        if (fresh.containsKey(field)) cookies.put(field, fresh.get(field));
                    }
                    url = passport;
                }
                headers.put("Cookie", NetdiskAuthService.formatCookieMap(cookies));
                String next = baiduDiskRedirect(base, url, page.location);
                url = next;
            }
        }
    }

    private String baiduWebSession(Map<String, String> cookies, CloudMediaProxy.AccessGuard guard)
            throws IOException {
        String base = endpoints.baiduPanBase;
        Map<String, String> headers =
                baiduHeaders(NetdiskAuthService.formatCookieMap(cookies), BAIDU_WEB_UA);
        headers.put("Referer", base + "/disk/main");
        String fields = urlEncode("[\"bdstoken\",\"uk\"]");
        String url =
                base
                        + "/api/gettemplatevariable?fields="
                        + fields
                        + "&channel=chunlei&web=1&app_id=250528&clienttype=0";
        for (int attempt = 0; attempt < 2 && guard.isCurrent(); attempt++) {
            if (attempt == 1) {
                // Only the first-party disk origin can refresh this in-memory browser session.
                warmBaiduDisk(cookies, headers, guard);
                if (!guard.isCurrent()) return "";
            }
            HttpRes response = httpRequest("GET", url, headers, null, cookies);
            JSONObject json = parseJsonSafe(response.body);
            JSONObject result = json == null ? null : json.optJSONObject("result");
            if (response.code == 200
                    && result != null
                    && json.optInt("errno", 0) == 0
                    && guard.isCurrent()
                    && !result.optString("bdstoken", "").isEmpty()) {
                long uk = result.optLong("uk");
                if (uk > 0
                        && !("baidu:uk:" + uk)
                                .equals(NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_BAIDU)))
                    return "";
                return result.optString("bdstoken");
            }
            AppLog.i(
                    "CloudPlayback",
                    "Baidu session HTTP "
                            + response.code
                            + " errno="
                            + (json == null ? -999 : json.optInt("errno")));
            if (attempt == 1) checkBaiduAuthError(response.code, json);
        }
        return "";
    }

    static boolean finishedTransfer(int positionMs, int durationMs) {
        return durationMs > 0
                && positionMs > 0
                && positionMs <= durationMs + 1500L
                && durationMs - positionMs <= Math.min(1500, durationMs / 100);
    }

    // A receipt is minted from a successful provider response, never from an episode,
    // history, a path supplied by a plugin, or a previously saved destination.
    static final class TransferReceipt {
        final String key, folder, drive, owner, fid, name, credentialDigest;
        final long bytes;
        private final String share;
        private final MobileShareCopy.Saved copy;

        private TransferReceipt(String key, String folder, CloudItem file, String grant) {
            this(key, folder, file, grant, null, null);
        }

        private TransferReceipt(
                String key,
                String folder,
                CloudItem file,
                String grant,
                String share,
                MobileShareCopy.Saved copy) {
            this.share = share;
            this.copy = copy;
            this.key = key;
            this.folder = folder;
            drive = file.provider;
            owner = file.accountId;
            fid = file.fid;
            name = file.name;
            bytes = file.sizeBytes;
            credentialDigest = NetdiskStore.sha256Hex(grant);
        }

        boolean matches(CloudItem file) {
            return !file.directory
                    && !fid.isEmpty()
                    && !fid.equals("0")
                    && !fid.equals(folder)
                    && drive.equals(file.provider)
                    && owner.equals(file.accountId)
                    && fid.equals(file.fid)
                    && name.equals(file.name)
                    && bytes > 0
                    && bytes == file.sizeBytes;
        }
    }

    boolean cleanupTransfer(TransferReceipt r, CloudMediaProxy.AccessGuard guard) throws Exception {
        if (r == null || !guard.isCurrent()) return false;
        if ("ali".equals(r.drive)) return cleanupAliTransfer(r, guard);
        boolean baidu = NetdiskStore.DRIVE_BAIDU.equals(r.drive);
        boolean quark = NetdiskStore.DRIVE_QUARK.equals(r.drive);
        if (!baidu && !quark && !NetdiskStore.DRIVE_UC.equals(r.drive)) return false;
        synchronized (baidu ? BAIDU_SAVE_LOCK : quark ? QUARK_SAVE_LOCK : UC_SAVE_LOCK) {
            String grant = requireCredential(r.drive);
            if (!r.credentialDigest.equals(NetdiskStore.sha256Hex(grant))
                    || r.owner.isEmpty()
                    || !r.owner.equals(NetdiskStore.getAccountId(store, r.drive))
                    || !r.folder.equals(store.getString(r.key, ""))
                    || !r.fid.equals(store.getString(r.key + "_file", ""))) return false;
            Map<String, String> cookies = NetdiskStore.parseCookieMap(grant);
            String token = "";
            if (baidu) {
                if (!r.folder.matches("/MarcoMovie-[0-9a-f]{8}-[0-9a-f]{3}")
                        || r.name.contains("/")
                        || r.name.contains("\\")
                        || !verifyBaiduGrant(grant)) return false;
                token = baiduWebSession(cookies, guard);
                if (token.isEmpty()) return false;
            } else if (!quark && refreshedUcCookie(grant).isEmpty()) return false;
            if (!guard.isCurrent()) return false;
            FolderPage page =
                    baidu
                            ? listBaidu(r.folder, 1)
                            : quark ? listQuark(r.folder, 1) : listUc(r.folder, 1);
            if (page.hasMore
                    || page.items.size() != 1
                    || !r.owner.equals(page.accountId)
                    || !r.matches(page.items.get(0))
                    || !guard.isCurrent()
                    || !grant.equals(requireCredential(r.drive))) return false;
            if (baidu) {
                String path = r.folder + "/" + r.name;
                if (!path.equals(page.items.get(0).path)) return false;
                Map<String, String> headers =
                        baiduHeaders(NetdiskAuthService.formatCookieMap(cookies), BAIDU_WEB_UA);
                headers.put("Content-Type", "application/x-www-form-urlencoded");
                HttpRes res =
                        httpRequest(
                                "POST",
                                endpoints.baiduPanBase
                                        + "/api/filemanager?opera=delete&async=0&web=1&app_id=250528&clienttype=0&bdstoken="
                                        + urlEncode(token),
                                headers,
                                "filelist=" + urlEncode(new JSONArray().put(path).toString()),
                                null);
                JSONObject result = parseJsonSafe(res.body);
                if (res.code != 200 || result == null || result.optInt("errno", -1) != 0)
                    return false;
            } else {
                JSONObject body =
                        new JSONObject()
                                .put("action_type", 2)
                                .put("filelist", new JSONArray().put(r.fid))
                                .put("exclude_fids", new JSONArray());
                HttpRes res =
                        quark
                                ? httpRequest(
                                        "POST",
                                        endpoints.quarkDriveBase
                                                + "/1/clouddrive/file/delete?pr=ucpro&fr=pc",
                                        quarkCookieHeaders(cookies, true),
                                        body.toString(),
                                        cookies)
                                : quarkOrUcJsonPost(
                                        true,
                                        endpoints.ucApiBase
                                                + "/1/clouddrive/file/delete?pr=UCBrowser&fr=pc",
                                        body.toString(),
                                        ucSession.cookies);
                if (ucShareData(res) == null) return false;
            }
            // Do not forget the saved copy until a second listing confirms its absence.
            if (!guard.isCurrent() || !grant.equals(requireCredential(r.drive))) return false;
            FolderPage after =
                    baidu
                            ? listBaidu(r.folder, 1)
                            : quark ? listQuark(r.folder, 1) : listUc(r.folder, 1);
            if (!after.items.isEmpty() || after.hasMore || !r.owner.equals(after.accountId))
                return false;
            store.remove(r.key + "_file");
            store.remove(r.key);
            return true;
        }
    }

    private static final Object BAIDU_SAVE_LOCK = new Object();

    ResolvedMedia openBaiduDestination(
            JSONObject item,
            String name,
            long size,
            String grant,
            CloudMediaProxy.AccessGuard guard,
            boolean allowSave)
            throws IOException {
        synchronized (BAIDU_SAVE_LOCK) {
            if (!validBaiduSelection(item) || !guard.isCurrent() || !verifyBaiduGrant(grant))
                return null;
            String owner = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_BAIDU);
            if (owner.isEmpty()) return null;
            String key = baiduTransferKey(item, size);
            String createdFid = "";
            String folder = store.getString(key, "");
            if (folder.isEmpty()) {
                if (!allowSave) return null;
                JSONObject file = selectedBaiduFile(item, grant, guard);
                if (file == null
                        || !name.equals(file.optString("server_filename"))
                        || size != file.optLong("size")
                        || !guard.isCurrent()) return null;
                Map<String, String> headers =
                        baiduHeaders(baiduShareCookie(item, grant), BAIDU_WEB_UA);
                String link = baiduShortLink(item);
                if (!link.isEmpty()) headers.put("Referer", endpoints.baiduPanBase + "/s/" + link);
                headers.put("Content-Type", "application/x-www-form-urlencoded");
                String query = "app_id=250528&web=1&clienttype=0&channel=chunlei";
                String base = endpoints.baiduPanBase;
                Map<String, String> cookies =
                        new LinkedHashMap<>(NetdiskStore.parseCookieMap(grant));
                String value = baiduWebSession(cookies, guard);
                String refreshed = NetdiskAuthService.formatCookieMap(cookies);
                headers.put("Cookie", baiduShareCookie(item, refreshed));
                if (value.isEmpty() || !guard.isCurrent()) {
                    AppLog.i("CloudPlayback", "Baidu web transfer session unavailable");
                    return null;
                }
                query += "&bdstoken=" + urlEncode(value);
                folder = "/MarcoMovie-" + java.util.UUID.randomUUID().toString().substring(0, 12);
                Map<String, String> personal = baiduHeaders(refreshed, BAIDU_WEB_UA);
                personal.put("Referer", base + "/disk/main");
                personal.put("Content-Type", "application/x-www-form-urlencoded");
                HttpRes create =
                        httpRequest(
                                "POST",
                                base + "/api/create?" + query + "&a=commit",
                                personal,
                                "path=" + urlEncode(folder) + "&isdir=1&block_list=%5B%5D",
                                null);
                JSONObject created = parseJsonSafe(create.body);
                checkBaiduAuthError(create.code, created);
                if (create.code != 200) return null;
                AppLog.i(
                        "CloudPlayback",
                        "Baidu create errno=" + (created == null ? -999 : created.optInt("errno")));
                if (created == null
                        || created.optInt("errno", -1) != 0
                        || !folder.equals(created.optString("path"))
                        || !guard.isCurrent()) return null;
                store.putString(key, folder);
                String transfer =
                        base
                                + "/share/transfer?"
                                + query
                                + "&shareid="
                                + baiduShareId(item)
                                + "&from="
                                + item.optString("uk")
                                + "&ondup=newcopy&async=0";
                JSONObject result =
                        parseJsonSafe(
                                httpRequest(
                                                "POST",
                                                transfer,
                                                headers,
                                                "fsidlist="
                                                        + urlEncode("[" + baiduFid(item) + "]")
                                                        + "&path="
                                                        + urlEncode(folder),
                                                null)
                                        .body);
                if (result != null && result.optInt("errno", -1) == 0) {
                    JSONObject extra = result.optJSONObject("extra");
                    JSONArray entries = extra == null ? null : extra.optJSONArray("list");
                    JSONObject row =
                            entries != null && entries.length() == 1
                                    ? entries.optJSONObject(0)
                                    : null;
                    if (row != null
                            && baiduFid(item).equals(row.optString("from_fs_id"))
                            && (folder + "/" + name).equals(row.optString("to"))) {
                        createdFid = row.optString("to_fs_id");
                    }
                }
                AppLog.i(
                        "CloudPlayback",
                        "Baidu save errno=" + (result == null ? -999 : result.optInt("errno")));
            }
            if (!guard.isCurrent()) return null;
            FolderPage page = listBaidu(folder, 1);
            if (page.hasMore || page.items.size() != 1 || !owner.equals(page.accountId))
                return null;
            CloudItem saved = page.items.get(0);
            String owned = store.getString(key + "_file", "");
            if (saved.directory
                    || !name.equals(saved.name)
                    || size != saved.sizeBytes
                    || !saved.path.equals(folder + "/" + name)
                    || saved.fid.isEmpty()
                    || (!owned.isEmpty() && !owned.equals(saved.fid))
                    || !guard.isCurrent()) return null;
            store.putString(key + "_file", saved.fid);
            AppLog.i("CloudPlayback", "Baidu saved file verified, bytes=" + size);
            ResolvedMedia media = resolveBaidu(saved);
            if (media != null
                    && createdFid.matches("[1-9][0-9]{0,19}")
                    && createdFid.equals(saved.fid)) {
                media.newTransfer = new TransferReceipt(key, folder, saved, grant);
            }
            return media;
        }
    }

    CloudMediaProxy.Lease openBaiduShare(
            JSONObject item, String grant, CloudMediaProxy.AccessGuard guard) throws IOException {
        String fid = baiduFid(item), share = baiduShareId(item), uk = item.optString("uk");
        if (!validBaiduSelection(item) || !guard.isCurrent()) return null;
        String url =
                endpoints.baiduPanBase
                        + "/share/streaming?uk="
                        + uk
                        + "&shareid="
                        + share
                        + "&fid="
                        + fid
                        + "&type=M3U8_AUTO_480&app_id=250528&clienttype=0&web=1";
        Map<String, String> headers = baiduHeaders(baiduShareCookie(item, grant), BAIDU_WEB_UA);
        String link = baiduShortLink(item);
        if (!link.isEmpty()) headers.put("Referer", endpoints.baiduPanBase + "/s/" + link);
        if (!link.isEmpty()) {
            Map<String, String> cookies = NetdiskStore.parseCookieMap(grant);
            try {
                if (!baiduWebSession(cookies, guard).isEmpty()) {
                    headers.put(
                            "Cookie",
                            baiduShareCookie(item, NetdiskAuthService.formatCookieMap(cookies)));
                }
            } catch (PersonalCloudException unavailable) {
                // A shared stream can still be available without the disk web session.
            }
            if (!guard.isCurrent()) return null;
        }
        String fields = "sign,timestamp";
        HttpRes config =
                httpRequest(
                        "GET",
                        endpoints.baiduPanBase
                                + "/share/tplconfig?fields="
                                + fields
                                + "&shareid="
                                + share
                                + "&uk="
                                + uk
                                + "&web=1&app_id=250528&clienttype=0&channel=chunlei",
                        headers,
                        null,
                        null);
        JSONObject metadata = parseJsonSafe(config.body);
        JSONObject data = metadata == null ? null : metadata.optJSONObject("data");
        AppLog.i(
                "CloudPlayback",
                "Baidu config HTTP "
                        + config.code
                        + " errno="
                        + (metadata == null ? -999 : metadata.optInt("errno"))
                        + " fields="
                        + (data != null && data.has("sign") && data.has("timestamp")));
        if (data != null
                && metadata.optInt("errno") == 0
                && data.optLong("timestamp") > 0
                && !data.optString("sign").isEmpty()) {
            url +=
                    "&sign="
                            + urlEncode(data.optString("sign"))
                            + "&timestamp="
                            + data.optLong("timestamp");
        }
        if (!guard.isCurrent()) return null;
        HttpRes response = httpRequest("GET", url, headers, null, null);
        JSONObject result = parseJsonSafe(response.body);
        AppLog.i(
                "CloudPlayback",
                "Baidu shared stream HTTP "
                        + response.code
                        + " errno "
                        + (result == null ? -999 : result.optInt("errno", -998)));
        if (!guard.isCurrent()) return null;
        if (response.code == 200 && response.body.trim().startsWith("#EXTM3U"))
            return CloudMediaProxy.shared().createLease(url, headers, guard);
        // A share can expose the original file even when no transcoded playlist exists.
        if (data == null
                || metadata.optInt("errno", -1) != 0
                || data.optLong("timestamp") <= 0
                || data.optString("sign").isEmpty()) return null;
        String endpoint =
                endpoints.baiduPanBase
                        + "/api/sharedownload?channel=chunlei&web=1&app_id=250528"
                        + "&clienttype=0&sign="
                        + urlEncode(data.optString("sign"))
                        + "&timestamp="
                        + data.optLong("timestamp");
        String body =
                "encrypt=0&product=share&uk="
                        + uk
                        + "&primaryid="
                        + share
                        + "&fid_list="
                        + urlEncode("[" + fid + "]");
        String secret =
                NetdiskStore.cookieValueIgnoreCase(
                        NetdiskStore.parseCookieMap(headers.get("Cookie")), "BDCLND");
        if (!secret.isEmpty()) {
            try {
                body +=
                        "&extra="
                                + urlEncode(
                                        "{\"sekey\":"
                                                + JSONObject.quote(
                                                        java.net.URLDecoder.decode(secret, "UTF-8"))
                                                + "}");
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        HttpRes download = httpRequest("POST", endpoint, headers, body, null);
        JSONObject source = parseJsonSafe(download.body);
        AppLog.i(
                "CloudPlayback",
                "Baidu original HTTP "
                        + download.code
                        + " errno="
                        + (source == null ? -999 : source.optInt("errno", -1)));
        if (download.code != 200
                || source == null
                || source.optInt("errno", -1) != 0
                || !guard.isCurrent()) return null;
        JSONArray files = source.optJSONArray("list");
        JSONObject video = files != null && files.length() == 1 ? files.optJSONObject(0) : null;
        if (video == null || !fid.equals(video.optString("fs_id")) || video.optInt("isdir") != 0)
            return null;
        String address = video.optString("dlink");
        try {
            java.net.URI dest = new java.net.URI(address);
            if (!"https".equals(dest.getScheme())
                    || dest.getHost() == null
                    || dest.getRawUserInfo() != null
                    || dest.getPort() != -1
                    || !("pan.baidu.com".equals(dest.getHost())
                            || dest.getHost().endsWith(".baidupcs.com")
                            || dest.getHost().endsWith(".pcs.baidu.com"))) return null;
        } catch (java.net.URISyntaxException invalid) {
            return null;
        }
        Map<String, String> media = baiduHeaders(headers.get("Cookie"), BAIDU_MEDIA_UA);
        MediaProbeResult probe = probeMediaRangeWithStatus(address, media, 0, 256);
        long expected = video.optLong("size", item.optLong("size"));
        AppLog.i(
                "CloudPlayback",
                "Baidu original probe HTTP="
                        + probe.httpCode
                        + " bytes="
                        + probe.resourceSize
                        + " expected="
                        + expected);
        if (probe.httpCode != 206
                || probe.bytes.length < 32
                || !guard.isCurrent()
                || (expected > 0 && expected != probe.resourceSize)
                || (item.optLong("size") > 0 && item.optLong("size") != probe.resourceSize))
            return null;
        // Slow-start with bounded ranges so the player receives MP4 headers promptly.
        return CloudMediaProxy.shared()
                .createLease(address, media, guard, 192 * 1024, 4, 4 * 1024 * 1024L);
    }

    boolean verifyBaiduGrant(String grant) throws IOException {
        return grant != null
                && grant.equals(requireCredential(NetdiskStore.DRIVE_BAIDU))
                && probeBaiduOwner(grant)
                && grant.equals(requireCredential(NetdiskStore.DRIVE_BAIDU));
    }

    private boolean probeBaiduOwner(String cookie) throws IOException {
        String url =
                endpoints.baiduPanBase
                        + "/rest/2.0/membership/user/info?method=query&clienttype=0&app_id=250528&web=1";
        HttpRes res = httpRequest("GET", url, baiduHeaders(cookie, BAIDU_WEB_UA), null, null);
        JSONObject json = parseJsonSafe(res.body);
        checkBaiduAuthError(res.code, json);
        if (json != null) {
            long uk = json.optLong("uk", 0L);
            if (uk <= 0L && json.optJSONObject("user_info") != null) {
                uk = json.optJSONObject("user_info").optLong("uk", 0L);
            }
            if (uk > 0L) {
                NetdiskStore.recordVerifiedOwner(
                        store, NetdiskStore.DRIVE_BAIDU, "baidu:uk:" + uk, cookie);
                return true;
            }
        }
        return false;
    }

    private void checkBaiduAuthError(int httpCode, JSONObject json) throws PersonalCloudException {
        if (httpCode == 401 || httpCode == 403) {
            throw new PersonalCloudException("auth_expired", "百度网盘登录已过期，请重新授权", true);
        }
        if (json == null) return;
        int errno = json.optInt("errno", 0);
        int errorCode = json.optInt("error_code", 0);
        if (errno == -6
                || errno == 110
                || errno == 111
                || errno == -3
                || errorCode == 110
                || errorCode == 111
                || errorCode == 31045) {
            int codeToShow = errno != 0 ? errno : errorCode;
            throw new PersonalCloudException(
                    "auth_expired", "百度网盘登录已失效（errno=" + codeToShow + "），请重新授权", true);
        }
    }

    private Map<String, String> baiduHeaders(String cookie, String ua) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("User-Agent", ua);
        h.put("Referer", endpoints.baiduPanBase + "/");
        return h;
    }

    private FolderPage listBaidu(String dirPath, int page) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_BAIDU);
        int limit = 100;
        int start = (page - 1) * limit;
        String safeDir = dirPath.startsWith("/") ? dirPath : "/" + dirPath;
        String url =
                endpoints.baiduPanBase
                        + "/api/list?dir="
                        + urlEncode(safeDir)
                        + "&order=name&desc=0&start="
                        + start
                        + "&limit="
                        + limit
                        + "&web=1&showempty=0";
        HttpRes res = httpRequest("GET", url, baiduHeaders(cookie, BAIDU_WEB_UA), null, null);
        JSONObject json = parseJsonOrThrow(res, "百度网盘");
        checkBaiduAuthError(res.code, json);
        int errno = json.optInt("errno", 0);
        if (errno != 0) {
            throw new PersonalCloudException(
                    "list_failed", "百度网盘目录读取失败（errno=" + errno + "）", false);
        }
        long uk = json.optLong("uk", 0L);
        if (uk > 0L) {
            NetdiskStore.recordVerifiedOwner(
                    store, NetdiskStore.DRIVE_BAIDU, "baidu:uk:" + uk, cookie);
        }
        String accountId = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_BAIDU);
        JSONArray list = json.optJSONArray("list");
        List<CloudItem> items = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optInt("isdir", 0) == 1;
                int cat = row.optInt("category", 0);
                String name = row.optString("server_filename", "").trim();
                String path = row.optString("path", "").trim();
                String fsId = String.valueOf(row.optLong("fs_id", 0L));
                if ("0".equals(fsId)) fsId = row.optString("fs_id", "").trim();
                if (name.isEmpty() || path.isEmpty()) continue;
                if (!isDir && cat != 1 && !isVideoFileName(name)) continue;
                long size = row.optLong("size", 0L);
                String thumb = "";
                JSONObject thumbs = row.optJSONObject("thumbs");
                if (thumbs != null) {
                    thumb =
                            thumbs.optString(
                                    "url3", thumbs.optString("url2", thumbs.optString("url1", "")));
                }
                items.add(
                        new CloudItem(
                                NetdiskStore.DRIVE_BAIDU,
                                isDir ? path : fsId,
                                name,
                                path,
                                "",
                                accountId,
                                isDir,
                                size,
                                thumb));
            }
        }
        boolean hasMore =
                json.optInt("has_more", 0) == 1 || (list != null && list.length() >= limit);
        return new FolderPage(
                NetdiskStore.DRIVE_BAIDU, safeDir, page, hasMore, "", accountId, "", items);
    }

    private ResolvedMedia resolveBaidu(CloudItem item) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_BAIDU);
        Map<String, String> mediaHeaders = baiduHeaders(cookie, BAIDU_MEDIA_UA);
        List<PlayVariant> variants = new ArrayList<>();

        // 1. filemetas dlink (原画)
        if (!item.fid.isEmpty() && item.fid.matches("\\d+")) {
            String metaUrl =
                    endpoints.baiduPanBase
                            + "/api/filemetas?dlink=1&fsids="
                            + urlEncode("[" + item.fid + "]");
            HttpRes mRes = httpRequest("GET", metaUrl, mediaHeaders, null, null);
            JSONObject mJson = parseJsonSafe(mRes.body);
            checkBaiduAuthError(mRes.code, mJson);
            JSONArray info = mJson != null ? mJson.optJSONArray("info") : null;
            if (info != null && info.length() > 0) {
                JSONObject first = info.optJSONObject(0);
                String dlink = first != null ? first.optString("dlink", "").trim() : "";
                if (!dlink.isEmpty()) {
                    variants.add(new PlayVariant("原画", dlink, mediaHeaders, true));
                }
            }
        }

        // 2. PCS locatedownload fallback
        if (variants.isEmpty() && !item.path.isEmpty()) {
            String pcsUrl =
                    endpoints.baiduPcsBase
                            + "/rest/2.0/pcs/file?method=locatedownload&app_id=250528&ver=4.0&path="
                            + urlEncode(item.path);
            try {
                HttpRes pRes = httpRequest("GET", pcsUrl, mediaHeaders, null, null);
                JSONObject pJson = parseJsonSafe(pRes.body);
                checkBaiduAuthError(pRes.code, pJson);
                JSONArray urls = pJson != null ? pJson.optJSONArray("urls") : null;
                if (urls != null && urls.length() > 0) {
                    JSONObject u0 = urls.optJSONObject(0);
                    String u = u0 != null ? u0.optString("url", "").trim() : "";
                    if (!u.isEmpty()) variants.add(new PlayVariant("原画", u, mediaHeaders, true));
                }
            } catch (PersonalCloudException reauth) {
                throw reauth;
            } catch (IOException ignored) {
            }
        }

        // 3. HLS streaming fallback (流畅转码)
        if (!item.path.isEmpty()) {
            String hlsUrl =
                    endpoints.baiduPanBase
                            + "/api/streaming?path="
                            + urlEncode(item.path)
                            + "&app_id=250528&clienttype=0&type=M3U8_AUTO_1080";
            variants.add(new PlayVariant("流畅转码", hlsUrl, mediaHeaders, false));
        }

        if (variants.isEmpty()) {
            throw new PersonalCloudException("resolve_failed", "未能获取百度网盘播放地址", false);
        }
        return wrapWithLease(NetdiskStore.DRIVE_BAIDU, item, variants);
    }

    // =========================================================================
    // 4. ALI (ALIPAN)
    // =========================================================================

    private static final Object ALI_SAVE_LOCK = new Object();

    void prepareAliShare() throws IOException {
        AliSession session = requireAliSession(requireCredential("ali"));
        if (session.userId.isEmpty()
                || session.driveId.isEmpty()
                || !("ali:uid:" + session.userId).equals(NetdiskStore.getAccountId(store, "ali")))
            throw new IOException("请核对阿里云盘账号");
    }

    private String aliCopyKey(JSONObject choice) {
        return "ali_shared_"
                + NetdiskStore.sha256Hex(
                        NetdiskStore.getAccountId(store, "ali")
                                + "|"
                                + choice.optString("share")
                                + "|"
                                + choice.optString("id")
                                + "|"
                                + choice.optLong("size"));
    }

    boolean hasAliDestination(JSONObject choice) {
        return !store.getString(aliCopyKey(choice), "").isEmpty();
    }

    private boolean aliCurrent(AliSession session, CloudMediaProxy.AccessGuard guard) {
        return guard.isCurrent()
                && ("ali:uid:" + session.userId).equals(NetdiskStore.getAccountId(store, "ali"))
                && session.sourceRefreshToken.equals(
                        NetdiskStore.extractAliRefreshToken(
                                NetdiskStore.getCredential(store, "ali")));
    }

    ResolvedMedia openAliDestination(
            JSONObject choice,
            String name,
            long size,
            String grant,
            CloudMediaProxy.AccessGuard guard,
            boolean allowSave)
            throws Exception {
        synchronized (ALI_SAVE_LOCK) {
            if (!guard.isCurrent()
                    || !grant.equals(requireCredential("ali"))
                    || size <= 0
                    || !name.equals(choice.optString("name"))
                    || size != choice.optLong("size")
                    || !isVideoFileName(name)
                    || !"ali".equals(MobileShareReader.key(choice.optString("share")))) return null;
            String key = aliCopyKey(choice);
            String folder = store.getString(key, "");
            boolean create = folder.isEmpty();
            if (create && !allowSave) return null;
            AliSession session = requireAliSession(grant);
            if (!aliCurrent(session, guard) || !key.equals(aliCopyKey(choice))) return null;
            String owned = store.getString(key + "_file", "");
            if (create) {
                MobileShareReader reader =
                        shareReader(
                                choice.getString("share"), "", () -> aliCurrent(session, guard));
                MobileShareReader.Entry row = reader.verify(choice);
                if (row == null || !aliCurrent(session, guard)) return null;
                String unique =
                        "MarcoMovie-" + java.util.UUID.randomUUID().toString().substring(0, 12);
                JSONObject body =
                        new JSONObject()
                                .put("drive_id", session.driveId)
                                .put("name", unique)
                                .put("type", "folder")
                                .put("parent_file_id", "root")
                                .put("check_name_mode", "refuse");
                HttpRes response =
                        httpRequest(
                                "POST",
                                endpoints.aliPdsBase + "/adrive/v2/file/createWithFolders",
                                aliHeaders(session),
                                body.toString(),
                                null);
                JSONObject made = parseJsonOrThrow(response, "阿里云盘");
                folder = made.optString("file_id");
                if (response.code < 200
                        || response.code >= 300
                        || folder.isEmpty()
                        || "root".equals(folder)
                        || made.optBoolean("exist")
                        || made.has("code")
                        || !unique.equals(made.optString("name", unique))
                        || !aliCurrent(session, guard)) return null;
                FolderPage empty = listAli(folder, 1, "");
                if (empty.hasMore || !empty.items.isEmpty() || !aliCurrent(session, guard))
                    return null;
                owned =
                        reader.copyAli(
                                row, "Bearer " + session.accessToken, session.driveId, folder);
                store.putString(key, folder);
                if (!owned.isEmpty()) store.putString(key + "_file", owned);
            }
            if (!aliCurrent(session, guard)) return null;
            FolderPage page = listAli(folder, 1, "");
            if (page.hasMore || page.items.size() != 1 || !aliCurrent(session, guard)) return null;
            CloudItem saved = page.items.get(0);
            if (saved.directory
                    || saved.sizeBytes != size
                    || !name.equals(saved.name)
                    || (!owned.isEmpty() && !saved.fid.equals(owned))
                    || saved.fid.equals(choice.optString("id"))) return null;
            ResolvedMedia media = resolveAli(saved);
            if (create && !owned.isEmpty() && aliCurrent(session, guard))
                media.newTransfer =
                        new TransferReceipt(key, folder, saved, requireCredential("ali"));
            return media;
        }
    }

    private boolean cleanupAliTransfer(TransferReceipt r, CloudMediaProxy.AccessGuard guard)
            throws Exception {
        synchronized (ALI_SAVE_LOCK) {
            String grant = requireCredential("ali");
            if (!r.key.startsWith("ali_shared_")
                    || !r.credentialDigest.equals(NetdiskStore.sha256Hex(grant))
                    || !r.owner.equals(NetdiskStore.getAccountId(store, "ali"))
                    || !guard.isCurrent()) return false;
            AliSession session = requireAliSession(grant);
            if (!aliCurrent(session, guard) || !r.owner.equals("ali:uid:" + session.userId))
                return false;
            FolderPage page = listAli(r.folder, 1, "");
            if (page.hasMore
                    || page.items.size() != 1
                    || !r.matches(page.items.get(0))
                    || !r.folder.equals(store.getString(r.key, ""))
                    || !r.fid.equals(store.getString(r.key + "_file", ""))
                    || !aliCurrent(session, guard)) return false;
            JSONObject body =
                    new JSONObject().put("drive_id", session.driveId).put("file_id", r.fid);
            HttpRes response =
                    httpRequest(
                            "POST",
                            endpoints.aliApiBase + "/v2/recyclebin/trash",
                            aliHeaders(session),
                            body.toString(),
                            null);
            if (response.code < 200 || response.code >= 300 || !aliCurrent(session, guard))
                return false;
            FolderPage after = listAli(r.folder, 1, "");
            if (after.hasMore || !after.items.isEmpty() || !aliCurrent(session, guard))
                return false;
            store.remove(r.key + "_file");
            store.remove(r.key);
            return true;
        }
    }

    private static final Object MOBILE_COPY_LOCK = new Object();

    private String mobileCopyKey(JSONObject file, String grant) {
        return "mobile_copy_"
                + NetdiskStore.sha256Hex(
                        grant
                                + "\n"
                                + file.optString("share")
                                + "\n"
                                + file.optString("id")
                                + "\n"
                                + file.optLong("size")
                                + "\n"
                                + file.optString("name"));
    }

    boolean hasMobileDestination(JSONObject file, String grant) {
        return !store.getString(mobileCopyKey(file, grant), "").isEmpty();
    }

    ResolvedMedia openMobileDestination(
            JSONObject file,
            String drive,
            String name,
            long size,
            String grant,
            CloudMediaProxy.AccessGuard current,
            CloudMediaProxy.AccessGuard authorized,
            boolean allowSave)
            throws Exception {
        synchronized (MOBILE_COPY_LOCK) {
            String link = file.getString("share");
            if (!current.isCurrent()
                    || !drive.equals(MobileShareReader.key(link))
                    || grant.isEmpty()
                    || size <= 0
                    || size != file.optLong("size")
                    || !name.equals(file.optString("name"))
                    || !isVideoFileName(name)) return null;
            String key = mobileCopyKey(file, grant);
            MobileShareReader reader = shareReader(link, grant, current);
            MobileShareCopy api = new MobileShareCopy(reader);
            String prior = store.getString(key, "");
            MobileShareCopy.Saved saved;
            if (prior.isEmpty()) {
                if (!allowSave) return null;
                saved = api.copy(file);
                store.putString(key, saved.folder + ":" + saved.id);
            } else {
                String[] ids = prior.split(":", 2);
                if (ids.length != 2) return null;
                saved = api.existing(ids[0], ids[1], name, size);
                if (saved == null) {
                    store.remove(key);
                    return null;
                }
            }
            if (!current.isCurrent()) return null;
            CloudMediaProxy.Lease lease =
                    verifiedShareLease(api.address(saved), reader.ref, size, authorized);
            if (lease == null) return null;
            String owner = NetdiskStore.sha256Hex(grant);
            ResolvedMedia media =
                    new ResolvedMedia(
                            drive,
                            owner,
                            name,
                            CloudMediaProxy.shared().leaseUrl(lease),
                            Collections.emptyMap(),
                            Collections.emptyList(),
                            lease);
            if (prior.isEmpty() && saved.confirmed) {
                CloudItem item =
                        new CloudItem(drive, saved.id, name, "", "", owner, false, size, "");
                media.newTransfer =
                        new TransferReceipt(key, saved.folder, item, grant, link, saved);
            }
            return media;
        }
    }

    boolean cleanupMobileTransfer(
            TransferReceipt r, String grant, CloudMediaProxy.AccessGuard guard) throws Exception {
        synchronized (MOBILE_COPY_LOCK) {
            if (r == null
                    || r.copy == null
                    || !r.copy.confirmed
                    || !guard.isCurrent()
                    || grant.isEmpty()
                    || !r.drive.equals(MobileShareReader.key(r.share))
                    || !r.credentialDigest.equals(NetdiskStore.sha256Hex(grant))
                    || !(r.folder + ":" + r.fid).equals(store.getString(r.key, ""))) return false;
            if (!new MobileShareCopy(shareReader(r.share, grant, guard)).trash(r.copy))
                return false;
            store.remove(r.key);
            return true;
        }
    }

    static String sharePayload(JSONObject body, Map<String, String> headers) throws Exception {
        if (body == null) return null;
        if (!"application/x-www-form-urlencoded".equals(headers.get("Content-Type")))
            return body.toString();
        StringBuilder form = new StringBuilder();
        java.util.Iterator<String> keys = body.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (form.length() > 0) form.append('&');
            form.append(urlEncode(key)).append('=').append(urlEncode(body.optString(key)));
        }
        return form.toString();
    }

    MobileShareReader shareReader(String link, String credential, CloudMediaProxy.AccessGuard guard)
            throws Exception {
        return shareReader(link, credential, guard, 0);
    }

    MobileShareReader shareReader(
            String link, String credential, CloudMediaProxy.AccessGuard guard, long deadlineNanos)
            throws Exception {
        return new MobileShareReader(
                link,
                credential,
                (url, body, headers) -> {
                    if (!guard.isCurrent()) throw new IOException("授权状态已变化");
                    if (url.startsWith(MobileShareReader.ALI_ORIGIN + "/"))
                        url =
                                endpoints.aliShareBase
                                        + url.substring(MobileShareReader.ALI_ORIGIN.length());
                    long remainingMs =
                            deadlineNanos == 0
                                    ? 20000
                                    : (deadlineNanos - System.nanoTime()) / 1000000L;
                    if (remainingMs <= 0) throw new IOException("分享读取超时");
                    int timeout = (int) Math.min(remainingMs, deadlineNanos == 0 ? 20000 : 3500);
                    HttpRes response =
                            httpRequest(
                                    body == null ? "GET" : "POST",
                                    url,
                                    headers,
                                    sharePayload(body, headers),
                                    null,
                                    timeout);
                    if (response.code < 200 || response.code >= 300 || !guard.isCurrent())
                        throw new IOException("网盘未提供此分享");
                    return parseJsonSafe(response.body);
                });
    }

    CloudMediaProxy.Lease openManagedShare(
            MobileShareReader reader,
            MobileShareReader.Entry entry,
            CloudMediaProxy.AccessGuard guard)
            throws Exception {
        if (!guard.isCurrent()) return null;
        AliSession session =
                "ali".equals(reader.drive) ? requireAliSession(requireCredential("ali")) : null;
        String url =
                reader.direct(
                        entry,
                        session == null ? "" : "Bearer " + session.accessToken,
                        session == null ? "" : session.driveId);
        return verifiedShareLease(url, reader.ref, entry.size, guard);
    }

    private CloudMediaProxy.Lease verifiedShareLease(
            String url, String ref, long size, CloudMediaProxy.AccessGuard guard) throws Exception {
        if (url.isEmpty() || !guard.isCurrent()) return null;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", ref);
        MediaProbeResult probe = probeMediaRangeWithStatus(url, headers, 0, 256);
        if (probe.httpCode != 206
                || probe.resourceSize != size
                || probe.bytes.length < 32
                || !guard.isCurrent()) return null;
        return CloudMediaProxy.shared().createLease(url, headers, guard);
    }

    private synchronized AliSession requireAliSession(String storedCred) throws IOException {
        String rt = NetdiskStore.extractAliRefreshToken(storedCred);
        if (rt.isEmpty()) {
            throw new PersonalCloudException("auth_required", "阿里云盘未登录，请先授权", true);
        }
        AliSession cur = aliSession;
        if (cur != null && cur.isValidFor(rt)) {
            return cur;
        }
        String tokenUrl = endpoints.aliAuthBase + "/v2/account/token";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("Referer", endpoints.aliReferer);
        headers.put("User-Agent", BAIDU_WEB_UA);
        JSONObject reqBody = new JSONObject();
        try {
            reqBody.put("refresh_token", rt);
            reqBody.put("grant_type", "refresh_token");
        } catch (Exception ignored) {
        }
        HttpRes res = httpRequest("POST", tokenUrl, headers, reqBody.toString(), null);
        JSONObject json = parseJsonSafe(res.body);
        if (res.code == 401
                || res.code == 400
                || (json != null
                        && (json.optString("code", "").toLowerCase(Locale.ROOT).contains("token")
                                || json.optString("code", "")
                                        .toLowerCase(Locale.ROOT)
                                        .contains("unauthorized")))) {
            aliSession = null;
            throw new PersonalCloudException("auth_expired", "阿里云盘授权已过期，请重新扫码登录", true);
        }
        if (json == null) {
            throw new PersonalCloudException("auth_failed", "阿里云盘 Token 刷新响应无效", false);
        }
        String accessToken = json.optString("access_token", "").trim();
        if (accessToken.isEmpty()) {
            aliSession = null;
            throw new PersonalCloudException("auth_expired", "阿里云盘未返回有效 access_token，请重新登录", true);
        }
        String newRt = json.optString("refresh_token", "").trim();
        String effectiveRt = !newRt.isEmpty() ? newRt : rt;
        String userId = json.optString("user_id", "").trim();
        String ownerId = !userId.isEmpty() ? ("ali:uid:" + userId) : "";
        String driveId = pickAliDriveId(json);
        long expiresIn = json.optLong("expires_in", 7200L);

        // Persist rotated refresh_token cleanly into NetdiskStore so future launches stay logged
        // in!
        if (!newRt.isEmpty() && !newRt.equals(rt)) {
            NetdiskStore.setCredential(
                    store, NetdiskStore.DRIVE_ALI, "ali_token=" + newRt, ownerId);
        } else if (!ownerId.isEmpty()) {
            NetdiskStore.recordVerifiedOwner(
                    store, NetdiskStore.DRIVE_ALI, ownerId, "ali_token=" + effectiveRt);
        }
        AliSession fresh =
                new AliSession(
                        accessToken,
                        driveId,
                        userId,
                        effectiveRt,
                        System.currentTimeMillis() + Math.max(300L, expiresIn) * 1000L);
        aliSession = fresh;
        return fresh;
    }

    private static String pickAliDriveId(JSONObject json) {
        String resourceDrive = json.optString("resource_drive_id", "").trim();
        if (!resourceDrive.isEmpty() && !"NO_ID".equalsIgnoreCase(resourceDrive)) {
            return resourceDrive;
        }
        String defDrive = json.optString("default_drive_id", "").trim();
        if (!defDrive.isEmpty()) return defDrive;
        return json.optString("backup_drive_id", "").trim();
    }

    private Map<String, String> aliHeaders(AliSession session) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + session.accessToken);
        h.put("Content-Type", "application/json; charset=UTF-8");
        h.put("Referer", endpoints.aliReferer);
        h.put("X-Canary", ALI_CANARY);
        h.put("x-device-id", NetdiskStore.sha256Hex("marco|" + session.userId).substring(0, 24));
        h.put("User-Agent", BAIDU_WEB_UA);
        return h;
    }

    private void checkAliAuthError(int httpCode, JSONObject json) throws PersonalCloudException {
        if (httpCode == 401) {
            aliSession = null;
            throw new PersonalCloudException("auth_expired", "阿里云盘登录已过期，请重新授权", true);
        }
        if (json == null) return;
        String code = json.optString("code", "").toLowerCase(Locale.ROOT);
        if (code.contains("token")
                || code.contains("unauthorized")
                || code.contains("accessdenied")) {
            aliSession = null;
            throw new PersonalCloudException("auth_expired", "阿里云盘授权已失效，请重新登录", true);
        }
    }

    private FolderPage listAli(String folderId, int page, String cursor) throws IOException {
        String cred = requireCredential(NetdiskStore.DRIVE_ALI);
        AliSession session = requireAliSession(cred);
        String targetFolder = folderId.isEmpty() ? "root" : folderId;

        // Support cursor directly OR indexed page stepping if cursor omitted for page > 1.
        String activeMarker = cursor == null ? "" : cursor.trim();
        int stepCount = (activeMarker.isEmpty() && page > 1) ? page : 1;
        JSONObject lastJson = null;
        for (int step = 0; step < stepCount; step++) {
            JSONObject body = new JSONObject();
            try {
                body.put("drive_id", session.driveId);
                body.put("parent_file_id", targetFolder);
                body.put("limit", 100);
                body.put("order_by", "name");
                body.put("order_direction", "ASC");
                if (!activeMarker.isEmpty()) body.put("marker", activeMarker);
            } catch (Exception ignored) {
            }
            HttpRes res =
                    httpRequest(
                            "POST",
                            endpoints.aliApiBase + "/adrive/v3/file/list",
                            aliHeaders(session),
                            body.toString(),
                            null);
            JSONObject json = parseJsonOrThrow(res, "阿里云盘");
            checkAliAuthError(res.code, json);
            if (res.code >= 400) {
                throw new PersonalCloudException(
                        "list_failed",
                        "阿里云盘目录读取失败：" + json.optString("message", "HTTP " + res.code),
                        false);
            }
            if (json.optJSONArray("items") == null) throw new IOException("无法核对阿里云盘目录");
            lastJson = json;
            activeMarker = json.optString("next_marker", "").trim();
            if (step + 1 < stepCount && activeMarker.isEmpty()) {
                // Reached end before requested page
                String accountId = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_ALI);
                return new FolderPage(
                        NetdiskStore.DRIVE_ALI,
                        targetFolder,
                        page,
                        false,
                        "",
                        accountId,
                        session.driveId,
                        Collections.<CloudItem>emptyList());
            }
        }

        String accountId = NetdiskStore.getAccountId(store, NetdiskStore.DRIVE_ALI);
        JSONArray arr = lastJson != null ? lastJson.optJSONArray("items") : null;
        List<CloudItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = "folder".equalsIgnoreCase(row.optString("type", ""));
                String cat = row.optString("category", "");
                String name = row.optString("name", "").trim();
                String fid = row.optString("file_id", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                if (!isDir && !"video".equalsIgnoreCase(cat) && !isVideoFileName(name)) continue;
                long size = row.optLong("size", 0L);
                String thumb = row.optString("thumbnail", "");
                items.add(
                        new CloudItem(
                                NetdiskStore.DRIVE_ALI,
                                fid,
                                name,
                                "",
                                session.driveId,
                                accountId,
                                isDir,
                                size,
                                thumb));
            }
        }
        String nextMarker = lastJson != null ? lastJson.optString("next_marker", "").trim() : "";
        return new FolderPage(
                NetdiskStore.DRIVE_ALI,
                targetFolder,
                page,
                !nextMarker.isEmpty(),
                nextMarker,
                accountId,
                session.driveId,
                items);
    }

    private ResolvedMedia resolveAli(CloudItem item) throws IOException {
        String cred = requireCredential(NetdiskStore.DRIVE_ALI);
        AliSession session = requireAliSession(cred);
        String driveId =
                (item.driveId != null && !item.driveId.isEmpty()) ? item.driveId : session.driveId;
        Map<String, String> mediaHeaders = new LinkedHashMap<>();
        mediaHeaders.put("Referer", endpoints.aliReferer);
        mediaHeaders.put("User-Agent", BAIDU_WEB_UA);

        List<PlayVariant> variants = new ArrayList<>();

        // 1. Direct download URL (原画)
        JSONObject dlReq = new JSONObject();
        try {
            dlReq.put("drive_id", driveId);
            dlReq.put("file_id", item.fid);
            dlReq.put("expire_sec", 14400);
        } catch (Exception ignored) {
        }
        HttpRes dlRes =
                httpRequest(
                        "POST",
                        endpoints.aliPdsBase + "/v2/file/get_download_url",
                        aliHeaders(session),
                        dlReq.toString(),
                        null);
        JSONObject dlJson = parseJsonSafe(dlRes.body);
        checkAliAuthError(dlRes.code, dlJson);
        if (dlJson != null) {
            String u = dlJson.optString("url", "").trim();
            if (!u.isEmpty()) variants.add(new PlayVariant("原画", u, mediaHeaders, false));
        }

        // 2. Live transcoding variants (sorted by height desc)
        JSONObject previewReq = new JSONObject();
        try {
            previewReq.put("drive_id", driveId);
            previewReq.put("file_id", item.fid);
            previewReq.put("category", "live_transcoding");
            previewReq.put("get_subtitle_info", true);
            previewReq.put("url_expire_sec", 14400);
        } catch (Exception ignored) {
        }
        try {
            HttpRes pRes =
                    httpRequest(
                            "POST",
                            endpoints.aliApiBase + "/v2/file/get_video_preview_play_info",
                            aliHeaders(session),
                            previewReq.toString(),
                            null);
            JSONObject pJson = parseJsonSafe(pRes.body);
            checkAliAuthError(pRes.code, pJson);
            JSONObject playInfo =
                    pJson != null ? pJson.optJSONObject("video_preview_play_info") : null;
            JSONArray tasks =
                    playInfo != null ? playInfo.optJSONArray("live_transcoding_task_list") : null;
            if (tasks != null) {
                List<JSONObject> validTasks = new ArrayList<>();
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t != null && !t.optString("url", "").trim().isEmpty()) {
                        validTasks.add(t);
                    }
                }
                Collections.sort(
                        validTasks,
                        new Comparator<JSONObject>() {
                            @Override
                            public int compare(JSONObject a, JSONObject b) {
                                return Integer.compare(
                                        b.optInt("template_height", 0),
                                        a.optInt("template_height", 0));
                            }
                        });
                for (JSONObject t : validTasks) {
                    String u = t.optString("url", "").trim();
                    int h = t.optInt("template_height", 0);
                    String id = t.optString("template_id", "");
                    String label = h > 0 ? (h + "P") : (id.isEmpty() ? "转码" : id);
                    variants.add(new PlayVariant(label, u, mediaHeaders, false));
                }
            }
        } catch (PersonalCloudException reauth) {
            throw reauth;
        } catch (IOException ignored) {
        }

        if (variants.isEmpty()) {
            throw new PersonalCloudException("resolve_failed", "未能获取阿里云盘播放地址", false);
        }
        return wrapWithLease(NetdiskStore.DRIVE_ALI, item, variants);
    }

    // =========================================================================
    // Lease Wrapping & Live Account Guard
    // =========================================================================

    private ResolvedMedia wrapWithLease(
            final String provider, CloudItem item, List<PlayVariant> variants) throws IOException {
        final String activeAccountId = NetdiskStore.getAccountId(store, provider);
        PlayVariant primary = variants.get(0);
        CloudMediaProxy.Lease lease = null;
        String effectiveUrl = primary.url;
        Map<String, String> effectiveHeaders = new LinkedHashMap<>(primary.headers);

        if (primary.useProxy) {
            CloudMediaProxy proxy = customProxy != null ? customProxy : CloudMediaProxy.shared();
            CloudMediaProxy.AccessGuard guard =
                    new CloudMediaProxy.AccessGuard() {
                        @Override
                        public boolean isCurrent() {
                            return NetdiskStore.isLoggedIn(store, provider)
                                    && NetdiskStore.getAccountAliases(store, provider)
                                            .contains(activeAccountId);
                        }
                    };
            lease = proxy.createLease(primary.url, primary.headers, guard);
            effectiveUrl = proxy.leaseUrl(lease);
            effectiveHeaders = Collections.emptyMap();
        }

        return new ResolvedMedia(
                provider,
                activeAccountId,
                item.name,
                effectiveUrl,
                effectiveHeaders,
                variants,
                lease);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    static boolean isVideoFileName(String name) {
        if (name == null) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot >= name.length() - 1) return false;
        return VIDEO_EXTS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    static String formatFileSize(long bytes) {
        if (bytes <= 0L) return "";
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return (bytes / 1024L) + " KB";
    }

    private static final class HttpRes {
        final int code;
        final String body;

        final String location;

        HttpRes(int code, String body, String location) {
            this.location = location;
            this.code = code;
            this.body = body;
        }
    }

    private static HttpRes httpRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            String jsonBody,
            Map<String, String> cookieJar)
            throws IOException {
        return httpRequest(method, urlStr, headers, jsonBody, cookieJar, 20000);
    }

    private static HttpRes httpRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            String jsonBody,
            Map<String, String> cookieJar,
            int timeout)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        try {
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(Math.min(15000, timeout));
            conn.setReadTimeout(timeout);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (jsonBody != null && ("POST".equals(method) || "PUT".equals(method))) {
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(payload.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(payload);
                }
            }
            int code = conn.getResponseCode();
            NetdiskAuthService.collectSetCookies(conn, cookieJar);
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream != null ? readUtf8(stream, 4 * 1024 * 1024) : "";
            return new HttpRes(
                    code, body, code >= 300 && code < 400 ? conn.getHeaderField("Location") : null);
        } finally {
            conn.disconnect();
        }
    }

    private static String readUtf8(InputStream in, int maxBytes) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = s.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("响应过大");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONObject parseJsonSafe(String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            return new JSONObject(body.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static JSONObject parseJsonOrThrow(HttpRes res, String providerLabel)
            throws PersonalCloudException {
        JSONObject obj = parseJsonSafe(res.body);
        if (obj != null) return obj;
        if (res.code == 401 || res.code == 403) {
            throw new PersonalCloudException("auth_expired", providerLabel + "登录已过期，请重新授权", true);
        }
        throw new PersonalCloudException(
                "bad_response", providerLabel + "返回了无效响应（HTTP " + res.code + "）", false);
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    // ---- Config Backup Upload / List / Download across Logged-In Personal Netdisks ----

    static final String BACKUP_FOLDER_NAME = "MarcoMovieBackups";

    static final class BackupFileEntry {
        final String driveKey;
        final String name;
        final String fileId;
        final String path;
        final long size;
        final long modifiedAt;

        BackupFileEntry(
                String driveKey,
                String name,
                String fileId,
                String path,
                long size,
                long modifiedAt) {
            this.driveKey = driveKey == null ? "" : driveKey;
            this.name = name == null ? "" : name;
            this.fileId = fileId == null ? "" : fileId;
            this.path = path == null ? "" : path;
            this.size = size;
            this.modifiedAt = modifiedAt;
        }
    }

    void uploadConfigBackup(String driveKey, String fileName, byte[] jsonBytes) throws IOException {
        String dk = NetdiskStore.normalizeDriveKey(driveKey);
        if (jsonBytes == null || jsonBytes.length == 0) {
            throw new IOException("备份内容为空");
        }
        String safeName =
                (fileName == null || fileName.trim().isEmpty())
                        ? "MarcoMovie-mobile-backup.json"
                        : fileName.trim().replace('/', '_').replace('\\', '_');
        if (!safeName.toLowerCase(Locale.ROOT).endsWith(".json")) safeName += ".json";
        switch (dk) {
            case NetdiskStore.DRIVE_ALI:
                uploadAliBackup(safeName, jsonBytes);
                return;
            case NetdiskStore.DRIVE_BAIDU:
                uploadBaiduBackup(safeName, jsonBytes);
                return;
            case NetdiskStore.DRIVE_QUARK:
                uploadQuarkOrUcBackup(false, safeName, jsonBytes);
                return;
            case NetdiskStore.DRIVE_UC:
                uploadQuarkOrUcBackup(true, safeName, jsonBytes);
                return;
            default:
                throw new IOException("当前网盘暂不支持直接配置备份：" + driveKey);
        }
    }

    List<BackupFileEntry> listConfigBackups(String driveKey) throws IOException {
        String dk = NetdiskStore.normalizeDriveKey(driveKey);
        switch (dk) {
            case NetdiskStore.DRIVE_ALI:
                return listAliBackups();
            case NetdiskStore.DRIVE_BAIDU:
                return listBaiduBackups();
            case NetdiskStore.DRIVE_QUARK:
                return listQuarkOrUcBackups(false);
            case NetdiskStore.DRIVE_UC:
                return listQuarkOrUcBackups(true);
            default:
                throw new IOException("当前网盘暂不支持读取配置备份：" + driveKey);
        }
    }

    String downloadConfigBackup(String driveKey, BackupFileEntry entry) throws IOException {
        if (entry == null) throw new IOException("未指定备份文件");
        String dk = NetdiskStore.normalizeDriveKey(driveKey);
        switch (dk) {
            case NetdiskStore.DRIVE_ALI:
                return downloadAliBackup(entry);
            case NetdiskStore.DRIVE_BAIDU:
                return downloadBaiduBackup(entry);
            case NetdiskStore.DRIVE_QUARK:
                return downloadQuarkOrUcBackup(false, entry);
            case NetdiskStore.DRIVE_UC:
                return downloadQuarkOrUcBackup(true, entry);
            default:
                throw new IOException("当前网盘暂不支持下载配置备份：" + driveKey);
        }
    }

    // -- Aliyun Drive backup --

    private String ensureAliBackupFolder(AliSession session, boolean createIfMissing)
            throws IOException {
        String marker = "";
        for (int page = 0; page < 20; page++) {
            JSONObject listBody = new JSONObject();
            try {
                listBody.put("drive_id", session.driveId);
                listBody.put("parent_file_id", "root");
                listBody.put("limit", 100);
                listBody.put("type", "folder");
                if (!marker.isEmpty()) listBody.put("marker", marker);
            } catch (Exception ignored) {
            }
            HttpRes res =
                    httpRequest(
                            "POST",
                            endpoints.aliApiBase + "/adrive/v3/file/list",
                            aliHeaders(session),
                            listBody.toString(),
                            null);
            JSONObject json = parseJsonOrThrow(res, "阿里云盘");
            checkAliAuthError(res.code, json);
            if (res.code >= 400) {
                throw new IOException("阿里云盘读取根目录失败（HTTP " + res.code + "）");
            }
            JSONArray items = json.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject row = items.optJSONObject(i);
                    if (row != null
                            && "folder".equals(row.optString("type", ""))
                            && BACKUP_FOLDER_NAME.equals(row.optString("name", ""))) {
                        String fid = row.optString("file_id", "").trim();
                        if (!fid.isEmpty()) return fid;
                    }
                }
            }
            String nextMarker = json.optString("next_marker", "").trim();
            if (nextMarker.isEmpty() || nextMarker.equals(marker)) break;
            marker = nextMarker;
        }
        if (!createIfMissing) return "";
        JSONObject mkBody = new JSONObject();
        try {
            mkBody.put("drive_id", session.driveId);
            mkBody.put("parent_file_id", "root");
            mkBody.put("name", BACKUP_FOLDER_NAME);
            mkBody.put("type", "folder");
            mkBody.put("check_name_mode", "refuse");
        } catch (Exception ignored) {
        }
        HttpRes mkRes =
                httpRequest(
                        "POST",
                        endpoints.aliPdsBase + "/adrive/v2/file/createWithFolders",
                        aliHeaders(session),
                        mkBody.toString(),
                        null);
        JSONObject mkJson = parseJsonOrThrow(mkRes, "阿里云盘");
        checkAliAuthError(mkRes.code, mkJson);
        String createdId = mkJson.optString("file_id", "").trim();
        if (createdId.isEmpty()) throw new IOException("阿里云盘创建备份目录失败");
        return createdId;
    }

    private void uploadAliBackup(String fileName, byte[] data) throws IOException {
        AliSession session = requireAliSession(requireCredential(NetdiskStore.DRIVE_ALI));
        String folderId = ensureAliBackupFolder(session, true);
        JSONObject createBody = new JSONObject();
        try {
            createBody.put("drive_id", session.driveId);
            createBody.put("parent_file_id", folderId);
            createBody.put("name", fileName);
            createBody.put("type", "file");
            createBody.put("check_name_mode", "auto_rename");
            createBody.put("size", data.length);
            createBody.put(
                    "part_info_list", new JSONArray().put(new JSONObject().put("part_number", 1)));
        } catch (Exception ignored) {
        }
        HttpRes createRes =
                httpRequest(
                        "POST",
                        endpoints.aliPdsBase + "/adrive/v2/file/createWithFolders",
                        aliHeaders(session),
                        createBody.toString(),
                        null);
        JSONObject createJson = parseJsonOrThrow(createRes, "阿里云盘");
        checkAliAuthError(createRes.code, createJson);
        String fileId = createJson.optString("file_id", "").trim();
        String uploadId = createJson.optString("upload_id", "").trim();
        JSONArray parts = createJson.optJSONArray("part_info_list");
        String uploadUrl =
                parts != null && parts.length() > 0 && parts.optJSONObject(0) != null
                        ? parts.optJSONObject(0).optString("upload_url", "").trim()
                        : "";
        if (fileId.isEmpty() || uploadUrl.isEmpty()) {
            throw new IOException(
                    "阿里云盘创建上传任务失败：" + createJson.optString("message", "缺少 upload_url"));
        }
        Map<String, String> putHdrs = new LinkedHashMap<>();
        putHdrs.put("Content-Type", "");
        putBinaryBytes(uploadUrl, putHdrs, data);

        JSONObject doneBody = new JSONObject();
        try {
            doneBody.put("drive_id", session.driveId);
            doneBody.put("file_id", fileId);
            doneBody.put("upload_id", uploadId);
        } catch (Exception ignored) {
        }
        HttpRes doneRes =
                httpRequest(
                        "POST",
                        endpoints.aliPdsBase + "/v2/file/complete",
                        aliHeaders(session),
                        doneBody.toString(),
                        null);
        JSONObject doneJson = parseJsonOrThrow(doneRes, "阿里云盘");
        checkAliAuthError(doneRes.code, doneJson);
        if (doneRes.code >= 400) {
            throw new IOException("阿里云盘完成上传失败（HTTP " + doneRes.code + "）");
        }
    }

    private List<BackupFileEntry> listAliBackups() throws IOException {
        AliSession session = requireAliSession(requireCredential(NetdiskStore.DRIVE_ALI));
        String folderId = ensureAliBackupFolder(session, false);
        if (folderId.isEmpty()) return Collections.emptyList();
        JSONObject body = new JSONObject();
        try {
            body.put("drive_id", session.driveId);
            body.put("parent_file_id", folderId);
            body.put("limit", 50);
            body.put("order_by", "updated_at");
            body.put("order_direction", "DESC");
        } catch (Exception ignored) {
        }
        HttpRes res =
                httpRequest(
                        "POST",
                        endpoints.aliApiBase + "/adrive/v3/file/list",
                        aliHeaders(session),
                        body.toString(),
                        null);
        JSONObject json = parseJsonOrThrow(res, "阿里云盘");
        checkAliAuthError(res.code, json);
        if (res.code >= 400) {
            throw new IOException("阿里云盘读取备份目录失败（HTTP " + res.code + "）");
        }
        List<BackupFileEntry> out = new ArrayList<>();
        JSONArray items = json.optJSONArray("items");
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row == null || "folder".equals(row.optString("type", ""))) continue;
                String name = row.optString("name", "").trim();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) continue;
                String fid = row.optString("file_id", "").trim();
                if (fid.isEmpty()) continue;
                long updatedMs = parseIsoTimestampMs(row.optString("updated_at", ""));
                out.add(
                        new BackupFileEntry(
                                NetdiskStore.DRIVE_ALI,
                                name,
                                fid,
                                "/" + BACKUP_FOLDER_NAME + "/" + name,
                                row.optLong("size", 0L),
                                updatedMs));
            }
        }
        return out;
    }

    private String downloadAliBackup(BackupFileEntry entry) throws IOException {
        AliSession session = requireAliSession(requireCredential(NetdiskStore.DRIVE_ALI));
        JSONObject req = new JSONObject();
        try {
            req.put("drive_id", session.driveId);
            req.put("file_id", entry.fileId);
            req.put("expire_sec", 600);
        } catch (Exception ignored) {
        }
        HttpRes res =
                httpRequest(
                        "POST",
                        endpoints.aliPdsBase + "/v2/file/get_download_url",
                        aliHeaders(session),
                        req.toString(),
                        null);
        JSONObject json = parseJsonOrThrow(res, "阿里云盘");
        checkAliAuthError(res.code, json);
        String url = json.optString("url", "").trim();
        if (url.isEmpty()) throw new IOException("阿里云盘未返回备份文件下载地址");
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Referer", endpoints.aliReferer);
        hdrs.put("User-Agent", BAIDU_WEB_UA);
        return fetchBackupText(url, hdrs);
    }

    // -- Baidu Netdisk backup --

    private void uploadBaiduBackup(String fileName, byte[] data) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_BAIDU);
        String targetPath = "/" + BACKUP_FOLDER_NAME + "/" + fileName;
        String url =
                "https://c.pcs.baidu.com/rest/2.0/pcs/file?method=upload&app_id=250528&ondup=overwrite&path="
                        + urlEncode(targetPath);
        String boundary = "----MarcoBackup" + System.currentTimeMillis();
        ByteArrayOutputStream form = new ByteArrayOutputStream(data.length + 512);
        String safeDispName =
                fileName == null
                        ? "backup.json"
                        : fileName.replace("\"", "_")
                                .replace("\r", "")
                                .replace("\n", "")
                                .replace("\\", "_");
        String partHeader =
                "--"
                        + boundary
                        + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                        + safeDispName
                        + "\"\r\nContent-Type: application/json\r\n\r\n";
        form.write(partHeader.getBytes(StandardCharsets.UTF_8));
        form.write(data);
        form.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        byte[] payload = form.toByteArray();

        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(url));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(25_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Cookie", cookie);
            conn.setRequestProperty("User-Agent", BAIDU_WEB_UA);
            conn.setRequestProperty("Referer", endpoints.baiduPanBase + "/");
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = in != null ? readUtf8(in, 256 * 1024) : "";
            JSONObject json = parseJsonSafe(body);
            checkBaiduAuthError(code, json);
            if (code < 200 || code >= 300 || (json != null && json.optInt("error_code", 0) != 0)) {
                throw new IOException(
                        "百度网盘备份上传失败："
                                + (json != null
                                        ? json.optString("error_msg", "HTTP " + code)
                                        : ("HTTP " + code)));
            }
        } finally {
            conn.disconnect();
        }
    }

    private List<BackupFileEntry> listBaiduBackups() throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_BAIDU);
        String url =
                endpoints.baiduPanBase
                        + "/api/list?dir="
                        + urlEncode("/" + BACKUP_FOLDER_NAME)
                        + "&order=time&desc=1&start=0&limit=50&web=1&showempty=0";
        HttpRes res = httpRequest("GET", url, baiduHeaders(cookie, BAIDU_WEB_UA), null, null);
        JSONObject json = parseJsonOrThrow(res, "百度网盘");
        checkBaiduAuthError(res.code, json);
        int errno = json.optInt("errno", 0);
        if (errno == -9) return Collections.emptyList(); // folder does not exist yet
        if (errno != 0) throw new IOException("百度网盘读取备份目录失败（errno=" + errno + "）");
        List<BackupFileEntry> out = new ArrayList<>();
        JSONArray list = json.optJSONArray("list");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null || row.optInt("isdir", 0) == 1) continue;
                String name = row.optString("server_filename", "").trim();
                String path = row.optString("path", "").trim();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) continue;
                String fsId = String.valueOf(row.optLong("fs_id", 0L));
                out.add(
                        new BackupFileEntry(
                                NetdiskStore.DRIVE_BAIDU,
                                name,
                                fsId,
                                path,
                                row.optLong("size", 0L),
                                row.optLong("server_mtime", 0L) * 1000L));
            }
        }
        return out;
    }

    private String downloadBaiduBackup(BackupFileEntry entry) throws IOException {
        String cookie = requireCredential(NetdiskStore.DRIVE_BAIDU);
        Map<String, String> mediaHeaders = baiduHeaders(cookie, BAIDU_MEDIA_UA);
        String dlUrl = "";
        if (entry.fileId != null && entry.fileId.matches("\\d+")) {
            String metaUrl =
                    endpoints.baiduPanBase
                            + "/api/filemetas?dlink=1&fsids="
                            + urlEncode("[" + entry.fileId + "]");
            HttpRes mRes = httpRequest("GET", metaUrl, mediaHeaders, null, null);
            JSONObject mJson = parseJsonSafe(mRes.body);
            checkBaiduAuthError(mRes.code, mJson);
            JSONArray info = mJson != null ? mJson.optJSONArray("info") : null;
            if (info != null && info.length() > 0 && info.optJSONObject(0) != null) {
                dlUrl = info.optJSONObject(0).optString("dlink", "").trim();
            }
        }
        if (dlUrl.isEmpty() && !entry.path.isEmpty()) {
            dlUrl =
                    endpoints.baiduPcsBase
                            + "/rest/2.0/pcs/file?method=download&app_id=250528&path="
                            + urlEncode(entry.path);
        }
        if (dlUrl.isEmpty()) throw new IOException("无法获取百度网盘备份文件地址");
        return fetchBackupText(dlUrl, mediaHeaders);
    }

    // -- Quark & UC shared backup --

    private HttpRes quarkOrUcJsonPost(
            boolean isUc, String url, String body, Map<String, String> cookies) throws IOException {
        Map<String, String> hdrs = isUc ? ucHeaders() : quarkCookieHeaders(cookies, true);
        hdrs.put("Content-Type", "application/json; charset=UTF-8");
        HttpRes res = httpRequest("POST", url, hdrs, body, cookies);
        JSONObject json = parseJsonSafe(res.body);
        if (isUc) {
            checkUcAuthError(res.code, json);
        } else {
            checkQuarkAuthFailure(res);
            if (isQuarkPreconditionFailed(res, json)) {
                refreshQuarkPuus(cookies);
                Map<String, String> retryHdrs = quarkCookieHeaders(cookies, true, QUARK_UA_V3);
                retryHdrs.put("Content-Type", "application/json; charset=UTF-8");
                res = httpRequest("POST", url, retryHdrs, body, cookies);
                checkQuarkAuthFailure(res);
            }
        }
        return res;
    }

    private String ensureQuarkOrUcBackupFolder(
            boolean isUc, Map<String, String> cookies, boolean createIfMissing) throws IOException {
        String base = isUc ? endpoints.ucApiBase : endpoints.quarkDriveBase;
        String pr = isUc ? "UCBrowser" : "ucpro";
        String sortUrl =
                base
                        + "/1/clouddrive/file/sort?pr="
                        + pr
                        + "&fr=pc&pdir_fid=0&_page=1&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
        Map<String, String> hdrs = isUc ? ucHeaders() : quarkCookieHeaders(cookies, false);
        HttpRes res = httpRequest("GET", sortUrl, hdrs, null, cookies);
        JSONObject json = parseJsonSafe(res.body);
        if (isUc) {
            checkUcAuthError(res.code, json);
        } else {
            checkQuarkAuthFailure(res);
            if (isQuarkPreconditionFailed(res, json)) {
                refreshQuarkPuus(cookies);
                res =
                        httpRequest(
                                "GET",
                                sortUrl,
                                quarkCookieHeaders(cookies, false, QUARK_UA_V3),
                                null,
                                cookies);
                checkQuarkAuthFailure(res);
                json = parseJsonSafe(res.body);
            }
        }
        JSONObject data = json != null ? json.optJSONObject("data") : null;
        JSONArray rows = data != null ? data.optJSONArray("list") : null;
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir && BACKUP_FOLDER_NAME.equals(row.optString("file_name", ""))) {
                    String fid = row.optString("fid", "").trim();
                    if (!fid.isEmpty()) return fid;
                }
            }
        }
        if (!createIfMissing) return "";
        String mkUrl = base + "/1/clouddrive/file?pr=" + pr + "&fr=pc";
        JSONObject mkBody = new JSONObject();
        try {
            mkBody.put("pdir_fid", "0");
            mkBody.put("file_name", BACKUP_FOLDER_NAME);
            mkBody.put("dir_path", "");
            mkBody.put("dir_init_lock", false);
        } catch (Exception ignored) {
        }
        HttpRes mkRes = quarkOrUcJsonPost(isUc, mkUrl, mkBody.toString(), cookies);
        JSONObject mkJson = parseJsonSafe(mkRes.body);
        JSONObject mkData = mkJson != null ? mkJson.optJSONObject("data") : null;
        String fid = mkData != null ? mkData.optString("fid", "").trim() : "";
        if (fid.isEmpty()) throw new IOException((isUc ? "UC网盘" : "夸克网盘") + "创建备份目录失败");
        return fid;
    }

    private void uploadQuarkOrUcBackup(boolean isUc, String fileName, byte[] data)
            throws IOException {
        String label = isUc ? "UC网盘" : "夸克网盘";
        Map<String, String> cookies;
        if (isUc) {
            prepareUcSession(requireCredential(NetdiskStore.DRIVE_UC));
            cookies = ucSession.cookies;
        } else {
            cookies =
                    new LinkedHashMap<>(
                            NetdiskStore.parseCookieMap(
                                    requireCredential(NetdiskStore.DRIVE_QUARK)));
        }
        String folderFid = ensureQuarkOrUcBackupFolder(isUc, cookies, true);
        String base = isUc ? endpoints.ucApiBase : endpoints.quarkDriveBase;
        String pr = isUc ? "UCBrowser" : "ucpro";
        String md5Hex = digestHex("MD5", data);
        String sha1Hex = digestHex("SHA-1", data);
        long now = System.currentTimeMillis();

        // Step 1: /upload/pre
        JSONObject preBody = new JSONObject();
        try {
            preBody.put("ccp_hash_update", true);
            preBody.put("dir_name", "");
            preBody.put("file_name", fileName);
            preBody.put("format_type", "application/json");
            preBody.put("l_created_at", now);
            preBody.put("l_updated_at", now);
            preBody.put("pdir_fid", folderFid);
            preBody.put("size", data.length);
        } catch (Exception ignored) {
        }
        HttpRes preRes =
                quarkOrUcJsonPost(
                        isUc,
                        base + "/1/clouddrive/file/upload/pre?pr=" + pr + "&fr=pc",
                        preBody.toString(),
                        cookies);
        JSONObject preJson = parseJsonOrThrow(preRes, label);
        JSONObject preData = preJson.optJSONObject("data");
        if (preData == null) throw new IOException(label + "预上传失败");
        if (preData.optBoolean("finish", false)) return;

        String taskId = preData.optString("task_id", "").trim();
        String uploadId = preData.optString("upload_id", "").trim();
        String objKey = preData.optString("obj_key", "").trim().replaceFirst("^/+", "");
        String bucket = preData.optString("bucket", "").trim();
        String uploadUrlHost =
                preData.optString("upload_url", "")
                        .trim()
                        .replaceFirst("^https?://", "")
                        .replaceAll("/+$", "");
        String authInfo = preData.optString("auth_info", "").trim();
        String callbackJson =
                preData.optJSONObject("callback") != null
                        ? preData.optJSONObject("callback").toString()
                        : "";
        if (taskId.isEmpty() || objKey.isEmpty() || bucket.isEmpty() || uploadUrlHost.isEmpty()) {
            throw new IOException(label + "预上传参数不完整");
        }

        // Step 2: /update/hash
        JSONObject hashBody = new JSONObject();
        try {
            hashBody.put("md5", md5Hex);
            hashBody.put("sha1", sha1Hex);
            hashBody.put("task_id", taskId);
        } catch (Exception ignored) {
        }
        HttpRes hashRes =
                quarkOrUcJsonPost(
                        isUc,
                        base + "/1/clouddrive/file/update/hash?pr=" + pr + "&fr=pc",
                        hashBody.toString(),
                        cookies);
        JSONObject hashJson = parseJsonSafe(hashRes.body);
        if (hashJson != null
                && hashJson.optJSONObject("data") != null
                && hashJson.optJSONObject("data").optBoolean("finish", false)) {
            return;
        }

        // Step 3: /upload/auth -> OSS PUT
        String ossDate = formatRfc1123GmtNow();
        String ossUa = "aliyun-sdk-js/6.6.1 Chrome 122.0.0.0 on Android";
        String ossCanonical =
                "PUT\n\napplication/json\n"
                        + ossDate
                        + "\nx-oss-date:"
                        + ossDate
                        + "\nx-oss-user-agent:"
                        + ossUa
                        + "\n/"
                        + bucket
                        + "/"
                        + objKey
                        + "?partNumber=1&uploadId="
                        + uploadId;
        JSONObject authBody = new JSONObject();
        try {
            authBody.put("auth_info", authInfo);
            authBody.put("auth_meta", ossCanonical);
            authBody.put("task_id", taskId);
        } catch (Exception ignored) {
        }
        HttpRes authRes =
                quarkOrUcJsonPost(
                        isUc,
                        base + "/1/clouddrive/file/upload/auth?pr=" + pr + "&fr=pc",
                        authBody.toString(),
                        cookies);
        JSONObject authJson = parseJsonOrThrow(authRes, label);
        JSONObject authData = authJson.optJSONObject("data");
        String authKey = authData != null ? authData.optString("auth_key", "").trim() : "";
        if (authKey.isEmpty()) throw new IOException(label + "获取上传签名失败");

        String partUrl =
                "https://"
                        + bucket
                        + "."
                        + uploadUrlHost
                        + "/"
                        + objKey
                        + "?partNumber=1&uploadId="
                        + urlEncode(uploadId);
        Map<String, String> ossHdrs = new LinkedHashMap<>();
        ossHdrs.put("Authorization", authKey);
        ossHdrs.put("Content-Type", "application/json");
        ossHdrs.put("x-oss-date", ossDate);
        ossHdrs.put("x-oss-user-agent", ossUa);
        String etag = putBinaryBytes(partUrl, ossHdrs, data);

        // Step 4: OSS CompleteMultipartUpload
        String cleanEtag = etag == null ? "" : etag.replace("\"", "").trim();
        String completeXml =
                "<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>\""
                        + cleanEtag
                        + "\"</ETag></Part></CompleteMultipartUpload>";
        byte[] xmlBytes = completeXml.getBytes(StandardCharsets.UTF_8);
        String xmlMd5B64 =
                android.util.Base64.encodeToString(
                        digestRaw("MD5", xmlBytes), android.util.Base64.NO_WRAP);
        String cbB64 =
                callbackJson.isEmpty()
                        ? ""
                        : android.util.Base64.encodeToString(
                                callbackJson.getBytes(StandardCharsets.UTF_8),
                                android.util.Base64.NO_WRAP);
        String completeDate = formatRfc1123GmtNow();
        StringBuilder compMeta = new StringBuilder();
        compMeta.append("POST\n")
                .append(xmlMd5B64)
                .append("\napplication/xml\n")
                .append(completeDate);
        if (!cbB64.isEmpty()) compMeta.append("\nx-oss-callback:").append(cbB64);
        compMeta.append("\nx-oss-date:").append(completeDate);
        compMeta.append("\nx-oss-user-agent:").append(ossUa);
        compMeta.append("\n/")
                .append(bucket)
                .append("/")
                .append(objKey)
                .append("?uploadId=")
                .append(uploadId);

        JSONObject auth2Body = new JSONObject();
        try {
            auth2Body.put("auth_info", authInfo);
            auth2Body.put("auth_meta", compMeta.toString());
            auth2Body.put("task_id", taskId);
        } catch (Exception ignored) {
        }
        HttpRes auth2Res =
                quarkOrUcJsonPost(
                        isUc,
                        base + "/1/clouddrive/file/upload/auth?pr=" + pr + "&fr=pc",
                        auth2Body.toString(),
                        cookies);
        JSONObject auth2Json = parseJsonOrThrow(auth2Res, label);
        String authKey2 =
                auth2Json.optJSONObject("data") != null
                        ? auth2Json.optJSONObject("data").optString("auth_key", "").trim()
                        : "";
        if (authKey2.isEmpty()) throw new IOException(label + "完成上传签名失败");
        Map<String, String> compHdrs = new LinkedHashMap<>();
        compHdrs.put("Authorization", authKey2);
        compHdrs.put("Content-Type", "application/xml");
        compHdrs.put("Content-MD5", xmlMd5B64);
        if (!cbB64.isEmpty()) compHdrs.put("x-oss-callback", cbB64);
        compHdrs.put("x-oss-date", completeDate);
        compHdrs.put("x-oss-user-agent", ossUa);
        postBinaryBytes(
                "https://"
                        + bucket
                        + "."
                        + uploadUrlHost
                        + "/"
                        + objKey
                        + "?uploadId="
                        + urlEncode(uploadId),
                compHdrs,
                xmlBytes);

        // Step 5: /upload/finish
        JSONObject finBody = new JSONObject();
        try {
            finBody.put("obj_key", objKey);
            finBody.put("task_id", taskId);
        } catch (Exception ignored) {
        }
        HttpRes finRes =
                quarkOrUcJsonPost(
                        isUc,
                        base + "/1/clouddrive/file/upload/finish?pr=" + pr + "&fr=pc",
                        finBody.toString(),
                        cookies);
        JSONObject finJson = parseJsonSafe(finRes.body);
        if (finRes.code >= 400 || (finJson != null && finJson.optInt("status", 200) >= 400)) {
            throw new IOException(label + "确认备份文件失败（HTTP " + finRes.code + "）");
        }
    }

    private List<BackupFileEntry> listQuarkOrUcBackups(boolean isUc) throws IOException {
        Map<String, String> cookies;
        if (isUc) {
            prepareUcSession(requireCredential(NetdiskStore.DRIVE_UC));
            cookies = ucSession.cookies;
        } else {
            cookies =
                    new LinkedHashMap<>(
                            NetdiskStore.parseCookieMap(
                                    requireCredential(NetdiskStore.DRIVE_QUARK)));
        }
        String folderFid = ensureQuarkOrUcBackupFolder(isUc, cookies, false);
        if (folderFid.isEmpty()) return Collections.emptyList();
        String base = isUc ? endpoints.ucApiBase : endpoints.quarkDriveBase;
        String pr = isUc ? "UCBrowser" : "ucpro";
        String url =
                base
                        + "/1/clouddrive/file/sort?pr="
                        + pr
                        + "&fr=pc&pdir_fid="
                        + urlEncode(folderFid)
                        + "&_page=1&_size=50&_fetch_total=1&_fetch_sub_dirs=0&_sort=updated_at:desc";
        Map<String, String> hdrs = isUc ? ucHeaders() : quarkCookieHeaders(cookies, false);
        HttpRes res = httpRequest("GET", url, hdrs, null, cookies);
        JSONObject json = parseJsonSafe(res.body);
        if (isUc) {
            checkUcAuthError(res.code, json);
        } else {
            checkQuarkAuthFailure(res);
            if (isQuarkPreconditionFailed(res, json)) {
                refreshQuarkPuus(cookies);
                res =
                        httpRequest(
                                "GET",
                                url,
                                quarkCookieHeaders(cookies, false, QUARK_UA_V3),
                                null,
                                cookies);
                checkQuarkAuthFailure(res);
                json = parseJsonSafe(res.body);
            }
        }
        if (json == null) json = parseJsonOrThrow(res, isUc ? "UC网盘" : "夸克网盘");
        List<BackupFileEntry> out = new ArrayList<>();
        JSONObject data = json.optJSONObject("data");
        JSONArray rows = data != null ? data.optJSONArray("list") : null;
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir) continue;
                String name = row.optString("file_name", "").trim();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) continue;
                String fid = row.optString("fid", "").trim();
                if (fid.isEmpty()) continue;
                out.add(
                        new BackupFileEntry(
                                isUc ? NetdiskStore.DRIVE_UC : NetdiskStore.DRIVE_QUARK,
                                name,
                                fid,
                                "/" + BACKUP_FOLDER_NAME + "/" + name,
                                row.optLong("size", 0L),
                                row.optLong("updated_at", 0L)));
            }
        }
        return out;
    }

    private String downloadQuarkOrUcBackup(boolean isUc, BackupFileEntry entry) throws IOException {
        String label = isUc ? "UC网盘" : "夸克网盘";
        Map<String, String> cookies;
        String cookieRaw;
        if (isUc) {
            cookieRaw = requireCredential(NetdiskStore.DRIVE_UC);
            prepareUcSession(cookieRaw);
            cookies = ucSession.cookies;
        } else {
            cookieRaw = requireCredential(NetdiskStore.DRIVE_QUARK);
            cookies = new LinkedHashMap<>(NetdiskStore.parseCookieMap(cookieRaw));
        }
        String base = isUc ? endpoints.ucApiBase : endpoints.quarkDriveBase;
        String pr = isUc ? "UCBrowser" : "ucpro";
        String dlUrl = base + "/1/clouddrive/file/download?pr=" + pr + "&fr=pc";
        JSONObject dlBody = new JSONObject();
        try {
            dlBody.put("fids", new JSONArray().put(entry.fileId));
        } catch (Exception ignored) {
        }
        Map<String, String> reqHdrs = isUc ? ucHeaders() : quarkCookieHeaders(cookies, true);
        reqHdrs.put("Content-Type", "application/json; charset=UTF-8");
        String downloadUa = isUc ? UC_UA : QUARK_UA;
        HttpRes dlRes = httpRequest("POST", dlUrl, reqHdrs, dlBody.toString(), cookies);
        JSONObject dlJson = parseJsonSafe(dlRes.body);
        if (isUc) {
            checkUcAuthError(dlRes.code, dlJson);
        } else {
            checkQuarkAuthFailure(dlRes);
            if (isQuarkPreconditionFailed(dlRes, dlJson)) {
                refreshQuarkPuus(cookies);
                downloadUa = QUARK_UA_V3;
                reqHdrs = quarkCookieHeaders(cookies, true, downloadUa);
                dlRes = httpRequest("POST", dlUrl, reqHdrs, dlBody.toString(), cookies);
                checkQuarkAuthFailure(dlRes);
                dlJson = parseJsonSafe(dlRes.body);
            }
        }
        JSONArray data = dlJson != null ? dlJson.optJSONArray("data") : null;
        String directUrl =
                data != null && data.length() > 0 && data.optJSONObject(0) != null
                        ? data.optJSONObject(0).optString("download_url", "").trim()
                        : "";
        if (directUrl.isEmpty()) throw new IOException(label + "未返回备份下载地址");
        String refreshedCookie = NetdiskAuthService.formatCookieMap(cookies);
        Map<String, String> mediaHdrs = new LinkedHashMap<>();
        mediaHdrs.put("Cookie", refreshedCookie.isEmpty() ? cookieRaw : refreshedCookie);
        mediaHdrs.put("User-Agent", downloadUa);
        mediaHdrs.put("Referer", isUc ? (endpoints.ucOrigin + "/") : endpoints.quarkReferer);
        if (!isUc) mediaHdrs.put("Origin", quarkOrigin());
        return fetchBackupText(directUrl, mediaHdrs);
    }

    private static String fetchBackupText(String url, Map<String, String> headers)
            throws IOException {
        final int maxBytes = 16 * 1024 * 1024;
        String current = url;
        java.net.URI originUri = null;
        try {
            originUri = java.net.URI.create(url);
        } catch (Exception ignored) {
        }
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(current));
            try {
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(25_000);
                boolean sendAuth = true;
                if (hop > 0 && originUri != null) {
                    try {
                        java.net.URI curUri = java.net.URI.create(current);
                        sendAuth =
                                sameOrigin(originUri, curUri)
                                        || CloudMediaProxy.isSameVendorCloudRedirect(
                                                originUri, curUri);
                    } catch (Exception ignored) {
                        sendAuth = false;
                    }
                }
                if (headers != null) {
                    for (Map.Entry<String, String> e : headers.entrySet()) {
                        String k = e.getKey();
                        String v = e.getValue();
                        if (k == null || v == null) continue;
                        if (!sendAuth
                                && ("cookie".equalsIgnoreCase(k)
                                        || "authorization".equalsIgnoreCase(k)
                                        || "referer".equalsIgnoreCase(k)
                                        || "origin".equalsIgnoreCase(k))) {
                            continue;
                        }
                        conn.setRequestProperty(k, v);
                    }
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        throw new IOException("下载网盘备份重定向缺少目标地址（HTTP " + code + "）");
                    }
                    current = new URL(new URL(current), loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("下载网盘备份失败（HTTP " + code + "）");
                }
                InputStream in = conn.getInputStream();
                if (in == null) return "";
                try (InputStream stream = in) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int total = 0;
                    int n;
                    while ((n = stream.read(buf)) >= 0) {
                        total += n;
                        if (total > maxBytes) {
                            throw new IOException("网盘备份文件过大（超过 16MB 限制）");
                        }
                        out.write(buf, 0, n);
                    }
                    return out.toString(StandardCharsets.UTF_8.name());
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("下载网盘备份重定向次数过多");
    }

    private static boolean sameOrigin(java.net.URI a, java.net.URI b) {
        if (a == null || b == null) return false;
        String sa = a.getScheme() == null ? "" : a.getScheme().toLowerCase(Locale.ROOT);
        String sb = b.getScheme() == null ? "" : b.getScheme().toLowerCase(Locale.ROOT);
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        int pa = a.getPort() > 0 ? a.getPort() : ("https".equals(sa) ? 443 : 80);
        int pb = b.getPort() > 0 ? b.getPort() : ("https".equals(sb) ? 443 : 80);
        return !sa.isEmpty() && sa.equals(sb) && !ha.isEmpty() && ha.equals(hb) && pa == pb;
    }

    private static long parseIsoTimestampMs(String iso) {
        if (iso == null) return 0L;
        String s = iso.trim();
        if (s.isEmpty()) return 0L;
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd HH:mm:ss"
        };
        for (String p : patterns) {
            try {
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(p, Locale.US);
                fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                java.util.Date d = fmt.parse(s);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {
            }
        }
        return 0L;
    }

    private String putBinaryBytes(String url, Map<String, String> headers, byte[] data)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(url));
        try {
            conn.setRequestMethod("PUT");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(25_000);
            conn.setDoOutput(true);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            conn.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(data);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("云端对象写入失败（HTTP " + code + "）");
            }
            String etag = conn.getHeaderField("ETag");
            return etag == null ? "" : etag;
        } finally {
            conn.disconnect();
        }
    }

    private void postBinaryBytes(String url, Map<String, String> headers, byte[] data)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(url));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(25_000);
            conn.setDoOutput(true);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            conn.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(data);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300 || code == 203) {
                throw new IOException("云端合并上传失败（HTTP " + code + "）");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] digestRaw(String alg, byte[] data) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance(alg);
            return md.digest(data);
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static String digestHex(String alg, byte[] data) {
        byte[] raw = digestRaw(alg, data);
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String formatRfc1123GmtNow() {
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
        return fmt.format(new java.util.Date());
    }
}
