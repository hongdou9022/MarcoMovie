package com.github.catvod.crawler;

/** Host logging ABI. Avoid recording remote URLs, tokens or response bodies. */
public final class SpiderDebug {
    private static final java.util.regex.Pattern OKHTTP_HEADER_VAL =
            java.util.regex.Pattern.compile(
                    "Unexpected char (0x[0-9a-fA-F]+) at (\\d+) in ([A-Za-z0-9_-]+) value");
    private static final java.util.regex.Pattern SQLITE_SCHEMA_ERR =
            java.util.regex.Pattern.compile("(no such (?:table|column): [A-Za-z0-9_\\.]+)");

    public static void log(String message) {}

    public static void log(Throwable error) {
        if (error == null) return;
        StringBuilder sb = new StringBuilder(error.getClass().getName());
        String msg = error.getMessage();
        if (msg != null) {
            java.util.regex.Matcher m = OKHTTP_HEADER_VAL.matcher(msg);
            if (m.find()) {
                sb.append(" [char=")
                        .append(m.group(1))
                        .append(" pos=")
                        .append(m.group(2))
                        .append(" header=")
                        .append(m.group(3))
                        .append(']');
            } else {
                java.util.regex.Matcher sm = SQLITE_SCHEMA_ERR.matcher(msg);
                if (sm.find()) {
                    sb.append(" [").append(sm.group(1)).append(']');
                }
            }
        }
        StackTraceElement[] frames = error.getStackTrace();
        if (frames != null) {
            int limit = Math.min(10, frames.length);
            boolean hasSpiderFrame = false;
            for (int i = 0; i < limit; i++) {
                StackTraceElement f = frames[i];
                if (f.getClassName().startsWith("com.github.catvod.spider.")) {
                    hasSpiderFrame = true;
                }
                sb.append(" <- ")
                        .append(f.getClassName())
                        .append('.')
                        .append(f.getMethodName())
                        .append(':')
                        .append(f.getLineNumber());
            }
            if (!hasSpiderFrame) {
                int added = 0;
                for (int i = limit; i < frames.length && added < 4; i++) {
                    StackTraceElement f = frames[i];
                    if (f.getClassName().startsWith("com.github.catvod.spider.")) {
                        if (added == 0) sb.append(" | spider=");
                        else sb.append(" <- ");
                        sb.append(f.getClassName())
                                .append('.')
                                .append(f.getMethodName())
                                .append(':')
                                .append(f.getLineNumber());
                        added++;
                    }
                }
            }
        }
        Throwable cause = error.getCause();
        if (cause != null && cause != error) {
            sb.append(" | cause=").append(cause.getClass().getName());
        }
        android.util.Log.w("SourceExtension", sb.toString());
    }

    public static void log(Exception error) {
        log((Throwable) error);
    }
}
