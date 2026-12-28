package com.pilipala.source;

import org.json.JSONException;

/** Keep a plugin's response body and its parser's input out of UI and failure telemetry. */
public final class PluginResponse {
    private PluginResponse() {}

    public static String formatFailure(Throwable error) {
        for (int i = 0; error != null && i < 6; i++, error = error.getCause()) {
            if (!(error instanceof JSONException)) continue;
            String message = error.getMessage();
            if (message != null) {
                String prefix =
                        message.substring(0, Math.min(120, message.length()))
                                .toLowerCase(java.util.Locale.ROOT);
                if (prefix.contains("<!doctype")
                        || prefix.contains("<html")
                        || prefix.contains("<head>")
                        || prefix.contains("<body>")) return "片源返回了网页，无法读取影片数据。请切换其他片源或稍后重试。";
            }
            return "片源返回的数据格式有误。请切换其他片源或稍后重试。";
        }
        return "";
    }
}
