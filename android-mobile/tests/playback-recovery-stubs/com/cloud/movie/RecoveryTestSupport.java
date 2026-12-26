package com.cloud.movie;

import android.net.ConnectivityManager;
import android.os.SystemClock;
import java.util.*;

class TestHandler {
    static class Item {
        final long at;
        final Runnable action;
        Item(long at, Runnable action) { this.at = at; this.action = action; }
    }
    final List<Item> pending = new ArrayList<>();
    void postDelayed(Runnable action, long delay) {
        pending.add(new Item(SystemClock.now + delay, action));
    }
    void removeCallbacks(Runnable action) {
        pending.removeIf(i -> i.action == action);
    }
    void advance(long delay) {
        long until = SystemClock.now + delay;
        while (true) {
            Item next = null;
            for (Item item : pending) if (item.at <= until && (next == null || item.at < next.at)) next = item;
            if (next == null) break;
            pending.remove(next);
            SystemClock.now = next.at;
            next.action.run();
        }
        SystemClock.now = until;
    }
}

class MainActivity {
    final TestHandler ui = new TestHandler();
    final ConnectivityManager network = new ConnectivityManager();
    boolean identity = true;
    int mode = 1;
    Object getSystemService(String ignored) { return network; }
}

class ViewingLibrary {
    static boolean identityReady(MainActivity a, String key) { return a.identity; }
    static int recoveryMode(MainActivity a) { return a.mode; }
}

class Cms {
    static class Site { String key = "ct@test"; }
    static class Media {
        final Map<String, Long> values = new HashMap<>();
        int optInt(String key, int fallback) { return values.getOrDefault(key, (long)fallback).intValue(); }
        long optLong(String key, long fallback) { return values.getOrDefault(key, fallback); }
        void put(String key, long value) { values.put(key, value); }
    }
    static class Episode { Media media = new Media(); }
}

class MoviePlayer {
    MobileVodRecovery.Window vodRecoveryWindow;
    boolean buffering;
    int position;
    int callbacks = 10;
    boolean released, surfaceDetached, failSetter, failSurface;
    final List<String> calls = new ArrayList<>();
    boolean isBuffering() { return buffering; }
    int getCurrentPosition() { return position; }
    int libraryHttpStatus() { return 0; }
    int libraryRetryDelay() { return 0; }
    void setter(String name) {
        calls.add(name);
        if (failSetter && name.equals("completion")) throw new IllegalStateException("injected");
        callbacks--;
    }
    void setOnPreparedListener(Object o) { setter("prepared"); }
    void setOnCompletionListener(Object o) { setter("completion"); }
    void setOnVideoSizeChangedListener(Object o) { setter("size"); }
    void setOnErrorListener(Object o) { setter("error"); }
    void setOnHdrChangedListener(Object o) { setter("hdr"); }
    void setOnBufferingListener(Object o) { setter("buffering"); }
    void setOnTextTracksChangedListener(Object o) { setter("text"); }
    void setOnAudioTracksChangedListener(Object o) { setter("audio"); }
    void setSubtitleListener(Object o) { setter("subtitle"); }
    void setCuesListener(Object o) { setter("cues"); }
    void setOnSeekPositionListener(Object o) { setter("seek"); }
    void setSurface(Object o) {
        calls.add("surface");
        if (failSurface) throw new AssertionError("injected surface failure");
        surfaceDetached = o == null;
    }
    void release() { calls.add("release"); released = true; }
}
