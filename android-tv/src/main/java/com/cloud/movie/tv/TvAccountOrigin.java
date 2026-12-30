package com.cloud.movie.tv;

import java.net.URI;
import java.io.IOException;
import java.util.Locale;

/** Canonical HTTPS origin for authentication and owner-scoped local state. */
final class TvAccountOrigin {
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
