"""Run the real mobile search session and its empty-state renderer with recording Views.

Checks cooldown, callback races, batch acceptance, safe bottom spacing and recovery clicks.
The constrained-height model is a host check, not an Android layout/device assertion.
"""

from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "android-mobile/src/main/java/com/cloud/movie/MobileSearchPage.java"


def renderer_method(text):
    start = text.index("    private static void renderZeroHitsEmpty(")
    cursor = text.index("{", start) + 1
    depth = 1
    end = cursor
    while depth:
        depth += (text[end] == "{") - (text[end] == "}")
        end += 1
    return text[start:end]


HARNESS = r'''package com.cloud.movie;
import com.cloud.movie.MobileSearchPage.SearchSession;
import com.cloud.movie.MobileSearchPage.SiteBatch;
import com.cloud.movie.SearchCoordinator.Outcome;
import java.util.*;
public final class SearchEmptyCheck {
    static int assertions;
    static void check(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    interface Click { void onClick(View v); }
    static class Params {
        final int width, height;
        Params(int w, int h) { width=w; height=h; }
    }
    static class View {
        Object tag;
        Params params;
        Click click;
        int topPad, bottomPad, leftPad, rightPad, minHeight;
        void setMinimumHeight(int height) { minHeight=height; }
        void setTag(Object value) { tag=value; }
        void setPadding(int l,int t,int r,int b) { leftPad=l;topPad=t;rightPad=r;bottomPad=b; }
        void setBackground(Object value) {}
        void setOnClickListener(Click value) { click=value; }
        void performClick() { if (click!=null) click.onClick(this); }
        int naturalHeight(int width, float scale) {
            return params!=null && params.height>=0 ? params.height : topPad+bottomPad;
        }
    }
    static class Group extends View {
        final List<View> children=new ArrayList<>();
        void addView(View child) { addView(child,new Params(-2,-2)); }
        void addView(View child, Params lp) { child.params=lp;children.add(child); }
    }
    static class FrameLayout extends Group {
        FrameLayout(MainActivity a) {}
        static class LayoutParams extends Params {
            LayoutParams(int w,int h) { super(w,h); }
            LayoutParams(int w,int h,int gravity) { super(w,h); }
        }
    }
    static class ScrollView extends FrameLayout {
        boolean fill, scrollBar=true;
        ScrollView(MainActivity a) { super(a); }
        void setFillViewport(boolean value) { fill=value; }
        void setVerticalScrollBarEnabled(boolean value) { scrollBar=value; }
    }
    static class LinearLayout extends Group {
        void setGravity(int value) {}
        static class LayoutParams extends Params { LayoutParams(int w,int h) { super(w,h); } }
        @Override int naturalHeight(int width,float scale) {
            int result=topPad+bottomPad;
            for (View child:children) result+=child.naturalHeight(width-leftPad-rightPad,scale);
            return result;
        }
    }
    static class TextView extends View {
        final String text;
        final float size;
        TextView(String value,float sp) { text=value;size=sp; }
        void setTypeface(Object value,int style) {}
        void setGravity(int value) {}
        @Override int naturalHeight(int width,float scale) {
            int chars=Math.max(1,(int)((width-leftPad-rightPad)/Math.max(1,size*scale)));
            return Math.max(minHeight,topPad+bottomPad+(int)Math.ceil(Math.max(1,(text.length()+chars-1)/chars)*size*scale*1.35));
        }
    }
    static class Gravity { static final int CENTER_HORIZONTAL=1,CENTER=2,TOP=4; }
    static class Typeface { static final int BOLD=1; }
    static class MainActivity {
        int accounts;
        LinearLayout vertical() { return new LinearLayout(); }
        int dp(float value) { return Math.round(value); }
        int navigationBarHeight() { return 24; }
        TextView text(String value,float size,int color) { return new TextView(value,size); }
        void gap(LinearLayout parent,int height) { parent.addView(new View(),new Params(-1,height)); }
    }
    static class MobileRootShell {
        final MainActivity a=new MainActivity();
        boolean classic;
        int bound;
        boolean isClassicChromeStyle() { return classic; }
        int getBottomDockClearancePx() { return 88; }
        void bindScrollBehavior(ScrollView scroll) { bound++; }
    }
    static class MobileWebsiteSources {
        static void account(MainActivity a) { a.accounts++; }
    }
    static class EditText {
        boolean focus,selected,keyboard;
        void requestFocus() { focus=true; }
        void selectAll() { selected=true; }
    }
    static void showSoftKeyboard(MainActivity a,EditText input) { input.keyboard=true; }
    static class MobileTheme {
        static class Palette { int textSecondary=1,textPrimary=2,accentOnFill=3; }
        static Palette of(MainActivity a) { return new Palette(); }
        static Object accentPillBg(MainActivity a,int radius) { return new Object(); }
    }
    static class MobileIcons {
        static final int IC_SEARCH=1;
        static FrameLayout badge(MainActivity a,int icon,int color,int size,int inner) { return new FrameLayout(a); }
    }
    static class MobileMotion { static void bindPress(View v,float scale) {} }
    METHOD
    static final Object config = new Object();
    static final com.cloud.movie.MainActivity.Screen owner = new com.cloud.movie.MainActivity.Screen(()->{});
    static SearchSession session(String term, int count) {
        long token=MobileSearchPage.beginPage();
        SearchSession s=MobileSearchPage.startSession(token,term,false,config,1,5,count);
        s.bind(owner,token,5,()->{});
        return s;
    }
    static boolean deliver(SearchSession s, Outcome outcome) {
        SiteBatch batch=new SiteBatch(s,new Cms.Site(),Collections.emptyList(),outcome,null);
        return MobileSearchPage.deliverRouteBatch(batch,owner,MobileSearchPage.Route.VISIBLE,
                false,config,1,5);
    }
    static void recovery(SearchSession s,String title,String label) {
        MobileRootShell shell=new MobileRootShell();
        FrameLayout stage=new FrameLayout(shell.a);
        int[] retries={0};
        renderZeroHitsEmpty(shell,stage,s,new EditText(),()->retries[0]++);
        LinearLayout box=(LinearLayout)((ScrollView)stage.children.get(0)).children.get(0);
        TextView head=null,button=null;
        for (View child:box.children) if (child instanceof TextView) {
            if (head==null) head=(TextView)child;
            if (child.click!=null) button=(TextView)child;
        }
        check(head!=null && head.text.equals(title),"recovery heading: "+title);
        check(button!=null && button.text.equals(label),"recovery label: "+label);
        button.performClick();
        check(s==null ? shell.a.accounts==1 && retries[0]==0 : shell.a.accounts==0 && retries[0]==1,
                "recovery opens the correct action exactly once");
    }
    static void outcomeChecks() {
        recovery(null,"暂无可搜索的片源","账号与设备");
        SearchSession s=session("term",4);
        for (Outcome o:Arrays.asList(Outcome.TIMEOUT,Outcome.BUSY,Outcome.FAILED,Outcome.VERIFICATION_REQUIRED))
            check(deliver(s,o),"unavailable source accepted");
        check(s.isComplete() && s.unavailableCount()==4 && s.status().contains("4 个片源未能完成"),"all unavailable");
        recovery(s,"所有片源都未能完成搜索","重新搜索");
        SearchSession partial=session("term",2);
        check(deliver(partial,Outcome.EMPTY) && deliver(partial,Outcome.FAILED) && partial.unavailableCount()==1,
                "empty response is distinct from source failure");
        recovery(partial,"已完成搜索的片源中没有匹配影片","重新搜索");
        SearchSession stopped=session("term",2);
        check(!deliver(partial,Outcome.TIMEOUT) && partial.unavailableCount()==1,"old query ignores late failures");
        SiteBatch exited=new SiteBatch(stopped,new Cms.Site(),Collections.emptyList(),Outcome.FAILED,null);
        check(!MobileSearchPage.deliverRouteBatch(exited,owner,MobileSearchPage.Route.EXIT,
                false,config,1,5),"exited page ignores failures");
        check(stopped.stop() && !deliver(stopped,Outcome.FAILED) && stopped.unavailableCount()==0,
                "stopped query ignores failures");
        recovery(stopped,"搜索已停止","重新搜索");
        SearchSession hits=session("term",2);
        Cms.Site site=new Cms.Site();site.key="fixture";
        Cms.Video video=new Cms.Video();video.id="v";video.title="term";
        SiteBatch hit=new SiteBatch(hits,site,Collections.singletonList(video),Outcome.RESULT,null);
        check(MobileSearchPage.deliverRouteBatch(hit,owner,MobileSearchPage.Route.UNDER_DETAIL,
                false,config,1,6)
                && deliver(hits,Outcome.TIMEOUT) && hits.unavailableCount()==1 && hits.hasHits()
                && hits.status().contains("命中 1 条结果"),"preserve real result and report partial failure");
    }
    static void runCase(int width,int height,float scale,boolean classic,String keyword) {
        MobileRootShell shell=new MobileRootShell();shell.classic=classic;
        FrameLayout stage=new FrameLayout(shell.a);
        SearchSession s=session(keyword,1);
        check(deliver(s,Outcome.EMPTY) && s.unavailableCount()==0,"confirmed empty result");
        EditText input=new EditText();
        renderZeroHitsEmpty(shell,stage,s,input,()->{ throw new AssertionError("unexpected retry"); });
        check(stage.children.size()==1,"one empty-state root");
        View mounted=stage.children.get(0);
        check(mounted instanceof ScrollView,"constrained empty state must scroll");
        ScrollView scroll=(ScrollView)mounted;
        check(scroll.params.width==-1 && scroll.params.height==-1,"scroll viewport fills remaining stage");
        check("search-empty-scroll".equals(scroll.tag),"stable empty-state scroll tag");
        check(scroll.fill && !scroll.scrollBar,"fill viewport without decorative scroll bar");
        check(shell.bound==1,"empty-state scroll participates in shell scrolling");
        check(scroll.children.size()==1,"single scroll content child");
        LinearLayout content=(LinearLayout)scroll.children.get(0);
        check(content.params.width==-1 && content.params.height==-2,"empty-state content can grow");
        int safeBottom=classic?shell.getBottomDockClearancePx()+24:shell.a.navigationBarHeight()+106;
        check(content.bottomPad>=safeBottom && content.bottomPad>=48,"action clears dock/navigation chrome");
        TextView head=null,button=null;
        for (View child:content.children) if (child instanceof TextView) {
            TextView text=(TextView)child;
            if (head==null) head=text;
            if ("修改关键词".equals(text.text)) button=text;
        }
        String expected=keyword==null || keyword.isEmpty()?"暂未找到匹配影片":"未找到与「"+keyword+"」相关的影片";
        check(head!=null && expected.equals(head.text),"keyword heading retained");
        check(button!=null && button.click!=null && button.minHeight>=48,"recovery action stays clickable");
        button.performClick();
        check(input.focus && input.selected && input.keyboard && shell.a.accounts==0,"edit query in place");
        int contentHeight=content.naturalHeight(width,scale);
        int maxScroll=Math.max(0,contentHeight-height);
        int actionBottom=contentHeight-content.bottomPad;
        int actionTop=actionBottom-button.naturalHeight(width-content.leftPad-content.rightPad,scale);
        int scrollNeeded=Math.max(0,actionBottom-height);
        check(scrollNeeded<=maxScroll && actionTop>=scrollNeeded,
                "a valid scroll offset reveals the whole recovery action");
        if (height<=160) check(maxScroll>0,"short landscape viewport exercises overflow");
    }
    public static void main(String[] args) {
        outcomeChecks();
        int[][] sizes={{360,320},{640,120},{420,160},{800,640}};
        for (int[] size:sizes) for (float scale:new float[]{1f,2f})
            for (boolean classic:new boolean[]{false,true})
                for (String keyword:new String[]{null,"","测试片名与完整搜索词"})
                    runCase(size[0],size[1],scale,classic,keyword);
        System.out.println("PASS mobile search recovery and 48 layout cases / "+assertions+" assertions");
    }
}
'''


def main():
    java_bin = resolve_jdk_bin()
    build = ROOT / "android-mobile/build"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct49-search-empty-", dir=build) as directory:
        work = Path(directory)
        source = work / "SearchEmptyCheck.java"
        source.write_text(HARNESS.replace("METHOD", renderer_method(SOURCE.read_text(encoding="utf8"))), encoding="utf8")
        cooldown = ROOT / "android-mobile/tests/MobileSearchCooldownChecks.java"
        cp = compile_real_android_sources(classes_dir=work / "classes", work_dir=work, test_sources=[source, cooldown, ROOT / "android-mobile/tests/MobileDriveSearchChecks.java"])
        for name in ("SearchEmptyCheck", "MobileSearchCooldownChecks", "MobileDriveSearchChecks"):
            subprocess.run([str(java_bin / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
                            os.pathsep.join(map(str, cp)), "com.cloud.movie." + name], cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
