package com.cloud.movie.tv;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM deterministic domain state machine for {@code marcomovie} matching frozen
 * {@code PROTOCOL_MARCO_APP_V1} and {@code protocol/vectors/session_marcomovie.json}.
 *
 * <p>Also hosts shared pure-JVM capability computation and hard password/PIN redaction helpers used
 * by {@link MarcoRemoteMovieAdapter} at runtime.
 */
final class MarcoRemoteMovieModel implements MarcoRemoteServer.CommandHandler {
    private String surface;
    private int focusRevision;
    private int layoutRevision;
    private int stateRevision;
    private Map<String, Object> inputPrompt;
    private Map<String, Object> mediaState;
    private String lastSearchQuery = "";
    private String lastCommittedText = "";

    MarcoRemoteMovieModel() {
        this(null);
    }

    @SuppressWarnings("unchecked")
    MarcoRemoteMovieModel(Map<String, Object> initialState) {
        Map<String, Object> cfg =
                initialState != null ? initialState : Collections.<String, Object>emptyMap();
        this.surface =
                cfg.get("surface") instanceof String ? (String) cfg.get("surface") : "browse";
        this.focusRevision = intOr(cfg.get("focusRevision"), 1);
        this.layoutRevision = intOr(cfg.get("layoutRevision"), 1);
        this.stateRevision = intOr(cfg.get("stateRevision"), 1);

        Object rawPrompt = cfg.get("inputPrompt");
        if (rawPrompt instanceof Map) {
            this.inputPrompt =
                    sanitizeInputPrompt((Map<String, Object>) rawPrompt, this.focusRevision);
        } else {
            this.inputPrompt = null;
        }

        Map<String, Object> media = defaultMediaState();
        Object rawMedia = cfg.get("mediaState");
        if (rawMedia instanceof Map) {
            media.putAll((Map<String, Object>) rawMedia);
        }
        this.mediaState = media;
    }

    static Map<String, Object> defaultMediaState() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("title", "Demo Series");
        m.put("playing", Boolean.FALSE);
        m.put("positionMs", Integer.valueOf(0));
        m.put("durationMs", Integer.valueOf(2700000));
        m.put("speed", Double.valueOf(1.0));
        m.put("episodeIndex", Integer.valueOf(0));
        m.put("episodeCount", Integer.valueOf(12));
        m.put("channelIndex", Integer.valueOf(0));
        m.put("channelCount", Integer.valueOf(8));
        return m;
    }

    /**
     * Builds a protocol-compliant {@code inputPrompt} map with HARD PRIVACY REDACTION: when {@code
     * kind} is {@code "password"} or {@code "pin"}, {@code initialValue} is unconditionally forced
     * to {@code ""}.
     */
    static Map<String, Object> sanitizeInputPrompt(
            String kind,
            String title,
            String hint,
            String rawInitialValue,
            int maxChars,
            boolean allowSubmit,
            int focusRevision) {
        String safeKind =
                (kind != null && MarcoRemoteCodec.VALID_INPUT_KINDS.contains(kind)) ? kind : "text";
        boolean secret = "password".equals(safeKind) || "pin".equals(safeKind);
        String redactedInitial = secret ? "" : (rawInitialValue != null ? rawInitialValue : "");
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("kind", safeKind);
        out.put("title", title != null ? title : "");
        out.put("hint", hint != null ? hint : "");
        out.put("initialValue", redactedInitial);
        out.put("maxChars", Integer.valueOf(Math.max(1, maxChars)));
        out.put("allowSubmit", Boolean.valueOf(allowSubmit));
        out.put("focusRevision", Integer.valueOf(focusRevision));
        return out;
    }

    static Map<String, Object> sanitizeInputPrompt(
            Map<String, Object> rawPrompt, int focusRevision) {
        if (rawPrompt == null) return null;
        String kind =
                rawPrompt.get("kind") instanceof String ? (String) rawPrompt.get("kind") : null;
        if (kind == null || !MarcoRemoteCodec.VALID_INPUT_KINDS.contains(kind)) {
            throw new IllegalArgumentException("invalid inputPrompt.kind: " + kind);
        }
        String title =
                rawPrompt.get("title") instanceof String ? (String) rawPrompt.get("title") : "";
        String hint = rawPrompt.get("hint") instanceof String ? (String) rawPrompt.get("hint") : "";
        String initial =
                rawPrompt.get("initialValue") instanceof String
                        ? (String) rawPrompt.get("initialValue")
                        : "";
        int maxChars = intOr(rawPrompt.get("maxChars"), 80);
        boolean allowSubmit =
                !(rawPrompt.get("allowSubmit") instanceof Boolean)
                        || ((Boolean) rawPrompt.get("allowSubmit")).booleanValue();
        return sanitizeInputPrompt(
                kind, title, hint, initial, maxChars, allowSubmit, focusRevision);
    }

    static Map<String, Object> capabilitiesFor(String surface, boolean hasInputPrompt) {
        Map<String, Object> caps = new LinkedHashMap<String, Object>();
        if ("blocked".equals(surface)) {
            caps.put("nav", Collections.<Object>emptyList());
            caps.put("textCommit", Boolean.FALSE);
            caps.put("tvCards", Boolean.FALSE);
            caps.put("mediaControl", Collections.<Object>emptyList());
            return caps;
        }
        List<Object> nav =
                new ArrayList<Object>(
                        Arrays.asList(
                                "up",
                                "down",
                                "left",
                                "right",
                                "confirm",
                                "back",
                                "menu",
                                "settings"));
        List<Object> mediaCaps = new ArrayList<Object>();
        if ("player".equals(surface)) {
            mediaCaps.addAll(
                    Arrays.asList(
                            "play",
                            "pause",
                            "toggle",
                            "seekTo",
                            "seekDelta",
                            "setSpeed",
                            "selectEpisode"));
        } else if ("live".equals(surface)) {
            mediaCaps.addAll(Arrays.asList("play", "pause", "toggle", "switchChannel"));
        } else if ("search".equals(surface)) {
            mediaCaps.add("searchCommit");
        }
        boolean allowText = hasInputPrompt && ("search".equals(surface) || "input".equals(surface));
        caps.put("nav", nav);
        caps.put("textCommit", Boolean.valueOf(allowText));
        caps.put("tvCards", Boolean.FALSE);
        caps.put("mediaControl", mediaCaps);
        return caps;
    }

    synchronized String getSurface() {
        return surface;
    }

    synchronized Map<String, Object> getInputPromptSnapshot() {
        return inputPrompt != null ? new LinkedHashMap<String, Object>(inputPrompt) : null;
    }

    synchronized String getLastSearchQuery() {
        return lastSearchQuery;
    }

    synchronized String getLastCommittedText() {
        return lastCommittedText;
    }

    @SuppressWarnings("unchecked")
    synchronized void injectEvent(Map<String, Object> event) {
        String kind = event.get("kind") instanceof String ? (String) event.get("kind") : "";
        if ("set_surface".equals(kind)) {
            String nextSurface =
                    event.get("surface") instanceof String ? (String) event.get("surface") : "";
            if (!MarcoRemoteCodec.VALID_SURFACES.contains(nextSurface)) {
                throw new IllegalArgumentException("invalid surface: " + nextSurface);
            }
            this.surface = nextSurface;
            if (!"search".equals(nextSurface) && !"input".equals(nextSurface)) {
                this.inputPrompt = null;
            }
            this.stateRevision++;
        } else if ("local_focus_move".equals(kind)) {
            this.focusRevision++;
            this.stateRevision++;
        } else if ("set_input_prompt".equals(kind)) {
            String nextSurface =
                    event.get("surface") instanceof String
                            ? (String) event.get("surface")
                            : "input";
            if (!MarcoRemoteCodec.VALID_SURFACES.contains(nextSurface)) {
                throw new IllegalArgumentException("invalid surface: " + nextSurface);
            }
            this.surface = nextSurface;
            this.focusRevision++;
            this.stateRevision++;
            Object rawPrompt = event.get("prompt");
            this.inputPrompt =
                    rawPrompt instanceof Map
                            ? sanitizeInputPrompt((Map<String, Object>) rawPrompt, focusRevision)
                            : null;
        } else {
            throw new IllegalArgumentException("unknown event kind: " + kind);
        }
    }

    @Override
    public synchronized Map<String, Object> getStatePayload() {
        Map<String, Object> st = new LinkedHashMap<String, Object>();
        st.put("surface", surface);
        st.put("focusRevision", Integer.valueOf(focusRevision));
        st.put("layoutRevision", Integer.valueOf(layoutRevision));
        st.put("stateRevision", Integer.valueOf(stateRevision));
        st.put("capabilities", capabilitiesFor(surface, inputPrompt != null));
        st.put(
                "inputPrompt",
                inputPrompt != null ? new LinkedHashMap<String, Object>(inputPrompt) : null);
        st.put("tvState", null);
        st.put("mediaState", new LinkedHashMap<String, Object>(mediaState));
        return st;
    }

    @Override
    public synchronized Map<String, Object> execute(
            String cmdType, Map<String, Object> payload, long deadlineMonoMs) {
        if (payload == null) {
            return makeResult("rejected", "invalid_payload", null);
        }
        if (MarcoRemoteServer.monotonicMs() > deadlineMonoMs) {
            return makeResult("rejected", "expired", null);
        }

        if ("tv.focus.snapshot".equals(cmdType)
                || "tv.card.activate".equals(cmdType)
                || "tv.group.switch".equals(cmdType)) {
            return makeResult("rejected", "unsupported_capability", null);
        }

        if ("media.snapshot".equals(cmdType)) {
            if ("blocked".equals(surface)) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("mediaState", new LinkedHashMap<String, Object>(mediaState));
            return makeResult("applied", null, data);
        }

        if ("blocked".equals(surface)) {
            return makeResult("rejected", "unsupported_surface", null);
        }

        Map<String, Object> caps = capabilitiesFor(surface, inputPrompt != null);
        @SuppressWarnings("unchecked")
        List<Object> navCaps = (List<Object>) caps.get("nav");
        @SuppressWarnings("unchecked")
        List<Object> mediaCaps = (List<Object>) caps.get("mediaControl");
        boolean textCommitCap = Boolean.TRUE.equals(caps.get("textCommit"));

        if ("nav.step".equals(cmdType)) {
            Object dir = payload.get("dir");
            if (!(dir instanceof String) || !MarcoRemoteCodec.VALID_DIRS.contains(dir)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (!navCaps.contains(dir)) {
                return makeResult("rejected", "unsupported_capability", null);
            }
            if (payload.containsKey("expectedFocusRevision")) {
                Object exp = payload.get("expectedFocusRevision");
                if (!MarcoRemoteCodec.isExactInt(exp)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                if (MarcoRemoteCodec.asLong(exp) != focusRevision) {
                    return makeResult("rejected", "stale_focus", null);
                }
            }
            focusRevision++;
            stateRevision++;
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("dir", dir);
            return makeResult("applied", null, data);
        }

        if ("nav.action".equals(cmdType)) {
            Object action = payload.get("action");
            if (!(action instanceof String) || !MarcoRemoteCodec.VALID_ACTIONS.contains(action)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (!navCaps.contains(action)) {
                return makeResult("rejected", "unsupported_capability", null);
            }
            stateRevision++;
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("action", action);
            return makeResult("applied", null, data);
        }

        if ("text.commit".equals(cmdType)) {
            if (!textCommitCap || inputPrompt == null) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Object rawText = payload.get("text");
            Object rawSubmit =
                    payload.containsKey("submit") ? payload.get("submit") : Boolean.FALSE;
            Object rawExp = payload.get("expectedFocusRevision");
            if (!(rawText instanceof String)
                    || !(rawSubmit instanceof Boolean)
                    || !MarcoRemoteCodec.isExactInt(rawExp)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            String text = (String) rawText;
            int maxChars = intOr(inputPrompt.get("maxChars"), 80);
            if (text.getBytes(StandardCharsets.UTF_8).length > MarcoRemoteCodec.MAX_TEXT_UTF8_BYTES
                    || text.length() > maxChars) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (MarcoRemoteCodec.asLong(rawExp) != focusRevision) {
                return makeResult("rejected", "stale_focus", null);
            }
            lastCommittedText = text;
            focusRevision++;
            stateRevision++;
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("lastCommittedText", text);
            data.put("submitted", rawSubmit);
            return makeResult("applied", null, data);
        }

        if ("media.searchCommit".equals(cmdType)) {
            if (!mediaCaps.contains("searchCommit")) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Object rawQuery = payload.get("query");
            Object rawAuto =
                    payload.containsKey("autoSearch") ? payload.get("autoSearch") : Boolean.TRUE;
            if (!(rawQuery instanceof String) || !(rawAuto instanceof Boolean)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            String query = (String) rawQuery;
            if (query.isEmpty()
                    || query.length() > 80
                    || query.getBytes(StandardCharsets.UTF_8).length
                            > MarcoRemoteCodec.MAX_TEXT_UTF8_BYTES) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (payload.containsKey("expectedFocusRevision")) {
                Object exp = payload.get("expectedFocusRevision");
                if (!MarcoRemoteCodec.isExactInt(exp)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                if (MarcoRemoteCodec.asLong(exp) != focusRevision) {
                    return makeResult("rejected", "stale_focus", null);
                }
            }
            lastSearchQuery = query;
            focusRevision++;
            stateRevision++;
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("lastSearchQuery", query);
            data.put("autoSearch", rawAuto);
            return makeResult("applied", null, data);
        }

        if ("media.command".equals(cmdType)) {
            Object rawOp = payload.get("op");
            if (!(rawOp instanceof String) || !MarcoRemoteCodec.VALID_MEDIA_OPS.contains(rawOp)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            String op = (String) rawOp;
            if (!mediaCaps.contains(op)) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            if ("play".equals(op)) {
                mediaState.put("playing", Boolean.TRUE);
            } else if ("pause".equals(op)) {
                mediaState.put("playing", Boolean.FALSE);
            } else if ("toggle".equals(op)) {
                boolean cur = Boolean.TRUE.equals(mediaState.get("playing"));
                mediaState.put("playing", Boolean.valueOf(!cur));
            } else if ("seekTo".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isExactInt(val) || MarcoRemoteCodec.asLong(val) < 0L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                int dur = intOr(mediaState.get("durationMs"), 0);
                long target = MarcoRemoteCodec.asLong(val);
                int clamped = dur > 0 ? (int) Math.min(target, dur) : (int) target;
                mediaState.put("positionMs", Integer.valueOf(clamped));
            } else if ("seekDelta".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isExactInt(val) || MarcoRemoteCodec.asLong(val) == 0L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                int cur = intOr(mediaState.get("positionMs"), 0);
                int dur = intOr(mediaState.get("durationMs"), 0);
                long next = (long) cur + MarcoRemoteCodec.asLong(val);
                if (next < 0L) next = 0L;
                if (dur > 0 && next > dur) next = dur;
                mediaState.put("positionMs", Integer.valueOf((int) next));
            } else if ("setSpeed".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isStrictNumber(val)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                double sp = ((Number) val).doubleValue();
                if (Double.isNaN(sp) || Double.isInfinite(sp) || sp < 0.25 || sp > 4.0) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                mediaState.put("speed", Double.valueOf(sp));
            }
            stateRevision++;
            return makeResult("applied", null, new LinkedHashMap<String, Object>(mediaState));
        }

        if ("media.selectEpisode".equals(cmdType)) {
            if (!mediaCaps.contains("selectEpisode")) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Object rawEp = payload.get("episodeIndex");
            Object rawExp = payload.get("expectedStateRevision");
            if (!MarcoRemoteCodec.isExactInt(rawEp) || !MarcoRemoteCodec.isExactInt(rawExp)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            int ep = (int) MarcoRemoteCodec.asLong(rawEp);
            int epCount = intOr(mediaState.get("episodeCount"), 0);
            if (ep < 0 || ep >= epCount) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (MarcoRemoteCodec.asLong(rawExp) != stateRevision) {
                return makeResult(
                        "rejected", "stale_state", new LinkedHashMap<String, Object>(mediaState));
            }
            mediaState.put("episodeIndex", Integer.valueOf(ep));
            mediaState.put("positionMs", Integer.valueOf(0));
            stateRevision++;
            return makeResult("applied", null, new LinkedHashMap<String, Object>(mediaState));
        }

        if ("media.switchChannel".equals(cmdType)) {
            if (!mediaCaps.contains("switchChannel")) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Object rawExp = payload.get("expectedStateRevision");
            if (!MarcoRemoteCodec.isExactInt(rawExp)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            boolean hasIdx = payload.containsKey("channelIndex");
            boolean hasDelta = payload.containsKey("delta");
            if (hasIdx == hasDelta) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (MarcoRemoteCodec.asLong(rawExp) != stateRevision) {
                return makeResult(
                        "rejected", "stale_state", new LinkedHashMap<String, Object>(mediaState));
            }
            int count = intOr(mediaState.get("channelCount"), 0);
            if (count <= 0) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            int newIdx;
            if (hasIdx) {
                Object rawIdx = payload.get("channelIndex");
                if (!MarcoRemoteCodec.isExactInt(rawIdx)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                long idxVal = MarcoRemoteCodec.asLong(rawIdx);
                if (idxVal < 0L || idxVal >= count) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                newIdx = (int) idxVal;
            } else {
                Object rawDelta = payload.get("delta");
                if (!MarcoRemoteCodec.isExactInt(rawDelta)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                long d = MarcoRemoteCodec.asLong(rawDelta);
                if (d != -1L && d != 1L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                int cur = intOr(mediaState.get("channelIndex"), 0);
                newIdx = ((cur + (int) d) % count + count) % count;
            }
            mediaState.put("channelIndex", Integer.valueOf(newIdx));
            stateRevision++;
            return makeResult("applied", null, new LinkedHashMap<String, Object>(mediaState));
        }

        return makeResult("rejected", "invalid_payload", null);
    }

    private Map<String, Object> makeResult(
            String result, String errorCode, Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("result", result);
        out.put("errorCode", errorCode);
        out.put("focusRevision", Integer.valueOf(focusRevision));
        out.put("layoutRevision", Integer.valueOf(layoutRevision));
        out.put("stateRevision", Integer.valueOf(stateRevision));
        out.put("data", data != null ? data : Collections.<String, Object>emptyMap());
        return out;
    }

    static int intOr(Object v, int fallback) {
        return v instanceof Number ? ((Number) v).intValue() : fallback;
    }
}
