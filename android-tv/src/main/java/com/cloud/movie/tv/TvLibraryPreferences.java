package com.cloud.movie.tv;

import android.content.SharedPreferences;
import java.util.Map;
import java.util.Set;

/**
 * On Android 6 and 7 the disk queue needs the preferences monitor to finish an apply().
 * A library transaction holding that monitor across commit() can stall the queue and
 * every UI read. Give all TV library writers, including a recreated Activity, the same
 * separate monitor. Reads and the original editors still go straight to the system.
 */
final class TvLibraryPreferences implements SharedPreferences {
    private static TvLibraryPreferences movie;
    private final SharedPreferences file;

    private TvLibraryPreferences(SharedPreferences file) {
        this.file = file;
    }

    static synchronized SharedPreferences forFile(SharedPreferences file) {
        if (movie == null || movie.file != file) movie = new TvLibraryPreferences(file);
        return movie;
    }

    public Map<String, ?> getAll() {
        return file.getAll();
    }

    public String getString(String key, String fallback) {
        return file.getString(key, fallback);
    }

    public Set<String> getStringSet(String key, Set<String> fallback) {
        return file.getStringSet(key, fallback);
    }

    public int getInt(String key, int fallback) {
        return file.getInt(key, fallback);
    }

    public long getLong(String key, long fallback) {
        return file.getLong(key, fallback);
    }

    public float getFloat(String key, float fallback) {
        return file.getFloat(key, fallback);
    }

    public boolean getBoolean(String key, boolean fallback) {
        return file.getBoolean(key, fallback);
    }

    public boolean contains(String key) {
        return file.contains(key);
    }

    public Editor edit() {
        return file.edit();
    }

    public void registerOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) {
        file.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregisterOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) {
        file.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
