package com.cloud.movie.tv;

public final class CloudTvOriginChecks {
    public static void main(String[] args) throws Exception {
        String[][] ok = {
            {" https://EXAMPLE.test:443/ ", "https://example.test"},
            {"https://Example.test:8443", "https://example.test:8443"},
            {"https://[::1]:443", "https://[::1]"}
        };
        for (String[] v : ok)
            if (!v[1].equals(TvAccountOrigin.parse(v[0]))) throw new AssertionError(v[0]);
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
                TvAccountOrigin.parse(v);
            } catch (Exception expected) {
                continue;
            }
            throw new AssertionError(v);
        }
        System.out.println("PASS: " + (ok.length + bad.length) + " account origin cases");
    }
}
