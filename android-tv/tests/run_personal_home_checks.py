"""Structural checks for local personal shortcuts on the managed home page.
Device focus behavior and actual playback require device verification.
"""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
source = (root / "src/main/java/com/pilipala/marcomovie/HomeScreen.java").read_text("utf8")
section = source.split("if (!a.privateMode && site != null && CloudTvManagedSites.tagged(site))", 1)[1].split("historyHost = a.vertical()", 1)[0]
assert "a.displayWatchHistory()" in section and "a.resumeHistory(resume)" in section
assert "new FavoritesScreen(a).show()" in section
assert "watching.setId(View.generateViewId())" in section
assert "favorites.setId(View.generateViewId())" in section
assert "personalHistory.setNextFocusRightId(personalFavorites.getId())" in source
assert "personalFavorites.setNextFocusLeftId(personalHistory.getId())" in source
assert "personalFavorites.setNextFocusDownId" in source
assert "sourceLibraryHost" in source and "renderCuratedFirstShelfRow" in source
print("PASS managed home local navigation and focus wiring")

assert "ViewingLibrary.continuing(a, a.displayWatchHistory())" in section
