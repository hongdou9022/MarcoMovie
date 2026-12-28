package com.pilipala.marcomovie;

import android.Manifest;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Read-only fallback for TV firmware without a document picker. */
final class LocalConfigBrowser {
    static final int REQUEST_READ = 1452;
    static final int MODE_CONFIG = 0;
    static final int MODE_LIVE = 1;
    static final int MODE_BACKUP_RESTORE = 2;
    static final int MODE_WALLPAPER = 3;

    private static volatile int pendingMode = MODE_CONFIG;

    static void open(MainActivity a) {
        openMode(a, MODE_CONFIG);
    }

    static void open(MainActivity a, boolean liveOnly) {
        openMode(a, liveOnly ? MODE_LIVE : MODE_CONFIG);
    }

    static void openForBackupRestore(MainActivity a) {
        openMode(a, MODE_BACKUP_RESTORE);
    }

    static void openForWallpaper(MainActivity a) {
        openMode(a, MODE_WALLPAPER);
    }

    static void openMode(MainActivity a, int mode) {
        pendingMode = mode;
        boolean hasExternalPerm =
                Build.VERSION.SDK_INT < 23
                        || a.hasFullStoragePermission()
                        || a.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                                == PackageManager.PERMISSION_GRANTED;
        if (!hasExternalPerm) {
            a.requestPermissions(
                    new String[] {Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_READ);
            return;
        }
        presentRoots(a, mode, true);
    }

    private static boolean hasAnyAppOwnedBackupDir(MainActivity a) {
        File appBackupDir = new File(a.getFilesDir(), "backups");
        if (appBackupDir.isDirectory()) return true;
        File extFiles = a.getExternalFilesDir(null);
        return extFiles != null && new File(extFiles, "backups").isDirectory();
    }

    private static void presentRoots(MainActivity a, int mode, boolean includePublicStorage) {
        List<File> roots = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (mode == MODE_BACKUP_RESTORE) {
            File appBackupDir = new File(a.getFilesDir(), "backups");
            if (appBackupDir.isDirectory()) {
                roots.add(appBackupDir);
                labels.add("应用内置备份目录");
            }
            File extFiles = a.getExternalFilesDir(null);
            if (extFiles != null) {
                File extBackups = new File(extFiles, "backups");
                if (extBackups.isDirectory() && !roots.contains(extBackups)) {
                    roots.add(extBackups);
                    labels.add("本机专属备份目录");
                }
            }
        }
        if (includePublicStorage) {
            File downloads =
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloads != null && !roots.contains(downloads)) {
                roots.add(downloads);
                labels.add("下载目录 (Download)");
            }
            if (mode == MODE_WALLPAPER) {
                File pictures =
                        Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_PICTURES);
                if (pictures != null && pictures.exists() && !roots.contains(pictures)) {
                    roots.add(pictures);
                    labels.add("图片目录 (Pictures)");
                }
                File dcim =
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM);
                if (dcim != null && dcim.exists() && !roots.contains(dcim)) {
                    roots.add(dcim);
                    labels.add("相册目录 (DCIM)");
                }
            }
            File extStorage = Environment.getExternalStorageDirectory();
            if (extStorage != null && !roots.contains(extStorage)) {
                roots.add(extStorage);
                labels.add("内部存储");
            }
        }
        File[] dirs = a.getExternalFilesDirs(null);
        if (dirs != null)
            for (File dir : dirs) {
                if (dir == null) continue;
                if (includePublicStorage) {
                    String full = dir.getAbsolutePath();
                    int cut = full.indexOf("/Android/data/");
                    if (cut > 0) {
                        File volume = new File(full.substring(0, cut));
                        if (!roots.contains(volume)) {
                            roots.add(volume);
                            labels.add("外部存储 / U盘 · " + volume.getName());
                        }
                    }
                }
                if (!roots.contains(dir)) {
                    roots.add(dir);
                    labels.add("应用专属目录 · " + dir.getName());
                }
            }
        if (roots.isEmpty()) {
            runAltAction(a, mode);
            return;
        }
        String dialogTitle;
        String altLabel;
        if (mode == MODE_LIVE) {
            dialogTitle = "选择本地直播源文件的位置";
            altLabel = "扫码 / 网址导入";
        } else if (mode == MODE_BACKUP_RESTORE) {
            dialogTitle = "选择本地或 U盘中的备份文件 (.json)";
            altLabel = "手机/电脑扫码上传";
        } else if (mode == MODE_WALLPAPER) {
            dialogTitle = "选择本地或 U盘中的壁纸图片";
            altLabel = "扫码上传 / 图片网址";
        } else {
            dialogTitle = "选择配置文件的位置";
            altLabel = "手机扫码";
        }
        new AppDialog.Builder(a)
                .setTitle(dialogTitle)
                .setItems(
                        labels.toArray(new String[0]),
                        (d, which) -> folderMode(a, roots.get(which), roots.get(which), mode))
                .setNegativeButton(altLabel, (d, w) -> runAltAction(a, mode))
                .show();
    }

    private static void runAltAction(MainActivity a, int mode) {
        if (mode == MODE_LIVE) {
            SourceController.showLiveImportDialog(a);
        } else if (mode == MODE_BACKUP_RESTORE) {
            TvBackupTransferDialog.showRestoreQr(a);
        } else if (mode == MODE_WALLPAPER) {
            new WallpaperUploadDialog(a, a::refresh).show();
        } else {
            a.importDialog();
        }
    }

    static void resumeAfterPermission(MainActivity a, boolean granted) {
        int mode = pendingMode;
        if (granted || a.hasFullStoragePermission()) {
            presentRoots(a, mode, true);
        } else if (mode == MODE_BACKUP_RESTORE && hasAnyAppOwnedBackupDir(a)) {
            a.toast("未获得外部存储权限，正在显示应用内置备份目录");
            presentRoots(a, mode, false);
        } else if (mode == MODE_LIVE) {
            a.toast("未获得存储读取权限，可改用手机扫码或输入网址导入直播源");
            SourceController.showLiveImportDialog(a);
        } else if (mode == MODE_BACKUP_RESTORE) {
            a.toast("未获得存储读取权限，已切换为局域网扫码上传还原");
            TvBackupTransferDialog.showRestoreQr(a);
        } else if (mode == MODE_WALLPAPER) {
            a.toast("未获得存储读取权限，可扫码上传或通过图片地址导入壁纸");
            new WallpaperUploadDialog(a, a::refresh).show();
        } else {
            a.importDialog();
        }
    }

    static boolean supported(String name) {
        return supportedMode(name, MODE_CONFIG);
    }

    static boolean supported(String name, boolean liveOnly) {
        return supportedMode(name, liveOnly ? MODE_LIVE : MODE_CONFIG);
    }

    static boolean supportedMode(String name, int mode) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.ROOT);
        if (mode == MODE_BACKUP_RESTORE) {
            return s.endsWith(".json") || s.endsWith(".bak");
        }
        if (mode == MODE_WALLPAPER) {
            return s.endsWith(".jpg")
                    || s.endsWith(".jpeg")
                    || s.endsWith(".png")
                    || s.endsWith(".webp")
                    || s.endsWith(".bmp")
                    || s.endsWith(".gif");
        }
        if (mode == MODE_LIVE) {
            return s.endsWith(".m3u")
                    || s.endsWith(".m3u8")
                    || s.endsWith(".txt")
                    || s.endsWith(".json");
        }
        return s.endsWith(".json")
                || s.endsWith(".txt")
                || s.endsWith(".zip")
                || s.endsWith(".m3u")
                || s.endsWith(".m3u8")
                || s.endsWith(".py")
                || s.endsWith(".js")
                || s.endsWith(".mjs");
    }

    private static void folderMode(MainActivity a, File root, File current, int mode) {
        int generation = a.generation;
        a.worker.execute(
                () -> {
                    List<File> entries = new ArrayList<>();
                    try {
                        File[] list = current.listFiles();
                        String prefix = root.getCanonicalPath() + File.separator;
                        final java.util.Map<File, Boolean> dirSnap = new java.util.HashMap<>();
                        if (list != null) {
                            for (File f : list) {
                                if (f == null) continue;
                                try {
                                    if (f.isHidden()) continue;
                                    boolean isDir = f.isDirectory();
                                    if (!isDir
                                            && !(f.isFile() && supportedMode(f.getName(), mode))) {
                                        continue;
                                    }
                                    if (f.getCanonicalPath().startsWith(prefix)) {
                                        dirSnap.put(f, isDir);
                                        entries.add(f);
                                    }
                                } catch (IOException | SecurityException ignoredEntry) {
                                }
                            }
                        }
                        Collections.sort(
                                entries,
                                (x, y) -> {
                                    boolean dx = Boolean.TRUE.equals(dirSnap.get(x));
                                    boolean dy = Boolean.TRUE.equals(dirSnap.get(y));
                                    return dx == dy
                                            ? x.getName().compareToIgnoreCase(y.getName())
                                            : (dx ? -1 : 1);
                                });
                    } catch (IOException | SecurityException unavailable) {
                        entries.clear();
                    }
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || generation != a.generation) return;
                                pageMode(a, root, current, entries, 0, mode);
                            });
                });
    }

    private static void pageMode(
            MainActivity a, File root, File current, List<File> entries, int start, int mode) {
        int end = Math.min(start + 32, entries.size());
        List<String> labels = new ArrayList<>();
        labels.add(current.equals(root) ? "返回存储位置" : "上一级目录");
        for (int i = start; i < end; i++) {
            File f = entries.get(i);
            labels.add(f.getName() + (f.isDirectory() ? "/" : ""));
        }
        int prev = start > 0 ? labels.size() : -1;
        if (prev >= 0) labels.add("上一页");
        int next = end < entries.size() ? labels.size() : -1;
        if (next >= 0) labels.add("下一页");
        String emptyTitle;
        String altLabel;
        if (mode == MODE_LIVE) {
            emptyTitle = "此目录没有可读取的直播源文件 (M3U/TXT/JSON)";
            altLabel = "扫码 / 网址导入";
        } else if (mode == MODE_BACKUP_RESTORE) {
            emptyTitle = "此目录没有找到备份文件 (.json)";
            altLabel = "手机/电脑扫码上传";
        } else if (mode == MODE_WALLPAPER) {
            emptyTitle = "此目录没有找到图片文件 (JPG/PNG/WebP)";
            altLabel = "扫码上传 / 图片网址";
        } else {
            emptyTitle = "此目录没有可读取的配置文件";
            altLabel = "手机扫码";
        }
        String title = entries.isEmpty() ? emptyTitle : current.getName();
        AppDialog.Builder picker =
                new AppDialog.Builder(a)
                        .setTitle(title)
                        .setItems(
                                labels.toArray(new String[0]),
                                (d, w) -> {
                                    if (w == 0) {
                                        if (current.equals(root)) openMode(a, mode);
                                        else folderMode(a, root, current.getParentFile(), mode);
                                    } else if (w == prev)
                                        pageMode(a, root, current, entries, start - 32, mode);
                                    else if (w == next)
                                        pageMode(a, root, current, entries, end, mode);
                                    else {
                                        File selected = entries.get(start + w - 1);
                                        if (selected.isDirectory()) {
                                            folderMode(a, root, selected, mode);
                                        } else if (mode == MODE_BACKUP_RESTORE) {
                                            SettingsScreen.result(a, 46, Uri.fromFile(selected));
                                        } else if (mode == MODE_WALLPAPER) {
                                            SettingsScreen.result(a, 44, Uri.fromFile(selected));
                                        } else {
                                            TvLocalSourceImporter.importUris(
                                                    a,
                                                    Collections.singletonList(
                                                            Uri.fromFile(selected)),
                                                    mode == MODE_LIVE);
                                        }
                                    }
                                })
                        .setNegativeButton(altLabel, (d, w) -> runAltAction(a, mode));
        if (mode == MODE_CONFIG) {
            List<File> files = new ArrayList<>();
            for (File f : entries) if (f.isFile()) files.add(f);
            if (!files.isEmpty()) picker.setNeutralButton("批量选择", (d, w) -> chooseFiles(a, files));
        } else if (mode == MODE_WALLPAPER) {
            picker.setNeutralButton("输入图片网址", (d, w) -> new SettingsScreen(a).wallpaperUrl());
        }
        picker.show();
    }

    private static void chooseFiles(MainActivity a, List<File> files) {
        List<String> names = new ArrayList<>();
        for (File file : files) names.add(file.getName());
        android.widget.ListView list = new android.widget.ListView(a);
        list.setLayoutParams(
                new android.widget.LinearLayout.LayoutParams(
                        -1, Math.min(a.dp(240), Math.max(a.dp(80), a.windowHeight() / 3))));
        list.setChoiceMode(android.widget.ListView.CHOICE_MODE_MULTIPLE);
        list.setAdapter(
                new android.widget.ArrayAdapter<>(
                        a, android.R.layout.simple_list_item_multiple_choice, names));
        new AppDialog.Builder(a)
                .setTitle("选择要添加的本地文件")
                .setView(list)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "添加所选",
                        (dialog, which) -> {
                            List<Uri> uris = new ArrayList<>();
                            for (int i = 0; i < files.size(); i++)
                                if (list.isItemChecked(i)) uris.add(Uri.fromFile(files.get(i)));
                            if (uris.isEmpty()) a.toast("未选择文件");
                            else TvLocalSourceImporter.importUris(a, uris, false);
                        })
                .show();
    }

    private LocalConfigBrowser() {}
}
