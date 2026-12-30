// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.Context;
import android.util.Base64;
import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.QuickJSContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/** A fresh, deadline-bound QuickJS context on the caller's worker. No storage, plugins or eval API. */
final class MobileDanmuScript {
    private static final String SHA256 =
            "93ff55bf53865773c9d7487259cd0a870ac7a8583b5b4902ea40ed8aa7b4a374";
    private static final String FAILED = "{\"error\":\"danmu request failed\"}";
    private static final String BRIDGE =
            "globalThis.__ctRun=(method,json)=>{const e=globalThis.OmniDanmakuEngine;"
                    + "Promise.resolve(e[method](JSON.parse(json))).then(r=>"
                    + "DanmakuHost.complete(JSON.stringify(r)),()=>DanmakuHost.complete(''))};";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static String script;

    private static synchronized String asset(Context context) throws IOException {
        if (script != null) return script;
        try (InputStream input = context.getAssets().open("local_danmaku/engine.js")) {
            byte[] bytes = MobileDanmuHttp.read(input, 1024 * 1024);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder actual = new StringBuilder();
            for (byte b : digest) actual.append(Integer.toHexString((b & 255) + 256).substring(1));
            if (!SHA256.contentEquals(actual)) throw new IOException("内置弹幕组件校验失败");
            script = new String(bytes, StandardCharsets.UTF_8);
            return script;
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("无法校验内置弹幕组件");
        }
    }

    static JSONObject run(
            Context context,
            String method,
            JSONObject params,
            long deadline,
            DanmuProvider.CancellationToken token,
            MobileDanmuRuntime.SearchProgress progress)
            throws IOException, InterruptedException, JSONException {
        String source = asset(context);
        QuickJSLoader.init();
        QuickJSContext vm = QuickJSContext.create();
        MobileDanmuScript host = new MobileDanmuScript(deadline, token, "search".equals(method));
        try {
            vm.setMemoryLimit(128 * 1024 * 1024);
            vm.setMaxStackSize(512 * 1024);
            vm.setConsole(
                    new QuickJSContext.Console() {
                        public void log(String message) {}

                        public void info(String message) {}

                        public void warn(String message) {}

                        public void error(String message) {}
                    });
            QuickJsDeadline guard = new QuickJsDeadline(vm);
            try {
                host.operation = guard.begin(host.remaining());
                Runnable cancel = host::cancel;
                token.onCancel(cancel);
                int reason;
                try {
                    host.execute(vm, source, method, params, progress);
                } finally {
                    token.removeCancelHook(cancel);
                    reason = host.finish();
                }
                token.throwIfCancelled();
                if (reason != 0 || host.result == null || host.result.isEmpty())
                    throw new IOException("弹幕处理未完成");
            } finally {
                guard.close();
            }
        } finally {
            for (Call call : host.calls.values()) if (call != null) call.cancel();
            vm.destroy();
        }
        return new JSONObject(host.result);
    }

    private final long deadline;
    private final DanmuProvider.CancellationToken token;
    private final boolean searching;
    private final Map<Integer, Call> calls = new HashMap<>();
    private final Map<Integer, Long> timers = new HashMap<>();
    private final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>();
    private final AtomicInteger queuedChars = new AtomicInteger();
    private QuickJsDeadline.Operation operation;
    private int sent;
    private volatile MobileDanmuHttp.Unavailable unavailable;
    private String result;
    // The primary pass can emit five groups and the separate supplemental pass six.
    private static final int DIRECT_PROVIDERS = 6;
    private final java.util.ArrayDeque<String> pendingGroups =
            new java.util.ArrayDeque<>(DIRECT_PROVIDERS);

    private MobileDanmuScript(
            long deadline, DanmuProvider.CancellationToken token, boolean searching) {
        this.deadline = deadline;
        this.token = token;
        this.searching = searching;
    }

    private long remaining() throws IOException {
        return MobileDanmuRuntime.remaining(deadline, token);
    }

    private synchronized void cancel() {
        if (operation != null) operation.cancel();
        events.offer(new Event(-1, ""));
    }

    private synchronized int finish() {
        int reason = operation.finish();
        operation = null;
        return reason;
    }

    private void execute(
            QuickJSContext vm,
            String source,
            String method,
            JSONObject params,
            MobileDanmuRuntime.SearchProgress progress)
            throws IOException, InterruptedException {
        JSObject host = vm.createNewJSObject();
        JSObject global = vm.getGlobalObject();
        host.setProperty("log", (JSCallFunction) args -> null);
        if (progress != null) {
            host.setProperty(
                    "group",
                    (JSCallFunction)
                            args -> {
                                if (pendingGroups.size() < DIRECT_PROVIDERS)
                                    pendingGroups.add(String.valueOf(args[0]));
                                return null;
                            });
        }
        host.setProperty(
                "complete",
                (JSCallFunction)
                        args -> {
                            result = String.valueOf(args[0]);
                            return null;
                        });
        host.setProperty(
                "request",
                (JSCallFunction)
                        args -> {
                            request(
                                    number(args[0]),
                                    String.valueOf(args[1]),
                                    String.valueOf(args[2]));
                            return null;
                        });
        host.setProperty(
                "abort",
                (JSCallFunction)
                        args -> {
                            Call call = calls.remove(number(args[0]));
                            if (call != null) call.cancel();
                            return null;
                        });
        host.setProperty(
                "timer",
                (JSCallFunction)
                        args -> {
                            if (timers.size() < 512)
                                timers.put(
                                        number(args[0]),
                                        System.nanoTime()
                                                + TimeUnit.MILLISECONDS.toNanos(
                                                        Math.max(1, number(args[1]))));
                            return null;
                        });
        host.setProperty(
                "clearTimer",
                (JSCallFunction)
                        args -> {
                            timers.remove(number(args[0]));
                            return null;
                        });
        host.setProperty(
                "randomBytes",
                (JSCallFunction)
                        args -> {
                            int size = number(args[0]);
                            if (size < 0 || size > 65536) return "";
                            byte[] bytes = new byte[size];
                            RANDOM.nextBytes(bytes);
                            return Base64.encodeToString(bytes, Base64.NO_WRAP);
                        });
        host.setProperty(
                "decodeBase64",
                (JSCallFunction)
                        args -> {
                            String name = String.valueOf(args[1]);
                            if (!name.matches("(?i)utf-?8|gbk|gb18030|big5")) return "";
                            try {
                                return new String(
                                        Base64.decode(String.valueOf(args[0]), Base64.DEFAULT),
                                        Charset.forName(name));
                            } catch (IllegalArgumentException badEncoding) {
                                return "";
                            }
                        });
        global.setProperty("DanmakuHost", host);
        global.setProperty("__ctSearchMs", (int) Math.min(4800, Math.max(1, remaining() - 300)));
        vm.evaluate(source, "engine.js");
        vm.evaluate(BRIDGE, "mobile_danmu.js");
        global.getJSFunction("__ctRun").call(method, params.toString());
        // Only the context owner touches JS objects. HTTP workers post immutable values.
        while (true) {
            if (unavailable != null) throw unavailable;
            // Leave the native JS callback stack before publishing any Java-side details.
            while (progress != null && !pendingGroups.isEmpty()) {
                remaining();
                progress.emit(pendingGroups.remove());
            }
            if (result != null) break;
            long wait = TimeUnit.MILLISECONDS.toNanos(remaining());
            long now = System.nanoTime();
            Integer due = null;
            for (Map.Entry<Integer, Long> timer : timers.entrySet()) {
                long delay = timer.getValue() - now;
                if (delay <= 0) {
                    due = timer.getKey();
                    break;
                }
                wait = Math.min(wait, delay);
            }
            if (due != null) {
                timers.remove(due);
                global.getJSFunction("__dmTimerFire").call(due);
                continue;
            }
            Event event = events.poll(wait, TimeUnit.NANOSECONDS);
            if (event == null) continue;
            token.throwIfCancelled();
            if (unavailable != null) throw unavailable;
            queuedChars.addAndGet(-event.data.length());
            if (calls.containsKey(event.id)) {
                calls.remove(event.id);
                global.getJSFunction("__dmHttpComplete").call(event.id, event.data);
            }
        }
    }

    private static int number(Object arg) {
        return arg instanceof Number ? ((Number) arg).intValue() : 0;
    }

    private static final class Event {
        final int id;
        final String data;

        Event(int id, String data) {
            this.id = id;
            this.data = data;
        }
    }

    private void deliver(int id, String data) {
        if (queuedChars.addAndGet(data.length()) > 10 * 1024 * 1024) {
            queuedChars.addAndGet(FAILED.length() - data.length());
            data = FAILED;
        }
        events.offer(new Event(id, data));
    }

    private void request(int id, String url, String optionsJson) {
        if (++sent > 512) {
            cancel();
            return;
        }
        try {
            JSONObject options = new JSONObject(optionsJson);
            boolean binary = "base64".equals(options.optString("responseType"));
            Call call =
                    MobileDanmuHttp.create(
                            url,
                            options,
                            Math.min(searching ? 3000 : 8000, remaining()),
                            searching);
            calls.put(id, call);
            call.enqueue(
                    new Callback() {
                        public void onFailure(Call ignored, IOException error) {
                            deliver(id, FAILED);
                        }

                        public void onResponse(Call ignored, Response response) {
                            try (Response closeable = response) {
                                deliver(id, MobileDanmuHttp.encode(closeable, binary));
                            } catch (MobileDanmuHttp.Unavailable serviceError) {
                                unavailable = serviceError;
                                deliver(id, FAILED);
                            } catch (Exception badResponse) {
                                deliver(id, FAILED);
                            }
                        }
                    });
        } catch (Exception denied) {
            if (denied instanceof MobileDanmuHttp.Unavailable)
                unavailable = (MobileDanmuHttp.Unavailable) denied;
            calls.put(id, null);
            deliver(id, FAILED);
        }
    }
}
