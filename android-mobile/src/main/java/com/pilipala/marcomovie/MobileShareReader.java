package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Read-only native share resolution. A selection carries identities, never a session or CDN URL.
 * Re-list before playing. Do not substitute a sibling or guess the first episode. */
final class MobileShareReader {
    static final String PREFIX = "mmshare:";
    static final String ALI_ORIGIN = "https://api.alipan.com";

    interface Transport {
        JSONObject request(String url, JSONObject body, Map<String, String> headers)
                throws Exception;
    }

    static final class Entry {
        final String id, parent, name;
        final long size;
        final boolean folder;
        final JSONObject raw;

        Entry(String id, String parent, String name, long size, boolean folder, JSONObject raw) {
            this.id = id;
            this.parent = parent;
            this.name = name;
            this.size = size;
            this.folder = folder;
            this.raw = raw;
        }
    }

    final String drive, id, pass, base, ref, share;
    private final Transport transport;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private String token = "", owner = "", root = "", mode = "";
    private int budget = 14;

    static String key(String link) {
        if (!Cms.isNetdiskSharePage(link)) return "";
        String type;
        try {
            URI uri = new URI(link);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getPort() != -1)
                return "";
            type = PanSearchHub.detectDriveType(uri.getHost(), "");
        } catch (Exception malformed) {
            return "";
        }
        switch (type) {
            case "aliyun":
                return "ali";
            case "xunlei":
                return "thunder";
            case "tianyi":
                return "189";
            case "115":
            case "123":
            case "guangya":
            case "pikpak":
                return type;
            default:
                return "";
        }
    }

    MobileShareReader(String share, String credential, Transport transport) throws Exception {
        this.share = share;
        this.transport = transport;
        drive = key(share);
        URI uri = new URI(share);
        if (uri.getUserInfo() != null || uri.getPort() != -1 || drive.isEmpty())
            throw new IOException();
        String[] parts = uri.getPath().split("/");
        id =
                parts.length > 2 && ("s".equals(parts[1]) || "t".equals(parts[1]))
                        ? parts[2].replaceFirst("\\.html$", "")
                        : param(uri, "code");
        if (!id.matches("[a-zA-Z0-9_-]{1,160}")) throw new IOException();
        pass = param(uri, "pwd|passcode|password|accessCode|pass_code|receive_code");
        switch (drive) {
            case "ali":
                base = ALI_ORIGIN;
                ref = "https://www.alipan.com/";
                root = parts.length == 5 && parts[3].equals("folder") ? parts[4] : "root";
                break;
            case "115":
                base = "https://webapi.115.com/share";
                ref = "https://115cdn.com/s/" + id;
                root = "0";
                break;
            case "123":
                base = "https://yun.123pan.cn/b/api/share";
                ref = "https://yun.123pan.cn/";
                root = "0";
                break;
            case "189":
                base = "https://cloud.189.cn/api/open";
                ref = "https://cloud.189.cn/";
                break;
            case "guangya":
                base = "https://api.guangyapan.com/userres/v1";
                ref = "https://www.guangyapan.com/";
                break;
            case "thunder":
                base = "https://api-pan.xunlei.com/drive/v1/share";
                ref = "https://pan.xunlei.com/";
                break;
            case "pikpak":
                base = "https://api-drive.mypikpak.net/drive/v1/share";
                ref = "https://mypikpak.com/";
                break;
            default:
                throw new IOException();
        }
        headers.put("Referer", ref);
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        // Do not reinterpret plugin account/password strings as web cookies.
        if (credential != null && !credential.contains("\r") && !credential.contains("\n")) {
            if (drive.equals("115")
                    && credential.matches("(?s)(?:^|.*;\\s*)UID=[^;]+.*")
                    && credential.contains("CID=")
                    && credential.contains("SEID=")) headers.put("Cookie", credential);
            if (drive.equals("189")
                    && credential.matches(
                            "(?:.*;\\s*)?(?:SESSION|JSESSIONID|COOKIE_LOGIN_USER)=[^;]+.*"))
                headers.put("Cookie", credential);
            if (drive.equals("thunder")
                    || drive.equals("pikpak")
                    || drive.equals("123")
                    || drive.equals("guangya")) {
                String auth = credential.trim();
                if (auth.startsWith("{")) {
                    try {
                        auth = "Bearer " + new JSONObject(auth).optString("access_token");
                    } catch (Exception badConfig) {
                        auth = "";
                    }
                } else if (drive.equals("123") && auth.matches("[A-Za-z0-9._~-]{16,}")) {
                    auth = "Bearer " + auth; // QR login returns the raw token.
                }
                if (auth.matches("Bearer [A-Za-z0-9._~-]+")) headers.put("Authorization", auth);
            }
        }
    }

    private static String param(URI uri, String pattern) {
        String query = uri.getRawQuery();
        if (query == null) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile(
                                "(?i)(?:^|&)(?:" + pattern + ")=([a-z0-9_-]{1,100})(?:&|$)")
                        .matcher(query);
        return m.find() ? m.group(1) : "";
    }

    private static String enc(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    static String first(JSONObject o, String... keys) {
        if (o != null)
            for (String k : keys)
                if (!o.isNull(k) && !o.optString(k).isEmpty()) return o.optString(k);
        return "";
    }

    private static JSONArray array(JSONObject o, String... keys) {
        if (o != null)
            for (String k : keys) if (o.optJSONArray(k) != null) return o.optJSONArray(k);
        return new JSONArray();
    }

    private JSONObject call(String path, JSONObject body) throws Exception {
        if (--budget < 0) throw new IOException("分享目录过多");
        return request(base + path, body, false);
    }

    boolean hasAccount() {
        return headers.containsKey("Cookie") || headers.containsKey("Authorization");
    }

    String shareToken() {
        return token;
    }

    JSONObject request(String url, JSONObject body, boolean form) throws Exception {
        URI origin = new URI(url);
        String host = origin.getHost();
        if (!"https".equals(origin.getScheme())
                || host == null
                || origin.getUserInfo() != null
                || origin.getPort() != -1
                || !(host.equals(new URI(base).getHost())
                        || ("123".equals(drive)
                                && host.matches("[0-9]{1,20}\\.mshare\\.123pan\\.cn")
                                && origin.getPath()
                                        .matches("/b/api/restful/goapi/v1/file/copy/save(/get)?"))))
            throw new IOException("授权域名不匹配");
        Map<String, String> h = new LinkedHashMap<>(headers);
        if (form) h.put("Content-Type", "application/x-www-form-urlencoded");
        JSONObject response = transport.request(url, body, h);
        if (response == null
                || response.length() == 0
                || !response.optBoolean("state", true)
                || response.optInt("error_code") != 0
                || response.optInt("errno") != 0
                || response.optBoolean("needCaptcha")
                || !response.optString("error").isEmpty()) throw new IOException("分享暂不可用");
        String code = first(response, "code", "res_code", "errorCode");
        if (!code.isEmpty() && !"0".equals(code) && !"200".equals(code) && !"SUCCESS".equals(code))
            throw new IOException("分享暂不可用");
        JSONObject data = response.optJSONObject("data");
        return data == null ? response : data;
    }

    private void start() throws Exception {
        if ("ali".equals(drive)) {
            token =
                    call(
                                    "/v2/share_link/get_share_token",
                                    new JSONObject().put("share_id", id).put("share_pwd", pass))
                            .optString("share_token");
            if (token.isEmpty()) throw new IOException();
            headers.put("x-share-token", token);
        } else if ("guangya".equals(drive)) {
            token =
                    first(
                            call(
                                    "/get_share_access_token",
                                    new JSONObject().put("shareId", id).put("code", pass)),
                            "accessToken",
                            "access_token");
            if (token.isEmpty()) throw new IOException();
        } else if ("189".equals(drive)) {
            JSONObject data = call("/share/getShareInfoByCodeV2.action?shareCode=" + id, null);
            root = first(data, "fileId");
            token = first(data, "shareId");
            mode = data.optString("shareMode", "1");
            if (token.isEmpty()
                    || root.isEmpty()
                    || (data.optInt("needAccessCode") == 1 && pass.isEmpty()))
                throw new IOException();
        }
    }

    private List<Entry> list(String parent) throws Exception {
        JSONArray rows;
        JSONObject data;
        switch (drive) {
            case "ali":
                data =
                        call(
                                "/adrive/v3/file/list",
                                new JSONObject()
                                        .put("share_id", id)
                                        .put("parent_file_id", parent)
                                        .put("marker", "")
                                        .put("limit", 200)
                                        .put("order_by", "name")
                                        .put("order_direction", "ASC"));
                rows = array(data, "items");
                break;
            case "115":
                data =
                        call(
                                "/snap?share_code="
                                        + id
                                        + "&receive_code="
                                        + pass
                                        + "&cid="
                                        + enc(parent)
                                        + "&offset=0&limit=100&format=json",
                                null);
                owner = first(data.optJSONObject("userinfo"), "user_id");
                rows = array(data, "list");
                break;
            case "123":
                data =
                        call(
                                "/get?shareKey="
                                        + id
                                        + "&SharePwd="
                                        + pass
                                        + "&parentFileId="
                                        + enc(parent)
                                        + "&limit=100&Page=1&next=0&orderBy=file_id&orderDirection=asc",
                                null);
                rows = array(data, "InfoList");
                break;
            case "guangya":
                data =
                        call(
                                "/get_share_page_files_list",
                                new JSONObject()
                                        .put("parentId", parent)
                                        .put("accessToken", token)
                                        .put("orderBy", 0)
                                        .put("sortType", 0)
                                        .put("pageSize", 100));
                rows = array(data, "list", "files", "items", "records");
                break;
            case "189":
                data =
                        call(
                                "/share/listShareDir.action?shareId="
                                        + enc(token)
                                        + "&fileId="
                                        + enc(parent)
                                        + "&isFolder=true&shareMode="
                                        + enc(mode)
                                        + "&accessCode="
                                        + pass
                                        + "&pageNum=1&pageSize=100",
                                null);
                JSONObject listing = data.optJSONObject("fileListAO");
                rows = array(listing, "fileList");
                JSONArray dirs = array(listing, "folderList");
                for (int i = 0; i < dirs.length(); i++) {
                    JSONObject dir = dirs.optJSONObject(i);
                    if (dir != null) rows.put(dir.put("isFolder", true));
                }
                break;
            default:
                data =
                        call(
                                (parent.isEmpty()
                                                ? "?share_id=" + id + "&pass_code=" + pass
                                                : "/detail?share_id="
                                                        + id
                                                        + "&parent_id="
                                                        + enc(parent)
                                                        + "&pass_code_token="
                                                        + enc(token))
                                        + "&limit=100&thumbnail_size=SIZE_SMALL",
                                null);
                if (parent.isEmpty()) token = first(data, "pass_code_token");
                rows = array(data, "files");
        }
        List<Entry> result = new ArrayList<>();
        for (int i = 0; i < rows.length() && i < 200; i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optBoolean("trashed")) continue;
            String fid = first(row, "file_id", "fileId", "FileId", "fid", "id", "cid");
            String name = first(row, "name", "fileName", "FileName", "n", "dirName");
            boolean folder =
                    "folder".equals(row.optString("type"))
                            || row.optString("kind").endsWith("#folder")
                            || row.optBoolean("isFolder")
                            || row.optInt("Type") == 1
                            || row.optInt("resType") == 2
                            || (drive.equals("115") && first(row, "fid").isEmpty());
            long size =
                    row.optLong(
                            "size", row.optLong("fileSize", row.optLong("Size", row.optLong("s"))));
            if (!fid.matches("[A-Za-z0-9_-]{1,180}") || name.isEmpty()) continue;
            if (folder || (size > 0 && PersonalNetdiskLibrary.isVideoFileName(name)))
                result.add(new Entry(fid, parent, name, size, folder, row));
        }
        return result;
    }

    List<Entry> videos() throws Exception {
        start();
        List<Entry> out = new ArrayList<>();
        Queue<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(root);
        while (!queue.isEmpty() && budget > 1 && out.size() < 200) {
            String parent = queue.remove();
            if (!visited.add(parent)) continue;
            for (Entry row : list(parent)) {
                if (row.folder) queue.add(row.id);
                else if (out.size() < 200) out.add(row);
            }
        }
        return out;
    }

    String selection(Entry entry) throws Exception {
        return PREFIX
                + enc(
                        new JSONObject()
                                .put("share", share)
                                .put("id", entry.id)
                                .put("parent", entry.parent)
                                .put("name", entry.name)
                                .put("size", entry.size)
                                .toString());
    }

    static JSONObject decode(String input) throws Exception {
        if (!input.startsWith(PREFIX) || input.length() > 16384) throw new IOException();
        return new JSONObject(
                java.net.URLDecoder.decode(input.substring(PREFIX.length()), "UTF-8"));
    }

    Entry verify(JSONObject selected) throws Exception {
        if (!share.equals(selected.optString("share"))) return null;
        start();
        String parent = selected.getString("parent");
        if (!parent.matches("[a-zA-Z0-9_-]{0,180}")) return null;
        if (!parent.isEmpty() && ("thunder".equals(drive) || "pikpak".equals(drive))) list("");
        for (Entry row : list(parent)) {
            if (!row.folder
                    && row.id.equals(selected.optString("id"))
                    && row.name.equals(selected.optString("name"))
                    && row.size == selected.optLong("size")) return row;
        }
        return null;
    }

    String copyAli(Entry row, String bearer, String driveId, String folder) throws Exception {
        if (!drive.equals("ali")
                || token.isEmpty()
                || folder.isEmpty()
                || folder.equals("root")
                || row.folder
                || row.size <= 0) throw new IOException();
        headers.put("Authorization", bearer);
        JSONObject result =
                call(
                        "/v2/file/copy",
                        new JSONObject()
                                .put("file_id", row.id)
                                .put("share_id", id)
                                .put("to_drive_id", driveId)
                                .put("to_parent_file_id", folder)
                                .put("auto_rename", false));
        if (!folder.equals(result.optString("parent_file_id", folder))
                || !driveId.equals(result.optString("drive_id", driveId))) return "";
        String newId = first(result, "file_id");
        return newId.equals(row.id) || newId.equals(folder) ? "" : newId;
    }

    String direct(Entry row, String aliAuth, String aliDrive) throws Exception {
        JSONObject data;
        String url;
        switch (drive) {
            case "ali":
                if (aliAuth.isEmpty() || aliDrive.isEmpty()) return "";
                headers.put("Authorization", aliAuth);
                data =
                        call(
                                "/v2/file/get_share_link_download_url",
                                new JSONObject()
                                        .put("share_id", id)
                                        .put("file_id", row.id)
                                        .put("drive_id", aliDrive)
                                        .put("expire_sec", 600));
                url = first(data, "download_url", "url");
                break;
            case "115":
                if (owner.isEmpty() || !headers.containsKey("Cookie")) return "";
                data =
                        call(
                                "/downurl?dl=1&user_id="
                                        + enc(owner)
                                        + "&share_code="
                                        + id
                                        + "&file_id="
                                        + enc(row.id)
                                        + "&receive_code="
                                        + pass,
                                null);
                url = first(data, "file_url_302", "file_url");
                if (url.isEmpty()) url = first(data.optJSONObject("url"), "url");
                break;
            case "123":
                data =
                        call(
                                "/download/info",
                                new JSONObject()
                                        .put("shareKey", id)
                                        .put("SharePwd", pass)
                                        .put("fileId", row.raw.get("FileId"))
                                        .put("size", row.size)
                                        .put("etag", row.raw.get("Etag"))
                                        .put("s3keyFlag", row.raw.get("S3KeyFlag")));
                url = first(data, "DownloadURL");
                break;
            case "guangya":
                data =
                        call(
                                "/get_share_download_url",
                                new JSONObject().put("accessToken", token).put("fileId", row.id));
                url = first(data, "signedURL", "signedUrl", "downloadUrl", "download_url", "url");
                break;
            case "189":
                data =
                        call(
                                "/file/getFileDownloadUrl.action?shareId="
                                        + enc(token)
                                        + "&fileId="
                                        + enc(row.id)
                                        + "&accessCode="
                                        + pass,
                                null);
                url = first(data, "fileDownloadUrl", "downloadUrl");
                break;
            default:
                data =
                        call(
                                "/file_info?share_id="
                                        + id
                                        + "&file_id="
                                        + enc(row.id)
                                        + "&pass_code_token="
                                        + enc(token),
                                null);
                if (data.optJSONObject("file_info") != null) data = data.getJSONObject("file_info");
                url = first(data, "web_content_link");
                JSONObject links = data.optJSONObject("links");
                if (url.isEmpty() && links != null)
                    url = first(links.optJSONObject("application/octet-stream"), "url");
        }
        if (data.optLong("size", row.size) != row.size
                || !row.id.equals(data.optString("file_id", row.id))) return "";
        return checkedAddress(url);
    }

    static String checkedAddress(String url) throws Exception {
        URI dest = new URI(url);
        return "https".equalsIgnoreCase(dest.getScheme())
                        && dest.getHost() != null
                        && dest.getRawUserInfo() == null
                        && dest.getPort() == -1
                        && !Cms.isNetdiskSharePage(url)
                ? url
                : "";
    }
}
