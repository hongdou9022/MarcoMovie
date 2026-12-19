package com.pilipala.marcomovie;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Shared backup/restore, wallpaper persistence, and netdisk account action dispatcher with strict
 * {@code deviceScope} ("tv" vs "mobile") isolation so cross-device backups never overwrite opposite
 * form-factor UI or decoder settings.
 *
 * <p>Supports exporting and restoring backups across four channels: local SAF JSON files, WebDAV
 * cloud servers, natively logged-in personal netdisks (Quark / UC / Baidu / Aliyun), and mounted
 * AList v3 servers. Never exports {@link Prefs#SECRETS_FILE}, WebDAV passwords, or netdisk cookies.
 */
final class BackupManager {
    private static final int TINT_BLUE = 0xFF007AFF;
    private static final int TINT_GREEN = 0xFF10B981;
    private static final int TINT_VIOLET = 0xFF8B5CF6;
    private static final int TINT_TEAL = 0xFF14B8A6;
    private static final int TINT_AMBER = 0xFFF59E0B;

    private BackupManager() {}

    static final class ParsedBackup {
        final String origin;
        final String deviceScope;
        final Cms.Config config;
        final JSONObject settings;
        final JSONObject mobileSettings;
        final JSONArray savedSubscriptions;

        ParsedBackup(
                String origin,
                String deviceScope,
                Cms.Config config,
                JSONObject settings,
                JSONObject mobileSettings,
                JSONArray savedSubscriptions) {
            this.origin = origin == null ? "" : origin;
            this.deviceScope = deviceScope == null ? "" : deviceScope;
            this.config = config;
            this.settings = settings;
            this.mobileSettings = mobileSettings;
            this.savedSubscriptions = savedSubscriptions;
        }
    }

    private interface BackupPickAction {
        void onPick(int index);
    }

    private interface WebdavCredAction {
        void onSubmit(String url, String user, String pass, boolean saveToDevice);
    }

    static void accountAction(MainActivity a, String action) {
        if (a.config != null) {
            Cms.Site fallback = null;
            for (Cms.Site site : a.config.sites) {
                if (site.api != null && site.api.contains("MyDrive")) {
                    fallback = site;
                    break;
                }
                if (fallback == null && SourceController.isConfigOrNetdiskSite(site)) {
                    fallback = site;
                }
            }
            if (fallback != null) {
                if (!a.available(fallback)) {
                    a.notice("请先在设置中启用来源扩展引擎。");
                    return;
                }
                a.sourceAction(fallback, action);
                return;
            }
        }
        a.notice("当前配置没有提供网盘账号入口，请先导入支持网盘的配置源。");
    }

    static String defaultBackupFileName(boolean tv, long epochMs) {
        String suffix = tv ? "tv" : "mobile";
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US);
        String stamp = fmt.format(new Date(epochMs > 0L ? epochMs : System.currentTimeMillis()));
        return "MarcoMovie-" + suffix + "-backup-" + stamp + ".json";
    }

    static String formatBackupFileMeta(long sizeBytes, String modifiedText) {
        StringBuilder sb = new StringBuilder();
        if (sizeBytes > 0L) {
            if (sizeBytes >= 1024L * 1024L) {
                sb.append(
                        String.format(
                                Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0)));
            } else if (sizeBytes >= 1024L) {
                sb.append(String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0));
            } else {
                sb.append(sizeBytes).append(" B");
            }
        }
        String mod = modifiedText == null ? "" : modifiedText.trim();
        if (!mod.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(mod);
        }
        return sb.toString();
    }

    private static String formatEpochTime(long epochMs) {
        if (epochMs <= 0L) return "";
        long ms = epochMs < 1_000_000_000_000L ? (epochMs * 1000L) : epochMs;
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        return fmt.format(new Date(ms));
    }

    private static String webdavHostLabel(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "未配置";
        try {
            URI u = URI.create(rawUrl.trim());
            if (u.getHost() != null && !u.getHost().isEmpty()) return u.getHost();
        } catch (Exception ignored) {
        }
        return "WebDAV";
    }

    static void pickDocument(MainActivity a, int request, String mime, boolean create) {
        if (a.privateMode && (request == 45 || request == 46)) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        try {
            Intent intent =
                    new Intent(
                            create ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(mime);
            if (create) {
                intent.putExtra(
                        Intent.EXTRA_TITLE,
                        defaultBackupFileName(a.isTvDevice(), System.currentTimeMillis()));
            }
            a.startActivityForResult(intent, request);
        } catch (Exception error) {
            a.notice("当前系统未找到可用的文档选择器，请先安装文件管理器。");
        }
    }

    /** Shows mobile destination sheet: Local JSON, WebDAV, logged-in Netdisks, and mounted AList. */
    static void showBackupDestinationSheet(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        if (a.isTvDevice()) {
            pickDocument(a, 45, "application/json", true);
            return;
        }
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout body = a.vertical();
        body.setPadding(0, a.dp(2), 0, a.dp(6));

        // Group 1: Local & WebDAV
        List<View> primaryRows = new ArrayList<>();
        primaryRows.add(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_DOWNLOAD,
                        TINT_BLUE,
                        "保存到手机本地",
                        "JSON 文件",
                        () -> {
                            dismissHandle(handleRef[0]);
                            pickDocument(a, 45, "application/json", true);
                        }));

        final boolean webdavReady = CloudSyncDialog.isConfigured(a);
        final String savedWebdavUrl = a.prefs.getString(Prefs.WEBDAV_URL, "").trim();
        if (webdavReady) {
            primaryRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_CLOUD_SYNC,
                            TINT_GREEN,
                            "备份到已配置 WebDAV",
                            webdavHostLabel(savedWebdavUrl),
                            () -> {
                                dismissHandle(handleRef[0]);
                                String user = a.prefs.getString(Prefs.WEBDAV_USER, "").trim();
                                String pass = SecureStorage.getWebdavPass(a);
                                uploadBackupToWebdav(a, savedWebdavUrl, user, pass);
                            }));
            primaryRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_LINK,
                            TINT_TEAL,
                            "备份到其他 WebDAV 服务器",
                            "自定义地址",
                            () -> {
                                dismissHandle(handleRef[0]);
                                showQuickWebdavSheet(
                                        a,
                                        "备份到 WebDAV",
                                        "将把公开配置备份上传至 backups/ 目录",
                                        "立即上传备份",
                                        (url, user, pass, save) -> {
                                            if (save) persistWebdavSettings(a, url, user, pass);
                                            uploadBackupToWebdav(a, url, user, pass);
                                        });
                            }));
        } else {
            primaryRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_CLOUD_SYNC,
                            TINT_GREEN,
                            "备份到 WebDAV 云端",
                            "输入地址",
                            () -> {
                                dismissHandle(handleRef[0]);
                                showQuickWebdavSheet(
                                        a,
                                        "备份到 WebDAV",
                                        "支持坚果云、群晖、OpenList/AList WebDAV 等，上传至 backups/ 目录",
                                        "立即上传备份",
                                        (url, user, pass, save) -> {
                                            if (save) persistWebdavSettings(a, url, user, pass);
                                            uploadBackupToWebdav(a, url, user, pass);
                                        });
                            }));
        }
        addSheetGroup(a, body, "本地与 WebDAV", primaryRows, null);

        // Group 2: Logged-in personal netdisks
        List<View> netdiskRows = new ArrayList<>();
        for (final String driveKey : NetdiskStore.DEFAULT_ORDER) {
            if (!NetdiskStore.isLoggedIn(a, driveKey)) continue;
            final String label = NetdiskStore.displayName(driveKey);
            netdiskRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_NETDISK,
                            TINT_VIOLET,
                            "备份到 " + label,
                            "/" + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME,
                            () -> {
                                dismissHandle(handleRef[0]);
                                uploadBackupToNetdisk(a, driveKey, label);
                            }));
        }
        if (netdiskRows.isEmpty()) {
            netdiskRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_NETDISK,
                            TINT_VIOLET,
                            "暂未登录个人网盘",
                            "前往登录",
                            () -> {
                                dismissHandle(handleRef[0]);
                                AccountPanel.show(a, null);
                            }));
        }
        addSheetGroup(
                a,
                body,
                "已登录网盘",
                netdiskRows,
                "支持直接备份到已登录的夸克、UC、百度或阿里云盘，自动保存在 MarcoMovieBackups 目录");

        // Group 3: Mounted AList servers (when present)
        List<AlistEngine.MountConfig> alistMounts = AlistAccounts.list(a);
        if (!alistMounts.isEmpty()) {
            List<View> alistRows = new ArrayList<>();
            for (final AlistEngine.MountConfig mount : alistMounts) {
                alistRows.add(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_STORAGE,
                                TINT_AMBER,
                                "备份到 AList · " + mount.name,
                                "/" + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME,
                                () -> {
                                    dismissHandle(handleRef[0]);
                                    uploadBackupToAlist(a, mount);
                                }));
            }
            addSheetGroup(a, body, "已挂载 AList", alistRows, null);
        }

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "导出配置备份",
                        "仅导出公开片源、订阅、收藏、历史与偏好，不包含密钥或网盘 Cookie",
                        null,
                        null,
                        body,
                        true);
    }

    /** Shows mobile restore source sheet: Local JSON, WebDAV, logged-in Netdisks, and AList. */
    static void showRestoreSourceSheet(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        if (a.isTvDevice()) {
            pickDocument(a, 46, "application/json", false);
            return;
        }
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout body = a.vertical();
        body.setPadding(0, a.dp(2), 0, a.dp(6));

        // Group 1: Local & WebDAV
        List<View> primaryRows = new ArrayList<>();
        primaryRows.add(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_FOLDER,
                        TINT_BLUE,
                        "从手机本地选择备份",
                        "JSON 文件",
                        () -> {
                            dismissHandle(handleRef[0]);
                            pickDocument(a, 46, "application/json", false);
                        }));

        final boolean webdavReady = CloudSyncDialog.isConfigured(a);
        final String savedWebdavUrl = a.prefs.getString(Prefs.WEBDAV_URL, "").trim();
        if (webdavReady) {
            primaryRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_CLOUD_SYNC,
                            TINT_GREEN,
                            "从已配置 WebDAV 读取",
                            webdavHostLabel(savedWebdavUrl),
                            () -> {
                                dismissHandle(handleRef[0]);
                                String user = a.prefs.getString(Prefs.WEBDAV_USER, "").trim();
                                String pass = SecureStorage.getWebdavPass(a);
                                browseAndRestoreFromWebdav(a, savedWebdavUrl, user, pass);
                            }));
        }
        primaryRows.add(
                MobileSectionGroup.navRow(
                        a,
                        MobileIcons.IC_LINK,
                        TINT_TEAL,
                        webdavReady ? "从其他 WebDAV 服务器读取" : "输入 WebDAV 地址读取",
                        "新机快速恢复",
                        () -> {
                            dismissHandle(handleRef[0]);
                            showQuickWebdavSheet(
                                    a,
                                    "从 WebDAV 读取备份",
                                    "输入 WebDAV 地址与账号，将自动列出 backups/ 目录中的备份文件",
                                    "列出云端备份",
                                    (url, user, pass, save) -> {
                                        if (save) persistWebdavSettings(a, url, user, pass);
                                        browseAndRestoreFromWebdav(a, url, user, pass);
                                    });
                        }));
        addSheetGroup(a, body, "本地与 WebDAV", primaryRows, null);

        // Group 2: Logged-in personal netdisks
        List<View> netdiskRows = new ArrayList<>();
        for (final String driveKey : NetdiskStore.DEFAULT_ORDER) {
            if (!NetdiskStore.isLoggedIn(a, driveKey)) continue;
            final String label = NetdiskStore.displayName(driveKey);
            netdiskRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_NETDISK,
                            TINT_VIOLET,
                            "从 " + label + " 读取",
                            "/" + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME,
                            () -> {
                                dismissHandle(handleRef[0]);
                                browseAndRestoreFromNetdisk(a, driveKey, label);
                            }));
        }
        if (netdiskRows.isEmpty()) {
            netdiskRows.add(
                    MobileSectionGroup.navRow(
                            a,
                            MobileIcons.IC_NETDISK,
                            TINT_VIOLET,
                            "登录网盘以读取云盘备份",
                            "前往我的云盘",
                            () -> {
                                dismissHandle(handleRef[0]);
                                AccountPanel.show(a, null);
                            }));
        }
        addSheetGroup(
                a,
                body,
                "已登录网盘",
                netdiskRows,
                "可直接从已登录网盘的 MarcoMovieBackups 目录读取历史备份文件");

        // Group 3: Mounted AList servers
        List<AlistEngine.MountConfig> alistMounts = AlistAccounts.list(a);
        if (!alistMounts.isEmpty()) {
            List<View> alistRows = new ArrayList<>();
            for (final AlistEngine.MountConfig mount : alistMounts) {
                alistRows.add(
                        MobileSectionGroup.navRow(
                                a,
                                MobileIcons.IC_STORAGE,
                                TINT_AMBER,
                                "从 AList · " + mount.name + " 读取",
                                "/" + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME,
                                () -> {
                                    dismissHandle(handleRef[0]);
                                    browseAndRestoreFromAlist(a, mount);
                                }));
            }
            addSheetGroup(a, body, "已挂载 AList", alistRows, null);
        }

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "从备份恢复配置",
                        "还原不会覆盖本机网盘账号与本地 API 密钥",
                        null,
                        null,
                        body,
                        true);
    }

    private static void addSheetGroup(
            MainActivity a, LinearLayout parent, String title, List<View> rows, String footer) {
        LinearLayout group = MobileSectionGroup.create(a, title, footer, rows);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(14);
        parent.addView(group, lp);
    }

    private static void dismissHandle(MobileBottomSheet.SheetHandle handle) {
        if (handle != null) {
            try {
                handle.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void persistWebdavSettings(
            MainActivity a, String url, String user, String pass) {
        if (a == null || url == null || url.trim().isEmpty()) return;
        a.prefs
                .edit()
                .putString(Prefs.WEBDAV_URL, url.trim())
                .putString(Prefs.WEBDAV_USER, user == null ? "" : user.trim())
                .apply();
        if (pass != null && !pass.isEmpty()) {
            SecureStorage.setWebdavPass(a, pass);
        }
    }

    private static void showQuickWebdavSheet(
            final MainActivity a,
            String title,
            String subtitle,
            String submitLabel,
            final WebdavCredAction onSubmit) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout box = a.vertical();
        box.setPadding(0, a.dp(2), 0, a.dp(6));

        final String savedUrl = a.prefs.getString(Prefs.WEBDAV_URL, "").trim();
        final String savedUser = a.prefs.getString(Prefs.WEBDAV_USER, "").trim();
        final boolean alreadyConfigured = !savedUrl.isEmpty();
        final EditText urlInput =
                createSheetInput(
                        a,
                        p,
                        "WebDAV 地址（如 https://dav.jianguoyun.com/dav/MarcoMovie）",
                        alreadyConfigured ? "" : savedUrl,
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText userInput =
                createSheetInput(
                        a,
                        p,
                        "账号（可选）",
                        alreadyConfigured ? "" : savedUser,
                        InputType.TYPE_CLASS_TEXT);
        final EditText passInput =
                createSheetInput(
                        a,
                        p,
                        "密码 / 应用密码（其他服务器请重新输入）",
                        "",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        box.addView(fieldLabel(a, p, "WebDAV 服务地址"));
        box.addView(urlInput, fieldParams(a));
        box.addView(fieldLabel(a, p, "账号"));
        box.addView(userInput, fieldParams(a));
        box.addView(fieldLabel(a, p, "密码 / 应用密码"));
        box.addView(passInput, fieldParams(a));

        final boolean[] saveFlag = new boolean[] {!alreadyConfigured};
        LinearLayout saveToggle =
                MobileSectionGroup.toggleRow(
                        a,
                        MobileIcons.IC_CLOUD_SYNC,
                        TINT_GREEN,
                        alreadyConfigured ? "覆盖保存为本机默认 WebDAV" : "记住此 WebDAV 服务器",
                        !alreadyConfigured,
                        checked -> saveFlag[0] = checked);
        LinearLayout saveCard =
                MobileSectionGroup.create(
                        a, null, "密码仅通过 Android KeyStore 加密保存在本机", saveToggle);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = a.dp(4);
        slp.bottomMargin = a.dp(14);
        box.addView(saveCard, slp);

        TextView submitBtn = a.text(submitLabel, 15f, 0xFFFFFFFF);
        submitBtn.setTypeface(null, Typeface.BOLD);
        submitBtn.setGravity(Gravity.CENTER);
        submitBtn.setPadding(a.dp(16), a.dp(13), a.dp(16), a.dp(13));
        submitBtn.setBackground(a.bg(p.accent, 14));
        MobileMotion.bindPress(submitBtn, 0.97f);
        submitBtn.setOnClickListener(
                v -> {
                    String rawUrl = urlInput.getText().toString().trim();
                    if (rawUrl.isEmpty() || !Cms.isHttp(rawUrl)) {
                        a.toast("请输入有效的 http/https WebDAV 地址");
                        return;
                    }
                    String user = userInput.getText().toString().trim();
                    String typedPass = passInput.getText().toString();
                    boolean sameSavedServer =
                            !savedUrl.isEmpty()
                                    && isSameOriginHttpUrl(savedUrl, rawUrl)
                                    && savedUser.equals(user);
                    String pass =
                            typedPass.isEmpty()
                                    ? (sameSavedServer ? SecureStorage.getWebdavPass(a) : "")
                                    : typedPass;
                    dismissHandle(handleRef[0]);
                    if (onSubmit != null) onSubmit.onSubmit(rawUrl, user, pass, saveFlag[0]);
                });
        box.addView(submitBtn, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] =
                MobileBottomSheet.showHandle(a, title, subtitle, null, null, box, true);
    }

    private static TextView fieldLabel(MainActivity a, MobileTheme.Palette p, String label) {
        TextView tv = a.text(label, 12.5f, p.textSecondary);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(5));
        return tv;
    }

    private static EditText createSheetInput(
            MainActivity a, MobileTheme.Palette p, String hint, String value, int inputType) {
        EditText et = new EditText(a);
        et.setHint(hint);
        et.setText(value == null ? "" : value);
        et.setTextColor(p.textPrimary);
        et.setHintTextColor(p.textTertiary);
        et.setTextSize(14f);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        et.setBackground(a.bg(p.bgSubtle, 12));
        return et;
    }

    private static LinearLayout.LayoutParams fieldParams(MainActivity a) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(10);
        return lp;
    }

    private static void uploadBackupToWebdav(
            final MainActivity a, final String rawUrl, final String user, final String pass) {
        if (a.privateMode) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        a.toast("正在上传配置备份到 WebDAV…");
        a.worker.execute(
                () -> {
                    try {
                        byte[] bytes = buildBackupPayload(a).toString(2).getBytes(StandardCharsets.UTF_8);
                        String fileName =
                                defaultBackupFileName(a.isTvDevice(), System.currentTimeMillis());
                        CloudSync.uploadWebdavBackup(rawUrl, user, pass, fileName, bytes);
                        a.ui.post(() -> a.toast("已备份到 WebDAV：" + fileName));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "WebDAV backup upload failed", error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "上传失败，请检查网络与 WebDAV 权限";
                        a.ui.post(() -> a.notice("WebDAV 备份失败：" + msg));
                    }
                });
    }

    private static void uploadBackupToNetdisk(
            final MainActivity a, final String driveKey, final String driveLabel) {
        if (a.privateMode) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        a.toast("正在备份配置到 " + driveLabel + "…");
        a.worker.execute(
                () -> {
                    try {
                        byte[] bytes = buildBackupPayload(a).toString(2).getBytes(StandardCharsets.UTF_8);
                        String fileName =
                                defaultBackupFileName(a.isTvDevice(), System.currentTimeMillis());
                        new PersonalNetdiskLibrary(a)
                                .uploadConfigBackup(driveKey, fileName, bytes);
                        a.ui.post(
                                () ->
                                        a.toast(
                                                "已备份到 "
                                                        + driveLabel
                                                        + " /"
                                                        + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME
                                                        + "/"
                                                        + fileName));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "Netdisk backup upload failed: " + driveKey, error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "上传失败，请检查网盘登录状态";
                        a.ui.post(() -> a.notice(driveLabel + "备份失败：" + msg));
                    }
                });
    }

    private static void uploadBackupToAlist(
            final MainActivity a, final AlistEngine.MountConfig mount) {
        if (a.privateMode) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        a.toast("正在备份配置到 AList · " + mount.name + "…");
        a.worker.execute(
                () -> {
                    try {
                        byte[] bytes = buildBackupPayload(a).toString(2).getBytes(StandardCharsets.UTF_8);
                        String fileName =
                                defaultBackupFileName(a.isTvDevice(), System.currentTimeMillis());
                        AlistEngine.Client client = new AlistEngine.Client(mount);
                        String dir =
                                AlistEngine.joinPath(
                                        mount.rootPath, PersonalNetdiskLibrary.BACKUP_FOLDER_NAME);
                        client.mkdir(dir);
                        client.uploadBytes(AlistEngine.joinPath(dir, fileName), bytes);
                        a.ui.post(
                                () ->
                                        a.toast(
                                                "已备份到 AList · "
                                                        + mount.name
                                                        + "："
                                                        + fileName));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "AList backup upload failed", error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "上传失败，请确认 AList 账号具有写入权限";
                        a.ui.post(() -> a.notice("AList 备份失败：" + msg));
                    }
                });
    }

    private static void browseAndRestoreFromWebdav(
            final MainActivity a, final String rawUrl, final String user, final String pass) {
        a.toast("正在读取 WebDAV 备份列表…");
        a.worker.execute(
                () -> {
                    try {
                        final List<CloudSync.RemoteBackupFile> files =
                                CloudSync.listWebdavBackups(rawUrl, user, pass);
                        if (files.isEmpty()) {
                            a.ui.post(
                                    () ->
                                            a.notice(
                                                    "WebDAV 中未找到 .json 备份文件（已检查 backups/ 与根目录）。"));
                            return;
                        }
                        final List<String> titles = new ArrayList<>();
                        final List<String> metas = new ArrayList<>();
                        for (CloudSync.RemoteBackupFile f : files) {
                            titles.add(f.name);
                            metas.add(formatBackupFileMeta(f.size, f.modified));
                        }
                        a.ui.post(
                                () ->
                                        showRemoteBackupPickerSheet(
                                                a,
                                                "选择 WebDAV 备份",
                                                webdavHostLabel(rawUrl)
                                                        + " · 共 "
                                                        + files.size()
                                                        + " 个备份",
                                                titles,
                                                metas,
                                                idx -> {
                                                    final CloudSync.RemoteBackupFile picked =
                                                            files.get(idx);
                                                    a.toast("正在下载 " + picked.name + "…");
                                                    a.worker.execute(
                                                            () -> {
                                                                try {
                                                                    String raw =
                                                                            CloudSync
                                                                                    .downloadWebdavBackup(
                                                                                            picked.url,
                                                                                            user,
                                                                                            pass);
                                                                    parseAndConfirmRestore(
                                                                            a,
                                                                            raw,
                                                                            "WebDAV · "
                                                                                    + picked.name);
                                                                } catch (Exception err) {
                                                                    AppLog.w(
                                                                            "BackupManager",
                                                                            "WebDAV download failed",
                                                                            err);
                                                                    String m =
                                                                            err.getMessage() != null
                                                                                    ? err
                                                                                            .getMessage()
                                                                                    : "读取失败";
                                                                    a.ui.post(
                                                                            () ->
                                                                                    a.notice(
                                                                                            "读取备份失败："
                                                                                                    + m));
                                                                }
                                                            });
                                                }));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "WebDAV list backups failed", error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "连接 WebDAV 失败";
                        a.ui.post(() -> a.notice("读取 WebDAV 备份失败：" + msg));
                    }
                });
    }

    private static void browseAndRestoreFromNetdisk(
            final MainActivity a, final String driveKey, final String driveLabel) {
        a.toast("正在读取 " + driveLabel + " 备份列表…");
        a.worker.execute(
                () -> {
                    try {
                        final PersonalNetdiskLibrary lib = new PersonalNetdiskLibrary(a);
                        final List<PersonalNetdiskLibrary.BackupFileEntry> files =
                                lib.listConfigBackups(driveKey);
                        if (files.isEmpty()) {
                            a.ui.post(
                                    () ->
                                            a.notice(
                                                    driveLabel
                                                            + " /"
                                                            + PersonalNetdiskLibrary
                                                                    .BACKUP_FOLDER_NAME
                                                            + " 目录中暂未找到配置备份。"));
                            return;
                        }
                        final List<String> titles = new ArrayList<>();
                        final List<String> metas = new ArrayList<>();
                        for (PersonalNetdiskLibrary.BackupFileEntry f : files) {
                            titles.add(f.name);
                            metas.add(formatBackupFileMeta(f.size, formatEpochTime(f.modifiedAt)));
                        }
                        a.ui.post(
                                () ->
                                        showRemoteBackupPickerSheet(
                                                a,
                                                "选择 " + driveLabel + " 备份",
                                                "/"
                                                        + PersonalNetdiskLibrary.BACKUP_FOLDER_NAME
                                                        + " · 共 "
                                                        + files.size()
                                                        + " 个备份",
                                                titles,
                                                metas,
                                                idx -> {
                                                    final PersonalNetdiskLibrary.BackupFileEntry
                                                            picked = files.get(idx);
                                                    a.toast("正在读取 " + picked.name + "…");
                                                    a.worker.execute(
                                                            () -> {
                                                                try {
                                                                    String raw =
                                                                            lib.downloadConfigBackup(
                                                                                    driveKey,
                                                                                    picked);
                                                                    parseAndConfirmRestore(
                                                                            a,
                                                                            raw,
                                                                            driveLabel
                                                                                    + " · "
                                                                                    + picked.name);
                                                                } catch (Exception err) {
                                                                    AppLog.w(
                                                                            "BackupManager",
                                                                            "Netdisk download failed",
                                                                            err);
                                                                    String m =
                                                                            err.getMessage() != null
                                                                                    ? err
                                                                                            .getMessage()
                                                                                    : "读取失败";
                                                                    a.ui.post(
                                                                            () ->
                                                                                    a.notice(
                                                                                            "读取备份失败："
                                                                                                    + m));
                                                                }
                                                            });
                                                }));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "Netdisk list backups failed", error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "读取失败，请检查网盘登录状态";
                        a.ui.post(() -> a.notice("读取 " + driveLabel + " 备份失败：" + msg));
                    }
                });
    }

    private static void browseAndRestoreFromAlist(
            final MainActivity a, final AlistEngine.MountConfig mount) {
        a.toast("正在读取 AList · " + mount.name + " 备份列表…");
        a.worker.execute(
                () -> {
                    try {
                        final AlistEngine.Client client = new AlistEngine.Client(mount);
                        String dir =
                                AlistEngine.joinPath(
                                        mount.rootPath, PersonalNetdiskLibrary.BACKUP_FOLDER_NAME);
                        AlistEngine.ListResult res = client.listDirectory(dir, 1, 50, true);
                        final List<AlistEngine.FsItem> files = new ArrayList<>();
                        if (res != null && res.items != null) {
                            for (AlistEngine.FsItem item : res.items) {
                                if (item == null || item.isDir) continue;
                                if (item.name.toLowerCase(Locale.ROOT).endsWith(".json")) {
                                    files.add(item);
                                }
                            }
                        }
                        Collections.sort(files, (x, y) -> y.name.compareToIgnoreCase(x.name));
                        if (files.isEmpty()) {
                            a.ui.post(
                                    () ->
                                            a.notice(
                                                    "AList · "
                                                            + mount.name
                                                            + " 的 "
                                                            + dir
                                                            + " 目录中暂未找到配置备份。"));
                            return;
                        }
                        final List<String> titles = new ArrayList<>();
                        final List<String> metas = new ArrayList<>();
                        for (AlistEngine.FsItem f : files) {
                            titles.add(f.name);
                            metas.add(formatBackupFileMeta(f.size, ""));
                        }
                        a.ui.post(
                                () ->
                                        showRemoteBackupPickerSheet(
                                                a,
                                                "选择 AList 备份",
                                                mount.name + " · 共 " + files.size() + " 个备份",
                                                titles,
                                                metas,
                                                idx -> {
                                                    final AlistEngine.FsItem picked = files.get(idx);
                                                    a.toast("正在读取 " + picked.name + "…");
                                                    a.worker.execute(
                                                            () -> {
                                                                try {
                                                                    String raw =
                                                                            client.downloadText(
                                                                                    picked.path,
                                                                                    Cms.MAX_JSON);
                                                                    parseAndConfirmRestore(
                                                                            a,
                                                                            raw,
                                                                            "AList · "
                                                                                    + picked.name);
                                                                } catch (Exception err) {
                                                                    AppLog.w(
                                                                            "BackupManager",
                                                                            "AList download failed",
                                                                            err);
                                                                    String m =
                                                                            err.getMessage() != null
                                                                                    ? err
                                                                                            .getMessage()
                                                                                    : "读取失败";
                                                                    a.ui.post(
                                                                            () ->
                                                                                    a.notice(
                                                                                            "读取备份失败："
                                                                                                    + m));
                                                                }
                                                            });
                                                }));
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "AList list backups failed", error);
                        String msg =
                                error.getMessage() != null && !error.getMessage().trim().isEmpty()
                                        ? error.getMessage().trim()
                                        : "无法访问备份目录";
                        a.ui.post(() -> a.notice("读取 AList 备份失败：" + msg));
                    }
                });
    }

    private static void showRemoteBackupPickerSheet(
            final MainActivity a,
            String title,
            String subtitle,
            List<String> fileNames,
            List<String> metas,
            final BackupPickAction onPick) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        List<View> rows = new ArrayList<>();
        for (int i = 0; i < fileNames.size(); i++) {
            final int idx = i;
            String name = fileNames.get(i);
            String meta = i < metas.size() ? metas.get(i) : "";
            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
            MobileSectionGroup.bindPressHighlight(row, p.bgPressed);

            LinearLayout col = a.vertical();
            TextView tvName = a.text(name, 14f, p.textPrimary);
            tvName.setTypeface(null, Typeface.BOLD);
            tvName.setSingleLine(true);
            tvName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(tvName);
            if (!meta.isEmpty()) {
                TextView tvMeta = a.text(meta, 12f, p.textSecondary);
                tvMeta.setPadding(0, a.dp(2), 0, 0);
                tvMeta.setSingleLine(true);
                col.addView(tvMeta);
            }
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

            MobileIcons.IconView chev =
                    MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 14f, p.textTertiary);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
            clp.leftMargin = a.dp(10);
            row.addView(chev, clp);

            row.setOnClickListener(
                    v -> {
                        dismissHandle(handleRef[0]);
                        if (onPick != null) onPick.onPick(idx);
                    });
            rows.add(row);
        }
        LinearLayout card = MobileSectionGroup.create(a, null, null, rows);
        handleRef[0] =
                MobileBottomSheet.showHandle(a, title, subtitle, null, null, card, true);
    }

    static void saveWallpaper(MainActivity a, InputStream stream) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int length;
        while ((length = stream.read(chunk)) != -1) {
            if (bytes.size() + length > 16 * 1024 * 1024) throw new IOException("Image too large");
            bytes.write(chunk, 0, length);
        }
        byte[] data = bytes.toByteArray();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Invalid image");
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > 1920
                || options.outHeight / options.inSampleSize > 1080) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (image == null) throw new IOException("Invalid image");
        File temporary = new File(a.getFilesDir(), "wallpaper.tmp");
        try {
            try (OutputStream output = new FileOutputStream(temporary)) {
                if (!image.compress(Bitmap.CompressFormat.JPEG, 90, output))
                    throw new IOException("Encoding failed");
            }
            if (!temporary.renameTo(new File(a.getFilesDir(), "wallpaper.jpg")))
                throw new IOException("Unable to save wallpaper");
        } finally {
            image.recycle();
            temporary.delete();
        }
        a.prefs.edit().putBoolean(Prefs.WALLPAPER_ENABLED, true).apply();
    }

    /**
     * Sanitizes user data for manual backup export and restore. For {@link Prefs#WATCH_HISTORY},
     * migrates non-sensitive {@code episodeKey}/{@code driveKey} while stripping legacy {@code
     * episodeUrl}, temporary download URLs, signed parameters, and local proxy leases.
     */
    static String sanitizeBackupUserData(String dataKey, Object rawValue) {
        if (Prefs.WATCH_HISTORY.equals(dataKey)) {
            if (rawValue == null) return null;
            String text =
                    rawValue instanceof String
                            ? ((String) rawValue).trim()
                            : String.valueOf(rawValue).trim();
            if ("null".equals(text)) return null;
            return WatchHistory.sanitizeHistoryJson(text);
        }
        return Prefs.sanitizeUserData(dataKey, rawValue);
    }

    /** Pure-JVM backup JSON parser & validator shared across local SAF, WebDAV, Netdisk, and AList. */
    static ParsedBackup parseAndValidateBackupJson(String rawJson) throws Exception {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            throw new IOException("备份文件为空");
        }
        JSONObject backup = new JSONObject(Cms.withoutComments(rawJson));
        if (!Prefs.isBackupObject(
                backup.optString("format", null),
                backup.optString("schema", null),
                backup.optInt("version", 0))) {
            throw new IOException("Invalid backup");
        }
        String origin =
                backup.has("origin") && !backup.optString("origin").isEmpty()
                        ? backup.optString("origin", "")
                        : backup.optString("configOrigin", "");
        String backupScope = backup.optString("deviceScope", "");
        String configJson;
        if (!backup.has("config") || backup.isNull("config")) {
            configJson = null;
        } else {
            configJson = Prefs.extractBackupConfigJson(backup.opt("config"));
            if (configJson == null) throw new IOException("Invalid backup config");
        }
        Cms.Config config = configJson == null ? null : Cms.parseConfig(configJson, origin);
        JSONObject settings = backup.optJSONObject("settings");
        JSONObject mobileSettings = backup.optJSONObject("mobileSettings");
        JSONArray rawSubs =
                settings == null ? null : settings.optJSONArray("saved_subscriptions");
        JSONArray savedSubscriptions = null;
        if (rawSubs != null) {
            if (rawSubs.length() > 64) {
                throw new IOException("备份订阅数量超限（最多 64 条）");
            }
            savedSubscriptions = new JSONArray();
            for (int i = 0; i < rawSubs.length(); i++) {
                JSONObject sub = rawSubs.getJSONObject(i);
                if (sub.optBoolean("isPrivate", false) || sub.optBoolean("hidden", false)) {
                    continue;
                }
                String subRaw = sub.optString("rawContent", "").trim();
                String subOrigin = sub.optString("url", "");
                if (subRaw.length() > 4 * 1024 * 1024) {
                    throw new IOException("备份订阅单条体积超限");
                }
                if (!subRaw.isEmpty()) {
                    Cms.parseConfig(subRaw, subOrigin);
                    savedSubscriptions.put(sub);
                }
            }
            if (savedSubscriptions.length() == 0) savedSubscriptions = null;
        }
        if (settings != null) {
            for (String key :
                    new String[] {
                        Prefs.WATCH_HISTORY,
                        Prefs.FAVORITES,
                        Prefs.GLOBAL_SEARCH_HISTORY
                    }) {
                if (!settings.has(key) || settings.isNull(key)) continue;
                JSONArray rows = new JSONArray(String.valueOf(settings.get(key)));
                for (int i = 0; i < rows.length(); i++) {
                    if (Prefs.GLOBAL_SEARCH_HISTORY.equals(key)) {
                        if (!(rows.get(i) instanceof String))
                            throw new IOException("Invalid search history");
                    } else {
                        JSONObject item = rows.getJSONObject(i);
                        if (item.optString("id").isEmpty() || item.optString("site").isEmpty())
                            throw new IOException("Invalid bookmark");
                    }
                }
            }
        }
        return new ParsedBackup(
                origin, backupScope, config, settings, mobileSettings, savedSubscriptions);
    }

    static JSONObject buildBackupPayload(MainActivity a) throws Exception {
        if (a.privateMode) {
            throw new IOException("隐私空间内禁止导出公开配置备份");
        }
        boolean tv = a.isTvDevice();
        JSONObject backup =
                new JSONObject()
                        .put("format", "MarcoMovie-1")
                        .put("schema", "marco-movie-backup")
                        .put("version", 2)
                        .put("deviceScope", tv ? Prefs.SCOPE_TV : Prefs.SCOPE_MOBILE)
                        .put("origin", "")
                        .put(
                                "config",
                                JSONObject.NULL);
        JSONObject settings = new JSONObject();
        for (String key : Prefs.KEYS) {
            if (!tv
                    && (Prefs.UI_SCALE_PERCENT.equals(key)
                            || Prefs.HOME_COLUMNS.equals(key)
                            || Prefs.HOME_ROWS.equals(key)
                            || Prefs.HOME_SECTIONS.equals(key))) {
                continue;
            }
            if (a.prefs.contains(key)) {
                settings.put(key, a.prefs.getAll().get(key));
            }
        }
        for (String dataKey :
                new String[] {
                    Prefs.LIVE_UDPXY_URL,
                    Prefs.LIVE_EPG_URL,
                    Prefs.WATCH_HISTORY,
                    Prefs.FAVORITES,
                    Prefs.GLOBAL_SEARCH_HISTORY
                }) {
            if (a.prefs.contains(dataKey)) {
                String clean = sanitizeBackupUserData(dataKey, a.prefs.getString(dataKey, ""));
                if (clean != null) settings.put(dataKey, clean);
            }
        }
        String savedLiveUrl = a.prefs.getString(Prefs.LIVE_URL, "");
        if (!MobileWebsiteSources.websiteOnly() && Cms.isHttp(savedLiveUrl)) {
            settings.put(Prefs.LIVE_URL, Cms.normalizeHttp(savedLiveUrl));
            settings.put(Prefs.LIVE_NAME, a.prefs.getString(Prefs.LIVE_NAME, "自定义直播源"));
        }
        try {
            if (!MobileWebsiteSources.websiteOnly() && a.configStore != null && a.configStore.directory != null) {
                ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                JSONArray subs = new JSONArray();
                for (ConfigLibrary.Entry entry : lib.entries()) {
                    String rawSub = lib.raw(entry);
                    if (rawSub != null && !rawSub.trim().isEmpty()) {
                        subs.put(
                                new JSONObject()
                                        .put("id", entry.id)
                                        .put("name", entry.name)
                                        .put("url", entry.origin)
                                        .put("rawContent", rawSub)
                                        .put("enabled", true)
                                        .put("isPrivate", false));
                    }
                }
                if (subs.length() > 0) {
                    settings.put("saved_subscriptions", subs);
                }
            }
        } catch (Exception ignored) {
        }
        backup.put("settings", settings);
        if (!tv) {
            SharedPreferences mobilePrefs = a.mobilePrefs();
            JSONObject mobileObj = new JSONObject();
            for (String mKey : Prefs.MOBILE_KEYS) {
                if (mobilePrefs.contains(mKey)) {
                    mobileObj.put(mKey, mobilePrefs.getAll().get(mKey));
                }
            }
            backup.put("mobileSettings", mobileObj);
        }
        return backup;
    }

    static void parseAndConfirmRestore(
            final MainActivity a, final String rawJson, final String sourceLabel) throws Exception {
        if (a.privateMode) {
            a.ui.post(() -> a.toast("请先退出隐私空间，再导出或恢复公开备份"));
            return;
        }
        final ParsedBackup parsed = parseAndValidateBackupJson(rawJson);
        final boolean sameScope =
                Prefs.shouldRestoreDeviceSettings(parsed.deviceScope, a.isTvDevice());
        final String prefix =
                sourceLabel != null && !sourceLabel.trim().isEmpty()
                        ? ("来源：" + sourceLabel.trim() + "\n")
                        : "";
        final String scopeHint =
                prefix
                        + (sameScope
                                ? "将恢复片源、订阅列表、直播、历史收藏及当前设备端的界面与播放偏好（本地 API 密钥与网盘授权保持不变）。"
                                : "检测到跨形态备份文件：仅恢复片源、订阅列表、直播源、收藏与观看历史，不会覆盖本端的界面布局与解码器设置。");
        final Runnable doRestore =
                () -> {
                    if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
                    try {
                        final int oldScale =
                                a.isTvDevice()
                                        ? a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)
                                        : a.mobilePrefs()
                                                .getInt(Prefs.MOBILE_UI_SCALE_PERCENT, 100);
                        restoreSettingsScoped(
                                a, parsed.settings, parsed.mobileSettings, parsed.deviceScope);
                        final String restoredSelectedSite =
                                parsed.settings != null && parsed.settings.has(Prefs.SELECTED_SITE)
                                        ? sanitizeBackupUserData(
                                                Prefs.SELECTED_SITE,
                                                parsed.settings.opt(Prefs.SELECTED_SITE))
                                        : null;
                        if (!MobileWebsiteSources.websiteOnly() && parsed.config != null) a.saveConfig(parsed.config, parsed.origin);
                        else a.refresh();
                        if (restoredSelectedSite != null && !restoredSelectedSite.isEmpty()) {
                            a.prefs.edit().putString(Prefs.SELECTED_SITE, restoredSelectedSite).apply();
                        }
                        if (!MobileWebsiteSources.websiteOnly() && parsed.savedSubscriptions != null
                                && a.configStore != null
                                && a.configStore.directory != null) {
                            final File storeDir = a.configStore.directory;
                            a.worker.execute(
                                    () -> {
                                        try {
                                            ConfigLibrary lib = new ConfigLibrary(storeDir);
                                            for (int idx = 0;
                                                    idx < parsed.savedSubscriptions.length();
                                                    idx++) {
                                                JSONObject sub =
                                                        parsed.savedSubscriptions.optJSONObject(
                                                                idx);
                                                if (sub == null) continue;
                                                if (sub.optBoolean("isPrivate", false)
                                                        || sub.optBoolean("hidden", false)) {
                                                    continue;
                                                }
                                                String subRaw =
                                                        sub.optString("rawContent", "").trim();
                                                if (subRaw.isEmpty()) continue;
                                                lib.rememberIfAbsent(
                                                        subRaw,
                                                        sub.optString("url", ""),
                                                        sub.optString("name", "已恢复的订阅"),
                                                        "");
                                            }
                                        } catch (Exception ignored) {
                                        }
                                        a.ui.post(
                                                () -> {
                                                    if (!a.isFinishing()
                                                            && !a.isDestroyed()
                                                            && !a.privateMode) {
                                                        CloudSyncDialog.scheduleAutoPush(a, true);
                                                    }
                                                });
                                    });
                        } else if (!a.privateMode) {
                            a.ui.postDelayed(
                                    () -> {
                                        if (!a.isFinishing()
                                                && !a.isDestroyed()
                                                && !a.privateMode) {
                                            CloudSyncDialog.scheduleAutoPush(a, true);
                                        }
                                    },
                                    400L);
                        }
                        a.toast("备份已恢复");
                        int newScale =
                                a.isTvDevice()
                                        ? a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)
                                        : a.mobilePrefs()
                                                .getInt(Prefs.MOBILE_UI_SCALE_PERCENT, 100);
                        if (oldScale != newScale) {
                            a.ui.postDelayed(
                                    () -> {
                                        if (!a.isFinishing() && !a.isDestroyed()) a.recreate();
                                    },
                                    350L);
                        }
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "restoreSettings failed", error);
                        a.notice("备份无法还原。");
                    }
                };
        a.ui.post(
                () -> {
                    if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
                    if (!a.isTvDevice()) {
                        MobileBottomSheet.showConfirm(
                                a, "还原备份？", scopeHint, "立即还原", false, doRestore);
                        return;
                    }
                    new AppDialog.Builder(a)
                            .setTitle("还原备份？")
                            .setMessage(scopeHint)
                            .setNegativeButton("取消", null)
                            .setPositiveButton("还原", (d, i) -> doRestore.run())
                            .show();
                });
    }

    private static boolean isSameOriginHttpUrl(String aUrl, String bUrl) {
        try {
            URI u1 = URI.create(aUrl.trim());
            URI u2 = URI.create(bUrl.trim());
            if (u1.getScheme() == null || u2.getScheme() == null) return false;
            if (u1.getHost() == null || u2.getHost() == null) return false;
            int p1 = u1.getPort() > 0 ? u1.getPort() : ("https".equalsIgnoreCase(u1.getScheme()) ? 443 : 80);
            int p2 = u2.getPort() > 0 ? u2.getPort() : ("https".equalsIgnoreCase(u2.getScheme()) ? 443 : 80);
            return u1.getScheme().equalsIgnoreCase(u2.getScheme())
                    && u1.getHost().equalsIgnoreCase(u2.getHost())
                    && p1 == p2;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void handleActivityResult(MainActivity a, int request, Uri uri) {
        if (a.privateMode && (request == 45 || request == 46)) return;
        a.worker.execute(
                () -> {
                    try {
                        if (request == 44) {
                            try (InputStream input = a.getContentResolver().openInputStream(uri)) {
                                saveWallpaper(a, input);
                            }
                        } else if (request == 45) {
                            JSONObject backup = buildBackupPayload(a);
                            try (OutputStream output =
                                    a.getContentResolver().openOutputStream(uri, "wt")) {
                                output.write(backup.toString(2).getBytes(StandardCharsets.UTF_8));
                            }
                        } else if (request == 46) {
                            String raw;
                            try (InputStream input = a.getContentResolver().openInputStream(uri)) {
                                raw = Cms.read(input, Cms.MAX_JSON);
                            }
                            parseAndConfirmRestore(a, raw, "本地文件");
                            return;
                        }
                        a.ui.post(
                                () -> {
                                    a.refresh();
                                    a.toast(request == 45 ? "备份已保存" : "壁纸已更新");
                                });
                    } catch (Exception error) {
                        AppLog.w("BackupManager", "file result " + request + " failed", error);
                        a.ui.post(() -> a.notice("文件无法处理。请检查文件格式与可用存储空间。"));
                    }
                });
    }

    /** Legacy TV restore entry kept compatible with TV instrumentation probes. */
    static void restoreSettings(MainActivity a, JSONObject settings) {
        restoreSettingsScoped(a, settings, null, a.isTvDevice() ? Prefs.SCOPE_TV : "");
    }

    static void restoreSettingsScoped(
            MainActivity a, JSONObject settings, JSONObject mobileSettings, String backupScope) {
        boolean tv = a.isTvDevice();
        boolean fullDeviceSettings = Prefs.shouldRestoreDeviceSettings(backupScope, tv);
        if (settings != null) {
            SharedPreferences.Editor edit = a.prefs.edit();
            for (String key : Prefs.KEYS) {
                if (!fullDeviceSettings && !Prefs.CROSS_FORM_SAFE_KEYS.contains(key)) {
                    continue;
                }
                if (!tv
                        && (Prefs.UI_SCALE_PERCENT.equals(key)
                                || Prefs.HOME_COLUMNS.equals(key)
                                || Prefs.HOME_ROWS.equals(key)
                                || Prefs.HOME_SECTIONS.equals(key))) {
                    continue;
                }
                Object clean = Prefs.sanitizeSetting(key, settings.opt(key));
                if (clean instanceof Boolean) edit.putBoolean(key, (Boolean) clean);
                else if (clean instanceof Float) edit.putFloat(key, (Float) clean);
                else if (clean instanceof Integer) edit.putInt(key, (Integer) clean);
            }
            for (String dataKey :
                    new String[] {
                        Prefs.LIVE_UDPXY_URL,
                        Prefs.LIVE_EPG_URL,
                        Prefs.LIVE_URL,
                        Prefs.LIVE_NAME,
                        Prefs.FAVORITES,
                        Prefs.GLOBAL_SEARCH_HISTORY
                    }) {
                if (settings.has(dataKey)) {
                    String cleanData = sanitizeBackupUserData(dataKey, settings.opt(dataKey));
                    if (cleanData != null) edit.putString(dataKey, cleanData);
                }
            }
            edit.apply();
            if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
                String cleanHistory =
                        sanitizeBackupUserData(
                                Prefs.WATCH_HISTORY, settings.opt(Prefs.WATCH_HISTORY));
                final boolean validCandidate = WatchHistory.validateBackupJson(cleanHistory) != null;
                if (!validCandidate) {
                    a.notice("备份中的观看历史格式错误，未能恢复观看历史。");
                }
                WatchHistory.enqueueBackupRestore(
                        a.historyPersistence(),
                        cleanHistory,
                        restored ->
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing() || a.isDestroyed()) return;
                                            if (!restored && validCandidate) {
                                                a.notice("备份中的观看历史格式错误，未能恢复观看历史。");
                                            } else if (restored
                                                    && a.current != null
                                                    && a.player == null) {
                                                a.refresh();
                                            }
                                        }));
            }
            a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false);
            LiveController.clearCatalogCache();
        }
        if (!tv && fullDeviceSettings && mobileSettings != null) {
            SharedPreferences.Editor mEdit = a.mobilePrefs().edit();
            for (String mKey : Prefs.MOBILE_KEYS) {
                Object clean = Prefs.sanitizeMobileSetting(mKey, mobileSettings.opt(mKey));
                if (clean instanceof Boolean) mEdit.putBoolean(mKey, (Boolean) clean);
                else if (clean instanceof Float) mEdit.putFloat(mKey, (Float) clean);
                else if (clean instanceof Integer) mEdit.putInt(mKey, (Integer) clean);
                else if (clean instanceof String) mEdit.putString(mKey, (String) clean);
            }
            mEdit.apply();
            MobileSearchPage.resetScopeMemory();
            LiveController.clearCatalogCache();
        }
    }
}
