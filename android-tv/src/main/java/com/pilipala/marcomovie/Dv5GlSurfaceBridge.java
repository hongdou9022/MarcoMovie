package com.pilipala.marcomovie;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Zero-copy OpenGL ES 2.0 SurfaceTexture bridge for Dolby Vision Profile 5 (IPT-PQ-C2) streams on
 * Android TVs without a native hardware {@code video/dolby-vision} Profile 5 decoder.
 *
 * <p>Hardware {@code video/hevc} MediaCodec decoders (e.g. Amlogic {@code
 * OMX.amlogic.hevc.decoder.awesome}) decode full 4K 60fps streams directly into this bridge's
 * {@link SurfaceTexture} GraphicBuffers with zero CPU copies. Each decoded frame is drawn in a
 * single GPU fragment pass directly onto the display {@link Surface}, inverting the BT.709
 * YCbCr->RGB matrix applied to raw IPT-PQ-C2 planes and reshaping to natural BT.709/BT.1886 SDR
 * using a zero-{@code pow()} rational ST.2084 PQ approximation.
 */
final class Dv5GlSurfaceBridge implements SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "Dv5GlSurfaceBridge";
    private static final long INIT_TIMEOUT_MS = 1800L;
    private static final long RELEASE_TIMEOUT_MS = 700L;

    static final String VERTEX_SHADER =
            "attribute vec4 aPosition;\n"
                    + "attribute vec2 aTexCoord;\n"
                    + "uniform mat4 uTexMatrix;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    gl_Position = aPosition;\n"
                    + "    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;\n"
                    + "}\n";

    static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
                    + "precision highp float;\n"
                    + "#else\n"
                    + "precision mediump float;\n"
                    + "#endif\n"
                    + "uniform samplerExternalOES uTexture;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "    vec3 src = texture2D(uTexture, vTexCoord).rgb;\n"
                    + "    vec3 x = clamp(vec3(\n"
                    + "        0.304034 * src.r + 0.584390 * src.g + 0.111575 * src.b,\n"
                    + "        0.292256 * src.r + 0.698590 * src.g + 0.009154 * src.b,\n"
                    + "       -0.129580 * src.r + 1.010039 * src.g + 0.119541 * src.b\n"
                    + "    ), 0.0, 1.0);\n"
                    + "    vec3 x2 = x * x;\n"
                    + "    vec3 w = (2.455651 * x + 4.599681 * x2) / max(0.242064 + 6.674122 * x - 3.075523 * x2, vec3(1e-3));\n"
                    + "    vec3 w2 = w * w;\n"
                    + "    vec3 lms = w2 * w2 * w2;\n"
                    + "    vec3 rgb = max(vec3(\n"
                    + "         6.173363 * lms.x - 5.320381 * lms.y + 0.147018 * lms.z,\n"
                    + "        -1.324311 * lms.x + 2.560226 * lms.y - 0.235915 * lms.z,\n"
                    + "        -0.011817 * lms.x - 0.264672 * lms.y + 1.276489 * lms.z\n"
                    + "    ), vec3(0.0));\n"
                    + "    float peak = max(max(rgb.r, rgb.g), rgb.b);\n"
                    + "    float invTone = 1.0 / (1.0 + peak * 0.65);\n"
                    + "    vec3 sdr = clamp(rgb * invTone, 0.0, 1.0);\n"
                    + "    vec3 s2 = sqrt(sdr);\n"
                    + "    vec3 outRgb = clamp(s2 * (1.206914 + 0.146921 * sdr) - 0.352007 * sdr, 0.0, 1.0);\n"
                    + "    gl_FragColor = vec4(outRgb, 1.0);\n"
                    + "}\n";

    private static final float[] QUAD_POS = {
        -1.0f, -1.0f, 1.0f, -1.0f,
        -1.0f, 1.0f, 1.0f, 1.0f,
    };

    private static final float[] QUAD_TEX = {
        0.0f, 0.0f,
        1.0f, 0.0f,
        0.0f, 1.0f,
        1.0f, 1.0f,
    };

    private final Surface displaySurface;
    private final HandlerThread glThread;
    private final Handler glHandler;
    private final float[] stMatrix = new float[16];
    private final int[] queryDim = new int[1];

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program;
    private int oesTexId;
    private int aPositionLoc = -1;
    private int aTexCoordLoc = -1;
    private int uTexMatrixLoc = -1;
    private int uTextureLoc = -1;
    private FloatBuffer posBuf;
    private FloatBuffer texBuf;
    private SurfaceTexture surfaceTexture;
    private volatile Surface decoderSurface;
    private volatile int fallbackWidth;
    private volatile int fallbackHeight;
    private volatile boolean released;
    private long fpsWindowStartMs;
    private int fpsFrameCount;
    private long drawTimeAccumNs;
    private int lastViewportW;
    private int lastViewportH;
    private boolean firstFrameLogged;

    private Dv5GlSurfaceBridge(Surface displaySurface) {
        this.displaySurface = displaySurface;
        this.glThread = new HandlerThread("dv5-gl-reshape", Process.THREAD_PRIORITY_DISPLAY);
        this.glThread.start();
        this.glHandler = new Handler(this.glThread.getLooper());
    }

    static Dv5GlSurfaceBridge create(Surface displaySurface) {
        if (displaySurface == null || !displaySurface.isValid()) return null;
        final Dv5GlSurfaceBridge bridge = new Dv5GlSurfaceBridge(displaySurface);
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = new boolean[1];
        bridge.glHandler.post(
                () -> {
                    try {
                        ok[0] = bridge.initGlOnThread();
                    } catch (Throwable err) {
                        AppLog.w(TAG, "EGL/GL init failed", err);
                        bridge.cleanupGlOnThread();
                    } finally {
                        latch.countDown();
                    }
                });
        try {
            if (!latch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) || !ok[0]) {
                bridge.release();
                return null;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            bridge.release();
            return null;
        }
        return bridge;
    }

    Surface getDecoderSurface() {
        return decoderSurface;
    }

    Surface getDisplaySurface() {
        return displaySurface;
    }

    void setViewportSize(int width, int height) {
        if (width > 0 && height > 0) {
            fallbackWidth = width;
            fallbackHeight = height;
        }
    }

    private boolean initGlOnThread() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false;
        int[] version = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false;

        int[] attribList = {
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
                || numConfigs[0] <= 0) {
            return false;
        }
        int[] contextAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext =
                EGL14.eglCreateContext(
                        eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false;

        int[] surfaceAttribs = {EGL14.EGL_NONE};
        eglSurface =
                EGL14.eglCreateWindowSurface(
                        eglDisplay, configs[0], displaySurface, surfaceAttribs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false;
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false;
        // Media3 + SurfaceFlinger already pace frames via eglPresentationTimeANDROID; disable
        // redundant swapInterval=1 blocking so Mali-G31 never misses a 60Hz vsync boundary.
        EGL14.eglSwapInterval(eglDisplay, 0);

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER);
        if (program == 0) return false;

        aPositionLoc = GLES20.glGetAttribLocation(program, "aPosition");
        aTexCoordLoc = GLES20.glGetAttribLocation(program, "aTexCoord");
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uTextureLoc = GLES20.glGetUniformLocation(program, "uTexture");

        posBuf =
                ByteBuffer.allocateDirect(QUAD_POS.length * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
        posBuf.put(QUAD_POS).position(0);

        texBuf =
                ByteBuffer.allocateDirect(QUAD_TEX.length * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
        texBuf.put(QUAD_TEX).position(0);

        int[] texIds = new int[1];
        GLES20.glGenTextures(1, texIds, 0);
        oesTexId = texIds[0];
        if (oesTexId == 0) return false;
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE);

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glDisable(GLES20.GL_DITHER);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glUniform1i(uTextureLoc, 0);
        posBuf.position(0);
        GLES20.glEnableVertexAttribArray(aPositionLoc);
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf);
        texBuf.position(0);
        GLES20.glEnableVertexAttribArray(aTexCoordLoc);
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf);

        surfaceTexture = new SurfaceTexture(oesTexId);
        if (Build.VERSION.SDK_INT >= 21) {
            surfaceTexture.setOnFrameAvailableListener(this, glHandler);
        } else {
            surfaceTexture.setOnFrameAvailableListener(this);
        }
        decoderSurface = new Surface(surfaceTexture);
        fpsWindowStartMs = SystemClock.elapsedRealtime();
        AppLog.i(TAG, "zero-copy DV5 GL surface bridge initialized");
        return true;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) return 0;
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            AppLog.w(TAG, "shader compile failed: " + GLES20.glGetShaderInfoLog(shader));
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static int buildProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        if (vs == 0) return 0;
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        if (fs == 0) {
            GLES20.glDeleteShader(vs);
            return 0;
        }
        int prog = GLES20.glCreateProgram();
        if (prog == 0) {
            GLES20.glDeleteShader(vs);
            GLES20.glDeleteShader(fs);
            return 0;
        }
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (linked[0] == 0) {
            AppLog.w(TAG, "program link failed: " + GLES20.glGetProgramInfoLog(prog));
            GLES20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        if (released || st == null || eglDisplay == EGL14.EGL_NO_DISPLAY) return;
        try {
            long frameStartNs = SystemClock.elapsedRealtimeNanos();
            st.updateTexImage();
            st.getTransformMatrix(stMatrix);

            int w = 0;
            int h = 0;
            if (EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, queryDim, 0)) {
                w = queryDim[0];
            }
            if (EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, queryDim, 0)) {
                h = queryDim[0];
            }
            if (w <= 0) w = fallbackWidth;
            if (h <= 0) h = fallbackHeight;
            if (w <= 0 || h <= 0) return;

            if (w != lastViewportW || h != lastViewportH) {
                GLES20.glViewport(0, 0, w, h);
                lastViewportW = w;
                lastViewportH = h;
            }
            GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

            long tsNs = st.getTimestamp();
            if (tsNs > 0L && Build.VERSION.SDK_INT >= 18) {
                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, tsNs);
            }
            EGL14.eglSwapBuffers(eglDisplay, eglSurface);

            drawTimeAccumNs += Math.max(0L, SystemClock.elapsedRealtimeNanos() - frameStartNs);
            fpsFrameCount++;
            long now = SystemClock.elapsedRealtime();
            if (!firstFrameLogged) {
                firstFrameLogged = true;
                AppLog.i(TAG, "first DV5 GL frame rendered viewport=" + w + "x" + h);
            }
            long dt = now - fpsWindowStartMs;
            if (dt >= 5000L) {
                float fps = (fpsFrameCount * 1000.0f) / Math.max(1L, dt);
                float avgDrawMs =
                        fpsFrameCount > 0 ? (drawTimeAccumNs / 1_000_000.0f) / fpsFrameCount : 0f;
                AppLog.i(
                        TAG,
                        String.format(
                                java.util.Locale.US,
                                "zero-copy DV5 GL fps=%.1f drawMs=%.2f viewport=%dx%d",
                                fps,
                                avgDrawMs,
                                w,
                                h));
                fpsWindowStartMs = now;
                fpsFrameCount = 0;
                drawTimeAccumNs = 0L;
            }
        } catch (Throwable err) {
            if (!released) {
                AppLog.w(TAG, "DV5 GL frame render error", err);
            }
        }
    }

    private void cleanupGlOnThread() {
        try {
            if (surfaceTexture != null) {
                surfaceTexture.setOnFrameAvailableListener(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (decoderSurface != null) {
                decoderSurface.release();
                decoderSurface = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (surfaceTexture != null) {
                surfaceTexture.release();
                surfaceTexture = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (oesTexId != 0) {
                GLES20.glDeleteTextures(1, new int[] {oesTexId}, 0);
                oesTexId = 0;
            }
            if (program != 0) {
                GLES20.glDeleteProgram(program);
                program = 0;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                    eglSurface = EGL14.EGL_NO_SURFACE;
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                    eglContext = EGL14.EGL_NO_CONTEXT;
                }
                EGL14.eglTerminate(eglDisplay);
                eglDisplay = EGL14.EGL_NO_DISPLAY;
            }
        } catch (Throwable ignored) {
        }
    }

    void release() {
        if (released) return;
        released = true;
        final CountDownLatch latch = new CountDownLatch(1);
        boolean posted =
                glHandler.post(
                        () -> {
                            try {
                                cleanupGlOnThread();
                            } finally {
                                latch.countDown();
                            }
                        });
        if (posted) {
            try {
                latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (Build.VERSION.SDK_INT >= 18) {
            glThread.quitSafely();
        } else {
            glThread.quit();
        }
    }
}
