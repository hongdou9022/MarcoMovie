"""Guard ordering of explicit sync and conflict UI refreshes."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
library = (src / "ViewingLibrary.java").read_text("utf-8")
def method(action):
    return library.split("void " + action + "(", 1)[1].split("\n    }", 1)[0]


notify = method("runAndNotify")
assert notify.index('setting + "retry"') < notify.index("IO.execute(")
assert notify.index("run();") < notify.index("runOnUiThread") < notify.index("a.current != screen") < notify.index("check();") < notify.index("updated.run()")
barrier = method("afterHistory")
assert barrier.index("WatchHistory.STORAGE_EXECUTOR.execute") < barrier.index("IO.execute(work)")
save = method("saveChoice")
assert save.index("afterHistory(") < save.index("check();") < save.index("write.save();")
assert "currentScreen(screen)" in save
success = save.rsplit("a.ui.post(", 1)[1]
assert success.index("check();") < success.index("a.current != screen") < success.index("schedule(0)") < success.index("if (enabled()) runAndNotify(updated)")
for action in ("confirmHistory", "showProgressChoices", "resolve"):
    body = method(action)
    persist = ".apply()" if action=="confirmHistory" else "WorkerPreferences.persist("
    save = body[body.index("saveChoice("):]
    assert save.index("synchronized (raw)") < save.index(persist), action
    assert "runAndNotify(" not in body and "updated.run()" not in body, action
choices = method("progressChoices")
assert choices.index("afterHistory(") < choices.index("raw.getAll()") < choices.index("a.ui.post(") < choices.index("currentScreen(screen)") < choices.index("showProgressChoices(")
assert 'before.equals(raw.getString(k,null))' in "".join(method("showProgressChoices").split())
assert 'remove(setting+"play."+k)' in "".join(library.split())
print("PASS viewing sync projection and callback ordering")
