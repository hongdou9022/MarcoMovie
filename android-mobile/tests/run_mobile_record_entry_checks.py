"""CT-59: exercise the real record menu wrapper with controlled UI/session callbacks."""
from pathlib import Path
import re
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie"

HARNESS = r'''
package com.cloud.movie;
import java.util.*;

public final class RecordEntryChecks {
    static int checks;
    static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
    static int index(String label) { return Arrays.asList(MobileWebsiteDialog.labels).indexOf(label); }
    static void choose(String label) {
        int i = index(label);
        check(i >= 0, "missing action: " + label);
        MobileWebsiteDialog.click.choose(null, i);
    }
    public static void main(String[] args) {
        MainActivity a = new MainActivity();
        int[] refreshes = {0};
        Runnable updated = () -> refreshes[0]++;
        MobileHistorySettings.showFromLibrary(a, updated);
        check(MobileWebsiteDialog.shown == 0, "wait for the delegated async menu read");
        ViewingLibrary.ready.run();
        check("同步".equals(MobileWebsiteDialog.title), "explicit menu title");
        check(index("查看本机观看历史") == -1, "no link back to the page already open");
        check(index("清空观看历史") == -1, "history already has a clear button");
        check(index("立即同步") == 0, "manual sync is the first action in history");
        choose("立即同步");
        check(refreshes[0] == 1 && "立即同步".equals(ViewingLibrary.selected),
                "sync completion refreshes caller");
        choose("处理单集续播冲突");
        check(refreshes[0] == 2 && "处理单集续播冲突".equals(ViewingLibrary.selected),
                "conflict completion refreshes caller");
        choose("来源绑定与纠错");
        check(refreshes[0] == 3 && "来源绑定与纠错".equals(ViewingLibrary.selected),
                "source correction completion refreshes caller");

        MobileRootShell.activeTab = MobileRootShell.TAB_SETTINGS;
        MobileRootShell.settingsSubPage = MobileSettingsIndex.SUB_STORAGE;
        MobileRootShell.librarySubTab = 1;
        MobileHistorySettings.show(a, updated);
        ViewingLibrary.ready.run();
        check("同步".equals(MobileWebsiteDialog.title), "shared title in settings");
        choose("查看本机观看历史");
        check(MobileRootShell.librarySubTab == 0 && MobileRootShell.activeTab == MobileRootShell.TAB_LIBRARY,
                "settings can open history directly");

        int menus = MobileWebsiteDialog.shown;
        MobileHistorySettings.showFromLibrary(a, updated);
        a.session.generation++;
        ViewingLibrary.ready.run();
        check(MobileWebsiteDialog.shown == menus, "suppress delayed menu after account change");
        MobileRootShell.activeTab = MobileRootShell.TAB_SETTINGS;
        MobileHistorySettings.show(a, updated);
        ViewingLibrary.ready.run();
        choose("清空观看历史");
        check(MobileBottomSheet.confirm != null && a.clears == 0, "clear requires explicit choice");
        check(MobileBottomSheet.detail.contains("同步删除"), "clear discloses cross-device effect");
        a.session.generation++;
        MobileBottomSheet.confirm.run();
        check(a.clears == 0, "stale confirmation never clears another account");
        MobileHistorySettings.show(a, updated);
        ViewingLibrary.ready.run();
        choose("清空观看历史");
        MobileBottomSheet.confirm.run();
        check(a.clears == 1 && refreshes[0] == 4, "confirmed clear preserves refresh callback");

        MobileHistorySettings.show(a, updated);
        ViewingLibrary.ready.run();
        a.session.generation++;
        choose("查看本机观看历史");
        check(MobileRootShell.activeTab == MobileRootShell.TAB_SETTINGS,
                "stale menu selection does not navigate");
        ViewingLibrary.signedIn = false;
        MobileHistorySettings.show(a, updated);
        ViewingLibrary.ready.run();
        check(index("查看本机观看历史") >= 0 && index("清空观看历史") >= 0 && index("立即同步") < 0,
                "offline settings retain local actions");
        check(index("登录账号以同步观看记录") == 1 && a.accounts == 0,
                "signed-out settings offer sign-in between local view and clear");
        choose("登录账号以同步观看记录");
        check(a.accounts == 1, "sign-in from settings only after explicit choice");
        a.accounts = 0;
        menus = MobileWebsiteDialog.shown;
        MobileRootShell.activeTab = MobileRootShell.TAB_LIBRARY;
        MobileHistorySettings.showFromLibrary(a, updated);
        ViewingLibrary.ready.run();
        check(MobileWebsiteDialog.shown == menus + 1 && a.accounts == 0,
                "signed-out sync still opens the sheet");
        choose("登录账号以同步观看记录");
        check(a.accounts == 1, "sign-in only after explicit choice");
        ViewingLibrary.signedIn = true;
        int requests = ViewingLibrary.requests;
        a.finishing = true; MobileHistorySettings.showFromLibrary(a, updated); a.finishing = false;
        a.destroyed = true; MobileHistorySettings.showFromLibrary(a, updated); a.destroyed = false;
        a.privateMode = true; MobileHistorySettings.showFromLibrary(a, updated); a.privateMode = false;
        check(requests == ViewingLibrary.requests, "closed or inactive space cannot open a record menu");

        for (int change = 0; change < 7; change++) {
            MobileRootShell.activeTab = MobileRootShell.TAB_LIBRARY;
            MobileRootShell.librarySubTab = 0;
            a.foreground = true;
            MobileHistorySettings.showFromLibrary(a, updated);
            Runnable ready = ViewingLibrary.ready, refreshed = ViewingLibrary.updated;
            Object screen = a.current, root = a.root;
            MobileRootShell shell = a.mobileShell;
            menus = MobileWebsiteDialog.shown;
            int before = refreshes[0];
            if (change == 0) MobileRootShell.activeTab = MobileRootShell.TAB_SETTINGS;
            if (change == 1) MobileRootShell.librarySubTab = 1;
            if (change == 2) a.mobileShell = new MobileRootShell();
            if (change == 3) a.root = new Object();
            if (change == 4) a.current = new Object();
            if (change == 5) a.foreground = false;
            if (change == 6) a.session.generation++;
            ready.run(); refreshed.run();
            check(MobileWebsiteDialog.shown == menus && refreshes[0] == before,
                    "late menu and refresh suppressed after page/lifecycle change " + change);
            a.current = screen; a.root = root; a.mobileShell = shell; a.foreground = true;
        }
        MobileRootShell.activeTab = MobileRootShell.TAB_SETTINGS;
        MobileRootShell.settingsSubPage = MobileSettingsIndex.SUB_STORAGE;
        MobileHistorySettings.show(a, updated);
        Runnable settingsReady = ViewingLibrary.ready, settingsRefresh = ViewingLibrary.updated;
        menus = MobileWebsiteDialog.shown;
        int before = refreshes[0];
        MobileRootShell.settingsSubPage = MobileSettingsIndex.SUB_PLAYBACK;
        settingsReady.run(); settingsRefresh.run();
        check(menus == MobileWebsiteDialog.shown && before == refreshes[0],
                "late settings menu and refresh respect the original settings subpage");

        for (boolean tablet : new boolean[]{false, true}) {
            String[][] targets = {
                {"扫码登录电视", "ms-account"}, {"电视遥控器与推送", "ms-tv-remote"},
                {"远程配对", "ms-tv-remote"}, {"音画增强与缓冲", "ms-av-sheet"},
                {"手势、集名整理与后台", "ms-extra-sheet"}, {"自动跳过片头", "ms-skip-intro"},
                {"自动跳过剧集片头", "ms-skip-intro"}, {"状态信息与角落位置", "ms-corner-hud"},
                {"播放状态与角落信息", "ms-corner-hud"}, {"海报下方信息显示", "ms-card-subtitle"},
                {"播完自动连播下一集", "ms-auto-next"}
            };
            for (String[] target : targets) {
                List<MobileSettingsIndex.Entry> hits = MobileSettingsIndex.search(target[0], tablet);
                check(hits.size() == 1 && target[1].equals(hits.get(0).key),
                        "one destination for " + target[0]);
            }
            for (String query : new String[]{"观影历史", "观看历史", "观看记录", "记录与同步", "记录管理",
                    "立即同步", "冲突处理", "续播冲突", "其他冲突", "合并本机离线记录", "来源绑定", "卡顿自动换线", "进度检查点", "本机暂存"}) {
                List<MobileSettingsIndex.Entry> hits = MobileSettingsIndex.search(query, tablet);
                check(hits.size() == 1 && "ms-watch-history".equals(hits.get(0).key)
                                && hits.get(0).subPage == MobileSettingsIndex.SUB_STORAGE,
                        "single record destination on " + (tablet ? "tablet: " : "phone: ") + query);
            }
        }
        System.out.println("PASS CT-64 real record menu and phone/tablet index (" + checks + " checks)");
    }
}
class MainActivity {
    boolean privateMode, finishing, destroyed, foreground = true;
    int accounts, clears;
    Object current = new Object(), root = new Object();
    MobileRootShell mobileShell = new MobileRootShell();
    CloudTvSession session = new CloudTvSession();
    boolean isFinishing() { return finishing; }
    boolean isDestroyed() { return destroyed; }
}
class MobileAccountPage {
    static void open(MainActivity a) { a.accounts++; }
}
class CloudTvSession {
    long generation = 1;
    static CloudTvSession get(MainActivity a) { return a.session; }
    long generation() { return generation; }
}
class ViewingLibrary {
    static Runnable ready, updated;
    static String selected;
    static int requests;
    static boolean signedIn = true;
    static void addHistoryActions(MainActivity a, Runnable callback, List<String> labels,
            List<Runnable> actions, Runnable done) {
        requests++; ready = done; updated = callback;
        if (!signedIn) return;
        // The wrapper must retain every action provided by the existing viewing subsystem.
        for (String label : new String[]{"立即同步", "处理单集续播冲突", "来源绑定与纠错"}) {
            labels.add(label); actions.add(() -> { selected = label; callback.run(); });
        }
    }
}
class MobileRootShell {
    static final int TAB_LIBRARY = 2;
    static final int TAB_SETTINGS = 3;
    static int librarySubTab = 0;
    static int activeTab = TAB_LIBRARY, settingsSubPage;
    static void openTab(MainActivity a, int tab) { activeTab = tab; }
}
class MobileBottomSheet {
    static Runnable confirm;
    static String detail;
    static void showConfirm(MainActivity a, String title, String detail, String button,
            boolean destructive, Runnable action) { MobileBottomSheet.detail = detail; confirm = action; }
}
class CloudSyncDialog {
    static void clearHistoryWithTombstone(MainActivity a, Runnable updated) { a.clears++; updated.run(); }
}
class MobileWebsiteDialog {
    interface Click { void choose(Object dialog, int which); }
    static int shown;
    static String title;
    static String[] labels;
    static Click click;
    MobileWebsiteDialog(MainActivity a) {}
    MobileWebsiteDialog setTitle(String value) { title = value; return this; }
    MobileWebsiteDialog setItems(String[] values, Click action) { labels = values; click = action; return this; }
    void show() { shown++; }
}
'''

with tempfile.TemporaryDirectory(prefix="mobile-record-entry-") as tmp:
    folder = Path(tmp)
    harness = folder / "RecordEntryChecks.java"
    harness.write_text(HARNESS, encoding="utf-8")
    classes = folder / "classes"
    classes.mkdir()
    jdk = resolve_jdk_bin()
    subprocess.run([str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-d", str(classes),
                    str(SRC / "MobileHistorySettings.java"), str(SRC / "MobileSettingsIndex.java"),
                    str(harness)], cwd=ROOT, check=True)
    subprocess.run([str(jdk / ("java" + SUFFIX)), "-cp", str(classes),
                    "com.cloud.movie.RecordEntryChecks"], cwd=ROOT, check=True)

page = " ".join((SRC / "MobileLibraryPage.java").read_text("utf-8").split()).replace("( ", "(")
history = page.split("private static void renderHistoryList(", 1)[1]
assert "history-records-sync" not in page and "MobileHistorySettings.showFromLibrary" not in history
assert "MobileHistorySettings.CLEAR_NOTE" in history
assert "MobileHistorySettings.showFromLibrary(a," in page and "UiCompat.isAttached(listBody)" in page
assert page.index('"library-cloud-drives"') < page.index('"library-cloud-sync"')
assert 'classicAction(a, p, actions.get(i))' in page and 'shell.setLibraryTopActions(actions)' in page
assert '"同步", true, onRecords' in page
shell = " ".join((SRC / "MobileRootShell.java").read_text("utf-8").split()).replace("( ", "(")
assert '"lib_manage"' not in shell
assert 'setTopBarActions(MobileEditorialChrome.indexOfPrimaryTab(TAB_LIBRARY), specs)' in shell
assert "MobileDriveFiles.bind(a, page," in page and "AccountPanel.show(" not in page
assert "if (browse != null)" in page
assert "shell.selectLibrarySubTab(idx)" in page
settings = " ".join((SRC / "MobileSettingsScreen.java").read_text("utf-8").split()).replace("( ", "(").replace(" .", ".")
assert "MobileHistorySettings.show(a, () -> reloadPreservingScroll(shell, sv))" in settings
assert "MobileAccountPage.open(shell.a)" in settings
index = (SRC / "MobileSettingsIndex.java").read_text("utf-8")
entries = re.findall(r'add\(\s*SUB_\w+,\s*"(ms-[^"]+)",\s*"[^"]+",\s*"([^"]+)"', index)
keys = {key for key, _ in entries}
assert keys and len(keys) == len(entries) == len(re.findall(r'add\(\s*SUB_', index))
for key, title in entries:
    assert f'"{title}"' in settings, (key, title)
    assert key == "ms-account" or f'"{key}"' in settings, key
row_tags = set(re.findall(r'"(ms-(?!grp-)[a-z0-9-]+)"', settings))
assert row_tags == keys - {"ms-account"}, row_tags ^ (keys - {"ms-account"})
print(f"PASS CT-64 both top bars, local account entry and {len(keys)} indexed keys and titles")
