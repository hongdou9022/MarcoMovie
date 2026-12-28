"""Exercise the production IME activation methods with a fake focus/input service."""

from pathlib import Path
import os
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
p = ROOT / "android-tv/src/main/java/com/pilipala/marcomovie/GlobalSearchScreen.java"
src = p.read_text(encoding="utf-8")


def method(signature):
    start = src.index(signature)
    end = src.index("{", start)
    depth = 1
    while depth:
        end += 1
        depth += (src[end] == "{") - (src[end] == "}")
    return src[start:end + 1]


check = method("public boolean onCheckIsTextEditor()")
assert "if (!imeActive || input != this || !current()) return null;" in method(
    "public android.view.inputmethod.InputConnection onCreateInputConnection("
)
assert "connectionGeneration != imeShowGeneration" in src
assert src.count("openSystemIme();") == 1 and "openSystemIme();" in method("void handleInputClick()")
assert "lastInputClickMs = 0L;" in src[src.index("field.setOnFocusChangeListener"):]
assert not any(x in src for x in ("SHOW_FORCED", "SOFT_INPUT_STATE_VISIBLE", "setShowSoftInputOnFocus(true)"))
activation = "\n".join(map(method, [
    "void openSystemIme()", "private void scheduleImeShowRetry(", "private void fallBackToSearchKeyboard()", "void hideSystemIme()",
]))
activation = re.sub(r"android\.view\.inputmethod\.", "", activation)
activation = activation.replace("android.text.Editable", "String")
activation = activation.replace("android.content.Context.INPUT_METHOD_SERVICE", '"input"')

harness = r'''
import java.util.ArrayList;
class SearchImeHarness {
    static void ok(boolean value) { if (!value) throw new AssertionError(); }
    static class View {
        int moves;
        boolean requestFocus() { moves++; return true; }
        View findViewWithTag(String tag) { ok(tag.equals("search-key:a")); return this; }
    }
    static class TextBase extends View { public boolean onCheckIsTextEditor() { return true; } }
    static class InputConnection { void setComposingRegion(int s, int e) {} }
    static class EditorInfo {}
    class EditText extends TextBase {
        boolean focus = true, window = true, cursor;
        String value = "";
        boolean hasWindowFocus() { return window; }
        boolean hasFocus() { return focus; }
        @Override boolean requestFocus() { if (!window) return false; focus = true; return true; }
        void setCursorVisible(boolean v) { cursor = v; }
        void setSelection(int n) {}
        String getText() { return value; }
        void setText(String v) { value = v; }
        Object getWindowToken() { return this; }
        InputConnection onCreateInputConnection(EditorInfo info) { return new InputConnection(); }
        CHECK_EDITOR
    }
    class InputMethodManager {
        boolean accepts, observedEditor;
        int shows, hides, restarts;
        void restartInput(EditText target) { restarts++; observedEditor = target.onCheckIsTextEditor(); }
        boolean showSoftInput(EditText target, int flags) {
            ok(flags == 0 && target.onCheckIsTextEditor()); shows++; return accepts;
        }
        void hideSoftInputFromWindow(Object token, int flags) { hides++; }
    }
    static class Ui {
        final ArrayList<Runnable> queued = new ArrayList<>();
        void postDelayed(Runnable r, int ms) { ok(ms >= 120 && ms <= 700); queued.add(r); }
        void runOldest() { queued.remove(0).run(); }
        void drainAll() { while (!queued.isEmpty()) runOldest(); }
    }
    class Host {
        final Ui ui = new Ui();
        final View root = new View();
        InputMethodManager im = new InputMethodManager();
        Object getSystemService(String name) { return im; }
        void toast(String message) { ok(message.contains("页面键盘")); }
    }
    static class Draft {
        String text = "电影";
        int start, end, selection = 2;
        void open(Object keyboard) {}
        boolean composing() { return false; }
    }
    final Host a = new Host();
    EditText input = new EditText();
    final Object keyboard = new Object();
    final Draft imeDraft = new Draft();
    EditText composition = null;
    private static final int[] IME_RETRY_DELAYS_MS = {120, 200, 320, 480, 680};
    boolean imeActive, imeSoftInputConfirmed, imeNudgePosted, syncingInput, current = true;
    int imeShowGeneration, imeNudgeCount;
    int safeSelectionIndex(int x, int n) { return Math.min(n, x); }
    boolean current() { return current; }
    void finishSystemIme(boolean commit) { imeActive = false; imeSoftInputConfirmed = false; }
    void syncTvPinyinBarVisibility() {}
    ACTIVATE
    public static void main(String[] args) {
        SearchImeHarness h = new SearchImeHarness();
        ok(h.input.hasFocus() && !h.input.onCheckIsTextEditor());                 // Focus only
        h.input.window = false; h.openSystemIme();
        ok(!h.imeActive && h.a.im.shows == 0);                                    // Window inactive
        h.input.window = true; h.a.im.accepts = true; h.openSystemIme();
        ok(h.imeActive && h.input.cursor && h.a.im.observedEditor && h.a.im.shows == 1);
        ok(h.input.value.equals("电影"));                                          // Existing draft
        h.finishSystemIme(false); h.hideSystemIme();
        ok(!h.input.onCheckIsTextEditor() && !h.input.cursor && !h.a.im.observedEditor);
        h.a.im.accepts = false; h.openSystemIme();
        ok(h.a.ui.queued.size() == 1);
        h.finishSystemIme(false); h.hideSystemIme(); h.openSystemIme();
        int n = h.a.im.shows; h.a.ui.runOldest();
        ok(h.a.im.shows == n);                                                    // Old attempt after reopen
        // Simulate cold TV IME service taking ~400ms (2 failed retries before binding on 3rd retry)
        h.a.ui.runOldest(); h.a.ui.runOldest();
        ok(h.imeActive && h.a.root.moves == 0);                                   // Must NOT prematurely abort at 120ms!
        h.a.im.accepts = true; h.a.ui.runOldest();
        ok(h.imeActive && h.imeSoftInputConfirmed && h.a.root.moves == 0);        // Bounded multi-step retry succeeds
        h.finishSystemIme(false); h.hideSystemIme();
        h.a.im.accepts = false; h.openSystemIme(); h.a.ui.drainAll();
        ok(!h.imeActive && h.a.root.moves == 1 && !h.input.cursor);                // App keyboard fallback after full budget
        h.a.im = null; h.openSystemIme();
        ok(!h.imeActive && h.a.root.moves == 2);                                   // Missing service
        h.current = false; h.openSystemIme();
        ok(!h.imeActive && !h.input.onCheckIsTextEditor());                        // Hidden/closed page
        System.out.println("11 IME activation/focus behavior checks passed; Android service simulated.");
    }
}
'''
def _jdk_tool(name):
    exe = name + (".exe" if os.name == "nt" else "")
    for env_key in ("MARCOMOVIE_JDK", "JAVA_HOME"):
        base = os.environ.get(env_key, "").strip()
        if base:
            candidate = Path(base) / "bin" / exe
            if candidate.is_file():
                return str(candidate)
    return shutil.which(name) or name


with tempfile.TemporaryDirectory(prefix="tv-ime-") as tmp:
    f = Path(tmp) / "SearchImeHarness.java"
    f.write_text(harness.replace("CHECK_EDITOR", check).replace("ACTIVATE", activation), encoding="utf-8")
    subprocess.run([_jdk_tool("javac"), "-encoding", "UTF-8", str(f)], check=True)
    subprocess.run([_jdk_tool("java"), "-cp", tmp, "SearchImeHarness"], check=True)
