package com.cloud.movie;

import android.content.SharedPreferences;
import android.os.Looper;

/** Keep writes requiring a durability acknowledgement off Android's UI thread. */
final class WorkerPreferences {
    private WorkerPreferences() {}

    static boolean persist(SharedPreferences.Editor editor) {
        Looper main = Looper.getMainLooper();
        if (main != null && Thread.currentThread() == main.getThread()) {
            throw new IllegalStateException("Durable preferences require a background thread");
        }
        return editor.commit();
    }
}
