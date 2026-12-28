package com.pilipala.marcomovie;

import java.io.*;
import java.util.*;

/** Source-only comment decoding, independent of the screen and network. */
final class DanmakuData {
    static final class Comment {
        long time;
        int mode = 1, color = 0xffffff;
        String text;
        float cachedWidth;
        float cachedTextSize;
    }

    static List<Comment> parse(String text) throws Exception {
        if (text == null) throw new IOException("弹幕返回内容为空");
        if (text.length() > DandanplayProvider.MAX_PAYLOAD_BYTES) {
            throw new IOException("弹幕文件过大");
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("\uFEFF")) trimmed = trimmed.substring(1).trim();
        if (trimmed.isEmpty()) throw new IOException("弹幕返回内容为空");

        final List<Comment> out = new ArrayList<>();
        DandanplayProvider.streamDanmuPayload(
                text,
                DandanplayProvider.MAX_RAW_PARSE_ITEMS,
                true,
                new DandanplayProvider.RawCommentSink() {
                    @Override
                    public void accept(
                            String id, long timeMs, int mode, int rgbColor, String rawText) {
                        Comment c = new Comment();
                        c.time = timeMs;
                        c.mode = mode;
                        c.color = rgbColor & 0xffffff;
                        c.text = rawText;
                        add(out, c);
                    }
                });
        if (out.isEmpty() && !trimmed.startsWith("<")) {
            throw new IOException("弹幕列表为空");
        }
        Collections.sort(out, (a, b) -> a.time < b.time ? -1 : (a.time > b.time ? 1 : 0));
        int cap = DandanplayProvider.MAX_FULL_EPISODE_ITEMS;
        if (out.size() <= cap) {
            return out;
        }
        // Uniform timeline-stratified downsampling preserves full-episode coverage when >100k.
        List<Comment> sampled = new ArrayList<>(cap);
        double step = (double) out.size() / (double) cap;
        for (int i = 0; i < cap; i++) {
            int idx = Math.min(out.size() - 1, (int) Math.floor(i * step));
            sampled.add(out.get(idx));
        }
        return sampled;
    }

    static void add(List<Comment> out, Comment c) {
        if (c.time < 0 || c.text == null || c.text.trim().isEmpty()) return;
        String raw = c.text;
        int limit = Math.min(raw.length(), 180);
        StringBuilder sb = new StringBuilder(limit);
        for (int i = 0; i < limit; i++) {
            char ch = raw.charAt(i);
            sb.append((ch < 0x20 || ch == 0x7F) ? ' ' : ch);
        }
        String clean = sb.toString().trim();
        if (clean.isEmpty()) return;
        c.text = clean;
        out.add(c);
    }
}
