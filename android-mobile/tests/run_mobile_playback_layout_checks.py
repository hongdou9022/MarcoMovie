"""Run the real playback observer against a shared window and replaceable player layers."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "android-mobile/src/main/java/com/cloud/movie/PlaybackLayoutObserver.java"
JDK = os.environ.get("MARCOMOVIE_JDK") or os.environ.get("JAVA_HOME")


def tool(name):
    return str(Path(JDK) / "bin" / (name + (".exe" if os.name == "nt" else ""))) if JDK else name


FIXTURES = {
    "android/view/ViewTreeObserver.java": """
package android.view;
public final class ViewTreeObserver {
    public interface OnGlobalLayoutListener { void onGlobalLayout(); }
    public final java.util.List<OnGlobalLayoutListener> listeners = new java.util.ArrayList<>();
    public boolean alive = true;
    public boolean isAlive() { return alive; }
    public void addOnGlobalLayoutListener(OnGlobalLayoutListener listener) {
        if (!alive) throw new IllegalStateException("dead window");
        listeners.add(listener);
    }
    public void removeOnGlobalLayoutListener(OnGlobalLayoutListener listener) {
        if (!alive || !listeners.remove(listener)) throw new IllegalStateException("wrong window");
    }
}
""",
    "android/view/View.java": """
package android.view;
public final class View {
    public interface OnAttachStateChangeListener {
        void onViewAttachedToWindow(View view);
        void onViewDetachedFromWindow(View view);
    }
    public OnAttachStateChangeListener listener;
    private ViewTreeObserver window;
    public boolean isAttachedToWindow() { return window != null; }
    public ViewTreeObserver getViewTreeObserver() {
        if (window == null) throw new IllegalStateException("unattached layer");
        return window;
    }
    public void addOnAttachStateChangeListener(OnAttachStateChangeListener value) {
        listener = value;
    }
    public void removeOnAttachStateChangeListener(OnAttachStateChangeListener value) {
        if (listener == value) listener = null;
    }
    public void attach(ViewTreeObserver next) {
        window = next;
        if (listener != null) listener.onViewAttachedToWindow(this);
    }
    public void detach() {
        window = null;
        if (listener != null) listener.onViewDetachedFromWindow(this);
    }
}
""",
    "com/cloud/movie/LayoutChecks.java": """
package com.cloud.movie;
import android.view.View;
import android.view.ViewTreeObserver;
public final class LayoutChecks {
    public static void main(String[] args) {
        ViewTreeObserver shared = new ViewTreeObserver();
        ViewTreeObserver other = new ViewTreeObserver();
        ViewTreeObserver.OnGlobalLayoutListener existing = () -> {};
        shared.addOnGlobalLayoutListener(existing);
        int[] calls = {0};
        for (int i = 0; i < 20; i++) {
            View layer = new View();
            if (i % 2 == 0) layer.attach(shared);
            PlaybackLayoutObserver observer = new PlaybackLayoutObserver(layer, () -> calls[0]++);
            if (!layer.isAttachedToWindow()) layer.attach(shared);
            assert shared.listeners.size() == 2;
            shared.listeners.forEach(listener -> listener.onGlobalLayout());
            if (i % 2 == 1) {
                layer.detach();
                assert shared.listeners.size() == 1;
                layer.attach(other);
                assert other.listeners.size() == 1;
            }
            observer.close();
            observer.close();
            assert layer.listener == null;
            layer.detach();
            layer.attach(shared);
            assert shared.listeners.size() == 1 && shared.listeners.get(0) == existing;
            assert other.listeners.isEmpty();
        }
        assert calls[0] == 20;
        View layer = new View();
        PlaybackLayoutObserver early = new PlaybackLayoutObserver(layer, () -> {});
        early.close();
        layer.attach(other);
        assert other.listeners.isEmpty();
        PlaybackLayoutObserver late = new PlaybackLayoutObserver(layer, () -> {});
        other.alive = false;
        late.close();
        assert layer.listener == null;
        System.out.println("PlaybackLayoutObserver OK (20 rounds, early close, dead window)");
    }
}
""",
}


def main():
    with tempfile.TemporaryDirectory(prefix="mobile-playback-layout-") as tmp:
        files = [SOURCE]
        for name, contents in FIXTURES.items():
            target = Path(tmp) / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(contents, encoding="utf-8")
            files.append(target)
        subprocess.run([tool("javac"), "--release", "8", "-encoding", "UTF-8", "-d", tmp,
                        *map(str, files)], check=True)
        subprocess.run([tool("java"), "-ea", "-cp", tmp, "com.cloud.movie.LayoutChecks"], check=True)


if __name__ == "__main__":
    main()
