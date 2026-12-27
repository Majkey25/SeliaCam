package com.majkeylab.seliacam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Movie;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Random;

import static com.majkeylab.seliacam.Motion.Effect;
import static com.majkeylab.seliacam.Motion.Trigger;

/** Owns model instances, the analysis surface and GIF decoder for exactly one capture. */
@SuppressWarnings("deprecation")
final class MotionWorker implements AutoCloseable {
    static final class Texture {
        final ByteBuffer pixels;
        final int width, height;

        Texture(int width, int height) {
            this.width = width;
            this.height = height;
            pixels = ByteBuffer.allocateDirect(width * height * 4);
        }
    }

    static final class Playback {
        final Reaction reaction;
        volatile Texture texture;
        Playback(Effect effect, Texture texture) {
            this(new Reaction(effect, SystemClock.elapsedRealtime()), texture);
        }
        Playback(Reaction reaction, Texture texture) {
            this.texture = texture;
            this.reaction = reaction;
        }
    }

    final ImageReader reader;
    final int width, height;
    private final Context context;
    private final HandlerThread thread = new HandlerThread("Lensvia vision");
    private final Handler handler;
    private final Motion config;
    private final ByteBuffer rgba;
    private final Background background;
    private final Random random = new Random();
    private Vision vision;
    private Movie gif;
    private Bitmap canvas;
    private Effect previous;
    private long blockedUntil, lastMask, nextMask;
    private volatile long nextFrame;
    private volatile boolean busy, closed, needMask;
    volatile boolean error;
    volatile long gifErrorUntil;
    volatile Playback playing;
    volatile Trigger last;
    volatile long recognizedAt;
    volatile int analyzed;

    MotionWorker(Context context, Motion config, int width, int height) {
        this.context = context;
        this.config = config;
        this.width = width;
        this.height = height;
        background = new Background(width, height);
        rgba = ByteBuffer.allocateDirect(width * height * 4);
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
        thread.start();
        handler = new Handler(thread.getLooper());
        reader.setOnImageAvailableListener(this::receive, handler);
    }

    boolean request(long now) {
        if (closed || busy || now < nextFrame || error || !Motion.supported()
                || (!config.hands && !config.face && !needMask)) return false;
        busy = true;
        return true;
    }

    void resumeDust(Reaction dust) {
        playing = new Playback(dust, null);
        needMask = true;
    }

    void resetBackground() {
        // A zoom slider can send many updates. Keep the models and GL program alive.
        handler.post(() -> {
            background.clear();
            nextMask = 0;
            if (needMask && playing != null) playing.texture = null;
        });
    }

    void play(Trigger trigger, Effect effect) {
        handler.post(() -> {
            if (closed) return;
            begin(trigger, effect, SystemClock.elapsedRealtime());
        });
    }

    private void begin(Trigger trigger, Effect effect, long now) {
        handler.removeCallbacks(drawGif);
        gif = null;
        needMask = false;
        if (effect == Effect.OFF) {
            playing = null;
            blockedUntil = now + 800;
            return;
        }
        if (effect == Effect.RANDOM) effect = Reaction.random(random, previous);
        previous = effect;
        Texture texture = null;
        if (effect == Effect.GIF) {
            try {
                gif = Motion.movie(context, trigger);
                texture = gifFrame(0);
            } catch (IOException | RuntimeException invalid) {
                gifFailed();
                return;
            }
        } else if (effect != Effect.CONFETTI) {
            needMask = true;
            if (background.detected && now - lastMask < 900) texture = plate();
        }
        playing = new Playback(effect, texture);
        blockedUntil = now + Math.max(1700, playing.reaction.duration + 450);
        if (gif != null) handler.postDelayed(drawGif, 66);
    }

    private Texture gifFrame(long time) {
        if (canvas == null) canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        canvas.eraseColor(0xff0a1016);
        Canvas c = new Canvas(canvas);
        float s = Math.min((float)width / gif.width(), (float)height / gif.height());
        c.translate((width - s * gif.width()) / 2, (height - s * gif.height()) / 2);
        c.scale(s, s);
        gif.setTime((int)(time % gif.duration()));
        gif.draw(c, 0, 0);
        Texture texture = new Texture(width, height);
        canvas.copyPixelsToBuffer(texture.pixels);
        texture.pixels.flip();
        return texture;
    }

    private final Runnable drawGif = new Runnable() {
        public void run() {
            if (closed || gif == null) return;
            long now = SystemClock.elapsedRealtime();
            if (playing == null || playing.reaction.expired(now)) {
                gif = null;
                playing = null;
                return;
            }
            try {
                playing.texture = gifFrame(now - playing.reaction.start);
                handler.postDelayed(this, 66);
            } catch (RuntimeException e) { gifFailed(); }
        }
    };

    private Texture plate() {
        Texture texture = new Texture(background.width, background.height);
        background.write(texture.pixels);
        return texture;
    }

    private void receive(ImageReader source) {
        if (closed || android.os.Build.VERSION.SDK_INT < 24) return;
        long now = SystemClock.elapsedRealtime();
        try {
            try (Image image = source.acquireLatestImage()) {
                if (image == null) return;
                Image.Plane plane = image.getPlanes()[0];
                if (plane.getPixelStride() != 4) throw new IllegalStateException("Expected RGBA");
                ByteBuffer input = plane.getBuffer();
                rgba.clear();
                for (int y = 0; y < height; y++) {
                    int offset = y * plane.getRowStride();
                    input.limit(offset + width * 4).position(offset);
                    rgba.put(input);
                }
                rgba.flip();
            }
            if (vision == null) vision = new Vision(context);
            if (playing != null && playing.reaction.expired(now)) {
                playing = null;
                needMask = false;
            }
            if (now >= blockedUntil && (config.hands || config.face)) {
                Trigger trigger = vision.recognize(config, rgba.duplicate(), width, height, now);
                Effect effect = config.bindings.get(trigger);
                if (effect != null && (playing == null || playing.reaction.effect != Effect.DUST
                        || effect == Effect.RETURN || effect == Effect.BOTH)) {
                    last = trigger;
                    recognizedAt = now;
                    begin(trigger, effect, now);
                }
            }
            if (needMask || now >= nextMask && config.mask) {
                vision.segment(background, rgba.duplicate(), width, height);
                lastMask = now;
                nextMask = now + 550;
                if (needMask && background.detected) playing.texture = plate();
            }
            analyzed++;
        } catch (RuntimeException | LinkageError e) {
            error = true;
        } finally {
            // At most one frame in flight, with headroom for the encoder on slow devices.
            long cost = SystemClock.elapsedRealtime() - now;
            nextFrame = now + Math.max(needMask ? 75 : config.hands ? 95 : 155, cost + cost / 3);
            busy = false;
        }
    }

    private void gifFailed() {
        gifErrorUntil = SystemClock.elapsedRealtime() + 2500;
        playing = null;
        gif = null;
        needMask = false;
    }

    @Override public void close() {
        closed = true;
        reader.setOnImageAvailableListener(null, null);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> {
            reader.close();
            if (canvas != null) canvas.recycle();
            if (vision != null && android.os.Build.VERSION.SDK_INT >= 24) {
                try { vision.close(); }
                catch (RuntimeException | LinkageError ignored) { }
            }
        });
        thread.quitSafely();
    }
}
