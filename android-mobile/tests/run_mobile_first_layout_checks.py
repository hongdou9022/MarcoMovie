"""CT-85. Run the first-screen layout builders on recording views, with no network or device."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie"
BASE = "60587fa9fad05352db1307a186cf1fc9cf3661af"


def between(s, start, end):
    pos = s.index(start)
    return s[pos:s.index(end, pos)]


def method(s, signature):
    return between(s, signature, "\n    }") + "\n    }"


def check(base):
    def source(name):
        path = SRC / (name + ".java")
        if base:
            return subprocess.check_output(
                ["git", "show", f"{BASE}:{path.relative_to(ROOT).as_posix()}"], cwd=ROOT
            ).decode("utf-8")
        return path.read_text("utf-8")

    home = source("MobileHomePage")
    shelf = source("MobileCuratedSection")
    shell = source("MobileRootShell")
    intro = source("OnboardingScreen")
    pill = source("MobileDynamicPill")
    chrome = source("MobileEditorialChrome")
    inline = source("MobileInlinePlayer")
    main = source("MainActivity")
    assert "renderCuratedDiscoveryHome(shell, container)" in home
    assert "MobileCuratedSection.renderInto(" in method(home, "private static void renderCuratedDiscoveryHome(")
    assert "mosaicHsv.addView(mosaicRow)" in shelf
    assert "root.addView(screen, new FrameLayout.LayoutParams(-1, -1))" in main
    assert "a.setContentView(shellRoot)" in shell
    assert "new FrameLayout.LayoutParams(-1, stageH, Gravity.BOTTOM)" in inline
    watch = source("MobileWatchPage")
    assert "a.inlinePlayer.rebindHostSlot(slot,width,mediaHeight,inset)" in watch
    # Only UI construction and geometry. Click handlers never execute. Use the same
    # inputs for the original and current builders, including the pre-30 insets branch.
    parts = {
        "BASE": str(base).lower(),
        "ROW": method(main, "LinearLayout row()"),
        "COLUMN": method(main, "LinearLayout vertical()"),
        "MOSAIC": method(shelf, "private static void addMosaicCard("),
        "SHELF": between(shelf, "int baseMosaicActualWDp =", "firstRendered = false;"),
        "TRIM": method(shelf, "private static void trimLastChildRightMargin("),
        "RAIL": between(shell, "LinearLayout mainRow = a.row();", "shellRoot.addView(mainRow")
                + between(shell, "contentContainer = new FrameLayout(a);\n                if (rightRail)", "statusBarVeil ="),
        "BARS": "" if base else method(source("UiCompat"), "static Rect systemBarInsets("),
        "APPLY": between(shell, "if (insets != null) {", "if (horizontalInsetsChanged &&") + "}}",
        "PILL": between(pill, "hostStage = new FrameLayout(a)", "hostStage.setTag")
                + between(pill, "pillBody = a.row()", "pillBody.setTag")
                + between(pill, "int availW =" if base else "hostStage.addView(", "hostStage.addOnAttach"),
        "INTRO": between(intro, "this.rootCol = new LinearLayout(context);", "this.skipBtn =")
                 + between(intro, "rootCol.addView(topBar,", "this.copyCol ="),
        "ACTIONS": "" if base else method(intro, "private static final class ActionRow "),
        "BOTTOM": between(intro, "LinearLayout bottomRow =", "// Subtle horizontal swipe"),
        # Bind the actual chip widths. A weight on a zero-width chip cannot expand it
        # once the utility row switches to vertical orientation.
        "CHIPS": ("util.addView(new TextView(ctx)); util.addView(new TextView(ctx));" if base else
                  "\n".join(line.strip() for line in intro.splitlines()
                            if line.strip().startswith(("utilRow.addView(impChip,", "utilRow.addView(rmChip,")))),
        "UTIL": between(intro, "LinearLayout utilRow =", "LinearLayout.LayoutParams uLp"),
        "CHANGE": method(shell, "static boolean shouldRelayoutForResize("),
        "RESIZE": between(shell, "final boolean builtPortrait =", "ambientCanvas = new AmbientCanvasView"),
        "REBUILD": "" if base else method(shell, "private void rebuildAfterResize()"),
        "BRAND": between(chrome, "FrameLayout trigger = new FrameLayout(a)", "trigger.setTag"),
        "CELL": method(chrome, "static int tabCellWidth("),
        "HEIGHT": method(shell, "int getTopDockClearancePx(")
                  + method(shell, "int getPersistentTopBarHeightPx("),
        "LIVE": between(source("MobileLivePage"), "page.setPadding(\n                0,\n                classicStyle",
                        "if (classicStyle) {"),
        "WATCH": between(watch, "int inset=a.statusBarHeight();", "ViewGroup.LayoutParams lp=stage"),
        "REBIND": between(inline, "if (targetHeightPx > 0) {", "container.setLayoutParams(slotLp);"),
        "VIDEO": method(inline, "private int videoHeight("),
    }
    code = FIXTURE
    for key, value in parts.items():
        code = code.replace("@" + key + "@", value)
    code = code.replace("android.graphics.Insets", "Rect").replace("android.view.DisplayCutout", "Rect")
    code = code.replace("MobileRootShell.this", "Shell.this")
    out = ROOT / "android-mobile/build"
    out.mkdir(exist_ok=True)
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(dir=out, prefix="ct85-") as tmp:
        probe = Path(tmp) / "LayoutProbe.java"
        probe.write_text(code, "utf-8")
        policy = Path(tmp) / "MobileLargeScreenPolicy.java"
        policy.write_text(source("MobileLargeScreenPolicy"), "utf-8")
        subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "--release", "8",
                        "-d", tmp, probe, policy], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-ea", "-cp", tmp, "com.cloud.movie.LayoutProbe"], check=True)


FIXTURE = r"""
package com.cloud.movie;
import java.util.*;

class LayoutProbe {
    static final boolean base = @BASE@;
    static class View {
        static final int GONE=8,VISIBLE=0;
        static class MeasureSpec {
            static final int AT_MOST=1<<31;
            static int getSize(int spec){return spec&0x3fffffff;}
            static int getMode(int spec){return spec&0xc0000000;}
            static int makeMeasureSpec(int size,int mode){return size|mode;}
        }
        static class LayoutParams {
            int width, height, leftMargin, rightMargin, topMargin, bottomMargin;
            float weight;
            LayoutParams(int w,int h) { width=w; height=h; }
            LayoutParams(int w,int h,float weight) { this(w,h); this.weight=weight; }
            LayoutParams(int w,int h,int gravity) { this(w,h); }
        }
        final List<View> children=new ArrayList<>();
        LayoutParams lp;
        int left,top,right,bottom,minHeight,visibility,changes;
        interface OnAttachStateChangeListener {
            void onViewAttachedToWindow(View v);
            void onViewDetachedFromWindow(View v);
        }
        interface LayoutListener {void resize(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob);}
        View parent;
        LayoutListener layout;
        OnAttachStateChangeListener detach;
        void addOnLayoutChangeListener(LayoutListener l){layout=l;}
        void addOnAttachStateChangeListener(OnAttachStateChangeListener l){assert detach==null;detach=l;}
        void removeOnAttachStateChangeListener(OnAttachStateChangeListener l){assert l==detach;detach=null;}
        View getParent(){return parent;}
        java.util.function.BiFunction<View,WindowInsets,WindowInsets> listener;
        void setOnApplyWindowInsetsListener(java.util.function.BiFunction<View,WindowInsets,WindowInsets> f){listener=f;}
        void requestApplyInsets(){}
        protected void onAttachedToWindow(){}
        int maxWidth;
        protected void onMeasure(int w,int h){maxWidth=MeasureSpec.getSize(w);}
        int getPaddingLeft(){return left;}
        int getPaddingTop(){return top;}
        int getPaddingRight(){return right;}
        int getPaddingBottom(){return bottom;}
        int getVisibility(){return visibility;}
        int getMinimumHeight(){return minHeight;}
        void setMinimumHeight(int h){minHeight=h; changes++;}
        void setLayoutParams(LayoutParams p){lp=p; changes++;}
        View(Object ctx) {}
        void addView(View v,LayoutParams p) { children.add(v); v.lp=p; }
        void addView(View v) { addView(v,new LayoutParams(-2,-2)); }
        int getChildCount() { return children.size(); }
        View getChildAt(int i) { return children.get(i); }
        LayoutParams getLayoutParams() { return lp; }
        void setPadding(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
        void setClipToOutline(boolean enabled) {}
        void setClipToPadding(boolean enabled) {}
        void setClipChildren(boolean enabled) {}
        void setGravity(int gravity) {}
        void setBackground(Object bg) {}
        void setOnClickListener(java.util.function.Consumer<View> callback) {}
    }
    static class FrameLayout extends View { FrameLayout(Object a){super(a);} }
    static class ViewGroup extends View { ViewGroup(){super(null);} }
    static class ScrollView extends FrameLayout { ScrollView(Object a){super(a);} }
    static class HorizontalScrollView extends FrameLayout {
        HorizontalScrollView(Object a){super(a);}
        void setHorizontalScrollBarEnabled(boolean b){}
    }
    static class LinearLayout extends View {
        final static int HORIZONTAL=0, VERTICAL=1;
        boolean aligned=true;
        int orientation;
        LinearLayout(Object a){super(a);}
        void setOrientation(int i){orientation=i;}
        void setBaselineAligned(boolean b){aligned=b;}
    }
    static class MainActivity {
        @ROW@
        @COLUMN@
        int dp(float n){return Math.round(n);}
        int windowWidth(){return 320;}
        int windowHeight(){return 640;}
        int statusBarHeight(){return status;}
        int navigationBarHeight(){return 48;}
        int status=34;
        Object inlinePlayer=new Object();
        FrameLayout root;
        View activeOnboarding;
        MainActivity current=this,ui=this;
        int usableWidth,usableHeight,shows;
        boolean home=true,foreground=true;
        boolean isInPipModeSafe(){return false;}
        boolean isFinishing(){return false;}
        boolean isDestroyed(){return false;}
        boolean isStalePostPipBounds(int w,int h){return false;}
        ArrayDeque<Runnable> pending=new ArrayDeque<>();
        void post(Runnable r){pending.add(r);}
        void drain(){while(!pending.isEmpty()) pending.remove().run();}
        GradientDrawable bg(int c,int r){return new GradientDrawable();}
        TextView text(String s,float sp,int color){return new TextView(this);}
    }
    static class GradientDrawable {
        static class Orientation {static int TOP_BOTTOM;}
        GradientDrawable(Object... args){}
        void setStroke(int w,int color){}
    }
    static class TextView extends View {
        TextView(Object a){super(a);}
        int textWidth;
        void setText(String s){}
        void setTextSize(int unit,float size){}
        void setMinHeight(int h){minHeight=h;}
        int getCompoundPaddingLeft(){return left;}
        int getCompoundPaddingRight(){return right;}
        String getText(){return "label";}
        TextView getPaint(){return this;}
        float measureText(String s){return textWidth;}
        void setMaxLines(int i){}
        void setSingleLine(boolean b){}
        void setEllipsize(int i){}
        void setTypeface(Object type,int style){}
    }
    static class ImageView extends View {
        static class ScaleType {static int CENTER_CROP;}
        ImageView(Object a){super(a);}
        void setScaleType(int t){}
    }
    static class Cms { static class Site {} static class Video {String title="sample";} }
    static class Gravity { static int TOP,BOTTOM,CENTER,CENTER_VERTICAL; }
    static class TextUtils { static class TruncateAt {static int END;} }
    static class Color {static int WHITE;}
    static class Typeface {static int BOLD;}
    static class MobileIcons {
        static int IC_CHEVRON_RIGHT;
        static class IconView extends View {IconView(){super(null);}}
        static IconView create(Object... args){return new IconView();}
    }
    static class ImageLoader {static void posterWithTitleFallback(Object... args){}}
    static class MobileTheme {
        static int hairlinePx(Object a){return 1;}
        static int withAlpha(int c,int alpha){return c;}
    }
    static class MobileMotion {static void bindPress(Object... args){}}
    static class UiCompat {
        static void setElevation(Object... args){}
        @BARS@
    }
    static class MobileCuratedWallScreen {
        static int STYLE_TETRIS_TUMBLE,STYLE_BLACK_HOLE_VORTEX;
        static void open(Object... args){throw new AssertionError();}
    }
    static class Spec {int accentColor;}
    @MOSAIC@
    @TRIM@
    static View build(MainActivity a, int stageWidthDp) {
        LinearLayout host=a.vertical();
        int padHDp=MobileLargeScreenPolicy.curatedHorizontalPaddingDp(stageWidthDp);
        int mosaicCardWDp=MobileLargeScreenPolicy.curatedMosaicCardWidthDp(stageWidthDp);
        boolean hasUserSources=false;
        Cms.Site curatedSite=new Cms.Site();
        Spec doubanSpec=new Spec(), rtSpec=doubanSpec, animeSpec=doubanSpec, marvelSpec=doubanSpec;
        List<Cms.Video> doubanItems=Collections.singletonList(new Cms.Video());
        List<Cms.Video> rtItems=doubanItems, animeItems=doubanItems, marvelItems=doubanItems, dcItems=doubanItems;
        @SHELF@
        return host.getChildAt(0);
    }
    static LinearLayout rail(MainActivity a, boolean rightRail) {
        FrameLayout railWrap=new FrameLayout(a), contentContainer;
        @RAIL@
        return mainRow;
    }
    // Count the API 24 measureHorizontal baseline probes, not TextView.onMeasure or time.
    // All weighted rows visited here receive an exact width. HorizontalScrollView's direct
    // child has fixed-width cards, so its unspecified width never triggers a probe.
    static int probes(View v) {
        int n=0;
        for(View c:v.children){
            if(v instanceof LinearLayout && ((LinearLayout)v).orientation==0 &&
                    ((LinearLayout)v).aligned && c.lp.width==0 && c.lp.weight>0) n++;
            n+=probes(c);
        }
        return n;
    }
    static class Build { static class VERSION {static int SDK_INT;} }
    static class Rect {
        int left, top, right, bottom;
        Rect(int l,int t,int r,int b){left=l;top=t;right=r;bottom=b;}
        int getSafeInsetLeft(){return left;}
        int getSafeInsetTop(){return top;}
        int getSafeInsetRight(){return right;}
        int getSafeInsetBottom(){return bottom;}
    }
    static class WindowInsets {
        static class Type {
            static int statusBars(){return 1;}
            static int navigationBars(){return 2;}
            static int displayCutout(){return 4;}
            static int systemBars(){return 3;}
        }
        Rect bars, cutout;
        WindowInsets(Rect b,Rect c){bars=b;cutout=c;}
        Rect getInsets(int mask){
            assert Build.VERSION.SDK_INT>=30;
            Rect c=(mask&4)==0 || cutout==null ? new Rect(0,0,0,0) : cutout;
            return new Rect(c.left,Math.max(c.top,(mask&1)==0?0:bars.top),
                    Math.max(c.right,(mask&2)==0?0:bars.right),Math.max(c.bottom,(mask&2)==0?0:bars.bottom));
        }
        Rect getDisplayCutout(){assert Build.VERSION.SDK_INT>=28;return cutout;}
        int getSystemWindowInsetLeft(){return bars.left;}
        int getSystemWindowInsetTop(){return bars.top;}
        int getSystemWindowInsetRight(){return bars.right;}
        int getSystemWindowInsetBottom(){return bars.bottom;}
    }
    static class Header extends View {
        int inset;
        Header(){super(null);}
        void updateTopInset(int i){inset=i;}
        int getBarHeightPx(){return inset+48;}
    }
    static class MobilePostureLayout {static class AdaptiveShellSpec {int topBarHeightDp=48;}}
    static class Shell {
        MainActivity a=new MainActivity();
        Header persistentTopBar=new Header();
        FrameLayout overlayPageHost=new FrameLayout(a), contentContainer=new FrameLayout(a);
        FrameLayout floatingDockWrap=new FrameLayout(a), statusBarVeil=null;
        int lastInsetTop,lastInsetBottom,lastInsetLeft,lastInsetRight,activeDockPosition,DOCK_POS_TOP=2;
        boolean classicChromeStyle,inSystemPip;
        Shell(){floatingDockWrap.lp=new View.LayoutParams(-1,64);}
        void apply(WindowInsets insets){ @APPLY@ }
        MobilePostureLayout.AdaptiveShellSpec currentAdaptiveSpec(){return new MobilePostureLayout.AdaptiveShellSpec();}
        @HEIGHT@
        int live(boolean classicStyle){
            Shell shell=this;
            classicChromeStyle=classicStyle;
            View page=new View(a);
            @LIVE@
            return page.top;
        }
        @VIDEO@
        int inline(int width,int height){
            boolean landscape,restoring=false;
            @WATCH@
            return rebind(width,mediaHeight,inset);
        }
        int rebind(int targetWidthPx,int targetHeightPx,int topInsetPx){
            boolean hasExplicitPostureBounds;
            View.LayoutParams slotLp=new View.LayoutParams(-1,-1),vLp=new View.LayoutParams(-1,-1);
            @REBIND@
            return slotLp.height-vLp.height;
        }
        FrameLayout shellRoot=new FrameLayout(a);
        boolean renderedPortrait=true;
        View waitingForIntro;
        int effectiveDockPositionForCurrentStyle(MainActivity a){return 0;}
        void show(MainActivity a){a.shows++; a.root=new FrameLayout(a);}
        @CHANGE@
        @REBUILD@
        void watch(){ @RESIZE@ }
        void rotate(boolean leave){
            a.root=shellRoot;
            watch();
            View intro=a.activeOnboarding=new View(a);
            intro.parent=shellRoot;
            for(int w:new int[]{720,640,540}){
                shellRoot.layout.resize(shellRoot,0,0,w,320,0,0,320,720);
                a.drain();
            }
            int during=a.shows;
            assert during==(base?1:0);
            assert (a.root==intro.parent)==!base;
            a.activeOnboarding=null;
            if(intro.detach!=null) intro.detach.onViewDetachedFromWindow(intro);
            if(leave) a.root=new FrameLayout(a);
            a.drain();
            assert intro.detach==null && a.shows==(leave&&!base?0:1);
            System.out.println("rotate: left home="+leave+", while attached="+during+", after="+(a.shows-during));
        }
    }
    static class Pill {
        int widthDp=320,dynamicPillMaxWidthDp=460;
        Pill adaptive=this;
        MainActivity a=new MainActivity();
        FrameLayout hostStage;
        LinearLayout pillBody;
        Pill(){int pillH=68; @PILL@ }
        int width(int safe){hostStage.onMeasure(safe,68);return pillBody.lp.width;}
    }
    static final int[] PRIMARY_SWIPE_TABS={0,1,2};
    @CELL@
    static int tabWidth(MainActivity a,int innerWidth){
        @BRAND@
        trigger.onMeasure(View.MeasureSpec.AT_MOST|innerWidth,36);
        // 1872x422 tablet wordmark at 30dp tall, plus 8dp start padding.
        int logo=Math.min(trigger.maxWidth,Math.round(1872*30f/422)+8);
        return tabCellWidth(innerWidth-logo,48,12,new float[]{35,28,28});
    }
    static class Context {}
    static class TypedValue {static int COMPLEX_UNIT_SP;}
    static class Intro extends FrameLayout {
        ScrollView viewport;
        LinearLayout rootCol,progressBarRow,util;
        FrameLayout stageHost;
        TextView prevBtn,nextBtn;
        boolean zh=true;
        Intro controller=this;
        boolean previousAct(){return false;}
        boolean nextAct(){return false;}
        void renderCurrentAct(int i){}
        void finishOnboarding(boolean b){}
        void bindPressScale(View v,float f){}
        int dp(float n){return Math.round(n);}
        @ACTIONS@
        Intro(Context context){
            super(context);
            int topInset=24,bottomInset=48;
            @INTRO@
            @BOTTOM@
            Context ctx=context;
            @UTIL@
            util=utilRow;
            TextView impChip = new TextView(ctx), rmChip = new TextView(ctx);
            @CHIPS@
        }
        void resize(WindowInsets insets,int w,int h){
            if(viewport!=null){
                assert viewport.listener.apply(viewport,insets)==insets;
                viewport.onMeasure(w,h);
            }
        }
    }
    static void windows(){
        Shell shell=new Shell();
        Intro intro=new Intro(new Context());
        Pill pill=new Pill();
        View header=shell.persistentTopBar, overlay=shell.overlayPageHost;
        WindowInsets empty=new WindowInsets(new Rect(0,0,0,0),null);
        for(int sdk:new int[]{23,24,28,29,30,35}){
            Build.VERSION.SDK_INT=sdk;
            WindowInsets side=new WindowInsets(new Rect(0,24,48,0),sdk>=28?new Rect(32,80,8,0):null);
            int l=sdk>=28?32:0, t=sdk>=28?80:24;
            shell.apply(side);
            assert shell.contentContainer.right==48;
            assert header.right==(base?0:48) && overlay.right==header.right;
            assert overlay.left==(base?0:l);
            assert shell.persistentTopBar.inset==(base && sdk<30?24:t);
            assert pill.width(320-l-48)==(base?288:Math.min(244,320-l-48));
            intro.resize(side,320,360);
            View vp=base?intro.rootCol:intro.viewport;
            assert vp.top+ (base?0:intro.rootCol.top)==(base?38:t+14);
            assert vp.right==(base?22:48);
            int updates=intro.rootCol.changes;
            intro.resize(side,320,360);
            assert intro.rootCol.changes==updates;
            shell.apply(empty);
            intro.resize(empty,720,960);
            assert shell.persistentTopBar.inset==(base?(sdk>=30?80:24):0);
            assert header.left==0 && overlay.right==0;
            assert intro.rootCol.minHeight==(base?0:960);
            if(!base) assert vp.top==0 && vp.right==0 && vp.bottom==0;
        }
        assert pill.width(320)==288;
        assert pill.width(240)==(base?288:240);
        assert pill.width(720)==(base?288:460);
        shell.activeDockPosition=shell.DOCK_POS_TOP;
        shell.apply(new WindowInsets(new Rect(0,80,0,0),null));
        assert shell.floatingDockWrap.lp.topMargin==(base?72:88);
        shell.activeDockPosition=0;
        shell.apply(new WindowInsets(new Rect(0,0,0,84),null));
        assert shell.floatingDockWrap.lp.bottomMargin==(base?78:106);
        Build.VERSION.SDK_INT=24;
        shell.apply(new WindowInsets(new Rect(0,0,0,300),null));
        assert shell.floatingDockWrap.lp.bottomMargin==78;
        assert tabWidth(shell.a,212)==(base?23:48);
        assert tabWidth(shell.a,164)==(base?7:38);
        assert tabWidth(shell.a,600)==48;
        shell.a.status=64;
        shell.apply(new WindowInsets(new Rect(0,64,0,48),null));
        assert shell.live(true)==72 && shell.live(false)==118;
        assert shell.inline(360,800)==64 && shell.inline(800,1280)==64;
        int shortInset=shell.inline(320,240);
        // Observation only. Do not require a future player to reproduce the lost inset.
        assert shortInset>=41 && shortInset<=64;
        System.out.println("home tab="+tabWidth(shell.a,212)+" B4 short inline top="+shortInset+"/64");
        // 240 x 240dp with 24/48dp bars. Even with a zero-height illustration,
        // 30dp skip + 100dp copy + margins and the 48dp CTA cannot fit.
        intro.resize(new WindowInsets(new Rect(0,24,0,48),null),240,240);
        LinearLayout actions=(LinearLayout)intro.rootCol.getChildAt(intro.rootCol.getChildCount()-1);
        View.LayoutParams art=intro.stageHost.lp;
        int required=30+100+art.height+art.topMargin+art.bottomMargin+actions.lp.topMargin+48;
        int room=240-intro.rootCol.top-intro.rootCol.bottom-(base?0:intro.viewport.top+intro.viewport.bottom);
        assert required>room;
        assert base ? intro.getChildAt(0)==intro.rootCol && intro.rootCol.lp.height==-1
                    : intro.getChildAt(0)==intro.viewport && intro.viewport.getChildAt(0)==intro.rootCol
                      && intro.rootCol.lp.height==-2 && art.weight==1f && art.height>=200;
        assert probes(intro)==(base?2:0);
        for(LinearLayout pair:new LinearLayout[]{actions,intro.util}){
            TextView first=(TextView)pair.getChildAt(0), last=(TextView)pair.getChildAt(1);
            first.textWidth=100; last.textWidth=150;
            pair.onMeasure(196,0);
            assert pair.orientation==(base?0:1);
            if(!base && pair==actions) assert last.lp.width==-1 && last.lp.weight==0 && last.minHeight==48;
            if(!base && pair==intro.util)
                assert first.lp.width == -2 && last.lp.width == -2 && last.lp.weight == 0;
            pair.onMeasure(640,0);
            assert pair.orientation==0 && first.lp.bottomMargin==0;
            if(pair==actions) assert last.lp.width==0 && last.lp.weight==1;
        }
        System.out.println((base?"base":"current")+" API 23-35, 240dp content/room="+required+"/"+room
                +" scroll="+(intro.viewport!=null)+" pill in 240dp="+pill.width(240));
    }
    public static void main(String[] args) {
        MainActivity a=new MainActivity();
        for(int width:new int[]{240,320,914,962,1280}) {
            View shelf=build(a,width);
            assert (shelf instanceof HorizontalScrollView)==(width!=1280);
            View row=width==1280?shelf:shelf.getChildAt(0);
            assert row.getChildCount()==4;
            for(View card:row.children) {
                assert card.lp.width==(width==1280?0:width==962?276:width==914?253:235);
                assert card.getChildAt(0).getChildCount()==3;
                for(View tiles:card.getChildAt(0).children) {
                    assert tiles.getChildCount()==4 && tiles.lp.weight==1f;
                    for(View tile:tiles.children) assert tile.lp.weight==1f && tile.getChildCount()==2;
                }
                assert card.getChildAt(2).getChildAt(0).getChildCount()==2;
            }
            assert probes(shelf)==(base?52:0):probes(shelf);
        }
        for(boolean right:new boolean[]{false,true}) assert probes(rail(a,right))==(base?1:0);
        System.out.println((base?"base":"current")+" mosaic probes="+probes(build(a,962))
                +" whole pane probes="+probes(rail(a,false)));
        windows();
        new Shell().rotate(false);
        new Shell().rotate(true);
    }
}
"""

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    if parser.parse_args().compare_base:
        check(True)
    check(False)
