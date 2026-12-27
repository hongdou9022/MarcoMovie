"""CT-85 / CT-89. Run the first-screen layout builders on recording views, with no network or device."""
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
    watch = source("MobileWatchPage")
    live = source("MobileLivePage")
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
        "LIVE": between(live, "page.setPadding(\n                0,\n                classicStyle", "if (classicStyle) {"),
        "PANES": between(live, "LinearLayout leftStudioPane = null;", "final FrameLayout previewSurfaceHost")
                 + between(live, "LinearLayout dualPane = a.row();", "ScrollView groupSv ="),
        "WATCH": between(watch, "int inset=a.statusBarHeight();" if base else "int inset=Math.max(a.statusBarHeight()",
                         "ViewGroup.LayoutParams lp=stage"),
        "POLICY": "" if base else method(watch, "static int inlineHeight("),
        "BIND": between(inline, "int topInset = activity.statusBarHeight();", "videoArea = new FrameLayout(activity)")
                + between(inline, "vLp = new FrameLayout.LayoutParams(", "videoArea.addOnLayoutChangeListener("),
        "REBIND": method(inline, "void rebindHostSlot(\n")
                  + ("" if base else method(inline, "private void setBounds(")),
        "VIDEO": method(inline, "private int videoHeight(" if base else "private int stageHeight("),
        "MEASURE": "" if base else between(inline, "@Override protected void onMeasure(int widthSpec", "            @Override public boolean dispatchTouchEvent"),
        "FIT": "" if base else method(inline, "private void fitControls(") + method(inline, "private void fitStatus("),
        "BACK": between(inline, "topBar.addView(\n                collapseBtn,", "titleLabel = activity.text("),
        "SETTINGS": between(inline, "topBar.addView(more,", "// Show a card only"),
        "ALIGN": between(inline, "bottomBar.setGravity(", ");") + ");",
        "PLAY": between(inline, "bottomBar.addView(\n                playPauseBtn,", "nextEpBtn ="),
        "SEEK": between(inline, "bottomBar.addView(seekBar,", "totalLabel ="),
        "FULL": between(inline, "bottomBar.addView(\n                expandBtn,", "danmu.viewport ="),
        "LOCK": between(inline, "FrameLayout.LayoutParams lockParams =", "FrameLayout lock =" if base else "lock =\n"),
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
        static final int GONE=8,VISIBLE=0,INVISIBLE=4;
        static class MeasureSpec {
            static final int AT_MOST=1<<31;
            static int getSize(int spec){return spec&0x3fffffff;}
            static int getMode(int spec){return spec&0xc0000000;}
            static int makeMeasureSpec(int size,int mode){return size|mode;}
        }
        static class LayoutParams {
            int width, height, leftMargin, rightMargin, topMargin, bottomMargin, gravity;
            float weight;
            LayoutParams(int w,int h) { width=w; height=h; }
            LayoutParams(int w,int h,float weight) { this(w,h); this.weight=weight; }
            LayoutParams(int w,int h,int gravity) { this(w,h); this.gravity=gravity; }
            void setMargins(int l,int t,int r,int b){leftMargin=l; topMargin=t; rightMargin=r; bottomMargin=b;}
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
        void post(Runnable r){r.run();}
        void setVisibility(int v){visibility=v;}
        void setLayoutParams(LayoutParams p){lp=p; changes++;}
        View(Object ctx) {}
        void addView(View v,LayoutParams p) { children.add(v); v.lp=p; v.parent=this; }
        void addView(View v) { addView(v,new LayoutParams(-2,-2)); }
        int getChildCount() { return children.size(); }
        View getChildAt(int i) { return children.get(i); }
        LayoutParams getLayoutParams() { return lp; }
        void setPadding(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
        void setClipToOutline(boolean enabled) {}
        void setClipToPadding(boolean enabled) {}
        void setClipChildren(boolean enabled) {}
        int gravity;
        void setGravity(int g) {gravity=g;}
        void setBackground(Object bg) {}
        void setBackgroundColor(int c){}
        void setOnClickListener(java.util.function.Consumer<View> callback) {}
    }
    static class FrameLayout extends ViewGroup {
        FrameLayout(Object a){}
        void removeAllViews(){children.clear();}
    }
    static class ViewGroup extends View { ViewGroup(){super(null);} void removeView(View v){children.remove(v);} }
    static class ScrollView extends FrameLayout {
        boolean fill;
        ScrollView(Object a){super(a);}
        void setFillViewport(boolean v){fill=v;}
    }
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
        float density=1, fontScale=1;
        boolean privateMode;
        MainActivity getResources(){return this;}
        MainActivity getConfiguration(){return this;}
        boolean isCast(){return false;}
        void gap(View v,int d){}
        int dp(float n){return Math.round(n*density);}
        int w=320, h=640, nav=48;
        int windowWidth(){return w;}
        int windowHeight(){return h;}
        int statusBarHeight(){return status;}
        int navigationBarHeight(){return nav;}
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
        int lines;
        int getMaxLines(){return lines;}
        void setMaxLines(int i){lines=i;}
        int getMaxWidth(){return maxWidth;}
        void setMaxWidth(int w){maxWidth=w;}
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
    static class Gravity { static int TOP=48,BOTTOM=80,CENTER=17,CENTER_VERTICAL=16,LEFT=3,RIGHT=5; }
    static class TextUtils { static class TruncateAt {static int END;} }
    static class Color {static int WHITE,BLACK;}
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
    static class MobileWatchPage { @POLICY@ }
    // Only fixed button sizes and weighted cells are needed here. The recording frame
    // projects Android TOP/BOTTOM/CENTER_VERTICAL and a horizontal LinearLayout in LTR.
    static class Inline extends MobileWatchPage {
        MainActivity a;
        Rect combinedSafeInsetsPx=new Rect(0,0,0,0);
        boolean watchMode, restoring, landscape, closed, inSystemPip, hasExplicitPostureBounds;
        boolean compact, hideNext, centerPlayShown=true, nextEpShown=true;
        FrameLayout hostSlot, container, videoArea=new FrameLayout(null){ @MEASURE@ };
        View.LayoutParams slotLp, vLp;
        View leave=button(), resolver=button(), collapseBtn=button(), more=button(), closeBtn=button();
        View lock=button(), centerPlayBtn=button(), titleLabel=button(), miniWinBtn=button();
        View castBtn=button(), volBtn=button(), extBtn=button(), seekBar=button(), expandBtn=button();
        View playPauseBtn=button(), nextEpBtn=button(), sdLabel=button(), sdIcon=button(), toggle=button();
        View elapsedLabel=button(), totalLabel=button(), formatLabel=button(), shortDramaBtn=button();
        LinearLayout topBar=new LinearLayout(null), bottomBar=new LinearLayout(null), loadingCard=new LinearLayout(null);
        View statusRow=button(), retryBtn=button();
        TextView statusLabel=new TextView(null), retryLbl=new TextView(null);
        Inline danmu=this;
        View button(){View v=new View(null); v.lp=new View.LayoutParams(-2,-2); return v;}
        int px(int d){return a.dp(d);}
        void snapInlineVisibility(View v,boolean b){v.setVisibility(b?View.VISIBLE:View.GONE);}
        void applyInlineAspect(){}
        @VIDEO@
        @REBIND@
        @FIT@
        Inline(MainActivity activity,boolean watch){
            a=activity; watchMode=watch;
            hostSlot=new FrameLayout(a);
            @BIND@
            @BACK@
            topBar.setPadding(px(10),px(8),px(10),px(6));
            topBar.addView(titleLabel,new View.LayoutParams(0,-2,1f));
            for(View v:watch?new View[]{miniWinBtn,castBtn}:new View[]{miniWinBtn,extBtn,castBtn,volBtn}){
                topBar.addView(v,new View.LayoutParams(px(32),px(32)));
                v.lp.rightMargin=px(6);
            }
            if(watchMode){
                @SETTINGS@
            @PLAY@
            @ALIGN@
            bottomBar.setPadding(px(8),px(4),px(8),px(6));
            bottomBar.addView(nextEpBtn,new View.LayoutParams(px(30),px(30)));
            bottomBar.addView(elapsedLabel);
            @SEEK@
            bottomBar.addView(totalLabel);
            if(watchMode)bottomBar.addView(formatLabel);
            bottomBar.addView(toggle,new View.LayoutParams(px(30),px(30)));
            if(!watchMode)bottomBar.addView(shortDramaBtn,new View.LayoutParams(-2,px(26)));
            @FULL@
            @LOCK@
            lock.lp=lockParams;
            loadingCard.lp=new View.LayoutParams(-2,-2,Gravity.CENTER);
            loadingCard.setVisibility(View.GONE);
            centerPlayBtn.lp=new View.LayoutParams(px(48),px(48),Gravity.CENTER);
        }
        int layout(int width,int height) {
            Inline spec=this;
            @WATCH@
            rebindHostSlot(hostSlot,width,mediaHeight,inset);
            assert slotLp.height==mediaHeight;
            return slotLp.height-vLp.height;
        }
        Map<View,Rect> hits=new LinkedHashMap<>();
        int w,h;
        int y(View v,int size){
            int g=v.lp.gravity & 112;
            return g==Gravity.TOP ? 0 : g==Gravity.BOTTOM ? h-size : (h-size)/2;
        }
        void add(View v,int x,int y,int width,int height){
            if(v.visibility==0)hits.put(v,new Rect(x,y,x+width,y+height));
        }
        int size(View v){
            if(v.visibility==View.GONE || v.lp.weight>0)return 0;
            if(v.lp.width>=0)return v.lp.width;
            if(v==shortDramaBtn)return px(sdLabel.visibility==0?60:34);
            return a.dp((v==formatLabel?34:48)*a.fontScale);
        }
        void row(LinearLayout bar){
            int x=bar.lp.leftMargin+bar.left, room=(bar.lp.width==-1?w-bar.lp.leftMargin:bar.lp.width)-bar.left-bar.right;
            int tall=0;
            boolean weighted=false;
            for(View v:bar.children) if(v.visibility!=View.GONE){
                tall=Math.max(tall,v.lp.height);
                room-=size(v)+v.lp.rightMargin;
                weighted|=v.lp.weight>0;
            }
            assert room>=0:room;
            if(!weighted && (bar.gravity&7)==Gravity.RIGHT)x+=room;
            int height=bar.lp.height==-2?tall+bar.top+bar.bottom:bar.lp.height;
            int top=y(bar,height)+bar.top;
            for(View v:bar.children)if(v.visibility!=View.GONE){
                int length=v.lp.weight>0?room:size(v);
                if(v.lp.height>0 && v!=formatLabel)
                    add(v,x,top+(height-bar.top-bar.bottom-v.lp.height)/2,length,v.lp.height);
                x+=length+v.lp.rightMargin;
            }
        }
        static boolean overlap(Rect x,Rect y){
            return x.left<y.right && y.left<x.right && x.top<y.bottom && y.top<x.bottom;
        }
        void check(int width,int top,boolean status){
            w=width; h=vLp.height;
            assert vLp.gravity==Gravity.BOTTOM && slotLp.height-h==top && h>=px(44):h;
            loadingCard.setVisibility(status?View.VISIBLE:View.GONE);
            videoArea.onMeasure(w,h);
            hits.clear();
            row(topBar); row(bottomBar);
            for(View v:new View[]{lock,centerPlayBtn})
                if(v!=null)add(v,v==lock?v.lp.leftMargin:(w-v.lp.width)/2,y(v,v.lp.height),v.lp.width,v.lp.height);
            if(status && loadingCard.lp.height>0)
                add(loadingCard,loadingCard.lp.leftMargin,y(loadingCard,loadingCard.lp.height),
                    w-loadingCard.lp.leftMargin-loadingCard.lp.rightMargin,loadingCard.lp.height);
            for(View v:new View[]{collapseBtn,watchMode?more:closeBtn,expandBtn,lock})
                if(v!=null)assert hits.containsKey(v) && v.lp.width>=px(32) && v.lp.height>=px(32);
            if(!status) {
                assert hits.containsKey(playPauseBtn) && hits.containsKey(seekBar);
                Rect track=hits.get(seekBar);
                assert track.right-track.left>=px(48) && track.bottom-track.top>=px(26):track.right-track.left;
            }
            for(Rect r:hits.values()){
                assert r.left>=0 && r.right<=w && r.top>=0 && r.bottom<=h;
                for(Rect other:hits.values())assert r==other || !overlap(r,other):w+" x "+h;
            }
        }
    }
    static void inlineWindows(){
        MainActivity a=new MainActivity();
        a.status=64;
        Inline phone=new Inline(a,true);
        assert phone.layout(360,800)==64 && phone.layout(800,1280)==64;
        int shortInset=phone.layout(320,240);
        assert shortInset==(base?41:64);
        System.out.println((base?"base":"current")+" B4 short inline top="+shortInset+"/64");
        a.density=1.84375f;
        a.nav=0;
        for(int[] test:new int[][]{{590,443,230,118},{443,332,173,89},{590,443,230,63}}) {
            int w=test[0],h=test[1],target=test[2],top=test[3];
            a.w=w; a.h=h; a.status=top;
            Inline live=new Inline(a,true);
            if(!base){
                live.check(w,top,false);
                int initial=live.slotLp.height;
                live.restoring=true;
                assert live.layout(w,h)==top && live.slotLp.height==initial;
                assert h-initial>=a.dp(48);
                assert initial==(top==118?295:top==89?243:240):initial;
                System.out.println("B4 first "+w+"x"+h+" stage="+initial+
                        " video="+live.vLp.height+" body="+(h-initial));
            }
            live.rebindHostSlot(live.hostSlot,w,target,top);
            int actual=live.slotLp.height-live.vLp.height;
            if(base){
                live.w=w;live.h=live.vLp.height;
                live.totalLabel.visibility=live.nextEpBtn.visibility=live.formatLabel.visibility=View.GONE;
                live.row(live.topBar); live.row(live.bottomBar);
                Rect settings=live.hits.get(live.more),full=live.hits.get(live.expandBtn);
                if(top==118)assert actual==76 && settings.top+actual==91 && full.top+actual==160;
                if(top==89)assert actual==57 && Inline.overlap(settings,full);
                if(top==63)assert actual==63;
            }else{
                live.check(w,top,false);
                Rect back=live.hits.get(live.collapseBtn),settings=live.hits.get(live.more);
                Rect seek=live.hits.get(live.seekBar),full=live.hits.get(live.expandBtn);
                assert back.top>=0 && settings.top>=0 && full.right<=w;
                System.out.println("B4 settings x="+settings.left+".."+settings.right+
                        " seek width="+(seek.right-seek.left)+" fullscreen x="+full.left+".."+full.right);
                live.check(w,top,true);
            }
            System.out.println("B4 "+w+"x"+h+" forced="+target+" top="+actual+" video="+live.vLp.height);
        }
        if(base)return;
        a.status=0;
        Inline cutout=new Inline(a,true);
        cutout.combinedSafeInsetsPx.top=118;
        assert cutout.layout(590,443)==118 && cutout.leave.lp.topMargin==118;
        cutout.combinedSafeInsetsPx.top=0;
        assert cutout.layout(590,443)==0 && cutout.leave.lp.topMargin==0;
        cutout.lock=null;
        cutout.rebindHostSlot(cutout.hostSlot,443,173,89);
        cutout.check(443,89,false);
        a.privateMode=true;
        cutout.rebindHostSlot(cutout.hostSlot,590,295,118);
        cutout.check(590,118,false);
        assert !cutout.hits.containsKey(cutout.castBtn);
        a.privateMode=false;
        for(boolean watch:new boolean[]{true,false})for(float density:new float[]{1,1.84375f,3}){
            a.density=density;
            Inline p=new Inline(a,watch);
            for(int[] dims:new int[][]{{800,1280,64,24},{320,240,64,48},{240,180,48,48},
                    {240,320,0,0},{240,180,48,0},{640,360,0,0},{360,800,64,48},{800,1280,64,24}}){
                int w=a.w=a.dp(dims[0]), h=a.h=a.dp(dims[1]), top=a.status=a.dp(dims[2]);
                a.nav=a.dp(dims[3]);
                p.rebindHostSlot(new FrameLayout(a),w,0,top);
                int stage=p.slotLp.height;
                assert h-stage-a.nav>=a.dp(39);
                if(watch)assert p.layout(w,h)==top && p.slotLp.height==stage;
                for(float scale:new float[]{1,2}){
                    a.fontScale=scale;
                    p.check(w,top,false);
                    if(dims[0]==800)assert p.hits.containsKey(p.centerPlayBtn) &&
                            p.hits.containsKey(p.miniWinBtn) && p.hits.containsKey(p.nextEpBtn);
                    p.centerPlayShown=false;
                    p.centerPlayBtn.setVisibility(View.GONE);
                    p.check(w,top,true);
                    p.centerPlayShown=true;
                    if(!p.compact)p.centerPlayBtn.setVisibility(View.VISIBLE);
                }
            }
        }
    }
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
        Shell p=this; boolean isDark;
        int getContentStageWidthPx(){return a.windowWidth();}
        int getBottomDockClearancePx(){return a.navigationBarHeight()+82;}
        int live(boolean classicStyle,boolean twoPaneStudio){
            a.w=twoPaneStudio?700:320;
            a.h=240;
            Shell shell=this;
            classicChromeStyle=classicStyle;
            View page=new View(a);
            @LIVE@
            int padH=18;
            View searchBar=new View(a), srcHsv=new View(a);
            @PANES@
            int end=page.top+(classicStyle?42:0)+(twoPaneStudio?6:44)+40+liveStage.lp.topMargin+stageH;
            assert end>a.h;
            if(twoPaneStudio) {
                View studio=leftStudioPane.parent;
                assert rightStudioPane.parent==studio && dualPane.parent==rightStudioPane;
                if(base) assert studio.parent==page && studio.lp.height==0;
                else {
                    ScrollView outer=(ScrollView)studio.parent.parent;
                    assert outer.parent==page && outer.fill && studio.lp.weight==1f;
                    assert studio.lp.height>=stageH+56+bottomPad;
                }
            } else if(base) assert liveStage.parent==page && dualPane.lp.height==0;
            else {
                ScrollView outer=(ScrollView)liveStage.parent.parent;
                assert outer.parent==page && outer.fill && dualPane.parent==liveStage.parent;
                assert dualPane.lp.weight==1f && dualPane.lp.height>=bottomPad+48;
                int range=end+liveStage.lp.bottomMargin+dualPane.lp.height-240;
                assert end-range<=240-bottomPad-48;
            }
            return page.top;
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
        for(boolean split:new boolean[]{false,true})
            assert shell.live(true,split)==72 && shell.live(false,split)==118;
        inlineWindows();
        System.out.println("home tab="+tabWidth(shell.a,212));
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
