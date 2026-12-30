"""Guard inline close -> committed history -> visible detail controls integration."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie"
detail = (root / "MobileDetailScreen.java").read_text(encoding="utf8")
player = (root / "MobileInlinePlayer.java").read_text(encoding="utf8")

close = player.split("void closeAndNotify()", 1)[1].split("void detach()", 1)[0]
assert close.index("detach(false)") < close.index("onClosed.run()")
detach = player.split("private void detach(boolean", 1)[1]
assert "flushHistoryProgress();" in detach

detail = " ".join(detail.split()).replace("( ", "(").replace(" .", ".")
closed = detail.split("new MobileInlinePlayer(", 1)[1].split("if (slot.getVisibility()", 1)[0]
assert "WatchHistory.STORAGE_EXECUTOR.execute" in closed
assert "a.ui.post" in closed
assert "a.privateMode" in closed and "a.switchingPrivacy" in closed
assert "a.inlinePlayer != null" in closed and "a.player != null" in closed
assert 'findViewWithTag("detail-play")' in closed
assert "button.getParent()" in closed and "((Runnable) refresh).run()" in closed

refresh = detail.split("// Refresh the existing controls", 1)[1].split(
    "// Late-resolved TMDB/Douban", 1
)[0]
assert "ticket != a.generation" in refresh and "a.current != screen" in refresh
assert "v != activeVideoRef[0]" in refresh and "curSite != activeSiteRef[0]" in refresh
assert "a.watchHistory()" in refresh
assert "resolvePrimaryPlayAction" in refresh and "resolveCrossSourcePlayAction" in refresh
assert "bindPrimaryPlayButton(a, curSite, v, playBtn, action, cross)" in refresh
assert "bmInfoRef[0].setText(summary)" in refresh
assert "present.accept" not in refresh
print("PASS inline close refreshes detail summary and play action from committed history")
