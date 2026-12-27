package com.majkeylab.seliacam;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;

import static com.majkeylab.seliacam.Look.Tone.*;

/**
 * Draws each camera frame with the current look into the encoder and the preview.
 * It has its own thread because a full encoder blocks the swap until its output is read.
 */
final class Renderer implements AutoCloseable {
    interface Listener { void failed(Exception e, boolean submitted); }

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VERTEX = """
            attribute vec2 corner;
            uniform vec4 crop;
            varying vec2 uv;
            varying vec2 place;
            void main() {
                place = corner;
                uv = crop.xy + crop.zw * vec2(corner.x + 1.0, 1.0 - corner.y) * 0.5;
                gl_Position = vec4(corner, 0.0, 1.0);
            }
            """;

    // The four tone curves preserve black and white. Apply them before adjusting chroma.
    static final String GRADING = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES frame;
            uniform vec2 texel;
            uniform vec3 balance;
            uniform vec4 curve;
            uniform vec2 color;
            uniform vec2 detail;
            uniform vec4 film;
            uniform float glow;
            uniform float strength;
            uniform float phase;
            const vec3 LUMA = vec3(0.299, 0.587, 0.114);

            vec3 grade(vec3 source, vec2 uv, vec2 place, bool live) {
                vec3 c = source;
                // A background replacement must never sample neighboring camera pixels.
                if (live && detail.x > 0.0) {
                    vec3 around = texture2D(frame, uv + vec2(texel.x, 0.0)).rgb
                            + texture2D(frame, uv - vec2(texel.x, 0.0)).rgb
                            + texture2D(frame, uv + vec2(0.0, texel.y)).rgb
                            + texture2D(frame, uv - vec2(0.0, texel.y)).rgb;
                    c += dot(c - around * 0.25, LUMA) * detail.x;
                }
                // Blown highlights carry no color, so leave them white.
                float blown = smoothstep(0.9, 1.0, min(c.r, min(c.g, c.b)));
                c = clamp(c * mix(balance, vec3(1.0), blown), 0.0, 1.0);

                c += curve.x * c * (1.0 - c);
                c += curve.y * (c * c * (3.0 - 2.0 * c) - c);
                c += curve.z * c * c * c * (1.0 - c);
                vec3 dark = 1.0 - c;
                c += curve.w * c * dark * dark * dark;

                if (live && glow > 0.0) {
                    // Soft diffusion from nearby highlights without a second render pass.
                    vec2 d = texel * 4.5;
                    vec3 blur = 0.25 * (texture2D(frame, uv + d).rgb + texture2D(frame, uv - d).rgb
                            + texture2D(frame, uv + vec2(d.x, -d.y)).rgb
                            + texture2D(frame, uv + vec2(-d.x, d.y)).rgb);
                    c += glow * (1.0 - c) * blur * smoothstep(0.25, 0.95, dot(blur, LUMA));
                }
                if (film.x > 0.0) {
                    // Lift the black point and cross-fade cool shadows into warm highlights.
                    vec3 printColor = mix(vec3(0.055, 0.095, 0.16), vec3(1.0, 0.91, 0.72), c);
                    c = mix(c, printColor, film.x);
                }
                if (film.z > 0.0) {
                    if (live) {
                        vec2 shift = vec2(3.0 * texel.x, 0.0);
                        vec3 bleed = vec3(texture2D(frame, uv + shift).r, source.g,
                                texture2D(frame, uv - shift).b);
                        c += film.z * (bleed - source) * 0.65;
                    }
                    c *= 1.0 - film.z * 0.22 * step(0.5, fract(uv.y / (texel.y * 4.0)));
                }
                if (film.w > 0.0) {
                    vec2 edge = place - vec2(-1.1, 0.45);
                    float flare = 1.0 - smoothstep(0.0, 1.2, dot(edge, edge));
                    c += (1.0 - c) * vec3(1.0, 0.42, 0.12) * flare * film.w;
                }
                float y = dot(c, LUMA);
                // Yellow has similar red and green and less blue. Fade out toward orange,
                // green and neutral grays. Change chroma without shifting hue or luma.
                float yellow = min(c.r, c.g) - c.b;
                float mask = smoothstep(0.0, 0.05, yellow)
                        * (1.0 - smoothstep(0.12, 0.95, abs(c.r - c.g) / max(yellow, 0.01)));
                c = mix(vec3(y), c, color.x * (1.0 + color.y * mask));

                c *= 1.0 - detail.y * smoothstep(0.3, 2.0, dot(place, place));
                if (film.y > 0.0) {
                    // Two-pixel grains survive compression. Both targets use the same camera grid.
                    vec2 cell = floor(uv / (2.0 * texel));
                    vec2 seed = fract(cell * vec2(0.1031, 0.0973) + phase);
                    seed += dot(seed, seed.yx + 7.19);
                    float noise = fract((seed.x + seed.y) * seed.x);
                    c += (noise - 0.5) * film.y * (0.08 + 0.88 * y * (1.0 - y));
                }
                return mix(source, clamp(c, 0.0, 1.0), strength);
            }
            """;

    private static final String FRAGMENT = GRADING + """
            varying vec2 uv;
            varying vec2 place;
            void main() {
                gl_FragColor = vec4(grade(texture2D(frame, uv).rgb, uv, place, true), 1.0);
            }
            """;

    private final HandlerThread thread = new HandlerThread("Lensvia render");
    private final Handler handler;
    private final Listener listener;
    private final Size size;
    private volatile boolean closed;
    private boolean drawPending, submitted;
    private long lastTimestamp;

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface encoder = EGL14.EGL_NO_SURFACE, screen = EGL14.EGL_NO_SURFACE;
    private Size previewSize;
    private SurfaceTexture camera;
    private Surface input;
    private int program, texture, crop, phase, frameIndex;
    private EGLSurface analysis = EGL14.EGL_NO_SURFACE;
    private MotionLayer layer;
    private volatile MotionWorker worker;
    private volatile boolean motionFailed;
    private volatile Reaction replacement;
    private android.content.Context app;
    private Motion motion;
    private Settings settings;
    private Look look;
    private final float[] matrix = new float[16];
    // glVertexAttribPointer reads the client buffer on every draw.
    private final FloatBuffer corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();

    Renderer(Size size, Surface output, Look look, Reaction replacement, Listener listener) throws IOException {
        this.size = size;
        this.replacement = replacement;
        this.listener = listener;
        thread.start();
        handler = new Handler(thread.getLooper());
        CountDownLatch done = new CountDownLatch(1);
        Exception[] error = new Exception[1];
        handler.post(() -> {
            try {
                open(output);
                apply(look);
            } catch (IOException | RuntimeException e) {
                error[0] = e;
            } finally {
                done.countDown();
            }
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error[0] = e;
        }
        if (error[0] != null) {
            close();
            throw new IOException("Graphics unavailable", error[0]);
        }
    }

    Surface input() { return input; }

    Reaction replacement() { return replacement; }

    void look(Look value) { handler.post(() -> { if (!closed) apply(value); }); }

    void motion(android.content.Context app, Motion value, Settings settings) {
        handler.post(() -> {
            if (closed) return;
            MotionWorker.Playback active = worker == null ? null : worker.playing;
            if (worker == null && replacement != null) active = new MotionWorker.Playback(replacement, null, null);
            boolean resume = active != null && !active.reaction.expired(SystemClock.elapsedRealtime());
            dropMotion();
            this.app = app;
            this.settings = settings;
            motion = value;
            motionFailed = false;
            if (resume || !motion.bindings.isEmpty()) openMotion();
            if (resume && worker != null) worker.resume(active);
        });
    }

    void play(Motion.Trigger trigger, Motion.Effect effect) {
        handler.post(() -> {
            if (closed || motion == null) return;
            if (effect == Motion.Effect.OFF && (motion.bindings.isEmpty() || worker == null)) {
                replacement = null;
                dropMotion();
            }
            else {
                if (layer == null && effect != Motion.Effect.OFF) openMotion();
                if (worker != null) worker.play(trigger, effect);
            }
        });
    }

    void resetBackground() {
        handler.post(() -> {
            if (!closed && worker != null) worker.resetBackground();
        });
    }

    boolean motionError() {
        MotionWorker current = worker;
        return motionFailed || (current != null && current.error);
    }

    boolean gifError() {
        MotionWorker current = worker;
        return current != null && SystemClock.elapsedRealtime() < current.gifErrorUntil;
    }

    Motion.Trigger lastTrigger() {
        MotionWorker current = worker;
        return current == null || SystemClock.elapsedRealtime() - current.recognizedAt > 2000 ? null : current.last;
    }

    int analyzed() {
        MotionWorker current = worker;
        return current == null ? 0 : current.analyzed;
    }

    private void openMotion() {
        try {
            boolean swap = settings.rotation % 180 != 0;
            int w = swap ? size.getHeight() : size.getWidth();
            int h = swap ? size.getWidth() : size.getHeight();
            float scale = 384f / Math.max(w, h);
            layer = new MotionLayer(corners, settings.rotation, settings.mirror, (float)w / h);
            layer.apply(look, size);
            worker = new MotionWorker(app, motion, Math.max(4, Math.round(w * scale / 4) * 4),
                    Math.max(4, Math.round(h * scale / 4) * 4));
            motionFailed = false;
            if (Motion.supported()) {
                try { analysis = window(worker.reader.getSurface()); }
                catch (IOException | RuntimeException unavailable) { motionFailed = worker.error = true; }
            }
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            motionFailed = true;
            dropMotion();
        } finally {
            GLES20.glUseProgram(program);
        }
    }

    private void dropMotion() {
        if (analysis != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, analysis);
            analysis = EGL14.EGL_NO_SURFACE;
        }
        if (worker != null) worker.close();
        worker = null;
        if (layer != null) layer.release();
        layer = null;
    }

    static Size previewSize(Size video, int width, int height) {
        float scale = Math.min(1f, Math.min((float)width / video.getWidth(), (float)height / video.getHeight()));
        return new Size(Math.max(1, Math.round(video.getWidth() * scale)),
                Math.max(1, Math.round(video.getHeight() * scale)));
    }

    /** The UI owns this surface. Removing it leaves the encoder running. */
    void preview(Capture.Preview value) {
        handler.post(() -> {
            if (closed) return;
            dropPreview();
            if (value == null || !value.surface.isValid()) return;
            try {
                // Render just the pixels the phone can show. Keep the encoder at full size.
                previewSize = previewSize(size, value.width, value.height);
                value.texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
                screen = window(value.surface);
                current(screen);
                // The screen may stop reading at any time. Replace its frames instead of waiting.
                EGL14.eglSwapInterval(display, 0);
                current(encoder);
            } catch (IOException | RuntimeException e) {
                dropPreview();
            }
        });
    }

    private void open(Surface output) throws IOException {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        check(EGL14.eglInitialize(display, version, 0, version, 1));
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        check(EGL14.eglChooseConfig(display, new int[]{
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        }, 0, configs, 0, 1, count, 0) && count[0] > 0);
        config = configs[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        check(context != EGL14.EGL_NO_CONTEXT);
        encoder = window(output);
        current(encoder);

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX));
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        GLES20.glBindAttribLocation(program, 0, "corner");
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) throw new IOException(GLES20.glGetProgramInfoLog(program));
        GLES20.glUseProgram(program);
        crop = GLES20.glGetUniformLocation(program, "crop");
        phase = GLES20.glGetUniformLocation(program, "phase");
        corners.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        int corner = GLES20.glGetAttribLocation(program, "corner");
        GLES20.glEnableVertexAttribArray(corner);
        GLES20.glVertexAttribPointer(corner, 2, GLES20.GL_FLOAT, false, 0, corners);

        int[] names = new int[1];
        GLES20.glGenTextures(1, names, 0);
        texture = names[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        for (int filter : new int[]{GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER}) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, filter, GLES20.GL_LINEAR);
        }
        for (int wrap : new int[]{GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T}) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, wrap, GLES20.GL_CLAMP_TO_EDGE);
        }
        camera = new SurfaceTexture(texture);
        camera.setDefaultBufferSize(size.getWidth(), size.getHeight());
        camera.setOnFrameAvailableListener(t -> {
            if (closed || drawPending) return;
            drawPending = true;
            handler.post(this::draw);
        }, handler);
        input = new Surface(camera);
    }

    static int shader(int type, String source) throws IOException {
        int id = GLES20.glCreateShader(type);
        GLES20.glShaderSource(id, source);
        GLES20.glCompileShader(id);
        int[] status = new int[1];
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IOException(GLES20.glGetShaderInfoLog(id));
        return id;
    }

    private void apply(Look look) {
        this.look = look;
        if (layer != null) layer.apply(look, size);
        applyLook(program, look, size);
    }

    static void applyLook(int program, Look look, Size size) {
        GLES20.glUseProgram(program);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "texel"),
                1f / size.getWidth(), 1f / size.getHeight());
        int balance = GLES20.glGetUniformLocation(program, "balance");
        int curve = GLES20.glGetUniformLocation(program, "curve");
        int color = GLES20.glGetUniformLocation(program, "color");
        int detail = GLES20.glGetUniformLocation(program, "detail");
        int film = GLES20.glGetUniformLocation(program, "film");
        int glow = GLES20.glGetUniformLocation(program, "glow");
        int strength = GLES20.glGetUniformLocation(program, "strength");
        float warm = look.get(TEMPERATURE) / 100f, tint = look.get(TINT) / 100f;
        float red = 1 + .18f * warm + .04f * tint, green = 1 - .1f * tint, blue = 1 - .25f * warm + .04f * tint;
        float luma = .299f * red + .587f * green + .114f * blue;
        GLES20.glUniform3f(balance, red / luma, green / luma, blue / luma);
        GLES20.glUniform4f(curve, look.get(BRIGHTNESS) / 100f, look.get(CONTRAST) / 100f,
                look.get(HIGHLIGHTS) / 100f, look.get(SHADOWS) / 100f);
        GLES20.glUniform2f(color, 1 + look.get(SATURATION) / 100f, look.get(YELLOW) / 100f);
        GLES20.glUniform2f(detail, look.get(SHARPNESS) / 50f, look.get(VIGNETTE) / 125f);
        GLES20.glUniform4f(film, look.get(RETRO) / 100f, look.get(GRAIN) / 100f,
                look.get(VHS) / 100f, look.get(LEAK) / 100f);
        GLES20.glUniform1f(glow, look.get(GLOW) / 100f);
        GLES20.glUniform1f(strength, look.strength / 100f);
    }

    private void draw() {
        drawPending = false;
        if (closed) return;
        try {
            camera.updateTexImage();
            long timestamp = camera.getTimestamp();
            if (submitted && timestamp == lastTimestamp) return;
            frameIndex = (frameIndex + 317) % 1024;
            GLES20.glUniform1f(phase, frameIndex / 1024f);
            // The matrix also rotates the sensor upright. The receiver expects raw sensor
            // orientation, so keep only the valid buffer area that the matrix describes.
            camera.getTransformMatrix(matrix);
            float left = matrix[12] + Math.min(0, matrix[0]) + Math.min(0, matrix[4]);
            float top = matrix[13] + Math.min(0, matrix[1]) + Math.min(0, matrix[5]);
            float w = Math.abs(matrix[0]) + Math.abs(matrix[4]);
            float h = Math.abs(matrix[1]) + Math.abs(matrix[5]);
            GLES20.glUniform4f(crop, left, top, w, h);
            if (layer != null) {
                long now = SystemClock.elapsedRealtime();
                try {
                    MotionWorker.Playback active = worker.playing;
                    replacement = active != null && active.reaction.replacesVideo(now) ? active.reaction : null;
                    layer.prepare(active, now, left, top, w, h, !motionFailed, frameIndex / 1024f);
                    if (!motionFailed && worker.request(now)) {
                        current(analysis);
                        GLES20.glViewport(0, 0, worker.width, worker.height);
                        layer.sample();
                        check(EGL14.eglSwapBuffers(display, analysis));
                        current(encoder);
                    }
                } catch (IOException | RuntimeException unavailable) {
                    current(encoder);
                    motionFailed = worker.error = true;
                    layer.prepare(worker.playing, now, left, top, w, h, false, frameIndex / 1024f);
                }
                GLES20.glUseProgram(program);
            }
            output(size);
            EGLExt.eglPresentationTimeANDROID(display, encoder, timestamp);
            check(EGL14.eglSwapBuffers(display, encoder));
            submitted = true;
            lastTimestamp = timestamp;
            if (screen == EGL14.EGL_NO_SURFACE) return;
            try {
                current(screen);
                output(previewSize);
                check(EGL14.eglSwapBuffers(display, screen));
                current(encoder);
            } catch (IOException gone) {
                dropPreview();
            }
        } catch (IOException | RuntimeException e) {
            if (!closed) {
                closed = true;
                listener.failed(e, submitted);
            }
        }
    }

    private void output(Size target) {
        GLES20.glViewport(0, 0, target.getWidth(), target.getHeight());
        if (layer == null && replacement != null && !replacement.expired(SystemClock.elapsedRealtime())) {
            GLES20.glClearColor(.035f, .05f, .12f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            return;
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        if (layer != null) {
            layer.composite(Math.min(target.getWidth(), target.getHeight()));
            GLES20.glUseProgram(program);
        }
    }

    private EGLSurface window(Surface target) throws IOException {
        EGLSurface surface = EGL14.eglCreateWindowSurface(display, config, target, new int[]{EGL14.EGL_NONE}, 0);
        check(surface != null && surface != EGL14.EGL_NO_SURFACE);
        return surface;
    }

    private void current(EGLSurface surface) throws IOException {
        check(EGL14.eglMakeCurrent(display, surface, surface, context));
    }

    private void dropPreview() {
        EGL14.eglMakeCurrent(display, encoder, encoder, context);
        if (screen != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, screen);
        screen = EGL14.EGL_NO_SURFACE;
    }

    private static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("EGL error 0x" + Integer.toHexString(EGL14.eglGetError()));
    }

    /** Release the encoder first. That unblocks a swap that waits for it. */
    @Override public void close() {
        closed = true;
        handler.post(() -> {
            dropMotion();
            if (input != null) input.release();
            if (camera != null) camera.release();
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (screen != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, screen);
                if (encoder != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, encoder);
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
                EGL14.eglTerminate(display);
                EGL14.eglReleaseThread();
            }
        });
        thread.quitSafely();
    }
}
