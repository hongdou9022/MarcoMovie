"""CT23-14: real Emby storage and editor callbacks with a stalled host preferences disk."""
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'android-mobile/src/main/java/com/cloud/movie'
sys.path.insert(0, str(ROOT / 'scripts'))
import test_cloudtv_persistence as host


HARNESS = r"""
package com.cloud.movie;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

final class MobileEmbyAccounts {
    PRODUCTION

    static class JSONObject {}
    static class MobileEmbyLibrary { static final String PREFIX = "fixture_"; }
    static class Dialog {
        boolean showing = true;
        boolean isShowing() { return showing; }
    }
    static class Activity {
        boolean destroyed;
        boolean isDestroyed() { return destroyed; }
        boolean isFinishing() { return false; }
        void runOnUiThread(Runnable r) { ui.add(r); }
    }
    static class MainActivity extends Activity {
        static class Screen {}
        Screen current = new Screen();
        int generation, notices, refreshed, enginesClosed;
        final CloudTvSession session = new CloudTvSession();
        final SharedPreferences prefs = new SharedPreferences();
        SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
        Cms config;
        void toast(String message) { notices++; }
        void refresh() { refreshed++; }
        void closeEngines() { enginesClosed++; }
    }
    static class Cms {
        static class Site { String api; }
        List<Site> sites;
    }
    static class CloudTvSession {
        long epoch;
        static CloudTvSession get(MainActivity a) { return a.session; }
        long generation() { return epoch; }
    }
    static class View {
        static final int VISIBLE = 0;
        boolean enabled = true;
        boolean isEnabled() { return enabled; }
        void setEnabled(boolean v) { enabled = v; }
        void setText(String s) {}
        void setTextColor(int i) {}
        void setVisibility(int i) {}
        int danger;
    }
    static final Queue<Runnable> ui = new ConcurrentLinkedQueue<>();
    static final String OLD = "fixture_old", NEW = "fixture_new";
    static final class Editor {
        int opens, dismisses;
        final View passInput = new View(), status = new View(), p = new View(), submitBtn = new View();
        final Dialog[] dlgHolder = {new Dialog()}, sheetHolder = {null};
        void dismissDialogOrSheet(Dialog d, Dialog sheet) { dismisses++; d.showing = false; }
        final UiOwner original;
        final Runnable click;
        Editor(MainActivity a, String previous, String value) {
            OnConnected callback = site -> { opens++; a.generation++; };
            EDITOR_CALLBACKS
            original = owner;
            owner.window = dlgHolder[0];
            click = () -> {
                CLICK_GUARD
                submitBtn.setEnabled(false);
                saveConnected(a, a.prefs, NEW, previous, value, new JSONObject(), connected, finish, failed);
            };
        }
    }
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    static MainActivity withOld() {
        MainActivity a = new MainActivity();
        a.prefs.values.put(OLD, "before");
        a.prefs.disk.putAll(a.prefs.values);
        return a;
    }
    static void restart(SharedPreferences p, String key, String value) {
        SharedPreferences reopened = new SharedPreferences();
        reopened.values.putAll(p.disk);
        Map<String,String> expected = key == null ? Collections.emptyMap() : Collections.singletonMap(key, value);
        check(expected.equals(reopened.values) && expected.equals(p.values), "unexpected memory/disk " + p.values);
    }
    static void stall(SharedPreferences p, Runnable start) throws Exception {
        p.entered = new CountDownLatch(1);
        p.resume = new CountDownLatch(1);
        start.run();
        check(p.entered.await(3, TimeUnit.SECONDS) && ui.isEmpty(), "no asynchronous write");
    }
    static void drain(SharedPreferences p) throws Exception {
        p.resume.countDown();
        STORAGE.submit(() -> {}).get(4, TimeUnit.SECONDS);
        check(!ui.isEmpty(), "no UI post");
        while (!ui.isEmpty()) ui.remove().run();
        STORAGE.submit(() -> {}).get(4, TimeUnit.SECONDS);
        check(ui.isEmpty(), "stale callback rolled back accepted save");
    }
    static void retry(boolean edit) throws Exception {
        MainActivity a = edit ? withOld() : new MainActivity();
        SharedPreferences p = a.prefs;
        Editor e = new Editor(a, edit ? OLD : "", "after");
        p.fail = true;
        stall(p, e.click);
        e.click.run();
        drain(p);
        restart(p, edit ? OLD : null, "before");
        check(e.opens == 0 && e.dismisses == 0 && e.submitBtn.isEnabled(), "failed editor not retryable");
        int prior = p.attempts;
        stall(p, e.click);
        e.click.run();
        drain(p);
        restart(p, NEW, "after");
        check(p.attempts == prior + 1 && e.opens == 1 && e.dismisses == 1, "retry or duplicate tap");
    }
    static void late(String reason) throws Exception {
        MainActivity a = withOld();
        Editor e = new Editor(a, OLD, "after");
        stall(a.prefs, e.click);
        switch (reason) {
            case "cancel": e.original.cancelled = true; break;
            case "dismiss": e.dlgHolder[0].showing = false; break;
            case "rotate": a.destroyed = true; break;
            case "switch": a.current = new MainActivity.Screen(); break;
            case "refresh": a.generation++; break;
            case "A-B-A": a.session.epoch += 2; break;
        }
        drain(a.prefs);
        restart(a.prefs, NEW, "after");
        check(e.opens == 0 && e.dismisses == 0, "late UI: " + reason);
    }
    static void deletion(boolean leave) throws Exception {
        MainActivity a = withOld();
        Runnable delete = () -> removeLibrary(a, OLD, "test");
        a.prefs.fail = true;
        stall(a.prefs, delete);
        drain(a.prefs);
        restart(a.prefs, OLD, "before");
        check(a.refreshed == 0 && a.notices == 1, "false removal success");
        stall(a.prefs, delete);
        if (leave) a.session.epoch++;
        drain(a.prefs);
        restart(a.prefs, null, null);
        int expected = leave ? 0 : 1;
        check(a.refreshed == expected && a.enginesClosed == expected && a.notices == expected + 1,
                "unexpected removal callback");
    }
    static void queuedRotation() throws Exception {
        MainActivity a = withOld();
        Editor e = new Editor(a, OLD, "after");
        a.prefs.resume = new CountDownLatch(1);
        STORAGE.submit(() -> a.prefs.resume.await(4, TimeUnit.SECONDS));
        e.click.run();
        a.destroyed = true;
        drain(a.prefs);
        restart(a.prefs, NEW, "after");
        check(e.opens == 0 && e.dismisses == 0, "rotation before worker start");
    }
    public static void main(String[] args) throws Exception {
        android.os.Looper.getMainLooper();
        try {
            retry(false); retry(true);
            System.out.println("PASS add/edit: slow failure, retry, double submit, disk reload");
            queuedRotation();
            for (String why : Arrays.asList("cancel","dismiss","rotate","switch","refresh","A-B-A")) late(why);
            System.out.println("PASS accepted saves survive cancellation, dismissal, rotation, navigation and A-B-A without UI");
            deletion(false); deletion(true);
            System.out.println("PASS removal: slow failure, retry, disk reload and account switch");
            MainActivity a = withOld();
            Editor first = new Editor(a, OLD, "after"), next = new Editor(a, "", "latest");
            stall(a.prefs, first.click);
            next.click.run();
            drain(a.prefs);
            restart(a.prefs, NEW, "latest");
            check(first.opens == 0 && first.dismisses == 0 && next.opens == 1 && next.dismisses == 1,
                    "superseded save opened editor");
            System.out.println("PASS superseded address callback suppressed");
        } finally { STORAGE.shutdownNow(); }
    }
}
"""


def run():
    accounts = (JAVA / 'MobileEmbyAccounts.java').read_text('utf8')
    engine = (JAVA / 'EmbyEngine.java').read_text('utf8')
    production = host.section(accounts, '    private static final java.util.concurrent.ExecutorService STORAGE',
                              '    public interface OnOpenSite')
    production += host.section(accounts, '    public static void remove(', '    public static String statusSummary')
    production += host.section(accounts, '    static final class UiOwner', '    private static int dp(')
    production += host.section(engine, '    private static void removeLibrary(', '    private static void openEmbySite(')
    callbacks = host.section(accounts, '        final UiOwner owner = ', '        final View.OnClickListener submitAction')
    guard = host.section(accounts, 'if (!submitBtn.isEnabled()', 'final String label = nameInput')
    assert ' '.join(accounts.split()).count('site, connected, finish, failed)') == 2
    assert 'setOnUserDismissInitiated(() -> owner.cancelled = true)' in accounts and 'owner.window.cancel()' in accounts
    code = HARNESS.replace('PRODUCTION', production).replace('EDITOR_CALLBACKS', callbacks).replace('CLICK_GUARD', guard)
    prefs = host.PREFS.replace('public volatile boolean fail;', '''
        public final Map<String,String> disk = new HashMap<>();
        public volatile boolean fail;''').replace('return result;', '''
            if (result) { disk.clear(); disk.putAll(values); }
            return result;''')
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        for name, src in [('Looper', host.LOOPER), ('SharedPreferences', prefs), ('MobileEmbyAccounts', code)]:
            (folder / (name + '.java')).write_text(src, encoding='utf8')
        subprocess.run([host.BIN / 'javac', '--release', '8', '-encoding', 'UTF-8', '-d', folder,
                        *folder.glob('*.java'), JAVA / 'WorkerPreferences.java'], check=True, timeout=35)
        subprocess.run([host.BIN / 'java', '-cp', folder, 'com.cloud.movie.MobileEmbyAccounts'],
                       check=True, timeout=20)


if __name__ == '__main__':
    run()
