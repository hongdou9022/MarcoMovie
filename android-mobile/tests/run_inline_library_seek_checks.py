"""Check the inline player's user seek integration and checkpoint guards."""
from pathlib import Path

source = (Path(__file__).resolve().parents[1] /
          "src/main/java/com/cloud/movie/MobileInlinePlayer.java").read_text(encoding="utf8")
source = " ".join(source.split()).replace("( ", "(").replace(" .", ".")
listener = source.split("public void onStopTrackingTouch(SeekBar b)", 1)[1].split(
    "bottomBar.addView(seekBar", 1
)[0]
assert "int target = b.getProgress()" in listener
assert "!a.privateMode && !a.switchingPrivacy" in listener
assert "entry.site = site.key" in listener
assert "entry.id = video.id" in listener
assert "entry.episode = rawEpisode.name" in listener
assert "entry.index = resolveEpisodeIndex(activeLine, rawEpisode)" in listener
assert listener.index("ViewingLibrary.userSeek(a, entry, target)") < listener.index(
    "player.seekToFast(target)"
)
assert "player != seekingPlayer" in listener and "episodeToken != seekingEpisode" in listener
assert "a.privateMode" in listener.split("a.ui.postDelayed", 1)[1]
assert "Math.abs((long) position - target) <= 3000" in listener
assert "saveHistoryProgress(Math.max(0, position), duration, true)" in listener
assert "checkpointPolicy.shouldWrite(now, pos, dur, epKey, force)" in source
print("PASS inline seek identity, privacy, player generation and checkpoint guards")
