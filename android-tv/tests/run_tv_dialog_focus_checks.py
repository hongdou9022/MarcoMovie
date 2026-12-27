"""CT-71. Run the production dialog coordinator with deterministic focus and UI queues."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
coordinator = (src / "TvDialogFocusCoordinator.java").read_text("utf-8")
# Keep the whole implementation. Only replace the Android view/window environment.
coordinator = coordinator[coordinator.index("import java."):]
settings = (src / "SettingsScreen.java").read_text("utf-8")
nav = (src / "TvNavCustomizeDialog.java").read_text("utf-8")


def method(source, signature):
    start = source.index("    " + signature)
    return source[start:source.index("\n    }", start) + 6]


grid = settings[settings.index("    private void addTvHomeSectionsCapsuleCard("):]
cols = grid[grid.index("        int cols = 2;"):grid.index("        int totalRows =")]
assert "capsule.setMinimumHeight(a.dp(46))" in grid and "nameTv.setSingleLine(false)" in grid
assert "tvLabelsFit(available, titleView, candidate, chevron)" in settings
assert "heading.getMeasuredHeight()" in settings
assert "info.setChecked(toggleSwitch.isChecked())" in settings
assert "int target = moveTarget(keyCode, idx, state[0].size())" in nav
assert "if (target != idx)" in nav and "if (!focusTarget.requestFocus())" in nav
fixture = """
class View {
    static final int VISIBLE=0, FOCUS_FORWARD=2;
    static ArrayList<Runnable> queue=new ArrayList<>();
    final Window window;
    final String tag;
    boolean attached=true, enabled=true, shown=true, focusable=true, accept=true;
    int requests;
    View(Window w,String key) { window=w; tag=key; }
    View getRootView() { return window.decor; }
    Object getTag() { return tag; }
    boolean isShown() { return shown; }
    boolean isEnabled() { return enabled; }
    boolean isAttachedToWindow() { return attached; }
    int getVisibility() { return shown ? VISIBLE : 8; }
    boolean isFocusable() { return focusable; }
    boolean hasFocus() { return window.focus==this; }
    boolean requestFocus() {
        requests++;
        if (!accept || !attached || !enabled || !shown || !focusable) return false;
        window.focus=this;
        return true;
    }
    void post(Runnable r) { queue.add(r); }
    void addFocusables(ArrayList<View> out,int direction) {
        if (focusable && shown) out.add(this);
    }
    static void drain() {
        while (!queue.isEmpty()) queue.remove(0).run();
    }
}
class ViewGroup extends View {
    final ArrayList<View> children=new ArrayList<>();
    ViewGroup(Window w) { super(w,"root"); focusable=false; }
    int getChildCount() { return children.size(); }
    View getChildAt(int i) { return children.get(i); }
    void addFocusables(ArrayList<View> out,int direction) {
        for (View v:children) v.addFocusables(out,direction);
    }
}
class Window {
    View focus;
    ViewGroup decor=new ViewGroup(this);
    View getDecorView() { return decor; }
    View add(String key) { View v=new View(this,key); decor.children.add(v); return v; }
}
class Dialog {
    final Window window=new Window();
    boolean showing=true;
    Window getWindow() { return window; }
    boolean isShowing() { return showing; }
    View getCurrentFocus() { return window.focus; }
}
class MainActivity extends Dialog {
    int generation;
    View root=window.decor;
    boolean finishing;
    MainActivity ui=this;
    boolean isFinishing() { return finishing; }
    boolean isDestroyed() { return false; }
    void post(Runnable r) { View.queue.add(r); }
    void postDelayed(Runnable r,long ms) { post(r); }
    static View findVisibleFocusableByTag(View root,String key) {
        for (View v:((ViewGroup)root).children)
            if (v.attached && v.enabled && v.focusable && v.shown && key.equals(v.tag)) return v;
        return null;
    }
}
class FocusChecks {
    static class KeyEvent {
        static final int KEYCODE_DPAD_UP=19, KEYCODE_DPAD_DOWN=20,
                KEYCODE_DPAD_LEFT=21, KEYCODE_DPAD_RIGHT=22;
    }
    static class TvHomeSections {
        static class SectionSpec {
            String title;
            SectionSpec(String s) { title=s; }
        }
    }
    static class TextView {
        String text="";
        float glyph;
        int pad;
        TextView(float em,int padding) { glyph=em; pad=padding; }
        int getCompoundPaddingLeft() { return pad; }
        int getCompoundPaddingRight() { return pad; }
        void setText(String s) { text=s; }
        String getText() { return text; }
        TextView getPaint() { return this; }
        float measureText(String s) { return glyph*s.length(); }
    }
    float density;
    int dp(int d) { return Math.round(d*density); }
    int columns(int width,float density,float scale) {
        this.density=density;
        FocusChecks a=this;
        int inner=width-2*Math.min(dp(48),width/18);
        int pane=inner-Math.min(dp(274),inner*31/100)-Math.min(dp(22),inner/32);
        int available=pane-2*dp(14)-dp(8)-dp(16)-2*dp(18);
        TextView probe=new TextView(14*density*scale,0);
        var specs=java.util.List.of(new TvHomeSections.SectionSpec("近期热剧"),
                new TvHomeSections.SectionSpec("顶部海报推荐"));
""" + cols + """
        return cols;
    }
""" + method(settings, "private static boolean tvLabelsFit(") + method(nav, "static int moveTarget(") + """
    static int count;
    static void check(boolean ok,String name) {
        if (!ok) throw new AssertionError(name);
        count++;
    }
    static TvDialogFocusCoordinator.Token register(MainActivity a, Dialog d) {
        return TvDialogFocusCoordinator.captureAndRegister(a,d,null,null);
    }
    static void close(MainActivity a,Dialog d,TvDialogFocusCoordinator.Token token) {
        d.showing=false;
        TvDialogFocusCoordinator.onDismiss(a,d,token,false);
    }
    public static void main(String[] args) {
        MainActivity a=new MainActivity();
        View start=a.window.add("setting"), next=a.window.add("neighbour");
        start.requestFocus();
        Dialog parent=new Dialog();
        var outer=register(a,parent);
        View first=parent.window.add("first"), edit=parent.window.add("edit");
        TvDialogFocusCoordinator.ensureDialogInitialFocus(parent,first);
        check(first.hasFocus(),"preferred on open");
        edit.requestFocus();
        View.drain();
        check(edit.hasFocus(),"remote moved before first posted frame");
        for (int mode=0;mode<3;mode++) {
            parent.window.focus=null;
            first.enabled=mode!=0; first.accept=mode!=1; first.attached=mode!=2;
            TvDialogFocusCoordinator.ensureDialogInitialFocus(parent,first);
            View.drain();
            check(edit.hasFocus(),"disabled, refusing or detached first item "+mode);
            first.enabled=first.accept=first.attached=true;
        }
        Dialog child=new Dialog();
        var inner=register(a,child);
        parent.window.focus=null;
        close(a,child,inner);
        check(edit.hasFocus(),"restore parent before next key");
        first.requestFocus();
        View.drain();
        check(first.hasFocus(),"remote moved after child closed");
        first.attached=false;
        parent.window.focus=null;
        View replacement=parent.window.add("first");
        Dialog second=new Dialog();
        replacement.requestFocus();
        var secondToken=register(a,second);
        replacement.attached=false;
        parent.window.focus=null;
        close(a,second,secondToken);
        View late=parent.window.add("first");
        View.drain();
        check(late.hasFocus(),"late tag on rebuilt parent");
        Dialog third=new Dialog();
        var thirdToken=register(a,third);
        close(a,third,thirdToken);
        Dialog fourth=new Dialog();
        var fourthToken=register(a,fourth);
        parent.window.focus=null;
        View.drain();
        check(parent.window.focus==null,"new child protects parent");
        close(a,fourth,fourthToken);
        View.drain();
        close(a,parent,outer);
        next.requestFocus();
        View.drain();
        check(next.hasFocus(),"remote moved after return to settings");
        Dialog last=new Dialog();
        var lastToken=register(a,last);
        a.generation++; a.window.focus=null;
        close(a,last,lastToken);
        View.drain();
        check(a.window.focus==null,"new screen does not inherit focus");
        Dialog p=new Dialog();
        var pToken=register(a,p);
        p.window.add("setting").requestFocus();
        Dialog c=new Dialog();
        var cToken=register(a,c);
        close(a,p,pToken);
        cToken.parentDialogRef.clear();
        cToken.originViewRef.clear();
        close(a,c,cToken);
        View.drain();
        check(a.window.focus==null,"lost parent must not match activity tag");
        Dialog cached=new Dialog();
        start.requestFocus();
        var cachedToken=register(a,cached);
        close(a,cached,cachedToken);
        cached.showing=true;
        var freshToken=register(a,cached);
        a.window.focus=null;
        View.drain();
        check(a.window.focus==null,"same dialog reopened before repair");
        close(a,cached,freshToken);
        View.drain();
        check(start.hasFocus(),"new token still restores origin");
        FocusChecks layout=new FocusChecks();
        check(layout.columns(960,1.5f,1.5f)==1,"640dp with large text");
        check(layout.columns(1920,1.5f,1f)==2,"wide display");
        check(layout.columns(1280,2f,1f)==1,"narrow display at normal type size");
        TextView title=new TextView(16,0), value=new TextView(14,9);
        title.setText("账号与设备"); value.setText("网站线路、登录设备与设置冲突");
        int exact=5*16+value.getText().length()*14+18;
        check(tvLabelsFit(exact,title,value),"exact width");
        check(!tvLabelsFit(exact-1,title,value),"one pixel short");
        for (int i=0;i<10;i++) {
            check(moveTarget(19,i,10)==Math.max(i-1,0),"up");
            check(moveTarget(20,i,10)==Math.min(i+1,9),"down");
            check(moveTarget(21,i,10)==Math.max(i-1,0),"left");
            check(moveTarget(22,i,10)==Math.min(i+1,9),"right");
            check(moveTarget(23,i,10)==-1 && moveTarget(4,i,10)==-1,"select or back");
        }
        System.out.println("PASS TV dialog focus, layout and D-pad boundaries ("+count+")");
    }
}
"""
jdk = resolve_jdk_bin()
with tempfile.TemporaryDirectory(prefix="ct71-focus-") as tmp:
    path = Path(tmp) / "FocusChecks.java"
    path.write_text(coordinator + fixture, encoding="utf-8")
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", path], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, "FocusChecks"], check=True)
