package com.cloud.movie;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Keep a six-source desktop search from queueing behind the first two slow plugins. */
final class SpiderGatewayPool {
    private SpiderGatewayPool() {}

    static ThreadPoolExecutor create() {
        // ThreadPoolExecutor only grows past core size once the bounded queue fills.
        // Leave room for a concurrent detail lookup and a player request as well.
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        8,
                        8,
                        30,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(32),
                        r -> {
                            Thread t = new Thread(r, "marco-spider-gw-http");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
}
