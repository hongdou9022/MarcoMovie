package com.cloud.movie.tv;

import org.json.*;
import java.io.*;
import java.util.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;

/** Source-only comment decoding, independent of the screen and network. */
final class DanmakuData {
    static final class Comment {
        long time;
        int mode = 1, color = 0xffffff;
        String text;
        float cachedWidth;
        float cachedTextSize;
    }

    static String stripIllegalXmlChars(String s) {
        StringBuilder clean = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 9
                    || cp == 10
                    || cp == 13
                    || (cp >= 32 && cp <= 0xd7ff)
                    || (cp >= 0xe000 && cp <= 0xfffd)
                    || cp >= 0x10000) {
                clean.appendCodePoint(cp);
            }
        }
        return clean.toString();
    }

    private static String unescapeXmlText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.substring(9, s.length() - 3);
        } else {
            s = s.replaceAll("<!\\[CDATA\\[([\\s\\S]*?)\\]\\]>", "$1");
        }
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'");
    }

    static int parseColorValue(Object raw, int fallback) {
        if (raw == null || raw == JSONObject.NULL) return fallback;
        if (raw instanceof Number) {
            return (int) (((Number) raw).longValue() & 0xFFFFFFL);
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) return fallback;
        try {
            if (s.startsWith("#")) {
                String hex = s.substring(1).trim();
                if (hex.length() == 3) {
                    char r = hex.charAt(0), g = hex.charAt(1), b = hex.charAt(2);
                    hex = "" + r + r + g + g + b + b;
                } else if (hex.length() == 8) {
                    hex = hex.substring(2);
                }
                return (int) (Long.parseLong(hex, 16) & 0xFFFFFFL);
            }
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return (int) (Long.parseLong(s.substring(2), 16) & 0xFFFFFFL);
            }
            if (s.regionMatches(true, 0, "rgb(", 0, 4) && s.endsWith(")")) {
                String[] parts = s.substring(4, s.length() - 1).split(",");
                if (parts.length >= 3) {
                    int r = Math.max(0, Math.min(255, Integer.parseInt(parts[0].trim())));
                    int g = Math.max(0, Math.min(255, Integer.parseInt(parts[1].trim())));
                    int b = Math.max(0, Math.min(255, Integer.parseInt(parts[2].trim())));
                    return (r << 16) | (g << 8) | b;
                }
            }
            if (isAllAsciiDigits(s) || s.startsWith("-") || s.startsWith("+")) {
                return (int) (Long.parseLong(s) & 0xFFFFFFL);
            }
            if (s.length() == 6 && isAllAsciiHex(s)) {
                return (int) (Long.parseLong(s, 16) & 0xFFFFFFL);
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static boolean isAllAsciiDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isAllAsciiHex(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    private static int parseModeValue(Object raw, int fallback, boolean dplayerMapping) {
        if (raw == null || raw == JSONObject.NULL) return fallback;
        if (raw instanceof Number) {
            int n = ((Number) raw).intValue();
            if (dplayerMapping) {
                if (n == 0) return 1;
                if (n == 1) return 5;
                if (n == 2) return 4;
            }
            return n <= 0 ? 1 : n;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return fallback;
        if ("right".equals(s) || "scroll".equals(s) || "rtl".equals(s) || "normal".equals(s)) {
            return 1;
        }
        if ("top".equals(s)) return 5;
        if ("bottom".equals(s)) return 4;
        if ("left".equals(s) || "ltr".equals(s)) return 6;
        try {
            int n = Integer.parseInt(s);
            if (dplayerMapping) {
                if (n == 0) return 1;
                if (n == 1) return 5;
                if (n == 2) return 4;
            }
            return n <= 0 ? 1 : n;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static double parseDoubleValue(Object raw, double fallback) {
        if (raw == null || raw == JSONObject.NULL) return fallback;
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static Comment parseXmlComment(String pAttr, String text) {
        if (pAttr == null || text == null || text.trim().isEmpty()) return null;
        String[] p = pAttr.split(",");
        if (p.length < 3) return null;
        double sec = parseDoubleValue(p[0], -1d);
        if (sec < 0d || Double.isNaN(sec) || Double.isInfinite(sec)) return null;
        Comment c = new Comment();
        c.time = Math.round(sec * 1000d);
        c.mode = parseModeValue(p[1], 1, false);
        c.color = parseColorValue(p.length >= 4 ? p[3] : p[2], 0xffffff);
        c.text = text;
        return c;
    }

    static List<Comment> parse(String text) throws Exception {
        if (text == null) throw new IOException("弹幕返回内容为空");
        if (text.length() > 8 * 1024 * 1024) throw new IOException("弹幕文件过大");
        List<Comment> out = new ArrayList<>();
        String content = text.trim().replaceFirst("^\\uFEFF", "");
        if (content.isEmpty()) throw new IOException("弹幕返回内容为空");
        if (!content.startsWith("<") && !content.startsWith("{") && !content.startsWith("[")) {
            int xmlStart = content.indexOf("<?xml");
            if (xmlStart < 0) xmlStart = content.indexOf("<i");
            if (xmlStart < 0) xmlStart = content.indexOf("<d ");
            if (xmlStart > 0 && xmlStart < 512) {
                content = content.substring(xmlStart).trim();
            }
        }
        if (content.startsWith("<")) {
            if (content.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")
                    || content.toUpperCase(Locale.ROOT).contains("<!ENTITY"))
                throw new IOException("弹幕不能包含外部实体");
            String sanitized = stripIllegalXmlChars(content);
            try {
                DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
                f.setExpandEntityReferences(false);
                Document d =
                        f.newDocumentBuilder()
                                .parse(new ByteArrayInputStream(sanitized.getBytes("UTF-8")));
                NodeList nodes = d.getElementsByTagName("d");
                for (int i = 0; i < Math.min(20000, nodes.getLength()); i++) {
                    Element element = (Element) nodes.item(i);
                    Comment c =
                            parseXmlComment(element.getAttribute("p"), element.getTextContent());
                    if (c != null) add(out, c);
                }
            } catch (Exception domError) {
                java.util.regex.Matcher m =
                        java.util.regex.Pattern.compile(
                                        "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</d>",
                                        java.util.regex.Pattern.CASE_INSENSITIVE)
                                .matcher(sanitized);
                int count = 0;
                while (m.find() && count < 20000) {
                    count++;
                    Comment c = parseXmlComment(m.group(1), unescapeXmlText(m.group(2)));
                    if (c != null) add(out, c);
                }
                if (count == 0
                        && !sanitized.contains("<i")
                        && !sanitized.contains("<packet")
                        && !sanitized.contains("<danmaku")) {
                    throw domError;
                }
            }
        } else {
            Object root = new JSONTokener(content).nextValue();
            JSONArray list = null;
            if (root instanceof JSONArray) {
                list = (JSONArray) root;
            } else if (root instanceof JSONObject) {
                JSONObject obj = (JSONObject) root;
                for (String key :
                        new String[] {"danmuku", "danmaku", "danmu", "comments", "data", "list"}) {
                    list = obj.optJSONArray(key);
                    if (list != null) break;
                }
                if (list == null) {
                    JSONObject inner = obj.optJSONObject("data");
                    if (inner != null) {
                        for (String key :
                                new String[] {"danmuku", "danmaku", "danmu", "comments", "list"}) {
                            list = inner.optJSONArray(key);
                            if (list != null) break;
                        }
                    }
                }
            }
            if (list == null) throw new IOException("弹幕列表为空");
            for (int i = 0; i < Math.min(20000, list.length()); i++)
                try {
                    Comment c = new Comment();
                    Object item = list.get(i);
                    if (item instanceof JSONArray) {
                        JSONArray a = (JSONArray) item;
                        if (a.length() < 3) continue;
                        double sec = parseDoubleValue(a.opt(0), -1d);
                        if (sec < 0d || Double.isNaN(sec) || Double.isInfinite(sec)) continue;
                        c.time = Math.round(sec * 1000d);
                        if (a.length() >= 5) {
                            // Standard dmku / DPlayer 5-tuple: [time, mode, color, author, text]
                            boolean dplayerNumeric = a.opt(1) instanceof Number;
                            c.mode = parseModeValue(a.opt(1), 1, dplayerNumeric);
                            c.color = parseColorValue(a.opt(2), 0xffffff);
                            String body = a.isNull(4) ? "" : a.optString(4, "");
                            if (body.trim().isEmpty() && !a.isNull(3)) {
                                body = a.optString(3, "");
                            }
                            c.text = body;
                        } else if (a.length() == 4) {
                            c.mode = parseModeValue(a.opt(1), 1, false);
                            c.color = parseColorValue(a.opt(2), 0xffffff);
                            c.text = a.isNull(3) ? "" : a.optString(3, "");
                        } else {
                            c.mode = 1;
                            c.color = parseColorValue(a.opt(1), 0xffffff);
                            c.text = a.isNull(2) ? "" : a.optString(2, "");
                        }
                    } else if (item instanceof JSONObject) {
                        JSONObject o = (JSONObject) item;
                        if (o.has("timeMs") && !o.isNull("timeMs")) {
                            double msVal = parseDoubleValue(o.opt("timeMs"), Double.NaN);
                            c.time =
                                    msVal >= 0 && !Double.isInfinite(msVal)
                                            ? Math.round(msVal)
                                            : -1L;
                        } else {
                            double sec =
                                    parseDoubleValue(
                                            o.has("time")
                                                    ? o.opt("time")
                                                    : (o.has("t")
                                                            ? o.opt("t")
                                                            : o.opt("timepoint")),
                                            -1d);
                            c.time =
                                    sec >= 0 && !Double.isInfinite(sec)
                                            ? Math.round(sec * 1000d)
                                            : -1L;
                        }
                        Object rawMode = o.has("mode") ? o.opt("mode") : o.opt("type");
                        c.mode = parseModeValue(rawMode, 1, false);
                        Object rawColor = o.isNull("color") ? o.opt("rgbColor") : o.opt("color");
                        c.color = parseColorValue(rawColor, 0xffffff);
                        String body = "";
                        for (String tk :
                                new String[] {"text", "m", "content", "txt", "msg", "v", "body"}) {
                            if (o.has(tk) && !o.isNull(tk)) {
                                String cand = o.optString(tk, "");
                                if (!cand.trim().isEmpty()) {
                                    body = cand;
                                    break;
                                }
                            }
                        }
                        c.text = body;
                        if (o.has("p")) {
                            String pRaw = o.optString("p", "").trim();
                            if (!pRaw.isEmpty()) {
                                String[] p = pRaw.split(",");
                                if (p.length >= 1 && !p[0].trim().isEmpty()) {
                                    double pSec = parseDoubleValue(p[0], -1d);
                                    if (pSec >= 0d && !Double.isInfinite(pSec))
                                        c.time = Math.round(pSec * 1000d);
                                }
                                if (p.length > 2) {
                                    String s1 = p[1].trim();
                                    String s2 = p[2].trim();
                                    boolean s1HexOrBig = s1.startsWith("#") || s1.length() > 2;
                                    boolean s2HexOrBig = s2.startsWith("#") || s2.length() > 2;
                                    if (!s1HexOrBig && s2HexOrBig) {
                                        c.mode = parseModeValue(s1, 1, false);
                                        c.color = parseColorValue(s2, 0xffffff);
                                    } else if (s1HexOrBig && !s2HexOrBig) {
                                        c.color = parseColorValue(s1, 0xffffff);
                                        c.mode = parseModeValue(s2, 1, false);
                                    } else {
                                        int v1 = parseModeValue(s1, 1, false);
                                        int v2 = parseColorValue(s2, 0xffffff);
                                        if (v1 <= 8 && (v2 == 0 || v2 > 8)) {
                                            c.mode = v1;
                                            c.color = v2 & 0xffffff;
                                        } else {
                                            c.color = parseColorValue(s1, 0xffffff);
                                            c.mode = parseModeValue(s2, 1, false);
                                        }
                                    }
                                } else if (p.length > 1) {
                                    c.color = parseColorValue(p[1], 0xffffff);
                                }
                            }
                        }
                    } else continue;
                    add(out, c);
                } catch (Exception ignored) {
                }
        }
        Collections.sort(out, (a, b) -> a.time < b.time ? -1 : (a.time > b.time ? 1 : 0));
        return out;
    }

    static String truncateText(String text, int capacity) {
        int length = Math.min(text.length(), capacity);
        if (length > 0 && Character.isHighSurrogate(text.charAt(length - 1))) length--;
        return text.substring(0, length);
    }

    static void add(List<Comment> out, Comment c) {
        if (c.time < 0 || c.text == null || c.text.trim().isEmpty()) return;
        c.text = c.text.replaceAll("[\\p{Cntrl}]", " ");
        c.text = truncateText(c.text, 180);
        if (c.text.trim().isEmpty()) return;
        out.add(c);
    }
}
