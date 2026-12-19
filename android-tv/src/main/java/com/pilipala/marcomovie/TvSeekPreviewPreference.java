package com.pilipala.marcomovie;

import android.content.SharedPreferences;

/** Binds one TV playback session to its own space's preview setting. */
final class TvSeekPreviewPreference implements SharedPreferences.OnSharedPreferenceChangeListener {
    interface Change {
        void setEnabled(boolean enabled);
    }

    private final SharedPreferences prefs;
    private final Change change;
    private final boolean hardwareCapable;
    private final boolean marginalEligible;
    private boolean enabled, closed;

    TvSeekPreviewPreference(SharedPreferences prefs, Change change) {
        this(prefs, change, true, false);
    }

    TvSeekPreviewPreference(SharedPreferences prefs, Change change, boolean hardwareCapable) {
        this(prefs, change, hardwareCapable, false);
    }

    TvSeekPreviewPreference(
            SharedPreferences prefs,
            Change change,
            boolean hardwareCapable,
            boolean marginalEligible) {
        this.prefs = prefs;
        this.change = change;
        this.hardwareCapable = hardwareCapable;
        this.marginalEligible = marginalEligible && !hardwareCapable;
        prefs.registerOnSharedPreferenceChangeListener(this);
        refresh();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences source, String key) {
        if (!closed
                && (key == null
                        || Prefs.TV_SEEK_PREVIEW.equals(key)
                        || TvHardwareCapability.PREF_BORDERLINE_OVERRIDE.equals(key))) {
            refresh();
        }
    }

    private void refresh() {
        boolean allowed =
                hardwareCapable
                        || (marginalEligible
                                && TvHardwareCapability.isBorderlineOverrideEnabled(prefs));
        boolean next = allowed && prefs.getBoolean(Prefs.TV_SEEK_PREVIEW, hardwareCapable);
        if (enabled != next) {
            enabled = next;
            change.setEnabled(next);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        if (enabled) change.setEnabled(false);
    }
}
