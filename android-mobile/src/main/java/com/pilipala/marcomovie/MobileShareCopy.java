package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.pilipala.marcomovie.MobileShareReader.first;

/** One user-approved video, in a new private folder. Never operate on the share itself. */
final class MobileShareCopy {
    private final MobileShareReader api;
    private final String drive, base;

    MobileShareCopy(MobileShareReader reader) throws IOException {
        if (!reader.hasAccount() || !supported(reader.drive)) throw new IOException("需要网盘授权");
        api = reader;
        drive = api.drive;
        base = api.base.replaceFirst("/share$", "");
    }

    static boolean supported(String drive) {
        return "thunder".equals(drive)
                || "pikpak".equals(drive)
                || "guangya".equals(drive)
                || "115".equals(drive)
                || "123".equals(drive)
                || "189".equals(drive);
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static boolean valid(String id) {
        return id != null
                && id.matches("[a-zA-Z0-9_-]{1,180}")
                && !id.equals("0")
                && !id.equals("-11")
                && !id.equals("root")
                && !id.equals("null");
    }

    private JSONObject call(String path, JSONObject body) throws Exception {
        return api.request(
                base + path, body, body != null && (drive.equals("115") || drive.equals("189")));
    }

    private String create() throws Exception {
        String name = "MarcoMovie-" + UUID.randomUUID().toString().substring(0, 12);
        JSONObject data;
        switch (drive) {
            case "115":
                data = call("/files/add", new JSONObject().put("pid", 0).put("cname", name));
                break;
            case "189":
                data =
                        call(
                                "/file/createFolder.action",
                                new JSONObject()
                                        .put("parentFolderId", "-11")
                                        .put("folderName", name));
                break;
            case "123":
                data =
                        call(
                                "/file/upload_request",
                                new JSONObject()
                                        .put("driveId", 0)
                                        .put("parentFileId", 0)
                                        .put("fileName", name)
                                        .put("type", 1)
                                        .put("size", 0)
                                        .put("etag", "")
                                        .put("NotReuse", true));
                if (data.optJSONObject("Info") != null) data = data.getJSONObject("Info");
                break;
            case "guangya":
                data =
                        call(
                                "/file/create_dir",
                                new JSONObject()
                                        .put("parentId", "")
                                        .put("dirName", name)
                                        .put("failIfNameExist", true));
                break;
            default:
                data =
                        call(
                                "/files",
                                new JSONObject()
                                        .put("kind", "drive#folder")
                                        .put("name", name)
                                        .put("parent_id", "")
                                        .put("space", ""));
        }
        String folder = first(data, "cid", "id", "fileId", "FileId");
        String made = first(data, "name", "fileName", "FileName", "dirName", "cname");
        if (!valid(folder)
                || data.optBoolean("exist")
                || data.optBoolean("Reuse")
                || (!made.isEmpty() && !name.equals(made))
                || list(folder).length() != 0) throw new IOException("无法确认新目录");
        return folder;
    }

    // A missing/malformed list must never be interpreted as an empty folder.
    private JSONArray list(String folder) throws Exception {
        if (!valid(folder)) throw new IOException();
        JSONObject data;
        switch (drive) {
            case "115":
                data = call("/files?cid=" + folder + "&limit=100&offset=0&show_dir=1", null);
                return data.getJSONArray("data");
            case "189":
                data =
                        call(
                                        "/file/listFiles.action?folderId="
                                                + folder
                                                + "&mediaType=0&pageNum=1&pageSize=100",
                                        null)
                                .getJSONObject("fileListAO");
                if (data.optJSONArray("folderList") != null
                        && data.getJSONArray("folderList").length() != 0) throw new IOException();
                return data.getJSONArray("fileList");
            case "123":
                return call(
                                "/file/list/new?driveId=0&parentFileId="
                                        + folder
                                        + "&limit=100&Page=1&next=0",
                                null)
                        .getJSONArray("InfoList");
            case "guangya":
                return call(
                                "/file/get_file_list",
                                new JSONObject()
                                        .put("parentId", folder)
                                        .put("page", 0)
                                        .put("pageSize", 100)
                                        .put("orderBy", 0)
                                        .put("sortType", 0))
                        .getJSONArray("list");
            default:
                return call("/files?parent_id=" + folder + "&limit=100&space=", null)
                        .getJSONArray("files");
        }
    }

    private JSONObject task(String id, String name) throws Exception {
        return new JSONObject()
                .put(
                        "taskInfos",
                        new JSONArray()
                                .put(
                                        new JSONObject()
                                                .put("fileId", id)
                                                .put("fileName", name)
                                                .put("isFolder", 0))
                                .toString());
    }

    private String restore(MobileShareReader.Entry file, String folder) throws Exception {
        JSONObject data;
        switch (drive) {
            case "115":
                data =
                        call(
                                "/share/receive",
                                new JSONObject()
                                        .put("share_code", api.id)
                                        .put("receive_code", api.pass)
                                        .put("file_id", file.id)
                                        .put("cid", folder));
                break;
            case "189":
                data =
                        call(
                                "/batch/createBatchTask.action",
                                task(file.id, file.name)
                                        .put("type", "SHARE_SAVE")
                                        .put("targetFolderId", folder)
                                        .put("shareId", api.shareToken()));
                break;
            case "guangya":
                data =
                        call(
                                "/restore_share",
                                new JSONObject()
                                        .put("accessToken", api.shareToken())
                                        .put("fileIds", new JSONArray().put(file.id))
                                        .put("parentId", folder));
                break;
            case "123":
                String flag = file.raw.getString("S3KeyFlag");
                String node = flag.split("-", 2)[0];
                if (!node.matches("[0-9]{1,20}")) throw new IOException();
                String endpoint =
                        "https://"
                                + node
                                + ".mshare.123pan.cn/b/api/restful/goapi/v1/file/copy/save";
                JSONObject item =
                        new JSONObject()
                                .put("fileId", Long.parseLong(file.id))
                                .put("fileID", Long.parseLong(file.id))
                                .put("size", file.size)
                                .put("fileName", file.name)
                                .put("type", 0)
                                .put("etag", file.raw.getString("Etag"))
                                .put("parentFileId", Long.parseLong(folder))
                                .put("parentFileID", Long.parseLong(folder))
                                .put("s3keyFlag", flag)
                                .put("S3KeyFlag", flag)
                                .put("StorageNode", file.raw.opt("StorageNode"))
                                .put("driveId", 0);
                data =
                        api.request(
                                endpoint,
                                new JSONObject()
                                        .put("fileList", new JSONArray().put(item))
                                        .put("shareKey", api.id)
                                        .put("sharePwd", api.pass)
                                        .put("currentLevel", 1),
                                false);
                String tid = first(data, "taskID", "taskId");
                if (tid.matches("[0-9]{1,24}")) {
                    for (int n = 0; n < 5; n++) {
                        Thread.sleep(600);
                        data = api.request(endpoint + "/get?taskID=" + tid, null, false);
                        if (!first(data, "newFileId", "FileId", "fileId").isEmpty()
                                || data.optBoolean("finished")) break;
                    }
                }
                break;
            default:
                data =
                        call(
                                "/share/restore",
                                new JSONObject()
                                        .put("share_id", api.id)
                                        .put("pass_code_token", api.shareToken())
                                        .put("parent_id", folder)
                                        .put("ancestor_ids", new JSONArray())
                                        .put("specify_parent_id", true)
                                        .put("file_ids", new JSONArray().put(file.id)));
                JSONObject params = data.optJSONObject("params");
                if (params != null && params.has("trace_file_ids"))
                    return new JSONObject(params.getString("trace_file_ids")).getString(file.id);
        }
        return first(data, "newFileId", "file_id", "FileId", "fileId");
    }

    static final class Saved {
        final String folder, id, name;
        final long size;
        final boolean confirmed;
        private final JSONObject row;

        Saved(String folder, String id, String name, long size, boolean confirmed, JSONObject row) {
            this.folder = folder;
            this.id = id;
            this.name = name;
            this.size = size;
            this.confirmed = confirmed;
            this.row = row;
        }
    }

    private static String contentHash(JSONObject row) {
        String hash = first(row, "sha1", "sha", "md5", "md5Hex", "hash", "Etag", "etag", "fileMd5");
        return hash.matches("[a-fA-F0-9]{32}|[a-fA-F0-9]{40}|[a-fA-F0-9]{64}") ? hash : "";
    }

    private Saved find(
            String folder, String expected, String name, long size, MobileShareReader.Entry source)
            throws Exception {
        JSONArray rows = list(folder);
        if (rows.length() == 0) return null;
        if (rows.length() != 1 || size <= 0) throw new IOException();
        JSONObject row = rows.getJSONObject(0);
        String fid = first(row, "fid", "id", "FileId", "fileId", "file_id");
        String parent = first(row, "parent_id", "parentId", "parentFileId", "ParentFileId", "pid");
        long bytes =
                row.optLong("s", row.optLong("size", row.optLong("Size", row.optLong("fileSize"))));
        if (!valid(fid)
                || fid.equals(folder)
                || (source != null && fid.equals(source.id))
                || (!expected.isEmpty() && !expected.equals(fid))
                || (!parent.isEmpty() && !parent.equals(folder))
                || row.optBoolean("trashed")
                || row.optBoolean("isFolder")
                || row.optString("kind").endsWith("#folder")
                || row.optInt("Type") == 1
                || row.optInt("resType") == 2
                || size != bytes
                || !name.equals(first(row, "n", "name", "FileName", "fileName")))
            throw new IOException("文件已变化");
        String hash = contentHash(row);
        String original = source == null ? "" : contentHash(source.raw);
        boolean comparable = !hash.isEmpty() && hash.length() == original.length();
        if (comparable && !hash.equalsIgnoreCase(original)) throw new IOException();
        return new Saved(
                folder,
                fid,
                name,
                size,
                source != null && (!expected.isEmpty() || comparable),
                row);
    }

    Saved copy(JSONObject selection) throws Exception {
        MobileShareReader.Entry file = api.verify(selection);
        if (file == null
                || !valid(file.id)
                || file.name.contains("/")
                || file.name.contains("\\")
                || file.name.contains("\n")
                || file.name.contains("\r")) throw new IOException();
        if ("123".equals(drive)
                && (!file.raw.optString("S3KeyFlag").matches("[0-9]{1,20}-.+")
                        || file.raw.optString("Etag").isEmpty()
                        || !file.id.matches("[0-9]{1,18}"))) throw new IOException();
        String folder = create();
        if (folder.equals(file.id)) throw new IOException();
        String expected = restore(file, folder);
        for (int n = 0; n < 10; n++) {
            if (n > 0) Thread.sleep(650);
            Saved item = find(folder, expected, file.name, file.size, file);
            if (item != null) return item;
        }
        throw new IOException("转存尚未完成");
    }

    Saved existing(String folder, String fid, String name, long size) throws Exception {
        if (!valid(fid)) throw new IOException();
        return find(folder, fid, name, size, null);
    }

    String address(Saved item) throws Exception {
        JSONObject data;
        switch (drive) {
            case "115":
                data = call("/files/download?pickcode=" + enc(item.row.getString("pc")), null);
                break;
            case "189":
                data = call("/file/getFileDownloadUrl.action?fileId=" + item.id, null);
                break;
            case "guangya":
                data = call("/get_res_download_url", new JSONObject().put("fileId", item.id));
                break;
            case "123":
                data =
                        api.request(
                                "https://yun.123pan.cn/api/file/download_info",
                                new JSONObject()
                                        .put("fileId", Long.parseLong(item.id))
                                        .put("fileName", item.name)
                                        .put("driveId", 0)
                                        .put("type", 0)
                                        .put("size", item.size)
                                        .put("etag", item.row.getString("Etag"))
                                        .put("s3keyFlag", item.row.getString("S3KeyFlag")),
                                false);
                break;
            default:
                data = call("/files/" + item.id + "?_magic=2021&with=url", null);
                if (!item.id.equals(data.optString("id", item.id))) throw new IOException();
                if (data.optString("web_content_link").isEmpty()
                        && data.optJSONObject("links") != null)
                    data = data.getJSONObject("links").getJSONObject("application/octet-stream");
        }
        String url =
                first(
                                data,
                                "file_url",
                                "fileDownloadUrl",
                                "signedURL",
                                "signedUrl",
                                "DownloadUrl",
                                "DownloadURL",
                                "web_content_link",
                                "url")
                        .replace("&amp;", "&");
        return MobileShareReader.checkedAddress(url);
    }

    boolean trash(Saved receipt) throws Exception {
        if (!receipt.confirmed) return false;
        Saved item = existing(receipt.folder, receipt.id, receipt.name, receipt.size);
        if (item == null) return false;
        switch (drive) {
            case "115":
                call("/rb/delete", new JSONObject().put("pid", item.folder).put("fid[0]", item.id));
                break;
            case "189":
                call(
                        "/batch/createBatchTask.action",
                        task(item.id, item.name).put("type", "DELETE"));
                break;
            case "guangya":
                call(
                        "/file/delete_file",
                        new JSONObject().put("fileIds", new JSONArray().put(item.id)));
                break;
            case "123":
                JSONObject info =
                        new JSONObject()
                                .put("FileId", Long.parseLong(item.id))
                                .put("FileName", item.name)
                                .put("Type", 0)
                                .put("Size", item.size)
                                .put("S3KeyFlag", item.row.getString("S3KeyFlag"))
                                .put("Etag", item.row.getString("Etag"));
                call(
                        "/file/trash",
                        new JSONObject()
                                .put("driveId", 0)
                                .put("fileTrashInfoList", new JSONArray().put(info))
                                .put("operation", true)
                                .put("event", "intoRecycle")
                                .put("operatePlace", 1)
                                .put("safeBox", false));
                break;
            default:
                call(
                        "/files:batchTrash",
                        new JSONObject().put("ids", new JSONArray().put(item.id)).put("space", ""));
        }
        for (int n = 0; n < 5; n++) {
            if (n > 0) Thread.sleep(500);
            if (list(item.folder).length() == 0) return true;
        }
        return false;
    }
}
