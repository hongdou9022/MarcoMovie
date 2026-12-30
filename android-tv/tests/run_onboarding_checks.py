# Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
"""Compile and run standalone Android onboarding & first-play hint JVM checks."""

from __future__ import annotations

import os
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
    for base_env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        base = os.environ.get(base_env)
        if base:
            candidates = sorted((Path(base) / "platforms").glob("android-*/android.jar"))
            if candidates:
                return candidates[-1]
    raise SystemExit("Set MARCOMOVIE_ANDROID_JAR to a valid android.jar")


def check_guide_canvas(out: Path, android_jar: Path) -> None:
    # Only the JVM runtime substitutes these graphics calls. Compile the real View against the SDK.
    stubs = {
        "os/SystemClock": "public class SystemClock { public static long now; public static long uptimeMillis(){return now;} }",
        "view/View": """public class View {
            public View(android.content.Context c){} public void setFocusable(boolean v){}
            public void setClickable(boolean v){} public void setEnabled(boolean v){}
            public void setImportantForAccessibility(int i){} public void invalidate(){}
            public int getWidth(){return 440;} public int getHeight(){return 300;}
            protected void onDraw(android.graphics.Canvas c){} public boolean isShown(){return false;}
        }""",
        "graphics/Matrix": """public class Matrix {
            public void setScale(float a,float b){} public boolean postTranslate(float x,float y){return true;}
        }""",
        "graphics/Shader": "public class Shader { public enum TileMode { CLAMP } }",
        "graphics/RadialGradient": """public class RadialGradient extends Shader {
            public RadialGradient(float x,float y,float r,int[] c,float[] s,TileMode t){}
            public void setLocalMatrix(Matrix m){}
        }""",
        "graphics/Path": """public class Path {
            public void reset(){} public void moveTo(float a,float b){} public void lineTo(float a,float b){}
            public void close(){}
        }""",
        "graphics/Typeface": "public class Typeface { public static Typeface create(String s,int i){return null;} }",
        "graphics/Paint": """public class Paint {
            public enum Style { FILL, STROKE } public enum Cap { ROUND } public enum Join { ROUND }
            public Paint(int i){} public void setStyle(Style s){} public void setColor(int c){}
            public void setStrokeCap(Cap c){} public void setStrokeJoin(Join j){} public void setStrokeWidth(float w){}
            public Shader setShader(Shader s){return s;} public Typeface setTypeface(Typeface t){return t;}
            public void setTextSize(float s){size=s;} float size;
            public float measureText(String t){return size*t.length();}
        }""",
        "graphics/Canvas": """public class Canvas {
            public final java.util.List<String> labels = new java.util.ArrayList<>();
            public int save(){return 1;} public void restore(){}
            public void translate(float x,float y){} public void scale(float x,float y){}
            public void drawRect(float a,float b,float c,float d,Paint p){}
            public void drawPath(Path path,Paint p){} public void drawCircle(float x,float y,float r,Paint p){}
            public void drawLine(float a,float b,float c,float d,Paint p){}
            public void drawText(String s,float x,float y,Paint p){
                if(x < 0 || x + p.measureText(s) > 440.1f || y < p.size || y > 300) throw new AssertionError(s);
                labels.add(s);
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
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", f"{out}{os.pathsep}{android_jar}",
                    "-d", str(fixture), *sources, str(Path(__file__).with_name("TvGuideCanvasChecks.java"))],
                   check=True)
    subprocess.run([tool("java"), "-cp", os.pathsep.join(map(str, (fixture, out, android_jar))),
                    "com.cloud.movie.tv.TvGuideCanvasChecks"], check=True)


def main() -> int:
    brand_master = ROOT / "docs/images/brand-horizontal-dark.png"
    tv_lockup = ROOT / "android-tv/src/main/res/drawable-nodpi/tv_setup_brand_lockup.png"
    if tv_lockup.read_bytes() != brand_master.read_bytes():
        raise SystemExit("TV onboarding must use the unchanged dark-background brand lockup")
    java = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
    tv_text = (java / "TvCompactSetup.java").read_text(encoding="utf-8")
    demo_text = (java / "TvGuideDemoView.java").read_text(encoding="utf-8")
    activity = (java / "MainActivity.java").read_text(encoding="utf-8")
    if (any(term in tv_text + demo_text for term in (
            "onPrimary", "EditText", "Intent(", "SharedPreferences", "QrInputHelper",
            "EmbyEngine", "AccountPanel", "CloudSyncDialog", "SourceController"))
            or tv_text.count("setOnClickListener(") != 1
            or "onTvSetupAction" in activity
            or activity.count("if (isTvDevice()) return; // TV guide never") != 1):
        raise SystemExit("The TV walkthrough must not contain operational configuration or QR routes")
    # Verify the measured maximum button cannot move beyond its local safe gutter at peak focus.
    import re
    focus_scale = float(re.search(r"EXIT_FOCUS_SCALE = ([.0-9]+)f", tv_text)[1])
    focus_gutter = int(re.search(r"EXIT_FOCUS_GUTTER_DP = (\d+)", tv_text)[1])
    container_max = int(re.search(r"Math.min\(MeasureSpec.getSize\(w\), dp\((\d+)\)\)", tv_text.split("actionsColumn =", 1)[1])[1])
    for density in (0.75, 1.0, 1.5, 2.0, 3.0):
        dp = lambda n: int(n * density + 0.5)
        for width in (120, 240, container_max):
            interior = dp(width) - 2 * dp(focus_gutter)
            overhang = interior * (focus_scale - 1) / 2
            if overhang + 1 >= dp(focus_gutter):
                raise SystemExit("TV guide focus transition leaves insufficient edge room")
    if ("actionsColumn.setPadding(focusGutter, focusGutter, focusGutter, focusGutter)" not in tv_text
            or "actionsColumn.setClipToPadding(false)" not in tv_text
            or "focused ? EXIT_FOCUS_SCALE : 1f" not in tv_text):
        raise SystemExit("Focus gutter and scale must both be applied to the guide CTA")
    dispatch_start = activity.index("public boolean dispatchKeyEvent(KeyEvent event)")
    interception = activity.index("activeOnboarding.interceptTvWelcomeKey(event)", dispatch_start)
    quick_exit = activity.index("handleQuickExit(event)", dispatch_start)
    if not dispatch_start < interception < quick_exit:
        raise SystemExit("First-launch press must be captured before app Back shortcuts")
    onboarding = (java / "OnboardingScreen.java").read_text(encoding="utf-8")
    onboarding_flat = " ".join(onboarding.split())
    activity_flat = " ".join(activity.split())
    guide = (java / "TvSetupGuide.java").read_text(encoding="utf-8")
    player = (java / "TvAppleGuideStageView.java").read_text(encoding="utf-8")
    for target, labels in {
        "TvSettingsRegistry": ["账号与设备", "媒体库与刮削"],
        "SettingsScreen": ["片库视图", "网盘与账号", "挂载 AList 网盘 / 媒体库"],
        "TvAccountPage": ["扫码登录电视", "刷新订阅和设置"],
        "TvMediaLibraryPicker": ["连接 Emby（扫码 / 手动配置）"],
        "TvEmbyConnectDialog": ["改为电视手动填写", "连接并保存"],
        "TvNavConfig": ["直播", "我的"],
        "TvV17MineScreen": ["观看历史"],
        "PlaybackControls": ["线路 / 画质", "播放器内核", "解码方式", "片头片尾", "定时关闭"],
    }.items():
        implementation = (java / (target + ".java")).read_text(encoding="utf-8")
        copy = player if target == "PlaybackControls" else guide + demo_text
        for label in labels:
            if label not in implementation or label not in copy:
                raise SystemExit(f"Check TV guide against {target}: {label}")
    if any(term in onboarding.lower() for term in (
            "privacy space", "隐私空间", "webdav", "import config", "导入配置", "关于与帮助", "about & help")):
        raise SystemExit("Legacy walkthrough must not advertise retired configuration or replay paths")
    welcome = tv_text.split("private final class WelcomeStage", 1)[1].split(
        "private void updateWelcomeBreath", 1
    )[0]
    show_welcome = tv_text.split("void showFirstWelcome", 1)[1].split(
        "boolean interceptWelcomeKey", 1
    )[0]
    if ("compactSetup.interceptWelcomeKey(event)" not in onboarding_flat
            or "screen.prepareTvWelcome(!isReplay && isFreshTvGuideInstall(), isReplay)" not in activity_flat
            or "&& !isReplay && shouldShowOnLaunch(store)" not in onboarding_flat
            or "scroll.setVisibility(GONE)" not in show_welcome
            or "pinnedExitHost.setVisibility(GONE)" not in show_welcome
            or "Button" in welcome or "setOnClickListener" in welcome
            or "按任意键进入首次引导" not in welcome
            or "WELCOME_MS" in tv_text):
        raise SystemExit("Welcome must exclusively wait for a first-launch app key; guide owns Home")
    android_jar = find_android_jar()
    out = ROOT / "android-tv" / "build" / "onboarding-check"
    out.mkdir(parents=True, exist_ok=True)

    aosp_json_dir = ROOT / "android-tv" / "tests" / "lib" / "aosp-json"
    aosp_sources = sorted((aosp_json_dir / "src").rglob("*.java")) + sorted(
        (aosp_json_dir / "annotations").rglob("*.java")
    )
    generated_r = out / "R.java"
    generated_r.write_text(
        "package com.cloud.movie.tv; final class R { "
        "static final class drawable { static final int tv_setup_brand_lockup = 1, tv_setup_cinema_welcome = 2, tv_setup_cinema_source = 3; } }",
        encoding="utf-8",
    )
    app_sources = [
        generated_r,
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/TvCompactSetup.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/TvSetupGuide.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/TvGuideDemoView.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/UiCompat.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/MotionLoop.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/MotionSpring.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/TvAppleGuideStageView.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/OnboardingScreen.java",
        ROOT / "android-tv/src/main/java/com/cloud/movie/tv/FirstPlayGestureHint.java",
        ROOT / "android-tv/tests/OnboardingStateChecks.java",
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

    manifest = ROOT / "android-tv/src/main/assets/demo/manifest.json"
    subprocess.run(
        [
            tool("java"),
            "-cp",
            f"{out}{os.pathsep}{android_jar}",
            "com.cloud.movie.tv.OnboardingStateChecks",
            str(manifest),
        ],
        check=True,
    )
    check_guide_canvas(out, android_jar)
    return 0


if __name__ == "__main__":
    sys.exit(main())
