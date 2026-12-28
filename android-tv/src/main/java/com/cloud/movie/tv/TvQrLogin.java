package com.cloud.movie.tv;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.ImageView;
import android.widget.TextView;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One visible sign-in page owns the challenge, network listener and website exchange. */
final class TvQrLogin {
    interface Listener {
        void website(String server);

        void signedIn(String server, String name);
    }

    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private final MainActivity a;
    private final CloudTvTvStation station;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final long generation;
    private final ImageView image;
    private final int side;
    private final TextView status;
    private final Listener listener;
    private volatile Attempt current;
    private String origin = "";
    private boolean enabled;

    TvQrLogin(MainActivity host, ImageView image, TextView status, int side, Listener listener) {
        a = host;
        station = CloudTvTvStation.of(a);
        generation = station.generation();
        this.image = image;
        this.status = status;
        this.side = side;
        this.listener = listener;
    }

    void start(String server) {
        if (a.tvLogin != null && a.tvLogin != this) a.tvLogin.stop();
        a.tvLogin = this;
        enabled = true;
        origin = server;
        refresh();
    }

    boolean usesWebsite() {
        return !origin.isEmpty();
    }

    private void refresh() {
        suspend();
        if (!enabled || !a.foreground || a.privateMode || a.isFinishing() || a.isDestroyed())
            return;
        if (sessionChanged()) return;
        Attempt next = new Attempt(origin);
        current = next;
        status.setText("正在生成二维码…");
        IO.execute(next::begin);
    }

    void suspend() {
        Attempt old = current;
        current = null;
        if (old != null) old.cancel();
        ui.removeCallbacksAndMessages(null);
        image.setImageDrawable(null);
    }

    void resume() {
        if (enabled && current == null) refresh();
    }

    // A successful exchange can be committed just before a refresh, timeout or backgrounding.
    private boolean sessionChanged() {
        if (station.generation() == generation) return false;
        stop();
        if (!station.name().isEmpty() && !a.isFinishing() && !a.isDestroyed()) a.recreate();
        return true;
    }

    void stop() {
        enabled = false;
        if (a.tvLogin == this) a.tvLogin = null;
        suspend();
    }

    private final class Attempt {
        final String server;
        volatile TvLoginBridge bridge;
        volatile CloudTvTvStation.LoginCode code;
        volatile long deadline;
        final Runnable expire = () -> fail("二维码已过期，请按确定键刷新");

        Attempt(String server) {
            this.server = server;
        }

        boolean active() {
            return current == this
                    && a.foreground
                    && !a.privateMode
                    && !a.isDestroyed()
                    && !a.isFinishing();
        }

        void cancel() {
            CloudTvTvStation.LoginCode old = code;
            if (old != null) old.cancel();
            TvLoginBridge server = bridge;
            if (server != null) server.close();
        }

        void begin() {
            try {
                if (!active() || station.generation() != generation) return;
                String content;
                if (server.isEmpty()) {
                    bridge =
                            TvLoginBridge.open(
                                    PhoneConfigDialog.lanAddress(), this::receiveWebsite);
                    if (!active()) {
                        cancel();
                        return;
                    }
                    content = bridge.qr();
                } else {
                    code = station.startCode(server, generation);
                    if (!active()) {
                        cancel();
                        return;
                    }
                    content = code.qr();
                }
                deadline = SystemClock.elapsedRealtime() + 180000;
                Bitmap qr = TvQrInputHelper.renderQrBitmap(content, side);
                ui.post(
                        () -> {
                            if (!active()) return;
                            image.setImageBitmap(qr);
                            status.setText(server.isEmpty() ? "手机和电视需在同一局域网" : "请用已登录该网站的手机扫码");
                            ui.postDelayed(
                                    expire, Math.max(0L, deadline - SystemClock.elapsedRealtime()));
                            // No polling before the local QR has been scanned.
                            if (!server.isEmpty()) ui.postDelayed(this::exchange, 2000);
                        });
            } catch (Exception unavailable) {
                fail(server.isEmpty() ? "请连接局域网后刷新，或使用异网扫码" : "无法获取登录码，请检查网站和网络");
            }
        }

        // Runs on the temporary pinned TLS connection, independent of remote-control pairing.
        String receiveWebsite(String value) throws Exception {
            if (!active() || station.generation() != generation) throw new IOException();
            try {
                String base = CloudTvTvStation.checkedOrigin(value);
                ui.post(
                        () -> {
                            if (!active()) return;
                            image.setImageDrawable(null);
                            status.setText("已扫码，正在连接网站…");
                            listener.website(base);
                        });
                code = station.startCode(base, generation);
                if (!active()) {
                    cancel();
                    throw new IOException();
                }
                String result = code.qr();
                ui.post(
                        () -> {
                            if (!active()) return;
                            ui.removeCallbacks(expire);
                            deadline = SystemClock.elapsedRealtime() + 180000;
                            status.setText("已扫码，正在等待网站授权…");
                            ui.postDelayed(expire, 180000);
                            ui.postDelayed(this::exchange, 750);
                        });
                return result;
            } catch (Exception failed) {
                fail("电视无法连接手机的网站，请检查网络后刷新");
                throw failed;
            }
        }

        void exchange() {
            if (!active() || code == null) return;
            if (SystemClock.elapsedRealtime() >= deadline) {
                expire.run();
                return;
            }
            IO.execute(
                    () -> {
                        if (!active()) return;
                        try {
                            boolean done = station.exchangeCode(code);
                            ui.post(
                                    () -> {
                                        if (!active()) return;
                                        if (!done) {
                                            ui.postDelayed(this::exchange, 2000);
                                            return;
                                        }
                                        String base = code.server;
                                        stop();
                                        listener.signedIn(base, station.name());
                                    });
                        } catch (Exception e) {
                            fail(
                                    CloudTvTvStation.VIP_REQUIRED.equals(e.getMessage())
                                            ? CloudTvTvStation.VIP_REQUIRED
                                            : "登录码已失效".equals(e.getMessage())
                                                    ? "登录码已失效，请刷新"
                                                    : "登录未完成，请检查网络并刷新");
                        }
                    });
        }

        void fail(String text) {
            ui.post(
                    () -> {
                        if (!active() || sessionChanged()) return;
                        suspend();
                        status.setText(text);
                    });
        }
    }
}
