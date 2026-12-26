"""Regression checks for website viewing sync and disabled WebDAV entry points."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "src/main/java/com/cloud/movie/tv"
dialog = (SRC / "CloudSyncDialog.java").read_text(encoding="utf8")

def method(name):
    match = re.search(r"(?m)^    (?:private |public |static |synchronized )+[\w.<>]+\s+" + name + r"\s*\([^{}]*?\)(?:\s+throws\s+Exception)?\s*\{", dialog)
    assert match, name
    depth = 0
    tokens = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|[{}]')
    for token in tokens.finditer(dialog, match.end() - 1):
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return dialog[match.end():token.start()]
    raise AssertionError("unclosed " + name)

assert "ViewingLibrary.show(a, onUpdated)" in method("show")
assert "ViewingLibrary.flush(a)" in method("scheduleAutoPush")
assert "if (immediate" in method("scheduleAutoPush")
for name in ("pushOnExit", "pullOnStartup"):
    body = method(name)
    assert not re.search(r"runWebdav|CloudSync\.|ViewingLibrary\.flush", body), name
assert "runWebdavSyncInternal" not in method("runWebdavSync")
assert "WebDAV 绑定已停用" in method("lanBindHandler")
assert "runLanPeerSync" in method("runLanWebdavBindAndSync")
assert "CloudSync.syncLanPeer" in dialog
for name in ("mergeAndPersistLocal", "exportCurrentPayload"):
    body = method(name)
    assert "TvScopedLibrary.forLan(a, a.getSharedPreferences(Prefs.FILE, 0))" in body, name
    assert "prefs = a.prefs" not in body, name
assert 'syncHist ? prefs.getString(Prefs.SYNC_TOMBSTONES, "") : ""' in method("exportCurrentPayload")
for name in ("onHistoryDeleted", "onHistoryCleared", "onFavoriteToggled"):
    assert "Tombstones." not in method(name), name
if ROOT.name == "android-mobile":
    for name in ("removeHistoriesWithTombstoneSync", "clearHistoryWithTombstoneSync",
                 "toggleFavoriteWithTombstoneSync", "removeFavoriteWithTombstoneSync"):
        body = method(name)
        assert "prefs.edit()" in body and "Tombstones." not in body, name
else:
    assert "Tombstones." not in method("onHistoriesDeleted")
    # Only explicit, confirmed public removals can publish a LAN deletion.
    removal = (SRC / "TvLanRemoval.java").read_text(encoding="utf8")
    activity = (SRC / "MainActivity.java").read_text(encoding="utf8")
    favorite = (SRC / "FavoritesScreen.java").read_text(encoding="utf8")
    assert "TvLanRemoval.confirmHistory(this, target, keys, onUiComplete)" in activity
    assert "TvLanRemoval" not in activity.split("void clearWatchHistory()", 1)[1].split(
            "void removeWatchHistoryEntry(", 1)[0]
    assert "TvLanRemoval" not in (SRC / "WatchHistory.java").read_text(encoding="utf8")
    for code in (removal, favorite):
        assert "!a.privateMode" in code and "CloudTvTvStation.of(a).generation()" in code
        assert "WatchHistory.restoreEpoch()" in code and "下次局域网同步" in code
    assert "WorkerPreferences.persist" in removal and "ViewingLibrary." not in removal
    assert "TvLanRemoval.delete(" in favorite and "if (TvLanRemoval.publicKey(site))" in favorite
    settings = (SRC / "MobileIosSettings.java").read_text(encoding="utf8")
    assert '"立即执行 WebDAV 云同步"' not in settings
    assert '"观看与收藏变更后自动云同步"' not in settings
print("PASS website viewing sync entry points and WebDAV isolation", ROOT.name)
