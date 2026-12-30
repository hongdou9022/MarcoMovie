"""CT-59. Run the real sheet adapter and recovery owner with a deterministic window lifecycle."""
from pathlib import Path
import subprocess
import tempfile
from android_compile_support import SUFFIX, resolve_jdk_bin

SRC = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie"


def source(name):
    return (SRC / (name + ".java")).read_text("utf-8")


# Keep callback order, adapter recycling, user cancel and asynchronous detach observable.
# Android layout/gesture rendering is verified separately on devices.
HOST = r"""
package com.cloud.movie;
import java.util.*;

interface DialogInterface {
    int BUTTON_POSITIVE=-1, BUTTON_NEGATIVE=-2, BUTTON_NEUTRAL=-3;
    interface OnClickListener { void onClick(DialogInterface d, int i); }
    interface OnCancelListener { void onCancel(DialogInterface d); }
    interface OnDismissListener { void onDismiss(DialogInterface d); }
    void dismiss();
}
class Context {}
class ContextThemeWrapper extends Context { ContextThemeWrapper(Context c, int t) {} }
class android { static class R { static class style { static int Theme_Material, Theme_Material_Light; } } }
class Color { static final int TRANSPARENT=0; }
class ColorDrawable { ColorDrawable(int c) {} }
class InsetDrawable { InsetDrawable(Object c, int l, int t, int r, int b) {} }
class ColorStateList { static ColorStateList valueOf(int c) { return new ColorStateList(); } }
class View {
    interface Click { void tap(View v); }
    Click click;
    boolean enabled=true;
    void setOnClickListener(Click c) { click=c; }
    void tap() { if(enabled) click.tap(this); }
    void setEnabled(boolean e) { enabled=e; }
    void setAlpha(float alpha) {}
    void setFocusable(boolean f) {}
    void setPadding(int l,int t,int r,int b) {}
    void setBackgroundTintList(ColorStateList c) {}
}
class ViewGroup extends View {
    List<View> children=new ArrayList<>();
    void addView(View v,Object lp) { children.add(v); }
    View getChildAt(int i) { return children.get(i); }
    int getChildCount() { return children.size(); }
}
class LinearLayout extends ViewGroup { static class LayoutParams { LayoutParams(int w,int h) {} } }
class TextView extends View {
    String text;
    void setText(String s) { text=s; }
    void setTextColor(int c) {}
    void setTextSize(float s) {}
    void setLineSpacing(int n,float f) {}
}
class EditText extends TextView { void setHintTextColor(int c) {} }
class Button extends TextView {
    Button(Context c) {}
    void setAllCaps(boolean c) {}
    void setStateListAnimator(Object o) {}
}
abstract class BaseAdapter {
    public abstract int getCount();
    public abstract String getItem(int i);
    public abstract long getItemId(int i);
    public abstract int getViewTypeCount();
    public abstract int getItemViewType(int i);
    public abstract View getView(int i,View v,ViewGroup g);
}
class ListView extends ViewGroup {
    BaseAdapter adapter;
    int selected=-1;
    View footer;
    ListView(Context c) {}
    void setVerticalScrollBarEnabled(boolean b) {}
    void setSelector(Object v) {}
    void setDivider(Object v) {}
    void setDividerHeight(int i) {}
    void setItemsCanFocus(boolean b) {}
    void addFooterView(View v,Object data,boolean selectable) {footer=v;}
    void setAdapter(BaseAdapter a) {adapter=a;}
    void setSelection(int i) {selected=i;}
}
class MobileTheme {
    static class Palette { boolean isDark; int accentOnFill,accent,textPrimary,textSecondary,bgSubtle,hairline; }
    static Palette of(Context c) {return new Palette();}
    static int hairlinePx(Context c) {return 1;}
}
class CloudTvSession {
    long epoch=1;
    static CloudTvSession get(MainActivity a) {return a.session;}
    long generation() {return epoch;}
}
class Cms {
    static class Site { String name="Synthetic"; }
    static class Config { List<Site> sites=Collections.singletonList(new Site()); }
}
class JSONArray { int length() {return 1;} }
class JSONObject { int optInt(String key) {return 80;} }
class PlaybackRouteStats { static JSONObject summary(JSONArray rows,long now) {return new JSONObject();} }
class MobileRouteScores { static String report(JSONArray rows,JSONArray routes) {return "report";} }
class MobileLineJournal {
    static int resets;
    static String net="A";
    static String network(MainActivity a) {return net;}
    static boolean verify(MainActivity a,String value) {return value.equals(net);}
    static void background(Runnable job) {job.run();}
    static JSONArray review(MainActivity a,Cms.Site s,String n) {return new JSONArray();}
    static JSONArray reviewRoutes(MainActivity a,Cms.Site s,String n) {return new JSONArray();}
    static void reset(MainActivity a,Cms.Site s,String n) {resets++;}
}
class MainActivity extends Context {
    MainActivity ui=this;
    Object current=new Object();
    Cms.Config config=new Cms.Config();
    void post(Runnable job) {job.run();}
    void toast(String message) {}
    CloudTvSession session=new CloudTvSession();
    boolean switchingPrivacy,privateMode,dead;
    boolean isFinishing() {return false;}
    boolean isDestroyed() {return dead;}
    int dp(int n) {return n;}
    void gap(LinearLayout box,int n) {}
    LinearLayout vertical() {return new LinearLayout();}
    TextView text(String value,float size,int color) {TextView t=new TextView();t.setText(value);return t;}
}
class MobileBottomSheet {
    static SheetHandle last;
    static Runnable confirm;
    static java.util.function.IntConsumer pick;
    static void showPicker(MainActivity a,String t,String s,String[] rows,int selected,java.util.function.IntConsumer action) {
        pick=action;
    }
    static void showConfirm(MainActivity a,String t,String m,String label,boolean danger,Runnable action) {
        if(!danger)throw new AssertionError("missing destructive style");
        confirm=action;
    }
    static class SheetHandle implements DialogInterface {
        Runnable cancel;
        OnDismissListener closed;
        View content;
        boolean active=true,attached=true;
        SheetHandle dialog() {return this;}
        boolean isActive() {return active;}
        void setOnUserDismissInitiated(Runnable r) {cancel=r;}
        void setOnDismissListener(OnDismissListener d) {closed=d;}
        public void dismiss() {active=false;}
        void back() {if(active && cancel!=null)cancel.run();dismiss();}
        void detach() {if(!attached)return;attached=false;dismiss();if(closed!=null)closed.onDismiss(this);}
    }
    static void styleAction(MainActivity a,TextView b,int color) {}
    static LinearLayout pickerRow(MainActivity a,MobileTheme.Palette p,String s,boolean active,boolean wrap) {
        if(!wrap)throw new AssertionError("truncated conflict row");
        LinearLayout row=a.vertical(); row.addView(a.text(s,15,0),null);return row;
    }
    static SheetHandle showHandle(MainActivity a,String title,String sub,String label,Runnable r,View body,boolean scroll) {
        if(scroll==(body instanceof ListView))throw new AssertionError("nested scrolling");
        last=new SheetHandle(); last.content=body;return last;
    }
}
class SheetProbe implements DialogConstants {
    static int count;
    static void check(boolean value,String message) {count++;if(!value)throw new AssertionError(message);}
    /* RECOVERY */
    public static void main(String[] args) {
        MainActivity a=new MainActivity();
        int[] actions={0},cancel={0},closed={0};
        MobileWebsiteDialog menu=new MobileWebsiteDialog(a).setTitle("同步")
            .setPositiveButton("继续",(d,i)->actions[0]++)
            .setNegativeButton("返回",(d,i)->actions[0]+=10)
            .setOnCancelListener(d->cancel[0]++).setOnDismissListener(d->closed[0]++).show();
        MobileBottomSheet.SheetHandle h=MobileBottomSheet.last;
        menu.getButton(POS).tap();menu.getButton(POS).tap();menu.getButton(NEG).tap();h.back();
        check(actions[0]==1 && cancel[0]==0 && closed[0]==0 && !menu.isShowing(),"duplicate action during exit");
        h.detach();check(closed[0]==1,"late cleanup");
        new MobileWebsiteDialog(a).setOnCancelListener(d->cancel[0]++).show();
        h=MobileBottomSheet.last;h.back();h.back();
        check(cancel[0]==1 && h.attached,"back must cancel before detach");
        String[] labels=new String[10000];
        Arrays.fill(labels,"synthetic"); labels[9999]="last";
        menu=new MobileWebsiteDialog(a).setSingleChoiceItems(labels,18,(d,i)->{
            if(i==9999){actions[0]++;d.dismiss();}
        }).setNegativeButton("关闭",null).show();
        ListView list=(ListView)MobileBottomSheet.last.content;
        check(list.adapter.getCount()==10000 && list.selected==18 && list.footer!=null,"large list and selection");
        check(list.adapter.getItemViewType(18)!=list.adapter.getItemViewType(0),"checkmark recycled into normal row");
        View row=list.adapter.getView(0,null,list);
        row.tap();check(menu.isShowing(),"rejected source must leave picker open");
        row=list.adapter.getView(9999,row,list);
        check("last".equals(((TextView)((ViewGroup)row).getChildAt(0)).text),"recycled label");
        row.tap();row.tap();check(!menu.isShowing() && actions[0]==2,"valid recycled choice must run once");
        EditText field=new EditText();field.setText("draft");
        MobileWebsiteDialog draft=new MobileWebsiteDialog(a).setView(field).setPositiveButton("核对",null).show();
        draft.getButton(POS).setOnClickListener(v->new MobileWebsiteDialog(a).setMessage("preview")
            .setPositiveButton("提交",(d,i)->actions[0]++).show());
        draft.getButton(POS).tap(); MobileBottomSheet.last.back();
        check(draft.isShowing() && "draft".equals(field.text) && actions[0]==2,"back preserves parent form");
        menu=new MobileWebsiteDialog(a).setPositiveButton(null,null)
            .setNeutralButton("退出",(d,i)->actions[0]++).show();
        check(menu.getButton(POS)==null,"absent positive action");
        a.session.epoch++;menu.getButton(NEU).tap();
        check(actions[0]==2 && !menu.isShowing() && !draft.isShowing(),"account switch");
        for(int i=0;i<5;i++) {
            RecoverySheets screens=new RecoverySheets(a);
            screens.progress.setOnCancelListener(d->screens.dismiss()).show();
            MobileBottomSheet.SheetHandle progress=MobileBottomSheet.last;
            MobileWebsiteDialog choice=screens.nextChoice().setPositiveButton("确认",(d,w)->actions[0]++)
                .setOnCancelListener(d->cancel[0]++).show();
            MobileBottomSheet.SheetHandle old=MobileBottomSheet.last;
            if(i==0) progress.back();
            else if(i==1) {a.session.epoch++;screens.dismiss();}
            else if(i==2) {screens.nextChoice().show();check(!old.active,"new choice replaces old");screens.dismiss();}
            else if(i==3) {old.back();check(progress.active && cancel[0]==2,"continue after back");screens.dismiss();}
            else screens.dismiss();
            choice.getButton(POS).tap();old.back();old.detach();progress.detach();
            check(!old.active && !progress.active && actions[0]==2 && cancel[0]==(i<3?1:2),
                "expired decision must not survive or continue search "+i);
        }
        for(int change=0;change<5;change++) {
            MobileBottomSheet.confirm=null;
            MobileRouteScoreSheet.show(a);
            MobileBottomSheet.pick.accept(0);
            ViewGroup detail=(ViewGroup)MobileBottomSheet.last.content;
            detail.getChildAt(2).tap();
            check(MobileBottomSheet.confirm!=null && MobileLineJournal.resets==0,"reset requires confirmation");
            if(change==0)continue;
            if(change==1)a.session.epoch++;
            if(change==2)MobileLineJournal.net="B";
            if(change==3)a.config=new Cms.Config();
            MobileBottomSheet.confirm.run();
            check(MobileLineJournal.resets==(change==4?1:0),"stale reset "+change);
        }
        a.dead=true;
        check(!new MobileWebsiteDialog(a).show().isShowing(),"destroyed activity");
        System.out.println("PASS CT-59 sheet lifecycle and recovery ("+count+" checks)");
    }
}
interface DialogConstants {
    int POS=DialogInterface.BUTTON_POSITIVE,NEG=DialogInterface.BUTTON_NEGATIVE,NEU=DialogInterface.BUTTON_NEUTRAL;
}
"""

catalog = source("CatalogScreen")
owner = catalog[catalog.index("    private static final class RecoverySheets"):
                catalog.index("    private static void resumeHistoryFromAlternativeSources(")]
adapter = "\n".join(line for name in ("MobileWebsiteDialog", "MobileRouteScoreSheet")
                    for line in source(name).splitlines() if not line.startswith(("package ", "import ")))
with tempfile.TemporaryDirectory(prefix="ct59-") as tmp:
    fixture = Path(tmp) / "SheetProbe.java"
    fixture.write_text(HOST.replace("/* RECOVERY */", owner) + adapter, "utf8")
    jdk = resolve_jdk_bin()
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-d", tmp, fixture], check=True)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", tmp, "com.cloud.movie.SheetProbe"], check=True)

def normalized(name):
    return " ".join(source(name).split()).replace(" .", ".").replace("( ", "(")


# Deliberately scope checks to the CloudTV additions. Upstream dialogs remain independent.
for name in ("MobileLibraryPage", "MobileGroupSeparation", "MobileHistorySettings",
             "MobileWebsiteDriveAccess", "MobileWebsiteSources", "MobileSettingsActions",
             "MobileSourceEditor", "MobileRouteScoreSheet", "MobileFavoriteScope", "ViewingLibrary",
             "MobileTvCloud", "MobileTvRemote", "CatalogScreen"):
    text = source(name)
    assert "new MobileWebsiteDialog(" in text, name
    assert "AlertDialog.Builder" not in text and "AppDialog.Builder" not in text, name

for name, title in (("MobileSearchPage", "选择来源"), ("GlobalSearchScreen", "选择来源"),
                    ("MobileRootShell", "片源与账号"), ("SourcePicker", "选择片源库")):
    assert 'new MobileWebsiteDialog(a).setTitle("' + title + '")' in normalized(name), name
assert "new MobileWebsiteDialog(a)" in source("FavoritesScreen").split("    void manage(")[1]
assert normalized("CatalogScreen").count("sheets.nextChoice()") == 5 and "sheets.progress" in catalog
assert catalog.index("sheets.dismiss();") < catalog.index("if (coordRef[0] != null)")
assert 'MobileBottomSheet.showConfirm(a, "重置此源评分"' in normalized("MobileRouteScoreSheet")
assert 'MobileBottomSheet.showConfirm(a, "取消追剧？"' in normalized("MobileLibraryPage")
assert 'title.showDropDown()' not in normalized("MobileLibraryPage")
assert 'showPlayerHandle(a, "选集", panel.content(), false' in normalized("WatchEpisodePanel")
assert 'extends Dialog' not in normalized("WatchEpisodePanel")
assert 'MobileBottomSheet.showHandle(' in source("AccountPanel")
assert 'MobileBottomSheet.showHandle(' in source("MobileDanmuPicker")
assert 'MobileBottomSheet.showPicker(' in source("MobileWatchPage")
assert 'MobileBottomSheet.showHandle(' in source("MobileSettingsScreen")
assert 'MobileBottomSheet.showPicker(' in source("CloudTvMobilePanel")
print("PASS CT-59 menu, confirmation, form, player and recovery wiring")
