"""Verification runner for Android Mobile crash 842aebd16d95 and intermittent auto-next single-episode looping fixes."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
MOBILE_SRC = ROOT / "android-mobile/src/main/java/com/pilipala/marcomovie"
JDK = resolve_jdk_bin()

RUNTIME_SHIMS = {
    "android/content/Context.java": (
        "package android.content;\n"
        "public class Context {}\n"
    ),
    "android/os/SystemClock.java": (
        "package android.os;\n"
        "public final class SystemClock {\n"
        "    public static long elapsedRealtime() { return System.nanoTime() / 1_000_000L; }\n"
        "    public static long uptimeMillis() { return System.nanoTime() / 1_000_000L; }\n"
        "}\n"
    ),
    "android/util/Log.java": (
        "package android.util;\n"
        "public final class Log {\n"
        "    public static int d(String t, String m) { return 0; }\n"
        "    public static int i(String t, String m) { return 0; }\n"
        "    public static int w(String t, String m) { return 0; }\n"
        "    public static int w(String t, String m, Throwable e) { return 0; }\n"
        "    public static int e(String t, String m) { return 0; }\n"
        "    public static int e(String t, String m, Throwable e) { return 0; }\n"
        "}\n"
    ),
    "android/view/ViewParent.java": (
        "package android.view;\n"
        "public interface ViewParent {}\n"
    ),
    "android/view/View.java": (
        "package android.view;\n"
        "import android.content.Context;\n"
        "public class View {\n"
        "    public static final int VISIBLE = 0;\n"
        "    public static final int INVISIBLE = 4;\n"
        "    public static final int GONE = 8;\n"
        "    ViewParent parent;\n"
        "    private int visibility = VISIBLE;\n"
        "    public View(Context context) {}\n"
        "    public ViewParent getParent() { return parent; }\n"
        "    public void setVisibility(int v) { this.visibility = v; }\n"
        "    public int getVisibility() { return visibility; }\n"
        "}\n"
    ),
    "android/view/ViewGroup.java": (
        "package android.view;\n"
        "import android.content.Context;\n"
        "import java.util.ArrayList;\n"
        "import java.util.List;\n"
        "public class ViewGroup extends View implements ViewParent {\n"
        "    public static class LayoutParams {\n"
        "        public int width;\n"
        "        public int height;\n"
        "        public LayoutParams(int w, int h) { this.width = w; this.height = h; }\n"
        "    }\n"
        "    public static class MarginLayoutParams extends LayoutParams {\n"
        "        public MarginLayoutParams(int w, int h) { super(w, h); }\n"
        "    }\n"
        "    private final List<View> children = new ArrayList<>();\n"
        "    public ViewGroup(Context context) { super(context); }\n"
        "    public void addView(View child) { addView(child, new LayoutParams(-2, -2)); }\n"
        "    public void addView(View child, LayoutParams params) {\n"
        "        if (child.parent != null) {\n"
        "            throw new IllegalStateException(\n"
        "                \"The specified child already has a parent. You must call removeView() on the child's parent first.\");\n"
        "        }\n"
        "        child.parent = this;\n"
        "        children.add(child);\n"
        "    }\n"
        "    public void removeView(View child) {\n"
        "        if (children.remove(child) && child.parent == this) {\n"
        "            child.parent = null;\n"
        "        }\n"
        "    }\n"
        "    public void removeAllViews() {\n"
        "        for (View c : children) {\n"
        "            if (c.parent == this) c.parent = null;\n"
        "        }\n"
        "        children.clear();\n"
        "    }\n"
        "    public int getChildCount() { return children.size(); }\n"
        "    public View getChildAt(int i) { return children.get(i); }\n"
        "}\n"
    ),
    "android/widget/LinearLayout.java": (
        "package android.widget;\n"
        "import android.content.Context;\n"
        "import android.view.ViewGroup;\n"
        "public class LinearLayout extends ViewGroup {\n"
        "    public static class LayoutParams extends ViewGroup.MarginLayoutParams {\n"
        "        public LayoutParams(int w, int h) { super(w, h); }\n"
        "    }\n"
        "    public LinearLayout(Context context) { super(context); }\n"
        "}\n"
    ),
    "android/widget/TextView.java": (
        "package android.widget;\n"
        "import android.content.Context;\n"
        "import android.view.View;\n"
        "public class TextView extends View {\n"
        "    private CharSequence text = \"\";\n"
        "    public TextView(Context context) { super(context); }\n"
        "    public void setText(CharSequence t) { this.text = t == null ? \"\" : t; }\n"
        "    public CharSequence getText() { return text; }\n"
        "}\n"
    ),
}

with tempfile.TemporaryDirectory(prefix="mobile-crash-autonext-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-mobile/tests/MobileCrashAndAutoNextChecks.java"],
    )
    shim_src_dir = work_dir / "shim-src"
    shim_cls_dir = work_dir / "shim-classes"
    shim_cls_dir.mkdir(parents=True, exist_ok=True)
    shim_files = []
    for rel, code in RUNTIME_SHIMS.items():
        fp = shim_src_dir / rel
        fp.parent.mkdir(parents=True, exist_ok=True)
        fp.write_text(code, encoding="utf-8")
        shim_files.append(str(fp))
    subprocess.run(
        [
            str(JDK / ("javac" + SUFFIX)),
            "-encoding",
            "UTF-8",
            "-d",
            str(shim_cls_dir),
            *shim_files,
        ],
        cwd=ROOT,
        check=True,
    )
    full_cp = [str(shim_cls_dir), *(str(p) for p in runtime_cp)]
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(full_cp),
            "com.pilipala.marcomovie.MobileCrashAndAutoNextChecks",
            str(MOBILE_SRC),
        ],
        cwd=ROOT,
        check=True,
    )
