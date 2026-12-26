"""Run the actual home delivery/footer/auto-load bodies with sparse CMS pages. No Android device."""
from pathlib import Path
import argparse
import re
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "android-mobile/src/main/java/com/cloud/movie/MobileHomePage.java"


def block(source, marker):
    start = source.index("{", source.index(marker))
    depth, end = 1, start + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start + 1:end - 1]


def method(source, signature):
    return signature + " {" + block(source, signature) + "}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=SOURCE)
    args = parser.parse_args()
    source = args.source.read_text(encoding="utf-8")
    middle = re.search(r"}\s*else\s*\{\s*List<Cms.Video> rawFresh =", source)
    if middle is None:
        raise AssertionError("Missing subsequent page handler")
    delivery = block(source, middle.group())
    first_start = source.index("loadedPage[0] = 1;", source.index("currentVideos.addAll(displayFresh);"))
    first = source[first_start:source.index("boolean emptyFirst", first_start)]
    continuation = block(source, "final Runnable showPagingContinue =") if "final Runnable showPagingContinue =" in source else ""
    footer = block(source, "final Runnable syncPagingFooter =")
    auto = block(source, "final Runnable maybeAutoLoadNextPage =")
    helpers = "\n".join(method(source, signature) for signature in (
        "static String videoDedupeKey(Cms.Video v)",
        "static List<Cms.Video> filterUnseenVideos(List<Cms.Video> incoming, Set<String> seenKeys)",
    ))
    for name in ("canAutoLoadNextPage", "isNearScrollBottom"):
        start = source.index("static boolean " + name + "(")
        signature = source[start:source.index("{", start)].strip()
        helpers += "\n" + method(source, signature)
    harness = r'''
import java.util.*;
public class SparseHomeCheck {
 static class Cms {
  static class Video {String id="", title="", poster=""; Video(String id){this.id=id;}}
  static class Listing {List<Video> videos=new ArrayList<>(); int pageCount; boolean hasExplicitPageCount;}
 }
 static class View {
  static int VISIBLE=0,GONE=8; int visibility=VISIBLE; String text=""; Click click;
  interface Click {void run(View v);}
  int getVisibility(){return visibility;} void setVisibility(int v){visibility=v;}
  void setText(String s){text=s;} void setTextColor(int c){} void setOnClickListener(Click c){click=c;}
  int getBottom(){return 700;}
 }
 static class Activity {boolean isFinishing(){return false;} int dp(int x){return x;}}
 static class UiCompat {static boolean isAttached(Object o){return true;}}
 static class Scroll {
  int y=200; boolean scrollable=true; List<Runnable> posts=new ArrayList<>();
  boolean canScrollVertically(int direction){return scrollable;}
  void post(Runnable r){posts.add(r);} int getScrollY(){return y;}
  int getChildCount(){return 1;} int getHeight(){return 600;} View getChildAt(int i){return new View();}
 }
 static class Palette {int textTertiary=0,accent=1;}
 static class VideoFilters {
  static boolean dropAll;
  static List<Cms.Video> apply(List<Cms.Video> v,Object d,Object f){return dropAll?new ArrayList<>():v;}
 }
 final Activity a=new Activity(); final Palette p=new Palette(); final Scroll sv=new Scroll();
 final View gridWrap=new View(),pagingFooter=new View(),statusView=new View(),clearFilterBtn=new View();
 final boolean isConfigSiteFinal=false;
 final boolean[] loadingMore={false},exhausted={false},failedNextPage={false},pageLoaded={true},
  hasExplicitPageCount={true},homeFromFirstCatFallback={false};
 final int[] loadedPage={1},totalPages={3},requestedPage={1},lastRawFreshCount={1},heroHeightRef={1},
  consecutiveEmptyDisplayPages={0};
 // The alias lets --source exercise the pre-fix callback without changing its Java body.
 final int[] consecutiveEmptyFilterPages=consecutiveEmptyDisplayPages;
 final Set<String> seenVideoKeys=new HashSet<>(); final List<Cms.Video> currentVideos=new ArrayList<>();
 final Map<String,String> selectedFilters=new HashMap<>(); String selectedCategoryId="category";
 final Object defsSnapshot=null,shell=null,site=null,heroHolder=null,heroAtmosphereView=null,
  historyWrap=null,curatedWrap=null;
 final Runnable[] applyHeroLayoutMode={()->{}};
 int rendered,loads;
 final Runnable[] fetchListing={()->loads++};
 final Runnable showPagingContinue=()->{CONTINUE};
 final Runnable syncPagingFooter=()->{FOOTER};
 final Runnable maybeAutoLoadNextPage=()->{AUTO};
 void presentVideos(Object... values){rendered++;}
 HELPERS
 void deliver(int pageToLoad,Cms.Listing listing){DELIVERY}
 void deliverFirst(Cms.Listing listing,List<Cms.Video> rawFresh,List<Cms.Video> displayFresh){FIRST}
 static int checks;
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);checks++;}
 static Cms.Listing page(int pages,boolean explicit,String... ids){
  Cms.Listing x=new Cms.Listing();x.pageCount=pages;x.hasExplicitPageCount=explicit;
  for(String id:ids)x.videos.add(new Cms.Video(id));return x;
 }
 static SparseHomeCheck make(){
  SparseHomeCheck h=new SparseHomeCheck();h.seenVideoKeys.add("id:first");
  h.currentVideos.add(new Cms.Video("first"));return h;
 }
 public static void main(String[] args){
  SparseHomeCheck h=make();h.deliver(2,page(3,true));
  check(!h.exhausted[0]&&h.loadedPage[0]==2&&h.totalPages[0]==3,"empty middle page preserves declared next page");
  h.maybeAutoLoadNextPage.run();check(h.loads==1&&h.requestedPage[0]==3,"continue at page 3, never repeat empty page 2");
  h.deliver(3,page(3,true,"third"));
  check(h.exhausted[0]&&h.currentVideos.size()==2&&h.rendered==1,"later content appears and explicit final page ends");
  h=make();h.deliver(2,page(3,true,"first"));
  check(!h.exhausted[0]&&h.currentVideos.size()==1,"all-duplicate middle page keeps old cards and allows next");
  h=make();h.deliver(2,page(2,true));
  check(h.exhausted[0]&&h.loadedPage[0]==2,"empty explicit last page ends");
  h=make();h.hasExplicitPageCount[0]=false;h.totalPages[0]=1;h.deliver(2,page(2,false));
  check(h.exhausted[0],"unknown page count still stops on empty page");
  h=make();h.hasExplicitPageCount[0]=false;h.totalPages[0]=1;h.deliver(2,page(2,false,"first"));
  check(h.exhausted[0],"unknown page count still stops on repeated page");
  h=make();h.deliver(2,page(2,false));
  check(!h.exhausted[0]&&h.totalPages[0]==3,"previous explicit total survives omitted count on middle page");
  h=make();h.totalPages[0]=100;h.sv.y=0;
  for(int i=2;i<=5;i++)h.deliver(i,page(100,true));
  check(!h.exhausted[0]&&h.consecutiveEmptyDisplayPages[0]==4,"four blank pages pause without lying about completion");
  check(h.pagingFooter.visibility==View.VISIBLE&&h.pagingFooter.click!=null,"manual continuation remains reachable");
  h.maybeAutoLoadNextPage.run();check(h.loads==0,"empty-page budget bounds automatic requests");
  h.pagingFooter.click.run(h.pagingFooter);
  check(h.loads==1&&h.requestedPage[0]==6&&h.consecutiveEmptyDisplayPages[0]==0,"manual continuation resumes next page");
  h=make();h.totalPages[0]=100;h.loadedPage[0]=3;h.sv.y=0;h.consecutiveEmptyDisplayPages[0]=2;
  h.maybeAutoLoadNextPage.run();check(h.loads==1,"short viewport can cross sparse pages after page 3");
  h=make();h.totalPages[0]=10;h.loadedPage[0]=3;h.sv.y=0;h.sv.scrollable=false;
  h.maybeAutoLoadNextPage.run();
  check(h.loads==0&&h.pagingFooter.click!=null,"short tablet content can continue past the automatic fill limit");
  h.pagingFooter.click.run(h.pagingFooter);
  check(h.loads==1&&h.requestedPage[0]==4,"short content continues on page 4");
  h=make();h.totalPages[0]=10;h.loadedPage[0]=3;h.sv.y=0;
  h.maybeAutoLoadNextPage.run();
  check(h.loads==0&&h.pagingFooter.click==null,"scrollable lists still wait for scrolling after filling");
  h=make();VideoFilters.dropAll=true;h.deliver(2,page(3,true,"filtered"));VideoFilters.dropAll=false;
  check(h.consecutiveEmptyDisplayPages[0]==1&&h.currentVideos.size()==1,"locally filtered empty page uses same bounded recovery");
  h.statusView.setVisibility(View.VISIBLE);h.clearFilterBtn.setVisibility(View.VISIBLE);h.deliver(3,page(3,true,"visible"));
  check(h.consecutiveEmptyDisplayPages[0]==0&&h.statusView.visibility==View.GONE&&h.clearFilterBtn.visibility==View.GONE,
   "later visible content clears stale empty-state hint");
  h=make();h.deliverFirst(page(3,true),new ArrayList<>(),new ArrayList<>());
  check(!h.exhausted[0]&&h.loadedPage[0]==1&&h.consecutiveEmptyDisplayPages[0]==1,
   "empty explicit first page still allows later pages");
  h.deliverFirst(page(1,false),new ArrayList<>(),new ArrayList<>());
  check(h.exhausted[0],"empty unknown first page still ends");
  h.deliverFirst(page(1,true,"first"),Arrays.asList(new Cms.Video("first")),Arrays.asList(new Cms.Video("first")));
  check(h.exhausted[0]&&h.consecutiveEmptyDisplayPages[0]==0,"single nonempty page has normal terminal state");
  h=make();h.loadingMore[0]=true;h.maybeAutoLoadNextPage.run();
  check(h.loads==0,"in-flight page cannot start another request");
  h.loadingMore[0]=false;h.failedNextPage[0]=true;h.maybeAutoLoadNextPage.run();
  check(h.loads==0,"failed page waits for explicit retry");
  System.out.println("PASS "+checks+" mobile home sparse-page behavior checks");
 }
}
'''.replace("HELPERS", helpers).replace("DELIVERY", delivery).replace("FIRST", first).replace(
        "CONTINUE", continuation).replace("FOOTER", footer).replace("AUTO", auto)
    build = ROOT / "android-mobile/build"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct49-home-", dir=build) as tmp:
        work = Path(tmp)
        java = work / "SparseHomeCheck.java"
        java.write_text(harness, encoding="utf-8")
        jdk = resolve_jdk_bin()
        subprocess.run([str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-d", str(work), str(java)], check=True, cwd=ROOT)
        subprocess.run([str(jdk / ("java" + SUFFIX)), "-Dfile.encoding=UTF-8", "-cp", str(work), "SparseHomeCheck"], check=True, cwd=ROOT)


if __name__ == "__main__":
    main()
