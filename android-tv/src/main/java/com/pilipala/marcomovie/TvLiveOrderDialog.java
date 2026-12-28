// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

final class TvLiveOrderDialog {
    private TvLiveOrderDialog() {}

    static void show(
            final MainActivity a,
            final String groupName,
            final List<LiveCatalog.Channel> channels,
            final List<LiveCatalog.Channel> defaultChannels,
            final Runnable onChanged) {
        boolean mergedMode =
                a != null
                        && a.liveSession != null
                        && a.liveSession.catalog != null
                        && a.liveSession.catalog.mergedSingleSource;
        show(a, groupName, channels, defaultChannels, mergedMode, onChanged);
    }

    static void show(
            final MainActivity a,
            final String groupName,
            final List<LiveCatalog.Channel> channels,
            final List<LiveCatalog.Channel> defaultChannels,
            final boolean mergedMode,
            final Runnable onChanged) {
        if (a == null || a.isFinishing() || channels == null || channels.isEmpty()) return;
        LinearLayout root = a.vertical();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6));

        TextView sub =
                a.text(
                        "手机与电视连接同一 Wi-Fi 后微信扫码，即可在「直播管理」分组排台；关闭此弹窗后手机仍保持在线。",
                        12.5f,
                        TvLiveStyle.MUTED);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, new LinearLayout.LayoutParams(-1, -2));
        a.gap(root, 12);

        ImageView qrImg = new ImageView(a);
        int qrPx = a.dp(172);
        GradientDrawable qrFrame =
                TvLiveStyle.rounded(a, TvLiveStyle.FOCUS, TvLiveStyle.ROW_RADIUS);
        qrImg.setBackground(qrFrame);
        qrImg.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
        root.addView(qrImg, new LinearLayout.LayoutParams(qrPx, qrPx));

        TextView urlTv = a.text("", 11f, TvLiveStyle.MUTED);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setPadding(0, a.dp(8), 0, a.dp(4));
        root.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));

        final TextView statusTv = a.text("● 持久在线 · 关码不断联", 12f, 0xff6ee7b7);
        statusTv.setGravity(Gravity.CENTER);
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        try {
            String url = TvRemoteConfigDialog.ensurePersistentUrl(a, "live");
            if (url != null && !url.isEmpty()) {
                Bitmap qr = TvQrInputHelper.renderQrBitmap(url, qrPx);
                if (qr != null) qrImg.setImageBitmap(qr);
                urlTv.setText(url);
            } else {
                qrImg.setVisibility(View.GONE);
                urlTv.setText("未检测到局域网连接");
                statusTv.setText("请先连接 Wi-Fi 或网线");
                statusTv.setTextColor(TvLiveStyle.MUTED);
            }
        } catch (Exception err) {
            qrImg.setVisibility(View.GONE);
            urlTv.setText("扫码服务启动失败");
            statusTv.setText("请使用遥控器上下键排台");
            statusTv.setTextColor(TvLiveStyle.MUTED);
        }

        final java.io.Closeable remoteReg =
                TvRemoteConfigDialog.registerRemoteChangeListener(
                        "live",
                        () -> {
                            if (a.isFinishing()) return;
                            statusTv.setText("已同步微信排台 ✓");
                            if (onChanged != null) onChanged.run();
                        });

        Dialog qrDlg =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("微信扫码排台 · " + groupName)
                        .setView(root)
                        .setPositiveButton("完成（保持在线）", null)
                        .create();
        qrDlg.setOnDismissListener(
                d -> {
                    try {
                        remoteReg.close();
                    } catch (Exception ignored) {
                    }
                    if (onChanged != null) onChanged.run();
                });
        qrDlg.show();
    }
}
