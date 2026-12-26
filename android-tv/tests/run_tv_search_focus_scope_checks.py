"""Drive the TV search filter and focus methods across RecyclerView binding delays."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "android-tv/src/main/java/com/cloud/movie/tv/GlobalSearchScreen.java"


def methods(source):
    def section(start, end):
        left = source.index(start)
        return source[left:source.index(end, left)]

    focus = "private void cancelResultFocus(" if "private void cancelResultFocus(" in source else "private void focusRestoredCard("
    return (HARNESS.replace("SELECT_FILTER", section("void selectFilter(final String key)", "void focusSelectedResults()"))
            .replace("FOCUS_METHODS", section(focus, "void styleFilter("))
            .replace("LOOKUP", section("int indexOfTag(String fullTag)", "@Override")))


HARNESS = r'''
import java.util.*;
public class SearchFocusCheck {
    static int checks;
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    static class Hit {
        String key;
        Hit(String s) { key = s; }
        String stableKey() { return key; }
    }
    static class TvSearchPosterAdapter {
        List<Hit> items = new ArrayList<>(Arrays.asList(new Hit("first"), new Hit("second")));
        int getItemCount() { return items.size(); }
        LOOKUP
    }
    static class View {
        String key;
        boolean shown = true;
        int requests;
        View(String key) { this.key = key; }
        String getTag() { return "global-result:" + key; }
        boolean isShown() { return shown; }
        boolean requestFocus() { requests++; return true; }
    }
    static class RecyclerView {
        static class ViewHolder {
            View itemView;
            ViewHolder(View v) { itemView = v; }
        }
        ArrayDeque<Runnable> posts = new ArrayDeque<>();
        Map<Integer,ViewHolder> bound = new HashMap<>();
        ViewHolder findViewHolderForAdapterPosition(int pos) { return bound.get(pos); }
        View bind(int pos, String key) {
            View card = new View(key);
            bound.put(pos, new ViewHolder(card));
            return card;
        }
        void post(Runnable task) { posts.add(task); }
        void tick() { posts.remove().run(); }
        void drain() {
            int limit = 10;
            while (!posts.isEmpty() && --limit > 0) tick();
            if (!posts.isEmpty()) throw new AssertionError("unbounded focus retries");
        }
        void scrollTo(int x, int y) {}
    }
    static class Layout {
        int lastPos, lastOff, moves;
        void scrollToPositionWithOffset(int pos, int off) { lastPos = pos; lastOff = off; moves++; }
    }
    static class Activity {
        boolean isTvDevice() { return true; }
        int dp(int value) { return value; }
    }
    static class SourceResult {
        List<Hit> videos;
        SourceResult pages;
        boolean hasMore() { return false; }
    }
    final Activity a = new Activity();
    int searchSerial, filterSwitchSerial, resultFocusSerial, shownLimit;
    boolean closed, pendingRestoredResultFocus, focusNewResults, pendingPaginationFocus, deferredRerankPending;
    String activeFilter = "A";
    RecyclerView tvResultRecycler = new RecyclerView(), resultScroll;
    Layout tvResultLayout = new Layout();
    TvSearchPosterAdapter tvResultAdapter = new TvSearchPosterAdapter();
    Map<String, Integer> sourceLimits = new HashMap<>(), sourceScrollPos = new HashMap<>(),
            sourceScrollOffset = new HashMap<>(), sourceScroll = new HashMap<>();
    Map<String,SourceResult> results = new HashMap<>();
    List<Hit> displayed = new ArrayList<>(), displayedItems = new ArrayList<>();
    boolean current() { return !closed; }
    void rememberSourcePosition() {}
    void renderFilters() {}
    void updateResultHeader() {}
    void renderResults() {}
    void resetGrid() {}
    void loadNextPage() {}

    SELECT_FILTER
    FOCUS_METHODS

    void start(boolean restore) {
        if (restore) focusRestoredCard(1, 0, -23);
        else focusCardAt(1);
    }
    static void switchWhileBinding(boolean restore, boolean secondTick, boolean returnToA) {
        SearchFocusCheck h = new SearchFocusCheck();
        h.start(restore);
        if (secondTick) h.tvResultRecycler.tick();
        h.selectFilter("B");
        if (returnToA) h.selectFilter("A");
        // The two filters can contain the very same stable result.
        View card = h.tvResultRecycler.bind(1, "second");
        int moves = h.tvResultLayout.moves;
        h.tvResultRecycler.tick();
        check(card.requests == 0 && h.tvResultLayout.moves == moves, "old filter stole focus or scroll");
        h.tvResultRecycler.drain();
        check(!h.pendingRestoredResultFocus && card.requests == 0, "stale restoration after switch");
    }
    public static void main(String[] args) {
        for (boolean restore : new boolean[]{false,true}) {
            for (boolean delayed : new boolean[]{false,true}) {
                switchWhileBinding(restore, delayed, false);
                switchWhileBinding(restore, delayed, true);

                SearchFocusCheck h = new SearchFocusCheck();
                h.start(restore);
                if (restore) check(h.tvResultLayout.lastPos == 0 && h.tvResultLayout.lastOff == -23,
                        "saved scroll offset");
                if (delayed) h.tvResultRecycler.tick();
                check(h.pendingRestoredResultFocus == restore, "pending only on restoration");
                View correct = h.tvResultRecycler.bind(1, "second");
                h.tvResultRecycler.drain();
                check(correct.requests == 1 && !h.pendingRestoredResultFocus, "normal delayed focus");

                h = new SearchFocusCheck();
                h.start(restore);
                if (delayed) h.tvResultRecycler.tick();
                Collections.swap(h.tvResultAdapter.items, 0, 1);
                View moved = h.tvResultRecycler.bind(0, "second");
                View other = h.tvResultRecycler.bind(1, "first");
                h.tvResultRecycler.drain();
                check(moved.requests == 1 && other.requests == 0, "late rerank follows stable identity");

                for (String reason : Arrays.asList("query", "close", "adapter", "removed", "hidden", "recycled")) {
                    h = new SearchFocusCheck();
                    h.start(restore);
                    if (delayed) h.tvResultRecycler.tick();
                    View stale = h.tvResultRecycler.bind(1, "second");
                    switch (reason) {
                        case "query": h.searchSerial++; break;
                        case "close": h.closed = true; break;
                        case "adapter": h.tvResultAdapter = new TvSearchPosterAdapter(); break;
                        case "removed": h.tvResultAdapter.items.remove(1); break;
                        case "hidden": stale.shown = false; break;
                        case "recycled": stale.key = "different"; break;
                    }
                    h.tvResultRecycler.drain();
                    check(stale.requests == 0 && !h.pendingRestoredResultFocus, reason);
                }
            }
            SearchFocusCheck h = new SearchFocusCheck();
            View visible = h.tvResultRecycler.bind(1, "second");
            h.start(restore);
            check(visible.requests == 1 && h.tvResultRecycler.posts.isEmpty(), "already visible");
        }
        SearchFocusCheck h = new SearchFocusCheck();
        h.focusRestoredCard(1, 0, -10);
        h.focusRestoredCard(0, 0, -5);
        h.tvResultRecycler.tick();
        check(h.pendingRestoredResultFocus, "old callback must not clear newer restoration");
        View latest = h.tvResultRecycler.bind(0, "first");
        h.tvResultRecycler.drain();
        check(latest.requests == 1 && !h.pendingRestoredResultFocus, "newest focus wins");

        h = new SearchFocusCheck();
        h.selectFilter("B");
        h.selectFilter("A");
        h.sourceScrollOffset.put("B", -35);
        h.selectFilter("B");
        h.tvResultRecycler.drain();
        check(h.tvResultLayout.moves == 1 && h.tvResultLayout.lastOff == -35, "only latest scroll survives");
        System.out.println("PASS " + checks + " TV search focus and filter checks");
    }
}
'''


def run(source):
    jdk = resolve_jdk_bin()
    build = ROOT / "android-tv/build"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct49-focus-", dir=build) as directory:
        work = Path(directory)
        harness = work / "SearchFocusCheck.java"
        harness.write_text(methods(source), encoding="utf-8")
        subprocess.run([str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-d", str(work),
                        str(harness)], cwd=ROOT, check=True)
        subprocess.run([str(jdk / ("java" + SUFFIX)), "-cp", str(work), "SearchFocusCheck"],
                       cwd=ROOT, check=True)


if __name__ == "__main__":
    run(SOURCE.read_text(encoding="utf-8"))
