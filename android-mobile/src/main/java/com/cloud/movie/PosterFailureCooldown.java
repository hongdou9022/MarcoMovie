package com.cloud.movie;

import java.util.Iterator;
import java.util.LinkedHashMap;

/** Short, account-generation scoped memory of definitive public artwork misses; never a disk cache. */
final class PosterFailureCooldown {
    private static final long TTL_MS = 120_000L;
    private static final int LIMIT = 256;
    private final LinkedHashMap<String, Long> missed = new LinkedHashMap<>();

    static boolean permanentMiss(int status) {
        return status == 404 || status == 410;
    }

    synchronized boolean cooling(String key, long now) {
        if (key == null) return false;
        Long last = missed.get(key);
        if (last == null) return false;
        if (now < last || now - last >= TTL_MS) {
            missed.remove(key);
            return false;
        }
        return true;
    }

    synchronized void failed(String key, long now) {
        if (key == null) return;
        missed.remove(key);
        missed.put(key, now);
        if (missed.size() > LIMIT) {
            Iterator<String> it = missed.keySet().iterator();
            it.next();
            it.remove();
        }
    }
}
