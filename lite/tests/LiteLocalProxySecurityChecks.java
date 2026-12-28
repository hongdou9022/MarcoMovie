// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.lite;

import java.io.*;
import java.net.*;
import java.util.*;

/** Loopback-only defensive regression with synthetic plugin callbacks; no external content. */
public final class LiteLocalProxySecurityChecks {
    private static int checks;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    private static String request(int port, String method, String path, String headers) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        try {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write((method + " " + path + " HTTP/1.1\r\n"
                    + headers + "\r\n").getBytes("ISO-8859-1"));
            socket.getOutputStream().flush();
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] bytes = new byte[1024];
            int n;
            while ((n = socket.getInputStream().read(bytes)) >= 0) result.write(bytes, 0, n);
            return result.toString("UTF-8");
        } finally {
            socket.close();
        }
    }
    public static void main(String[] args) throws Exception {
        LiteLocalProxy p = LiteLocalProxy.ensureStarted(null);
        check(p != null, "start");
        try {
            int port = p.getPort();
            String host = "Host: 127.0.0.1:" + port + "\r\n";
            String base = LiteLocalProxy.authorizedBase();
            String route = new URL(base).getPath() + "/proxy?do=fixture";
            check(base.length() > 64 && com.github.catvod.Proxy.getUrl().equals(base + "/proxy"), "ABI");
            check(LiteLocalProxy.isOwnMediaAddress(base + "/proxy?do=fixture"), "protected route");
            String legacy = "http://127.0.0.1:" + port + "/proxy?do=fixture";
            check(LiteLocalProxy.authorizeMediaAddress(legacy).equals(base + "/proxy?do=fixture"), "local media");
            check(LiteLocalProxy.authorizeMediaAddress("https://example.invalid/proxy").equals("https://example.invalid/proxy"), "external unchanged");
            String result = request(port, "GET", route, host + "Range: bytes=0-2\r\n");
            check(result.startsWith("HTTP/1.1 206"), "authorized media");
            check(result.endsWith("abc"), "payload");
            check(LiteLocalProxy.redactCapability(base + "/proxy").indexOf(base) < 0, "credential redacted");
            check(result.contains("Cache-Control: no-store") && !result.toLowerCase(Locale.ROOT).contains("access-control-allow-origin"), "response policy");
            String head = request(port, "HEAD", route, host);
            check(head.startsWith("HTTP/1.1 206") && !head.endsWith("abc"), "HEAD");
            check(request(port, "GET", "/proxy?do=fixture", host).startsWith("HTTP/1.1 403"), "unauthorized rejected");
            check(request(port, "GET", route, "Host: example.invalid\r\n").startsWith("HTTP/1.1 403"), "host rejected");
            check(request(port, "GET", route, host + "Origin: https://example.invalid\r\n").startsWith("HTTP/1.1 403"), "origin rejected");
            check(request(port, "GET", route, host + "Sec-Fetch-Site: cross-site\r\n").startsWith("HTTP/1.1 403"), "cross-site rejected");
            check(request(port, "GET", route, host + host).startsWith("HTTP/1.1 400"), "duplicate host rejected");
            check(request(port, "POST", route, host).startsWith("HTTP/1.1 405"), "unsupported method");
            check(request(port, "GET", route, host + "Content-Length: 1\r\n").startsWith("HTTP/1.1 400"), "unexpected body rejected");

            check(request(port, "GET", route, "").startsWith("HTTP/1.1 403"), "missing host");
            check(request(port, "GET", route, host + "Origin: null\r\n").startsWith("HTTP/1.1 403"), "opaque origin");
            check(request(port, "GET", route, host + "Origin: http://127.0.0.1:" + port + "\r\nOrigin: null\r\n").startsWith("HTTP/1.1 400"), "duplicate origin");
            check(request(port, "GET", route, host + "Sec-Fetch-Site: same-site\r\n").startsWith("HTTP/1.1 403"), "same-site not same-origin");
            check(request(port, "GET", route, host + "Transfer-Encoding: chunked\r\n").startsWith("HTTP/1.1 400"), "transfer coding");
            check(request(port, "GET", route, host + "Content-Length: 0\r\nContent-Length: 0\r\n").startsWith("HTTP/1.1 400"), "duplicate length");
            check(request(port, "GET", route, host + " Broken: header\r\n").startsWith("HTTP/1.1 400"), "folded header");
            check(request(port, "GET", route, host + "Origin=http://localhost\r\n").startsWith("HTTP/1.1 400"), "malformed header");
            check(request(port, "GET", base + "/proxy?do=fixture", host).startsWith("HTTP/1.1 403"), "absolute-form refused");
            check(request(port, "GET", new URL(base).getPath() + "/unknown", host).startsWith("HTTP/1.1 404"), "unknown protected route");
            check(LiteCspEngine.proxyCalls == 2, "rejected requests never invoked callbacks");
            String action = new URL(base).getPath() + "/action?do=refresh&path=fixture";
            check(request(port, "GET", action, host).startsWith("HTTP/1.1 200"), "authorized callback");
            check(request(port, "HEAD", action, host).startsWith("HTTP/1.1 405"), "HEAD has no side effect");
            check(request(port, "GET", "/action?do=refresh&path=fixture", host).startsWith("HTTP/1.1 403"), "unauthorized callback");
            check(LiteCspEngine.actionCalls == 1, "only authorized action reached stub");

            Socket pending = new Socket("127.0.0.1", port);
            pending.setSoTimeout(3000);
            pending.getOutputStream().write(("GET " + action + " HTTP/1.1\r\n" + host).getBytes("ISO-8859-1"));
            pending.getOutputStream().flush();
            ArrayList<Socket> burst = new ArrayList<Socket>();
            for (int n = 0; n < 18; n++) {
                Socket s = new Socket("127.0.0.1", port);
                s.setSoTimeout(3000);
                s.getOutputStream().write(("GET " + action + " HTTP/1.1\r\n" + host).getBytes("ISO-8859-1"));
                s.getOutputStream().flush();
                burst.add(s);
            }
            Thread.sleep(300);
            p.close();
            for (Socket s : burst) {
                try {
                    check(s.getInputStream().read() == -1, "queued or active socket closed");
                } catch (SocketTimeoutException hungSocket) {
                    throw new AssertionError("socket hung after close", hungSocket);
                } catch (IOException closedSocket) {
                    check(true, "queued or active socket reset");
                } finally { s.close(); }
            }
            try {
                pending.getOutputStream().write("\r\n".getBytes("ISO-8859-1"));
                pending.getOutputStream().flush();
                check(pending.getInputStream().read() == -1, "closed socket no response");
            } catch (SocketTimeoutException hungSocket) {
                throw new AssertionError("closed socket timed out", hungSocket);
            } catch (IOException closedSocket) {
                check(true, "closed socket reset");
            } finally { pending.close(); }
            check(LiteCspEngine.actionCalls == 1, "closed session cannot dispatch accepted partial request");
            p = LiteLocalProxy.ensureStarted(null);
            check(p != null && !base.equals(LiteLocalProxy.authorizedBase()), "session rotation");
            check(request(p.getPort(), "GET", route, "Host: 127.0.0.1:" + p.getPort() + "\r\n").startsWith("HTTP/1.1 403"), "stale session rejected");
        } finally { if (p != null) p.close(); }
        System.out.println("Lite proxy access regression: " + checks + " passed");
    }
}
