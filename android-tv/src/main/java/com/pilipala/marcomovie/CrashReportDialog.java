package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * TV & Mobile crash-log review, selective submission, and hybrid GitHub Issue + QR fallback UI.
 *
 * <p>On cold launch (outside Privacy Space), if unsubmitted crash logs exist, shows a concise
 * D-pad friendly review dialog. Submitting attempts automatic HTTPS upload to the GitHub Issue
 * relay first, and seamlessly falls back to a 5-minute LAN QR share page (or direct GitHub Issue
 * QR when offline) on failure.
 */
final class CrashReportDialog {
    private static boolean promptedThisSession;
    private static CrashReportShareServer activeShareServer;
    private static AppDialog activeShareDialog;
    private static final Object PRE_QR_LOCK = new Object();
    private static String preRenderedQrContent;
    private static int preRenderedQrSize;
    private static Bitmap preRenderedQrBitmap;

    private static final class PreparedFallback {
        final String qrTargetUrl;
        final boolean lanMode;
        final CrashReportShareServer server;

        PreparedFallback(String qrTargetUrl, boolean lanMode, CrashReportShareServer server) {
            this.qrTargetUrl = qrTargetUrl;
            this.lanMode = lanMode;
            this.server = server;
        }
    }

    private static void stagePreRenderedQr(String content, int sizePx, Bitmap bmp) {
        synchronized (PRE_QR_LOCK) {
            preRenderedQrContent = content;
            preRenderedQrSize = sizePx;
            preRenderedQrBitmap = bmp;
        }
    }

    private static Bitmap takePreRenderedQr(String content, int sizePx) {
        synchronized (PRE_QR_LOCK) {
            if (preRenderedQrBitmap != null
                    && !preRenderedQrBitmap.isRecycled()
                    && preRenderedQrSize == sizePx
                    && content != null
                    && content.equals(preRenderedQrContent)) {
                Bitmap hit = preRenderedQrBitmap;
                preRenderedQrContent = null;
                preRenderedQrSize = 0;
                preRenderedQrBitmap = null;
                return hit;
            }
            return null;
        }
    }

    private static void clearPreRenderedQr() {
        synchronized (PRE_QR_LOCK) {
            preRenderedQrContent = null;
            preRenderedQrSize = 0;
            preRenderedQrBitmap = null;
        }
    }

    private CrashReportDialog() {}

    static void closeActiveShareSession() {
        CrashReportShareServer srv = activeShareServer;
        activeShareServer = null;
        if (srv != null) {
            try {
                srv.close();
            } catch (Throwable ignored) {
            }
        }
        AppDialog dlg = activeShareDialog;
        activeShareDialog = null;
        if (dlg != null && dlg.isShowing()) {
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Schedules a non-blocking crash-review prompt once per cold launch outside Privacy Space. */
    static void maybePromptOnStartup(final MainActivity a) {
        if (a == null || a.privateMode || promptedThisSession) return;
        a.worker.execute(
                () -> {
                    try {
                        CrashReportStore.collectHistoricalExitReasons(a);
                        final List<CrashReportStore.CrashReport> pending =
                                CrashReportStore.loadUnsubmittedReports(a.getFilesDir());
                        if (pending.isEmpty()) return;
                        a.ui.postDelayed(
                                () -> {
                                    if (a.isFinishing()
                                            || a.isDestroyed()
                                            || a.privateMode
                                            || promptedThisSession) return;
                                    if (a.appDialog != null && a.appDialog.isShowing()) return;
                                    if (a.current != null && a.current.player) return;
                                    promptedThisSession = true;
                                    show(a, false);
                                },
                                1500L);
                    } catch (Throwable ignored) {
                    }
                });
    }

    static void show(final MainActivity a, final boolean manual) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间内不采集也不上报任何崩溃日志");
            return;
        }
        a.worker.execute(
                () -> {
                    try {
                        CrashReportStore.collectHistoricalExitReasons(a);
                        final List<CrashReportStore.CrashReport> reports =
                                CrashReportStore.loadReports(a.getFilesDir());
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed()) return;
                                    try {
                                        renderReviewDialog(a, reports, manual);
                                    } catch (Throwable t) {
                                        AppLog.w("CrashReportDialog", "Failed to show dialog", t);
                                        a.toast("打开崩溃日志窗口失败，请稍后重试");
                                    }
                                });
                    } catch (Throwable t) {
                        AppLog.w("CrashReportDialog", "Failed to load crash reports", t);
                        if (manual) {
                            a.ui.post(
                                    () -> {
                                        if (!a.isFinishing() && !a.isDestroyed()) {
                                            a.toast("读取崩溃日志失败，请稍后重试");
                                        }
                                    });
                        }
                    }
                });
    }

    private static void renderReviewDialog(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> reports,
            final boolean manual) {
        if (reports.isEmpty()) {
            if (!manual) return;
            new AppDialog.Builder(a)
                    .setTitle("崩溃日志与问题反馈")
                    .setMessage(
                            "本机暂未记录到未处理的应用闪退。\n\n如遇到画面异常、播放卡顿或解析问题，可点击下方按钮导出当前脱敏运行日志并自动提交至 GitHub Issue（失败时自动切换手机扫码提交）。")
                    .setPositiveButton(
                            "提交当前运行诊断",
                            (d, w) -> {
                                a.toast("正在采集并提交脱敏运行诊断…");
                                a.worker.execute(
                                        () -> {
                                            try {
                                                List<CrashReportStore.CrashReport> single =
                                                        new ArrayList<>();
                                                single.add(
                                                        CrashReportStore.buildManualDiagnostic(a));
                                                a.ui.post(
                                                        () -> {
                                                            if (!a.isFinishing()
                                                                    && !a.isDestroyed()) {
                                                                startHybridSubmit(a, single, false);
                                                            }
                                                        });
                                            } catch (Throwable t) {
                                                AppLog.w(
                                                        "CrashReportDialog",
                                                        "Manual diagnostic build failed",
                                                        t);
                                                a.ui.post(
                                                        () -> {
                                                            if (!a.isFinishing()
                                                                    && !a.isDestroyed()) {
                                                                a.toast("采集诊断日志失败，请稍后重试");
                                                            }
                                                        });
                                            }
                                        });
                            })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }

        final boolean[] selected = new boolean[reports.size()];
        int defaultSelected = 0;
        for (int i = 0; i < reports.size(); i++) {
            boolean pick = !reports.get(i).submitted || (manual && i == 0);
            selected[i] = pick;
            if (pick) defaultSelected++;
        }
        if (defaultSelected == 0) {
            selected[0] = true;
        }

        LinearLayout panel = a.vertical();
        TextView hint =
                a.text(
                        manual
                                ? "勾选要提交的脱敏日志（已自动隐藏片源地址、网盘凭证与隐私信息）。优先自动创建 GitHub Issue，失败时自动切换手机扫码。"
                                : "检测到上次异常退出，已记录脱敏崩溃日志（不含片源链接与账号信息）。勾选后可一键提交给我们排查，失败时自动切换扫码导出。",
                        12.5f,
                        0xbce2e8f0);
        hint.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout listBox = a.vertical();
        final List<View> rowViews = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            final int idx = i;
            final CrashReportStore.CrashReport r = reports.get(i);
            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));

            final TextView checkView = a.text(selected[idx] ? "☑" : "☐", 16f, 0xff34d399);
            checkView.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(a.dp(26), -2);
            row.addView(checkView, checkLp);

            LinearLayout copy = a.vertical();
            String statusTag =
                    r.submitted
                            ? (r.submittedIssueNumber > 0
                                    ? " [已提交 #" + r.submittedIssueNumber + "]"
                                    : " [已提交]")
                            : "";
            TextView titleTv =
                    a.text(
                            r.displayTime() + " · " + r.summary + statusTag,
                            13f,
                            MainActivity.WHITE);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(titleTv);

            TextView metaTv =
                    a.text(
                            r.kindLabel()
                                    + " · "
                                    + r.deviceModel
                                    + " · Android "
                                    + r.androidRelease
                                    + " (API "
                                    + r.sdkInt
                                    + ")",
                            11.5f,
                            MainActivity.MUTED);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            metaTv.setPadding(0, a.dp(2), 0, 0);
            copy.addView(metaTv);

            LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, -2, 1f);
            copyLp.rightMargin = a.dp(8);
            row.addView(copy, copyLp);

            final LinearLayout toggleBox = a.row();
            toggleBox.setFocusable(true);
            toggleBox.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(toggleBox, false);
            toggleBox.setGravity(Gravity.CENTER_VERTICAL);
            toggleBox.addView(row, new LinearLayout.LayoutParams(-1, -2));

            final Runnable restyleRow =
                    () -> {
                        boolean focused = toggleBox.hasFocus();
                        boolean checked = selected[idx];
                        checkView.setText(checked ? "☑" : "☐");
                        checkView.setTextColor(checked ? 0xff34d399 : 0x88cbd5e1);
                        GradientDrawable bg = a.bg(focused ? 0x3834d399 : 0x1a1e293b, 12);
                        bg.setStroke(
                                Math.max(1, a.dp(focused ? 1.5f : 0.8f)),
                                focused ? 0xff6ee7b7 : (checked ? 0x5534d399 : 0x26ffffff));
                        toggleBox.setBackground(bg);
                    };
            restyleRow.run();
            toggleBox.setOnFocusChangeListener((v, f) -> restyleRow.run());
            toggleBox.setOnClickListener(
                    v -> {
                        selected[idx] = !selected[idx];
                        restyleRow.run();
                    });

            final TextView previewBtn = a.text("预览", 12f, MainActivity.WHITE);
            previewBtn.setFocusable(true);
            previewBtn.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(previewBtn, false);
            previewBtn.setGravity(Gravity.CENTER);
            previewBtn.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
            final Runnable restylePreview =
                    () -> {
                        boolean f = previewBtn.hasFocus();
                        GradientDrawable bg = a.bg(f ? 0xffffffff : 0x24ffffff, 10);
                        bg.setStroke(Math.max(1, a.dp(0.8f)), f ? 0xffffffff : 0x33ffffff);
                        previewBtn.setBackground(bg);
                        previewBtn.setTextColor(f ? 0xff10141c : MainActivity.WHITE);
                    };
            restylePreview.run();
            previewBtn.setOnFocusChangeListener((v, f) -> restylePreview.run());
            previewBtn.setOnClickListener(
                    v ->
                            a.worker.execute(
                                    () -> {
                                        try {
                                            List<CrashReportStore.CrashReport> one =
                                                    new ArrayList<>();
                                            one.add(r);
                                            final String preview =
                                                    CrashReportStore.formatIssueMarkdown(one);
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing() || a.isDestroyed()) {
                                                            return;
                                                        }
                                                        try {
                                                            new AppDialog.Builder(a)
                                                                    .setTitle("脱敏日志预览")
                                                                    .setMessage(preview)
                                                                    .setPositiveButton("返回", null)
                                                                    .show();
                                                        } catch (Throwable ignored) {
                                                        }
                                                    });
                                        } catch (Throwable ignored) {
                                        }
                                    }));

            LinearLayout outerRow = a.row();
            outerRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
            tLp.rightMargin = a.dp(8);
            outerRow.addView(toggleBox, tLp);
            outerRow.addView(previewBtn, new LinearLayout.LayoutParams(-2, -2));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i + 1 < reports.size()) rowLp.bottomMargin = a.dp(8);
            listBox.addView(outerRow, rowLp);
            rowViews.add(toggleBox);
        }
        scroll.addView(listBox, new LinearLayout.LayoutParams(-1, -2));
        int maxListH =
                Math.min(a.dp(230), Math.max(a.dp(130), Math.round(a.windowHeight() * 0.38f)));
        panel.addView(
                scroll,
                new LinearLayout.LayoutParams(-1, Math.min(maxListH, a.dp(reports.size() * 64))));

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle(manual ? "崩溃日志与问题反馈" : "上次异常退出 · 提交崩溃日志")
                        .setView(panel)
                        .setPositiveButton(
                                "提交所选日志",
                                (d, w) -> {
                                    List<CrashReportStore.CrashReport> chosen = new ArrayList<>();
                                    for (int i = 0; i < reports.size(); i++) {
                                        if (selected[i]) chosen.add(reports.get(i));
                                    }
                                    if (chosen.isEmpty()) {
                                        a.toast("请至少勾选一条日志");
                                        return;
                                    }
                                    startHybridSubmit(a, chosen, true);
                                })
                        .setNeutralButton(
                                "清空记录",
                                (d, w) -> {
                                    final java.io.File filesDir = a.getFilesDir();
                                    a.worker.execute(
                                            () -> {
                                                try {
                                                    CrashReportStore.clearAll(filesDir);
                                                } catch (Throwable ignored) {
                                                }
                                                a.ui.post(
                                                        () -> {
                                                            if (!a.isFinishing()
                                                                    && !a.isDestroyed()) {
                                                                a.toast("已清空本地崩溃日志");
                                                            }
                                                        });
                                            });
                                })
                        .setNegativeButton("暂不提交", null)
                        .create();
        dialog.show();
        if (dialog.getButton(-1) != null) {
            dialog.getButton(-1).requestFocus();
        } else if (!rowViews.isEmpty()) {
            rowViews.get(0).requestFocus();
        }
    }

    private static int computeQrSizePx(MainActivity a) {
        return Math.min(a.dp(172), Math.max(a.dp(132), Math.round(a.windowHeight() * 0.28f)));
    }

    private static PreparedFallback prepareQrFallbackOnWorker(
            List<CrashReportStore.CrashReport> chosen, int qrSize) {
        String qrTargetUrl;
        boolean lanMode = false;
        CrashReportShareServer server = null;
        try {
            String ip = PhoneConfigDialog.lanAddress();
            server = new CrashReportShareServer(chosen);
            qrTargetUrl = server.address(ip);
            lanMode = true;
        } catch (Throwable ignored) {
            if (server != null) {
                try {
                    server.close();
                } catch (Throwable closeIgnored) {
                }
                server = null;
            }
            qrTargetUrl = CrashReportStore.buildQrSafeGithubIssueUrl(chosen);
        }
        Bitmap prebuilt = renderQrBitmapDirect(qrTargetUrl, qrSize);
        if (prebuilt == null && !lanMode) {
            qrTargetUrl = CrashReportStore.GITHUB_ISSUES_NEW_URL;
            prebuilt = renderQrBitmapDirect(qrTargetUrl, qrSize);
        }
        stagePreRenderedQr(qrTargetUrl, qrSize, prebuilt);
        return new PreparedFallback(qrTargetUrl, lanMode, server);
    }

    private static void startHybridSubmit(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> chosen,
            final boolean persistSubmittedFlag) {
        a.toast("正在自动提交崩溃日志至 GitHub Issue…");
        final int qrSize = computeQrSizePx(a);
        final java.io.File filesDir = a.getFilesDir();
        a.worker.execute(
                () -> {
                    CrashReportUploader.UploadResult result;
                    try {
                        result = CrashReportUploader.submit(chosen);
                    } catch (Throwable t) {
                        result =
                                CrashReportUploader.UploadResult.failure(
                                        "上报异常：" + t.getClass().getSimpleName());
                    }
                    final CrashReportUploader.UploadResult res = result;
                    if (res.ok && persistSubmittedFlag) {
                        try {
                            CrashReportStore.markSubmitted(
                                    filesDir, chosen, res.issueNumber, res.issueUrl);
                        } catch (Throwable ignored) {
                        }
                    }
                    final PreparedFallback preparedFallback =
                            res.ok ? null : prepareQrFallbackOnWorker(chosen, qrSize);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) {
                                    if (preparedFallback != null
                                            && preparedFallback.server != null) {
                                        try {
                                            preparedFallback.server.close();
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    clearPreRenderedQr();
                                    return;
                                }
                                try {
                                    if (res.ok) {
                                        String tag =
                                                res.issueNumber > 0
                                                        ? ("#" + res.issueNumber)
                                                        : "成功";
                                        new AppDialog.Builder(a)
                                                .setTitle("崩溃日志提交成功")
                                                .setMessage(
                                                        "已自动提交脱敏日志至 GitHub Issue "
                                                                + tag
                                                                + "。\n\n感谢你的反馈，我们会尽快跟进修复。"
                                                                + (res.issueUrl.isEmpty()
                                                                        ? ""
                                                                        : ("\n\n地址："
                                                                                + res.issueUrl)))
                                                .setPositiveButton("知道了", null)
                                                .show();
                                    } else {
                                        showQrFallbackDialog(
                                                a, chosen, res.errorMessage, preparedFallback);
                                    }
                                } catch (Throwable t) {
                                    AppLog.w(
                                            "CrashReportDialog", "Failed to show submit result", t);
                                    if (preparedFallback != null
                                            && preparedFallback.server != null
                                            && activeShareServer != preparedFallback.server) {
                                        try {
                                            preparedFallback.server.close();
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    clearPreRenderedQr();
                                    a.toast("展示提交结果失败，请稍后重试");
                                }
                            });
                });
    }

    private static void showQrFallbackDialog(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> chosen,
            final String failureReason,
            final PreparedFallback prepared) {
        closeActiveShareSession();
        String qrTargetUrl;
        boolean lanMode = false;
        if (prepared != null) {
            qrTargetUrl = prepared.qrTargetUrl;
            lanMode = prepared.lanMode;
            if (prepared.server != null) {
                activeShareServer = prepared.server;
            }
        } else {
            qrTargetUrl = CrashReportStore.buildQrSafeGithubIssueUrl(chosen);
        }

        LinearLayout panel = a.vertical();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        String reason =
                failureReason == null || failureReason.isEmpty() ? "网络或服务不可达" : failureReason;
        TextView note =
                a.text(
                        lanMode
                                ? "自动提交 GitHub 失败。请用手机连接同一局域网并扫码提交，或下载脱敏日志。"
                                : "自动提交 GitHub 失败。未检测到局域网地址，请用手机扫码打开预填的提交页。",
                        13f,
                        0xbce2e8f0);
        note.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(note, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        int qrSize = computeQrSizePx(a);
        Bitmap qrBmp = renderQrBitmap(qrTargetUrl, qrSize);
        if (qrBmp != null) {
            ImageView qr = new ImageView(a);
            qr.setTag("crash-fallback-qr");
            qr.setContentDescription("崩溃日志扫码反馈二维码");
            qr.setFocusable(a.isTvDevice());
            qr.setImageBitmap(qrBmp);
            panel.addView(qr, new LinearLayout.LayoutParams(qrSize, qrSize));
        }

        TextView urlTv =
                a.text(
                        lanMode
                                ? qrTargetUrl
                                : "https://github.com/Pilipala9919/MarcoMovie/issues/new",
                        11.5f,
                        MainActivity.WHITE);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        urlTv.setPadding(0, a.dp(8), 0, 0);
        panel.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));

        TextView expireTv =
                a.text(
                        lanMode ? "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务" : "扫码将携带脱敏摘要直达 GitHub Issue",
                        11.5f,
                        MainActivity.MUTED);
        expireTv.setGravity(Gravity.CENTER);
        expireTv.setPadding(0, a.dp(4), 0, 0);
        panel.addView(expireTv, new LinearLayout.LayoutParams(-1, -2));

        TextView details = a.text("失败原因：" + reason, 12f, MainActivity.MUTED);
        details.setPadding(0, a.dp(10), 0, 0);
        details.setFocusable(a.isTvDevice());
        panel.addView(details, new LinearLayout.LayoutParams(-1, -2));

        final Runnable expiry = CrashReportDialog::closeActiveShareSession;
        final AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("扫码提交崩溃日志")
                        .setView(panel)
                        .setNeutralButton(
                                "重试自动提交",
                                (d, w) -> {
                                    closeActiveShareSession();
                                    startHybridSubmit(a, chosen, true);
                                })
                        .setPositiveButton("完成", null)
                        .create();
        activeShareDialog = dlg;
        dlg.setOnDismissListener(
                d -> {
                    a.ui.removeCallbacks(expiry);
                    if (activeShareDialog == dlg) activeShareDialog = null;
                    CrashReportShareServer s = activeShareServer;
                    activeShareServer = null;
                    if (s != null) {
                        try {
                            s.close();
                        } catch (Throwable ignored) {
                        }
                    }
                });
        dlg.show();
        if (dlg.getButton(-1) != null) dlg.getButton(-1).requestFocus();
        if (lanMode) {
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5));
        }
    }

    static Bitmap renderQrBitmap(String content, int sizePx) {
        Bitmap prebuilt = takePreRenderedQr(content, sizePx);
        if (prebuilt != null) return prebuilt;
        return renderQrBitmapDirect(content, sizePx);
    }

    private static Bitmap renderQrBitmapDirect(String content, int sizePx) {
        if (content == null || content.isEmpty() || sizePx <= 0) return null;
        try {
            BitMatrix matrix =
                    new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx);
            int[] pixels = new int[sizePx * sizePx];
            for (int y = 0; y < sizePx; y++) {
                for (int x = 0; x < sizePx; x++) {
                    pixels[y * sizePx + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888);
        } catch (Throwable e) {
            return null;
        }
    }
}
