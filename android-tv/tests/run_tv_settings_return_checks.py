'''CT-64. Exercise the real pane switch and refocus code with synthetic viewport geometry.'''
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
settings = (src / "SettingsScreen.java").read_text("utf-8")
scroll = (src / "TvScrollView.java").read_text("utf-8")


def method(source, signature):
    start = source.index("    " + signature)
    return source[start:source.index("\n    }", start) + 6]


assert "scroller.keepVisibleOnRefocus = true" in settings
assert "activeCat == tvActiveCategoryButton" in settings
assert "tvActiveScroll.rememberRestoredRow(a.current.focus)" in settings
assert "registerTvGridControl(row, capsule)" in settings
assert "registerTvGridControl(gridRow, swatch)" in settings
assert "registerTvGridControl(modeRow, pill)" in settings
assert "registerTvGridControl(strengthRow, sb)" in settings
assert "registerTvRightControl(customBtn)" in settings
assert "openTvCategoryById(catId, null, direct)" in settings

# The real reading-mode margin must remain effective for partially visible rows.
harness = '''
import java.util.*;

class ReturnChecks {
    static int checks;
    static void check(boolean ok) { checks++; if (!ok) throw new AssertionError(checks); }
    static class Rect {
        int top, bottom;
        void set(int l,int t,int r,int b) { top=t; bottom=b; }
        int height() { return bottom-top; }
    }
    static class View {
        static final int NO_ID=-1, VISIBLE=0, INVISIBLE=4;
        int id, top, height=96, requests;
        TvScrollView owner;
        int getId() { return id; }
        int getWidth() { return 300; }
        int getHeight() { return height; }
        void requestFocus() { requests++; owner.requestChildFocus(this,this); }
    }
    static class Parent { void requestChildFocus(View child,View focused) {} }
    static class TvScrollView extends Parent {
        final Activity a=new Activity();
        final Rect tempRect=new Rect();
        boolean keepVisibleOnRefocus=true, readingMode=true, focusing, focusable;
        Object motion;
        int lastRowId=View.NO_ID, scroll, height=880, goal, visibility;
        static class Frame { void follow(View focused) {} }
        Frame focusFrame;
        View restored;
        View findViewWithTag(String tag) { return "setting-aspect".equals(tag) ? restored : null; }
        void setFocusable(boolean f) { focusable=f; }
        void setAlpha(float a) {}
        void setVisibility(int v) { visibility=v; }
        void setDescendantFocusability(int mode) {}
        void cancelMotion() { motion=null; }
        void scrollTo(int x,int y) { scroll=y; }
        int getScrollY() { return scroll; }
        int getHeight() { return height; }
        void offsetDescendantRectToMyCoords(View v,Rect r) { r.top+=v.top; r.bottom+=v.top; }
        void reveal(View v) {
            tempRect.set(0,0,v.getWidth(),v.getHeight());
            offsetDescendantRectToMyCoords(v,tempRect);
            reveal(tempRect);
        }
        void moveTo(int y) { scroll=Math.max(0,y); }
        int limit() { return 5000; }
''' + "\n".join(method(scroll, key) for key in (
    "void rememberRestoredRow(", "static boolean keepRowPosition(", "public void requestChildFocus(",
    "void reveal(Rect area)", "static int computeCenteredRevealTarget(",
)) + '''
    }
    static class Activity {
        TvScrollView scroll;
        Object body;
        Activity prefs;
        boolean isFinishing() { return false; }
        int dp(int dp) { return dp * 2; }
        Activity edit() { return this; }
        Activity putString(String k,String v) { return this; }
        void apply() {}
    }
    static class Prefs { static final String TV_SETTINGS_LAST_CATEGORY="category"; }
    static class TvSettingsRegistry {
        String id;
        static TvSettingsRegistry specAt(int index) { return new TvSettingsRegistry(); }
    }
    static final int TV_CAT_COUNT=9, TV_CAT_ACCOUNT=0;
    final Object tvRightHost=new Object();
    Activity a=new Activity();
    int tvSelectedCategory=1;
    boolean tvDirectEntryMode;
    View tvActiveCategoryButton;
    List<View> tvCategoryViews=new ArrayList<>();
    Object[] tvCategoryPanes=new Object[9];
    List<Runnable> tvCategoryRefreshers=new ArrayList<>();
    TvScrollView[] panes=new TvScrollView[9];
    TvScrollView tvActiveScroll,tvRailScroll;
    TvScrollView ensureTvCategoryScroll(int i,boolean active) { return panes[i]; }
    void syncTvCategoryRightFocusLink(int i) {}
    void updateTvCategoryRenderBinding(int i) {}
    View aspect=new View();
    View resolveTargetRightControl(int i) { return i==1 ? aspect : null; }
''' + method(settings, "private void switchTvCategoryInPlace(").replace(
    "android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS", "1").replace(
    "android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS", "2") + '''
    void run() {
        for (int i=0;i<9;i++) { panes[i]=new TvScrollView(); tvCategoryViews.add(new View()); }
        TvScrollView pane=tvActiveScroll=panes[1];
        aspect.owner=pane; aspect.id=10; aspect.top=1232;
        aspect.requestFocus();
        // Synthetic screen origin 128, content centre 1280, scroll 480 => screen y=928.
        pane.scroll=480;
        panes[2].scroll=170;
        for (int i=0;i<3;i++) {
            switchTvCategoryInPlace(2,false);
            check(pane.visibility==View.INVISIBLE && !pane.focusable && panes[2].scroll==170);
            switchTvCategoryInPlace(1,false);
            check(a.scroll==pane && pane.focusable && pane.scroll==480 && aspect.requests==i+1);
            switchTvCategoryInPlace(1,true);
            check(128+aspect.top+aspect.height/2-pane.scroll==928 && aspect.requests==i+2);
        }
        pane.height=710;
        aspect.requestFocus();
        check(pane.scroll>480 && aspect.top+aspect.height<=pane.scroll+pane.height);
        pane.scroll=aspect.top+1;
        aspect.requestFocus();
        check(pane.scroll<aspect.top);
        pane.height=880; pane.scroll=480; aspect.id++;
        aspect.requestFocus();
        check(pane.scroll>480);
        pane.keepVisibleOnRefocus=false; pane.scroll=480;
        aspect.requestFocus();
        check(pane.scroll>480);
        // Back/refresh rebuilds the rows with fresh IDs. Restore offset, then focus.
        TvScrollView rebuilt = new TvScrollView();
        aspect.id++;
        aspect.owner=rebuilt;
        rebuilt.restored=aspect;
        rebuilt.rememberRestoredRow("setting-aspect");
        rebuilt.scrollTo(0,480);
        aspect.requestFocus();
        check(rebuilt.scroll==480);
        rebuilt.height=710;
        aspect.requestFocus();
        check(rebuilt.scroll>480 && aspect.top+aspect.height<=rebuilt.scroll+rebuilt.height);
        rebuilt.height=880;
        rebuilt.rememberRestoredRow("missing");
        rebuilt.scrollTo(0,480);
        aspect.requestFocus();
        check(rebuilt.scroll>480);
        check(!TvScrollView.keepRowPosition(-1,-1,10,20,0,40));
        check(!TvScrollView.keepRowPosition(10,10,0,0,0,40));
        System.out.println("PASS TV settings pane return, visible centre 928 and fallback ("+checks+")");
    }
    public static void main(String[] args) { new ReturnChecks().run(); }
}
'''
jdk = resolve_jdk_bin()
with tempfile.TemporaryDirectory(prefix="ct64-tv-") as tmp:
    file = Path(tmp) / "ReturnChecks.java"
    file.write_text(harness, encoding="utf-8")
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", file], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, "ReturnChecks"], check=True)
