package com.cloud.movie.tv;

import android.os.SystemClock;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.exoplayer.ExoTimeoutException;
import java.util.ArrayList;
import java.util.List;

/** A single instrumentation run. Only a fixed vocabulary and numbers can leave the process. */
final class PlaybackTrace {
    enum Event {
        START("sdk mode"), CONTROL("p audio selected"), HOME(""), HOME_MOVE("key moved"), OPEN(""), GUIDE(""),
        TIMEOUT("stage"), FAILED("stage"), OBSERVER_LOST(""),
        SEND("key up"), KEY("key up age repeat more dialog"), SENT("key up"),
        BEFORE_MENU("window lineFree episodeFree bookmarkFree player controls"),
        AFTER_MENU("hidden cleared window focus"),
        TOOLBAR("visible focused"), MORE("owner"), CREATED(""), SHOW(""), SHOWN("visible"),
        LAYOUT("w h"), FOCUS("present"), WINDOW("present"),
        ACTIVITY_WINDOW("present focus"),
        MENU("owner showing laidOut focus window heading tab"), CLOSED(""), RETURNED(""),
        EXIT("p"), EXIT_DONE("p elapsed cpu playerFree controlsFree clockFree"),
        AUDIO_TRACK("p init rate bytes"), SUPPRESSION("p reason"), PLAYER_RELEASED("p"),
        PREPARE("p"), FRAME("p pos"), TRACKS("p audio selected"),
        STATE("p event state intent playing pos buffered"), PAUSE(""), OUTPUT("p pos"),
        UNDERRUN("p pos buffered size duration sinceFeed age"),
        REQUEST("p r start end range"), RESPONSE("p r status first last total length"),
        END("p r received"), INPUT("p fault r start end status first last total length received pos peek kind"),
        LOAD_ERROR("p fault task start length loaded kind http"),
        PLAYER_ERROR("p fault code kind pos buffered"),
        TIMEOUT_CAUSE("p type depth stuck operation"), DETACH("p origin preparing"),
        WAIT("posted delay"), QUEUE("samples max pending"), STOP("stage ok");

        final String[] fields;
        Event(String names) {
            fields = names.isEmpty() ? new String[0] : names.split(" ");
        }
    }

    final boolean control;
    private final long origin = SystemClock.uptimeMillis();
    private final PlaybackBuffering buffering = new PlaybackBuffering();
    private final List<Row> rows = new ArrayList<>();
    private int regular, priority, dropped, sent;
    private int samples, underruns, states, errors;
    private int lastMenu = -1;
    private long pendingAt = -1, maxWait;
    private int preparation, audioSeen = -1, audioSelected = -1;

    PlaybackTrace() {
        this(false);
    }

    PlaybackTrace(boolean control) {
        this.control = control;
        // Unmeasured must not look like an observed absence of underruns or state changes.
        if (control) underruns = states = -1;
    }

    synchronized void controlPrepare(int p) {
        preparation = p;
        audioSeen = audioSelected = -1;
    }

    /** Ever present / ever selected for this preparation. Release can deliver empty tracks. */
    synchronized void controlTracks(int p, boolean audio, boolean selected) {
        if (p != preparation) return;
        audioSeen = Math.max(audioSeen, bit(audio));
        audioSelected = Math.max(audioSelected, bit(selected));
    }

    private static final class Row {
        final long ms;
        final Event event;
        final long[] values;

        Row(long ms, Event event, long[] values) {
            this.ms = ms;
            this.event = event;
            this.values = values;
        }
    }

    static int bit(boolean yes) {
        return yes ? 1 : 0;
    }

    // Keep the original error row. Type 0 = no cause, 1 = Media3 stuck detector,
    // 2 = ExoPlayer operation timeout, 3 = other. Depth 1 is the direct cause.
    synchronized void playerError(int p, PlaybackException error, int fault, int kind,
            long position, long buffered) {
        add(Event.PLAYER_ERROR, p, fault, error.errorCode, kind, position, buffered);
        if (error.errorCode != PlaybackException.ERROR_CODE_TIMEOUT) return;
        Throwable cause = error.getCause();
        for (int depth = 1; cause != null && depth <= 12; depth++, cause = cause.getCause()) {
            if (cause instanceof StuckPlayerException) {
                add(Event.TIMEOUT_CAUSE, p, 1, depth, ((StuckPlayerException) cause).stuckType, -1);
                return;
            }
            if (cause instanceof ExoTimeoutException) {
                int operation = ((ExoTimeoutException) cause).timeoutOperation;
                add(Event.TIMEOUT_CAUSE, p, 2, depth, -1, operation);
                if (operation == ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE) {
                    detachOrigin(p, cause);
                }
                return;
            }
        }
        boolean missing = error.getCause() == null;
        add(Event.TIMEOUT_CAUSE, p, missing ? 0 : 3, missing ? 0 : 1, -1, -1);
    }

    // Read only the exception's own throw site. The callback's current stack may instead
    // be inside error recovery. Never persist stack elements, file names or messages.
    private void detachOrigin(int p, Throwable cause) {
        int origin = 0;
        boolean preparing = false;
        for (StackTraceElement frame : cause.getStackTrace()) {
            String owner = frame.getClassName(), method = frame.getMethodName();
            if ("com.cloud.movie.tv.PlaybackController$PlayerListeners".equals(owner)
                    && "onPrepared".equals(method)) preparing = true;
            if (origin != 0) continue;
            if ("com.cloud.movie.tv.PlaybackController".equals(owner) && "clock".equals(method)) {
                origin = 1;
            } else if (owner.startsWith("com.cloud.movie.tv.PlaybackController$")) {
                if ("destroyed".equals(method)) origin = 2;
                if ("available".equals(method)) origin = 3;
            } else if ("com.cloud.movie.tv.VideoOutput".equals(owner)) {
                if ("gone".equals(method)) origin = 2;
                if ("ready".equals(method)) origin = 3;
            }
        }
        add(Event.DETACH, p, origin, bit(preparing));
    }

    synchronized void add(Event event, long... values) {
        if (values.length != event.fields.length) throw new AssertionError(event);
        if (control) {
            // No per-input, layout, wait or media stream in the final-only control report.
            switch (event) {
                case START: case CONTROL: case OUTPUT: case PAUSE: case TOOLBAR: case MENU:
                case TIMEOUT: case FAILED: case OBSERVER_LOST: case PLAYER_ERROR: case TIMEOUT_CAUSE:
                case BEFORE_MENU: case AFTER_MENU:
                case DETACH: case EXIT: case EXIT_DONE: case RETURNED: case QUEUE: case STOP:
                    break;
                default:
                    return;
            }
        }
        if (event == Event.UNDERRUN) underruns++;
        if (event == Event.STATE) states++;
        if (event == Event.PLAYER_ERROR) errors++;
        long now = SystemClock.uptimeMillis();
        if (!control) buffering.event(event, values, now);
        boolean frequent = (event == Event.STATE && values[1] < 3) || event == Event.UNDERRUN || event == Event.WAIT
                || event == Event.REQUEST || event == Event.RESPONSE || event == Event.END
                || event == Event.AUDIO_TRACK || event == Event.SUPPRESSION || event == Event.ACTIVITY_WINDOW;
        // Reserve space for the menu and faults even during a storm of player callbacks.
        if (frequent ? regular++ >= 768 : priority++ >= 256) {
            dropped++;
            return;
        }
        rows.add(new Row(now - origin, event, values));
    }

    synchronized String soakSample(long now, boolean done) {
        return buffering.sample(now, done);
    }

    // The toolbar can be unavailable before a button even exists. Capture each
    // precondition once. Keep the real visibility and requestFocus checks separate.
    boolean beforeMenu(boolean window, boolean lineFree, boolean episodeFree,
            boolean bookmarkFree, boolean player, boolean controls) {
        add(Event.BEFORE_MENU, bit(window), bit(lineFree), bit(episodeFree),
                bit(bookmarkFree), bit(player), bit(controls));
        return window && lineFree && episodeFree && bookmarkFree && player && controls;
    }

    private int lastReturn = -1;

    boolean afterMenu(boolean hidden, boolean cleared, boolean window, boolean focus) {
        int bits = bit(hidden) | bit(cleared) << 1 | bit(window) << 2 | bit(focus) << 3;
        if (bits != lastReturn) {
            lastReturn = bits;
            add(Event.AFTER_MENU, bit(hidden), bit(cleared), bit(window), bit(focus));
        }
        return hidden && cleared && window && focus;
    }

    boolean afterExit(int p, long elapsed, long cpu, boolean playerFree, boolean controlsFree,
            boolean clockFree) {
        add(Event.EXIT_DONE, p, elapsed, cpu, bit(playerFree), bit(controlsFree), bit(clockFree));
        return playerFree && controlsFree && clockFree;
    }

    /** Report every changed condition, including a focus or window lost after first layout. */
    boolean menu(boolean same, boolean visible, boolean laidOut, boolean focus,
            boolean window, boolean heading, boolean tab) {
        int bits = bit(same) | bit(visible) << 1 | bit(laidOut) << 2 | bit(focus) << 3
                | bit(window) << 4 | bit(heading) << 5 | bit(tab) << 6;
        if (bits != lastMenu) {
            lastMenu = bits;
            add(Event.MENU, bit(same), bit(visible), bit(laidOut), bit(focus),
                    bit(window), bit(heading), bit(tab));
        }
        return same && visible && laidOut && focus && window && heading && tab;
    }

    /** Called from the watchdog. Never let probes accumulate on a busy UI. */
    synchronized boolean beginPing() {
        if (pendingAt != -1) return false;
        pendingAt = SystemClock.uptimeMillis();
        return true;
    }

    private int stackCount;
    private long nextStackAt;

    // Optional diagnostic mode only. Never hold this trace lock while sampling the main thread.
    synchronized long takeStackDelay() {
        if (control) return -1;
        long now = SystemClock.uptimeMillis();
        if (pendingAt < 0 || now - pendingAt < 3000 || now < nextStackAt || stackCount >= 6) return -1;
        nextStackAt = now + 5000;
        stackCount++;
        return now - pendingAt;
    }

    synchronized void delivered() {
        if (pendingAt < 0) return;
        long delay = SystemClock.uptimeMillis() - pendingAt;
        if (!control && delay >= 750) add(Event.WAIT, pendingAt - origin, delay);
        maxWait = Math.max(maxWait, delay);
        samples++;
        pendingAt = -1;
    }

    synchronized String drain() {
        StringBuilder out = new StringBuilder();
        while (sent < rows.size()) {
            Row row = rows.get(sent++);
            out.append("CT127 t=").append(row.ms).append(' ').append(row.event.name());
            for (int i = 0; i < row.values.length; i++) {
                out.append(' ').append(row.event.fields[i]).append('=').append(row.values[i]);
            }
            out.append('\n');
        }
        return out.toString();
    }

    synchronized boolean failed() {
        return errors != 0;
    }

    synchronized String finish(int stage, boolean ok) {
        if (control) add(Event.CONTROL, preparation, audioSeen, audioSelected);
        add(Event.QUEUE, samples, maxWait, pendingAt < 0 ? -1 : SystemClock.uptimeMillis() - pendingAt);
        add(Event.STOP, stage, bit(ok));
        return drain() + buffering.finish(SystemClock.uptimeMillis())
                + "CT127 TOTAL underruns=" + underruns + " states=" + states
                + " errors=" + errors + " dropped=" + dropped + " stage=" + stage + " ok=" + bit(ok) + "\n";
    }
}
