"""Offline guards for responsive settings choices (not a device rendering test)."""
from pathlib import Path
import re
import sys

path = Path(__file__).resolve().parents[1] / (
    "src/main/java/com/cloud/movie/tv/SettingsScreen.java"
)
source = Path(sys.argv[1]).read_text() if len(sys.argv) == 2 else path.read_text()
studio = source.split("private void addTvBackgroundStudioInline", 1)[1].split(
    "studioLp", 1
)[0]
assert re.search(r"if \(i % 2 == 0\).*?studioCard\.addView\(modeRow", studio, re.S), (
    "Four intrinsic-width mode pills share one row; long labels can push the last pill out."
)
assert "addStudioGridPill(modeRow, pill, i % 2)" in studio
assert "studioCard.addView(sLabel" in studio and "strengthRow.addView(sLabel" not in studio
assert "addStudioGridPill(strengthRow, sb, i)" in studio
grid = source.split("private void addStudioGridPill", 1)[1].split(
    "private void addTvBackgroundStudioInline", 1
)[0]
assert "pill.setSingleLine(false);" in grid
assert "new LinearLayout.LayoutParams(0, -2, 1f)" in grid
assert "setMarginStart" in grid and "row.addView(pill, size)" in grid
assert re.search(r"boolean inlineValue\s*=\s*tv\s*&&.*?fontScale <= 1.15f", source, re.S)
# 960×540 px at density 1.5 (640×360 dp), fontScale 1.5. Estimate CJK labels as
# one em per glyph. An exact Android text measurement is not needed for the
# old row: just fixed horizontal padding and the em budget overflow its pane.
width = 960
dp = lambda n: int(n * 1.5 + 0.5)
inner = width - 2 * min(dp(48), width // 18)
pane = inner - min(dp(274), inner * 31 // 100) - min(dp(22), inner // 32)
card = pane - 2 * dp(14) - dp(8) - dp(16) - 2 * dp(18)
glyph = 13.5 * 1.5 * 1.5
assert 21 * glyph + 8 * dp(16) + 3 * dp(10) > card
assert (card - dp(8)) // 2 - 2 * dp(8) >= 4 * glyph  # 7-character labels can wrap into two lines.
assert (card - 2 * dp(8)) // 3 - 2 * dp(8) >= 3 * glyph  # 4-character labels can wrap into two lines.
print("PASS: balanced, wrapping mode and strength rows, plus large-font stacked value guard")
