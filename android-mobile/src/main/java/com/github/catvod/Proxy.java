package com.github.catvod;

/** Host Proxy ABI expected by ProGuarded CatVod spider reflection. */
public final class Proxy {
    private static volatile int port = 9978;

    private Proxy() {}

    public static void init() {}

    public static void set(int p) {
        if (p > 0) port = p;
    }

    public static int getPort() {
        return port;
    }

    public static String getUrl() {
        return getUrl(true);
    }

    public static String getUrl(boolean local) {
        return getHostUrl(local) + "/proxy";
    }

    public static String getUrl(String siteKey, String param) {
        StringBuilder sb = new StringBuilder(getUrl(true)).append("?do=js");
        if (siteKey != null && !siteKey.isEmpty()) {
            sb.append("&site=").append(siteKey);
        }
        if (param != null && !param.isEmpty()) {
            sb.append(param.startsWith("&") ? param : "&" + param);
        }
        return sb.toString();
    }

    public static String getHostUrl() {
        return getHostUrl(true);
    }

    public static String getHostUrl(boolean local) {
        if (!local) {
            try {
                Class<?> cls = Class.forName("com.pilipala.marcomovie.CspEngine");
                Object res = cls.getMethod("detectLanAddress").invoke(null);
                if (res instanceof String) {
                    String lan = ((String) res).trim();
                    if (!lan.isEmpty()) {
                        return "http://" + lan + ":" + port;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return "http://127.0.0.1:" + port;
    }
}
