package com.pilipala.marcomovie;

import java.util.LinkedHashMap;
import java.util.Map;

/** Decisions independent of the Android view hierarchy. Never key a selection by display text. */
final class TvLiveGuideLayout {
    private TvLiveGuideLayout() {}

    static int actionColumns(int width, int need, int gap, int count) {
        return count > 1 && (long) count * need + (long) (count - 1) * gap <= width ? count : 1;
    }

    static String safeName(String value, String fallback) {
        String name = value == null ? "" : value.trim();
        // A provider may use its signed URL as the name or the owner. Never echo it.
        if (name.isEmpty()
                || name.length() > 128
                || name.contains("://")
                || name.contains("@")
                || name.contains("/")
                || name.contains("?")
                || name.contains("=")
                || name.contains("%")
                || name.indexOf(92) >= 0) return fallback;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return fallback;
        }
        return name;
    }

    /** Per-screen only. The owner discards the map before changing feed or leaving the page. */
    static final class Positions {
        private final Map<String, String> keys = new LinkedHashMap<>();

        void remember(String group, String key) {
            if (group == null || key == null || key.isEmpty()) return;
            if (keys.size() >= 128 && !keys.containsKey(group))
                keys.remove(keys.keySet().iterator().next());
            keys.put(group, key);
        }

        String in(String group) {
            String key = keys.get(group);
            return key == null ? "" : key;
        }

        void clear() {
            keys.clear();
        }
    }
}
