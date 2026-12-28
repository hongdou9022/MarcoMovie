package com.pilipala.emby;

import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A .js.md5 / .cjs.md5 URL describes a sibling file, not a JSON or TVBox API. */
public final class CheckedScript {
    private static final String BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}]");
    private static final Pattern START =
            Pattern.compile(
                    "\\b(?:module\\s{0,64}\\.\\s{0,64})?exports\\s{0,64}\\.\\s{0,64}start\\s{0,64}=(?!=)"
                            + "|\\bmodule\\s{0,64}\\.\\s{0,64}exports\\s{0,64}=(?!=)\\s{0,64}\\{(?:[^{}]{0,1024},)?\\s{0,64}(?:start|'start'|\"start\")\\s{0,64}:");
    private static final String HEX = "[a-fA-F0-9]{32}";
    private static final Pattern GNU = Pattern.compile("(" + HEX + ")[ \\t]+\\*?([^\\r\\n/]+)");
    private static final Pattern BSD =
            Pattern.compile("(?i)MD5[ \\t]*\\(([^()\\r\\n/]+)\\)[ \\t]*=[ \\t]*(" + HEX + ")");
    private static final String FILE = "\"file\"\\s*:\\s*\"([^\"\\\\/\\p{Cntrl}]+)\"";
    private static final Pattern JSON =
            Pattern.compile(
                    "\\{\\s*(?:"
                            + FILE
                            + "\\s*,\\s*)?\"(?:md5|MD5|hash|checksum)\"\\s*:\\s*\"("
                            + HEX
                            + ")\"(?:\\s*,\\s*"
                            + FILE
                            + ")?\\s*\\}");
    public final String code, base;

    private CheckedScript(String code, String base) {
        this.code = code;
        this.base = base;
    }

    public static boolean matches(String input) {
        try {
            String path = new URL(input).getPath().toLowerCase(Locale.US);
            return path.endsWith(".js.md5") || path.endsWith(".cjs.md5");
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True for CatPaw / CatVod companion config entry URLs (e.g. index.config.js / .cjs). */
    public static boolean isConfigJs(String input) {
        try {
            String path = new URL(input).getPath().toLowerCase(Locale.US);
            return path.endsWith("/index.config.js")
                    || path.endsWith("/index.config.cjs")
                    || path.equals("index.config.js")
                    || path.equals("index.config.cjs");
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True if the input URL contains userinfo credentials in the authority segment. */
    public static boolean hasCredentials(String input) {
        if (input == null) return false;
        try {
            URI uri = new URI(input.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            return uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty();
        } catch (Exception ignored) {
            return input.contains("://") && input.contains("@");
        }
    }

    /**
     * Derives sibling CatPaw bundle entry URLs from an {@code index.config.js} / {@code
     * index.config.cjs} URL while preserving authority, credentials, and query parameters.
     */
    public static String[] companionBundleCandidates(String input) {
        if (!isConfigJs(input)) return new String[0];
        try {
            URI original = new URI(input.trim());
            String rawPath = original.getRawPath();
            if (rawPath == null) return new String[0];
            int slash = rawPath.lastIndexOf('/');
            String dir = slash >= 0 ? rawPath.substring(0, slash + 1) : "/";
            String prefix = original.getScheme() + "://" + original.getRawAuthority() + dir;
            String query = original.getRawQuery() == null ? "" : "?" + original.getRawQuery();
            return new String[] {
                prefix + "index.js.md5" + query,
                prefix + "index.cjs.md5" + query,
                prefix + "index.js" + query,
                prefix + "index.cjs" + query
            };
        } catch (Exception ignored) {
            return new String[0];
        }
    }

    /** Shared with the local service host; Lite can classify without linking that API 21+ host. */
    public static boolean isBundle(String code) {
        if (code == null || code.isEmpty()) return false;
        if (code.contains("catServerFactory")
                && (code.contains("catDartServerPort")
                        || START.matcher(code).find()
                        || hasModuleExportProp(code, "start"))) {
            return true;
        }
        return code.contains("start")
                && code.contains("stop")
                && hasModuleExportProp(code, "start")
                && hasModuleExportProp(code, "stop");
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '$';
    }

    private static int skipWs(String s, int i, int limit) {
        while (i < limit) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') i++;
            else break;
        }
        return i;
    }

    /**
     * Evaluates a bracket string expression such as {@code ['exports']} or {@code ['expor'+'ts']}.
     * Returns the index immediately after {@code ]}, or -1 if it is not a simple literal concat.
     */
    private static int parseBracketStringExpr(String code, int openBracket, StringBuilder out) {
        int limit = Math.min(code.length(), openBracket + 96);
        int i = skipWs(code, openBracket + 1, limit);
        int parts = 0;
        while (i < limit && parts < 6) {
            char quote = code.charAt(i);
            if (quote != '\'' && quote != '"') return -1;
            i++;
            int start = i;
            while (i < limit && code.charAt(i) != quote) {
                char ch = code.charAt(i);
                if (ch == '\\' || ch == '\r' || ch == '\n') return -1;
                i++;
            }
            if (i >= limit) return -1;
            out.append(code, start, i);
            i++;
            parts++;
            i = skipWs(code, i, limit);
            if (i < limit && code.charAt(i) == ']') return i + 1;
            if (i < limit && code.charAt(i) == '+') {
                i = skipWs(code, i + 1, limit);
                continue;
            }
            return -1;
        }
        return -1;
    }

    private static boolean matchesObjectKey(String code, int pos, int limit, String prop) {
        int len = prop.length();
        if (pos >= limit) return false;
        char first = code.charAt(pos);
        int after;
        if (first == '\'' || first == '"') {
            if (pos + 1 + len >= limit) return false;
            if (!code.regionMatches(pos + 1, prop, 0, len)) return false;
            if (code.charAt(pos + 1 + len) != first) return false;
            after = pos + 2 + len;
        } else {
            if (pos + len > limit) return false;
            if (!code.regionMatches(pos, prop, 0, len)) return false;
            after = pos + len;
            if (after < limit && isIdentChar(code.charAt(after))) return false;
        }
        after = skipWs(code, after, limit);
        if (after >= limit) return false;
        char sep = code.charAt(after);
        return sep == ':' || sep == ',' || sep == '}';
    }

    private static boolean objectLiteralHasProperty(String code, int openBrace, String prop) {
        int limit = Math.min(code.length(), openBrace + 2048);
        int depth = 1;
        boolean expectKey = true;
        int i = openBrace + 1;
        while (i < limit && depth > 0) {
            if (depth == 1 && expectKey) {
                i = skipWs(code, i, limit);
                if (i >= limit) return false;
                if (code.charAt(i) == '}') return false;
                if (matchesObjectKey(code, i, limit, prop)) return true;
                expectKey = false;
            }
            char c = code.charAt(i);
            if (c == '\'' || c == '"') {
                char quote = c;
                i++;
                while (i < limit) {
                    char ch = code.charAt(i);
                    if (ch == '\\') {
                        i += 2;
                        continue;
                    }
                    if (ch == quote) break;
                    i++;
                }
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
            } else if (depth == 1 && c == ',') {
                expectKey = true;
            }
            i++;
        }
        return false;
    }

    private static boolean matchesExportAssignmentRhs(String code, int afterTarget, String prop) {
        int limit = Math.min(code.length(), afterTarget + 2100);
        int i = skipWs(code, afterTarget, limit);
        if (i >= limit) return false;
        char c = code.charAt(i);
        if (c == '=') {
            if (i + 1 < limit && code.charAt(i + 1) == '=') return false;
            int rhs = skipWs(code, i + 1, limit);
            return rhs < limit
                    && code.charAt(rhs) == '{'
                    && objectLiteralHasProperty(code, rhs, prop);
        }
        if (c == '.') {
            int p = skipWs(code, i + 1, limit);
            int len = prop.length();
            if (p + len > limit || !code.regionMatches(p, prop, 0, len)) return false;
            int after = p + len;
            if (after < limit && isIdentChar(code.charAt(after))) return false;
            after = skipWs(code, after, limit);
            return after < limit
                    && code.charAt(after) == '='
                    && (after + 1 >= limit || code.charAt(after + 1) != '=');
        }
        if (c == '[') {
            StringBuilder key = new StringBuilder();
            int afterBracket = parseBracketStringExpr(code, i, key);
            if (afterBracket < 0 || !prop.equals(key.toString())) return false;
            int after = skipWs(code, afterBracket, limit);
            return after < limit
                    && code.charAt(after) == '='
                    && (after + 1 >= limit || code.charAt(after + 1) != '=');
        }
        return false;
    }

    private static boolean hasModuleExportProp(String code, String prop) {
        int len = code.length();
        for (int pos = code.indexOf("exports"); pos >= 0; pos = code.indexOf("exports", pos + 7)) {
            if (pos > 0 && isIdentChar(code.charAt(pos - 1))) continue;
            int end = pos + 7;
            if (end < len && isIdentChar(code.charAt(end))) continue;
            if (matchesExportAssignmentRhs(code, end, prop)) return true;
        }
        for (int pos = code.indexOf("module"); pos >= 0; pos = code.indexOf("module", pos + 6)) {
            if (pos > 0 && isIdentChar(code.charAt(pos - 1))) continue;
            int end = pos + 6;
            if (end < len && isIdentChar(code.charAt(end))) continue;
            int bracket = skipWs(code, end, Math.min(len, end + 16));
            if (bracket >= len || code.charAt(bracket) != '[') continue;
            StringBuilder target = new StringBuilder();
            int afterBracket = parseBracketStringExpr(code, bracket, target);
            if (afterBracket < 0 || !"exports".equals(target.toString())) continue;
            if (matchesExportAssignmentRhs(code, afterBracket, prop)) return true;
        }
        return false;
    }

    // A URL is never attached to an error: parser, redirect and transport exceptions may echo it.
    private static final class ImportError extends IOException {
        ImportError(String reason) {
            super(reason);
        }
    }

    public static CheckedScript read(String input) throws Exception {
        try {
            return checked(input);
        } catch (ImportError safe) {
            throw safe;
        } catch (InterruptedIOException interrupted) {
            throw new InterruptedIOException("脚本订阅读取超时或已取消");
        } catch (Exception ignored) {
            throw new IOException("脚本订阅读取失败，请检查地址与网络");
        }
    }

    private static CheckedScript checked(String input) throws Exception {
        if (input == null) throw new ImportError("请输入有效的脚本订阅地址");
        String trimmed = input.trim();
        URI original = new URI(trimmed);
        boolean secure = "https".equalsIgnoreCase(original.getScheme());
        if ((!secure && !"http".equalsIgnoreCase(original.getScheme()))
                || original.getHost() == null
                || !matches(trimmed)
                || original.getPort() > 65535
                || original.getPort() == 0) throw new ImportError("请输入有效的脚本订阅地址");
        String credentials = original.getUserInfo();
        if (credentials != null) {
            String raw = original.getRawUserInfo();
            int colon = raw.indexOf(':');
            if (colon <= 0
                    || raw.substring(0, colon).toLowerCase(Locale.US).contains("%3a")
                    || CONTROL.matcher(credentials).find())
                throw new ImportError("请检查脚本订阅的账号和密码格式");
        }
        String auth =
                credentials == null
                        ? null
                        : "Basic "
                                + Base64.encodeToString(
                                        credentials.getBytes("UTF-8"), Base64.NO_WRAP);
        long deadline = System.nanoTime() + 45000000000L;
        URI clean = withoutCredentials(original, original.getRawPath());
        Response checksum = fetch(clean, auth, 1024, deadline, false);
        String path = checksum.url.getRawPath();
        String lowerPath = path.toLowerCase(Locale.US);
        if (!lowerPath.endsWith(".js.md5") && !lowerPath.endsWith(".cjs.md5"))
            throw new ImportError("脚本订阅跳转后的地址不是校验文件");
        URI script = withoutCredentials(checksum.url, path.substring(0, path.length() - 4));
        String filename = script.getPath().substring(script.getPath().lastIndexOf('/') + 1);
        String digest = parseDigest(new String(checksum.bytes, "UTF-8"), filename);
        Response body = fetch(script, auth, 16 * 1024 * 1024, deadline, true);
        StringBuilder actual = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(body.bytes))
            actual.append(String.format(Locale.US, "%02x", b & 255));
        if (!digest.equalsIgnoreCase(actual.toString())) throw new ImportError("脚本校验不一致，请稍后重新导入");
        String text = new String(body.bytes, "UTF-8");
        if (body.bytes.length > 2 * 1024 * 1024 && !isBundle(text))
            throw new ImportError("独立脚本超过 2 MB");
        String baseUrl =
                sameOrigin(script, body.url) ? body.url.toASCIIString() : script.toASCIIString();
        return new CheckedScript(text, baseUrl);
    }

    private static String parseDigest(String raw, String filename) throws IOException {
        String value = raw.trim();
        if (value.startsWith("\uFEFF")) value = value.substring(1).trim();
        if (value.matches(HEX)) return value;
        Matcher gnu = GNU.matcher(value);
        if (gnu.matches() && filename.equals(gnu.group(2))) return gnu.group(1);
        Matcher bsd = BSD.matcher(value);
        if (bsd.matches() && filename.equals(bsd.group(1))) return bsd.group(2);
        // One digest and at most one matching file. Never choose between conflicting checksums.
        Matcher json = JSON.matcher(value);
        if (json.matches()
                && (json.group(1) == null || json.group(3) == null)
                && (json.group(1) == null || filename.equals(json.group(1)))
                && (json.group(3) == null || filename.equals(json.group(3)))) return json.group(2);
        throw new ImportError("订阅没有返回有效的 MD5 摘要");
    }

    private static URI withoutCredentials(URI uri, String path) throws Exception {
        String authority = uri.getRawAuthority();
        return new URI(
                uri.getScheme()
                        + "://"
                        + authority.substring(authority.lastIndexOf('@') + 1)
                        + path
                        + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
    }

    private static final class Response {
        final URI url;
        final byte[] bytes;

        Response(URI url, byte[] bytes) {
            this.url = url;
            this.bytes = bytes;
        }
    }

    private static int port(URI url) {
        if (url.getPort() != -1) return url.getPort();
        return "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a != null
                && b != null
                && a.getScheme() != null
                && a.getHost() != null
                && a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int timeout(long deadline, int maximum) throws IOException {
        long left = deadline - System.nanoTime();
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        return (int) Math.min(maximum, Math.max(1L, left / 1000000L));
    }

    private static Response fetch(
            URI initial,
            String auth,
            int limit,
            long deadline,
            boolean allowCrossOriginPayloadRedirect)
            throws Exception {
        URI current = initial;
        String activeAuth = auth;
        String userAgent = "okhttp/3.15";
        boolean retriedUa = false;
        int hops = 0;
        while (true) {
            int connect = timeout(deadline, 10000);
            HttpURLConnection c = (HttpURLConnection) current.toURL().openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(connect);
                c.setReadTimeout(timeout(deadline, 15000));
                c.setRequestProperty("User-Agent", userAgent);
                if (activeAuth != null) c.setRequestProperty("Authorization", activeAuth);
                int status = c.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String location = c.getHeaderField("Location");
                    if (hops >= 4
                            || location == null
                            || location.trim().isEmpty()
                            || location.length() > 8192
                            || CONTROL.matcher(location).find())
                        throw new ImportError("脚本订阅跳转无效或次数过多");
                    String target = location.trim();
                    // URI.resolve("?v=2") would incorrectly drop the current file name.
                    URI next =
                            current.resolve(
                                    new URI(
                                            target.startsWith("?")
                                                    ? current.getRawPath() + target
                                                    : target));
                    String nextScheme = next.getScheme();
                    boolean nextHttp =
                            "http".equalsIgnoreCase(nextScheme)
                                    || "https".equalsIgnoreCase(nextScheme);
                    if (!nextHttp
                            || next.getHost() == null
                            || next.getHost().isEmpty()
                            || next.getRawUserInfo() != null
                            || next.getPort() > 65535
                            || next.getPort() == 0) throw new ImportError("脚本订阅跳转地址无效");
                    boolean sameAsInitial = sameOrigin(initial, next);
                    if (!allowCrossOriginPayloadRedirect) {
                        boolean safeUpgrade =
                                "http".equalsIgnoreCase(initial.getScheme())
                                        && "https".equalsIgnoreCase(nextScheme)
                                        && initial.getHost().equalsIgnoreCase(next.getHost())
                                        && port(initial) == 80
                                        && port(next) == 443;
                        if (!sameAsInitial && !safeUpgrade) {
                            throw new ImportError("仅允许脚本校验文件在同一来源内跳转");
                        }
                    } else if (!sameAsInitial) {
                        // Never leak Basic Authorization across origins or scheme downgrades; the
                        // downloaded payload is still verified against the trusted MD5 checksum.
                        activeAuth = null;
                    }
                    current = withoutCredentials(next, next.getRawPath());
                    hops++;
                    continue;
                }
                if (status == 403 && !retriedUa) {
                    retriedUa = true;
                    userAgent = BROWSER_UA;
                    continue;
                }
                if (status == 401) throw new ImportError("脚本订阅认证失败（HTTP 401），请检查账号和密码");
                if (status != 200) throw new ImportError("脚本订阅读取失败（HTTP " + status + "）");
                InputStream in = c.getInputStream();
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        timeout(deadline, 15000);
                        if (out.size() + n > limit) throw new ImportError("脚本订阅超过大小限制");
                        out.write(buffer, 0, n);
                    }
                    timeout(deadline, 15000);
                    return new Response(current, out.toByteArray());
                } finally {
                    in.close();
                }
            } finally {
                c.disconnect();
            }
        }
    }
}
