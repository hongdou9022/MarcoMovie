"""Run scanner result dispatch with delayed camera/gallery, permission and window callbacks."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie/MobileQrScannerDialog.java"
source = SRC.read_text(encoding="utf-8")
JDK = Path(os.environ.get("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"


def section(start, end):
    left = source.index(start)
    return source[left:source.index(end, left)]


# Keep the production permission callback, account gate, delivery, dismissal and
# both UI posts. Substitute only the Android window, camera and bitmap decoder.
body = section("    interface ScanCallback", "    private Camera camera;")
body += section("    private MobileQrScannerDialog(", "    static void show(")
body += section("    static void showTv(", "    private boolean hasCameraPermission()")
body += section("    private void open()", "        final MobileTheme.Palette")
body += """
        dialog = new Dialog();
        a.scanner = this;
    }
    private Dialog dialog;
    private void releaseCamera() {}
"""
body += section("    private void decodeUriBitmap(", "                    String decoded = null;")
body += """
                    String decoded = uri.decode();
"""
body += section("                    final String finalDecoded", "    private synchronized void releaseCamera()")

harness = """
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class MobileQrScannerDialog {
    static class Dialog {
        boolean showing = true;
        boolean isShowing() { return showing; }
        void dismiss() { showing = false; }
    }
    interface Uri { String decode(); }
    static class CloudTvSession {
        long epoch;
        static CloudTvSession get(MainActivity a) { return a.session; }
        long generation() { return epoch; }
    }
    static class MainActivity {
        final CloudTvSession session = new CloudTvSession();
        final Ui ui = new Ui();
        MobileQrScannerDialog scanner;
        Runnable permission;
        boolean privateMode, destroyed, finishing;
        int calls, toasts;
        void runWithCameraPermission(Runnable grant) { permission = grant; }
        boolean isFinishing() { return finishing; }
        boolean isDestroyed() { return destroyed; }
        void toast(String text) { toasts++; }
        void receive(String text) { calls++; }
    }
    static class Ui {
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        void post(Runnable task) { tasks.add(task); }
        void next() throws Exception {
            Runnable task = tasks.poll(3, TimeUnit.SECONDS);
            if (task == null) throw new AssertionError("missing UI delivery");
            task.run();
        }
    }
    METHODS
    static int count;
    static void check(boolean ok, String step) {
        if (!ok) throw new AssertionError(step);
        count++;
    }
    static MainActivity launch(boolean login) {
        MainActivity a = new MainActivity();
        showTv(a, login, a::receive);
        a.permission.run();
        return a;
    }
    public static void main(String[] args) throws Exception {
        MainActivity first = new MainActivity();
        showTv(first, true, first::receive);
        first.session.epoch += 2;
        first.permission.run();
        check(first.scanner == null, "late permission after A-B-A");
        for (boolean login : new boolean[]{true, false}) {
            for (String state : new String[]{"closed","cancel","hidden","switch","private","destroy","finish","success"}) {
                MainActivity a = launch(login);
                MobileQrScannerDialog scanner = a.scanner;
                try {
                    if ("closed".equals(state)) scanner.dismiss();
                    scanner.deliverResult("camera");
                    scanner.deliverResult("clipboard");
                    if ("closed".equals(state)) {
                        check(a.ui.tasks.isEmpty(), "camera result after close");
                        continue;
                    }
                    if ("cancel".equals(state)) scanner.dismiss();
                    if ("hidden".equals(state)) scanner.dialog.dismiss();
                    if ("switch".equals(state)) a.session.epoch += 2;
                    if ("private".equals(state)) a.privateMode = true;
                    if ("destroy".equals(state)) a.destroyed = true;
                    if ("finish".equals(state)) a.finishing = true;
                    a.ui.next();
                    check(a.calls == ("success".equals(state) ? 1 : 0) && a.ui.tasks.isEmpty(), state);
                } finally { scanner.cleanup(); }
            }
        }
        for (String mode : new String[]{"cancel","invalid","switch","close-again","success"}) {
            MainActivity a = launch(true);
            MobileQrScannerDialog scanner = a.scanner;
            try {
                CountDownLatch decoding = new CountDownLatch(1), resume = new CountDownLatch(1);
                scanner.decodeUriBitmap(() -> {
                    decoding.countDown();
                    try {
                        if (!resume.await(3, TimeUnit.SECONDS)) throw new AssertionError("decode timeout");
                    } catch (InterruptedException ex) { throw new AssertionError(ex); }
                    return "invalid".equals(mode) ? null : "gallery";
                });
                check(decoding.await(3, TimeUnit.SECONDS), "gallery decode started");
                if ("cancel".equals(mode) || "invalid".equals(mode)) scanner.dismiss();
                if ("switch".equals(mode)) a.session.epoch += 2;
                resume.countDown();
                a.ui.next();
                if ("close-again".equals(mode)) scanner.dismiss();
                if (!a.ui.tasks.isEmpty()) a.ui.next();
                check(a.toasts == 0 && a.calls == ("success".equals(mode) ? 1 : 0), "gallery " + mode);
            } finally { scanner.cleanup(); }
            scanner.decodeUriBitmap(() -> { throw new AssertionError("decoded after close"); });
            check(a.ui.tasks.isEmpty(), "late activity result after executor shutdown");
        }
        MainActivity other = new MainActivity();
        MobileQrScannerDialog generic = new MobileQrScannerDialog(other, other::receive);
        generic.open();
        other.session.epoch++;
        generic.deliverResult("non-TV");
        other.ui.next();
        check(other.calls == 1, "ordinary scanner should remain independent of TV account");
        generic.cleanup();
        System.out.println("PASS " + count + " scanner cancellation, account generation and single delivery checks");
    }
}
""".replace("    METHODS", body)

with tempfile.TemporaryDirectory(prefix="mobile-scanner-ui-") as tmp:
    path = Path(tmp) / SRC.name
    path.write_text(harness, encoding="utf-8")
    subprocess.run([JDK / "javac", "-encoding", "UTF-8", "--release", "8", "-d", tmp, path], check=True)
    subprocess.run([JDK / "java", "-cp", tmp, "MobileQrScannerDialog"], check=True, timeout=15)
