"""Pure geometry, plus Android settings entry and remote focus wiring guards."""
from pathlib import Path
import subprocess
import tempfile
from android_compile_support import resolve_jdk_bin, SUFFIX

base = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
java = resolve_jdk_bin()
with tempfile.TemporaryDirectory() as tmp:
    p = Path(tmp) / "PlacementChecks.java"
    p.write_text("""
package com.cloud.movie.tv;
class PlacementChecks {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        TvChoicePlacement.Bounds b;
        b = TvChoicePlacement.place(12,12,948,528,460,100,915,152,145,255,5,54,false);
        check(b.x == 770 && b.y == 157 && b.width == 145 && b.height == 255);
        b = TvChoicePlacement.place(12,12,948,528,460,440,915,492,145,255,5,54,false);
        check(b.x == 770 && b.y == 180 && b.height == 255);
        b = TvChoicePlacement.place(44,30,820,480,780,150,815,225,160,400,5,63,true);
        check(b.x == 660 && b.y == 230 && b.height == 250);
        b = TvChoicePlacement.place(44,30,820,480,48,150,815,225,160,400,5,63,true);
        check(b.x == 48);
        b = TvChoicePlacement.place(44,30,820,480,48,150,120,225,160,400,5,63,false);
        check(b.x == 44);
        // Pixel envelope from the user's 1920x1080 Xiaomi: header and all five entries fit.
        b = TvChoicePlacement.place(24,24,1896,1056,704,320,1774,468,312,478,10,130,false);
        check(b.x == 1462 && b.y == 478 && b.height == 478);
        check(TvChoicePlacement.place(10,0,100,100,15,30,90,70,64,120,5,54,false)==null);
        check(TvChoicePlacement.place(10,0,100,180,15,30,90,70,100,120,5,54,false)==null);
    }
}
""")
    subprocess.run([str(java / ("javac" + SUFFIX)), "-d", tmp,
                    str(base / "TvChoicePlacement.java"), str(p)], check=True)
    subprocess.run([str(java / ("java" + SUFFIX)), "-cp", tmp,
                    "com.cloud.movie.tv.PlacementChecks"], check=True)
src = (base / "TvAnchoredChoice.java").read_text()
settings = (base / "SettingsScreen.java").read_text()
navigation = (base / "HomeDock.java").read_text()
viewport = (base / "TvScrollView.java").read_text()
for needle in ("getWindowVisibleDisplayFrame", "TextView[] rows", "setNextFocusUpId",
               "setNextFocusDownId", "anchor.requestFocus()", "rows[selected].requestFocus()",
               "new PopupWindow(panel, bounds.width, bounds.height, true)",
               "int naturalWidth", "scroll.scrollTo", "index != selected",
               "onViewDetachedFromWindow", "a.generation == originGeneration",
               "FocusMotion.isReducedMotion(a)", "ValueAnimator.areAnimatorsEnabled()",
               "panel.setPivotY", "panel.setTag(TAG_OWNED_POPUP)", "new TvScrollView(a, animate)",
               "new HomeDock.DockLens(a, this, 11f, animate)", "lens.draw(canvas)",
               "list.lens.select(v)", "list.lens.snapToTarget()", "userMovedFocus[0]",
               "KEYCODE_DPAD_UP", "KEYCODE_DPAD_DOWN", "rows[next].requestFocus()",
               "row.setSelected(i == selected)", "UiCompat.setDefaultFocusHighlightEnabled(row, false)"):
    assert needle in src, needle
assert "new DockLens(a, rail" in navigation and "19.5f, 0.25f" in navigation
assert "!animateFocus" in navigation and "!animateFocusScroll" in viewport
assert "computeCenteredRevealTarget" in viewport and "reveal(focused)" in viewport
assert "StateListDrawable" not in src
body = settings.split("void ints(", 1)[1]
assert "TvAnchoredChoice.show" in body and "setSingleChoiceItems" in body
assert "沉浸推荐类别" in settings
print("PASS: 8 anchors/edges/RTL/narrow fixtures and TV settings/focus wiring checks")
