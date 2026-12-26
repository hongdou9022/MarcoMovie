package com.cloud.movie.tv;

import android.app.Dialog;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Main-thread domain adapter bridging {@link MarcoRemoteServer} Protocol v1.0 commands to
 * {@link MainActivity}'s foreground UI, search screen, generic TV input fields, media player, and
 * live TV controller.
 *
 * <p>Enforces every safety invariant from {@code PROTOCOL_MARCO_APP_V1}:
 * <ul>
 *   <li>All UI mutations execute on the main thread with deadline and foreground re-verification.
 *   <li>Privacy Space unlock prompts always force {@code surface="blocked"} and are never remotely
 *       editable or unlockable.
 *   <li>{@code password}/{@code pin} {@code inputPrompt.initialValue} is unconditionally redacted
 *       to {@code ""}.
 *   <li>Playback and live controls are strictly gated by active {@code player}/{@code live}
 *       surface.
 * </ul>
 */
final class MarcoRemoteMovieAdapter implements MarcoRemoteServer.CommandHandler {
    static final class ActiveInputField {
        final WeakReference<EditText> editRef;
        final String kind;
        final String title;
        final String hint;
        final int maxChars;
        final boolean allowSubmit;
        final Runnable onSubmitted;

        ActiveInputField(
                EditText edit,
                String kind,
                String title,
                String hint,
                int maxChars,
                boolean allowSubmit,
                Runnable onSubmitted) {
            this.editRef = new WeakReference<EditText>(edit);
            this.kind = kind;
            this.title = title;
            this.hint = hint;
            this.maxChars = maxChars;
            this.allowSubmit = allowSubmit;
            this.onSubmitted = onSubmitted;
        }

        EditText getActiveEdit() {
            EditText edit = editRef.get();
            if (edit == null) return null;
            if (!edit.isShown()) return null;
            if (Build.VERSION.SDK_INT >= 19 && !edit.isAttachedToWindow()) return null;
            return edit;
        }
    }

    private final MainActivity a;
    private final MarcoRemoteManager manager;

    private int focusRevision = 1;
    private int layoutRevision = 1;
    private int stateRevision = 1;
    private String lastSignature = "";
    private ActiveInputField activeInput;

    MarcoRemoteMovieAdapter(MainActivity activity, MarcoRemoteManager manager) {
        this.a = activity;
        this.manager = manager;
    }

    void registerActiveInput(
            EditText edit,
            String fieldLabel,
            boolean multiline,
            boolean password,
            boolean numericPin,
            Runnable onSubmitted) {
        if (edit == null || PrivacySpace.isPromptOpen()) return;
        String kind = inferInputKind(edit, multiline, password, numericPin);
        CharSequence hintSeq = edit.getHint();
        String hint = hintSeq != null ? hintSeq.toString().trim() : "";
        String title =
                fieldLabel != null && !fieldLabel.trim().isEmpty()
                        ? fieldLabel.trim()
                        : (!hint.isEmpty() ? hint : "手机输入");
        int maxChars = numericPin ? 4 : RemoteInputServer.DEFAULT_MAX_CHARS;
        if (maxChars > 2048) maxChars = 2048;
        activeInput =
                new ActiveInputField(
                        edit, kind, title, hint, maxChars, onSubmitted != null, onSubmitted);
        focusRevision++;
        stateRevision++;
        manager.notifyStateChanged();
    }

    void clearActiveInput(EditText edit) {
        if (activeInput == null) return;
        EditText cur = activeInput.editRef.get();
        if (edit == null || cur == null || cur == edit) {
            activeInput = null;
            focusRevision++;
            stateRevision++;
            manager.notifyStateChanged();
        }
    }

    void noteLocalUiChange(boolean focusChanged, boolean layoutChanged) {
        if (focusChanged) focusRevision++;
        if (layoutChanged) layoutRevision++;
        stateRevision++;
    }

    private static String inferInputKind(
            EditText edit, boolean multiline, boolean password, boolean numericPin) {
        if (numericPin) return "pin";
        if (password) return "password";
        int inputType = edit.getInputType();
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return "password";
        }
        if (variation == InputType.TYPE_TEXT_VARIATION_URI) {
            return "url";
        }
        if (multiline || (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) {
            return "multiline";
        }
        CharSequence hint = edit.getHint();
        if (hint != null) {
            String h = hint.toString().toLowerCase(java.util.Locale.US);
            if (h.contains("http") || h.contains("url") || h.contains("网址") || h.contains("地址")) {
                return "url";
            }
        }
        return "text";
    }

    @Override
    public Map<String, Object> getStatePayload() {
        return runOnUiSync(
                MarcoRemoteServer.monotonicMs() + 1200L,
                new UiTask<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> run() {
                        return buildStatePayloadOnUi();
                    }
                },
                buildBlockedFallbackState());
    }

    @Override
    public Map<String, Object> execute(
            final String cmdType, final Map<String, Object> payload, final long deadlineMonoMs) {
        if (payload == null) {
            return makeResult("rejected", "invalid_payload", null);
        }
        if ("tv.focus.snapshot".equals(cmdType)
                || "tv.card.activate".equals(cmdType)
                || "tv.group.switch".equals(cmdType)) {
            return makeResult("rejected", "unsupported_capability", null);
        }
        if (MarcoRemoteServer.monotonicMs() > deadlineMonoMs) {
            return makeResult("rejected", "expired", null);
        }
        return runOnUiSync(
                deadlineMonoMs,
                new UiTask<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> run() {
                        return executeOnUi(cmdType, payload, deadlineMonoMs);
                    }
                },
                makeResult("rejected", "expired", null));
    }

    @Override
    public Map<String, Object> executeForClient(
            String clientId, String cmdType, Map<String, Object> payload, long deadlineMonoMs) {
        if (!"cloud.pair".equals(cmdType)) return execute(cmdType, payload, deadlineMonoMs);
        Object raw = payload == null ? null : payload.get("server");
        if (!(raw instanceof String) || ((String)raw).length() > 2048)
            return makeResult("rejected", "invalid_payload", null);
        Boolean allowed = runOnUiSync(deadlineMonoMs,
                () -> !"blocked".equals(computeSurfaceOnUi()) && !a.privateMode,
                Boolean.FALSE);
        if (!allowed) return makeResult("rejected", "unsupported_surface", null);
        try {
            JSONObject ticket = CloudTvLanBridge.issue(a, clientId, (String)raw);
            Map<String,Object> data=new LinkedHashMap<>();
            data.put("code",ticket.getString("code"));
            data.put("expiresAt",ticket.getLong("expiresAt"));
            data.put("tvId",ticket.getString("tvId"));
            return makeResult("applied",null,data);
        } catch (Exception unavailable) {
            return makeResult("rejected","unauthorized",null);
        }
    }

    @Override
    public void clientRevoked(String clientId) {
        CloudTvLanBridge.revoke(a,clientId);
    }

    private interface UiTask<T> {
        T run();
    }

    private <T> T runOnUiSync(long deadlineMonoMs, final UiTask<T> task, T timeoutFallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return task.run();
        }
        long waitMs = deadlineMonoMs - MarcoRemoteServer.monotonicMs();
        if (waitMs <= 0L) return timeoutFallback;
        final AtomicReference<T> ref = new AtomicReference<T>(timeoutFallback);
        final CountDownLatch latch = new CountDownLatch(1);
        a.ui.post(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ref.set(task.run());
                        } catch (Throwable ignored) {
                        } finally {
                            latch.countDown();
                        }
                    }
                });
        try {
            if (!latch.await(Math.max(50L, waitMs), TimeUnit.MILLISECONDS)) {
                return timeoutFallback;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return timeoutFallback;
        }
        return ref.get();
    }

    private boolean isActivityDeadOnUi() {
        return a.isFinishing() || (Build.VERSION.SDK_INT >= 17 && a.isDestroyed());
    }

    private ActiveInputField resolveActiveInputOnUi() {
        if (PrivacySpace.isPromptOpen() || manager.isPairingOrApprovalDialogShowing()) {
            return null;
        }
        if (activeInput == null) return null;
        if (activeInput.getActiveEdit() == null) {
            activeInput = null;
            return null;
        }
        return activeInput;
    }

    private String computeSurfaceOnUi() {
        if (isActivityDeadOnUi() || !a.foreground) return "blocked";
        if (a.privateMode || PrivacySpace.isPromptOpen()) return "blocked";
        if (manager.isPairingOrApprovalDialogShowing()) return "blocked";
        if (a.activeOnboarding != null) return "blocked";
        if (a.current != null && a.current.player && !a.miniMode && a.playerLocked) {
            return "blocked";
        }
        Dialog ownDlg = activeOwnDialog();
        boolean ownModalFocused =
                ownDlg != null
                        && ownDlg.getWindow() != null
                        && ownDlg.getWindow().getDecorView() != null
                        && ownDlg.getWindow().getDecorView().hasWindowFocus();
        if (!a.hasWindowFocus() && !ownModalFocused) {
            // System dialog, permission prompt, or screensaver stole window focus.
            return "blocked";
        }
        ActiveInputField field = resolveActiveInputOnUi();
        if (ownDlg != null) {
            return field != null ? "input" : "browse";
        }
        if (a.searchScreen != null && a.searchScreen.current()) {
            return "search";
        }
        if (a.current != null && a.current.player && !a.miniMode) {
            if (a.playbackControls != null && a.playbackControls.dialogOpen) {
                return field != null ? "input" : "browse";
            }
            return LiveController.isLive(a) ? "live" : "player";
        }
        if (field != null) {
            return "input";
        }
        return "browse";
    }

    private Map<String, Object> buildInputPromptOnUi(String surface) {
        if ("search".equals(surface) && a.searchScreen != null && a.searchScreen.current()) {
            String cur = a.searchScreen.currentRemoteQuery();
            return MarcoRemoteMovieModel.sanitizeInputPrompt(
                    "search", "全局搜索", "输入片名、演员或拼音首字母", cur, 80, true, focusRevision);
        }
        if ("input".equals(surface)) {
            ActiveInputField field = resolveActiveInputOnUi();
            if (field == null) return null;
            EditText edit = field.getActiveEdit();
            if (edit == null) return null;
            CharSequence text = edit.getText();
            String rawInitial = text != null ? text.toString() : "";
            return MarcoRemoteMovieModel.sanitizeInputPrompt(
                    field.kind,
                    field.title,
                    field.hint,
                    rawInitial,
                    field.maxChars,
                    field.allowSubmit,
                    focusRevision);
        }
        return null;
    }

    private Map<String, Object> buildMediaStateOnUi(String surface) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        String title = "";
        boolean playing = false;
        int positionMs = 0;
        int durationMs = 0;
        double speed = 1.0;
        int episodeIndex = 0;
        int episodeCount = 0;
        int channelIndex = 0;
        int channelCount = 0;

        if ("player".equals(surface) && a.playbackControls != null) {
            if (a.playbackControls.video != null && a.playbackControls.video.title != null) {
                title = a.playbackControls.video.title;
            }
            if (a.activeEpisode != null
                    && a.activeEpisode.name != null
                    && !a.activeEpisode.name.trim().isEmpty()) {
                title =
                        title.isEmpty()
                                ? a.activeEpisode.name.trim()
                                : (title + " · " + a.activeEpisode.name.trim());
            }
            if (a.player != null) {
                try {
                    playing = a.player.isPlaying();
                    int rawPos = a.player.getCurrentPosition();
                    positionMs = Math.max(0, a.playbackControls.displayPosition(rawPos));
                    durationMs = Math.max(0, a.player.getDuration());
                    float sp = a.player.getSpeed();
                    if (!Float.isNaN(sp) && !Float.isInfinite(sp) && sp >= 0.25f && sp <= 4.0f) {
                        speed = Math.round(sp * 100.0) / 100.0;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (a.activeLine != null && a.activeLine.episodes != null) {
                episodeCount = a.activeLine.episodes.size();
                int idx = a.playbackControls.episodeIndex();
                episodeIndex = idx >= 0 ? idx : 0;
            }
        } else if ("live".equals(surface)) {
            if (a.liveSession != null) {
                channelCount = a.liveSession.channels.size();
                channelIndex =
                        a.liveSession.index >= 0 && a.liveSession.index < channelCount
                                ? a.liveSession.index
                                : 0;
                if (channelCount > 0 && channelIndex < channelCount) {
                    LiveCatalog.Channel ch = a.liveSession.channels.get(channelIndex);
                    if (ch != null && ch.name != null) {
                        title = ch.name;
                    }
                }
            }
            if (a.player != null) {
                try {
                    playing = a.player.isPlaying();
                } catch (Throwable ignored) {
                }
            }
        }

        m.put("title", title);
        m.put("playing", Boolean.valueOf(playing));
        m.put("positionMs", Integer.valueOf(positionMs));
        m.put("durationMs", Integer.valueOf(durationMs));
        m.put("speed", Double.valueOf(speed));
        m.put("episodeIndex", Integer.valueOf(episodeIndex));
        m.put("episodeCount", Integer.valueOf(episodeCount));
        m.put("channelIndex", Integer.valueOf(channelIndex));
        m.put("channelCount", Integer.valueOf(channelCount));
        return m;
    }

    private void syncRevisionSignatureOnUi(
            String surface, Map<String, Object> prompt, Map<String, Object> media) {
        String sig =
                surface
                        + "|"
                        + (prompt != null ? String.valueOf(prompt.get("kind")) : "none")
                        + "|"
                        + media.get("title")
                        + "|"
                        + media.get("playing")
                        + "|"
                        + media.get("episodeIndex")
                        + "|"
                        + media.get("channelIndex")
                        + "|"
                        + media.get("speed");
        if (!lastSignature.isEmpty() && !lastSignature.equals(sig)) {
            stateRevision++;
        }
        lastSignature = sig;
    }

    private Map<String, Object> buildStatePayloadOnUi() {
        String surface = computeSurfaceOnUi();
        Map<String, Object> prompt = buildInputPromptOnUi(surface);
        Map<String, Object> media = buildMediaStateOnUi(surface);
        syncRevisionSignatureOnUi(surface, prompt, media);
        if (prompt != null) {
            prompt.put("focusRevision", Integer.valueOf(focusRevision));
        }

        Map<String, Object> st = new LinkedHashMap<String, Object>();
        st.put("surface", surface);
        st.put("focusRevision", Integer.valueOf(focusRevision));
        st.put("layoutRevision", Integer.valueOf(layoutRevision));
        st.put("stateRevision", Integer.valueOf(stateRevision));
        st.put("capabilities", MarcoRemoteMovieModel.capabilitiesFor(surface, prompt != null));
        st.put("inputPrompt", prompt);
        st.put("tvState", null);
        st.put("mediaState", ("player".equals(surface) || "live".equals(surface)) ? media : null);
        return st;
    }

    private Map<String, Object> buildBlockedFallbackState() {
        Map<String, Object> st = new LinkedHashMap<String, Object>();
        st.put("surface", "blocked");
        st.put("focusRevision", Integer.valueOf(focusRevision));
        st.put("layoutRevision", Integer.valueOf(layoutRevision));
        st.put("stateRevision", Integer.valueOf(stateRevision));
        st.put("capabilities", MarcoRemoteMovieModel.capabilitiesFor("blocked", false));
        st.put("inputPrompt", null);
        st.put("tvState", null);
        st.put("mediaState", null);
        return st;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeOnUi(
            String cmdType, Map<String, Object> payload, long deadlineMonoMs) {
        if (MarcoRemoteServer.monotonicMs() > deadlineMonoMs) {
            return makeResult("rejected", "expired", null);
        }

        String surface = computeSurfaceOnUi();
        Map<String, Object> prompt = buildInputPromptOnUi(surface);
        Map<String, Object> media = buildMediaStateOnUi(surface);
        syncRevisionSignatureOnUi(surface, prompt, media);

        if ("media.snapshot".equals(cmdType)) {
            if ("blocked".equals(surface)) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("mediaState", media);
            return makeResult("applied", null, data);
        }

        if ("blocked".equals(surface)) {
            return makeResult("rejected", "unsupported_surface", null);
        }

        if ("page.open".equals(cmdType)) {
            Object raw = payload.get("page");
            if (!(raw instanceof Map)) return makeResult("rejected","invalid_payload",null);
            try {
                @SuppressWarnings("unchecked")
                TvPushPage page=TvPushPage.parse((Map<String, ?>)raw);
                CloudTvTvPages.receive(a,page);
                return makeResult("applied",null,null);
            } catch (IllegalArgumentException invalid) {
                return makeResult("rejected","invalid_payload",null);
            }
        }

        Map<String, Object> caps = MarcoRemoteMovieModel.capabilitiesFor(surface, prompt != null);
        List<Object> navCaps = (List<Object>) caps.get("nav");
        List<Object> mediaCaps = (List<Object>) caps.get("mediaControl");
        boolean textCommitCap = Boolean.TRUE.equals(caps.get("textCommit"));

        if ("nav.step".equals(cmdType)) {
            Object rawDir = payload.get("dir");
            if (!(rawDir instanceof String) || !MarcoRemoteCodec.VALID_DIRS.contains(rawDir)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            String dir = (String) rawDir;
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
            int keyCode = mapDirToKeyCode(dir);
            dispatchInAppKey(keyCode);
            focusRevision++;
            stateRevision++;
            schedulePostActionStatePush();
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("dir", dir);
            return makeResult("applied", null, data);
        }

        if ("nav.action".equals(cmdType)) {
            Object rawAction = payload.get("action");
            if (!(rawAction instanceof String)
                    || !MarcoRemoteCodec.VALID_ACTIONS.contains(rawAction)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            String action = (String) rawAction;
            if (!navCaps.contains(action)) {
                return makeResult("rejected", "unsupported_capability", null);
            }
            if ("back".equals(action)) {
                Dialog dlg = activeOwnDialog();
                if (dlg != null) {
                    dlg.onBackPressed();
                } else {
                    a.onBackPressed();
                }
            } else if ("confirm".equals(action)) {
                dispatchInAppKey(KeyEvent.KEYCODE_DPAD_CENTER);
            } else if ("menu".equals(action)) {
                dispatchInAppKey(KeyEvent.KEYCODE_MENU);
            } else if ("settings".equals(action)) {
                a.open(new MainActivity.Screen(a::settings),true);
            } else {
                return makeResult("rejected", "unsupported_capability", null);
            }
            stateRevision++;
            schedulePostActionStatePush();
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("action", action);
            return makeResult("applied", null, data);
        }

        if ("media.searchCommit".equals(cmdType)) {
            if (!mediaCaps.contains("searchCommit")
                    || a.searchScreen == null
                    || !a.searchScreen.current()) {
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
            boolean autoSearch = ((Boolean) rawAuto).booleanValue();
            a.searchScreen.applyRemoteSearch(query, autoSearch);
            focusRevision++;
            stateRevision++;
            schedulePostActionStatePush();
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("lastSearchQuery", query);
            data.put("autoSearch", Boolean.valueOf(autoSearch));
            return makeResult("applied", null, data);
        }

        if ("text.commit".equals(cmdType)) {
            if (!textCommitCap || prompt == null) {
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
            int maxChars = MarcoRemoteMovieModel.intOr(prompt.get("maxChars"), 80);
            if (text.getBytes(StandardCharsets.UTF_8).length > MarcoRemoteCodec.MAX_TEXT_UTF8_BYTES
                    || text.length() > maxChars) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (MarcoRemoteCodec.asLong(rawExp) != focusRevision) {
                return makeResult("rejected", "stale_focus", null);
            }
            boolean submit = ((Boolean) rawSubmit).booleanValue();
            if ("search".equals(surface) && a.searchScreen != null && a.searchScreen.current()) {
                a.searchScreen.applyRemoteSearch(text, submit);
            } else {
                ActiveInputField field = resolveActiveInputOnUi();
                EditText edit = field != null ? field.getActiveEdit() : null;
                if (edit == null || PrivacySpace.isPromptOpen()) {
                    return makeResult("rejected", "unsupported_surface", null);
                }
                edit.setText(text);
                try {
                    edit.setSelection(text.length());
                } catch (Throwable ignored) {
                }
                if (submit && field.onSubmitted != null) {
                    field.onSubmitted.run();
                }
            }
            focusRevision++;
            stateRevision++;
            schedulePostActionStatePush();
            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("lastCommittedText", text);
            data.put("submitted", Boolean.valueOf(submit));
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
            if (a.player == null || !a.prepared || a.playbackControls == null) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            if ("play".equals(op) || "pause".equals(op) || "toggle".equals(op)
                    || "seekTo".equals(op)) PlaybackController.finishAndFlushSeek(a);
            if ("play".equals(op)) {
                if (!a.player.isPlaying()) {
                    PlaybackController.togglePlayback(a);
                }
            } else if ("pause".equals(op)) {
                if (a.player.isPlaying()) {
                    PlaybackController.togglePlayback(a);
                }
            } else if ("toggle".equals(op)) {
                PlaybackController.togglePlayback(a);
            } else if ("seekTo".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isExactInt(val) || MarcoRemoteCodec.asLong(val) < 0L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                int dur = Math.max(0, a.player.getDuration());
                long target = MarcoRemoteCodec.asLong(val);
                int clamped = dur > 0 ? (int) Math.min(target, dur) : (int) target;
                a.playbackControls.recordUserSeek(clamped);
                a.player.seekTo(clamped);
                if (a.playerChrome != null) a.playerChrome.update();
            } else if ("seekDelta".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isExactInt(val) || MarcoRemoteCodec.asLong(val) == 0L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                PlaybackController.remoteSeekDelta(a, MarcoRemoteCodec.asLong(val));
                if (a.playerChrome != null) a.playerChrome.update();
            } else if ("setSpeed".equals(op)) {
                Object val = payload.get("value");
                if (!MarcoRemoteCodec.isStrictNumber(val)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                double sp = ((Number) val).doubleValue();
                if (Double.isNaN(sp) || Double.isInfinite(sp) || sp < 0.25 || sp > 4.0) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                float fsp = (float) sp;
                a.player.setSpeed(fsp);
                if (fsp >= 0.5f && fsp <= 2.0f) {
                    PlaybackControls.TV_DRAMA_SPEED_SESSION.setSpeedForDrama(
                            a.playbackControls.site, a.playbackControls.video, fsp);
                }
                if (a.playerChrome != null) a.playerChrome.update();
            }
            stateRevision++;
            Map<String, Object> updated = buildMediaStateOnUi(surface);
            schedulePostActionStatePush();
            return makeResult("applied", null, updated);
        }

        if ("media.selectEpisode".equals(cmdType)) {
            if (!mediaCaps.contains("selectEpisode")
                    || a.playbackControls == null
                    || a.activeLine == null
                    || a.activeLine.episodes == null) {
                return makeResult("rejected", "unsupported_surface", null);
            }
            Object rawEp = payload.get("episodeIndex");
            Object rawExp = payload.get("expectedStateRevision");
            if (!MarcoRemoteCodec.isExactInt(rawEp) || !MarcoRemoteCodec.isExactInt(rawExp)) {
                return makeResult("rejected", "invalid_payload", null);
            }
            int ep = (int) MarcoRemoteCodec.asLong(rawEp);
            int epCount = a.activeLine.episodes.size();
            if (ep < 0 || ep >= epCount) {
                return makeResult("rejected", "invalid_payload", null);
            }
            if (MarcoRemoteCodec.asLong(rawExp) != stateRevision) {
                return makeResult("rejected", "stale_state", media);
            }
            Cms.Episode targetEp = a.activeLine.episodes.get(ep);
            a.changeEpisode(
                    a.playbackControls.site, a.playbackControls.video, a.activeLine, targetEp, 0);
            stateRevision++;
            Map<String, Object> updated = buildMediaStateOnUi(surface);
            updated.put("episodeIndex", Integer.valueOf(ep));
            updated.put("positionMs", Integer.valueOf(0));
            schedulePostActionStatePush();
            return makeResult("applied", null, updated);
        }

        if ("media.switchChannel".equals(cmdType)) {
            if (!mediaCaps.contains("switchChannel")
                    || !LiveController.isLive(a)
                    || a.liveSession == null
                    || a.liveSession.channels.isEmpty()) {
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
                return makeResult("rejected", "stale_state", media);
            }
            int count = a.liveSession.channels.size();
            int targetIdx;
            if (hasIdx) {
                Object rawIdx = payload.get("channelIndex");
                if (!MarcoRemoteCodec.isExactInt(rawIdx)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                long idxVal = MarcoRemoteCodec.asLong(rawIdx);
                if (idxVal < 0L || idxVal >= count) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                targetIdx = (int) idxVal;
            } else {
                Object rawDelta = payload.get("delta");
                if (!MarcoRemoteCodec.isExactInt(rawDelta)) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                long d = MarcoRemoteCodec.asLong(rawDelta);
                if (d != -1L && d != 1L) {
                    return makeResult("rejected", "invalid_payload", null);
                }
                int cur = Math.max(0, a.liveSession.index);
                targetIdx = ((cur + (int) d) % count + count) % count;
            }
            LiveController.tuneLive(a, targetIdx, LiveController.AUTO_QUALITY);
            stateRevision++;
            Map<String, Object> updated = buildMediaStateOnUi(surface);
            updated.put("channelIndex", Integer.valueOf(targetIdx));
            schedulePostActionStatePush();
            return makeResult("applied", null, updated);
        }

        return makeResult("rejected", "invalid_payload", null);
    }

    private Dialog activeOwnDialog() {
        if (a.appDialog != null && a.appDialog.isShowing()) return a.appDialog;
        if (a.sourceDialog != null && a.sourceDialog.isShowing()) return a.sourceDialog;
        if (a.accountDialog != null && a.accountDialog.isShowing()) return a.accountDialog;
        return null;
    }

    private void dispatchInAppKey(int keyCode) {
        long now = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
        KeyEvent up = new KeyEvent(now, now + 10L, KeyEvent.ACTION_UP, keyCode, 0);
        Dialog dlg = activeOwnDialog();
        boolean handled = dlg != null ? dlg.dispatchKeyEvent(down) : a.dispatchKeyEvent(down);
        int focusDir = mapKeyCodeToFocusDir(keyCode);
        if (handled || focusDir == 0) {
            if (dlg != null) {
                dlg.dispatchKeyEvent(up);
            } else {
                a.dispatchKeyEvent(up);
            }
            if (!handled && keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                View focused = dlg != null ? dlg.getCurrentFocus() : a.getCurrentFocus();
                if (focused != null && focused.isClickable()) {
                    focused.performClick();
                }
            }
            return;
        }
        android.view.Window w = dlg != null ? dlg.getWindow() : a.getWindow();
        View decor = w != null ? w.getDecorView() : null;
        if (decor instanceof android.view.ViewGroup) {
            android.view.ViewGroup root = (android.view.ViewGroup) decor;
            View focused = root.findFocus();
            View next =
                    focused != null
                            ? focused.focusSearch(focusDir)
                            : android.view.FocusFinder.getInstance()
                                    .findNextFocus(root, null, focusDir);
            if (next != null && next != focused) {
                next.requestFocus(focusDir);
            }
        }
    }

    private static int mapKeyCodeToFocusDir(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return View.FOCUS_UP;
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return View.FOCUS_DOWN;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return View.FOCUS_LEFT;
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return View.FOCUS_RIGHT;
        return 0;
    }

    private static int mapDirToKeyCode(String dir) {
        if ("up".equals(dir)) return KeyEvent.KEYCODE_DPAD_UP;
        if ("down".equals(dir)) return KeyEvent.KEYCODE_DPAD_DOWN;
        if ("left".equals(dir)) return KeyEvent.KEYCODE_DPAD_LEFT;
        return KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private void schedulePostActionStatePush() {
        a.ui.postDelayed(
                new Runnable() {
                    @Override
                    public void run() {
                        manager.notifyStateChanged();
                    }
                },
                140L);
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
}
