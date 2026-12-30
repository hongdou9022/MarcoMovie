package com.cloud.movie;

import java.net.URI;
import java.io.IOException;
import java.util.Locale;

/** Canonical HTTPS origin for authentication and owner-scoped local state. */
final class MobileAccountOrigin {
    static String tvTicket(String raw, String signedOrigin) throws Exception {
        if (raw == null || raw.length() > 2048) throw new IOException("无效登录码");
        java.util.regex.Matcher match =
                java.util.regex.Pattern.compile(
                                "cloudtv://login[?]server=([^&#]+)&ticket=([a-f0-9]{64})")
                        .matcher(raw);
        if (!match.matches()) throw new IOException("无效登录码");
        String origin = parse(java.net.URLDecoder.decode(match.group(1), "UTF-8"));
        if (!origin.equals(signedOrigin)) throw new IOException("电视与手机登录的网站不一致");
        return match.group(2);
    }

    static String parse(String raw) throws Exception {
        URI u = new URI(raw.trim());
        int port = u.getPort();
        if (!"https".equalsIgnoreCase(u.getScheme())
                || u.getHost() == null
                || u.getRawUserInfo() != null
                || u.getRawQuery() != null
                || u.getRawFragment() != null
                || !("".equals(u.getRawPath()) || "/".equals(u.getRawPath()))
                || u.getRawAuthority().endsWith(":")
                || port == 0
                || port > 65535) throw new IOException("请输入有效的 HTTPS 网站根地址");
        return new URI(
                        "https",
                        null,
                        u.getHost().toLowerCase(Locale.ROOT),
                        port == 443 ? -1 : port,
                        null,
                        null,
                        null)
                .toASCIIString();
    }
}
