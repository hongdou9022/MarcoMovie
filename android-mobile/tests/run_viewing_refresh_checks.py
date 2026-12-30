"""Guard ordering of explicit sync and conflict UI refreshes."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie"
library = (src / "ViewingLibrary.java").read_text("utf-8")
notify = library.split("private void runAndNotify(", 1)[1].split("static void show(", 1)[0]
assert notify.index('setting + "retry"') < notify.index("IO.execute(")
assert notify.index("run();") < notify.index("runOnUiThread") < notify.index("a.current != screen") < notify.index("check();") < notify.index("updated.run()")
choices = library.split("private void progressChoices(", 1)[1].split("private static final class ProgressChoice", 1)[0]
assert choices.index("WatchHistory.STORAGE_EXECUTOR.execute") < choices.index("raw.getAll()") < choices.index("a.ui.post(") < choices.index("currentScreen(screen)") < choices.index("showProgressChoices(")
for action in ("confirmHistory", "showProgressChoices", "resolve"):
    body = library.split("private void " + action + "(", 1)[1].split("    private ", 1)[0]
    assert "runAndNotify(updated)" in body, action
assert 'remove(setting+"play."+k)' in "".join(library.split())
assert 'WorkerPreferences.persist(ed)' in library.split("private void resolve(", 1)[1].split("private void confirmOfflineMerge(", 1)[0]
projection = library.split("String previousHistory =", 1)[1].split("private void run()", 1)[0]
assert projection.index("WorkerPreferences.persist(ed)") < projection.index("WatchHistory.bumpRevision()")
assert "shell.refreshDynamicPill(false)" in (src / "MobileLibraryPage.java").read_text("utf-8")
print("PASS viewing sync projection and callback ordering")
