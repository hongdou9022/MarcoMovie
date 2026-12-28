package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * TV-native LAN QR transfer dialog for exporting or restoring full Marco Movie backup JSON files
 * without requiring system DocumentsUI or a third-party file manager on the television.
 */
final class TvBackupTransferDialog {
    private static final int MAX_UPLOAD_BYTES = 64 * 1024 * 1024;
    private static final long TTL_MS = TimeUnit.MINUTES.toMillis(8);

    private TvBackupTransferDialog() {}

    static void showExportQr(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        a.toast("正在准备备份文件…");
        a.worker.execute(
                () -> {
                    final File staged;
                    try {
                        staged = SettingsScreen.exportBackupToTempFile(a, null);
                    } catch (Exception err) {
                        final String msg =
                                err.getMessage() != null && !err.getMessage().trim().isEmpty()
                                        ? err.getMessage().trim()
                                        : "生成备份文件失败";
                        a.ui.post(() -> a.notice(msg));
                        return;
                    }
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) {
                                    staged.delete();
                                    return;
                                }
                                presentQrDialog(a, true, staged);
                            });
                });
    }

    static void showRestoreQr(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        presentQrDialog(a, false, null);
    }

    private static void presentQrDialog(
            final MainActivity a, final boolean exportMode, final File stagedExportFile) {
        LanBackupServer server = null;
        try {
            String ip = PhoneConfigDialog.lanAddress();
            String fileName =
                    "marco-movie-backup-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                                    .format(new Date())
                            + ".json";
            final AppDialog[] dialogRef = new AppDialog[1];
            server =
                    new LanBackupServer(
                            exportMode,
                            stagedExportFile,
                            fileName,
                            uploadedFile ->
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing() || a.isDestroyed()) {
                                                    uploadedFile.delete();
                                                    return;
                                                }
                                                if (dialogRef[0] != null
                                                        && dialogRef[0].isShowing()) {
                                                    dialogRef[0].dismiss();
                                                }
                                                SettingsScreen.result(
                                                        a, 46, Uri.fromFile(uploadedFile));
                                            }),
                            () -> a.ui.post(() -> a.toast("备份文件已开始发送到手机/电脑，下载完成后可关闭此窗口")));
            final LanBackupServer activeServer = server;
            String urlStr = activeServer.address(ip);

            LinearLayout panel = a.vertical();
            panel.setGravity(Gravity.CENTER_HORIZONTAL);
            panel.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));

            TextView note =
                    a.text(
                            exportMode
                                    ? "请确保手机或电脑与电视连接同一局域网，扫码或在浏览器打开下方地址即可直接下载备份文件。"
                                    : "请确保手机或电脑与电视连接同一局域网，扫码或在浏览器打开下方地址即可上传备份文件 (.json) 还原。",
                            13.5f,
                            MainActivity.MUTED);
            note.setGravity(Gravity.CENTER);
            panel.addView(note);
            a.gap(panel, 14);

            int qrSize =
                    Math.min(a.dp(176), Math.max(a.dp(136), Math.round(a.windowHeight() * 0.30f)));
            BitMatrix matrix =
                    new QRCodeWriter().encode(urlStr, BarcodeFormat.QR_CODE, qrSize, qrSize);
            int[] pixels = new int[qrSize * qrSize];
            for (int y = 0; y < qrSize; y++) {
                for (int x = 0; x < qrSize; x++) {
                    pixels[y * qrSize + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            LinearLayout qrCard = a.vertical();
            qrCard.setGravity(Gravity.CENTER);
            qrCard.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
            qrCard.setBackground(a.bg(Color.WHITE, 18));
            ImageView qr = new ImageView(a);
            qr.setTag(exportMode ? "backup-export-qr" : "backup-restore-qr");
            qr.setImageBitmap(Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888));
            qrCard.addView(qr, new LinearLayout.LayoutParams(qrSize, qrSize));
            panel.addView(qrCard, new LinearLayout.LayoutParams(-2, -2));

            TextView urlView = a.text(urlStr, 12.5f, MainActivity.WHITE);
            urlView.setTypeface(Typeface.MONOSPACE);
            urlView.setGravity(Gravity.CENTER);
            urlView.setPadding(0, a.dp(12), 0, 0);
            panel.addView(urlView);

            TextView tip = a.text("仅限当前局域网一次性访问 · 二维码 8 分钟内有效", 11.5f, MainActivity.MUTED);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, a.dp(6), 0, 0);
            panel.addView(tip);

            AppDialog dialog =
                    new AppDialog.Builder(a)
                            .setTitle(exportMode ? "扫码下载配置备份" : "扫码上传备份还原")
                            .setView(panel)
                            .setNegativeButton("关闭", null)
                            .create();
            dialogRef[0] = dialog;
            final Runnable cleanupResources =
                    () -> {
                        activeServer.close();
                        if (stagedExportFile != null) {
                            stagedExportFile.delete();
                        }
                    };
            final Runnable expireTask =
                    () -> {
                        if (dialog.isShowing()) {
                            dialog.dismiss();
                            a.toast("备份传输二维码已过期，请重新打开");
                        } else {
                            cleanupResources.run();
                        }
                    };
            panel.addOnAttachStateChangeListener(
                    new android.view.View.OnAttachStateChangeListener() {
                        @Override
                        public void onViewAttachedToWindow(android.view.View v) {}

                        @Override
                        public void onViewDetachedFromWindow(android.view.View v) {
                            a.ui.removeCallbacks(expireTask);
                            cleanupResources.run();
                        }
                    });
            dialog.setOnDismissListener(
                    d -> {
                        a.ui.removeCallbacks(expireTask);
                        cleanupResources.run();
                    });
            dialog.show();
            a.ui.postDelayed(expireTask, TTL_MS);
        } catch (Exception err) {
            if (server != null) server.close();
            if (stagedExportFile != null) stagedExportFile.delete();
            a.notice("局域网传输服务启动失败：" + a.message(err));
        }
    }

    private interface UploadReceiver {
        void onUploaded(File tempFile);
    }

    private static final class LanBackupServer implements Closeable {
        private final boolean exportMode;
        private final File exportFile;
        private final String downloadName;
        private final UploadReceiver uploadReceiver;
        private final Runnable onDownloaded;
        private final ServerSocket socket;
        private final String basePath;
        private final long expiresNs;
        private volatile boolean closed;
        private final java.util.concurrent.atomic.AtomicBoolean uploadAccepted =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        private final ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        0,
                        3,
                        10,
                        TimeUnit.SECONDS,
                        new SynchronousQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "tv-backup-lan");
                            t.setDaemon(true);
                            return t;
                        });

        LanBackupServer(
                boolean exportMode,
                File exportFile,
                String downloadName,
                UploadReceiver uploadReceiver,
                Runnable onDownloaded)
                throws IOException {
            this.exportMode = exportMode;
            this.exportFile = exportFile;
            this.downloadName = downloadName;
            this.uploadReceiver = uploadReceiver;
            this.onDownloaded = onDownloaded;
            this.expiresNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS);
            byte[] token = new byte[16];
            new SecureRandom().nextBytes(token);
            StringBuilder hex = new StringBuilder(32);
            for (byte b : token) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            this.basePath = "/backup/" + hex;
            this.socket = new ServerSocket();
            this.socket.bind(new InetSocketAddress("0.0.0.0", 0));
            Thread accept =
                    new Thread(
                            () -> {
                                while (!closed) {
                                    try {
                                        final Socket client = socket.accept();
                                        try {
                                            pool.execute(() -> handle(client));
                                        } catch (RejectedExecutionException full) {
                                            client.close();
                                        }
                                    } catch (IOException e) {
                                        if (!closed) close();
                                    }
                                }
                            },
                            "tv-backup-lan-accept");
            accept.setDaemon(true);
            accept.start();
        }

        String address(String host) {
            return "http://" + host + ":" + socket.getLocalPort() + basePath;
        }

        private void handle(Socket client) {
            try (Socket c = client) {
                c.setSoTimeout(30_000);
                InputStream in = c.getInputStream();
                OutputStream out = c.getOutputStream();
                if (closed || System.nanoTime() >= expiresNs) {
                    writeTextResponse(out, "410 Gone", "text/plain; charset=utf-8", "二维码已过期");
                    return;
                }
                String requestLine = readAsciiLine(in);
                if (requestLine == null || requestLine.isEmpty()) return;
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) return;
                String method = parts[0].toUpperCase(Locale.ROOT);
                String path = parts[1];
                int qIdx = path.indexOf('?');
                if (qIdx >= 0) path = path.substring(0, qIdx);

                int contentLength = 0;
                int headerCount = 0;
                String headerLine;
                while ((headerLine = readAsciiLine(in)) != null && !headerLine.isEmpty()) {
                    if (++headerCount > 64) {
                        writeTextResponse(
                                out,
                                "431 Request Header Fields Too Large",
                                "text/plain; charset=utf-8",
                                "请求头过多");
                        return;
                    }
                    int colon = headerLine.indexOf(':');
                    if (colon > 0) {
                        String k = headerLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                        String v = headerLine.substring(colon + 1).trim();
                        if ("content-length".equals(k)) {
                            try {
                                contentLength = Integer.parseInt(v);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }

                if (exportMode) {
                    if ("GET".equals(method) && (basePath + "/download").equals(path)) {
                        if (exportFile == null || !exportFile.isFile()) {
                            writeTextResponse(
                                    out, "404 Not Found", "text/plain; charset=utf-8", "备份不存在");
                            return;
                        }
                        String headers =
                                "HTTP/1.1 200 OK\r\n"
                                        + "Content-Type: application/json; charset=utf-8\r\n"
                                        + "Content-Disposition: attachment; filename=\""
                                        + downloadName
                                        + "\"\r\n"
                                        + "Content-Length: "
                                        + exportFile.length()
                                        + "\r\n"
                                        + "Cache-Control: no-store\r\n"
                                        + "Connection: close\r\n\r\n";
                        out.write(headers.getBytes(StandardCharsets.UTF_8));
                        byte[] buf = new byte[65536];
                        try (FileInputStream fis = new FileInputStream(exportFile)) {
                            int n;
                            while ((n = fis.read(buf)) >= 0) {
                                if (n > 0) out.write(buf, 0, n);
                            }
                        }
                        out.flush();
                        if (onDownloaded != null) onDownloaded.run();
                        return;
                    }
                    if ("GET".equals(method) && basePath.equals(path)) {
                        String html =
                                "<!doctype html><html><head><meta charset='utf-8'>"
                                        + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                                        + "<title>Marco Movie 备份下载</title>"
                                        + "<style>body{background:#111318;color:#f5f5f7;font-family:-apple-system,sans-serif;padding:28px;text-align:center}"
                                        + ".card{max-width:420px;margin:24px auto;background:#1c1f26;border-radius:18px;padding:24px;border:1px solid rgba(255,255,255,.12)}"
                                        + "a.btn{display:block;background:#f5f5f7;color:#111318;text-decoration:none;font-weight:700;padding:14px 20px;border-radius:12px;margin-top:18px}</style></head>"
                                        + "<body><div class='card'><h2>Marco Movie 电视备份</h2>"
                                        + "<p style='color:#9ca3af;font-size:14px'>点击下方按钮将电视配置与偏好备份保存到手机或电脑</p>"
                                        + "<a class='btn' href='"
                                        + basePath
                                        + "/download'>下载 "
                                        + downloadName
                                        + "</a></div></body></html>";
                        writeTextResponse(out, "200 OK", "text/html; charset=utf-8", html);
                        return;
                    }
                } else {
                    if ("GET".equals(method) && basePath.equals(path)) {
                        String html =
                                "<!doctype html><html><head><meta charset='utf-8'>"
                                        + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                                        + "<title>Marco Movie 还原备份</title>"
                                        + "<style>body{background:#111318;color:#f5f5f7;font-family:-apple-system,sans-serif;padding:28px;text-align:center}"
                                        + ".card{max-width:420px;margin:24px auto;background:#1c1f26;border-radius:18px;padding:24px;border:1px solid rgba(255,255,255,.12)}"
                                        + "button{width:100%;background:#f5f5f7;color:#111318;border:none;font-weight:700;padding:14px 20px;border-radius:12px;margin-top:16px;font-size:15px}"
                                        + "input{margin-top:12px;color:#e5e7eb;width:100%}</style></head>"
                                        + "<body><div class='card'><h2>上传备份到电视</h2>"
                                        + "<p style='color:#9ca3af;font-size:14px'>选择之前保存的 marco-movie-backup.json 文件，上传后在电视上确认还原</p>"
                                        + "<input id='f' type='file' accept='.json,application/json'>"
                                        + "<button id='b' onclick='up()'>上传并发送到电视</button>"
                                        + "<p id='s' style='color:#9ca3af;font-size:13px;margin-top:12px'></p></div>"
                                        + "<script>async function up(){const f=document.getElementById('f').files[0];const s=document.getElementById('s');"
                                        + "if(!f){s.textContent='请先选择备份 JSON 文件';return;}s.textContent='正在上传…';"
                                        + "try{const r=await fetch('"
                                        + basePath
                                        + "/upload',{method:'POST',headers:{'Content-Type':'application/json'},body:f});"
                                        + "const t=await r.text();s.textContent=r.ok?'已发送到电视，请在电视弹窗中点击确认还原':('失败：'+t);}catch(e){s.textContent='上传失败：'+e;}}</script></body></html>";
                        writeTextResponse(out, "200 OK", "text/html; charset=utf-8", html);
                        return;
                    }
                    if ("POST".equals(method) && (basePath + "/upload").equals(path)) {
                        if (contentLength <= 2 || contentLength > MAX_UPLOAD_BYTES) {
                            writeTextResponse(
                                    out,
                                    "413 Payload Too Large",
                                    "text/plain; charset=utf-8",
                                    "备份文件大小无效或超过 64MB 上限");
                            return;
                        }
                        if (!uploadAccepted.compareAndSet(false, true)) {
                            writeTextResponse(
                                    out, "409 Conflict", "text/plain; charset=utf-8", "已有备份正在处理中");
                            return;
                        }
                        File tmp = File.createTempFile("tv-lan-restore-", ".json");
                        tmp.deleteOnExit();
                        int remaining = contentLength;
                        byte[] buf = new byte[65536];
                        try (FileOutputStream fos = new FileOutputStream(tmp)) {
                            while (remaining > 0) {
                                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                                if (n < 0) break;
                                fos.write(buf, 0, n);
                                remaining -= n;
                            }
                            fos.getFD().sync();
                        }
                        if (remaining != 0) {
                            tmp.delete();
                            uploadAccepted.set(false);
                            writeTextResponse(
                                    out,
                                    "400 Bad Request",
                                    "text/plain; charset=utf-8",
                                    "上传中断，文件不完整");
                            return;
                        }
                        writeTextResponse(out, "200 OK", "text/plain; charset=utf-8", "OK");
                        out.flush();
                        close();
                        if (uploadReceiver != null) uploadReceiver.onUploaded(tmp);
                        return;
                    }
                }
                writeTextResponse(out, "404 Not Found", "text/plain; charset=utf-8", "Not Found");
            } catch (Throwable ignored) {
            }
        }

        private static String readAsciiLine(InputStream in) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
            int prev = -1;
            int cur;
            while ((cur = in.read()) != -1) {
                if (cur == '\n') {
                    byte[] arr = bos.toByteArray();
                    int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                    return new String(arr, 0, len, StandardCharsets.US_ASCII);
                }
                if (bos.size() >= 8192) {
                    throw new IOException("HTTP line exceeds 8KB limit");
                }
                bos.write(cur);
                prev = cur;
            }
            return bos.size() == 0
                    ? null
                    : new String(bos.toByteArray(), StandardCharsets.US_ASCII);
        }

        private static void writeTextResponse(
                OutputStream out, String status, String contentType, String body)
                throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            String hdr =
                    "HTTP/1.1 "
                            + status
                            + "\r\nContent-Type: "
                            + contentType
                            + "\r\nContent-Length: "
                            + bytes.length
                            + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.flush();
        }

        @Override
        public void close() {
            closed = true;
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            pool.shutdownNow();
        }
    }
}
