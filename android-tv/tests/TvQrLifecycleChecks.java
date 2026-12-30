package com.cloud.movie.tv;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.ImageView;
import android.widget.TextView;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only the Android UI, the website and the bridge are fake. Run TvQrLogin itself. */
public final class TvQrLifecycleChecks implements TvQrLogin.Listener {
    static final String A = "https://a.fixture.invalid", B = "https://b.fixture.invalid";
    private static ExecutorService io;
    private static int checks;
    final MainActivity activity = new MainActivity();
    final CloudTvTvStation station = activity.station;
    final ImageView image = new ImageView();
    final TextView status = new TextView();
    final TvQrLogin login = new TvQrLogin(activity, image, status, 240, this);
    String website, account;
    int updates, successes;

    @Override
    public void website(String server) {
        Looper.ui();
        updates++;
        website = server;
    }

    @Override
    public void signedIn(String server, String name) {
        Looper.ui();
        successes++;
        website = server;
        account = name;
    }

    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(4, TimeUnit.SECONDS))
                throw new AssertionError("I/O did not reach checkpoint");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    // Both production worker slots must reach the barrier after all previously submitted tasks.
    private static void drain() {
        for (int turn = 0; turn < 12; turn++) {
            CountDownLatch idle = new CountDownLatch(2);
            Runnable barrier =
                    () -> {
                        idle.countDown();
                        await(idle);
                    };
            io.execute(barrier);
            io.execute(barrier);
            await(idle);
            if (!Handler.dispatch()) return;
        }
        throw new AssertionError("unbounded work at the same clock tick");
    }

    private static void advance(long ms) {
        SystemClock.advance(ms);
        drain();
    }

    private void local() throws Exception {
        login.start("");
        drain();
        TvLoginBridge bridge = TvLoginBridge.last;
        check(
                !login.usesWebsite() && bridge.qr().equals(image.bitmap.content),
                "blank form gets local QR");
        check(
                activity.tvLogin == login && Handler.count() == 1,
                "only local expiration is scheduled");
        advance(178000);
        check(station.starts.isEmpty() && station.exchanges == 0, "no website call before scan");
        String ticket = bridge.scan(A).get(4, TimeUnit.SECONDS);
        drain();
        check(
                station.starts.size() == 1 && station.starts.get(0).qr().equals(ticket),
                "one ticket after scan");
        check(A.equals(website) && updates == 1 && image.bitmap == null, "website filled on UI");
        advance(749);
        check(station.exchanges == 0, "wait for phone approval");
        advance(1);
        check(station.exchanges == 1 && successes == 0, "pending exchange");
        advance(1999);
        check(
                station.exchanges == 1 && Handler.count() == 2,
                "original QR expiry replaced by ticket expiry");
        station.approved = true;
        advance(1);
        check(
                successes == 1 && "vip".equals(account) && A.equals(website),
                "successful account delivery");
        check(
                activity.tvLogin == null && Handler.count() == 0 && bridge.closed,
                "success detached");
        login.resume();
        advance(200000);
        check(successes == 1 && station.exchanges == 2, "no repeated exchange after success");
    }

    private void visibilityAndExpiry() throws Exception {
        activity.foreground = false;
        login.start("");
        drain();
        check(image.bitmap == null && Handler.count() == 0, "do not start in background");
        activity.foreground = true;
        login.resume();
        drain();
        TvLoginBridge first = TvLoginBridge.last;
        login.resume();
        drain();
        check(first == TvLoginBridge.last && Handler.count() == 1, "duplicate resume ignored");
        login.suspend();
        activity.foreground = false;
        check(
                first.closed && image.bitmap == null && Handler.count() == 0,
                "stop clears listener and bitmap");
        activity.foreground = true;
        login.resume();
        drain();
        TvLoginBridge second = TvLoginBridge.last;
        check(
                second != first && image.bitmap.content.equals(second.qr()),
                "foreground creates new local QR");
        first.rejectLate(A);
        drain();
        check(updates == 0 && station.starts.isEmpty(), "previous connection cannot set website");
        advance(179999);
        check(!second.closed && image.bitmap != null, "not expired at 179999 ms");
        advance(1);
        check(
                second.closed && image.bitmap == null && status.text.contains("过期"),
                "expired at 180000 ms");
        second.rejectLate(A);
        login.start("");
        drain();
        check(
                TvLoginBridge.last != second && Handler.count() == 1,
                "manual refresh after expiration");
        login.stop();
        login.resume();
        drain();
        check(activity.tvLogin == null && Handler.count() == 0, "dismissed page stays closed");
    }

    private void differentNetwork() {
        login.start(A);
        drain();
        CloudTvTvStation.LoginCode old = station.starts.get(0);
        check(login.usesWebsite() && old.qr().equals(image.bitmap.content), "website sign-in QR");
        advance(1999);
        check(station.exchanges == 0 && Handler.count() == 2, "website poll delayed");
        login.start(A);
        drain();
        check(
                !old.open.get() && station.starts.size() == 2,
                "refresh cancels previous website ticket");
        advance(1);
        check(station.exchanges == 0, "old poll removed");
        login.stop(); // Form edit invalidates the website code.
        login.resume();
        advance(2500);
        check(
                !station.starts.get(1).open.get() && image.bitmap == null && station.exchanges == 0,
                "edited address cannot revive former website");
        login.start(B);
        drain();
        check(B.equals(station.starts.get(2).server), "new website selected");
        station.approved = true;
        advance(2000);
        check(
                successes == 1 && B.equals(website) && station.exchanges == 1,
                "only new website signs in");
        check(updates == 0 && Handler.count() == 0, "no LAN callback or further polling");
    }

    private void lateScan() throws Exception {
        login.start("");
        drain();
        TvLoginBridge first = TvLoginBridge.last;
        Gate block = station.beforeStart = new Gate();
        FutureTask<String> pending = first.scan(A);
        await(block.entered);
        login.start("");
        block.release.countDown();
        TvLoginBridge.mustReject(pending);
        drain();
        check(first.closed && !station.starts.get(0).open.get(), "late ticket discarded");
        check(
                updates == 0 && image.bitmap.content.equals(TvLoginBridge.last.qr()),
                "no old website or failure overwrites refreshed QR");
        advance(3000);
        check(station.exchanges == 0, "late scan causes no exchange");
        login.stop();
    }

    private void lateExchange() {
        login.start(A);
        drain();
        station.approved = true;
        Gate block = station.beforeCommit = new Gate();
        SystemClock.advance(2000);
        check(Handler.dispatch(), "poll dispatched");
        await(block.entered);
        login.suspend();
        activity.foreground = false;
        check(!station.starts.get(0).open.get(), "cancel while website responding");
        block.release.countDown();
        drain();
        check(
                station.name.isEmpty() && successes == 0 && Handler.count() == 0,
                "cancelled response ignored");
        station.approved = false;
        activity.foreground = true;
        login.resume();
        drain();
        check(station.starts.size() == 2 && image.bitmap != null, "new challenge on return");
        login.stop();
    }

    private void committed(String event) {
        login.start(A);
        drain();
        station.approved = true;
        Gate block = station.afterCommit = new Gate();
        SystemClock.advance(2000);
        check(Handler.dispatch(), "dispatch approval");
        await(block.entered);
        if ("resume".equals(event)) {
            login.suspend();
            activity.foreground = false;
            activity.foreground = true;
            login.resume();
        } else if ("refresh".equals(event)) {
            login.start("");
        } else {
            SystemClock.advance(178000);
            check(
                    Handler.dispatch() && Handler.dispatch(),
                    "expiration posted while login committed");
        }
        block.release.countDown();
        drain();
        check(
                activity.recreates == 1 && successes == 0 && activity.tvLogin == null,
                "recover already committed sign-in on " + event);
        check(
                station.starts.size() == 1 && Handler.count() == 0,
                "no second ticket after " + event);
    }

    private void errors() throws Exception {
        PhoneConfigDialog.offline = true;
        login.start("");
        drain();
        check(status.text.contains("局域网") && image.bitmap == null, "local network unavailable");
        PhoneConfigDialog.offline = false;
        login.start("");
        drain();
        station.unavailable = true;
        TvLoginBridge.last.rejectLate(A);
        drain();
        check(
                status.text.contains("无法连接") && TvLoginBridge.last.closed && Handler.count() == 0,
                "website unavailable after scan");
        station.unavailable = false;
        for (String reason : new String[] {"登录码已失效", CloudTvTvStation.VIP_REQUIRED, "network"}) {
            station.failure = reason;
            login.start(A);
            drain();
            advance(2000);
            check(
                    status.text.contains("network".equals(reason) ? "登录未完成" : reason)
                            && Handler.count() == 0
                            && image.bitmap == null,
                    "exchange failure " + reason);
        }
        login.stop();
    }

    public static void main(String[] args) throws Exception {
        Looper.getMainLooper();
        Field executor = TvQrLogin.class.getDeclaredField("IO");
        executor.setAccessible(true);
        io = (ExecutorService) executor.get(null);
        try {
            new TvQrLifecycleChecks().local();
            new TvQrLifecycleChecks().visibilityAndExpiry();
            new TvQrLifecycleChecks().differentNetwork();
            new TvQrLifecycleChecks().lateScan();
            new TvQrLifecycleChecks().lateExchange();
            for (String event : new String[] {"resume", "refresh", "expire"})
                new TvQrLifecycleChecks().committed(event);
            new TvQrLifecycleChecks().errors();
            System.out.println(
                    "PASS "
                            + checks
                            + " TV QR lifecycle checks (production controller, virtual clock)");
        } finally {
            io.shutdownNow();
        }
    }
}

final class Gate {
    final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);

    void waitHere() {
        entered.countDown();
        TvQrLifecycleChecks.await(release);
    }
}

final class MainActivity {
    final CloudTvTvStation station = new CloudTvTvStation();
    TvQrLogin tvLogin;
    volatile boolean foreground = true, privateMode;
    int recreates;

    boolean isFinishing() {
        return false;
    }

    boolean isDestroyed() {
        return false;
    }

    void recreate() {
        Looper.ui();
        recreates++;
    }
}

final class PhoneConfigDialog {
    static volatile boolean offline;

    static String lanAddress() throws IOException {
        Looper.worker();
        if (offline) throw new IOException();
        return "loopback";
    }
}

final class TvQrInputHelper {
    static Bitmap renderQrBitmap(String content, int side) {
        Looper.worker();
        return new Bitmap(content);
    }
}

final class TvLoginBridge {
    interface Starter {
        String start(String server) throws Exception;
    }

    static volatile TvLoginBridge last;
    final Starter starter;
    volatile boolean closed;

    private TvLoginBridge(Starter starter) {
        this.starter = starter;
    }

    static TvLoginBridge open(String ip, Starter start) {
        Looper.worker();
        return last = new TvLoginBridge(start);
    }

    String qr() {
        return "local-" + System.identityHashCode(this);
    }

    void close() {
        closed = true;
    }

    // Also allow injecting an already in-flight request after close.
    FutureTask<String> scan(String server) {
        FutureTask<String> task = new FutureTask<>(() -> starter.start(server));
        new Thread(task).start();
        return task;
    }

    static void mustReject(FutureTask<String> result) throws Exception {
        try {
            result.get(4, TimeUnit.SECONDS);
            throw new AssertionError("late or failed handshake returned a ticket");
        } catch (java.util.concurrent.ExecutionException expected) {
            if (!(expected.getCause() instanceof IOException)) throw expected;
        }
    }

    void rejectLate(String server) throws Exception {
        mustReject(scan(server));
    }
}

final class CloudTvTvStation {
    static final String VIP_REQUIRED = "请使用大会员账号";
    final List<LoginCode> starts = new ArrayList<>();
    volatile long epoch;
    volatile boolean approved, unavailable;
    volatile String name = "", failure;
    volatile Gate beforeStart, beforeCommit, afterCommit;
    int exchanges;

    static CloudTvTvStation of(MainActivity activity) {
        return activity.station;
    }

    static String checkedOrigin(String server) throws Exception {
        return TvAccountOrigin.parse(server);
    }

    long generation() {
        return epoch;
    }

    String name() {
        return name;
    }

    static final class LoginCode {
        final String server;
        final int index;
        final AtomicBoolean open = new AtomicBoolean(true);

        LoginCode(String server, int index) {
            this.server = server;
            this.index = index;
        }

        void cancel() {
            open.set(false);
        }

        String qr() {
            return server + "#" + index;
        }
    }

    synchronized LoginCode startCode(String server, long generation) throws Exception {
        Looper.worker();
        if (beforeStart != null) beforeStart.waitHere();
        if (generation != epoch || unavailable) throw new IOException();
        LoginCode next = new LoginCode(checkedOrigin(server), starts.size());
        starts.add(next);
        return next;
    }

    synchronized boolean exchangeCode(LoginCode code) throws IOException {
        Looper.worker();
        exchanges++;
        if (failure != null) throw new IOException(failure);
        if (!approved) return false;
        if (beforeCommit != null) beforeCommit.waitHere();
        if (!code.open.compareAndSet(true, false)) throw new IOException("cancelled");
        name = "vip";
        epoch++;
        if (afterCommit != null) afterCommit.waitHere();
        return true;
    }
}
