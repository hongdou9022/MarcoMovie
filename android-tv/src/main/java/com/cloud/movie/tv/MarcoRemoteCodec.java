package com.cloud.movie.tv;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Pure-JVM, zero-dependency implementation of frozen Marco Application Remote Protocol v1.0
 * framing, strict RFC 8259 JSON codec, canonical digest, and pairing URI validation.
 *
 * <p>Compatible with Android API 23+ (no {@code java.util.Base64}, no {@code java.util.function},
 * no {@code Long.parseUnsignedLong}).
 */
final class MarcoRemoteCodec {
    static final int PROTOCOL_VERSION = 1;
    static final int MIN_FRAME_BYTES = 2;
    static final int MAX_FRAME_BYTES = 16384;
    static final int MAX_JSON_DEPTH = 8;
    static final int MAX_PAIR_URI_LEN = 512;
    static final int MAX_TEXT_UTF8_BYTES = 4096;
    static final int MAX_PAIRED_CLIENTS = 8;
    static final int MAX_PAIR_FAILURES = 5;
    static final int DEDUP_CACHE_SIZE = 64;
    static final int MAX_COMMANDS_PER_SEC = 12;
    static final int MAX_IN_FLIGHT = 4;
    static final int DEFAULT_HEARTBEAT_MS = 5000;
    static final int DEFAULT_IDLE_TIMEOUT_MS = 15000;
    static final int DEFAULT_PAIR_WINDOW_MS = 120000;
    static final int DEFAULT_DEADLINE_MS = 1500;
    static final int MAX_DEADLINE_MS = 5000;

    static final Set<String> VALID_APPS =
            Collections.unmodifiableSet(
                    new HashSet<String>(Arrays.asList("marcotv", "marcomovie")));
    static final Set<String> VALID_CLIENT_PLATFORMS =
            Collections.unmodifiableSet(
                    new HashSet<String>(Arrays.asList("ios", "android", "harmonyos", "cli")));
    static final Set<String> VALID_SURFACES =
            Collections.unmodifiableSet(
                    new HashSet<String>(
                            Arrays.asList(
                                    "cards", "browse", "search", "input", "player", "live",
                                    "blocked")));
    static final Set<String> VALID_INPUT_KINDS =
            Collections.unmodifiableSet(
                    new HashSet<String>(
                            Arrays.asList(
                                    "search", "text", "url", "multiline", "pin", "password")));
    static final Set<String> VALID_DIRS =
            Collections.unmodifiableSet(
                    new HashSet<String>(Arrays.asList("up", "down", "left", "right")));
    static final Set<String> VALID_ACTIONS =
            Collections.unmodifiableSet(
                    new HashSet<String>(
                            Arrays.asList("confirm", "back", "home", "menu", "settings")));
    static final Set<String> VALID_MEDIA_OPS =
            Collections.unmodifiableSet(
                    new HashSet<String>(
                            Arrays.asList(
                                    "play", "pause", "toggle", "seekTo", "seekDelta", "setSpeed")));

    private static final Set<String> PAIR_KEYS =
            Collections.unmodifiableSet(
                    new HashSet<String>(
                            Arrays.asList("deviceId", "app", "host", "port", "fp", "ticket")));

    private static final Pattern UUID_RE =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern FP_RE = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern TOKEN32_RE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    private static final Pattern PORT_RE = Pattern.compile("^[1-9][0-9]{0,4}$");
    private static final Pattern SEQ_RE = Pattern.compile("^[1-9][0-9]{0,19}$");
    private static final BigInteger UINT64_MAX = new BigInteger("18446744073709551615");

    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final char[] B64URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
    private static final int[] B64URL_DEC = new int[128];

    static {
        Arrays.fill(B64URL_DEC, -1);
        for (int i = 0; i < B64URL.length; i++) {
            B64URL_DEC[B64URL[i]] = i;
        }
    }

    private static final SecureRandom RNG = new SecureRandom();

    private MarcoRemoteCodec() {}

    static final class ProtocolException extends Exception {
        final String code;

        ProtocolException(String code, String message) {
            super(message != null ? message : code);
            this.code = code;
        }
    }

    static final class PairingUri {
        final String deviceId;
        final String app;
        final String host;
        final int port;
        final String fp;
        final String ticket;

        PairingUri(String deviceId, String app, String host, int port, String fp, String ticket) {
            this.deviceId = deviceId;
            this.app = app;
            this.host = host;
            this.port = port;
            this.fp = fp;
            this.ticket = ticket;
        }
    }

    static boolean isValidUuid(Object value) {
        return value instanceof String && UUID_RE.matcher((String) value).matches();
    }

    static boolean isValidFp(Object value) {
        return value instanceof String && FP_RE.matcher((String) value).matches();
    }

    static boolean isValidToken32b(Object value) {
        if (!(value instanceof String)) return false;
        String s = (String) value;
        if (!TOKEN32_RE.matcher(s).matches()) return false;
        byte[] decoded = decodeBase64UrlNoPad(s);
        return decoded != null && decoded.length == 32;
    }

    static String generateToken32b() {
        byte[] raw = new byte[32];
        RNG.nextBytes(raw);
        return encodeBase64UrlNoPad(raw);
    }

    static String randomHex128() {
        byte[] raw = new byte[16];
        RNG.nextBytes(raw);
        return toHex(raw);
    }

    static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String sha256Hex(String utf8) {
        return sha256Hex(utf8.getBytes(StandardCharsets.UTF_8));
    }

    static String toHex(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xff;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] ba = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(ba, bb);
    }

    static String encodeBase64UrlNoPad(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length * 4 + 2) / 3);
        int i = 0;
        while (i + 3 <= data.length) {
            int n = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8) | (data[i + 2] & 0xff);
            sb.append(B64URL[(n >>> 18) & 0x3f]);
            sb.append(B64URL[(n >>> 12) & 0x3f]);
            sb.append(B64URL[(n >>> 6) & 0x3f]);
            sb.append(B64URL[n & 0x3f]);
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int n = (data[i] & 0xff) << 16;
            sb.append(B64URL[(n >>> 18) & 0x3f]);
            sb.append(B64URL[(n >>> 12) & 0x3f]);
        } else if (rem == 2) {
            int n = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8);
            sb.append(B64URL[(n >>> 18) & 0x3f]);
            sb.append(B64URL[(n >>> 12) & 0x3f]);
            sb.append(B64URL[(n >>> 6) & 0x3f]);
        }
        return sb.toString();
    }

    static byte[] decodeBase64UrlNoPad(String text) {
        if (text == null) return null;
        int len = text.length();
        int rem = len % 4;
        if (rem == 1) return null;
        int outLen = (len / 4) * 3 + (rem == 2 ? 1 : (rem == 3 ? 2 : 0));
        byte[] out = new byte[outLen];
        int oi = 0;
        int i = 0;
        while (i + 4 <= len) {
            int c0 = b64Val(text.charAt(i));
            int c1 = b64Val(text.charAt(i + 1));
            int c2 = b64Val(text.charAt(i + 2));
            int c3 = b64Val(text.charAt(i + 3));
            if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null;
            int n = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
            out[oi++] = (byte) ((n >>> 16) & 0xff);
            out[oi++] = (byte) ((n >>> 8) & 0xff);
            out[oi++] = (byte) (n & 0xff);
            i += 4;
        }
        if (rem == 2) {
            int c0 = b64Val(text.charAt(i));
            int c1 = b64Val(text.charAt(i + 1));
            if (c0 < 0 || c1 < 0) return null;
            out[oi] = (byte) (((c0 << 2) | (c1 >>> 4)) & 0xff);
        } else if (rem == 3) {
            int c0 = b64Val(text.charAt(i));
            int c1 = b64Val(text.charAt(i + 1));
            int c2 = b64Val(text.charAt(i + 2));
            if (c0 < 0 || c1 < 0 || c2 < 0) return null;
            int n = (c0 << 18) | (c1 << 12) | (c2 << 6);
            out[oi++] = (byte) ((n >>> 16) & 0xff);
            out[oi] = (byte) ((n >>> 8) & 0xff);
        }
        return out;
    }

    private static int b64Val(char c) {
        return c < 128 ? B64URL_DEC[c] : -1;
    }

    static BigInteger parseSeq(Object value) throws ProtocolException {
        if (!(value instanceof String)) {
            throw new ProtocolException("invalid_payload", "seq must be a string");
        }
        String s = (String) value;
        if (!SEQ_RE.matcher(s).matches()) {
            throw new ProtocolException("invalid_payload", "seq invalid format");
        }
        BigInteger num = new BigInteger(s);
        if (num.compareTo(BigInteger.ONE) < 0 || num.compareTo(UINT64_MAX) > 0) {
            throw new ProtocolException("invalid_payload", "seq exceeds uint64");
        }
        return num;
    }

    static String sanitizeClientName(Object raw) {
        if (!(raw instanceof String)) return null;
        String trimmed = ((String) raw).trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7f) return null;
        }
        return trimmed;
    }

    static boolean isExactInt(Object v) {
        return (v instanceof Integer) || (v instanceof Long);
    }

    static long asLong(Object v) {
        return ((Number) v).longValue();
    }

    static boolean isStrictNumber(Object v) {
        return (v instanceof Integer) || (v instanceof Long) || (v instanceof Double);
    }

    static String decodeStrictUtf8(byte[] raw) throws ProtocolException {
        CharsetDecoder dec =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer cb = dec.decode(ByteBuffer.wrap(raw));
            return cb.toString();
        } catch (CharacterCodingException e) {
            throw new ProtocolException("invalid_utf8", "invalid UTF-8 bytes");
        }
    }

    // --- Framing ---

    static byte[] encodeFrame(Map<String, Object> obj) throws ProtocolException {
        if (obj == null) {
            throw new ProtocolException("top_level_not_object", "frame object is null");
        }
        checkDepth(obj, 0);
        byte[] body = toJson(obj, false).getBytes(StandardCharsets.UTF_8);
        if (body.length < MIN_FRAME_BYTES || body.length > MAX_FRAME_BYTES) {
            throw new ProtocolException(
                    "frame_length_out_of_range", "encoded frame length out of bounds");
        }
        byte[] out = new byte[4 + body.length];
        out[0] = (byte) ((body.length >>> 24) & 0xff);
        out[1] = (byte) ((body.length >>> 16) & 0xff);
        out[2] = (byte) ((body.length >>> 8) & 0xff);
        out[3] = (byte) (body.length & 0xff);
        System.arraycopy(body, 0, out, 4, body.length);
        return out;
    }

    static Map<String, Object> decodeFrameBytes(byte[] data) throws ProtocolException {
        if (data == null || data.length < 4) {
            throw new ProtocolException("truncated_frame", "incomplete 4-byte length header");
        }
        long length =
                ((data[0] & 0xffL) << 24)
                        | ((data[1] & 0xffL) << 16)
                        | ((data[2] & 0xffL) << 8)
                        | (data[3] & 0xffL);
        if (length < MIN_FRAME_BYTES || length > MAX_FRAME_BYTES) {
            throw new ProtocolException("frame_length_out_of_range", "frame length out of bounds");
        }
        if (data.length < 4 + (int) length) {
            throw new ProtocolException("truncated_frame", "truncated frame payload");
        }
        byte[] payload = Arrays.copyOfRange(data, 4, 4 + (int) length);
        return decodeStrictJsonObject(payload);
    }

    static Map<String, Object> readFrame(InputStream in) throws IOException, ProtocolException {
        byte[] header = new byte[4];
        int first = in.read();
        if (first < 0) {
            throw new EOFException("connection closed cleanly");
        }
        header[0] = (byte) first;
        readFully(in, header, 1, 3);
        long length =
                ((header[0] & 0xffL) << 24)
                        | ((header[1] & 0xffL) << 16)
                        | ((header[2] & 0xffL) << 8)
                        | (header[3] & 0xffL);
        if (length < MIN_FRAME_BYTES || length > MAX_FRAME_BYTES) {
            throw new ProtocolException("frame_length_out_of_range", "frame length out of bounds");
        }
        byte[] body = new byte[(int) length];
        readFully(in, body, 0, body.length);
        return decodeStrictJsonObject(body);
    }

    static void writeFrame(OutputStream out, Map<String, Object> obj)
            throws IOException, ProtocolException {
        byte[] encoded = encodeFrame(obj);
        out.write(encoded);
        out.flush();
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len)
            throws IOException, ProtocolException {
        int read = 0;
        while (read < len) {
            int n = in.read(buf, off + read, len - read);
            if (n < 0) {
                throw new ProtocolException("truncated_frame", "unexpected EOF mid-frame");
            }
            read += n;
        }
    }

    // --- Strict RFC 8259 JSON parser & encoder ---

    static Map<String, Object> decodeStrictJsonObject(byte[] raw) throws ProtocolException {
        String text = decodeStrictUtf8(raw);
        StrictJsonParser parser = new StrictJsonParser(text);
        Object value = parser.parseRoot();
        if (!(value instanceof Map)) {
            throw new ProtocolException("top_level_not_object", "top-level JSON must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> obj = (Map<String, Object>) value;
        return obj;
    }

    static String canonicalPayloadDigest(String msgType, Map<String, Object> payload)
            throws ProtocolException {
        Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
        wrapper.put("payload", payload != null ? payload : Collections.<String, Object>emptyMap());
        wrapper.put("type", msgType != null ? msgType : "");
        return sha256Hex(toJson(wrapper, true));
    }

    static String toJson(Object value, boolean sortKeys) throws ProtocolException {
        StringBuilder sb = new StringBuilder(128);
        writeJsonValue(sb, value, sortKeys, 0);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void checkDepth(Object value, int depth) throws ProtocolException {
        if (value instanceof Map) {
            int next = depth + 1;
            if (next > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            for (Object v : ((Map<?, ?>) value).values()) {
                checkDepth(v, next);
            }
        } else if (value instanceof List) {
            int next = depth + 1;
            if (next > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            for (Object item : (List<?>) value) {
                checkDepth(item, next);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeJsonValue(StringBuilder sb, Object value, boolean sortKeys, int depth)
            throws ProtocolException {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean) {
            sb.append(((Boolean) value).booleanValue() ? "true" : "false");
        } else if (value instanceof Integer || value instanceof Long) {
            sb.append(((Number) value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new ProtocolException("invalid_json", "non-finite JSON number");
            }
            sb.append(d);
        } else if (value instanceof String) {
            writeJsonString(sb, (String) value);
        } else if (value instanceof Map) {
            int next = depth + 1;
            if (next > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            Map<String, Object> raw = (Map<String, Object>) value;
            Map<String, Object> map = sortKeys ? new TreeMap<String, Object>(raw) : raw;
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJsonString(sb, e.getKey());
                sb.append(':');
                writeJsonValue(sb, e.getValue(), sortKeys, next);
            }
            sb.append('}');
        } else if (value instanceof List) {
            int next = depth + 1;
            if (next > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            sb.append('[');
            List<?> list = (List<?>) value;
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                writeJsonValue(sb, list.get(i), sortKeys, next);
            }
            sb.append(']');
        } else {
            throw new ProtocolException(
                    "invalid_json", "unsupported JSON value type: " + value.getClass().getName());
        }
    }

    private static void writeJsonString(StringBuilder sb, String s) throws ProtocolException {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    throw new ProtocolException("invalid_utf8", "lone high surrogate in string");
                }
                sb.append(c).append(s.charAt(++i));
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                throw new ProtocolException("invalid_utf8", "lone low surrogate in string");
            }
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append("\\u00");
                        sb.append(HEX[(c >>> 4) & 0x0f]);
                        sb.append(HEX[c & 0x0f]);
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static final class StrictJsonParser {
        private final String s;
        private final int len;
        private int pos;

        StrictJsonParser(String s) {
            this.s = s;
            this.len = s.length();
        }

        Object parseRoot() throws ProtocolException {
            skipWs();
            Object v = parseValue(0);
            skipWs();
            if (pos != len) {
                throw new ProtocolException("invalid_json", "trailing characters after JSON");
            }
            return v;
        }

        private void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private Object parseValue(int depth) throws ProtocolException {
            skipWs();
            if (pos >= len) {
                throw new ProtocolException("invalid_json", "unexpected end of JSON");
            }
            char c = s.charAt(pos);
            if (c == '{') return parseObject(depth + 1);
            if (c == '[') return parseArray(depth + 1);
            if (c == '"') return parseString();
            if (c == 't') return parseLiteral("true", Boolean.TRUE);
            if (c == 'f') return parseLiteral("false", Boolean.FALSE);
            if (c == 'n') return parseLiteral("null", null);
            if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
            throw new ProtocolException("invalid_json", "unexpected JSON token");
        }

        private Map<String, Object> parseObject(int depth) throws ProtocolException {
            if (depth > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            skipWs();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= len || s.charAt(pos) != '"') {
                    throw new ProtocolException("invalid_json", "expected object key string");
                }
                String key = parseString();
                if (map.containsKey(key)) {
                    throw new ProtocolException("duplicate_key", "duplicate JSON key: " + key);
                }
                skipWs();
                if (pos >= len || s.charAt(pos) != ':') {
                    throw new ProtocolException("invalid_json", "expected ':' after key");
                }
                pos++;
                Object val = parseValue(depth);
                map.put(key, val);
                skipWs();
                if (pos >= len) {
                    throw new ProtocolException("invalid_json", "unterminated JSON object");
                }
                char next = s.charAt(pos++);
                if (next == '}') return map;
                if (next != ',') {
                    throw new ProtocolException("invalid_json", "expected ',' or '}' in object");
                }
            }
        }

        private List<Object> parseArray(int depth) throws ProtocolException {
            if (depth > MAX_JSON_DEPTH) {
                throw new ProtocolException("depth_limit_exceeded", "JSON depth exceeds 8");
            }
            pos++; // '['
            List<Object> list = new ArrayList<Object>();
            skipWs();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWs();
                if (pos >= len) {
                    throw new ProtocolException("invalid_json", "unterminated JSON array");
                }
                char next = s.charAt(pos++);
                if (next == ']') return list;
                if (next != ',') {
                    throw new ProtocolException("invalid_json", "expected ',' or ']' in array");
                }
            }
        }

        private String parseString() throws ProtocolException {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new ProtocolException("invalid_json", "unescaped control character");
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new ProtocolException("invalid_json", "unterminated escape");
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            int code = readHex4();
                            if (Character.isHighSurrogate((char) code)) {
                                if (pos + 6 > len
                                        || s.charAt(pos) != '\\'
                                        || s.charAt(pos + 1) != 'u') {
                                    throw new ProtocolException(
                                            "invalid_utf8", "lone high surrogate escape");
                                }
                                pos += 2;
                                int low = readHex4();
                                if (!Character.isLowSurrogate((char) low)) {
                                    throw new ProtocolException(
                                            "invalid_utf8", "invalid low surrogate escape");
                                }
                                sb.append((char) code).append((char) low);
                            } else if (Character.isLowSurrogate((char) code)) {
                                throw new ProtocolException(
                                        "invalid_utf8", "lone low surrogate escape");
                            } else {
                                sb.append((char) code);
                            }
                            break;
                        default:
                            throw new ProtocolException("invalid_json", "invalid JSON escape");
                    }
                } else {
                    if (Character.isHighSurrogate(c)) {
                        if (pos >= len || !Character.isLowSurrogate(s.charAt(pos))) {
                            throw new ProtocolException("invalid_utf8", "lone high surrogate");
                        }
                        sb.append(c).append(s.charAt(pos++));
                    } else if (Character.isLowSurrogate(c)) {
                        throw new ProtocolException("invalid_utf8", "lone low surrogate");
                    } else {
                        sb.append(c);
                    }
                }
            }
            throw new ProtocolException("invalid_json", "unterminated JSON string");
        }

        private int readHex4() throws ProtocolException {
            if (pos + 4 > len) {
                throw new ProtocolException("invalid_json", "short unicode escape");
            }
            int val = 0;
            for (int i = 0; i < 4; i++) {
                char h = s.charAt(pos++);
                int d;
                if (h >= '0' && h <= '9') d = h - '0';
                else if (h >= 'a' && h <= 'f') d = 10 + (h - 'a');
                else if (h >= 'A' && h <= 'F') d = 10 + (h - 'A');
                else throw new ProtocolException("invalid_json", "bad hex in unicode escape");
                val = (val << 4) | d;
            }
            return val;
        }

        private Object parseLiteral(String expected, Object value) throws ProtocolException {
            if (!s.startsWith(expected, pos)) {
                throw new ProtocolException("invalid_json", "invalid literal");
            }
            pos += expected.length();
            return value;
        }

        private Number parseNumber() throws ProtocolException {
            int start = pos;
            if (pos < len && s.charAt(pos) == '-') pos++;
            if (pos >= len) {
                throw new ProtocolException("invalid_json", "invalid number");
            }
            char first = s.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            } else {
                throw new ProtocolException("invalid_json", "invalid number syntax");
            }
            boolean isFloat = false;
            if (pos < len && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                int fracStart = pos;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
                if (pos == fracStart) {
                    throw new ProtocolException("invalid_json", "missing fractional digits");
                }
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int expStart = pos;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
                if (pos == expStart) {
                    throw new ProtocolException("invalid_json", "missing exponent digits");
                }
            }
            String token = s.substring(start, pos);
            try {
                if (!isFloat) {
                    long lv = Long.parseLong(token);
                    if (lv >= Integer.MIN_VALUE && lv <= Integer.MAX_VALUE) {
                        return Integer.valueOf((int) lv);
                    }
                    return Long.valueOf(lv);
                }
                double dv = Double.parseDouble(token);
                if (Double.isNaN(dv) || Double.isInfinite(dv)) {
                    throw new ProtocolException("invalid_json", "non-finite number");
                }
                return Double.valueOf(dv);
            } catch (NumberFormatException e) {
                throw new ProtocolException("invalid_json", "number out of range");
            }
        }
    }

    // --- Pairing URI codec ---

    static PairingUri parsePairingUri(String uri, boolean allowLoopback) throws ProtocolException {
        if (uri == null) {
            throw new ProtocolException("invalid_uri", "URI is null");
        }
        if (uri.getBytes(StandardCharsets.UTF_8).length > MAX_PAIR_URI_LEN) {
            throw new ProtocolException("invalid_uri", "URI exceeds 512 bytes");
        }
        if (uri.indexOf('#') >= 0) {
            throw new ProtocolException("invalid_uri", "fragment forbidden");
        }
        int schemeEnd = uri.indexOf("://");
        if (schemeEnd < 0) {
            throw new ProtocolException("invalid_scheme", "missing scheme");
        }
        String scheme = uri.substring(0, schemeEnd);
        if (!"marco-remote".equals(scheme)) {
            throw new ProtocolException("invalid_scheme", "unexpected scheme: " + scheme);
        }
        String rest = uri.substring(schemeEnd + 3);
        int qIdx = rest.indexOf('?');
        String authorityAndPath = qIdx >= 0 ? rest.substring(0, qIdx) : rest;
        String query = qIdx >= 0 ? rest.substring(qIdx + 1) : "";
        if (authorityAndPath.indexOf('@') >= 0) {
            throw new ProtocolException("invalid_uri", "userinfo forbidden");
        }
        if (!"pair/v1".equals(authorityAndPath)) {
            throw new ProtocolException("invalid_uri", "expected marco-remote://pair/v1");
        }
        if (query.isEmpty()) {
            throw new ProtocolException("missing_param", "missing query parameters");
        }

        Map<String, String> params = new LinkedHashMap<String, String>();
        String[] pairs = query.split("&", -1);
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                throw new ProtocolException("invalid_uri", "malformed query parameter");
            }
            String k = urlDecodeStrict(pair.substring(0, eq));
            String v = urlDecodeStrict(pair.substring(eq + 1));
            if (!PAIR_KEYS.contains(k)) {
                throw new ProtocolException("unknown_param", "unknown parameter: " + k);
            }
            if (params.containsKey(k)) {
                throw new ProtocolException("duplicate_param", "duplicate parameter: " + k);
            }
            params.put(k, v);
        }
        if (params.size() != PAIR_KEYS.size()) {
            throw new ProtocolException("missing_param", "missing required query parameter");
        }

        String deviceId = params.get("deviceId");
        if (!isValidUuid(deviceId)) {
            throw new ProtocolException("invalid_device_id", "invalid deviceId");
        }
        String app = params.get("app");
        if (!VALID_APPS.contains(app)) {
            throw new ProtocolException("invalid_app", "unsupported app: " + app);
        }
        String host = validateHostIp(params.get("host"), allowLoopback);
        String portStr = params.get("port");
        if (portStr == null || !PORT_RE.matcher(portStr).matches()) {
            throw new ProtocolException("invalid_port", "invalid port syntax");
        }
        int port = Integer.parseInt(portStr);
        if (port < 1 || port > 65535) {
            throw new ProtocolException("invalid_port", "port out of range");
        }
        String fp = params.get("fp");
        if (!isValidFp(fp)) {
            throw new ProtocolException("invalid_fp", "invalid fp");
        }
        String ticket = params.get("ticket");
        if (!isValidToken32b(ticket)) {
            throw new ProtocolException("invalid_ticket", "invalid ticket");
        }
        return new PairingUri(deviceId, app, host, port, fp, ticket);
    }

    static String buildPairingUri(
            String deviceId,
            String app,
            String host,
            int port,
            String fp,
            String ticket,
            boolean allowLoopback)
            throws ProtocolException {
        String uri =
                "marco-remote://pair/v1?deviceId="
                        + deviceId
                        + "&app="
                        + app
                        + "&host="
                        + host
                        + "&port="
                        + port
                        + "&fp="
                        + fp
                        + "&ticket="
                        + ticket;
        parsePairingUri(uri, allowLoopback);
        return uri;
    }

    private static String urlDecodeStrict(String raw) throws ProtocolException {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception e) {
            throw new ProtocolException("invalid_uri", "invalid percent-encoding");
        }
    }

    static String validateHostIp(String host, boolean allowLoopback) throws ProtocolException {
        if (host == null || host.isEmpty() || host.indexOf('%') >= 0) {
            throw new ProtocolException("invalid_host", "empty or scoped host");
        }
        byte[] raw = parseIpLiteralBytes(host);
        if (raw == null) {
            throw new ProtocolException("invalid_host", "host must be an IP literal");
        }
        try {
            InetAddress addr = InetAddress.getByAddress(raw);
            if (addr.isLoopbackAddress()) {
                if (allowLoopback) return addr.getHostAddress();
                throw new ProtocolException("invalid_host", "loopback disallowed");
            }
            if (addr.isMulticastAddress() || addr.isAnyLocalAddress()) {
                throw new ProtocolException("invalid_host", "disallowed IP class");
            }
            if (addr instanceof Inet4Address) {
                int b0 = raw[0] & 0xff;
                int b1 = raw[1] & 0xff;
                boolean rfc1918 =
                        b0 == 10 || (b0 == 172 && b1 >= 16 && b1 <= 31) || (b0 == 192 && b1 == 168);
                boolean linkLocal = (b0 == 169 && b1 == 254);
                if (rfc1918 || linkLocal) {
                    return addr.getHostAddress();
                }
                throw new ProtocolException("invalid_host", "public IPv4 disallowed");
            }
            if (addr instanceof Inet6Address) {
                int b0 = raw[0] & 0xff;
                int b1 = raw[1] & 0xff;
                boolean ula = (b0 & 0xfe) == 0xfc;
                boolean linkLocal = (b0 == 0xfe && (b1 & 0xc0) == 0x80);
                if (ula || linkLocal) {
                    return addr.getHostAddress();
                }
                throw new ProtocolException("invalid_host", "public IPv6 disallowed");
            }
            throw new ProtocolException("invalid_host", "unsupported IP address");
        } catch (ProtocolException pe) {
            throw pe;
        } catch (Exception e) {
            throw new ProtocolException("invalid_host", "invalid IP literal");
        }
    }

    private static byte[] parseIpLiteralBytes(String s) {
        if (s.indexOf(':') < 0) {
            return parseIpv4Bytes(s);
        }
        return parseIpv6Bytes(s);
    }

    private static byte[] parseIpv4Bytes(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null;
            int v = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                v = v * 10 + (c - '0');
            }
            if (v > 255) return null;
            out[i] = (byte) v;
        }
        return out;
    }

    private static byte[] parseIpv6Bytes(String s) {
        if (s.indexOf('.') >= 0) return null;
        int dbl = s.indexOf("::");
        if (dbl >= 0 && s.indexOf("::", dbl + 2) >= 0) return null;
        List<Integer> head = new ArrayList<Integer>();
        List<Integer> tail = new ArrayList<Integer>();
        if (dbl >= 0) {
            String left = s.substring(0, dbl);
            String right = s.substring(dbl + 2);
            if (!left.isEmpty() && !parseHextets(left, head)) return null;
            if (!right.isEmpty() && !parseHextets(right, tail)) return null;
            if (head.size() + tail.size() >= 8) return null;
        } else {
            if (!parseHextets(s, head) || head.size() != 8) return null;
        }
        byte[] out = new byte[16];
        int idx = 0;
        for (int h : head) {
            out[idx++] = (byte) ((h >>> 8) & 0xff);
            out[idx++] = (byte) (h & 0xff);
        }
        int zeros = 8 - head.size() - tail.size();
        idx += zeros * 2;
        for (int h : tail) {
            out[idx++] = (byte) ((h >>> 8) & 0xff);
            out[idx++] = (byte) (h & 0xff);
        }
        return out;
    }

    private static boolean parseHextets(String part, List<Integer> dst) {
        String[] segs = part.split(":", -1);
        for (String seg : segs) {
            if (seg.isEmpty() || seg.length() > 4) return false;
            int v = 0;
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                int d;
                if (c >= '0' && c <= '9') d = c - '0';
                else if (c >= 'a' && c <= 'f') d = 10 + (c - 'a');
                else if (c >= 'A' && c <= 'F') d = 10 + (c - 'A');
                else return false;
                v = (v << 4) | d;
            }
            dst.add(Integer.valueOf(v));
        }
        return true;
    }

    static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}
