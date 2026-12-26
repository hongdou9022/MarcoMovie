package com.cloud.movie.tv;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** An exchange runs only while this explicit TV sign-in dialog is visible. */
final class TvQrLogin {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final MainActivity a;
    private final CloudTvTvStation station;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final String server;
    private final long generation;
    private final ImageView image;
    private final int side;
    private final TextView status;
    private final AppDialog dialog;
    private CloudTvTvStation.LoginCode code;
    private long deadline;

    static void show(MainActivity a, String server) {
        if (a.privateMode || a.isDestroyed() || a.isFinishing()) return;
        try { new TvQrLogin(a, CloudTvTvStation.checkedOrigin(server)).begin(); }
        catch (Exception invalid) { a.toast("请先填写有效的 HTTPS 网站地址"); }
    }

    private TvQrLogin(MainActivity host, String origin) {
        a = host;
        server = origin;
        station = CloudTvTvStation.of(a);
        generation = station.generation();
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        image = new ImageView(a);
        side = Math.min(a.dp(255), a.getResources().getDisplayMetrics().heightPixels * 42 / 100);
        box.addView(image, new LinearLayout.LayoutParams(side, side));
        status = a.text("正在获取登录码…", 15f, 0xffc6ddff);
        status.setGravity(Gravity.CENTER);
        status.setPadding(a.dp(12), a.dp(8), a.dp(12), 0);
        box.addView(status);
        dialog = new AppDialog.Builder(a).setTitle("扫码登录电视").setView(box)
                .setPositiveButton("刷新登录码", (d, i) -> show(a, server))
                .setNegativeButton("取消", null).create();
        dialog.setOnDismissListener(d -> {
            ui.removeCallbacksAndMessages(null);
            if (code != null) code.cancel();
        });
    }

    private boolean visible() {
        return dialog.isShowing() && !a.isDestroyed() && !a.isFinishing() && !a.privateMode;
    }

    private void begin() {
        dialog.show();
        deadline = SystemClock.elapsedRealtime() + 180000;
        IO.execute(() -> {
            try {
                CloudTvTvStation.LoginCode next = station.startCode(server, generation);
                Bitmap qr = TvQrInputHelper.renderQrBitmap(next.qr(), side);
                ui.post(() -> {
                    if (!visible()) return;
                    code = next;
                    image.setImageBitmap(qr);
                    status.setText("用已登录此网站的手机或平板打开「扫码登录电视」\n" + server + "  ·  3 分钟内有效");
                    ui.postDelayed(this::exchange, 2000);
                });
            } catch (Exception e) { error("无法获取登录码，请检查网站地址、网络和网站版本"); }
        });
    }

    private void exchange() {
        if (!visible() || code == null) return;
        if (SystemClock.elapsedRealtime() >= deadline) { error("登录码已过期，请刷新"); return; }
        IO.execute(() -> {
            try {
                boolean done = station.exchangeCode(code);
                ui.post(() -> {
                    if (!visible()) return;
                    if (!done) { ui.postDelayed(this::exchange, 2000); return; }
                    dialog.dismiss();
                    a.recreate();
                });
            } catch (Exception e) {
                error("登录码已失效".equals(e.getMessage()) ? "登录码已失效，请刷新" : "登录未完成，请检查网络并刷新登录码");
            }
        });
    }

    private void error(String text) {
        ui.post(() -> {
            if (!visible()) return;
            image.setImageDrawable(null);
            status.setText(text);
        });
    }
}
