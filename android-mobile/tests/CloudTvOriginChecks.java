package com.cloud.movie;

public final class CloudTvOriginChecks {
    public static void main(String[] args) throws Exception {
        String[][] ok = {
            {" https://EXAMPLE.test:443/ ", "https://example.test"},
            {"https://Example.test:8443", "https://example.test:8443"},
            {"https://[::1]:443", "https://[::1]"}
        };
        for (String[] v : ok)
            if (!v[1].equals(MobileAccountOrigin.parse(v[0]))) throw new AssertionError(v[0]);
        String[] bad = {
            "http://a.test",
            "https://a.test:0",
            "https://a.test:65536",
            "https://a.test:",
            "https://u:p@a.test",
            "https://a.test/#x",
            "https://a.test/?x",
            "https://a.test/catalog",
            "https://a.test/%2f",
            "/host"
        };
        for (String v : bad) {
            try {
                MobileAccountOrigin.parse(v);
            } catch (Exception expected) {
                continue;
            }
            throw new AssertionError(v);
        }
        String t = "c".repeat(64), server = "https://example.test";
        String qr = "cloudtv://login?server=https%3A%2F%2Fexample.test&ticket=" + t;
        if (!t.equals(MobileAccountOrigin.tvTicket(qr, server)))
            throw new AssertionError("valid login");
        String[] corrupt = {
            qr + "#fragment",
            qr + "&server=other",
            qr.replace("example.", "evil."),
            qr.replace("https", "http"),
            qr.replace("example.", "attacker%40example."),
            qr.substring(0, qr.length() - 1),
            qr.replace("login", "pair")
        };
        for (String v : corrupt) {
            try {
                MobileAccountOrigin.tvTicket(v, server);
            } catch (Exception expected) {
                continue;
            }
            throw new AssertionError(v);
        }
        System.out.println(
                "PASS: "
                        + (ok.length + bad.length + 1 + corrupt.length)
                        + " account origin and TV ticket cases");
    }
}
