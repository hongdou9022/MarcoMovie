package com.github.catvod;

/** Host Proxy ABI expected by CatVod spider reflection in Marco Movie Lite (API 14+). */
public final class Proxy {
    private static volatile int port = 9978;

    private Proxy() {}

    public static void set(int p) {
        if (p > 0) port = p;
    }

    public static int getPort() {
        return port;
    }

    public static String getUrl() {
        String base = getHostUrl();
        return base.isEmpty() ? "" : base + "/proxy";
    }

    public static String getHostUrl() {
        return com.pilipala.marcomovie.lite.LiteLocalProxy.authorizedBase();
    }
}
