// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <math.h>
#include <android/log.h>

#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/dict.h>
#include <libavutil/display.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/pixfmt.h>
#include <libswscale/swscale.h>

#define LOG_TAG "MarcoPreviewFFmpeg"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

#define EXPECTED_AVFORMAT_MAJOR 61
#define EXPECTED_AVCODEC_MAJOR 61
#define EXPECTED_AVUTIL_MAJOR 59
#define EXPECTED_SWSCALE_MAJOR 8

#define IO_BUFFER_SIZE (64 * 1024)
#define MAX_MEMORY_INPUT_BYTES (4 * 1024 * 1024)
#define MAX_SEEK_TOTAL_PACKETS 240
#define MAX_SEEK_VIDEO_PACKETS 30
#define MAX_MEM_TOTAL_PACKETS 420
#define MAX_MEM_VIDEO_PACKETS 48
#define DECODE_DEADLINE_MS 3200LL

#define MAX_EBML_PATCHES 8

typedef struct EbmlPatch {
    int64_t offset;
    uint8_t bytes[9];
    int len;
} EbmlPatch;

typedef struct PreviewSession {
    JavaVM *jvm;
    jobject callback_ref;
    jmethodID read_at_mid;
    jmethodID cancelled_mid;
    jbyteArray scratch_buf;
    int scratch_cap;

    int64_t pos;
    int64_t file_size;
    int64_t deadline_ms;
    int cancelled_flag;
    int io_error_seen;
    int first_seek_done;
    int open_reads;
    int64_t open_bytes;
    int64_t open_max_pos;
    int patch_count;
    EbmlPatch patches[MAX_EBML_PATCHES];

    AVFormatContext *fmt;
    AVIOContext *avio;
    int video_stream_idx;
    AVCodecContext *codec_ctx;
    AVFrame *frame;
    AVPacket *pkt;
    struct SwsContext *sws;
    int rotation_deg;
} PreviewSession;

typedef struct MemoryReader {
    const uint8_t *data;
    int64_t size;
    int64_t pos;
    JavaVM *jvm;
    jobject cancel_ref;
    jmethodID cancelled_mid;
    int64_t deadline_ms;
    int cancelled_flag;
} MemoryReader;

static int64_t monotonic_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec * 1000LL + (int64_t)(ts.tv_nsec / 1000000L);
}

static JNIEnv *current_env(JavaVM *jvm) {
    if (!jvm) return NULL;
    JNIEnv *env = NULL;
    if ((*jvm)->GetEnv(jvm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        return NULL;
    }
    return env;
}

static int check_mem_cancelled(MemoryReader *m) {
    if (!m) return 1;
    if (m->cancelled_flag) return 1;
    if (m->deadline_ms > 0 && monotonic_ms() > m->deadline_ms) {
        m->cancelled_flag = 1;
        return 1;
    }
    if (m->jvm && m->cancel_ref && m->cancelled_mid) {
        JNIEnv *env = current_env(m->jvm);
        if (env) {
            jboolean c = (*env)->CallBooleanMethod(env, m->cancel_ref, m->cancelled_mid);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                m->cancelled_flag = 1;
                return 1;
            }
            if (c) {
                m->cancelled_flag = 1;
                return 1;
            }
        }
    }
    return 0;
}

static int mem_interrupt_cb(void *opaque) {
    return check_mem_cancelled((MemoryReader *)opaque);
}

static int check_cancelled(PreviewSession *s) {
    if (!s) return 1;
    if (s->cancelled_flag) return 1;
    if (s->deadline_ms > 0 && monotonic_ms() > s->deadline_ms) {
        s->cancelled_flag = 1;
        return 1;
    }
    JNIEnv *env = current_env(s->jvm);
    if (!env || !s->callback_ref || !s->cancelled_mid) return 0;
    jboolean c = (*env)->CallBooleanMethod(env, s->callback_ref, s->cancelled_mid);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        s->cancelled_flag = 1;
        return 1;
    }
    if (c) {
        s->cancelled_flag = 1;
        return 1;
    }
    return 0;
}

static int interrupt_cb(void *opaque) {
    return check_cancelled((PreviewSession *)opaque);
}

static int session_read_packet(void *opaque, uint8_t *buf, int buf_size) {
    PreviewSession *s = (PreviewSession *)opaque;
    if (!s || !buf || buf_size <= 0) return AVERROR(EINVAL);
    if (check_cancelled(s)) return AVERROR_EXIT;
    if (s->file_size > 0 && s->pos >= s->file_size) return AVERROR_EOF;

    JNIEnv *env = current_env(s->jvm);
    if (!env || !s->callback_ref || !s->read_at_mid || !s->scratch_buf) {
        return AVERROR(EIO);
    }

    int to_read = buf_size;
    if (to_read > s->scratch_cap) to_read = s->scratch_cap;
    if (s->file_size > 0 && s->pos + to_read > s->file_size) {
        int64_t rem = s->file_size - s->pos;
        if (rem <= 0) return AVERROR_EOF;
        to_read = (int)rem;
    }

    jint n = (*env)->CallIntMethod(
        env, s->callback_ref, s->read_at_mid, (jlong)s->pos, s->scratch_buf, (jint)to_read);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        s->io_error_seen = 1;
        return AVERROR(EIO);
    }
    if (n == 0) return AVERROR_EOF;
    if (n < 0) {
        if (!check_cancelled(s)) {
            s->io_error_seen = 1;
        }
        return s->cancelled_flag ? AVERROR_EXIT : AVERROR(EIO);
    }
    if (n > to_read) n = to_read;

    (*env)->GetByteArrayRegion(env, s->scratch_buf, 0, n, (jbyte *)buf);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        s->io_error_seen = 1;
        return AVERROR(EIO);
    }
    int64_t read_start = s->pos;
    int64_t read_end = read_start + n;
    for (int i = 0; i < s->patch_count; i++) {
        const EbmlPatch *p = &s->patches[i];
        int64_t p_end = p->offset + p->len;
        if (p->offset < read_end && p_end > read_start) {
            int64_t ov_start = p->offset > read_start ? p->offset : read_start;
            int64_t ov_end = p_end < read_end ? p_end : read_end;
            for (int64_t cur = ov_start; cur < ov_end; cur++) {
                buf[cur - read_start] = p->bytes[cur - p->offset];
            }
        }
    }
    s->pos += n;
    if (!s->first_seek_done) {
        s->open_reads++;
        s->open_bytes += n;
        if (s->pos > s->open_max_pos) s->open_max_pos = s->pos;
    }
    return (int)n;
}

static int raw_read_exact(PreviewSession *s, int64_t offset, uint8_t *dst, int count) {
    if (!s || !dst || count <= 0) return 0;
    if (s->file_size > 0 && offset + count > s->file_size) return 0;
    s->pos = offset;
    int got = 0;
    while (got < count) {
        int r = session_read_packet(s, dst + got, count - got);
        if (r <= 0) return 0;
        got += r;
    }
    return 1;
}

static int parse_ebml_vint(const uint8_t *buf, int avail, int strip_marker, uint64_t *val_out, int *len_out) {
    if (avail <= 0) return 0;
    uint8_t first = buf[0];
    if (first == 0) return 0;
    int len = 1;
    uint8_t mask = 0x80;
    while (len <= 8 && (first & mask) == 0) {
        mask >>= 1;
        len++;
    }
    if (len > 8 || len > avail) return 0;
    uint64_t val = strip_marker ? (uint64_t)(first & (mask - 1)) : (uint64_t)first;
    for (int i = 1; i < len; i++) {
        val = (val << 8) | buf[i];
    }
    *val_out = val;
    *len_out = len;
    return 1;
}

static void add_ebml_patch(PreviewSession *s, int64_t offset, const uint8_t *bytes, int len) {
    if (!s || len <= 0 || len > 9 || s->patch_count >= MAX_EBML_PATCHES) return;
    for (int i = 0; i < s->patch_count; i++) {
        if (s->patches[i].offset == offset) return;
    }
    EbmlPatch *p = &s->patches[s->patch_count++];
    p->offset = offset;
    p->len = len;
    memcpy(p->bytes, bytes, (size_t)len);
}

static void scan_mkv_seekhead_skip_attachments(PreviewSession *s, int64_t body_off, uint64_t body_size) {
    if (body_size == 0 || body_size > 16384) return;
    uint8_t *buf = (uint8_t *)malloc((size_t)body_size);
    if (!buf) return;
    if (!raw_read_exact(s, body_off, buf, (int)body_size)) {
        free(buf);
        return;
    }
    int pos = 0;
    int total = (int)body_size;
    while (pos < total) {
        uint64_t id = 0, sz = 0;
        int id_len = 0, sz_len = 0;
        if (!parse_ebml_vint(buf + pos, total - pos, 0, &id, &id_len)) break;
        if (!parse_ebml_vint(buf + pos + id_len, total - pos - id_len, 1, &sz, &sz_len)) break;
        int elem_body = pos + id_len + sz_len;
        if (sz > (uint64_t)(total - elem_body)) break;
        if (id == 0x4DBB) {
            // Seek entry: look for SeekID (0x53AB) == 0x1941A469 (MATROSKA_ID_ATTACHMENTS).
            int sp = elem_body;
            int s_end = elem_body + (int)sz;
            while (sp < s_end) {
                uint64_t sid = 0, ssz = 0;
                int sid_len = 0, ssz_len = 0;
                if (!parse_ebml_vint(buf + sp, s_end - sp, 0, &sid, &sid_len)) break;
                if (!parse_ebml_vint(buf + sp + sid_len, s_end - sp - sid_len, 1, &ssz, &ssz_len)) break;
                int sbody = sp + sid_len + ssz_len;
                if (ssz > (uint64_t)(s_end - sbody)) break;
                if (sid == 0x53AB && ssz == 4) {
                    if (buf[sbody] == 0x19 && buf[sbody + 1] == 0x41
                        && buf[sbody + 2] == 0xA4 && buf[sbody + 3] == 0x69) {
                        // Rewrite SeekID to unknown 0xECECECEC so matroska_execute_seekhead skips
                        // downloading multi-megabyte embedded subtitle fonts.
                        const uint8_t noop_id[4] = {0xEC, 0xEC, 0xEC, 0xEC};
                        add_ebml_patch(s, body_off + sbody, noop_id, 4);
                        LOGI("mkv masked SeekHead Attachments entry at offset=%lld",
                             (long long)(body_off + sbody));
                    }
                }
                sp = sbody + (int)ssz;
            }
        }
        pos = elem_body + (int)sz;
    }
    free(buf);
}

/**
 * Lightweight RFC-8794 EBML pre-scan for Matroska (.mkv) streams: replaces inline Level-1
 * MATROSKA_ID_ATTACHMENTS (0x1941A469, e.g. 5-25 MB embedded subtitle .ttf fonts) with an
 * exact-length EBML_ID_VOID (0xEC) element and masks SeekHead references to Attachments.
 * Preserves every byte offset in the file bit-for-bit so Cues/SeekHead offsets stay valid.
 */
static void prescan_mkv_skip_attachments(PreviewSession *s) {
    uint8_t hdr[16];
    if (!raw_read_exact(s, 0, hdr, 12)) {
        s->pos = 0;
        return;
    }
    if (hdr[0] != 0x1A || hdr[1] != 0x45 || hdr[2] != 0xDF || hdr[3] != 0xA3) {
        s->pos = 0;
        return;
    }
    uint64_t ebml_sz = 0;
    int ebml_sz_len = 0;
    if (!parse_ebml_vint(hdr + 4, 8, 1, &ebml_sz, &ebml_sz_len) || ebml_sz > 65536) {
        s->pos = 0;
        return;
    }
    int64_t seg_off = 4 + ebml_sz_len + (int64_t)ebml_sz;
    if (!raw_read_exact(s, seg_off, hdr, 12)) {
        s->pos = 0;
        return;
    }
    if (hdr[0] != 0x18 || hdr[1] != 0x53 || hdr[2] != 0x80 || hdr[3] != 0x67) {
        s->pos = 0;
        return;
    }
    uint64_t seg_sz = 0;
    int seg_sz_len = 0;
    if (!parse_ebml_vint(hdr + 4, 8, 1, &seg_sz, &seg_sz_len)) {
        s->pos = 0;
        return;
    }
    int64_t cur = seg_off + 4 + seg_sz_len;
    // Walk up to 16 Level-1 elements before the first Cluster (0x1F43B675).
    for (int step = 0; step < 16 && !check_cancelled(s); step++) {
        if (s->file_size > 0 && cur + 12 > s->file_size) break;
        if (!raw_read_exact(s, cur, hdr, 12)) break;
        uint64_t id = 0, sz = 0;
        int id_len = 0, sz_len = 0;
        if (!parse_ebml_vint(hdr, 12, 0, &id, &id_len)) break;
        if (!parse_ebml_vint(hdr + id_len, 12 - id_len, 1, &sz, &sz_len)) break;
        if (id == 0x1F43B675) {
            // Reached first Cluster; all pre-media headers scanned.
            break;
        }
        uint64_t unknown_sentinel = ((uint64_t)1ULL << (7 * sz_len)) - 1ULL;
        if (sz == unknown_sentinel) break;
        int64_t body_off = cur + id_len + sz_len;
        if (id == 0x114D9B74 && sz <= 16384) {
            scan_mkv_seekhead_skip_attachments(s, body_off, sz);
        } else if (id == 0x1941A469 && id_len == 4 && sz_len >= 1 && sz_len <= 5 && sz > 4096) {
            int new_vint_len = 3 + sz_len; // 4..8 bytes; 1 + new_vint_len == 4 + sz_len
            uint8_t patch[9];
            patch[0] = 0xEC; // EBML_ID_VOID
            uint64_t encoded = ((uint64_t)1ULL << (7 * new_vint_len)) | sz;
            for (int b = new_vint_len; b >= 1; b--) {
                patch[b] = (uint8_t)(encoded & 0xFF);
                encoded >>= 8;
            }
            add_ebml_patch(s, cur, patch, 1 + new_vint_len);
            LOGI("mkv virtual-voided inline Attachments offset=%lld size=%lld",
                 (long long)cur, (long long)sz);
        }
        if (sz > (uint64_t)(1LL << 40)) break;
        cur = body_off + (int64_t)sz;
    }
    s->pos = 0;
    s->io_error_seen = 0;
}

static int64_t session_seek(void *opaque, int64_t offset, int whence) {
    PreviewSession *s = (PreviewSession *)opaque;
    if (!s) return AVERROR(EINVAL);
    if (whence == AVSEEK_SIZE) {
        return s->file_size > 0 ? s->file_size : AVERROR(ENOSYS);
    }
    if (check_cancelled(s)) return AVERROR_EXIT;

    int64_t next_pos;
    switch (whence & ~AVSEEK_FORCE) {
        case SEEK_SET:
            next_pos = offset;
            break;
        case SEEK_CUR:
            next_pos = s->pos + offset;
            break;
        case SEEK_END:
            if (s->file_size <= 0) return AVERROR(ENOSYS);
            next_pos = s->file_size + offset;
            break;
        default:
            return AVERROR(EINVAL);
    }
    if (next_pos < 0) return AVERROR(EINVAL);
    if (s->file_size > 0 && next_pos > s->file_size) next_pos = s->file_size;
    s->pos = next_pos;
    return s->pos;
}

static int mem_read_packet(void *opaque, uint8_t *buf, int buf_size) {
    MemoryReader *m = (MemoryReader *)opaque;
    if (!m || !buf || buf_size <= 0) return AVERROR(EINVAL);
    if (check_mem_cancelled(m)) return AVERROR_EXIT;
    if (m->pos >= m->size) return AVERROR_EOF;
    int64_t rem = m->size - m->pos;
    int n = rem < (int64_t)buf_size ? (int)rem : buf_size;
    memcpy(buf, m->data + m->pos, (size_t)n);
    m->pos += n;
    return n;
}

static int64_t mem_seek(void *opaque, int64_t offset, int whence) {
    MemoryReader *m = (MemoryReader *)opaque;
    if (!m) return AVERROR(EINVAL);
    if (whence == AVSEEK_SIZE) return m->size;
    int64_t next_pos;
    switch (whence & ~AVSEEK_FORCE) {
        case SEEK_SET:
            next_pos = offset;
            break;
        case SEEK_CUR:
            next_pos = m->pos + offset;
            break;
        case SEEK_END:
            next_pos = m->size + offset;
            break;
        default:
            return AVERROR(EINVAL);
    }
    if (next_pos < 0) return AVERROR(EINVAL);
    if (next_pos > m->size) next_pos = m->size;
    m->pos = next_pos;
    return m->pos;
}

static int pick_video_stream(const AVFormatContext *fmt) {
    if (!fmt || fmt->nb_streams == 0 || !fmt->streams) return -1;
    int fallback = -1;
    for (unsigned int i = 0; i < fmt->nb_streams; i++) {
        AVStream *st = fmt->streams[i];
        if (!st || !st->codecpar) continue;
        if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) continue;
        if ((st->disposition & AV_DISPOSITION_ATTACHED_PIC) != 0) continue;
        if (st->codecpar->codec_id != AV_CODEC_ID_NONE) {
            return (int)i;
        }
        if (fallback < 0) fallback = (int)i;
    }
    return fallback;
}

static int normalize_rotation(int deg) {
    int r = deg % 360;
    if (r < 0) r += 360;
    if (r >= 45 && r < 135) return 90;
    if (r >= 135 && r < 225) return 180;
    if (r >= 225 && r < 315) return 270;
    return 0;
}

static int extract_stream_rotation(const AVStream *st) {
    if (!st) return 0;
    if (st->codecpar && st->codecpar->coded_side_data && st->codecpar->nb_coded_side_data > 0) {
        const AVPacketSideData *sd = av_packet_side_data_get(
            st->codecpar->coded_side_data,
            st->codecpar->nb_coded_side_data,
            AV_PKT_DATA_DISPLAYMATRIX);
        if (sd && sd->data && sd->size >= (size_t)(9 * sizeof(int32_t))) {
            double rot = -av_display_rotation_get((const int32_t *)sd->data);
            if (!isnan(rot) && !isinf(rot)) {
                return normalize_rotation((int)llround(rot));
            }
        }
    }
    if (st->metadata) {
        AVDictionaryEntry *tag = av_dict_get(st->metadata, "rotate", NULL, 0);
        if (tag && tag->value) {
            return normalize_rotation(atoi(tag->value));
        }
    }
    return 0;
}

static const AVCodec *find_software_decoder(enum AVCodecID codec_id) {
    const AVCodec *codec = avcodec_find_decoder(codec_id);
    if (!codec) return NULL;
    if (codec->name && strstr(codec->name, "mediacodec") != NULL) {
        return NULL;
    }
    return codec;
}

static AVCodecContext *open_fast_software_decoder(const AVCodecParameters *par, int keyframe_only) {
    if (!par || par->codec_id == AV_CODEC_ID_NONE) return NULL;
    const AVCodec *codec = find_software_decoder(par->codec_id);
    if (!codec) return NULL;

    AVCodecContext *ctx = avcodec_alloc_context3(codec);
    if (!ctx) return NULL;
    if (avcodec_parameters_to_context(ctx, par) < 0) {
        avcodec_free_context(&ctx);
        return NULL;
    }
    // Pure CPU single-keyframe tuning:
    // - FF_THREAD_SLICE avoids multi-frame pipeline buffering latency (1 keyframe -> 1 output).
    // - Skipping loop filter & non-key frames accelerates 4K 10-bit HEVC thumbnail decode on ARMv7.
    ctx->thread_count = 2;
    ctx->thread_type = FF_THREAD_SLICE;
    ctx->flags2 |= AV_CODEC_FLAG2_FAST;
    ctx->skip_loop_filter = AVDISCARD_ALL;
    ctx->skip_frame = keyframe_only ? AVDISCARD_NONKEY : AVDISCARD_NONREF;
    ctx->skip_idct = keyframe_only ? AVDISCARD_NONKEY : AVDISCARD_NONREF;

    if (avcodec_open2(ctx, codec, NULL) < 0) {
        avcodec_free_context(&ctx);
        return NULL;
    }
    return ctx;
}

static void compute_target_dims(int src_w, int src_h, int max_w, int max_h, int *dst_w, int *dst_h) {
    if (src_w <= 0 || src_h <= 0 || max_w <= 0 || max_h <= 0) {
        *dst_w = max_w > 2 ? max_w : 2;
        *dst_h = max_h > 2 ? max_h : 2;
        return;
    }
    double scale_w = (double)max_w / (double)src_w;
    double scale_h = (double)max_h / (double)src_h;
    double scale = scale_w < scale_h ? scale_w : scale_h;
    if (scale > 1.0) scale = 1.0;
    int w = (int)llround((double)src_w * scale);
    int h = (int)llround((double)src_h * scale);
    if (w < 2) w = 2;
    if (h < 2) h = 2;
    if (w > max_w) w = max_w;
    if (h > max_h) h = max_h;
    // Keep even width for clean swscale SIMD alignment.
    if (w > 2 && (w & 1)) w &= ~1;
    *dst_w = w;
    *dst_h = h;
}

static enum AVPixelFormat sanitize_pix_fmt(enum AVPixelFormat fmt) {
    switch (fmt) {
        case AV_PIX_FMT_YUVJ420P:
            return AV_PIX_FMT_YUV420P;
        case AV_PIX_FMT_YUVJ422P:
            return AV_PIX_FMT_YUV422P;
        case AV_PIX_FMT_YUVJ444P:
            return AV_PIX_FMT_YUV444P;
        case AV_PIX_FMT_YUVJ440P:
            return AV_PIX_FMT_YUV440P;
        default:
            return fmt;
    }
}

static int scale_frame_to_rgb565(
    JNIEnv *env,
    struct SwsContext **sws_ptr,
    const AVFrame *frame,
    int max_w,
    int max_h,
    int rotation_deg,
    jintArray out_dims,
    jbyteArray out_rgb565) {
    if (!frame || frame->width <= 0 || frame->height <= 0) return 0;
    if (!out_dims || !out_rgb565) return -1;

    int dst_w = 0, dst_h = 0;
    compute_target_dims(frame->width, frame->height, max_w, max_h, &dst_w, &dst_h);
    int64_t required_bytes = (int64_t)dst_w * (int64_t)dst_h * 2LL;
    jsize out_cap = (*env)->GetArrayLength(env, out_rgb565);
    jsize dims_len = (*env)->GetArrayLength(env, out_dims);
    if (dims_len < 3 || required_bytes <= 0 || required_bytes > (int64_t)out_cap) {
        return -1;
    }

    enum AVPixelFormat src_fmt = sanitize_pix_fmt((enum AVPixelFormat)frame->format);
    if (src_fmt == AV_PIX_FMT_NONE) return -1;

    struct SwsContext *sws = sws_getCachedContext(
        sws_ptr ? *sws_ptr : NULL,
        frame->width,
        frame->height,
        src_fmt,
        dst_w,
        dst_h,
        AV_PIX_FMT_RGB565LE,
        SWS_FAST_BILINEAR,
        NULL,
        NULL,
        NULL);
    if (!sws) return -1;
    if (sws_ptr) *sws_ptr = sws;

    uint8_t *rgb_buf = (uint8_t *)malloc((size_t)required_bytes);
    if (!rgb_buf) return -1;

    uint8_t *dst_planes[4] = {rgb_buf, NULL, NULL, NULL};
    int dst_linesize[4] = {dst_w * 2, 0, 0, 0};

    int scaled_h = sws_scale(
        sws,
        (const uint8_t *const *)frame->data,
        frame->linesize,
        0,
        frame->height,
        dst_planes,
        dst_linesize);

    int ok = 0;
    if (scaled_h > 0) {
        (*env)->SetByteArrayRegion(env, out_rgb565, 0, (jsize)required_bytes, (const jbyte *)rgb_buf);
        jint dims[3] = {(jint)dst_w, (jint)dst_h, (jint)rotation_deg};
        (*env)->SetIntArrayRegion(env, out_dims, 0, 3, dims);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            ok = -1;
        } else {
            ok = 1;
        }
    }
    free(rgb_buf);
    if (!sws_ptr) sws_freeContext(sws);
    return ok;
}

static void destroy_session(JNIEnv *env, PreviewSession *s) {
    if (!s) return;
    if (s->sws) {
        sws_freeContext(s->sws);
        s->sws = NULL;
    }
    if (s->frame) {
        av_frame_free(&s->frame);
    }
    if (s->pkt) {
        av_packet_free(&s->pkt);
    }
    if (s->codec_ctx) {
        avcodec_free_context(&s->codec_ctx);
    }
    if (s->fmt) {
        avformat_close_input(&s->fmt);
    }
    if (s->avio) {
        av_freep(&s->avio->buffer);
        avio_context_free(&s->avio);
    }
    if (!env && s->jvm) {
        env = current_env(s->jvm);
    }
    if (env) {
        if (s->callback_ref) {
            (*env)->DeleteGlobalRef(env, s->callback_ref);
            s->callback_ref = NULL;
        }
        if (s->scratch_buf) {
            (*env)->DeleteGlobalRef(env, s->scratch_buf);
            s->scratch_buf = NULL;
        }
    }
    free(s);
}

JNIEXPORT jint JNICALL
Java_com_pilipala_marcomovie_TvFfmpegFrameExtractor_nativeAbiCheck(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    unsigned avf = avformat_version() >> 16;
    unsigned avc = avcodec_version() >> 16;
    unsigned avu = avutil_version() >> 16;
    unsigned sws = swscale_version() >> 16;
    if (avf != EXPECTED_AVFORMAT_MAJOR
        || avc != EXPECTED_AVCODEC_MAJOR
        || avu != EXPECTED_AVUTIL_MAJOR
        || sws != EXPECTED_SWSCALE_MAJOR) {
        LOGW("FFmpeg ABI mismatch: avf=%u avc=%u avu=%u sws=%u", avf, avc, avu, sws);
        return 0;
    }
    return 1;
}

JNIEXPORT jlong JNICALL
Java_com_pilipala_marcomovie_TvFfmpegFrameExtractor_nativeOpenSession(
    JNIEnv *env, jclass clazz, jobject callback, jlong file_size) {
    (void)clazz;
    if (!callback) return 0;

    PreviewSession *s = (PreviewSession *)calloc(1, sizeof(PreviewSession));
    if (!s) return 0;

    if ((*env)->GetJavaVM(env, &s->jvm) != JNI_OK) {
        free(s);
        return 0;
    }
    s->callback_ref = (*env)->NewGlobalRef(env, callback);
    jclass cb_cls = (*env)->GetObjectClass(env, callback);
    if (!s->callback_ref || !cb_cls) {
        destroy_session(env, s);
        return 0;
    }
    s->read_at_mid = (*env)->GetMethodID(env, cb_cls, "readAt", "(J[BI)I");
    s->cancelled_mid = (*env)->GetMethodID(env, cb_cls, "isCancelled", "()Z");
    (*env)->DeleteLocalRef(env, cb_cls);
    if (!s->read_at_mid || !s->cancelled_mid || (*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        destroy_session(env, s);
        return 0;
    }

    jbyteArray local_scratch = (*env)->NewByteArray(env, IO_BUFFER_SIZE);
    if (!local_scratch) {
        destroy_session(env, s);
        return 0;
    }
    s->scratch_buf = (jbyteArray)(*env)->NewGlobalRef(env, local_scratch);
    (*env)->DeleteLocalRef(env, local_scratch);
    if (!s->scratch_buf) {
        destroy_session(env, s);
        return 0;
    }
    s->scratch_cap = IO_BUFFER_SIZE;
    s->file_size = file_size > 0 ? (int64_t)file_size : -1;
    s->pos = 0;
    s->deadline_ms = monotonic_ms() + 14000LL;
    s->video_stream_idx = -1;

    prescan_mkv_skip_attachments(s);
    if (check_cancelled(s)) {
        destroy_session(env, s);
        return 0;
    }
    s->pos = 0;
    s->open_reads = 0;
    s->open_bytes = 0;
    s->open_max_pos = 0;

    uint8_t *io_buf = (uint8_t *)av_malloc(IO_BUFFER_SIZE);
    if (!io_buf) {
        destroy_session(env, s);
        return 0;
    }
    s->avio = avio_alloc_context(
        io_buf, IO_BUFFER_SIZE, 0, s, session_read_packet, NULL, session_seek);
    if (!s->avio) {
        av_free(io_buf);
        destroy_session(env, s);
        return 0;
    }
    s->avio->seekable = AVIO_SEEKABLE_NORMAL;

    s->fmt = avformat_alloc_context();
    if (!s->fmt) {
        destroy_session(env, s);
        return 0;
    }
    s->fmt->pb = s->avio;
    s->fmt->flags |= AVFMT_FLAG_CUSTOM_IO | AVFMT_FLAG_FAST_SEEK;
    s->fmt->probesize = 262144;
    s->fmt->max_analyze_duration = 500000;
    s->fmt->fps_probe_size = 0;
    s->fmt->interrupt_callback.callback = interrupt_cb;
    s->fmt->interrupt_callback.opaque = s;

    AVDictionary *opts = NULL;
    av_dict_set(&opts, "probesize", "262144", 0);
    av_dict_set(&opts, "analyzeduration", "500000", 0);
    av_dict_set(&opts, "fpsprobesize", "0", 0);

    int64_t t0 = monotonic_ms();
    int open_ret = avformat_open_input(&s->fmt, "", NULL, &opts);
    av_dict_free(&opts);
    if (open_ret < 0 || !s->fmt || check_cancelled(s)) {
        LOGW("open_input failed ret=%d cancel=%d ioerr=%d ms=%lld reads=%d bytes=%lld maxpos=%lld",
             open_ret, s->cancelled_flag, s->io_error_seen, (long long)(monotonic_ms() - t0),
             s->open_reads, (long long)s->open_bytes, (long long)s->open_max_pos);
        destroy_session(env, s);
        return 0;
    }

    int v_idx = pick_video_stream(s->fmt);
    int need_stream_info = 1;
    if (v_idx >= 0) {
        AVCodecParameters *par = s->fmt->streams[v_idx]->codecpar;
        if (par && par->codec_id != AV_CODEC_ID_NONE && par->width > 0 && par->height > 0) {
            need_stream_info = 0;
        }
    }
    if (need_stream_info) {
        int si_ret = avformat_find_stream_info(s->fmt, NULL);
        if (si_ret < 0 || check_cancelled(s)) {
            LOGW("find_stream_info failed ret=%d cancel=%d ioerr=%d ms=%lld",
                 si_ret, s->cancelled_flag, s->io_error_seen, (long long)(monotonic_ms() - t0));
            destroy_session(env, s);
            return 0;
        }
        v_idx = pick_video_stream(s->fmt);
    }
    if (v_idx < 0 || (unsigned int)v_idx >= s->fmt->nb_streams) {
        LOGW("no video stream nb=%u", s->fmt->nb_streams);
        destroy_session(env, s);
        return 0;
    }

    AVStream *vst = s->fmt->streams[v_idx];
    s->video_stream_idx = v_idx;
    s->rotation_deg = extract_stream_rotation(vst);
    s->codec_ctx = open_fast_software_decoder(vst->codecpar, 1);
    if (!s->codec_ctx) {
        LOGW("open_fast_software_decoder failed codec_id=%d", (int)vst->codecpar->codec_id);
        destroy_session(env, s);
        return 0;
    }
    s->frame = av_frame_alloc();
    s->pkt = av_packet_alloc();
    if (!s->frame || !s->pkt) {
        destroy_session(env, s);
        return 0;
    }
    int64_t t_seek0 = monotonic_ms();
    // Eagerly trigger deferred index parsing (such as MKV trailing Cues) during open/warmup so
    // an abort on a later scrub seek can never leave matroskadec with cues_parsing_deferred == 0
    // and an empty index.
    int64_t init_ts =
        (vst->start_time != AV_NOPTS_VALUE && vst->start_time > 0) ? vst->start_time : 0;
    int init_seek_ret = av_seek_frame(s->fmt, v_idx, init_ts, AVSEEK_FLAG_BACKWARD);
    if (init_seek_ret >= 0) {
        s->first_seek_done = 1;
    }
    if (check_cancelled(s) || s->io_error_seen) {
        LOGW("open init_seek aborted ret=%d cancel=%d ioerr=%d open_ms=%lld seek_ms=%lld pos=%lld",
             init_seek_ret, s->cancelled_flag, s->io_error_seen,
             (long long)(t_seek0 - t0), (long long)(monotonic_ms() - t_seek0), (long long)s->pos);
        destroy_session(env, s);
        return 0;
    }
    avcodec_flush_buffers(s->codec_ctx);
    s->deadline_ms = 0;
    LOGI("open OK fmt=%s codec=%s %dx%d need_si=%d idx=%d patches=%d reads=%d bytes=%lld open_ms=%lld seek_ms=%lld",
         s->fmt->iformat && s->fmt->iformat->name ? s->fmt->iformat->name : "?",
         s->codec_ctx->codec && s->codec_ctx->codec->name ? s->codec_ctx->codec->name : "?",
         vst->codecpar->width, vst->codecpar->height, need_stream_info,
         avformat_index_get_entries_count(vst), s->patch_count,
         s->open_reads, (long long)s->open_bytes,
         (long long)(t_seek0 - t0), (long long)(monotonic_ms() - t_seek0));
    return (jlong)(intptr_t)s;
}

static int decode_from_current_pos(
    PreviewSession *s, int keyframe_only, int max_total_pkts, int max_video_pkts) {
    s->codec_ctx->skip_frame = keyframe_only ? AVDISCARD_NONKEY : AVDISCARD_NONREF;
    s->codec_ctx->skip_idct = keyframe_only ? AVDISCARD_NONKEY : AVDISCARD_NONREF;

    int total_pkts = 0;
    int video_pkts = 0;
    int sent_key = 0;
    int pkts_after_key = 0;
    int non_key_streak = 0;
    int got_frame = 0;

    while (total_pkts < max_total_pkts && video_pkts < max_video_pkts && !check_cancelled(s)) {
        av_packet_unref(s->pkt);
        int r = av_read_frame(s->fmt, s->pkt);
        if (r < 0) break;
        total_pkts++;
        if (s->pkt->stream_index != s->video_stream_idx) {
            continue;
        }
        int is_key = (s->pkt->flags & AV_PKT_FLAG_KEY) != 0;
        if (keyframe_only && !sent_key && !is_key) {
            non_key_streak++;
            // Some streams omit AV_PKT_FLAG_KEY in container indices; stop skipping after 8 packets.
            if (non_key_streak <= 8) {
                continue;
            }
            s->codec_ctx->skip_frame = AVDISCARD_NONREF;
            s->codec_ctx->skip_idct = AVDISCARD_NONREF;
        }
        video_pkts++;
        if (is_key) sent_key = 1;

        int send_ret = avcodec_send_packet(s->codec_ctx, s->pkt);
        if (send_ret < 0 && send_ret != AVERROR(EAGAIN)) {
            continue;
        }
        int recv_ret = avcodec_receive_frame(s->codec_ctx, s->frame);
        if (recv_ret == 0 && s->frame->width > 0 && s->frame->height > 0) {
            got_frame = 1;
            break;
        }
        // In MKV/MP4 containers with out-of-band extradata (SPS/PPS/VPS), the first non-trivial
        // AV_PKT_FLAG_KEY packet is already a complete IDR frame; HEVC/H.264 B-pyramid reordering
        // only holds it in the DPB waiting for a drain. Break immediately after that keyframe so
        // we never read extra packets across another 512 KiB HTTP Range boundary just to flush it.
        if (sent_key) {
            pkts_after_key++;
            int has_extradata = s->codec_ctx->extradata_size > 0;
            if (keyframe_only
                && ((has_extradata && is_key && s->pkt->size >= 2048) || pkts_after_key >= 4)) {
                break;
            }
        }
    }
    av_packet_unref(s->pkt);

    if (!got_frame && video_pkts > 0 && !check_cancelled(s)) {
        if (avcodec_send_packet(s->codec_ctx, NULL) == 0) {
            while (!check_cancelled(s)) {
                int dr = avcodec_receive_frame(s->codec_ctx, s->frame);
                if (dr == 0 && s->frame->width > 0 && s->frame->height > 0) {
                    got_frame = 1;
                    break;
                }
                if (dr == AVERROR_EOF || dr == AVERROR(EAGAIN) || dr < 0) break;
            }
        }
        avcodec_flush_buffers(s->codec_ctx);
    }
    return got_frame;
}

JNIEXPORT jint JNICALL
Java_com_pilipala_marcomovie_TvFfmpegFrameExtractor_nativeDecodeFrame(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jlong target_us,
    jint max_w,
    jint max_h,
    jintArray out_dims,
    jbyteArray out_rgb565) {
    (void)clazz;
    PreviewSession *s = (PreviewSession *)(intptr_t)handle;
    if (!s || !s->fmt || !s->codec_ctx || !s->frame || !s->pkt) return -1;
    if (max_w <= 0 || max_h <= 0 || !out_dims || !out_rgb565) return -1;

    int64_t t0 = monotonic_ms();
    s->cancelled_flag = 0;
    s->io_error_seen = 0;
    s->deadline_ms = t0 + DECODE_DEADLINE_MS;
    if (check_cancelled(s)) return 0;

    if (s->avio) {
        s->avio->error = 0;
        s->avio->eof_reached = 0;
    }

    AVStream *vst = s->fmt->streams[s->video_stream_idx];
    int64_t seek_ts = 0;
    if (target_us > 0) {
        if (vst->time_base.num > 0 && vst->time_base.den > 0) {
            AVRational us_tb = {1, 1000000};
            seek_ts = av_rescale_q((int64_t)target_us, us_tb, vst->time_base);
            if (vst->start_time != AV_NOPTS_VALUE && vst->start_time > 0) {
                seek_ts += vst->start_time;
            }
        } else {
            seek_ts = (int64_t)target_us;
        }
    } else if (vst->start_time != AV_NOPTS_VALUE && vst->start_time > 0) {
        seek_ts = vst->start_time;
    }

    int seek_ret = av_seek_frame(s->fmt, s->video_stream_idx, seek_ts, AVSEEK_FLAG_BACKWARD);
    if (seek_ret < 0) {
        if (check_cancelled(s)) {
            s->deadline_ms = 0;
            return s->first_seek_done ? 0 : -4;
        }
        if (s->avio) {
            s->avio->error = 0;
            s->avio->eof_reached = 0;
        }
        int64_t global_ts = target_us > 0 ? (int64_t)target_us : 0;
        if (s->fmt->start_time != AV_NOPTS_VALUE && s->fmt->start_time > 0) {
            global_ts += s->fmt->start_time;
        }
        seek_ret = av_seek_frame(s->fmt, -1, global_ts, AVSEEK_FLAG_BACKWARD);
        if (seek_ret < 0) {
            LOGW("decode seek failed ret=%d target_ms=%lld cancel=%d ioerr=%d ms=%lld",
                 seek_ret, (long long)(target_us / 1000), s->cancelled_flag, s->io_error_seen,
                 (long long)(monotonic_ms() - t0));
            s->deadline_ms = 0;
            if (check_cancelled(s)) return s->first_seek_done ? 0 : -4;
            return -2;
        }
    }
    int64_t t_after_seek = monotonic_ms();
    s->first_seek_done = 1;
    avcodec_flush_buffers(s->codec_ctx);
    av_frame_unref(s->frame);

    int got_frame = decode_from_current_pos(s, 1, MAX_SEEK_TOTAL_PACKETS, MAX_SEEK_VIDEO_PACKETS);
    if (!got_frame && !check_cancelled(s) && !s->io_error_seen) {
        // Retry once with AVDISCARD_NONREF for open-GOP / recovery-point streams.
        if (s->avio) {
            s->avio->error = 0;
            s->avio->eof_reached = 0;
        }
        if (av_seek_frame(s->fmt, s->video_stream_idx, seek_ts, AVSEEK_FLAG_BACKWARD) >= 0) {
            avcodec_flush_buffers(s->codec_ctx);
            av_frame_unref(s->frame);
            got_frame = decode_from_current_pos(s, 0, MAX_SEEK_TOTAL_PACKETS, MAX_SEEK_VIDEO_PACKETS);
        }
    }
    if (!got_frame) {
        LOGW("decode miss target_ms=%lld cancel=%d ioerr=%d seek_ms=%lld dec_ms=%lld pos=%lld",
             (long long)(target_us / 1000), s->cancelled_flag, s->io_error_seen,
             (long long)(t_after_seek - t0), (long long)(monotonic_ms() - t_after_seek),
             (long long)s->pos);
        av_frame_unref(s->frame);
        s->deadline_ms = 0;
        if (check_cancelled(s)) return 0;
        return s->io_error_seen ? -2 : -3;
    }

    int64_t t_after_dec = monotonic_ms();
    int scaled = scale_frame_to_rgb565(
        env, &s->sws, s->frame, max_w, max_h, s->rotation_deg, out_dims, out_rgb565);
    LOGI("decode OK target_ms=%lld scaled=%d %dx%d fmt=%d seek_ms=%lld dec_ms=%lld sws_ms=%lld",
         (long long)(target_us / 1000), scaled, s->frame->width, s->frame->height, s->frame->format,
         (long long)(t_after_seek - t0), (long long)(t_after_dec - t_after_seek),
         (long long)(monotonic_ms() - t_after_dec));
    av_frame_unref(s->frame);
    s->deadline_ms = 0;
    return scaled;
}

JNIEXPORT void JNICALL
Java_com_pilipala_marcomovie_TvFfmpegFrameExtractor_nativeCloseSession(
    JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    PreviewSession *s = (PreviewSession *)(intptr_t)handle;
    destroy_session(env, s);
}

JNIEXPORT jint JNICALL
Java_com_pilipala_marcomovie_TvFfmpegFrameExtractor_nativeDecodeMemory(
    JNIEnv *env,
    jclass clazz,
    jbyteArray media_bytes,
    jint offset,
    jint length,
    jint max_w,
    jint max_h,
    jintArray out_dims,
    jbyteArray out_rgb565,
    jobject cancel_check) {
    (void)clazz;
    if (!media_bytes || !out_dims || !out_rgb565 || max_w <= 0 || max_h <= 0) return -1;
    jsize arr_len = (*env)->GetArrayLength(env, media_bytes);
    if (offset < 0 || length <= 0 || length > MAX_MEMORY_INPUT_BYTES || offset > arr_len - length) {
        return -1;
    }

    uint8_t *copy = (uint8_t *)malloc((size_t)length);
    if (!copy) return -1;
    (*env)->GetByteArrayRegion(env, media_bytes, offset, length, (jbyte *)copy);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        free(copy);
        return -1;
    }

    MemoryReader reader;
    memset(&reader, 0, sizeof(reader));
    reader.data = copy;
    reader.size = (int64_t)length;
    reader.deadline_ms = monotonic_ms() + DECODE_DEADLINE_MS;
    if (cancel_check && (*env)->GetJavaVM(env, &reader.jvm) == JNI_OK) {
        jclass cc_cls = (*env)->GetObjectClass(env, cancel_check);
        if (cc_cls) {
            reader.cancelled_mid = (*env)->GetMethodID(env, cc_cls, "isCancelled", "()Z");
            (*env)->DeleteLocalRef(env, cc_cls);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                reader.cancelled_mid = NULL;
            } else if (reader.cancelled_mid) {
                reader.cancel_ref = cancel_check;
            }
        }
    }

    AVFormatContext *fmt = NULL;
    AVIOContext *avio = NULL;
    AVCodecContext *codec_ctx = NULL;
    AVFrame *frame = NULL;
    AVPacket *pkt = NULL;
    int result = 0;

    if (check_mem_cancelled(&reader)) goto cleanup;

    uint8_t *io_buf = (uint8_t *)av_malloc(IO_BUFFER_SIZE);
    if (!io_buf) goto cleanup;
    avio = avio_alloc_context(io_buf, IO_BUFFER_SIZE, 0, &reader, mem_read_packet, NULL, mem_seek);
    if (!avio) {
        av_free(io_buf);
        goto cleanup;
    }
    avio->seekable = AVIO_SEEKABLE_NORMAL;

    fmt = avformat_alloc_context();
    if (!fmt) goto cleanup;
    fmt->pb = avio;
    fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    fmt->probesize = length < 524288 ? length : 524288;
    fmt->max_analyze_duration = 500000;
    fmt->fps_probe_size = 0;
    fmt->interrupt_callback.callback = mem_interrupt_cb;
    fmt->interrupt_callback.opaque = &reader;

    AVDictionary *opts = NULL;
    av_dict_set(&opts, "probesize", "524288", 0);
    av_dict_set(&opts, "analyzeduration", "500000", 0);
    int open_ret = avformat_open_input(&fmt, "", NULL, &opts);
    av_dict_free(&opts);
    if (open_ret < 0 || !fmt || check_mem_cancelled(&reader)) goto cleanup;

    if (avformat_find_stream_info(fmt, NULL) < 0 || check_mem_cancelled(&reader)) goto cleanup;
    int v_idx = pick_video_stream(fmt);
    if (v_idx < 0 || (unsigned int)v_idx >= fmt->nb_streams) goto cleanup;

    AVStream *vst = fmt->streams[v_idx];
    int rotation_deg = extract_stream_rotation(vst);
    codec_ctx = open_fast_software_decoder(vst->codecpar, 0);
    if (!codec_ctx) goto cleanup;
    frame = av_frame_alloc();
    pkt = av_packet_alloc();
    if (!frame || !pkt) goto cleanup;

    int total_pkts = 0;
    int video_pkts = 0;
    int got_frame = 0;
    while (total_pkts < MAX_MEM_TOTAL_PACKETS
           && video_pkts < MAX_MEM_VIDEO_PACKETS
           && !check_mem_cancelled(&reader)) {
        av_packet_unref(pkt);
        if (av_read_frame(fmt, pkt) < 0) break;
        total_pkts++;
        if (pkt->stream_index != v_idx) continue;
        video_pkts++;
        int sr = avcodec_send_packet(codec_ctx, pkt);
        if (sr < 0 && sr != AVERROR(EAGAIN)) continue;
        if (avcodec_receive_frame(codec_ctx, frame) == 0 && frame->width > 0 && frame->height > 0) {
            got_frame = 1;
            break;
        }
    }
    if (!got_frame && video_pkts > 0 && !check_mem_cancelled(&reader)) {
        if (avcodec_send_packet(codec_ctx, NULL) == 0) {
            while (!check_mem_cancelled(&reader)) {
                int dr = avcodec_receive_frame(codec_ctx, frame);
                if (dr == 0 && frame->width > 0 && frame->height > 0) {
                    got_frame = 1;
                    break;
                }
                if (dr == AVERROR_EOF || dr == AVERROR(EAGAIN) || dr < 0) break;
            }
        }
    }
    if (got_frame && !check_mem_cancelled(&reader)) {
        result = scale_frame_to_rgb565(
            env, NULL, frame, max_w, max_h, rotation_deg, out_dims, out_rgb565);
    }

cleanup:
    if (pkt) av_packet_free(&pkt);
    if (frame) av_frame_free(&frame);
    if (codec_ctx) avcodec_free_context(&codec_ctx);
    if (fmt) avformat_close_input(&fmt);
    if (avio) {
        av_freep(&avio->buffer);
        avio_context_free(&avio);
    }
    free(copy);
    return result;
}
