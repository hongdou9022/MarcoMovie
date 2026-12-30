package com.cloud.movie;

import android.os.Handler;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;

/** UI-thread ownership of one inline or fullscreen launch, including its prepare deadline. */
final class MobilePlayerPreparation {
    private FutureTask<Void> pending;
    private ExecutorService pool;
    private Runnable deadline;

    void submit(ExecutorService executor, Runnable work) {
        discardQueued();
        pool = executor;
        pending = new FutureTask<>(work, null);
        pool.execute(pending);
    }

    private void discardQueued() {
        if (pending == null) return;
        // Never interrupt a running engine. Its result still goes through the session check.
        pending.cancel(false);
        if (pool instanceof ThreadPoolExecutor) ((ThreadPoolExecutor) pool).remove(pending);
        pending = null;
        pool = null;
    }

    void watch(Handler ui, Runnable timeout, long delayMs) {
        if (deadline != null) ui.removeCallbacks(deadline);
        deadline =
                new Runnable() {
                    @Override
                    public void run() {
                        if (deadline != this) return;
                        deadline = null;
                        timeout.run();
                    }
                };
        ui.postDelayed(deadline, delayMs);
    }

    void clear(Handler ui) {
        discardQueued();
        if (deadline != null) ui.removeCallbacks(deadline);
        deadline = null;
    }
}
