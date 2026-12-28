// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
#import "MMMpvNativeBridge.h"
#import <TargetConditionals.h>

#if defined(MARCO_HAS_MPV) && MARCO_HAS_MPV && TARGET_OS_IOS

#define GLES_SILENCE_DEPRECATION
#import <OpenGLES/EAGL.h>
#import <OpenGLES/ES3/gl.h>
#import <OpenGLES/ES3/glext.h>
#import <CoreVideo/CoreVideo.h>
#import <QuartzCore/QuartzCore.h>
#import <dlfcn.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#include "CLibmpv.h"

#ifndef GL_BGRA
#define GL_BGRA 0x80E1
#endif
#ifndef GL_RGBA16F
#define GL_RGBA16F 0x881A
#endif
#ifndef GL_HALF_FLOAT
#define GL_HALF_FLOAT 0x140B
#endif

// Quad-buffered IOSurface ring (1 OpenGL ES write slot + 1 latest DisplayLink-pending slot +
// up to 2 in-flight Metal GPU slots) with per-slot in-use tracking so high-FPS speed-up playback
// (e.g. 60FPS @ 1.5x-3.0x) never overwrites a CVPixelBuffer while Metal is sampling it.
static const int kMpvRingSlots = 4;
static int kMpvRenderQueueKey = 0;

static void *MMMpvGetGLProcAddress(void *ctx, const char *name) {
    (void)ctx;
    if (!name || name[0] == '\0') {
        return NULL;
    }
    void *sym = dlsym(RTLD_DEFAULT, name);
    if (sym) {
        return sym;
    }
    CFBundleRef glBundle = CFBundleGetBundleWithIdentifier(CFSTR("com.apple.opengles"));
    if (glBundle) {
        CFStringRef cfName = CFStringCreateWithCString(kCFAllocatorDefault, name, kCFStringEncodingUTF8);
        if (cfName) {
            sym = CFBundleGetFunctionPointerForName(glBundle, cfName);
            CFRelease(cfName);
            if (sym) {
                return sym;
            }
        }
    }
    return dlsym(RTLD_SELF, name);
}

struct MMDrawableSize {
    int width;
    int height;
};

static MMDrawableSize MMClampDrawableSize(CGSize size, int fallbackW, int fallbackH) {
    double rawW = (std::isfinite(size.width) && size.width > 0.0)
        ? static_cast<double>(size.width)
        : static_cast<double>(fallbackW > 0 ? fallbackW : 1280);
    double rawH = (std::isfinite(size.height) && size.height > 0.0)
        ? static_cast<double>(size.height)
        : static_cast<double>(fallbackH > 0 ? fallbackH : 720);
    double longest = (rawW > rawH) ? rawW : rawH;
    if (longest > 3840.0) {
        double ratio = std::fmin(1.0, 3840.0 / longest);
        rawW *= ratio;
        rawH *= ratio;
    }
    int clampedW = static_cast<int>(std::lround(rawW));
    int clampedH = static_cast<int>(std::lround(rawH));
    if (clampedW < 64) clampedW = 64;
    if (clampedW > 3840) clampedW = 3840;
    if (clampedH < 64) clampedH = 64;
    if (clampedH > 3840) clampedH = 3840;
    return { clampedW, clampedH };
}

static bool MMShouldSkipIntermediateRenderFrame(
    double nowSeconds,
    double lastRenderedSeconds,
    double nextVsyncTargetSeconds,
    double displayRefreshHz,
    double effectiveVideoFps,
    int consecutiveSkippedCount
) {
    if (!std::isfinite(nowSeconds)
        || !std::isfinite(displayRefreshHz) || displayRefreshHz < 30.0
        || !std::isfinite(effectiveVideoFps) || effectiveVideoFps <= (displayRefreshHz * 1.08)
        || lastRenderedSeconds <= 0.0
        || consecutiveSkippedCount >= 4)
    {
        return false;
    }

    const double vsyncInterval = 1.0 / displayRefreshHz;
    const double frameInterval = 1.0 / std::fmax(1.0, effectiveVideoFps);
    // Project candidate frame target time forward by (consecutiveSkippedCount + 1) * frameInterval
    // because skipped frames use BLOCK_FOR_TARGET_TIME = 0 and return immediately while
    // video-timing-offset delivers future frames early.
    const double estimatedTargetTime = std::fmax(
        nowSeconds,
        lastRenderedSeconds + static_cast<double>(consecutiveSkippedCount + 1) * frameInterval
    );
    if ((estimatedTargetTime - lastRenderedSeconds) >= (vsyncInterval * 1.05)) {
        return false;
    }

    if (std::isfinite(nextVsyncTargetSeconds)
        && nextVsyncTargetSeconds > (nowSeconds - vsyncInterval)
        && (nextVsyncTargetSeconds - nowSeconds) <= (vsyncInterval * 2.0))
    {
        const double leadSafetyMargin = std::fmin(0.002, vsyncInterval * 0.14);
        double targetVsync = nextVsyncTargetSeconds;
        int rolls = 0;
        while (targetVsync < (estimatedTargetTime + leadSafetyMargin) && rolls < 3) {
            targetVsync += vsyncInterval;
            rolls += 1;
        }
        return (estimatedTargetTime + frameInterval + leadSafetyMargin) <= targetVsync;
    }

    if (effectiveVideoFps >= (displayRefreshHz * 1.6)) {
        return (estimatedTargetTime - lastRenderedSeconds) < std::fmax(0.002, vsyncInterval - frameInterval * 0.5);
    }
    return false;
}

struct MMTargetPtsPacingDecision {
    bool shouldSkip;
    int64_t nextAllowedTargetTimeUs;
    int64_t lastSeenTargetTimeUs;
};

static MMTargetPtsPacingDecision MMResolveTargetPtsPacing(
    int64_t frameTargetTimeUs,
    uint64_t frameFlags,
    int64_t nextAllowedTargetTimeUs,
    int64_t lastSeenTargetTimeUs,
    double displayRefreshHz,
    double effectiveVideoFps,
    int consecutiveSkippedCount
) {
    const int64_t trackedLastSeen = (frameTargetTimeUs > 0) ? frameTargetTimeUs : lastSeenTargetTimeUs;
    if ((frameFlags & MPV_RENDER_FRAME_INFO_REDRAW) != 0
        || frameTargetTimeUs <= 0
        || !std::isfinite(displayRefreshHz) || displayRefreshHz < 30.0
        || !std::isfinite(effectiveVideoFps) || effectiveVideoFps <= (displayRefreshHz * 1.08))
    {
        return { false, 0, trackedLastSeen };
    }

    const int64_t vsyncIntervalUs = std::max<int64_t>(
        1000LL,
        static_cast<int64_t>(std::llround(1000000.0 / displayRefreshHz))
    );
    const int64_t frameIntervalUs = std::max<int64_t>(
        500LL,
        static_cast<int64_t>(std::llround(1000000.0 / std::fmax(1.0, effectiveVideoFps)))
    );

    if (lastSeenTargetTimeUs > 0
        && (frameTargetTimeUs < lastSeenTargetTimeUs
            || (frameTargetTimeUs - lastSeenTargetTimeUs) > 250000LL))
    {
        return { false, frameTargetTimeUs + vsyncIntervalUs, frameTargetTimeUs };
    }

    if (nextAllowedTargetTimeUs <= 0 || consecutiveSkippedCount >= 4) {
        return { false, frameTargetTimeUs + vsyncIntervalUs, frameTargetTimeUs };
    }

    const int64_t earlyToleranceUs = std::min<int64_t>(
        vsyncIntervalUs / 4,
        (frameIntervalUs * 2) / 5
    );
    if (frameTargetTimeUs < (nextAllowedTargetTimeUs - earlyToleranceUs)) {
        return { true, nextAllowedTargetTimeUs, frameTargetTimeUs };
    }

    int64_t advanced = nextAllowedTargetTimeUs + vsyncIntervalUs;
    if (advanced <= (frameTargetTimeUs + (frameIntervalUs / 2))
        || advanced > (frameTargetTimeUs + vsyncIntervalUs + earlyToleranceUs))
    {
        advanced = frameTargetTimeUs + vsyncIntervalUs;
    }
    return { false, advanced, frameTargetTimeUs };
}

static const int kMpvSwPiPSlots = 3;

static MMDrawableSize MMComputeSoftwarePiPSize(int videoW, int videoH) {
    double srcW = (videoW >= 32) ? static_cast<double>(videoW) : 1280.0;
    double srcH = (videoH >= 32) ? static_cast<double>(videoH) : 720.0;
    const double maxW = 854.0;
    const double maxH = 480.0;
    double scale = std::fmin(maxW / srcW, maxH / srcH);
    if (scale > 1.0) {
        scale = 1.0;
    }
    int outW = static_cast<int>(std::lround(srcW * scale)) & ~1;
    int outH = static_cast<int>(std::lround(srcH * scale)) & ~1;
    if (outW < 160) outW = 160;
    if (outH < 90) outH = 90;
    return { outW, outH };
}

@interface MMMpvNativeBridge () {
    mpv_handle *_mpv;
    mpv_render_context *_renderContext;
    EAGLContext *_eaglContext;
    CVOpenGLESTextureCacheRef _textureCache;
    CVPixelBufferRef _pixelBuffers[kMpvRingSlots];
    CVOpenGLESTextureRef _cvTextures[kMpvRingSlots];
    GLuint _fbos[kMpvRingSlots];
    int _slotInUse[kMpvRingSlots];
    int _bufferIndex;
    int _width;
    int _height;
    int _desiredWidth;
    int _desiredHeight;
    CVPixelBufferRef _swPixelBuffers[kMpvSwPiPSlots];
    int _swSlotInUse[kMpvSwPiPSlots];
    int _swBufferIndex;
    int _swWidth;
    int _swHeight;
    int _swDesiredWidth;
    int _swDesiredHeight;
    BOOL _swPrefersBgraFormat;
    NSString *_savedPrePiPHwdec;
    NSString *_savedPrePiPToneMapping;
    NSString *_savedPrePiPTargetTrc;
    NSString *_savedPrePiPTargetPrim;
    double _lastRenderedMediaTime;
    int64_t _nextAllowedTargetTimeUs;
    int64_t _lastSeenTargetTimeUs;
    int _consecutiveSkippedFrames;
    std::atomic<bool> _destroyed;
    std::atomic<bool> _renderingPaused;
    std::atomic<bool> _softwarePiPActive;
    std::atomic<bool> _glContextAccessAllowed;
    std::atomic<bool> _renderPending;
    std::atomic<bool> _halfFloatFboActive;
    std::atomic<uint64_t> _committedColorEpoch;
    std::atomic<double> _displayRefreshHz;
    std::atomic<double> _effectiveVideoFps;
    std::atomic<double> _nextVsyncTargetSeconds;
    std::recursive_mutex _mpvMutex;
    std::mutex _callbackMutex;
    std::mutex _ringSlotMutex;
    dispatch_queue_t _renderQueue;
    dispatch_semaphore_t _eventThreadExited;
    NSThread *_eventThread;
    void (^_onFrameReady)(CVPixelBufferRef pixelBuffer);
    void (^_onEvent)(NSString *eventName, NSDictionary<NSString *, id> *payload);
}
- (void)scheduleRenderFromCallback;
- (void)renderOnRenderQueueForce:(BOOL)force;
- (void)renderSoftwarePiPOnRenderQueueForce:(BOOL)force;
@end

static void MMMpvRenderUpdateCallback(void *cbCtx) {
    if (!cbCtx) {
        return;
    }
    MMMpvNativeBridge *bridge = (__bridge MMMpvNativeBridge *)cbCtx;
    [bridge scheduleRenderFromCallback];
}

@implementation MMMpvNativeBridge

+ (BOOL)isRuntimeAvailable {
    return YES;
}

+ (nullable NSString *)resolvedSystemSubtitleFontsDirectory {
    static NSArray<NSString *> *kCandidateDirs = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        kCandidateDirs = @[
            @"/System/Library/Fonts/LanguageSupport",
            @"/System/Library/Fonts/CoreUI",
            @"/System/Library/Fonts/Core",
            @"/System/Library/Fonts",
        ];
    });
    NSFileManager *fm = [NSFileManager defaultManager];
    NSString *firstExistingDir = nil;
    for (NSString *dir in kCandidateDirs) {
        BOOL isDir = NO;
        if ([fm fileExistsAtPath:dir isDirectory:&isDir] && isDir) {
            if (!firstExistingDir) {
                firstExistingDir = dir;
            }
            NSString *pingFangPath = [dir stringByAppendingPathComponent:@"PingFang.ttc"];
            if ([fm fileExistsAtPath:pingFangPath]) {
                return dir;
            }
        }
    }
    return firstExistingDir;
}

- (BOOL)isHalfFloatFboActive {
    return _halfFloatFboActive.load() ? YES : NO;
}

- (BOOL)isBackgroundSoftwarePiPActive {
    return _softwarePiPActive.load(std::memory_order_acquire) ? YES : NO;
}

- (uint64_t)committedColorEpoch {
    return _committedColorEpoch.load(std::memory_order_acquire);
}

- (BOOL)isNativeGpuNextActive {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv) {
        return NO;
    }
    char *rawVo = mpv_get_property_string(_mpv, "current-vo");
    if (rawVo) {
        NSString *vo = [[NSString stringWithUTF8String:rawVo] lowercaseString];
        mpv_free(rawVo);
        if ([vo containsString:@"gpu-next"] || [vo containsString:@"libplacebo"]) {
            return YES;
        }
    }
    char *rawGpuApi = mpv_get_property_string(_mpv, "gpu-api");
    if (rawGpuApi) {
        NSString *api = [[NSString stringWithUTF8String:rawGpuApi] lowercaseString];
        mpv_free(rawGpuApi);
        if ([api containsString:@"vulkan"] || [api containsString:@"metal"] || [api containsString:@"libplacebo"]) {
            char *rawMpvVo = mpv_get_property_string(_mpv, "vo");
            BOOL isGpuNextVo = NO;
            if (rawMpvVo) {
                NSString *voOpt = [[NSString stringWithUTF8String:rawMpvVo] lowercaseString];
                mpv_free(rawMpvVo);
                isGpuNextVo = [voOpt containsString:@"gpu-next"];
            }
            if (isGpuNextVo) {
                return YES;
            }
        }
    }
    return NO;
}

- (nullable instancetype)initWithRenderSize:(CGSize)size {
    if ((self = [super init])) {
        _destroyed.store(false);
        _renderingPaused.store(false);
        _softwarePiPActive.store(false);
        _glContextAccessAllowed.store(true);
        _renderPending.store(false);
        _halfFloatFboActive.store(false);
        _committedColorEpoch.store(0);
        _displayRefreshHz.store(60.0);
        _effectiveVideoFps.store(30.0);
        _nextVsyncTargetSeconds.store(0.0);
        _lastRenderedMediaTime = 0.0;
        _nextAllowedTargetTimeUs = 0;
        _lastSeenTargetTimeUs = 0;
        _consecutiveSkippedFrames = 0;
        _bufferIndex = 0;
        _swBufferIndex = 0;
        _swWidth = 0;
        _swHeight = 0;
        _swDesiredWidth = 854;
        _swDesiredHeight = 480;
        _swPrefersBgraFormat = NO;
        MMDrawableSize initial = MMClampDrawableSize(size, 1280, 720);
        _desiredWidth = initial.width;
        _desiredHeight = initial.height;
        _width = 0;
        _height = 0;
        for (int i = 0; i < kMpvRingSlots; i++) {
            _pixelBuffers[i] = NULL;
            _cvTextures[i] = NULL;
            _fbos[i] = 0;
            _slotInUse[i] = 0;
        }
        for (int i = 0; i < kMpvSwPiPSlots; i++) {
            _swPixelBuffers[i] = NULL;
            _swSlotInUse[i] = 0;
        }
        dispatch_queue_attr_t renderAttr = dispatch_queue_attr_make_with_qos_class(
            DISPATCH_QUEUE_SERIAL,
            QOS_CLASS_USER_INTERACTIVE,
            0
        );
        _renderQueue = dispatch_queue_create("marco.mpv.native.render", renderAttr);
        dispatch_queue_set_specific(_renderQueue, &kMpvRenderQueueKey, &kMpvRenderQueueKey, NULL);
        _eventThreadExited = dispatch_semaphore_create(0);

        if (![self setupGLAndMpv]) {
            [self destroy];
            return nil;
        }
    }
    return self;
}

- (void)dealloc {
    [self destroy];
}

- (BOOL)setupGLAndMpv {
    if (![EAGLContext class] || glGenFramebuffers == NULL) {
        return NO;
    }
    _eaglContext = [[EAGLContext alloc] initWithAPI:kEAGLRenderingAPIOpenGLES3];
    if (!_eaglContext) {
        _eaglContext = [[EAGLContext alloc] initWithAPI:kEAGLRenderingAPIOpenGLES2];
    }
    if (!_eaglContext) {
        return NO;
    }

    __block BOOL glOk = NO;
    dispatch_sync(_renderQueue, ^{
        if (![EAGLContext setCurrentContext:self->_eaglContext]) {
            return;
        }
        CVReturn cvStatus = CVOpenGLESTextureCacheCreate(
            kCFAllocatorDefault,
            NULL,
            self->_eaglContext,
            NULL,
            &self->_textureCache
        );
        if (cvStatus != kCVReturnSuccess || !self->_textureCache) {
            [EAGLContext setCurrentContext:nil];
            return;
        }
        glOk = [self rebuildFramebuffersOnRenderQueueWidth:self->_desiredWidth height:self->_desiredHeight];
        [EAGLContext setCurrentContext:nil];
    });
    if (!glOk) {
        return NO;
    }

    _mpv = mpv_create();
    if (!_mpv) {
        return NO;
    }

    mpv_set_option_string(_mpv, "vo", "libmpv");
    mpv_set_option_string(_mpv, "hwdec", "videotoolbox");
    mpv_set_option_string(_mpv, "hwdec-image-format", "auto");
    mpv_set_option_string(_mpv, "ao", "audiounit");
    mpv_set_option_string(_mpv, "keep-open", "yes");
    mpv_set_option_string(_mpv, "idle", "yes");
    mpv_set_option_string(_mpv, "osc", "no");
    mpv_set_option_string(_mpv, "osd-level", "0");
    mpv_set_option_string(_mpv, "ytdl", "no");
    mpv_set_option_string(_mpv, "audio-client-name", "Marco Movie");
    // Use 25ms pre-render lead time so 60FPS speed-up frames (5.5-13.3ms duration at 1.25x-3.0x)
    // finish GL FBO rendering cleanly before PTS without triggering vo framedrop bursts, while
    // keeping resign-active render-queue sync latency bounded to <=25ms.
    mpv_set_option_string(_mpv, "video-timing-offset", "0.025");

    // Text subtitles (SRT/ASS/SSA/VTT) are rendered natively via CoreText/UIKit using mpv's
    // `sub-text` property (which emits regardless of `sub-visibility`). Do NOT point `sub-fonts-dir`
    // at `/System/Library/Fonts/LanguageSupport`, which would cause libass `load_fonts_from_dir()`
    // to read hundreds of MB of system CJK/multi-language `.ttc` files into RAM and trigger costly
    // FreeType/CoreText CJK glyph rasterization stalls on `_renderQueue`.
    // Keep `sub-visibility="no"` by default; MarcoMpvMetalView enables `"yes"` strictly for
    // graphic bitmap tracks (PGS/VOBSUB/DVB) that bypass libass completely.
    mpv_set_option_string(_mpv, "sub-fonts-dir", "");
    mpv_set_option_string(_mpv, "osd-fonts-dir", "");
    mpv_set_option_string(_mpv, "sub-font-provider", "none");
    mpv_set_option_string(_mpv, "embeddedfonts", "no");
    mpv_set_option_string(_mpv, "sub-auto", "fuzzy");
    mpv_set_option_string(_mpv, "sub-ass", "yes");
    mpv_set_option_string(_mpv, "sub-ass-override", "strip");
    mpv_set_option_string(_mpv, "sub-visibility", "no");
    mpv_set_option_string(_mpv, "sub-color", "#00000000");
    mpv_set_option_string(_mpv, "sub-border-color", "#00000000");
    mpv_set_option_string(_mpv, "sub-shadow-color", "#00000000");
    mpv_set_option_string(_mpv, "sub-codepage", "utf8:gb18030");

    // V20 macOS-aligned OpenGL / iOS OpenGLES 3.0 ra_gl pre-init defaults (no compute shaders).
    mpv_set_option_string(_mpv, "tone-mapping", "bt.2390");
    mpv_set_option_string(_mpv, "hdr-compute-peak", "no");
    mpv_set_option_string(_mpv, "gamut-mapping-mode", "perceptual");
    mpv_set_option_string(_mpv, "target-trc", "srgb");

    if (mpv_initialize(_mpv) < 0) {
        return NO;
    }

    mpv_observe_property(_mpv, 1, "time-pos", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 2, "duration", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 3, "pause", MPV_FORMAT_FLAG);
    mpv_observe_property(_mpv, 4, "paused-for-cache", MPV_FORMAT_FLAG);
    mpv_observe_property(_mpv, 5, "eof-reached", MPV_FORMAT_FLAG);
    mpv_observe_property(_mpv, 6, "video-params/w", MPV_FORMAT_INT64);
    mpv_observe_property(_mpv, 7, "video-params/h", MPV_FORMAT_INT64);
    mpv_observe_property(_mpv, 8, "track-list", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 9, "cache-buffering-state", MPV_FORMAT_INT64);
    mpv_observe_property(_mpv, 10, "demuxer-cache-duration", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 11, "aid", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 12, "sid", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 13, "speed", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 14, "video-codec", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 15, "video-format", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 16, "video-params/primaries", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 17, "video-params/gamma", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 18, "video-params/colormatrix", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 19, "video-params/sig-peak", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 20, "container-fps", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 21, "estimated-vf-fps", MPV_FORMAT_DOUBLE);
    mpv_observe_property(_mpv, 22, "audio-codec-name", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 23, "audio-params/channel-count", MPV_FORMAT_INT64);
    mpv_observe_property(_mpv, 24, "audio-params/channels", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 25, "hwdec-current", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 26, "current-tracks/video/dolby-vision-profile", MPV_FORMAT_INT64);
    mpv_observe_property(_mpv, 27, "current-tracks/video/codec", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 28, "video-params/colorlevels", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 29, "video-out-params/colormatrix", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 30, "video-out-params/gamma", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 31, "video-out-params/primaries", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 32, "sub-text", MPV_FORMAT_STRING);
    mpv_observe_property(_mpv, 33, "sub-visibility", MPV_FORMAT_FLAG);

    __block int rcStatus = -1;
    dispatch_sync(_renderQueue, ^{
        if (![EAGLContext setCurrentContext:self->_eaglContext]) {
            return;
        }
        mpv_opengl_init_params glInit = {
            .get_proc_address = MMMpvGetGLProcAddress,
            .get_proc_address_ctx = NULL,
        };
        mpv_render_param params[] = {
            { MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_OPENGL },
            { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &glInit },
            { MPV_RENDER_PARAM_INVALID, NULL },
        };
        rcStatus = mpv_render_context_create(&self->_renderContext, self->_mpv, params);
        if (rcStatus >= 0 && self->_renderContext) {
            mpv_render_context_set_update_callback(
                self->_renderContext,
                MMMpvRenderUpdateCallback,
                (__bridge void *)self
            );
        }
        [EAGLContext setCurrentContext:nil];
    });
    if (rcStatus < 0 || !_renderContext) {
        return NO;
    }

    _eventThread = [[NSThread alloc] initWithTarget:self selector:@selector(eventLoopMain) object:nil];
    _eventThread.name = @"marco-mpv-events";
    [_eventThread start];
    return YES;
}

- (void)releaseFramebuffersOnRenderQueue {
    CVPixelBufferRef toRelease[kMpvRingSlots] = { NULL };
    {
        std::lock_guard<std::mutex> guard(_ringSlotMutex);
        for (int i = 0; i < kMpvRingSlots; i++) {
            toRelease[i] = _pixelBuffers[i];
            _pixelBuffers[i] = NULL;
            _slotInUse[i] = 0;
        }
    }
    for (int i = 0; i < kMpvRingSlots; i++) {
        if (_fbos[i] != 0) {
            glDeleteFramebuffers(1, &_fbos[i]);
            _fbos[i] = 0;
        }
        if (_cvTextures[i]) {
            CFRelease(_cvTextures[i]);
            _cvTextures[i] = NULL;
        }
        if (toRelease[i]) {
            CVPixelBufferRelease(toRelease[i]);
        }
    }
    if (_textureCache) {
        CVOpenGLESTextureCacheFlush(_textureCache, 0);
    }
}

- (BOOL)allocateFramebuffersOnRenderQueueWidth:(int)width
                                        height:(int)height
                                     halfFloat:(BOOL)useHalfFloat {
    NSDictionary *pbAttrs = @{
        (id)kCVPixelBufferMetalCompatibilityKey: @YES,
        (id)kCVPixelBufferOpenGLESCompatibilityKey: @YES,
        (id)kCVPixelBufferIOSurfacePropertiesKey: @{},
    };

    const OSType pixelFormat = useHalfFloat
        ? kCVPixelFormatType_64RGBAHalf
        : kCVPixelFormatType_32BGRA;
    const GLint glInternalFormat = useHalfFloat ? GL_RGBA16F : GL_RGBA;
    const GLenum glFormat = useHalfFloat ? GL_RGBA : GL_BGRA;
    const GLenum glType = useHalfFloat ? GL_HALF_FLOAT : GL_UNSIGNED_BYTE;

    for (int i = 0; i < kMpvRingSlots; i++) {
        CVPixelBufferRef pb = NULL;
        CVReturn status = CVPixelBufferCreate(
            kCFAllocatorDefault,
            (size_t)width,
            (size_t)height,
            pixelFormat,
            (__bridge CFDictionaryRef)pbAttrs,
            &pb
        );
        if (status != kCVReturnSuccess || !pb) {
            if (pb) {
                CVPixelBufferRelease(pb);
            }
            [self releaseFramebuffersOnRenderQueue];
            return NO;
        }
        {
            std::lock_guard<std::mutex> guard(_ringSlotMutex);
            _pixelBuffers[i] = pb;
            _slotInUse[i] = 0;
        }

        status = CVOpenGLESTextureCacheCreateTextureFromImage(
            kCFAllocatorDefault,
            _textureCache,
            pb,
            NULL,
            GL_TEXTURE_2D,
            glInternalFormat,
            width,
            height,
            glFormat,
            glType,
            0,
            &_cvTextures[i]
        );
        if (status != kCVReturnSuccess || !_cvTextures[i]) {
            [self releaseFramebuffersOnRenderQueue];
            return NO;
        }

        GLuint texName = CVOpenGLESTextureGetName(_cvTextures[i]);
        glBindTexture(GL_TEXTURE_2D, texName);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        glGenFramebuffers(1, &_fbos[i]);
        glBindFramebuffer(GL_FRAMEBUFFER, _fbos[i]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texName, 0);
        GLenum fbStatus = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glBindTexture(GL_TEXTURE_2D, 0);

        if (fbStatus != GL_FRAMEBUFFER_COMPLETE) {
            [self releaseFramebuffersOnRenderQueue];
            return NO;
        }
    }
    return YES;
}

- (BOOL)rebuildFramebuffersOnRenderQueueWidth:(int)width height:(int)height {
    if (width >= 2 && height >= 2) {
        _desiredWidth = width;
        _desiredHeight = height;
    }
    [self releaseFramebuffersOnRenderQueue];
    _width = 0;
    _height = 0;
    _bufferIndex = 0;
    _halfFloatFboActive.store(false);

    if (width < 2 || height < 2 || !_textureCache) {
        return NO;
    }

    // Prefer 16-bit half-float RGBA16F FBO on OpenGL ES 3.0+ to preserve unclamped HDR/DV5 precision;
    // automatically fall back to 32BGRA if half-float texture/FBO attachment is unsupported.
    BOOL supportsEs3 = (_eaglContext && _eaglContext.API >= kEAGLRenderingAPIOpenGLES3);
    BOOL builtHalfFloat = NO;
    BOOL ok = NO;
    if (supportsEs3) {
        ok = [self allocateFramebuffersOnRenderQueueWidth:width height:height halfFloat:YES];
        builtHalfFloat = ok;
        if (!ok) {
            while (glGetError() != GL_NO_ERROR) {}
        }
    }
    if (!ok) {
        ok = [self allocateFramebuffersOnRenderQueueWidth:width height:height halfFloat:NO];
        builtHalfFloat = NO;
    }
    if (!ok) {
        _width = 0;
        _height = 0;
        _halfFloatFboActive.store(false);
        return NO;
    }

    _width = width;
    _height = height;
    _bufferIndex = 0;
    _halfFloatFboActive.store(builtHalfFloat);
    return YES;
}

- (void)scheduleRenderFromCallback {
    if (_destroyed.load() || _renderingPaused.load(std::memory_order_acquire)) {
        return;
    }
    bool expected = false;
    if (!_renderPending.compare_exchange_strong(expected, true)) {
        return;
    }
    __weak typeof(self) weakSelf = self;
    dispatch_async(_renderQueue, ^{
        MMMpvNativeBridge *strongSelf = weakSelf;
        if (!strongSelf) return;
        strongSelf->_renderPending.store(false);
        if (strongSelf->_renderingPaused.load(std::memory_order_acquire)) {
            return;
        }
        [strongSelf renderOnRenderQueueForce:NO];
    });
}

- (void)skipCurrentMpvFrameOnRenderQueue {
    int skipRender = 1;
    int blockForTarget = 0;
    mpv_render_param skipParams[] = {
        { MPV_RENDER_PARAM_SKIP_RENDERING, &skipRender },
        { MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, &blockForTarget },
        { MPV_RENDER_PARAM_INVALID, NULL },
    };
    (void)mpv_render_context_render(_renderContext, skipParams);
    mpv_render_context_report_swap(_renderContext);
    _consecutiveSkippedFrames += 1;
}

- (void)releaseSoftwarePiPBuffersOnRenderQueue {
    CVPixelBufferRef toRelease[kMpvSwPiPSlots] = { NULL };
    {
        std::lock_guard<std::mutex> guard(_ringSlotMutex);
        for (int i = 0; i < kMpvSwPiPSlots; i++) {
            toRelease[i] = _swPixelBuffers[i];
            _swPixelBuffers[i] = NULL;
            _swSlotInUse[i] = 0;
        }
    }
    for (int i = 0; i < kMpvSwPiPSlots; i++) {
        if (toRelease[i]) {
            CVPixelBufferRelease(toRelease[i]);
        }
    }
    _swWidth = 0;
    _swHeight = 0;
    _swBufferIndex = 0;
}

- (BOOL)rebuildSoftwarePiPBuffersOnRenderQueueWidth:(int)width height:(int)height {
    [self releaseSoftwarePiPBuffersOnRenderQueue];
    int safeW = (width >= 160 ? width : 854) & ~1;
    int safeH = (height >= 90 ? height : 480) & ~1;
    NSDictionary *pbAttrs = @{
        (id)kCVPixelBufferIOSurfacePropertiesKey: @{},
        (id)kCVPixelBufferCGImageCompatibilityKey: @YES,
        (id)kCVPixelBufferCGBitmapContextCompatibilityKey: @YES,
    };
    CVPixelBufferRef created[kMpvSwPiPSlots] = { NULL };
    for (int i = 0; i < kMpvSwPiPSlots; i++) {
        CVPixelBufferRef pb = NULL;
        CVReturn status = CVPixelBufferCreate(
            kCFAllocatorDefault,
            (size_t)safeW,
            (size_t)safeH,
            kCVPixelFormatType_32BGRA,
            (__bridge CFDictionaryRef)pbAttrs,
            &pb
        );
        if (status != kCVReturnSuccess || !pb) {
            if (pb) {
                CVPixelBufferRelease(pb);
            }
            for (int j = 0; j < i; j++) {
                if (created[j]) {
                    CVPixelBufferRelease(created[j]);
                }
            }
            return NO;
        }
        created[i] = pb;
    }
    {
        std::lock_guard<std::mutex> guard(_ringSlotMutex);
        for (int i = 0; i < kMpvSwPiPSlots; i++) {
            _swPixelBuffers[i] = created[i];
            _swSlotInUse[i] = 0;
        }
    }
    _swWidth = safeW;
    _swHeight = safeH;
    _swBufferIndex = 0;
    return YES;
}

- (void)renderSoftwarePiPOnRenderQueueForce:(BOOL)force {
    // Strictly pure-CPU path (zero EAGLContext / OpenGL ES calls) so iOS background Picture-in-Picture
    // never triggers 0xdeadfa11 (gpus_ReturnNotPermittedKillClient).
    if (_destroyed.load() || _renderingPaused.load(std::memory_order_acquire) || !_renderContext) {
        return;
    }

    const double nowSec = CACurrentMediaTime();
    // Pace background PiP frames to ~30fps max so 60fps sources use half the swscale CPU in background.
    if (!force && _lastRenderedMediaTime > 0.0 && (nowSec - _lastRenderedMediaTime) < 0.029 && _consecutiveSkippedFrames < 3) {
        [self skipCurrentMpvFrameOnRenderQueue];
        return;
    }

    int targetW = (_swDesiredWidth >= 160 ? _swDesiredWidth : 854) & ~1;
    int targetH = (_swDesiredHeight >= 90 ? _swDesiredHeight : 480) & ~1;
    if (!_swPixelBuffers[0] || _swWidth != targetW || _swHeight != targetH) {
        if (![self rebuildSoftwarePiPBuffersOnRenderQueueWidth:targetW height:targetH]) {
            return;
        }
    }

    int slot = -1;
    CVPixelBufferRef targetPb = NULL;
    {
        std::lock_guard<std::mutex> guard(_ringSlotMutex);
        for (int offset = 0; offset < kMpvSwPiPSlots; offset++) {
            int cand = (_swBufferIndex + offset) % kMpvSwPiPSlots;
            if (_swSlotInUse[cand] == 0 && _swPixelBuffers[cand] != NULL) {
                slot = cand;
                break;
            }
        }
        if (slot < 0 && force) {
            slot = _swBufferIndex % kMpvSwPiPSlots;
        }
        if (slot >= 0 && _swPixelBuffers[slot]) {
            targetPb = CVPixelBufferRetain(_swPixelBuffers[slot]);
        }
    }
    if (!targetPb) {
        if (!force) {
            [self skipCurrentMpvFrameOnRenderQueue];
        }
        return;
    }

    int err = MPV_ERROR_GENERIC;
    if (CVPixelBufferLockBaseAddress(targetPb, 0) == kCVReturnSuccess) {
        void *baseAddr = CVPixelBufferGetBaseAddress(targetPb);
        size_t stride = CVPixelBufferGetBytesPerRow(targetPb);
        if (baseAddr && stride >= (size_t)(_swWidth * 4)) {
            int swSize[2] = { _swWidth, _swHeight };
            const char *swFmt = _swPrefersBgraFormat ? "bgra" : "bgr0";
            mpv_render_param swParams[] = {
                { MPV_RENDER_PARAM_SW_SIZE, swSize },
                { MPV_RENDER_PARAM_SW_FORMAT, (void *)swFmt },
                { MPV_RENDER_PARAM_SW_STRIDE, &stride },
                { MPV_RENDER_PARAM_SW_POINTER, baseAddr },
                { MPV_RENDER_PARAM_INVALID, NULL },
            };
            err = mpv_render_context_render(_renderContext, swParams);
            if (err == MPV_ERROR_UNSUPPORTED && !_swPrefersBgraFormat) {
                _swPrefersBgraFormat = YES;
                swParams[1].data = (void *)"bgra";
                err = mpv_render_context_render(_renderContext, swParams);
            }
        }
        CVPixelBufferUnlockBaseAddress(targetPb, 0);
    }
    mpv_render_context_report_swap(_renderContext);

    if (err >= 0) {
        _lastRenderedMediaTime = nowSec;
        _consecutiveSkippedFrames = 0;
        _swBufferIndex = (slot + 1) % kMpvSwPiPSlots;
        void (^handler)(CVPixelBufferRef) = nil;
        {
            std::lock_guard<std::mutex> guard(_callbackMutex);
            handler = _onFrameReady;
        }
        if (handler) {
            handler(targetPb);
        }
    }
    CVPixelBufferRelease(targetPb);
}

- (void)renderOnRenderQueueForce:(BOOL)force {
    if (_destroyed.load() || _renderingPaused.load(std::memory_order_acquire) || !_renderContext) {
        return;
    }

    // NOTE: mpv_render_context_update() in vo_libmpv.c is destructive/consuming (clears
    // MPV_RENDER_UPDATE_FRAME) and touches zero OpenGL state. Call it strictly once here before
    // dispatching either to the pure-CPU background PiP renderer or the foreground OpenGL renderer.
    uint64_t updateFlags = mpv_render_context_update(_renderContext);
    if (!force && (updateFlags & MPV_RENDER_UPDATE_FRAME) == 0) {
        return;
    }

    if (_softwarePiPActive.load(std::memory_order_acquire)) {
        [self renderSoftwarePiPOnRenderQueueForce:force];
        return;
    }
    if (!_eaglContext
        || !_glContextAccessAllowed.load(std::memory_order_acquire)
        || ![EAGLContext setCurrentContext:_eaglContext])
    {
        return;
    }

    BOOL hasValidPtsDecision = NO;
    MMTargetPtsPacingDecision ptsDecision = { false, _nextAllowedTargetTimeUs, _lastSeenTargetTimeUs };
    if (!force) {
        const double displayHz = _displayRefreshHz.load(std::memory_order_relaxed);
        const double effectiveFps = _effectiveVideoFps.load(std::memory_order_relaxed);
        mpv_render_frame_info frameInfo = { 0, 0 };
        mpv_render_param infoParam = { MPV_RENDER_PARAM_NEXT_FRAME_INFO, &frameInfo };
        if (mpv_render_context_get_info(_renderContext, infoParam) >= 0) {
            const bool isRedraw = (frameInfo.flags & MPV_RENDER_FRAME_INFO_REDRAW) != 0;
            if (isRedraw) {
                // Static redraws (paused resize, cover art, paused seek) often report target_time == 0
                // and must never fall through into wall-clock frame skipping.
            } else if (frameInfo.target_time > 0) {
                hasValidPtsDecision = YES;
                ptsDecision = MMResolveTargetPtsPacing(
                    frameInfo.target_time,
                    frameInfo.flags,
                    _nextAllowedTargetTimeUs,
                    _lastSeenTargetTimeUs,
                    displayHz,
                    effectiveFps,
                    _consecutiveSkippedFrames
                );
                if (ptsDecision.shouldSkip) {
                    _lastSeenTargetTimeUs = ptsDecision.lastSeenTargetTimeUs;
                    _nextAllowedTargetTimeUs = ptsDecision.nextAllowedTargetTimeUs;
                    [self skipCurrentMpvFrameOnRenderQueue];
                    return;
                }
            } else {
                const double nowSec = CACurrentMediaTime();
                const double nextVsyncSec = _nextVsyncTargetSeconds.load(std::memory_order_relaxed);
                if (MMShouldSkipIntermediateRenderFrame(
                        nowSec,
                        _lastRenderedMediaTime,
                        nextVsyncSec,
                        displayHz,
                        effectiveFps,
                        _consecutiveSkippedFrames))
                {
                    [self skipCurrentMpvFrameOnRenderQueue];
                    return;
                }
            }
        } else {
            const double nowSec = CACurrentMediaTime();
            const double nextVsyncSec = _nextVsyncTargetSeconds.load(std::memory_order_relaxed);
            if (MMShouldSkipIntermediateRenderFrame(
                    nowSec,
                    _lastRenderedMediaTime,
                    nextVsyncSec,
                    displayHz,
                    effectiveFps,
                    _consecutiveSkippedFrames))
            {
                [self skipCurrentMpvFrameOnRenderQueue];
                return;
            }
        }
    }

    BOOL sizeMismatch = (_desiredWidth >= 2 && _desiredHeight >= 2
        && (_width != _desiredWidth || _height != _desiredHeight));
    BOOL needsInitOrHeal = (_fbos[0] == 0 || !_pixelBuffers[0] || sizeMismatch);
    if (needsInitOrHeal) {
        int healW = (_desiredWidth >= 2) ? _desiredWidth : _width;
        int healH = (_desiredHeight >= 2) ? _desiredHeight : _height;
        if (healW >= 2 && healH >= 2) {
            if (![self rebuildFramebuffersOnRenderQueueWidth:healW height:healH]) {
                return;
            }
        }
        if (_fbos[0] == 0 || !_pixelBuffers[0] || _width < 2 || _height < 2) {
            return;
        }
    }

    int slot = -1;
    CVPixelBufferRef targetPb = NULL;
    {
        std::lock_guard<std::mutex> guard(_ringSlotMutex);
        for (int offset = 0; offset < kMpvRingSlots; offset++) {
            int candidate = (_bufferIndex + offset) % kMpvRingSlots;
            if (_fbos[candidate] != 0 && _pixelBuffers[candidate] != NULL && _slotInUse[candidate] == 0) {
                slot = candidate;
                targetPb = CVPixelBufferRetain(_pixelBuffers[candidate]);
                break;
            }
        }
        if (slot < 0 && force) {
            int fallback = _bufferIndex % kMpvRingSlots;
            if (_fbos[fallback] != 0 && _pixelBuffers[fallback] != NULL) {
                slot = fallback;
                targetPb = CVPixelBufferRetain(_pixelBuffers[fallback]);
            }
        }
    }

    if (slot < 0 || !targetPb) {
        // Every ring slot is actively leased by Metal; skip this frame without advancing
        // _nextAllowedTargetTimeUs so the next incoming frame renders immediately once a slot frees.
        if (!force) {
            if (hasValidPtsDecision) {
                _lastSeenTargetTimeUs = ptsDecision.lastSeenTargetTimeUs;
            }
            [self skipCurrentMpvFrameOnRenderQueue];
        }
        return;
    }

    mpv_opengl_fbo fbo = {
        .fbo = (int)_fbos[slot],
        .w = _width,
        .h = _height,
        .internal_format = _halfFloatFboActive.load() ? (int)GL_RGBA16F : 0,
    };
    int flipY = 0;
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_OPENGL_FBO, &fbo },
        { MPV_RENDER_PARAM_FLIP_Y, &flipY },
        { MPV_RENDER_PARAM_INVALID, NULL },
    };

    int err = mpv_render_context_render(_renderContext, params);
    // Flush OpenGL ES commands into Apple's IOAccelerator kernel queue immediately before reporting
    // swap or dispatching Metal. Do NOT block CPU with glClientWaitSync/glFinish here:
    // mpv_render_context_render returns at PTS while vo.c:flip_page awaits report_swap, so blocking
    // CPU past PTS triggers vo framedrops at 60FPS 1.0x; IOAccelerator serializes flushed IOSurface
    // writes ahead of Metal reads in hardware while _slotInUse[slot] prevents surface reuse until
    // MTLCommandBuffer completion.
    glFlush();
    mpv_render_context_report_swap(_renderContext);

    if (err >= 0) {
        _lastRenderedMediaTime = CACurrentMediaTime();
        if (hasValidPtsDecision) {
            _nextAllowedTargetTimeUs = ptsDecision.nextAllowedTargetTimeUs;
            _lastSeenTargetTimeUs = ptsDecision.lastSeenTargetTimeUs;
        }
        _consecutiveSkippedFrames = 0;
        _bufferIndex = (slot + 1) % kMpvRingSlots;
        void (^handler)(CVPixelBufferRef) = nil;
        {
            std::lock_guard<std::mutex> guard(_callbackMutex);
            handler = _onFrameReady;
        }
        if (handler) {
            handler(targetPb);
        }
    }
    CVPixelBufferRelease(targetPb);
}

- (void)emitEvent:(NSString *)eventName payload:(NSDictionary<NSString *, id> *)payload {
    void (^handler)(NSString *, NSDictionary<NSString *, id> *) = nil;
    {
        std::lock_guard<std::mutex> guard(_callbackMutex);
        handler = _onEvent;
    }
    if (!handler) {
        return;
    }
    dispatch_async(dispatch_get_main_queue(), ^{
        handler(eventName, payload);
    });
}

- (void)eventLoopMain {
    @autoreleasepool {
        @try {
            using SteadyClock = std::chrono::steady_clock;
            auto lastTimePosEmit = SteadyClock::time_point::min();
            auto lastCacheDurEmit = SteadyClock::time_point::min();
            auto lastVfFpsEmit = SteadyClock::time_point::min();
            double lastTimePosSec = -1.0;
            double lastVfFpsVal = -1.0;
            std::string lastSubText;
            bool hasLastSubText = false;

            while (!_destroyed.load()) {
                mpv_handle *mpv = NULL;
                {
                    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
                    mpv = _mpv;
                }
                if (mpv == NULL) {
                    break;
                }
                mpv_event *ev = mpv_wait_event(mpv, 0.25);
                if (!ev || ev->event_id == MPV_EVENT_NONE) {
                    continue;
                }
                if (_destroyed.load()) {
                    break;
                }
                @autoreleasepool {
                    switch (ev->event_id) {
                        case MPV_EVENT_START_FILE:
                            lastTimePosEmit = SteadyClock::time_point::min();
                            lastCacheDurEmit = SteadyClock::time_point::min();
                            lastVfFpsEmit = SteadyClock::time_point::min();
                            lastTimePosSec = -1.0;
                            lastVfFpsVal = -1.0;
                            lastSubText.clear();
                            hasLastSubText = false;
                            [self emitEvent:@"start-file" payload:@{}];
                            break;
                        case MPV_EVENT_FILE_LOADED:
                            lastTimePosEmit = SteadyClock::time_point::min();
                            lastVfFpsEmit = SteadyClock::time_point::min();
                            [self emitEvent:@"file-loaded" payload:@{}];
                            break;
                        case MPV_EVENT_PLAYBACK_RESTART:
                            lastTimePosEmit = SteadyClock::time_point::min();
                            [self emitEvent:@"playback-restart" payload:@{}];
                            break;
                        case MPV_EVENT_SEEK:
                            lastTimePosEmit = SteadyClock::time_point::min();
                            lastSubText.clear();
                            hasLastSubText = false;
                            [self emitEvent:@"seek" payload:@{}];
                            break;
                        case MPV_EVENT_VIDEO_RECONFIG: {
                            if (_softwarePiPActive.load(std::memory_order_acquire)) {
                                int64_t vw = [self getPropertyInt64:@"video-params/w" defaultValue:1280];
                                int64_t vh = [self getPropertyInt64:@"video-params/h" defaultValue:720];
                                MMDrawableSize pipSz = MMComputeSoftwarePiPSize((int)vw, (int)vh);
                                __weak typeof(self) weakSelf = self;
                                dispatch_async(_renderQueue, ^{
                                    MMMpvNativeBridge *strongSelf = weakSelf;
                                    if (!strongSelf) return;
                                    strongSelf->_swDesiredWidth = pipSz.width;
                                    strongSelf->_swDesiredHeight = pipSz.height;
                                });
                            }
                            [self emitEvent:@"video-reconfig" payload:@{}];
                            break;
                        }
                        case MPV_EVENT_AUDIO_RECONFIG:
                            [self emitEvent:@"audio-reconfig" payload:@{}];
                            break;
                        case MPV_EVENT_END_FILE: {
                            NSMutableDictionary<NSString *, id> *payload = [NSMutableDictionary dictionary];
                            if (ev->data) {
                                const mpv_event_end_file *ef = (const mpv_event_end_file *)ev->data;
                                payload[@"reason"] = @((int)ef->reason);
                                payload[@"error"] = @(ef->error);
                                const char *errText = mpv_error_string(ef->error);
                                if (errText) {
                                    payload[@"errorString"] = [NSString stringWithUTF8String:errText];
                                }
                            }
                            [self emitEvent:@"end-file" payload:payload];
                            break;
                        }
                        case MPV_EVENT_PROPERTY_CHANGE: {
                            if (ev->data) {
                                const mpv_event_property *prop = (const mpv_event_property *)ev->data;
                                const char *rawPropName = prop->name ? prop->name : "";
                                const uint64_t userdata = ev->reply_userdata;

                                // Throttle high-frequency tick properties before ObjC allocation or main-queue dispatch.
                                if (userdata == 1 || std::strcmp(rawPropName, "time-pos") == 0) {
                                    if (prop->data && prop->format == MPV_FORMAT_DOUBLE) {
                                        const double sec = *(const double *)prop->data;
                                        const auto now = SteadyClock::now();
                                        const bool jumped = (lastTimePosSec < 0.0) || (std::fabs(sec - lastTimePosSec) >= 0.6);
                                        if (!jumped && lastTimePosEmit != SteadyClock::time_point::min()) {
                                            const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastTimePosEmit).count();
                                            if (elapsedMs < 80) {
                                                break;
                                            }
                                        }
                                        lastTimePosEmit = now;
                                        lastTimePosSec = sec;
                                    }
                                } else if (userdata == 10 || std::strcmp(rawPropName, "demuxer-cache-duration") == 0) {
                                    if (prop->data && prop->format == MPV_FORMAT_DOUBLE) {
                                        const auto now = SteadyClock::now();
                                        if (lastCacheDurEmit != SteadyClock::time_point::min()) {
                                            const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastCacheDurEmit).count();
                                            if (elapsedMs < 250) {
                                                break;
                                            }
                                        }
                                        lastCacheDurEmit = now;
                                    }
                                } else if (userdata == 21 || std::strcmp(rawPropName, "estimated-vf-fps") == 0) {
                                    if (prop->data && prop->format == MPV_FORMAT_DOUBLE) {
                                        const double fps = *(const double *)prop->data;
                                        const auto now = SteadyClock::now();
                                        if (lastVfFpsEmit != SteadyClock::time_point::min()) {
                                            const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastVfFpsEmit).count();
                                            if (elapsedMs < 1000 && std::fabs(fps - lastVfFpsVal) < 0.75) {
                                                break;
                                            }
                                        }
                                        lastVfFpsEmit = now;
                                        lastVfFpsVal = fps;
                                    }
                                } else if (userdata == 32 || std::strcmp(rawPropName, "sub-text") == 0) {
                                    const char *rawSub = NULL;
                                    if (prop->data && (prop->format == MPV_FORMAT_STRING || prop->format == MPV_FORMAT_OSD_STRING)) {
                                        rawSub = *(const char * const *)prop->data;
                                    }
                                    std::string nextSub = rawSub ? std::string(rawSub) : std::string();
                                    if (hasLastSubText && nextSub == lastSubText) {
                                        break;
                                    }
                                    lastSubText = std::move(nextSub);
                                    hasLastSubText = true;
                                } else if (userdata == 3 || std::strcmp(rawPropName, "pause") == 0) {
                                    lastTimePosEmit = SteadyClock::time_point::min();
                                }

                                NSString *propName = prop->name ? [NSString stringWithUTF8String:prop->name] : @"";
                                NSMutableDictionary<NSString *, id> *payload = [NSMutableDictionary dictionary];
                                payload[@"name"] = propName;
                                if (prop->data) {
                                    switch (prop->format) {
                                        case MPV_FORMAT_DOUBLE:
                                            payload[@"value"] = @(*(const double *)prop->data);
                                            break;
                                        case MPV_FORMAT_INT64:
                                            payload[@"value"] = @(*(const int64_t *)prop->data);
                                            break;
                                        case MPV_FORMAT_FLAG:
                                            payload[@"value"] = @((*(const int *)prop->data) != 0);
                                            break;
                                        case MPV_FORMAT_STRING:
                                        case MPV_FORMAT_OSD_STRING: {
                                            const char *strVal = *(const char * const *)prop->data;
                                            if (strVal) {
                                                payload[@"value"] = [NSString stringWithUTF8String:strVal] ?: @"";
                                            } else if ([propName isEqualToString:@"sub-text"]) {
                                                payload[@"value"] = @"";
                                            }
                                            break;
                                        }
                                        case MPV_FORMAT_NONE:
                                            if ([propName isEqualToString:@"sub-text"]) {
                                                payload[@"value"] = @"";
                                            }
                                            break;
                                        default:
                                            break;
                                    }
                                } else if (prop->format == MPV_FORMAT_NONE && [propName isEqualToString:@"sub-text"]) {
                                    payload[@"value"] = @"";
                                }
                                [self emitEvent:@"property-change" payload:payload];
                            }
                            break;
                        }
                        case MPV_EVENT_LOG_MESSAGE: {
                            if (ev->data) {
                                const mpv_event_log_message *msg = (const mpv_event_log_message *)ev->data;
                                [self emitEvent:@"log-message" payload:@{
                                    @"prefix": msg->prefix ? [NSString stringWithUTF8String:msg->prefix] : @"",
                                    @"level": msg->level ? [NSString stringWithUTF8String:msg->level] : @"",
                                    @"text": msg->text ? [NSString stringWithUTF8String:msg->text] : @"",
                                }];
                            }
                            break;
                        }
                        case MPV_EVENT_SHUTDOWN:
                            [self emitEvent:@"shutdown" payload:@{}];
                            goto exit_loop;
                        default:
                            break;
                    }
                }
            }
        exit_loop:
            ;
        } @finally {
            dispatch_semaphore_signal(_eventThreadExited);
        }
    }
}

#pragma mark - Public Control API

- (void)setOptionString:(NSString *)name value:(NSString *)value {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name || !value) return;
    NSString *effectiveVal = ([name isEqualToString:@"vd-lavc-threads"] && [[value lowercaseString] isEqualToString:@"auto"])
        ? @"0"
        : value;
    mpv_set_option_string(_mpv, name.UTF8String, effectiveVal.UTF8String);
}

- (void)setPropertyString:(NSString *)name value:(NSString *)value {
    (void)[self setPropertyStringChecked:name value:value];
}

- (BOOL)setPropertyStringChecked:(NSString *)name value:(NSString *)value {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name || !value) return NO;
    NSString *effectiveVal = ([name isEqualToString:@"vd-lavc-threads"] && [[value lowercaseString] isEqualToString:@"auto"])
        ? @"0"
        : value;
    return mpv_set_property_string(_mpv, name.UTF8String, effectiveVal.UTF8String) >= 0;
}

- (void)setHttpHeaderFields:(NSArray<NSString *> *)fields {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv) return;

    std::vector<std::string> storage;
    if (fields.count > 0) {
        storage.reserve(fields.count);
        for (id item in fields) {
            if (![item isKindOfClass:NSString.class]) {
                continue;
            }
            NSString *trimmed = [(NSString *)item stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
            if (trimmed.length == 0) {
                continue;
            }
            if ([trimmed rangeOfCharacterFromSet:NSCharacterSet.newlineCharacterSet].location != NSNotFound) {
                continue;
            }
            const char *utf8 = trimmed.UTF8String;
            if (utf8 && utf8[0] != '\0') {
                storage.emplace_back(utf8);
            }
        }
    }

    std::vector<mpv_node> nodes;
    nodes.reserve(storage.size());
    for (size_t i = 0; i < storage.size(); i++) {
        mpv_node entry = {};
        entry.format = MPV_FORMAT_STRING;
        entry.u.string = const_cast<char *>(storage[i].c_str());
        nodes.push_back(entry);
    }

    mpv_node_list list = {};
    list.num = static_cast<int>(nodes.size());
    list.values = nodes.empty() ? NULL : nodes.data();
    list.keys = NULL;

    mpv_node root = {};
    root.format = MPV_FORMAT_NODE_ARRAY;
    root.u.list = &list;

    mpv_set_property(_mpv, "http-header-fields", MPV_FORMAT_NODE, &root);
}

- (nullable NSString *)getPropertyString:(NSString *)name {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name) return nil;
    char *raw = mpv_get_property_string(_mpv, name.UTF8String);
    if (!raw) return nil;
    NSString *result = [NSString stringWithUTF8String:raw];
    mpv_free(raw);
    return result;
}

- (int64_t)getPropertyInt64:(NSString *)name defaultValue:(int64_t)defaultValue {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name) return defaultValue;
    int64_t value = defaultValue;
    if (mpv_get_property(_mpv, name.UTF8String, MPV_FORMAT_INT64, &value) < 0) {
        return defaultValue;
    }
    return value;
}

- (double)getPropertyDouble:(NSString *)name defaultValue:(double)defaultValue {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name) return defaultValue;
    double value = defaultValue;
    if (mpv_get_property(_mpv, name.UTF8String, MPV_FORMAT_DOUBLE, &value) < 0) {
        return defaultValue;
    }
    return value;
}

- (BOOL)getPropertyFlag:(NSString *)name defaultValue:(BOOL)defaultValue {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || !name) return defaultValue;
    int flag = defaultValue ? 1 : 0;
    if (mpv_get_property(_mpv, name.UTF8String, MPV_FORMAT_FLAG, &flag) < 0) {
        return defaultValue;
    }
    return flag != 0;
}

- (void)command:(NSArray<NSString *> *)args {
    std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
    if (_destroyed.load() || !_mpv || args.count == 0) return;
    std::vector<std::string> storage;
    storage.reserve(args.count);
    std::vector<const char *> cargs;
    cargs.reserve(args.count + 1);
    for (NSString *arg in args) {
        storage.emplace_back(arg.UTF8String ?: "");
        cargs.push_back(storage.back().c_str());
    }
    cargs.push_back(NULL);
    mpv_command_async(_mpv, 0, cargs.data());
}

- (void)setOnFrameReady:(void (^ _Nullable)(CVPixelBufferRef))handler {
    std::lock_guard<std::mutex> guard(_callbackMutex);
    _onFrameReady = [handler copy];
}

- (void)setOnEvent:(void (^ _Nullable)(NSString *, NSDictionary<NSString *, id> *))handler {
    std::lock_guard<std::mutex> guard(_callbackMutex);
    _onEvent = [handler copy];
}

- (void)resizeDrawable:(CGSize)size {
    if (_destroyed.load()) return;
    __weak typeof(self) weakSelf = self;
    dispatch_async(_renderQueue, ^{
        MMMpvNativeBridge *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_destroyed.load()) return;
        int fallbackW = (strongSelf->_width >= 2)
            ? strongSelf->_width
            : (strongSelf->_desiredWidth >= 2 ? strongSelf->_desiredWidth : 1280);
        int fallbackH = (strongSelf->_height >= 2)
            ? strongSelf->_height
            : (strongSelf->_desiredHeight >= 2 ? strongSelf->_desiredHeight : 720);
        MMDrawableSize target = MMClampDrawableSize(size, fallbackW, fallbackH);
        strongSelf->_desiredWidth = target.width;
        strongSelf->_desiredHeight = target.height;
        if (strongSelf->_renderingPaused.load(std::memory_order_acquire)
            || strongSelf->_softwarePiPActive.load(std::memory_order_acquire)
            || !strongSelf->_glContextAccessAllowed.load(std::memory_order_acquire)
            || !strongSelf->_eaglContext)
        {
            return;
        }
        BOOL hasValidFbo = (strongSelf->_fbos[0] != 0 && strongSelf->_pixelBuffers[0] != NULL);
        if (hasValidFbo && strongSelf->_width == target.width && strongSelf->_height == target.height) {
            return;
        }
        if ([EAGLContext setCurrentContext:strongSelf->_eaglContext]) {
            if ([strongSelf rebuildFramebuffersOnRenderQueueWidth:target.width height:target.height]) {
                [strongSelf renderOnRenderQueueForce:YES];
            }
        }
    });
}

- (void)setRenderingPaused:(BOOL)paused {
    if (_destroyed.load()) return;
    _renderingPaused.store(paused ? true : false, std::memory_order_release);
    if (!_renderQueue) return;

    if (paused) {
        // Synchronously drain _renderQueue and (only when GL context access is permitted and NOT in
        // software PiP mode) call glFinish() before iOS suspends background GPU execution.
        dispatch_block_t glDrain = ^{
            if (self->_destroyed.load()
                || self->_softwarePiPActive.load(std::memory_order_acquire)
                || !self->_glContextAccessAllowed.load(std::memory_order_acquire)
                || !self->_eaglContext)
            {
                return;
            }
            if ([EAGLContext setCurrentContext:self->_eaglContext]) {
                glFinish();
                if (self->_textureCache) {
                    CVOpenGLESTextureCacheFlush(self->_textureCache, 0);
                }
                [EAGLContext setCurrentContext:nil];
            }
        };
        if (dispatch_get_specific(&kMpvRenderQueueKey) == &kMpvRenderQueueKey) {
            glDrain();
        } else {
            dispatch_sync(_renderQueue, glDrain);
        }
        return;
    }

    __weak typeof(self) weakSelf = self;
    dispatch_async(_renderQueue, ^{
        MMMpvNativeBridge *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_destroyed.load() || strongSelf->_renderingPaused.load(std::memory_order_acquire)) {
            return;
        }
        if (strongSelf->_softwarePiPActive.load(std::memory_order_acquire)) {
            strongSelf->_lastRenderedMediaTime = 0.0;
            strongSelf->_consecutiveSkippedFrames = 0;
            [strongSelf renderSoftwarePiPOnRenderQueueForce:YES];
            return;
        }
        if (!strongSelf->_eaglContext || !strongSelf->_glContextAccessAllowed.load(std::memory_order_acquire)) {
            return;
        }
        if (![EAGLContext setCurrentContext:strongSelf->_eaglContext]) {
            return;
        }
        if (strongSelf->_textureCache) {
            CVOpenGLESTextureCacheFlush(strongSelf->_textureCache, 0);
        }
        BOOL needsRebuild = (strongSelf->_fbos[0] == 0
            || strongSelf->_pixelBuffers[0] == NULL
            || (strongSelf->_desiredWidth >= 2 && strongSelf->_desiredHeight >= 2
                && (strongSelf->_width != strongSelf->_desiredWidth || strongSelf->_height != strongSelf->_desiredHeight)));
        if (needsRebuild && strongSelf->_desiredWidth >= 2 && strongSelf->_desiredHeight >= 2) {
            [strongSelf rebuildFramebuffersOnRenderQueueWidth:strongSelf->_desiredWidth
                                                       height:strongSelf->_desiredHeight];
        }
        strongSelf->_lastRenderedMediaTime = 0.0;
        strongSelf->_nextAllowedTargetTimeUs = 0;
        strongSelf->_lastSeenTargetTimeUs = 0;
        strongSelf->_consecutiveSkippedFrames = 0;
        [strongSelf renderOnRenderQueueForce:YES];
    });
}

- (void)setBackgroundSoftwarePiPMode:(BOOL)enabled
                allowGLContextAccess:(BOOL)allowGLContextAccess {
    if (_destroyed.load() || !_renderQueue || !_mpv) return;
    if (!allowGLContextAccess) {
        _glContextAccessAllowed.store(false, std::memory_order_release);
    }
    const bool currentlySw = _softwarePiPActive.load(std::memory_order_acquire);
    if ((enabled && currentlySw) || (!enabled && !currentlySw)) {
        if (!enabled && allowGLContextAccess) {
            _glContextAccessAllowed.store(true, std::memory_order_release);
        }
        if (enabled && currentlySw && _renderingPaused.load(std::memory_order_acquire)) {
            _renderingPaused.store(false, std::memory_order_release);
            [self renderIfNeeded];
        }
        return;
    }

    if (enabled) {
        if (!allowGLContextAccess) {
            // Already entered .background without switching during willResignActive: never touch EAGLContext
            // (which would trigger 0xdeadfa11); freeze video rendering while audio continues safely.
            _renderingPaused.store(true, std::memory_order_release);
            return;
        }

        NSString *prevHwdec = [self getPropertyString:@"hwdec"] ?: @"videotoolbox";
        NSString *prevTone = [self getPropertyString:@"tone-mapping"] ?: @"bt.2390";
        NSString *prevTrc = [self getPropertyString:@"target-trc"] ?: @"srgb";
        NSString *prevPrim = [self getPropertyString:@"target-prim"] ?: @"auto";
        int64_t vw = [self getPropertyInt64:@"video-params/w" defaultValue:1280];
        int64_t vh = [self getPropertyInt64:@"video-params/h" defaultValue:720];
        MMDrawableSize pipSize = MMComputeSoftwarePiPSize((int)vw, (int)vh);

        // Switch any non-software hwdec ("videotoolbox", "auto", "auto-safe") from opaque GL surfaces
        // to CPU-readable `videotoolbox-copy` so mediaserverd hardware decoding stays active in background
        // while MPV_RENDER_API_TYPE_SW reads planes.
        NSString *lowerHw = [[prevHwdec lowercaseString]
            stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        if (lowerHw.length > 0
            && ![lowerHw isEqualToString:@"no"]
            && ![lowerHw isEqualToString:@"videotoolbox-copy"])
        {
            [self setPropertyString:@"hwdec" value:@"videotoolbox-copy"];
        }
        [self setPropertyString:@"tone-mapping" value:@"bt.2390"];
        [self setPropertyString:@"target-trc" value:@"srgb"];
        [self setPropertyString:@"target-prim" value:@"bt.709"];

        __block BOOL switchedOk = NO;
        dispatch_block_t switchToSw = ^{
            if (self->_destroyed.load() || !self->_mpv) return;
            self->_savedPrePiPHwdec = [prevHwdec copy];
            self->_savedPrePiPToneMapping = [prevTone copy];
            self->_savedPrePiPTargetTrc = [prevTrc copy];
            self->_savedPrePiPTargetPrim = [prevPrim copy];
            self->_swDesiredWidth = pipSize.width;
            self->_swDesiredHeight = pipSize.height;

            if (self->_eaglContext && [EAGLContext setCurrentContext:self->_eaglContext]) {
                glFinish();
                if (self->_renderContext) {
                    mpv_render_context_set_update_callback(self->_renderContext, NULL, NULL);
                    mpv_render_context_free(self->_renderContext);
                    self->_renderContext = NULL;
                }
                // Release 4K RGBA16F GL FBOs & IOSurface textures now while GL context access is still valid,
                // reclaiming 64-128 MB before .background and ensuring destroy() never needs GL calls in background.
                [self releaseFramebuffersOnRenderQueue];
                self->_width = 0;
                self->_height = 0;
                self->_halfFloatFboActive.store(false);
                [EAGLContext setCurrentContext:nil];
            } else if (self->_renderContext) {
                mpv_render_context_set_update_callback(self->_renderContext, NULL, NULL);
                mpv_render_context_free(self->_renderContext);
                self->_renderContext = NULL;
            }

            mpv_render_param swInitParams[] = {
                { MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_SW },
                { MPV_RENDER_PARAM_INVALID, NULL },
            };
            mpv_render_context *swCtx = NULL;
            int rc = mpv_render_context_create(&swCtx, self->_mpv, swInitParams);
            if (rc >= 0 && swCtx) {
                self->_renderContext = swCtx;
                self->_glContextAccessAllowed.store(false, std::memory_order_release);
                self->_softwarePiPActive.store(true, std::memory_order_release);
                self->_renderingPaused.store(false, std::memory_order_release);
                self->_lastRenderedMediaTime = 0.0;
                self->_consecutiveSkippedFrames = 0;
                mpv_render_context_set_update_callback(
                    swCtx,
                    MMMpvRenderUpdateCallback,
                    (__bridge void *)self
                );
                [self rebuildSoftwarePiPBuffersOnRenderQueueWidth:pipSize.width height:pipSize.height];
                switchedOk = YES;
            } else {
                // Fallback: restore GL context while still in .inactive if SW context creation ever failed.
                if (self->_eaglContext && [EAGLContext setCurrentContext:self->_eaglContext]) {
                    mpv_opengl_init_params glInit = {
                        .get_proc_address = MMMpvGetGLProcAddress,
                        .get_proc_address_ctx = NULL,
                    };
                    mpv_render_param glParams[] = {
                        { MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_OPENGL },
                        { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &glInit },
                        { MPV_RENDER_PARAM_INVALID, NULL },
                    };
                    if (mpv_render_context_create(&self->_renderContext, self->_mpv, glParams) >= 0 && self->_renderContext) {
                        mpv_render_context_set_update_callback(
                            self->_renderContext,
                            MMMpvRenderUpdateCallback,
                            (__bridge void *)self
                        );
                    }
                    if (self->_desiredWidth >= 2 && self->_desiredHeight >= 2) {
                        [self rebuildFramebuffersOnRenderQueueWidth:self->_desiredWidth height:self->_desiredHeight];
                    }
                    [EAGLContext setCurrentContext:nil];
                }
                self->_softwarePiPActive.store(false, std::memory_order_release);
                self->_renderingPaused.store(true, std::memory_order_release);
            }
        };

        if (dispatch_get_specific(&kMpvRenderQueueKey) == &kMpvRenderQueueKey) {
            switchToSw();
        } else {
            dispatch_sync(_renderQueue, switchToSw);
        }

        if (!switchedOk) {
            [self setPropertyString:@"hwdec" value:prevHwdec];
            [self setPropertyString:@"tone-mapping" value:prevTone];
            [self setPropertyString:@"target-trc" value:prevTrc];
            [self setPropertyString:@"target-prim" value:prevPrim];
        } else {
            [self renderIfNeeded];
        }
        return;
    }

    // Returning from background software PiP -> foreground zero-copy OpenGL ES + Metal pipeline:
    if (!allowGLContextAccess) {
        return;
    }
    _glContextAccessAllowed.store(true, std::memory_order_release);

    __block NSString *restoreHwdec = nil;
    __block NSString *restoreTone = nil;
    __block NSString *restoreTrc = nil;
    __block NSString *restorePrim = nil;

    dispatch_block_t switchToGl = ^{
        if (self->_destroyed.load() || !self->_mpv || !self->_eaglContext) return;
        restoreHwdec = self->_savedPrePiPHwdec;
        restoreTone = self->_savedPrePiPToneMapping;
        restoreTrc = self->_savedPrePiPTargetTrc;
        restorePrim = self->_savedPrePiPTargetPrim;
        self->_savedPrePiPHwdec = nil;
        self->_savedPrePiPToneMapping = nil;
        self->_savedPrePiPTargetTrc = nil;
        self->_savedPrePiPTargetPrim = nil;

        if (self->_renderContext) {
            mpv_render_context_set_update_callback(self->_renderContext, NULL, NULL);
            mpv_render_context_free(self->_renderContext);
            self->_renderContext = NULL;
        }
        [self releaseSoftwarePiPBuffersOnRenderQueue];
        self->_softwarePiPActive.store(false, std::memory_order_release);

        if ([EAGLContext setCurrentContext:self->_eaglContext]) {
            mpv_opengl_init_params glInit = {
                .get_proc_address = MMMpvGetGLProcAddress,
                .get_proc_address_ctx = NULL,
            };
            mpv_render_param glParams[] = {
                { MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_OPENGL },
                { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &glInit },
                { MPV_RENDER_PARAM_INVALID, NULL },
            };
            int rc = mpv_render_context_create(&self->_renderContext, self->_mpv, glParams);
            if (rc >= 0 && self->_renderContext) {
                mpv_render_context_set_update_callback(
                    self->_renderContext,
                    MMMpvRenderUpdateCallback,
                    (__bridge void *)self
                );
            }
            if (self->_textureCache) {
                CVOpenGLESTextureCacheFlush(self->_textureCache, 0);
            }
            BOOL needsRebuild = (self->_fbos[0] == 0
                || self->_pixelBuffers[0] == NULL
                || (self->_desiredWidth >= 2 && self->_desiredHeight >= 2
                    && (self->_width != self->_desiredWidth || self->_height != self->_desiredHeight)));
            if (needsRebuild && self->_desiredWidth >= 2 && self->_desiredHeight >= 2) {
                [self rebuildFramebuffersOnRenderQueueWidth:self->_desiredWidth height:self->_desiredHeight];
            }
            self->_lastRenderedMediaTime = 0.0;
            self->_nextAllowedTargetTimeUs = 0;
            self->_lastSeenTargetTimeUs = 0;
            self->_consecutiveSkippedFrames = 0;
            [EAGLContext setCurrentContext:nil];
        }
    };

    if (dispatch_get_specific(&kMpvRenderQueueKey) == &kMpvRenderQueueKey) {
        switchToGl();
    } else {
        dispatch_sync(_renderQueue, switchToGl);
    }

    if (restoreHwdec.length > 0) {
        [self setPropertyString:@"hwdec" value:restoreHwdec];
    }
    if (restoreTone.length > 0) {
        [self setPropertyString:@"tone-mapping" value:restoreTone];
    }
    if (restoreTrc.length > 0) {
        [self setPropertyString:@"target-trc" value:restoreTrc];
    }
    if (restorePrim.length > 0) {
        [self setPropertyString:@"target-prim" value:restorePrim];
    }
    _renderingPaused.store(false, std::memory_order_release);
    [self renderIfNeeded];
}

- (void)renderIfNeeded {
    if (_destroyed.load() || _renderingPaused.load(std::memory_order_acquire)) return;
    __weak typeof(self) weakSelf = self;
    dispatch_async(_renderQueue, ^{
        MMMpvNativeBridge *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_renderingPaused.load(std::memory_order_acquire)) return;
        [strongSelf renderOnRenderQueueForce:YES];
    });
}

- (void)commitColorEpochAndRender:(uint64_t)epoch {
    if (_destroyed.load()) return;
    __weak typeof(self) weakSelf = self;
    dispatch_async(_renderQueue, ^{
        MMMpvNativeBridge *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_destroyed.load()) return;
        strongSelf->_committedColorEpoch.store(epoch, std::memory_order_release);
        if (strongSelf->_renderingPaused.load(std::memory_order_acquire)) return;
        [strongSelf renderOnRenderQueueForce:YES];
    });
}

- (void)updateFramePacingDisplayHz:(double)displayRefreshHz
                 effectiveVideoFps:(double)effectiveVideoFps
               nextVsyncTargetTime:(double)nextVsyncTargetSeconds {
    if (_destroyed.load()) return;
    if (std::isfinite(displayRefreshHz) && displayRefreshHz >= 30.0 && displayRefreshHz <= 240.0) {
        _displayRefreshHz.store(displayRefreshHz, std::memory_order_relaxed);
    }
    if (std::isfinite(effectiveVideoFps) && effectiveVideoFps > 0.0 && effectiveVideoFps <= 1200.0) {
        _effectiveVideoFps.store(effectiveVideoFps, std::memory_order_relaxed);
    }
    if (std::isfinite(nextVsyncTargetSeconds) && nextVsyncTargetSeconds >= 0.0) {
        _nextVsyncTargetSeconds.store(nextVsyncTargetSeconds, std::memory_order_relaxed);
    }
}

- (void)setPixelBuffer:(CVPixelBufferRef)pixelBuffer metalInUse:(BOOL)inUse {
    if (!pixelBuffer) return;
    std::lock_guard<std::mutex> guard(_ringSlotMutex);
    for (int i = 0; i < kMpvRingSlots; i++) {
        if (_pixelBuffers[i] == pixelBuffer) {
            if (inUse) {
                _slotInUse[i] += 1;
            } else {
                _slotInUse[i] = std::max(0, _slotInUse[i] - 1);
            }
            return;
        }
    }
    for (int i = 0; i < kMpvSwPiPSlots; i++) {
        if (_swPixelBuffers[i] == pixelBuffer) {
            if (inUse) {
                _swSlotInUse[i] += 1;
            } else {
                _swSlotInUse[i] = std::max(0, _swSlotInUse[i] - 1);
            }
            return;
        }
    }
}

- (void)destroy {
    bool expected = false;
    if (!_destroyed.compare_exchange_strong(expected, true)) {
        return;
    }

    {
        std::lock_guard<std::mutex> guard(_callbackMutex);
        _onFrameReady = nil;
        _onEvent = nil;
    }

    mpv_handle *mpvToDestroy = NULL;
    NSThread *eventThreadToWait = nil;
    {
        std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
        eventThreadToWait = _eventThread;
        _eventThread = nil;
        if (_mpv) {
            mpv_wakeup(_mpv);
        }
    }

    if (eventThreadToWait && NSThread.currentThread != eventThreadToWait) {
        dispatch_semaphore_wait(_eventThreadExited, dispatch_time(DISPATCH_TIME_NOW, (int64_t)(2.0 * NSEC_PER_SEC)));
    }

    if (_renderQueue) {
        dispatch_block_t glCleanup = ^{
            const bool isSwMode = self->_softwarePiPActive.load(std::memory_order_acquire);
            const bool canTouchGL = !isSwMode
                && self->_glContextAccessAllowed.load(std::memory_order_acquire)
                && self->_eaglContext != nil;
            BOOL boundGL = NO;
            if (canTouchGL) {
                boundGL = [EAGLContext setCurrentContext:self->_eaglContext];
            }
            if (self->_renderContext) {
                mpv_render_context_set_update_callback(self->_renderContext, NULL, NULL);
                if (isSwMode || boundGL) {
                    mpv_render_context_free(self->_renderContext);
                }
                self->_renderContext = NULL;
            }
            [self releaseSoftwarePiPBuffersOnRenderQueue];
            if (boundGL) {
                [self releaseFramebuffersOnRenderQueue];
                if (self->_textureCache) {
                    CFRelease(self->_textureCache);
                    self->_textureCache = NULL;
                }
                [EAGLContext setCurrentContext:nil];
            } else {
                CVPixelBufferRef toRelease[kMpvRingSlots] = { NULL };
                {
                    std::lock_guard<std::mutex> guard(self->_ringSlotMutex);
                    for (int i = 0; i < kMpvRingSlots; i++) {
                        toRelease[i] = self->_pixelBuffers[i];
                        self->_pixelBuffers[i] = NULL;
                        self->_slotInUse[i] = 0;
                    }
                }
                for (int i = 0; i < kMpvRingSlots; i++) {
                    self->_fbos[i] = 0;
                    if (self->_cvTextures[i]) {
                        CFRelease(self->_cvTextures[i]);
                        self->_cvTextures[i] = NULL;
                    }
                    if (toRelease[i]) {
                        CVPixelBufferRelease(toRelease[i]);
                    }
                }
                if (self->_textureCache) {
                    CFRelease(self->_textureCache);
                    self->_textureCache = NULL;
                }
            }
            self->_width = 0;
            self->_height = 0;
            self->_halfFloatFboActive.store(false);
            self->_softwarePiPActive.store(false, std::memory_order_release);
            self->_glContextAccessAllowed.store(false, std::memory_order_release);
            self->_eaglContext = nil;
        };
        if (dispatch_get_specific(&kMpvRenderQueueKey) == &kMpvRenderQueueKey) {
            glCleanup();
        } else {
            dispatch_sync(_renderQueue, glCleanup);
        }
    }

    {
        std::lock_guard<std::recursive_mutex> guard(_mpvMutex);
        mpvToDestroy = _mpv;
        _mpv = NULL;
    }
    if (mpvToDestroy) {
        mpv_terminate_destroy(mpvToDestroy);
    }
}

@end

#else

// ============================================================================
// Light-Simulator / Non-MPV Stub Implementation
// ============================================================================

@implementation MMMpvNativeBridge

+ (BOOL)isRuntimeAvailable {
    return NO;
}

+ (nullable NSString *)resolvedSystemSubtitleFontsDirectory {
    NSArray<NSString *> *candidateDirs = @[
        @"/System/Library/Fonts/LanguageSupport",
        @"/System/Library/Fonts/CoreUI",
        @"/System/Library/Fonts/Core",
        @"/System/Library/Fonts",
    ];
    NSFileManager *fm = [NSFileManager defaultManager];
    NSString *firstExistingDir = nil;
    for (NSString *dir in candidateDirs) {
        BOOL isDir = NO;
        if ([fm fileExistsAtPath:dir isDirectory:&isDir] && isDir) {
            if (!firstExistingDir) {
                firstExistingDir = dir;
            }
            NSString *pingFangPath = [dir stringByAppendingPathComponent:@"PingFang.ttc"];
            if ([fm fileExistsAtPath:pingFangPath]) {
                return dir;
            }
        }
    }
    return firstExistingDir;
}

- (BOOL)isHalfFloatFboActive {
    return NO;
}

- (BOOL)isNativeGpuNextActive {
    return NO;
}

- (BOOL)isBackgroundSoftwarePiPActive {
    return NO;
}

- (uint64_t)committedColorEpoch {
    return 0;
}

- (nullable instancetype)initWithRenderSize:(CGSize)size {
    (void)size;
    return nil;
}

- (void)setOptionString:(NSString *)name value:(NSString *)value {
    (void)name;
    (void)value;
}

- (void)setPropertyString:(NSString *)name value:(NSString *)value {
    (void)name;
    (void)value;
}

- (BOOL)setPropertyStringChecked:(NSString *)name value:(NSString *)value {
    (void)name;
    (void)value;
    return NO;
}

- (void)setHttpHeaderFields:(NSArray<NSString *> *)fields {
    (void)fields;
}

- (nullable NSString *)getPropertyString:(NSString *)name {
    (void)name;
    return nil;
}

- (int64_t)getPropertyInt64:(NSString *)name defaultValue:(int64_t)defaultValue {
    (void)name;
    return defaultValue;
}

- (double)getPropertyDouble:(NSString *)name defaultValue:(double)defaultValue {
    (void)name;
    return defaultValue;
}

- (BOOL)getPropertyFlag:(NSString *)name defaultValue:(BOOL)defaultValue {
    (void)name;
    return defaultValue;
}

- (void)command:(NSArray<NSString *> *)args {
    (void)args;
}

- (void)setOnFrameReady:(void (^ _Nullable)(CVPixelBufferRef))handler {
    (void)handler;
}

- (void)setOnEvent:(void (^ _Nullable)(NSString *, NSDictionary<NSString *, id> *))handler {
    (void)handler;
}

- (void)resizeDrawable:(CGSize)size {
    (void)size;
}

- (void)setRenderingPaused:(BOOL)paused {
    (void)paused;
}

- (void)setBackgroundSoftwarePiPMode:(BOOL)enabled
                allowGLContextAccess:(BOOL)allowGLContextAccess {
    (void)enabled;
    (void)allowGLContextAccess;
}

- (void)renderIfNeeded {
}

- (void)commitColorEpochAndRender:(uint64_t)epoch {
    (void)epoch;
}

- (void)updateFramePacingDisplayHz:(double)displayRefreshHz
                 effectiveVideoFps:(double)effectiveVideoFps
               nextVsyncTargetTime:(double)nextVsyncTargetSeconds {
    (void)displayRefreshHz;
    (void)effectiveVideoFps;
    (void)nextVsyncTargetSeconds;
}

- (void)setPixelBuffer:(CVPixelBufferRef)pixelBuffer metalInUse:(BOOL)inUse {
    (void)pixelBuffer;
    (void)inUse;
}

- (void)destroy {
}

@end

#endif
