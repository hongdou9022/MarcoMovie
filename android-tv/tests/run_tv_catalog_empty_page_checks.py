"""Execute CatalogScreen.videos and its real paging/folder paths with inert UI stubs."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "android-tv/src/main/java/com/cloud/movie/tv/CatalogScreen.java"


def extract_method(source, signature):
    start = source.index(signature)
    opening = source.index("{", start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


HARNESS = r'''
import java.util.*;
public class CatalogEmptyPageCheck {
  interface Click { void run(View v); }
  interface Focus { void run(View v, boolean focused); }
  static class View {
    Object tag; Click click; List<View> children = new ArrayList<>();
    View() {} View(MainActivity a) {}
    void setTag(Object t) { tag=t; }
    void setPadding(int a,int b,int c,int d) {}
    void setFocusable(boolean b) {} void setFocusableInTouchMode(boolean b) {}
    void setClickable(boolean b) {} void setContentDescription(String s) {}
    void setBackgroundColor(int c) {}
    void setOnClickListener(Click c) { click=c; }
    void setOnFocusChangeListener(Focus f) {}
    View find(String wanted) {
      if(wanted.equals(tag))return this;
      for(View child:children){View found=child.find(wanted);if(found!=null)return found;}
      return null;
    }
  }
  static class LinearLayout extends View {
    static class LayoutParams {
      int rightMargin;
      LayoutParams(int w,int h) {} LayoutParams(int w,int h,float weight) {}
      void setMargins(int a,int b,int c,int d) {}
    }
    void setClipChildren(boolean b) {} void setClipToPadding(boolean b) {}
    void setGravity(int g) {}
    void addView(View v) { children.add(v); }
    void addView(View v,LayoutParams p) { children.add(v); }
  }
  static class FrameLayout extends LinearLayout {
    static class LayoutParams extends LinearLayout.LayoutParams {
      LayoutParams(int w,int h) {super(w,h);}
    }
  }
  static class ImageView extends View { ImageView(MainActivity a) {} }
  static class TextView extends View {
    void setTypeface(Object o,int i) {} void setMaxLines(int i) {}
    void setEllipsize(Object o) {} void setGravity(int i) {}
  }
  static class Button extends TextView { Runnable action; }
  static class Gravity { static int TOP=1,CENTER_HORIZONTAL=2,CENTER_VERTICAL=3; }
  static class Typeface { static int BOLD=1; }
  static class TextUtils {
    static boolean isEmpty(String s){return s==null||s.isEmpty();}
    static class TruncateAt {static Object END=new Object();}
  }
  static class TvV17Theme {static int TEXT=1,SURFACE_CARD=2,MUTED=3;}
  static class PlaybackControls {static void resetTvSessionSpeed(){}}
  static class TvLayoutPolicy {static int catalogColumns(float w,int f,boolean p){return 4;}}
  static class UiCompat {static void setDefaultFocusHighlightEnabled(View v,boolean b){}}
  static class FocusMotion {static void style(Object... ignored){}}
  static class SourceController {
    static boolean isConfigOrNetdiskActionCard(Cms.Site s,Cms.Video v){return false;}
  }
  static class AlistEngine {static String PREFIX="alist://";}
  static class TvV17PosterCard {
    static void artwork(MainActivity a,ImageView v) {}
    static FrameLayout wrapArtworkWithDoubanBadge(MainActivity a,ImageView v,Cms.Video x,boolean b){
      return new FrameLayout();
    }
    static void attachDoubanBadge(MainActivity a,FrameLayout v,Cms.Video x) {}
    static void focus(MainActivity a,View v,TextView t,boolean b) {}
  }
  static class Cms {
    static class Site {String key="source",name="fixture",api="https://example.test";}
    static class Video {
      String id="film",title="Film",poster="",remarks="",tag="";
      List<Object> lines=new ArrayList<>();
    }
    static class Listing {List<Video> videos=new ArrayList<>();int pageCount=1;}
    static Listing category,detail;
    static Listing listing(String raw)throws Exception {
      if("fail".equals(raw))throw new Exception("fixture category failure");
      return "detail".equals(raw)?detail:category;
    }
  }
  static class TvDriveSearch {
    static int calls;
    static void filter(MainActivity a,Cms.Site site,List<Cms.Video> hits){
        calls++;
        hits.removeIf(v -> "unconfigured-drive".equals(v.id));
    }
  }
  static class SourceEngine {
    int categoryPage=-1,searchPage=-1,detailCalls;String categoryId,searchTerm;
    String categoryRaw="category";
    String category(String c,int p){categoryId=c;categoryPage=p;return categoryRaw;}
    String search(String s,int p){searchTerm=s;searchPage=p;return "category";}
    String detail(String id){detailCalls++;return "detail";}
  }
  interface Work<T>{T run()throws Exception;}
  interface Done<T>{void accept(T value);}
  static class MainActivity {
    static int WHITE=1;int formFactor,restores,opens,backCalls;
    boolean historyOpen;String savedTag;View focused,tvInitialFocus;
    LinearLayout body=new LinearLayout();SourceEngine engine=new SourceEngine();
    Cms.Video openedDetail;List<String> paragraphs=new ArrayList<>();
    Screen current=new Screen(()->{});
    static class Screen {Runnable render;Screen(Runnable r){render=r;}}
    static class Metrics {float density=1f;}
    static class Resources {Metrics getDisplayMetrics(){return new Metrics();}}
    boolean isTvDevice(){return true;}boolean isPortrait(){return false;}
    int dp(float n){return Math.round(n);}int windowWidth(){return 1920;}
    Resources getResources(){return new Resources();}
    void renderPage(String a,String b){body=new LinearLayout();tvInitialFocus=null;}
    void onBackPressed(){backCalls++;}
    LinearLayout row(){return new LinearLayout();}LinearLayout vertical(){return new LinearLayout();}
    TextView text(String s,float size,int color){return new TextView();}
    void paragraph(String s){paragraphs.add(s);}void poster(String s,ImageView v){}
    SourceEngine engine(Cms.Site s){return engine;}
    void openListing(Cms.Site s,Cms.Video v){}
    void detail(Cms.Site s,Cms.Video v){openedDetail=v;}
    void open(Screen s,boolean history){opens++;historyOpen=history;current=s;s.render.run();}
    void restore(Screen s){restores++;View saved=savedTag==null?null:body.find(savedTag);
      focused=saved!=null?saved:tvInitialFocus;}
    <T>void load(String label,Work<T> work,Done<T> done){
      try{done.accept(work.run());}catch(Exception e){throw new RuntimeException(e);}
    }
  }
  static Button buildHeaderPill(MainActivity a,String label,String tag,Runnable action){
    Button b=new Button();b.setTag(tag);b.action=action;return b;
  }
  static void addModernHeader(MainActivity a,String title,String meta,View...actions){
    for(View action:actions)a.body.addView(action);
  }
  REAL_METHODS
  static int assertions;
  static void check(boolean value,String name){
    assertions++;if(!value)throw new AssertionError(name);
  }
  static MainActivity render(int page,int total,int count,String saved,String search){
    Cms.category=new Cms.Listing();Cms.category.pageCount=total;Cms.detail=null;
    for(int i=0;i<count;i++)Cms.category.videos.add(new Cms.Video());
    MainActivity a=new MainActivity();a.savedTag=saved;
    videos(a,new Cms.Site(),"", "Title",page,search);return a;
  }
  static Button button(MainActivity a,String tag){return (Button)a.body.find(tag);}
  public static void main(String[] args){
    MainActivity a=render(2,3,0,null,null);
    check(button(a,"previous")!=null&&button(a,"next")!=null,"empty middle keeps both routes");
    check(a.restores==1&&a.focused==button(a,"previous"),"empty middle defaults to previous");
    button(a,"next").action.run();
    check(a.engine.categoryPage==3&&!a.historyOpen,"next opens page 3 without adding history");
    a=render(2,3,0,null,null);button(a,"previous").action.run();
    check(a.engine.categoryPage==1,"previous opens page 1");
    a=render(3,3,0,null,null);
    check(button(a,"previous")!=null&&button(a,"next")==null,"empty final page can go back");
    check(a.focused==button(a,"previous"),"empty final page defaults to previous");
    a=render(1,3,0,null,null);
    check(button(a,"previous")==null&&button(a,"next")!=null,"empty first page can continue");
    check(a.focused==button(a,"next"),"empty first page defaults to next");
    a=render(1,1,0,null,null);
    check(a.focused==button(a,"catalog-back"),"single empty page defaults to back");
    a=render(2,3,0,"next",null);
    check(a.focused==button(a,"next"),"saved next focus overrides empty-page fallback");
    a=render(2,3,0,"catalog-back",null);
    check(a.focused==button(a,"catalog-back"),"saved back focus overrides empty-page fallback");
    a=render(2,3,1,null,null);
    check(a.body.find("primary")!=null&&a.focused==a.body.find("primary"),"ordinary page keeps poster default");
    check(button(a,"previous")!=null&&button(a,"next")!=null,"ordinary paging unchanged");
    a=render(2,3,0,null,"query");button(a,"next").action.run();
    check(a.engine.searchPage==3&&"query".equals(a.engine.searchTerm),"search keyword survives pagination");
    Cms.category=null;Cms.detail=null;a=new MainActivity();
    videos(a,new Cms.Site(),"","Title",2,null);
    check(a.restores==0&&button(a,"previous")==null,"null listing retains existing exit");
    Cms.category=new Cms.Listing();Cms.detail=new Cms.Listing();
    Cms.Video folderDetail=new Cms.Video();folderDetail.id="";folderDetail.title="";
    folderDetail.tag="folder";folderDetail.lines.add(new Object());Cms.detail.videos.add(folderDetail);
    a=new MainActivity();videos(a,new Cms.Site(),"folder-id","Folder title",1,null);
    check(a.openedDetail==folderDetail&&a.engine.detailCalls==1,"empty folder still probes detail");
    check("folder-id".equals(folderDetail.id)&&"Folder title".equals(folderDetail.title)&&folderDetail.tag.isEmpty(),
      "folder detail normalizes identity/title and prevents routing loop");
    check(button(a,"next")==null&&a.restores==0&&!a.historyOpen,"folder detail bypasses empty paging");
    a=new MainActivity();a.engine.categoryRaw="fail";
    videos(a,new Cms.Site(),"folder-id","Folder title",1,null);
    check(a.openedDetail==folderDetail,"category error still allows playable folder detail fallback");
    check(TvDriveSearch.calls>0,"single-site search applies the drive policy");
  System.out.println("PASS "+assertions+" actual TV catalog/paging/folder checks");
  }
}
'''


def main():
    source = SOURCE.read_text(encoding="utf8")
    methods = "\n".join(extract_method(source, signature) for signature in (
        "    static Cms.Video probeEmptyFolderDetail(",
        "    static void videos(",
        "    private static View addVideoPaging(",
    ))
    java = resolve_jdk_bin()
    # Keep generated sources/classes inside this worktree even if TEMP points elsewhere.
    work_root = ROOT / "android-tv/build"
    work_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct49-catalog-", dir=work_root) as temporary:
        work = Path(temporary)
        harness = work / "CatalogEmptyPageCheck.java"
        harness.write_text(HARNESS.replace("REAL_METHODS", methods), encoding="utf8")
        subprocess.run([str(java / ("javac" + SUFFIX)), "-encoding", "UTF-8",
                        "-d", str(work), str(harness)], check=True)
        subprocess.run([str(java / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp",
                        str(work), "CatalogEmptyPageCheck"], check=True)


if __name__ == "__main__":
    main()
