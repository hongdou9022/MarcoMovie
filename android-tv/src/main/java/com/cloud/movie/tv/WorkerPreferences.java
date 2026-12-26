package com.cloud.movie.tv;

import android.content.SharedPreferences;
import android.os.Looper;

/** Keep writes requiring a durability acknowledgement off Android's UI thread. */
final class WorkerPreferences {
    private WorkerPreferences() {}

    static void requireWorker() {
        Looper main = Looper.getMainLooper();
        if (main != null && Thread.currentThread() == main.getThread()) {
            throw new IllegalStateException("Durable preferences require a background thread");
        }
    }

    static boolean persist(SharedPreferences.Editor editor) {
        requireWorker();
        return editor.commit();
    }
}
