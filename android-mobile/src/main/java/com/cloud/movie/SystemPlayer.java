package com.cloud.movie;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Optional Android system backend. It owns no ExoPlayer instance or public files. */
public final class SystemPlayer extends MoviePlayer {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final List<File> captionFiles = new ArrayList<>();
    private final Set<Integer> externalTracks = new HashSet<>();
    private final Map<Integer, String> externalTrackLabels = new HashMap<>();
    private final Set<Integer> replacedExternalTracks = new HashSet<>();
    private int activeAiTrackIndex = -1;
    private MediaPlayer nativePlayer;
    private OnPreparedListener preparedListener;
    private OnCompletionListener completionListener;
    private OnVideoSizeChangedListener sizeListener;
    private OnErrorListener errorListener;
    private SubtitleListener subtitleListener;
    private CueListener cueListener;
    private boolean prepared, focusHeld;
    private long prepareStarted;
    private volatile long firstVideoFrameMs = -1;
    private volatile boolean released;
    // Android reports video decoder loss as an info event while audio keeps running.
    private static final int INFO_VIDEO_NOT_PLAYING = 805;
    private boolean videoFailed;
    private int bufferedPercent;
    private int width, height, captionVersion;
    private float speed = 1;
    private volatile String lastError = "";
    private Uri mediaUri;
    private Map<String, String> headers = Collections.emptyMap();
    private JSONObject options = new JSONObject();
    private final AudioManager.OnAudioFocusChangeListener focusChange =
            change -> {
                if (released || nativePlayer == null) return;
                if (change == AudioManager.AUDIOFOCUS_LOSS
                        || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
                else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
                    onMain(
                            () -> {
                                if (!released) nativePlayer.setVolume(.2f, .2f);
                                return null;
                            });
                else if (change == AudioManager.AUDIOFOCUS_GAIN)
                    onMain(
                            () -> {
                                if (!released) nativePlayer.setVolume(1, 1);
                                return null;
                            });
            };

    public SystemPlayer(Context host) {
        super(host, false);
        context = host.getApplicationContext();
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        onMain(
                () -> {
                    nativePlayer = new MediaPlayer();
                    nativePlayer.setOnBufferingUpdateListener(
                            (player, percent) -> {
                                if (!released && player == nativePlayer) bufferedPercent = percent;
                            });
                    nativePlayer.setOnInfoListener(
                            (player, what, extra) -> {
                                if (released || player != nativePlayer) return false;
                                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                                        && firstVideoFrameMs < 0 && prepareStarted > 0) {
                                    firstVideoFrameMs = android.os.SystemClock.elapsedRealtime() - prepareStarted;
                                }
                                if (what == INFO_VIDEO_NOT_PLAYING && player == nativePlayer) {
                                    if (videoFailed) return true;
                                    videoFailed = true;
                                    lastError = "SYSTEM_VIDEO_NOT_PLAYING_" + extra;
                                    try {
                                        if (prepared && player.isPlaying()) player.pause();
                                    } catch (IllegalStateException ignored) {
                                        // The native decoder may already have stopped.
                                    }
                                    if (errorListener != null)
                                        errorListener.onError(SystemPlayer.this, what, extra);
                                    return true;
                                }
                                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                                    notifyBufferingChanged(true);
                                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                                    notifyBufferingChanged(false);
                                }
                                return false;
                            });
                    nativePlayer.setOnSeekCompleteListener(
                            player -> {
                                if (!released && prepared)
                                    observeSeekPosition(player.getCurrentPosition());
                            });
                    nativePlayer.setOnPreparedListener(
                            player -> {
                                if (released) return;
                                prepared = true;
                                notifyBufferingChanged(false);
                                if (preparedListener != null)
                                    preparedListener.onPrepared(SystemPlayer.this);
                                JSONArray tracks = options.optJSONArray("subtitles");
                                if (tracks != null)
                                    for (int i = 0; i < tracks.length(); i++) {
                                        JSONObject track = tracks.optJSONObject(i);
                                        if (track == null || track.optString("url").isEmpty())
                                            continue;
                                        try {
                                            addExternalSubtitle(
                                                    Uri.parse(track.optString("url")),
                                                    track.optString("name", "外挂字幕"),
                                                    MediaOptions.subtitleMime(
                                                            track.optString("url"),
                                                            track.optString("mimeType")));
                                        } catch (RuntimeException unsupported) {
                                            lastError = "系统播放器仅支持外挂SRT字幕；其他格式请选择Media3";
                                        }
                                    }
                            });
                    nativePlayer.setOnCompletionListener(
                            player -> {
                                if (released) return;
                                notifyBufferingChanged(false);
                                if (completionListener != null)
                                    completionListener.onCompletion(SystemPlayer.this);
                            });
                    nativePlayer.setOnVideoSizeChangedListener(
                            (player, w, h) -> {
                                if (released) return;
                                width = w;
                                height = h;
                                if (sizeListener != null)
                                    sizeListener.onVideoSizeChanged(SystemPlayer.this, w, h);
                            });
                    nativePlayer.setOnErrorListener(
                            (player, what, extra) -> {
                                if (released || videoFailed) return true;
                                prepared = false;
                                notifyBufferingChanged(false);
                                lastError = "SYSTEM_" + what + "_" + extra;
                                return errorListener == null
                                        || errorListener.onError(SystemPlayer.this, what, extra);
                            });
                    nativePlayer.setOnTimedTextListener(
                            (player, text) -> {
                                if (!released) caption(text == null ? "" : text.getText());
                            });
                    if (Build.VERSION.SDK_INT >= 28) Api28SubtitleHelper.attach(this);
                    return null;
                });
    }

    private static final class Api28SubtitleHelper {
        static void attach(final SystemPlayer owner) {
            owner.nativePlayer.setOnSubtitleDataListener(
                    (player, data) -> {
                        if (owner.released || data == null) return;
                        MediaPlayer.TrackInfo[] tracks = player.getTrackInfo();
                        int index = data.getTrackIndex();
                        if (index < 0 || index >= tracks.length) return;
                        String mime = owner.mime(tracks[index]);
                        if (!textMime(mime)) return;
                        String text = new String(data.getData(), StandardCharsets.UTF_8);
                        owner.caption(plainCaption(text));
                        int version = owner.captionVersion;
                        owner.main.postDelayed(
                                () -> {
                                    if (!owner.released
                                            && owner.prepared
                                            && version == owner.captionVersion) owner.caption("");
                                },
                                Math.max(100, data.getDurationUs() / 1000));
                    },
                    owner.main);
        }
    }

    @Override
    public void setAudioAttributes(AudioAttributes attributes) {
        onMain(
                () -> {
                    check();
                    nativePlayer.setAudioAttributes(attributes);
                    return null;
                });
    }

    @Override
    public void setDataSource(Context ignored, Uri uri, Map<String, String> requestHeaders) {
        onMain(
                () -> {
                    check();
                    mediaUri = uri;
                    Map<String, String> sanitized =
                            ProxyAddress.sanitizeLoopbackHeaders(
                                    uri != null ? uri.getHost() : null, requestHeaders);
                    headers = Collections.unmodifiableMap(new LinkedHashMap<>(sanitized));
                    videoFailed = false;
                    nativePlayer.setDataSource(context, uri, headers);
                    return null;
                });
    }

    @Override
    public void setSurface(Surface surface) {
        onMain(
                () -> {
                    if (released || nativePlayer == null) return null;
                    try {
                        nativePlayer.setSurface(surface);
                    } catch (Throwable ignored) {
                    }
                    return null;
                });
    }

    @Override
    public void setAspectMode(int mode) {
        final int scalingMode =
                mode == VideoAspectPolicy.MODE_CROP
                        ? MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                        : MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT;
        onMain(
                () -> {
                    if (released || nativePlayer == null) return null;
                    try {
                        nativePlayer.setVideoScalingMode(scalingMode);
                    } catch (Throwable ignored) {
                    }
                    return null;
                });
    }

    @Override
    public void setOnPreparedListener(OnPreparedListener listener) {
        onMain(
                () -> {
                    preparedListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnCompletionListener(OnCompletionListener listener) {
        onMain(
                () -> {
                    completionListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {
        onMain(
                () -> {
                    sizeListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnErrorListener(OnErrorListener listener) {
        onMain(
                () -> {
                    errorListener = listener;
                    return null;
                });
    }

    @Override
    public void setSubtitleListener(SubtitleListener listener) {
        onMain(
                () -> {
                    subtitleListener = listener;
                    return null;
                });
    }

    @Override
    public void setCuesListener(CueListener listener) {
        onMain(
                () -> {
                    cueListener = listener;
                    return null;
                });
    }

    @Override
    public void setOptions(JSONObject metadata) {
        onMain(
                () -> {
                    check();
                    options = new JSONObject(metadata.toString());
                    JSONObject drm = options.optJSONObject("drm");
                    String scheme =
                            drm == null
                                    ? options.optString("drmScheme")
                                    : drm.optString("scheme", drm.optString("type"));
                    if (!scheme.isEmpty()) throw new IllegalArgumentException("此DRM来源请使用Media3播放器");
                    return null;
                });
    }

    @Override
    public void prepareAsync() {
        onMain(
                () -> {
                    check();
                    bufferedPercent = 0;
                    prepareStarted = android.os.SystemClock.elapsedRealtime();
                    firstVideoFrameMs = -1;
                    nativePlayer.prepareAsync();
                    return null;
                });
    }

    @Override
    public long getFirstFrameMs() {
        return firstVideoFrameMs;
    }

    @Override
    public void start() {
        onMain(
                () -> {
                    check();
                    if (audio != null && !focusHeld)
                        focusHeld =
                                audio.requestAudioFocus(
                                                focusChange,
                                                AudioManager.STREAM_MUSIC,
                                                AudioManager.AUDIOFOCUS_GAIN)
                                        == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                    nativePlayer.start();
                    return null;
                });
    }

    @Override
    public void pause() {
        onMain(
                () -> {
                    if (!released && prepared && nativePlayer.isPlaying()) nativePlayer.pause();
                    return null;
                });
    }

    @Override
    public void seekTo(int position) {
        onMain(
                () -> {
                    bufferedPercent = 0;
                    check();
                    if (prepared) nativePlayer.seekTo(Math.max(0, position));
                    caption("");
                    return null;
                });
    }

    @Override
    public boolean isPlaying() {
        return onMain(() -> !released && prepared && nativePlayer.isPlaying());
    }

    @Override
    public int getBufferedPosition() {
        return onMain(
                () ->
                        released || !prepared || bufferedPercent <= 0
                                ? 0
                                : HudBuffer.percent(nativePlayer.getDuration(), bufferedPercent));
    }

    @Override
    public int getCurrentPosition() {
        return onMain(
                () -> released || !prepared ? 0 : Math.max(0, nativePlayer.getCurrentPosition()));
    }

    @Override
    public int getDuration() {
        return onMain(() -> released || !prepared ? 0 : Math.max(0, nativePlayer.getDuration()));
    }

    @Override
    public String videoResolution() {
        return onMain(
                () -> {
                    if (released || width <= 0 || height <= 0) return "分辨率未知";
                    int longEdge = Math.max(width, height);
                    String tier =
                            longEdge >= 3800
                                    ? "4K "
                                    : longEdge >= 2500
                                            ? "2K "
                                            : longEdge >= 1900
                                                    ? "1080P "
                                                    : longEdge >= 1200 ? "720P " : "";
                    StringBuilder sb = new StringBuilder();
                    sb.append(tier).append(width).append(" × ").append(height);
                    String vTag = detectVideoRangeOrCodecLabel();
                    if (!vTag.isEmpty()) sb.append(" · ").append(vTag);
                    String aTag = detectAudioLabel();
                    if (!aTag.isEmpty()) sb.append(" · ").append(aTag);
                    sb.append(" · 系统");
                    return sb.toString();
                });
    }

    @Override
    public String activeEngineShortLabel() {
        return "系统";
    }

    @Override
    public String activeVideoMimeType() {
        return onMain(
                () -> {
                    if (released || !prepared) return "";
                    try {
                        MediaPlayer.TrackInfo[] info = nativePlayer.getTrackInfo();
                        for (MediaPlayer.TrackInfo track : info) {
                            if (track == null
                                    || track.getTrackType()
                                            != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                                continue;
                            MediaFormat fmt = track.getFormat();
                            if (fmt == null) continue;
                            String m = fmt.getString(MediaFormat.KEY_MIME);
                            if (m != null && !m.isEmpty()) return m;
                        }
                    } catch (Throwable ignored) {
                    }
                    return "";
                });
    }

    @Override
    public boolean isHdrVideo() {
        return onMain(
                () -> {
                    if (released || !prepared) return false;
                    try {
                        MediaPlayer.TrackInfo[] info = nativePlayer.getTrackInfo();
                        for (MediaPlayer.TrackInfo track : info) {
                            if (track == null
                                    || track.getTrackType()
                                            != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                                continue;
                            MediaFormat fmt = track.getFormat();
                            if (fmt == null) continue;
                            String m = fmt.getString(MediaFormat.KEY_MIME);
                            if (m != null && m.toLowerCase(Locale.ROOT).contains("dolby-vision")) {
                                return true;
                            }
                            if (Build.VERSION.SDK_INT >= 24) {
                                if (fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                    int tr = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER);
                                    if (tr == MediaFormat.COLOR_TRANSFER_ST2084
                                            || tr == MediaFormat.COLOR_TRANSFER_HLG) {
                                        return true;
                                    }
                                }
                                if (fmt.containsKey(MediaFormat.KEY_COLOR_STANDARD)
                                        && fmt.getInteger(MediaFormat.KEY_COLOR_STANDARD)
                                                == MediaFormat.COLOR_STANDARD_BT2020) {
                                    return true;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    // Amlogic/OEM MediaPlayer often strips color keys from TrackInfo; infer HDR
                    // from episode/line metadata on HD/4K streams so TV HDR flicker guard engages.
                    String meta = combinedMetadataLower();
                    return (width >= 1920 || height >= 1080)
                            && (meta.contains("hdr")
                                    || meta.contains("dovi")
                                    || meta.contains("dolby vision")
                                    || meta.contains("dolby.vision")
                                    || meta.contains("杜比视界")
                                    || meta.contains("hlg")
                                    || meta.contains("dv."));
                });
    }

    private String combinedMetadataLower() {
        StringBuilder sb = new StringBuilder();
        if (options != null) {
            String ep = options.optString("_episodeName", "");
            String line = options.optString("_lineName", "");
            if (!ep.isEmpty()) sb.append(ep).append(' ');
            if (!line.isEmpty()) sb.append(line).append(' ');
        }
        if (mediaUri != null) {
            String path = mediaUri.getPath();
            if (path != null) sb.append(path);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private String detectVideoRangeOrCodecLabel() {
        String codecLabel = "";
        try {
            if (prepared) {
                for (MediaPlayer.TrackInfo track : nativePlayer.getTrackInfo()) {
                    if (track == null
                            || track.getTrackType() != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                        continue;
                    MediaFormat fmt = track.getFormat();
                    if (fmt == null) continue;
                    String m = fmt.getString(MediaFormat.KEY_MIME);
                    String ml = m == null ? "" : m.toLowerCase(Locale.ROOT);
                    if (ml.contains("dolby-vision")) return "DOLBY VISION";
                    if (Build.VERSION.SDK_INT >= 24
                            && fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        int tr = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER);
                        if (tr == MediaFormat.COLOR_TRANSFER_ST2084) return "HDR10";
                        if (tr == MediaFormat.COLOR_TRANSFER_HLG) return "HLG HDR";
                    }
                    if (ml.contains("hevc") || ml.contains("h265")) codecLabel = "HEVC";
                    else if (ml.contains("av01") || ml.contains("av1")) codecLabel = "AV1";
                    else if (ml.contains("avc") || ml.contains("h264")) codecLabel = "H.264";
                }
            }
        } catch (Throwable ignored) {
        }
        return codecLabel;
    }

    private String detectAudioLabel() {
        try {
            if (prepared) {
                MediaPlayer.TrackInfo[] info = nativePlayer.getTrackInfo();
                int sel =
                        nativePlayer.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                MediaPlayer.TrackInfo chosen = (sel >= 0 && sel < info.length) ? info[sel] : null;
                if (chosen == null) {
                    for (MediaPlayer.TrackInfo t : info) {
                        if (t != null
                                && t.getTrackType()
                                        == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                            chosen = t;
                            break;
                        }
                    }
                }
                if (chosen != null && chosen.getFormat() != null) {
                    MediaFormat fmt = chosen.getFormat();
                    String m = fmt.getString(MediaFormat.KEY_MIME);
                    String ml = m == null ? "" : m.toLowerCase(Locale.ROOT);
                    int ch =
                            fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                    : 0;
                    String chTag =
                            ch >= 8
                                    ? " 7.1"
                                    : ch == 6
                                            ? " 5.1"
                                            : ch == 2
                                                    ? " 2.0"
                                                    : ch == 1
                                                            ? " 1.0"
                                                            : (ch > 0 ? " " + ch + "CH" : "");
                    if (ml.contains("eac3-joc")) return "DD+ ATMOS" + chTag;
                    if (ml.contains("eac3")) return "DD+" + chTag;
                    if (ml.contains("ac3")) return "DOLBY AUDIO" + chTag;
                    if (ml.contains("truehd")) return "TRUEHD" + chTag;
                    if (ml.contains("dts")) return "DTS" + chTag;
                    if (ml.contains("flac")) return "FLAC" + chTag;
                    if (ml.contains("mp4a") || ml.contains("aac")) return "AAC" + chTag;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    @Override
    public int getVideoWidth() {
        return onMain(() -> released ? 0 : width);
    }

    @Override
    public int getVideoHeight() {
        return onMain(() -> released ? 0 : height);
    }

    @Override
    public int getAudioSessionId() {
        return onMain(() -> released ? 0 : nativePlayer.getAudioSessionId());
    }

    @Override
    public String getLastError() {
        return onMain(() -> lastError);
    }

    @Override
    public String getFailureMessage(int code) {
        return "系统播放器无法播放。可切换到 Media3 尝试内置解码扩展，或刷新线路。";
    }

    @Override
    public String playbackInfo() {
        return "Android 系统播放器\n"
                + getVideoWidth()
                + " × "
                + getVideoHeight()
                + "\n系统管理解码器，不使用应用的 FFmpeg、AV1、VP9 扩展。";
    }

    @Override
    public JSONObject decoderDiagnostics() {
        return onMain(
                () -> {
                    JSONObject info = new JSONObject();
                    try {
                        info.put("engine", "system");
                        info.put("playing", prepared && !released && nativePlayer != null && nativePlayer.isPlaying());
                        info.put("playback_speed", speed);
                        info.put("width", width);
                        info.put("height", height);
                        info.put("display_width", width);
                        info.put("display_height", height);
                        info.put("buffered_pct", bufferedPercent);
                        info.put("media_uri", mediaUri != null ? mediaUri.toString() : "");
                        if (prepared && !released && nativePlayer != null) {
                            int pos = Math.max(0, nativePlayer.getCurrentPosition());
                            int dur = Math.max(0, nativePlayer.getDuration());
                            info.put("position_ms", pos).put("duration_ms", dur);
                            if (dur > 0 && bufferedPercent >= 0) {
                                long bufEnd = (long) (dur * (bufferedPercent / 100.0));
                                info.put("buffered_ms", Math.max(0L, bufEnd - pos));
                            }
                            if (mediaUri != null && "file".equalsIgnoreCase(mediaUri.getScheme())) {
                                String path = mediaUri.getPath();
                                if (path != null && !path.isEmpty()) {
                                    java.io.File f = new java.io.File(path);
                                    if (f.isFile()) info.put("file_size_bytes", f.length());
                                }
                            }
                            MediaPlayer.TrackInfo[] tracks = nativePlayer.getTrackInfo();
                            int vSel =
                                    nativePlayer.getSelectedTrack(
                                            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO);
                            int aSel =
                                    nativePlayer.getSelectedTrack(
                                            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                            MediaPlayer.TrackInfo vTrack =
                                    (tracks != null && vSel >= 0 && vSel < tracks.length)
                                            ? tracks[vSel]
                                            : null;
                            MediaPlayer.TrackInfo aTrack =
                                    (tracks != null && aSel >= 0 && aSel < tracks.length)
                                            ? tracks[aSel]
                                            : null;
                            if (tracks != null) {
                                for (MediaPlayer.TrackInfo t : tracks) {
                                    if (t == null) continue;
                                    if (vTrack == null
                                            && t.getTrackType()
                                                    == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                                        vTrack = t;
                                    if (aTrack == null
                                            && t.getTrackType()
                                                    == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                                        aTrack = t;
                                }
                            }
                            if (vTrack != null && vTrack.getFormat() != null) {
                                MediaFormat vf = vTrack.getFormat();
                                String vm = vf.getString(MediaFormat.KEY_MIME);
                                if (vm != null) info.put("video_mime", vm);
                                try {
                                    if (vf.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                                        info.put(
                                                "frame_rate",
                                                vf.getInteger(MediaFormat.KEY_FRAME_RATE));
                                    }
                                } catch (Throwable ignored) {
                                    try {
                                        info.put(
                                                "frame_rate",
                                                vf.getFloat(MediaFormat.KEY_FRAME_RATE));
                                    } catch (Throwable ignored2) {
                                    }
                                }
                                try {
                                    if (vf.containsKey(MediaFormat.KEY_BIT_RATE)) {
                                        info.put(
                                                "video_bitrate",
                                                vf.getInteger(MediaFormat.KEY_BIT_RATE));
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (android.os.Build.VERSION.SDK_INT >= 24) {
                                    try {
                                        if (vf.containsKey(MediaFormat.KEY_COLOR_STANDARD))
                                            info.put(
                                                    "color_space",
                                                    vf.getInteger(MediaFormat.KEY_COLOR_STANDARD));
                                        if (vf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                            int tr = vf.getInteger(MediaFormat.KEY_COLOR_TRANSFER);
                                            info.put("color_transfer", tr);
                                            info.put(
                                                    "hdr",
                                                    tr == MediaFormat.COLOR_TRANSFER_ST2084
                                                            || tr == MediaFormat.COLOR_TRANSFER_HLG);
                                        }
                                        if (vf.containsKey(MediaFormat.KEY_COLOR_RANGE))
                                            info.put(
                                                    "color_range",
                                                    vf.getInteger(MediaFormat.KEY_COLOR_RANGE));
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            if (aTrack != null && aTrack.getFormat() != null) {
                                MediaFormat af = aTrack.getFormat();
                                String am = af.getString(MediaFormat.KEY_MIME);
                                if (am != null) info.put("audio_mime", am);
                                try {
                                    if (af.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                                        info.put(
                                                "channels",
                                                af.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                                    if (af.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                                        info.put(
                                                "sample_rate",
                                                af.getInteger(MediaFormat.KEY_SAMPLE_RATE));
                                    if (af.containsKey(MediaFormat.KEY_BIT_RATE))
                                        info.put(
                                                "audio_bitrate",
                                                af.getInteger(MediaFormat.KEY_BIT_RATE));
                                } catch (Throwable ignored) {
                                }
                                if (aTrack.getLanguage() != null) {
                                    info.put("audio_language", aTrack.getLanguage());
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return info;
                });
    }

    @Override
    public void setSpeed(float value) {
        onMain(
                () -> {
                    check();
                    if (value < .25f || value > 3) throw new IllegalArgumentException("不支持的播放速度");
                    if (prepared) {
                        boolean wasPlaying = nativePlayer.isPlaying();
                        nativePlayer.setPlaybackParams(new PlaybackParams().setSpeed(value));
                        if (!wasPlaying && nativePlayer.isPlaying()) nativePlayer.pause();
                    }
                    speed = value;
                    return null;
                });
    }

    @Override
    public float getSpeed() {
        return onMain(() -> speed);
    }

    @Override
    public void setRepeatOne(boolean repeat) {
        onMain(
                () -> {
                    check();
                    nativePlayer.setLooping(repeat);
                    return null;
                });
    }

    /** Pure-JVM helper hiding replaced AI subtitle indices so MediaPlayer never shows dupes. */
    static List<Integer> filterVisibleTrackIndices(
            List<Integer> rawIndices, Set<Integer> replacedIndices) {
        List<Integer> out = new ArrayList<>();
        if (rawIndices == null) return out;
        for (Integer idx : rawIndices) {
            if (idx != null && (replacedIndices == null || !replacedIndices.contains(idx))) {
                out.add(idx);
            }
        }
        return out;
    }

    private List<Integer> tracks(int type) {
        List<Integer> matching = new ArrayList<>();
        if (!prepared) return matching;
        MediaPlayer.TrackInfo[] info = nativePlayer.getTrackInfo();
        for (int i = 0; i < info.length; i++) {
            int nativeType = info[i].getTrackType();
            if (type == 1 && nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                matching.add(i);
            else if (type == 3
                    && (nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT
                            || nativeType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE)
                    && textMime(mime(info[i]))) matching.add(i);
        }
        return type == 3 ? filterVisibleTrackIndices(matching, replacedExternalTracks) : matching;
    }

    private static String mime(MediaPlayer.TrackInfo track) {
        try {
            MediaFormat format = track.getFormat();
            return format == null ? "" : format.getString(MediaFormat.KEY_MIME);
        } catch (Exception unavailable) {
            return "";
        }
    }

    private static boolean textMime(String mime) {
        return mime != null
                && (mime.startsWith("text/")
                        || mime.equals("application/x-subrip")
                        || mime.equals("application/ttml+xml")
                        || mime.equals("application/x-quicktime-tx3g"));
    }

    @Override
    public List<String> trackLabels(int type) {
        return onMain(
                () -> {
                    check();
                    List<String> labels = new ArrayList<>();
                    MediaPlayer.TrackInfo[] info =
                            prepared ? nativePlayer.getTrackInfo() : new MediaPlayer.TrackInfo[0];
                    for (int index : tracks(type)) {
                        MediaPlayer.TrackInfo track = info[index];
                        String language = track.getLanguage();
                        if (language == null || language.equals("und"))
                            language = type == 1 ? "音轨" : "字幕";
                        String label = language + " " + (labels.size() + 1);
                        if (externalTracks.contains(index)) {
                            String custom = externalTrackLabels.get(index);
                            label =
                                    custom != null && !custom.trim().isEmpty()
                                            ? custom.trim()
                                            : ("外挂SRT · " + language);
                        }
                        int selected = nativePlayer.getSelectedTrack(track.getTrackType());
                        labels.add((selected == index ? "✓ " : "") + label);
                    }
                    return labels;
                });
    }

    @Override
    public void selectTrack(int type, int index) {
        if (type == 3) {
            subtitleMountGen.incrementAndGet();
        }
        onMain(
                () -> {
                    check();
                    List<Integer> matching = tracks(type);
                    if (index == -2 && type == 3) {
                        for (int nativeType :
                                new int[] {
                                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,
                                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                                }) {
                            int selected = nativePlayer.getSelectedTrack(nativeType);
                            if (selected >= 0) nativePlayer.deselectTrack(selected);
                        }
                        caption("");
                        return null;
                    }
                    int chosen = index == -1 ? 0 : index;
                    if (chosen < 0 || chosen >= matching.size()) return null;
                    nativePlayer.selectTrack(matching.get(chosen));
                    return null;
                });
    }

    private final java.util.concurrent.atomic.AtomicLong subtitleMountGen =
            new java.util.concurrent.atomic.AtomicLong(0L);

    @Override
    public void cancelPendingSubtitleMount() {
        subtitleMountGen.incrementAndGet();
    }

    @Override
    public boolean isAppGeneratedAiSubtitleTrack(int trackIndex) {
        if (trackIndex < 0) return false;
        return onMain(
                () -> {
                    if (released || !prepared || activeAiTrackIndex < 0) return false;
                    List<Integer> matching = tracks(3);
                    if (trackIndex >= matching.size()) return false;
                    return matching.get(trackIndex) == activeAiTrackIndex;
                });
    }

    @Override
    public void addExternalSubtitle(Uri uri, String name, String declaredMime) {
        AiSubtitleTranslator.cancelActiveTranslation();
        addExternalSubtitleInternal(uri, name, declaredMime, false, null);
    }

    @Override
    public boolean upsertAiGeneratedSubtitle(
            Uri uri,
            String name,
            String declaredMime,
            boolean reloadMediaSource,
            Runnable onMounted) {
        return upsertExternalSubtitleInternal(
                uri, name, declaredMime, reloadMediaSource, onMounted, true);
    }

    @Override
    public boolean upsertExternalSubtitle(
            Uri uri,
            String name,
            String declaredMime,
            boolean reloadMediaSource,
            Runnable onMounted) {
        AiSubtitleTranslator.cancelActiveTranslation();
        return upsertExternalSubtitleInternal(
                uri, name, declaredMime, reloadMediaSource, onMounted, false);
    }

    private boolean upsertExternalSubtitleInternal(
            Uri uri,
            String name,
            String declaredMime,
            boolean reloadMediaSource,
            Runnable onMounted,
            boolean appGeneratedAi) {
        if (!reloadMediaSource) {
            // Progressive non-final updates render smoothly via SubtitleOverlayView without
            // bloating MediaPlayer's append-only timed-text track table or interrupting playback.
            onMain(
                    () -> {
                        check();
                        if (prepared) {
                            for (int nativeType :
                                    new int[] {
                                        MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,
                                        MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                                    }) {
                                int selected = nativePlayer.getSelectedTrack(nativeType);
                                if (selected >= 0) nativePlayer.deselectTrack(selected);
                            }
                            caption("");
                        }
                        return null;
                    });
            return false;
        }
        addExternalSubtitleInternal(uri, name, declaredMime, appGeneratedAi, onMounted);
        // Async load: keep live SubtitleOverlayView active until onMounted fires after
        // addTimedTextSource + selectTrack succeed on the main thread.
        return false;
    }

    private void addExternalSubtitleInternal(
            Uri uri,
            String name,
            String declaredMime,
            boolean replacePriorAiTrack,
            Runnable onMounted) {
        String type = MediaOptions.subtitleMime(uri.toString(), declaredMime);
        if (!"application/x-subrip".equals(type))
            throw new IllegalArgumentException("系统播放器仅支持外挂SRT字幕；请选择Media3播放其他字幕格式");
        onMain(
                () -> {
                    check();
                    if (!prepared) throw new IllegalStateException("请等待视频开始播放");
                    return null;
                });
        final String safeName = name == null ? "" : name.trim();
        final long mountTicket = subtitleMountGen.incrementAndGet();
        SUBTITLE_EXECUTOR.execute(
                () -> {
                    File file = null;
                    boolean posted = false;
                    try {
                        file =
                                File.createTempFile(
                                        "movie-subtitle-", ".srt", context.getCacheDir());
                        try (InputStream in = subtitleInput(uri);
                                OutputStream out = new FileOutputStream(file)) {
                            byte[] buffer = new byte[8192];
                            int total = 0, n;
                            while ((n = in.read(buffer)) != -1) {
                                if (released || subtitleMountGen.get() != mountTicket)
                                    throw new InterruptedIOException("Subtitle load cancelled");
                                total += n;
                                if (total > 9 * 1024 * 1024) throw new IOException("字幕文件超过9MiB");
                                out.write(buffer, 0, n);
                            }
                        }
                        final File ready = file;
                        posted =
                                main.post(
                                        () -> {
                                            if (released
                                                    || !prepared
                                                    || subtitleMountGen.get() != mountTicket) {
                                                ready.delete();
                                                return;
                                            }
                                            try {
                                                if (replacePriorAiTrack && activeAiTrackIndex >= 0) {
                                                    replacedExternalTracks.add(activeAiTrackIndex);
                                                    try {
                                                        nativePlayer.deselectTrack(
                                                                activeAiTrackIndex);
                                                    } catch (Exception ignored) {
                                                    }
                                                }
                                                int before = nativePlayer.getTrackInfo().length;
                                                nativePlayer.addTimedTextSource(
                                                        ready.getAbsolutePath(),
                                                        MediaPlayer.MEDIA_MIMETYPE_TEXT_SUBRIP);
                                                captionFiles.add(ready);
                                                MediaPlayer.TrackInfo[] tracks =
                                                        nativePlayer.getTrackInfo();
                                                boolean selectedNew = false;
                                                for (int i = before; i < tracks.length; i++)
                                                    if (tracks[i].getTrackType()
                                                            == MediaPlayer.TrackInfo
                                                                    .MEDIA_TRACK_TYPE_TIMEDTEXT) {
                                                        externalTracks.add(i);
                                                        if (!safeName.isEmpty()) {
                                                            externalTrackLabels.put(i, safeName);
                                                        }
                                                        if (replacePriorAiTrack) {
                                                            activeAiTrackIndex = i;
                                                        }
                                                        nativePlayer.selectTrack(i);
                                                        selectedNew = true;
                                                        break;
                                                    }
                                                if (selectedNew && onMounted != null) {
                                                    onMounted.run();
                                                }
                                            } catch (Exception unsupported) {
                                                ready.delete();
                                                lastError =
                                                        "外挂SRT字幕加载失败："
                                                                + unsupported
                                                                        .getClass()
                                                                        .getSimpleName();
                                                AppLog.w(
                                                        "SystemPlayer",
                                                        "addTimedTextSource failed",
                                                        unsupported);
                                            }
                                        });
                    } catch (Exception error) {
                        lastError = "外挂SRT字幕读取失败：" + error.getClass().getSimpleName();
                        AppLog.w("SystemPlayer", "subtitle load failed", error);
                    } finally {
                        if (!posted && file != null) file.delete();
                    }
                });
    }

    private static final java.util.concurrent.ThreadPoolExecutor SUBTITLE_EXECUTOR =
            createBoundedDaemonPool("system-subtitle-load", 2);
    private static final java.util.concurrent.ThreadPoolExecutor RELEASE_EXECUTOR =
            createBoundedDaemonPool("sys-player-release", 2);

    private static java.util.concurrent.ThreadPoolExecutor createBoundedDaemonPool(
            final String name, int maxThreads) {
        java.util.concurrent.ThreadPoolExecutor exec =
                new java.util.concurrent.ThreadPoolExecutor(
                        maxThreads,
                        maxThreads,
                        30L,
                        TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private InputStream subtitleInput(Uri uri) throws IOException {
        String scheme = uri.getScheme();
        if ("content".equalsIgnoreCase(scheme) || "file".equalsIgnoreCase(scheme)) {
            InputStream in = context.getContentResolver().openInputStream(uri);
            if (in == null) throw new FileNotFoundException("字幕文件无法读取");
            return in;
        }
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
            throw new IOException("字幕地址不受支持");
        URL next = new URL(uri.toString());
        Map<String, String> request = new LinkedHashMap<>();
        for (Map.Entry<String, String> item : headers.entrySet())
            if (item.getKey().equalsIgnoreCase("User-Agent")
                    || item.getKey().equalsIgnoreCase("Referer")
                    || (mediaUri != null && Objects.equals(mediaUri.getHost(), uri.getHost())))
                request.put(item.getKey(), item.getValue());
        for (int i = 0; i < 6; i++) {
            HttpURLConnection connection = ProxyAddress.openHttpConnection(next);
            boolean handedOff = false;
            try {
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setInstanceFollowRedirects(false);
                for (Map.Entry<String, String> item : request.entrySet())
                    connection.setRequestProperty(item.getKey(), item.getValue());
                int code = connection.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) {
                        throw new IOException("字幕重定向缺少地址");
                    }
                    URL redirected = new URL(next, location);
                    if (!redirected.getProtocol().equals("http")
                            && !redirected.getProtocol().equals("https")) {
                        throw new IOException("字幕重定向协议不受支持");
                    }
                    if (!next.getHost().equalsIgnoreCase(redirected.getHost())) {
                        for (Iterator<String> it = request.keySet().iterator(); it.hasNext(); ) {
                            String key = it.next();
                            if (key.equalsIgnoreCase("Cookie")
                                    || key.equalsIgnoreCase("Authorization")) {
                                it.remove();
                            }
                        }
                    }
                    next = redirected;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("字幕返回HTTP " + code);
                }
                InputStream in = connection.getInputStream();
                handedOff = true;
                return new FilterInputStream(in) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            connection.disconnect();
                        }
                    }
                };
            } finally {
                if (!handedOff) {
                    connection.disconnect();
                }
            }
        }
        throw new IOException("字幕重定向次数过多");
    }

    private static String plainCaption(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.replace("\r", "").split("\n")) {
            String value = line.trim();
            if (value.isEmpty()
                    || value.equals("WEBVTT")
                    || value.matches("\\d+")
                    || value.contains("-->")
                    || value.startsWith("X-TIMESTAMP-MAP")) continue;
            if (out.length() > 0) out.append('\n');
            out.append(value.replaceAll("<[^>]+>", ""));
        }
        return out.toString();
    }

    private void caption(CharSequence text) {
        captionVersion++;
        if (subtitleListener != null) subtitleListener.text(text == null ? "" : text);
        if (cueListener != null) {
            List<Cue> cues =
                    text == null || text.length() == 0
                            ? Collections.emptyList()
                            : Collections.singletonList(new Cue.Builder().setText(text).build());
            cueListener.cues(new CueGroup(cues, 0));
        }
    }

    @Override
    public List<String> mediaBadges() {
        return onMain(
                () -> {
                    List<String> out = new ArrayList<>(4);
                    if (released) return out;
                    int longEdge = Math.max(width, height);
                    String tier =
                            longEdge >= 3800
                                    ? "4K"
                                    : longEdge >= 2500
                                            ? "2K"
                                            : longEdge >= 1900
                                                    ? "1080P"
                                                    : longEdge >= 1200
                                                            ? "720P"
                                                            : (width > 0 && height > 0
                                                                    ? height + "P"
                                                                    : "");
                    if (!tier.isEmpty()) out.add(tier);
                    String vTag = detectVideoRangeOrCodecLabel();
                    if (!vTag.isEmpty()) out.add(vTag);
                    String aTag = detectAudioLabel();
                    if (!aTag.isEmpty()) out.add(aTag);
                    out.add("系统播放");
                    return out;
                });
    }

    @Override
    public void release() {
        onMain(
                () -> {
                    if (released) return null;
                    released = true;
                    prepared = false;
                    final MediaPlayer doomed = nativePlayer;
                    final List<File> doomedCaptions = new ArrayList<>(captionFiles);
                    captionFiles.clear();
                    if (audio != null && focusHeld) audio.abandonAudioFocus(focusChange);
                    focusHeld = false;
                    caption("");
                    if (doomed != null) {
                        try {
                            doomed.setOnPreparedListener(null);
                            doomed.setOnCompletionListener(null);
                            doomed.setOnErrorListener(null);
                            doomed.setOnVideoSizeChangedListener(null);
                            doomed.setOnSeekCompleteListener(null);
                            doomed.setOnTimedTextListener(null);
                            doomed.setSurface(null);
                        } catch (Throwable ignored) {
                        }
                        // Issue #291: Offload blocking MediaPlayer.release() binder IPC off main
                        // thread so mediaserver stalls cannot trigger a 5s Input Dispatching ANR.
                        RELEASE_EXECUTOR.execute(
                                () -> {
                                    try {
                                        doomed.release();
                                    } catch (Throwable ignored) {
                                    }
                                    for (File file : doomedCaptions) {
                                        try {
                                            file.delete();
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                });
                    }
                    return null;
                });
    }

    private void check() {
        if (released) throw new IllegalStateException("Player released");
    }

    private <T> T onMain(Callable<T> work) {
        if (Looper.myLooper() == Looper.getMainLooper())
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        FutureTask<T> job = new FutureTask<>(work);
        if (!main.post(job)) throw new IllegalStateException("Main looper unavailable");
        try {
            return job.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Player call interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException(cause);
        } catch (TimeoutException e) {
            job.cancel(false);
            throw new IllegalStateException("Player UI thread timed out", e);
        }
    }
}
