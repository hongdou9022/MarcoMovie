#!/usr/bin/env python3
"""Compile and run TvHistoryCacheAndSpeedChecks against real compiled Android TV classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]

# Only the view tree needed to exercise the actual TvStageLayout.onLayout and
# setActiveRoot code. A traversal clears pending requests on laid out views only.
STAGE_STUBS = {
    "android/content/Context.java": "package android.content; public class Context {}",
    "android/view/ViewParent.java": """package android.view;
public interface ViewParent {
    void requestLayout();
    boolean isLayoutRequested();
}
""",
    "android/view/View.java": """package android.view;
public class View {
    ViewParent parent;
    private boolean requested;
    private int right, bottom;
    public View(android.content.Context context) {}
    public ViewParent getParent() { return parent; }
    public int getVisibility() { return 0; }
    public int getLeft() { return 0; }
    public int getTop() { return 0; }
    public int getRight() { return right; }
    public int getBottom() { return bottom; }
    public void invalidate() {}
    public void requestLayout() {
        requested = true;
        if (parent != null && !parent.isLayoutRequested()) parent.requestLayout();
    }
    public boolean isLayoutRequested() { return requested; }
    public void layout(int l, int t, int r, int b) {
        boolean changed = right != r || bottom != b;
        right = r;
        bottom = b;
        onLayout(changed, l, t, r, b);
        requested = false;
    }
    protected void onLayout(boolean changed, int l, int t, int r, int b) {}
}
""",
    "android/view/ViewGroup.java": """package android.view;
public class ViewGroup extends View implements ViewParent {
    private final java.util.List<View> children = new java.util.ArrayList<>();
    public ViewGroup(android.content.Context context) { super(context); }
    public void addView(View v) { children.add(v); v.parent = this; }
    public int getChildCount() { return children.size(); }
    public View getChildAt(int i) { return children.get(i); }
}
""",
    "android/widget/FrameLayout.java": """package android.widget;
public class FrameLayout extends android.view.ViewGroup {
    public FrameLayout(android.content.Context context) { super(context); }
}
""",
}


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-history-cache-speed-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-tv/tests/TvHistoryCacheAndSpeedChecks.java"],
            extra_runtime_stubs=STAGE_STUBS,
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        res = subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvHistoryCacheAndSpeedChecks",
                str(ROOT),
            ],
            cwd=str(ROOT),
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
