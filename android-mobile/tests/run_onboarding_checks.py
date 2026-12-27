# Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
"""Compile and run standalone Android onboarding & first-play hint JVM checks."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JDK = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")


def tool(name: str) -> str:
    if JDK:
        return str(Path(JDK) / "bin" / (name + ".exe" if os.name == "nt" else name))
    return shutil.which(name) or name


def find_android_jar() -> Path:
    env_jar = os.environ.get("MARCOMOVIE_ANDROID_JAR")
    if env_jar and Path(env_jar).is_file():
        return Path(env_jar)
    repo_jar = ROOT / "tools" / "android-35" / "android.jar"
    if repo_jar.is_file():
        return repo_jar
    for base_env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        base = os.environ.get(base_env)
        if base:
            candidates = sorted((Path(base) / "platforms").glob("android-*/android.jar"))
            if candidates:
                return candidates[-1]
    raise SystemExit("Set MARCOMOVIE_ANDROID_JAR to a valid android.jar")


def check_mobile_canvas(out: Path, android_jar: Path) -> None:
    # Supply only the drawing/touch calls used by the real SDK-compiled interactive canvas.
    stubs = {
        "content/Context": """public class Context {
            public android.content.res.Resources getResources(){return new android.content.res.Resources();}
        }""",
        "content.res/Resources": """public class Resources {
            public android.util.DisplayMetrics getDisplayMetrics(){return new android.util.DisplayMetrics();}
        }""",
        "util/DisplayMetrics": "public class DisplayMetrics { public float density=1; }",
        "view/ViewParent": "public interface ViewParent { void requestDisallowInterceptTouchEvent(boolean v); }",
        "view/View": """public class View {
            public View(android.content.Context c){} public void invalidate(){}
            public int w,h; public int getWidth(){return w;} public int getHeight(){return h;}
            public boolean performHapticFeedback(int i){return true;}
            public ViewParent getParent(){return v->{};}
            public boolean onTouchEvent(MotionEvent event){return false;}
            protected void onDraw(android.graphics.Canvas c){} public void draw(android.graphics.Canvas c){onDraw(c);}
        }""",
        "view/MotionEvent": """public class MotionEvent {
            int a; float x,y; public MotionEvent(int a,float x,float y){this.a=a;this.x=x;this.y=y;}
            public int getActionMasked(){return a;} public float getX(){return x;} public float getY(){return y;}
        }""",
        "graphics/Typeface": "public class Typeface { public static Typeface DEFAULT_BOLD; }",
        "graphics/PathEffect": "public class PathEffect {}",
        "graphics/DashPathEffect": "public class DashPathEffect extends PathEffect { public DashPathEffect(float[] d,float x){} }",
        "graphics/RectF": "public class RectF { public void set(float l,float t,float r,float b){} }",
        "graphics/Path": """public class Path {
            public enum Direction { CW } public void reset(){}
            public void addRoundRect(RectF r,float x,float y,Direction d){}
            public void addRoundRect(RectF r,float[] corners,Direction d){}
        }""",
        "graphics/Paint": """public class Paint {
            public enum Style { FILL, STROKE } public enum Cap { ROUND } public enum Join { ROUND }
            public enum Align { CENTER } public void setTextAlign(Align a){}
            public Paint(int i){} public void setStyle(Style s){} public void setColor(int c){}
            public void setStrokeCap(Cap c){} public void setStrokeJoin(Join j){} public void setStrokeWidth(float w){}
            public PathEffect setPathEffect(PathEffect e){return e;} public Typeface setTypeface(Typeface t){return t;}
            public void setTextSize(float s){size=s;} public float getTextSize(){return size;} float size;
            public float measureText(String t){return size*t.length();}
        }""",
        "graphics/Canvas": """public class Canvas {
            public final java.util.List<String> labels = new java.util.ArrayList<>();
            public final java.util.List<Float> xs = new java.util.ArrayList<>(), ys = new java.util.ArrayList<>();
            public int w,h; public int save(){return 1;} public void restoreToCount(int n){}
            public boolean clipPath(Path p){return true;} public void drawPath(Path path,Paint p){}
            public void drawRoundRect(RectF r,float x,float y,Paint p){}
            public void drawCircle(float x,float y,float r,Paint p){} public void drawLine(float a,float b,float c,float d,Paint p){}
            public void drawText(String s,float x,float y,Paint p){
                float half = p.measureText(s)/2;
                if(x-half < -.1f || x+half > w+.1f || y < p.size || y > h) throw new AssertionError(s);
                labels.add(s); xs.add(x); ys.add(y);
            }
        }""",
    }
    fixture = out / "canvas"
    fixture.mkdir(exist_ok=True)
    sources = []
    for name, body in stubs.items():
        package, cls = name.split("/")
        f = fixture / (cls + ".java")
        f.write_text(f"package android.{package}; {body}", encoding="utf-8")
        sources.append(str(f))

    # Run the real shortcut catalog in isolation. Only its drawable identifiers are irrelevant here.
    java = ROOT / "android-mobile/src/main/java/com/cloud/movie"
    screen = (java / "OnboardingScreen.java").read_text(encoding="utf-8")
    activity = (java / "MainActivity.java").read_text(encoding="utf-8")
    settings = (java / "MobileSettingsScreen.java").read_text(encoding="utf-8")
    panel = (java / "CloudTvMobilePanel.java").read_text(encoding="utf-8")
    route = activity.split("public void onImportConfig(", 1)[1].split("public void onOpenSync(", 1)[0]
    if (screen.count('callbacks.onImportConfig("")') != 2 or "CloudTvMobilePanel.show(" not in route
            or "MobileAccountPage.open(a)" not in panel or "MobileAccountPage.open(a)" not in settings
            or "账号与设备" not in settings or "账号与设备" not in screen
            or "showOnboarding(true)" in settings):
        raise SystemExit("Check both mobile guide account buttons against Settings → Account & Devices")
    shell = (java / "MobileRootShell.java").read_text(encoding="utf-8")
    tabs = re.findall(r"static final int TAB_\w+ = \d+;", shell)
    menu = shell[shell.index("static final class DockQuickAction"):shell.index("static int hitTestQuickAction")]
    menu = re.sub(r"MobileIcons\.IC_\w+", "0", menu)
    # showDockQuickMenu overrides two labels at render time for the active theme and bar style.
    style = shell[shell.index("static final int SHELL_STYLE_EDITORIAL"):shell.index("static int resolveShellChromeStyle")]
    style += shell[shell.index("static String shellChromeToggleMenuLabel"):shell.index("private static final String FEATURE_HINGE")]
    labels = shell[shell.index("String label = act.label;"):shell.index("MobileIcons.IconView ic =", shell.index("String label = act.label;"))]
    labels = re.sub(r"iconId = [^;]+;", "", labels).replace("p.isDark", "dark")
    labels = labels.replace("resolveShellChromeStyle(a)", "SHELL_STYLE_CLASSIC")
    menu += style + "static String classicLabel(DockQuickAction act, boolean dark) {" + labels + "return label;}"
    catalog = fixture / "MobileRootShell.java"
    catalog.write_text("package com.cloud.movie; import java.util.*; final class MobileRootShell {"
                       + "".join(tabs) + menu + "}", encoding="utf-8")
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", f"{out}{os.pathsep}{android_jar}",
                    "-d", str(fixture), *sources, str(catalog),
                    str(Path(__file__).with_name("MobileGuideCanvasChecks.java"))], check=True)
    subprocess.run([tool("java"), "-cp", os.pathsep.join(map(str, (fixture, out, android_jar))),
                    "com.cloud.movie.MobileGuideCanvasChecks"], check=True)


def main() -> int:
    android_jar = find_android_jar()
    out = ROOT / "android-mobile" / "build" / "onboarding-check"
    out.mkdir(parents=True, exist_ok=True)

    aosp_json_dir = ROOT / "android-mobile" / "tests" / "lib" / "aosp-json"
    aosp_sources = sorted((aosp_json_dir / "src").rglob("*.java")) + sorted(
        (aosp_json_dir / "annotations").rglob("*.java")
    )
    app_sources = [
        ROOT / "android-mobile/src/main/java/com/cloud/movie/UiCompat.java",
        ROOT / "android-mobile/src/main/java/com/cloud/movie/OnboardingScreen.java",
        ROOT / "android-mobile/src/main/java/com/cloud/movie/FirstPlayGestureHint.java",
        ROOT / "android-mobile/tests/OnboardingStateChecks.java",
    ]

    # Compile aosp-json first so JVM runtime uses real org.json instead of android.jar stubs.
    subprocess.run(
        [
            tool("javac"),
            "-encoding",
            "UTF-8",
            "-source",
            "8",
            "-target",
            "8",
            "-Xlint:-options",
            "-d",
            str(out),
            *[str(p) for p in aosp_sources],
        ],
        check=True,
    )

    # Compile onboarding classes against android.jar + compiled aosp-json.
    subprocess.run(
        [
            tool("javac"),
            "-encoding",
            "UTF-8",
            "-source",
            "8",
            "-target",
            "8",
            "-Xlint:-options",
            "-cp",
            f"{out}{os.pathsep}{android_jar}",
            "-d",
            str(out),
            *[str(p) for p in app_sources],
        ],
        check=True,
    )

    manifest = ROOT / "android-mobile/src/main/assets/demo/manifest.json"
    subprocess.run(
        [
            tool("java"),
            "-cp",
            f"{out}{os.pathsep}{android_jar}",
            "com.cloud.movie.OnboardingStateChecks",
            str(manifest),
        ],
        check=True,
    )
    check_mobile_canvas(out, android_jar)
    return 0


if __name__ == "__main__":
    sys.exit(main())
