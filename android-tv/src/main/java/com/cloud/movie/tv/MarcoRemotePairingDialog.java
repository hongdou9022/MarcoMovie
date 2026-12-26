package com.cloud.movie.tv;

import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TV foreground UI dialogs for MarcoRemote Protocol v1.0:
 * <ul>
 *   <li>Settings dashboard (enable/disable, server status, pairing entry, paired devices).
 *   <li>120-second live-countdown QR pairing dialog with manual URI fallback.
 *   <li>Paired device management dialog (up to 8 phones, individual revoke & clear all).
 *   <li>Foreground Allow/Deny approval dialog when a new phone scans the QR code.
 * </ul>
 */
final class MarcoRemotePairingDialog {
    private final MainActivity a;
    private final MarcoRemoteManager manager;

    private AppDialog dashboardDialog;
    private AppDialog qrDialog;
    private AppDialog devicesDialog;
    private AppDialog approvalDialog;
    private Runnable countdownTicker;

    MarcoRemotePairingDialog(MainActivity activity, MarcoRemoteManager manager) {
        this.a = activity;
        this.manager = manager;
    }

    boolean isAnyDialogShowing() {
        return isShowing(dashboardDialog)
                || isShowing(qrDialog)
                || isShowing(devicesDialog)
                || isShowing(approvalDialog);
    }

    void dismissAll() {
        stopCountdown();
        dismissQuietly(approvalDialog);
        approvalDialog = null;
        dismissQuietly(qrDialog);
        qrDialog = null;
        dismissQuietly(devicesDialog);
        devicesDialog = null;
        dismissQuietly(dashboardDialog);
        dashboardDialog = null;
    }

    void showDashboard() {
        if (a.isFinishing()) return;
        dismissQuietly(dashboardDialog);

        boolean enabled = manager.isEnabled();
        if (enabled && !manager.isServerRunning()) {
            manager.startIfEnabled();
        }
        boolean running = manager.isServerRunning();
        List<MarcoRemoteServer.PairedClient> clients = manager.listPairedClients();
        String activeName = manager.getActiveClientName();
        String fp = manager.getFingerprintSha256();
        String fpShort = fp != null && fp.length() >= 12 ? fp.substring(0, 12) + "…" : "未初始化";

        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        StringBuilder summary = new StringBuilder();
        summary.append("状态：")
                .append(enabled ? (running ? "已启用（TLS 加密监听中）" : "已启用（等待局域网）") : "已停用")
                .append('\n');
        if (running) {
            summary.append("端口：")
                    .append(manager.getPort())
                    .append(" · 安全指纹：")
                    .append(fpShort)
                    .append('\n');
        }
        summary.append("已配对手机：")
                .append(clients.size())
                .append(" / ")
                .append(MarcoRemoteCodec.MAX_PAIRED_CLIENTS);
        if (activeName != null && !activeName.isEmpty()) {
            summary.append(" · 当前已连接：").append(activeName);
        }
        TextView info = a.text(summary.toString(), 14f, 0xffd0d6e2);
        info.setLineSpacing(a.dp(3), 1f);
        info.setPadding(0, 0, 0, a.dp(12));
        panel.addView(info);

        Button pairBtn =
                a.navButton(
                        "扫码配对新手机（MarcoRemote）",
                        "marco-remote-pair-btn",
                        new Runnable() {
                            @Override
                            public void run() {
                                if (!manager.isEnabled()) {
                                    manager.setEnabled(true);
                                }
                                showPairQrDialog();
                            }
                        });
        addActionRow(panel, pairBtn);

        Button listBtn =
                a.navButton(
                        "管理已配对手机（" + clients.size() + "）",
                        "marco-remote-devices-btn",
                        new Runnable() {
                            @Override
                            public void run() {
                                showPairedDevicesDialog();
                            }
                        });
        addActionRow(panel, listBtn);

        Button toggleBtn =
                a.navButton(
                        enabled ? "停用手机遥控服务" : "启用手机遥控服务",
                        "marco-remote-toggle-btn",
                        new Runnable() {
                            @Override
                            public void run() {
                                manager.setEnabled(!manager.isEnabled());
                                a.toast(manager.isEnabled() ? "已启用手机遥控服务" : "已停用手机遥控服务");
                                showDashboard();
                            }
                        });
        addActionRow(panel, toggleBtn);

        TextView note = a.text("使用独立的 TLS 证书指纹固定通道；原有网页扫码输入保留为备用通道，互不干扰。", 12f, MainActivity.MUTED);
        note.setPadding(0, a.dp(8), 0, 0);
        panel.addView(note);

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("手机遥控（MarcoRemote）")
                        .setView(panel)
                        .setNegativeButton("关闭", null)
                        .create();
        dialog.setOnDismissListener(
                new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface d) {
                        if (dashboardDialog == dialog) dashboardDialog = null;
                        manager.notifyStateChanged();
                    }
                });
        dashboardDialog = dialog;
        dialog.show();
        manager.notifyStateChanged();
    }

    void showPairQrDialog() {
        if (a.isFinishing()) return;
        stopCountdown();
        dismissQuietly(qrDialog);

        if (!manager.isServerRunning()) {
            manager.startIfEnabled();
        }
        if (!manager.isServerRunning()) {
            a.toast("遥控服务未启动，请检查网络后重试");
            return;
        }
        String lanIp;
        try {
            lanIp = PhoneConfigDialog.lanAddress();
        } catch (Exception e) {
            a.toast("未检测到局域网 Wi-Fi/有线 IP，请先连接同一局域网");
            return;
        }
        final MarcoRemoteServer.PairWindowInfo window;
        try {
            window = manager.openPairWindow(lanIp);
        } catch (Exception e) {
            a.toast("无法生成配对二维码：" + e.getMessage());
            return;
        }

        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView tip = a.text("打开手机「电视遥控器与推送」中的「扫码配对电视」，扫码后在电视上选择「允许」。", 13.5f, 0xffd0d6e2);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, 0, 0, a.dp(10));
        box.addView(tip);

        int sz = a.dp(188);
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.WHITE);
        frame.setCornerRadius(a.dp(14));
        iv.setBackground(frame);
        iv.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
        try {
            Bitmap bmp = TvQrInputHelper.renderQrBitmap(window.pairUri, sz);
            if (bmp != null) iv.setImageBitmap(bmp);
        } catch (Exception ignored) {
        }
        LinearLayout.LayoutParams qrLp =
                new LinearLayout.LayoutParams(sz + a.dp(20), sz + a.dp(20));
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(iv, qrLp);

        final TextView countdownView = a.text("配对码有效期剩余 120 秒", 14f, 0xff93c5fd);
        countdownView.setGravity(Gravity.CENTER);
        countdownView.setPadding(0, a.dp(10), 0, a.dp(4));
        box.addView(countdownView);

        String fp = manager.getFingerprintSha256();
        String fpShort = fp != null && fp.length() >= 16 ? fp.substring(0, 16) + "…" : "";
        TextView meta =
                a.text(
                        "地址：" + lanIp + ":" + manager.getPort() + " · 指纹：" + fpShort,
                        12f,
                        MainActivity.MUTED);
        meta.setGravity(Gravity.CENTER);
        box.addView(meta);

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("扫码配对 MarcoRemote")
                        .setView(box)
                        .setPositiveButton(
                                "刷新配对码",
                                new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        showPairQrDialog();
                                    }
                                })
                        .setNeutralButton(
                                "查看文本配对码",
                                new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        showManualUriDialog(window.pairUri);
                                    }
                                })
                        .setNegativeButton("关闭", null)
                        .create();

        dialog.setOnDismissListener(
                new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface d) {
                        stopCountdown();
                        if (qrDialog == dialog) {
                            qrDialog = null;
                            manager.closePairWindow("dialog_closed");
                        }
                        manager.notifyStateChanged();
                    }
                });
        qrDialog = dialog;
        dialog.show();
        manager.notifyStateChanged();

        countdownTicker =
                new Runnable() {
                    @Override
                    public void run() {
                        if (!isShowing(dialog) || qrDialog != dialog) return;
                        long remMs = manager.getPairWindowRemainingMs();
                        if (remMs <= 0L) {
                            countdownView.setText("配对码已过期，请点击「刷新配对码」");
                            countdownView.setTextColor(0xfffca5a5);
                            return;
                        }
                        long secs = (remMs + 999L) / 1000L;
                        countdownView.setText("配对码有效期剩余 " + secs + " 秒");
                        a.ui.postDelayed(this, 1000L);
                    }
                };
        a.ui.post(countdownTicker);
    }

    private void showManualUriDialog(String pairUri) {
        if (a.isFinishing()) return;
        TextView tv = a.text(pairUri, 12.5f, 0xffe2e8f0);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(a.dp(3), 1f);
        new AppDialog.Builder(a)
                .setTitle("手动配对码（120 秒内有效）")
                .setReadingView(tv)
                .setPositiveButton("返回", null)
                .show();
    }

    void showPairedDevicesDialog() {
        if (a.isFinishing()) return;
        dismissQuietly(devicesDialog);

        List<MarcoRemoteServer.PairedClient> clients = manager.listPairedClients();
        String activeId = manager.getActiveClientId();

        LinearLayout panel = a.vertical();
        if (clients.isEmpty()) {
            TextView empty = a.text("尚未配对任何手机。请点击「扫码配对新手机」添加。", 14f, MainActivity.MUTED);
            empty.setPadding(0, a.dp(8), 0, a.dp(8));
            panel.addView(empty);
        } else {
            for (final MarcoRemoteServer.PairedClient c : clients) {
                boolean isOnline = c.clientId.equals(activeId);
                String label = c.clientName + (isOnline ? "（当前已连接）" : "") + "  ·  点击撤销授权";
                Button rowBtn =
                        a.navButton(
                                label,
                                "marco-remote-revoke-" + c.clientId,
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        confirmRevokeSingle(c);
                                    }
                                });
                addActionRow(panel, rowBtn);
            }
        }

        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle(
                                "已配对手机（"
                                        + clients.size()
                                        + "/"
                                        + MarcoRemoteCodec.MAX_PAIRED_CLIENTS
                                        + "）")
                        .setView(panel)
                        .setNegativeButton("返回", null);
        if (!clients.isEmpty()) {
            b.setNeutralButton(
                    "清空全部",
                    new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            confirmRevokeAll();
                        }
                    });
        }
        AppDialog dialog = b.create();
        dialog.setOnDismissListener(
                new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface d) {
                        if (devicesDialog == dialog) devicesDialog = null;
                        manager.notifyStateChanged();
                    }
                });
        devicesDialog = dialog;
        dialog.show();
    }

    private void confirmRevokeSingle(final MarcoRemoteServer.PairedClient client) {
        new AppDialog.Builder(a)
                .setTitle("撤销手机授权")
                .setMessage("确定撤销「" + client.clientName + "」的遥控权限吗？撤销后该手机将立即断开，需重新扫码配对。")
                .setPositiveButton(
                        "确认撤销",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                manager.revokeClient(client.clientId);
                                a.toast("已撤销「" + client.clientName + "」的授权");
                                showPairedDevicesDialog();
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmRevokeAll() {
        new AppDialog.Builder(a)
                .setTitle("清空全部已配对手机")
                .setMessage("确定清空全部已配对手机吗？所有手机将立即失去连接权限，需重新扫码。")
                .setPositiveButton(
                        "全部清空",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                manager.revokeAllClients();
                                a.toast("已清空全部已配对手机");
                                showPairedDevicesDialog();
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * Blocks the calling background connection thread while showing a foreground TV Allow/Deny
     * dialog. Returns {@code true} only when the user explicitly clicks Allow within timeout.
     */
    boolean requestApprovalBlocking(final String clientName, int timeoutMs) {
        final AtomicBoolean approved = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);
        final int effectiveTimeout = Math.max(5000, Math.min(28000, timeoutMs));

        a.ui.post(
                new Runnable() {
                    @Override
                    public void run() {
                        if (a.isFinishing() || !a.foreground) {
                            latch.countDown();
                            return;
                        }
                        dismissQuietly(approvalDialog);
                        final AtomicBoolean decided = new AtomicBoolean(false);
                        final AppDialog dialog =
                                new AppDialog.Builder(a)
                                        .setTitle("新手机请求配对")
                                        .setMessage(
                                                "手机「"
                                                        + clientName
                                                        + "」请求通过加密通道控制 Marco Movie（浏览、搜索、输入与播控），并可申请云端远程推送配对。\n\n确认是您本人的手机后请点击「允许」。")
                                        .setPositiveButton(
                                                "允许",
                                                new DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(DialogInterface d, int w) {
                                                        if (decided.compareAndSet(false, true)) {
                                                            approved.set(true);
                                                            latch.countDown();
                                                            // Close QR & dashboard dialogs so the
                                                            // user lands straight on an active
                                                            // browse surface after pairing.
                                                            stopCountdown();
                                                            AppDialog approvedQr = qrDialog;
                                                            qrDialog = null;
                                                            dismissQuietly(approvedQr);
                                                            dismissQuietly(dashboardDialog);
                                                            dashboardDialog = null;
                                                            a.toast("已允许「" + clientName + "」遥控连接");
                                                        }
                                                    }
                                                })
                                        .setNegativeButton(
                                                "拒绝",
                                                new DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(DialogInterface d, int w) {
                                                        if (decided.compareAndSet(false, true)) {
                                                            approved.set(false);
                                                            latch.countDown();
                                                            a.toast("已拒绝「" + clientName + "」配对请求");
                                                        }
                                                    }
                                                })
                                        .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                                        .create();
                        dialog.setOnDismissListener(
                                new DialogInterface.OnDismissListener() {
                                    @Override
                                    public void onDismiss(DialogInterface d) {
                                        if (approvalDialog == dialog) approvalDialog = null;
                                        if (decided.compareAndSet(false, true)) {
                                            approved.set(false);
                                            latch.countDown();
                                        }
                                        manager.notifyStateChanged();
                                    }
                                });
                        approvalDialog = dialog;
                        dialog.show();
                        manager.notifyStateChanged();

                        a.ui.postDelayed(
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        if (decided.compareAndSet(false, true)) {
                                            approved.set(false);
                                            dismissQuietly(dialog);
                                            latch.countDown();
                                        }
                                    }
                                },
                                effectiveTimeout);
                    }
                });

        try {
            latch.await(effectiveTimeout + 1000L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return approved.get();
    }

    private void addActionRow(LinearLayout parent, View button) {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = a.dp(8);
        parent.addView(button, lp);
    }

    private void stopCountdown() {
        if (countdownTicker != null) {
            a.ui.removeCallbacks(countdownTicker);
            countdownTicker = null;
        }
    }

    private static boolean isShowing(AppDialog d) {
        return d != null && d.isShowing();
    }

    private static void dismissQuietly(AppDialog d) {
        if (d != null && d.isShowing()) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }
}
