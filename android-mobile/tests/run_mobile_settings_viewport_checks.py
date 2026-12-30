"""CT-71. Execute the settings return paths and layout policies without Android or a device."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

root = Path(__file__).resolve().parents[2]
src = root / "android-mobile/src/main/java/com/cloud/movie"


def source(name):
    return (src / (name + ".java")).read_text("utf-8")


def block(code, signature):
    start = code.index("    " + signature)
    return code[start:code.index("\n    }", start) + 6]


shell = source("MobileRootShell")
settings = source("MobileSettingsScreen")
groups = source("MobileSectionGroup")
theme = source("MobileTheme")
sheet = source("MobileBottomSheet")
catalog = block(source("CatalogScreen"), "private static void addMobileHeader(")
search = source("MobileSearchPage")
chrome = source("MobileEditorialChrome")
library = source("MobileLibraryPage")
assert "controlsViewport.addView(controls" in search and "controls.addView(statusRow," in search
assert "controlsHeightLimit(MeasureSpec.getSize(h),bottomPad,a.dp(48))" in "".join(search.split())
assert "if (narrowToolbar) modeRow.addView(pasteChip, pLp)" in search
assert "toolbarWidth < a.dp(304)" in search and "int goPad = narrowToolbar ? 0 : a.dp(12)" in search
assert "MeasureSpec.getSize(w) < a.dp(160)" in groups and "tight ? 6 : 12" in groups
assert search.count("onlySelChip.setSelected(onlySelected[0])")==2
# Synthetic toolbar interior in dp. Approximate two CJK glyphs by two em widths.
# In the original overlay a 240dp screen at 2x left no editable pixels with Clear visible.
assert 212-(38+8)-(40+8)-(54+32+8)-(12+17+9+8+24+6) < 0
for width in (212, 232, 292, 303, 304, 305, 384, 600, 1080):
    for classic in (False, True):
        for text in (27, 41, 54):
            narrow = width < 304
            bar = width - (0 if classic else 52) - (0 if narrow else 56)
            bar -= max(48, text + (0 if narrow else 24)) + (4 if narrow else 8)
            assert bar - (6 if bar < 160 else 38) - 48 >= 48, (width, classic, text)
assert "if (!narrowToolbar) searchRow.addView(pasteChip, pLp)" in search
assert "exactPill.setSelected(exact)" in search and "fuzzyPill.setSelected(!exact)" in search
assert "sp.iconId == 0 ? 2f : 8.5f" in chrome and "label.getLayoutParams().width = cell" in chrome
assert "tabCellWidth(available, a.dp(48), a.dp(12), labelWidths)" in chrome
assert "seg.setMinimumWidth(a.dp(48))" in chrome and "tv.setSelected(sel)" in chrome
assert "capsule.addView(seg, new LinearLayout.LayoutParams(-2, a.dp(48)))" in chrome
assert "pill.setMinimumHeight(a.dp(48))" in library and "chip.setSelected(sel)" in library

assert 'backBtn.setContentDescription("返回")' in catalog
assert 'searchBtn.setContentDescription("搜索")' in catalog
assert catalog.count("LayoutParams(a.dp(48), a.dp(48))") == 2
assert settings.count("LayoutParams(a.dp(48), a.dp(48))") >= 2
assert "shell.settingsQuery = s == null" in settings and "searchInput.setText(shell.settingsQuery)" in settings
assert "shell.settingsQuery = a.mobileShell.settingsQuery" in shell
assert "settingsQuery = \"\";" in block(shell, "void switchTab(int index, boolean")
assert "slot.setSelected(i == current[0])" in groups and "slot.setContentDescription(" in groups
assert "bar.addView(clearBtn, clp)" in groups and "clp = new LinearLayout.LayoutParams(a.dp(48), -1)" in groups
assert sheet.count("header.addView(closeBtn, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)))") == 2
assert "captions.addView(titleCol" in sheet and "headerHeightLimit(MeasureSpec.getSize(h)" in sheet
assert "MobileTheme.readableText(button.getCurrentTextColor(), fill)" in sheet
assert "MobileTheme.readableText(p.accent, p.bgSheet)" in sheet
assert "MobileTheme.readableText(p.textSecondary, p.bgSubtle)" in groups
assert sheet.count("setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)") == 6

# Use the real pre-draw clamp, including its one-shot listener and detached-page guard.
fixture = """
import java.util.*;
import com.pilipala.glass.GlassworkMaterial;

class View {
    int y, height, width, left, top, right, bottom;
    static class MeasureSpec {
        static final int EXACTLY=1<<30, AT_MOST=2<<30;
        static int getSize(int spec) { return spec & 0x3fffffff; }
        static int getMode(int spec) { return spec & 0xc0000000; }
        static int makeMeasureSpec(int size,int mode) { return size | mode; }
    }
    static int resolveSize(int size,int spec) {
        if (MeasureSpec.getMode(spec)==MeasureSpec.EXACTLY) return MeasureSpec.getSize(spec);
        if (MeasureSpec.getMode(spec)==MeasureSpec.AT_MOST) return Math.min(size,MeasureSpec.getSize(spec));
        return size;
    }
    int getMeasuredWidth() { return width; }
    void measure(int w,int h) { onMeasure(w,h); }
    protected void onMeasure(int w,int h) { setMeasuredDimension(MeasureSpec.getSize(w),MeasureSpec.getSize(h)); }
    void setMeasuredDimension(int w,int h) { width=w; height=h; }
    void layout(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; onLayout(true,l,t,r,b); }
    protected void onLayout(boolean changed,int l,int t,int r,int b) {}
    boolean attached=true;
    int getHeight() { return height; }
    int getScrollY() { return y; }
}
class ViewGroup extends View {
    View child;
    View[] slots;
    int pt,pb;
    ViewGroup() {}
    ViewGroup(MainActivity a) {}
    void setPadding(int l,int t,int r,int b) { pt=t; pb=b; }
    int getPaddingTop() { return pt; }
    int getPaddingBottom() { return pb; }
    int getChildCount() { return slots==null ? (child==null ? 0 : 1) : slots.length; }
    View getChildAt(int i) { return slots==null ? child : slots[i]; }
}
class LinearLayout extends ViewGroup { void post(Runnable r) { r.run(); } }
class ViewTreeObserver {
    interface OnPreDrawListener { boolean onPreDraw(); }
    OnPreDrawListener listener;
    boolean isAlive() { return true; }
    void addOnPreDrawListener(OnPreDrawListener l) { listener=l; }
    void removeOnPreDrawListener(OnPreDrawListener l) { if (l==listener) listener=null; }
}
class ScrollView extends ViewGroup {
    ViewTreeObserver observer=new ViewTreeObserver();
    ViewTreeObserver getViewTreeObserver() { return observer; }
    void scrollTo(int x,int y) { this.y=y; }
}
class UiCompat { static boolean isAttached(View v) { return v.attached; } }
class MainActivity {
    int pendingSettingsScrollY=-1;
    float density=1;
    int dp(int n) { return Math.round(n*density); }
}
class MobileAccountPage { static void open(MainActivity a) { throw new AssertionError(); } }
class MobileSettingsIndex { static int SUB_ACCOUNT=8; }
class MobileRootShell {
    static final int TAB_SETTINGS=4,TAB_HOME=0,TAB_SEARCH=1;
    static int activeTab=TAB_SETTINGS, settingsSubPage;
    static String settingsHighlightKey="";
    MainActivity a=new MainActivity();
    boolean classicChromeStyle;
    int lastRenderedTab=TAB_SETTINGS, settingsOverviewY=-1;
    LinearLayout contentContainer=new LinearLayout();
    View getActivePageContainer() { return contentContainer; }
    void switchTab(int index) { if (index!=TAB_SETTINGS) throw new AssertionError(); }
    boolean dismissQuickMenu(boolean animate) { return false; }
    void expandDock() {}
    void returnFromOverlayTab() { throw new AssertionError(); }
    void scrollActivePageToTop() { throw new AssertionError(); }
""" + "\n".join(block(shell, sig) for sig in (
    "private static int findFirstScrollY(", "private static int settingsScrollY(", "void rememberSettingsOverview(",
    "void returnToSettingsOverview(", "boolean handleBack(", "private void onDockTabTapped(",
)) + block(settings, "private static void openSubPage(") + block(
    settings, "private static void restorePendingScrollIfNeeded(").replace("android.view.", "") + """
    static int checks;
    static void check(boolean test,String message) {
        if (!test) throw new AssertionError(message);
        checks++;
    }
    void roundTrip(int path,int scroll,int max,boolean detached) {
        ScrollView overview=new ScrollView();
        overview.y=scroll; contentContainer.child=overview;
        ScrollView outgoing=new ScrollView();
        outgoing.y=915;
        // A classic navigation transition keeps the outgoing page behind the new one for 155ms.
        contentContainer.slots=classicChromeStyle ? new View[]{outgoing,overview} : null;
        openSubPage(this,3,path==0 ? "" : "ms-speed");
        check(a.pendingSettingsScrollY==-1 && settingsSubPage==3,"subpage starts fresh");
        ScrollView sub=new ScrollView();
        sub.y=915; contentContainer.child=sub;
        if (path==0) openSubPage(this,0,"");
        if (path==1) check(handleBack(),"back consumed");
        if (path==2) onDockTabTapped(TAB_SETTINGS);
        check(settingsHighlightKey.isEmpty() && settingsSubPage==0,"return target");
        ScrollView rebuilt=new ScrollView();
        rebuilt.height=320; rebuilt.attached=!detached;
        LinearLayout body=new LinearLayout(); body.height=320+max; rebuilt.child=body;
        restorePendingScrollIfNeeded(a,body,rebuilt);
        check(a.pendingSettingsScrollY==-1,"consumed before draw");
        rebuilt.observer.listener.onPreDraw();
        check(rebuilt.y==(detached ? 0 : Math.min(max,scroll)),"clamp to new viewport");
        check(rebuilt.observer.listener==null,"no second scroll");
    }
""" + block(groups, "static int swatchColumns(") + block(groups, "private static final class SwatchGrid") + block(
    search, "static int controlsHeightLimit(") + block(sheet, "static int headerHeightLimit(") + block(
    chrome, "static int tabCellWidth(") + """
    static void geometry() {
        for (int target : new int[]{48,72,96,144}) {
            MainActivity activity=new MainActivity();
            activity.density=target/48f;
            SwatchGrid grid=new SwatchGrid(activity);
            grid.slots=new View[]{new View(),new View(),new View(),new View(),new View(),new View()};
            for (int width : new int[]{target*2-1,target*2,target*3-1,target*3,target*5,target*6-1,target*6,1200,target*3}) {
                int cols=width>=6*target ? 6 : width>=3*target ? 3 : width>=2*target ? 2 : 1;
                grid.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0);
                grid.layout(0,0,width,grid.height);
                check(grid.height==2*activity.dp(6)+6/cols*target,"balanced rows");
                for (int i=0;i<6;i++) {
                    View slot=grid.slots[i];
                    check(slot.right-slot.left>=target && slot.bottom-slot.top==target,"hit size");
                    check(slot.top==activity.dp(6)+(i/cols)*target,"hit row");
                    check(slot.left==(i%cols==0 ? 0 : grid.slots[i-1].right),"no gap or overlap");
                    if (i%cols==cols-1) check(slot.right==width,"last pixel");
                }
            }
            // 240dp / 2x, Mine with two text-only actions. The old 13dp gaps and
            // padded actions left ~38dp for all six glyphs. Resize the same strip.
            int actions=2*activity.dp(46+4)+activity.dp(6)+1;
            float[] labels={activity.dp(56), activity.dp(56), activity.dp(70)};
            for (int panel : new int[]{212,292,600,212}) {
                int free=activity.dp(panel)-actions;
                int cell=tabCellWidth(free,target,activity.dp(12),labels);
                check(3*cell<=free && cell>=Math.min(target,free/3),"three tab targets");
                check(cell-activity.dp(4)-1>=activity.dp(30),"title space at 2x");
                if (panel==600) check(cell==activity.dp(82),"restore natural tabs");
            }
            for (int dock : new int[]{0,activity.dp(74),activity.dp(106)}) {
                for (int usable : new int[]{2*target,3*target,6*target,12*target}) {
                    int header=controlsHeightLimit(dock+usable,dock,target);
                    check(header>=target && header<=usable-Math.min(3*target,usable/2),"results fit");
                }
            }
            for (int room : new int[]{120,144,180,240,360,640}) {
                // Height left after IME and top inset, ordinary sheet with an action and subtitle.
                int chrome=room<180 ? 4+4+4+4 : 16+10+16+14+16;
                int budget=(room-chrome)*target/48;
                for (int scaledHeader : new int[]{48,82,120,164}) {
                    int header=Math.min(scaledHeader*target/48,headerHeightLimit(budget,target));
                    check(header>=target && budget-header>=target,"header and body remain reachable");
                }
            }
        }
    }
""" + theme[theme.index("    static final int[] ACCENT_COLORS"):theme.index("    private static final int UI_MODE")] + "\n".join(
    block(theme, sig) for sig in ("static final class Palette", "static int withAlpha(",
    "static int blend(", "static int readableText(", "static int computeAccentOnFill(")) + """
    static double worst=100, oldWorst=100;
    static void contrast(int ink,int surface) {
        int color=readableText(ink,surface);
        double before=GlassworkMaterial.contrast(ink,surface);
        double after=GlassworkMaterial.contrast(color,surface);
        oldWorst=Math.min(before,oldWorst); worst=Math.min(after,worst);
        check(after>=4.5 && (before<4.5 || ink==color),"contrast, preserving readable ink");
    }
    public static void main(String[] args) {
        MobileRootShell shell=new MobileRootShell();
        for (int path=0;path<3;path++) {
            shell.classicChromeStyle=path==2;
            shell.roundTrip(path,450,640,false);
            shell.roundTrip(path,450,170,false);
            shell.roundTrip(path,0,0,false);
            shell.roundTrip(path,220,400,true);
        }
        geometry();
        for (int accent : ACCENT_COLORS) for (boolean night : new boolean[]{false,true}) {
            Palette p=new Palette(night,accent);
            contrast(p.accentOnFill,p.accent);
            contrast(0xffffffff,p.danger);
            contrast(p.accent,p.bgSheet);
            contrast(p.textSecondary,p.bgSubtle);
            contrast(p.accent,p.bgCard);
            contrast(p.accent,p.bgCanvas);
            contrast(p.accent,blend(p.bgCanvas,p.accent,(p.pillSelectedFill>>>24)/255f));
        }
        System.out.printf(Locale.ROOT,"PASS settings return, viewport and color (%d), min %.3f -> %.3f%n",
                checks,oldWorst,worst);
    }
}
"""
jdk = resolve_jdk_bin()
with tempfile.TemporaryDirectory(prefix="ct71-mobile-") as tmp:
    java = Path(tmp) / "MobileRootShell.java"
    java.write_text(fixture, encoding="utf-8")
    material = root / "shared/java/com/pilipala/glass/GlassworkMaterial.java"
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-d", tmp, material, java], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, "MobileRootShell"], check=True)
