'''CT-64. Exercise actual switch updates and the nested remote search action off device.'''
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie"


def source(name):
    return (src / (name + ".java")).read_text("utf-8")


groups = source("MobileSectionGroup")
player = source("PlaybackControls")
settings = source("MobileSettingsScreen")
widgets = source("UiWidgets")
remote = source("MobileTvRemote")
sheet = source("MobileBottomSheet")
account = source("MobileAccountPage")
assert "MobileTvRemote.scanLogin(a)" in account and "MobileTvRemote.show(a)" not in account
assert settings.count("MobileTvRemote.show(a)") == 1
assert settings.count("if (canOpenPlaybackSheet(shell, sv))") == 2
assert "finishSettingsSearch(searchInput);" in settings
assert "sw.describeRow(row, title)" in groups and "iosSw.describeRow(row, title)" in player
for page in (settings, player):
    assert "masterSwRef[0].setChecked(" in page and "subSwRefs[idx].setChecked(" in page

# Android LinearLayout remeasures MATCH_PARENT cells to the tallest sibling after wrapping.
assert '{"内封/外挂轨", "在线字幕"}' in player
assert "wrapper.addView(track, new LinearLayout.LayoutParams(-1, -2))" in groups
track = groups.split("SegmentedTrackView(", 2)[-1].split("View cellAt(", 1)[0]
assert "setPadding(padPx, 0, padPx, 0)" in track
assert "cell.setMaxLines(2)" in track and "row.setMinimumHeight(a.dp(48))" in track
assert "row.addView(cell, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))" in track
assert "addView(row, new FrameLayout.LayoutParams(-1, -2," in track
assert "cell.setOnClickListener(v -> selectIndex(idx, true))" in track
assert "return dismissing || super.dispatchTouchEvent(event)" in sheet
exit_body = sheet.split("private void dismissAnimated(boolean byUser)", 1)[1]
assert exit_body.index("dismissing = true") < exit_body.index("if (byUser) fireUserDismissOnce()")
assert sheet.count("setOnClickListener(v -> dlg.dismissByUser())") == 4
assert "sheetHost.dragHandle = handle" in sheet and "compact ? GONE : VISIBLE" in sheet

switch = widgets.split("static class IosSwitchView", 1)[1]
switch = switch[switch.index("        boolean isChecked()"):switch.index("        private static int blendColor(")]
search = remote[remote.index("    private static void search("):remote.index("    private static void sendLan(")]
harness = '''
class Controls {
    static int count, commands;
    static void check(boolean ok) { if (!ok) throw new AssertionError(count); count++; }
    static class View {
        String text;
        void setContentDescription(String description) { text=description; }
    }
    static class MainActivity {}
    static class MobileMotion { static boolean isReduced(MainActivity a) { return false; } }
    static class MotionTokens {
        static int DURATION_FAST_MS=1;
        static Object createStandardInterpolator() { return null; }
    }
    static class ValueAnimator {
        static ValueAnimator ofFloat(float x,float y) { return new ValueAnimator(); }
        void setDuration(int ms) {}
        void setInterpolator(Object i) {}
        void addUpdateListener(java.util.function.Consumer<ValueAnimator> fn) {}
        Object getAnimatedValue() { return 0f; }
        void start() {}
        void cancel() {}
    }
    static class Switch {
        MainActivity a=new MainActivity();
        boolean checked;
        float progress;
        ValueAnimator animator;
        void invalidate() {}
''' + switch + '''
    }
    static class EditText {
        String value="",error;
        boolean focused;
        EditText(Object context) {}
        String getText() { return value; }
        void setSingleLine(boolean on) {}
        void setHint(String hint) {}
        void setError(String text) { error=text; }
        void requestFocus() { focused=true; }
    }
    static class MobileMarcoClient {
        static class Device {}
        static Object map(String... pairs) { return pairs; }
    }
    static void command(Object... args) { commands++; }
    static class MobileWebsiteDialog {
        static MobileWebsiteDialog last;
        boolean active=true;
        EditText field;
        java.util.function.Consumer<View> action;
        MobileWebsiteDialog(MainActivity a) { last=this; }
        Object getContext() { return null; }
        MobileWebsiteDialog setTitle(String title) { return this; }
        MobileWebsiteDialog setView(EditText input) { field=input;return this; }
        MobileWebsiteDialog setNegativeButton(String title,Object listener) { return this; }
        MobileWebsiteDialog setPositiveButton(String title,Object listener) { return this; }
        MobileWebsiteDialog getButton(int which) { return this; }
        void setOnClickListener(java.util.function.Consumer<View> listener) { action=listener; }
        boolean isShowing() { return active; }
        void show() {}
        void dismiss() { active=false; }
    }
''' + search.replace("android.content.DialogInterface.BUTTON_POSITIVE", "-1") + '''
    public static void main(String[] args) {
        for (boolean animate : new boolean[]{false,true}) {
            Switch master=new Switch(), child=new Switch();
            View m=new View(), c=new View();
            master.describeRow(m,"状态项");
            child.describeRow(c,"时间");
            check("时间，已关闭".equals(c.text));
            child.setChecked(true,animate);
            master.setChecked(child.isChecked(),animate);
            check("时间，已开启".equals(c.text) && "状态项，已开启".equals(m.text));
            master.setChecked(false,animate);
            child.setChecked(false,animate);
            check("时间，已关闭".equals(c.text) && "状态项，已关闭".equals(m.text));
            master.setChecked(true,animate);
            child.setChecked(true,animate);
            check("时间，已开启".equals(c.text));
        }
        search(new MainActivity(),new MobileMarcoClient.Device());
        MobileWebsiteDialog d=MobileWebsiteDialog.last;
        d.field.value="剧".repeat(81);
        d.action.accept(null);
        check(commands==0 && d.isShowing() && d.field.focused && d.field.error!=null);
        check(d.field.value.length()==81);
        d.field.value="剧".repeat(80);
        d.action.accept(null);
        d.action.accept(null);
        check(commands==1 && !d.isShowing());
        search(new MainActivity(),new MobileMarcoClient.Device());
        d=MobileWebsiteDialog.last;
        d.dismiss();
        d.action.accept(null);
        check(commands==1);
        System.out.println("PASS switch state and nested remote search ("+count+"), segment and sheet wiring");
    }
}
'''
jdk = resolve_jdk_bin()
with tempfile.TemporaryDirectory(prefix="ct64-mobile-") as tmp:
    file = Path(tmp) / "Controls.java"
    file.write_text(harness, encoding="utf-8")
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", file], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, "Controls"], check=True)
