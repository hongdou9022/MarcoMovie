"""AL13: keep the original home layout and the cloud-aware data paths separately."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]/"src/main/java/com/pilipala/marcomovie"
home=(root/"MobileHomePage.java").read_text("utf8")
for added in ("renderPersonalLinks", "personalLinks", "showPersonal"):
    assert added not in home, added
for kept in ("renderContinueWatchingStrip(a, historyWrap)", "ViewingLibrary.continuing(a, a.watchHistory())",
             "MobileHomeSections.ID_WATCH_HISTORY", "MobileRootShell.librarySubTab = 0",
             "MobileRootShell.openTab(a, MobileRootShell.TAB_LIBRARY)", "FavoritesScreen.posterWhenVisible"):
    assert kept in home, kept
assert home.index("body.addView(heroHolder") < home.index("body.addView(historyWrap")
for guard in ("observeContinueWatching(a, historyWrap, true)", "observeContinueWatching(a, historyWrap, false)",
              "Prefs.WATCH_HISTORY.equals(key)", "Prefs.HISTORY_CROSS_SOURCE_MERGE.equals(key)",
              "observed.registerOnSharedPreferenceChangeListener(listener)",
              "observed.unregisterOnSharedPreferenceChangeListener(listener)",
              "if (strip.isAttachedToWindow()) observer.onViewAttachedToWindow(strip);",
              "strip.removeCallbacks(refresh)", "current.key().equals(e.key())", "a.resumeHistory(current)"):
    assert guard in home, guard
print("PASS original mobile discovery layout, live history updates, exact card resume and lazy art")
