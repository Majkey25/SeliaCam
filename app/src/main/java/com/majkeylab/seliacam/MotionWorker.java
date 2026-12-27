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
        final Movie gif;
        volatile Texture texture;
        Playback(Reaction reaction, Movie gif, Texture texture) {
            this.texture = texture;
            this.gif = gif;
            this.reaction = reaction;
        }

        void updateMask(Background background) {
            if (!background.detected) {
                texture = null;
                return;
            }
            Texture plate = new Texture(background.width, background.height);
            background.write(plate.pixels);
            texture = plate;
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

    void resume(Playback active) {
        // The new viewport invalidates a mask. A GIF can keep showing its last frame.
        start(new Playback(active.reaction, active.gif, active.gif == null ? null : active.texture));
        if (active.reaction.effect == Effect.GIF && active.gif == null) {
            // Reconnects carry only timing and a trigger. Stay opaque while reloading.
            handler.post(() -> {
                Reaction r = active.reaction;
                if (closed || r.expired(SystemClock.elapsedRealtime())) return;
                try {
                    Movie movie = Motion.movie(context, r.gifTrigger);
                    start(new Playback(r, movie, gifFrame(movie, SystemClock.elapsedRealtime() - r.start)));
                } catch (IOException | RuntimeException missing) {
                    gifErrorUntil = SystemClock.elapsedRealtime() + 2500;
                }
            });
        }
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
        if (effect == Effect.OFF) {
            handler.removeCallbacks(drawGif);
            needMask = false;
            playing = null;
            blockedUntil = now + 800;
            return;
        }
        if (playing != null && playing.reaction.effect == Effect.DUST) {
            effect = Reaction.automatic(effect, true);
            if (effect == null) return;
        }
        if (effect == Effect.RANDOM) effect = Reaction.random(random, previous);
        Movie gif = null;
        Texture texture = null;
        if (effect == Effect.GIF) {
            try {
                gif = Motion.movie(context, trigger);
                texture = gifFrame(gif, 0);
            } catch (IOException | RuntimeException invalid) {
                gifErrorUntil = SystemClock.elapsedRealtime() + 2500;
                return;
            }
        }
        long start = SystemClock.elapsedRealtime();
        // Give a cold segmenter a short head start before dissolving the whole room.
        if (effect != Effect.GIF && effect != Effect.CONFETTI && effect != Effect.RETURN
                && Motion.supported() && !error && (lastMask == 0 || start - lastMask >= 900)) start += 600;
        start(new Playback(new Reaction(effect, start, trigger), gif, texture));
    }

    private void start(Playback next) {
        handler.removeCallbacks(drawGif);
        previous = next.reaction.effect;
        needMask = previous != Effect.GIF && previous != Effect.CONFETTI;
        if (needMask && !error && SystemClock.elapsedRealtime() - lastMask < 900) next.updateMask(background);
        blockedUntil = next.reaction.start + Math.max(1700, next.reaction.duration + 450);
        playing = next;
        if (next.gif != null) {
            gifErrorUntil = 0;
            handler.postDelayed(drawGif, 66);
        }
    }

    private Texture gifFrame(Movie gif, long time) {
        if (canvas == null) canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        canvas.eraseColor(0xff0a1016);
        Canvas c = new Canvas(canvas);
        float s = Math.min((float)width / gif.width(), (float)height / gif.height());
        c.translate((width - s * gif.width()) / 2, (height - s * gif.height()) / 2);
        c.scale(s, s);
        // A retiring worker may still be drawing during a rotation.
        synchronized (gif) {
            gif.setTime((int)(time % gif.duration()));
            gif.draw(c, 0, 0);
        }
        Texture texture = new Texture(width, height);
        canvas.copyPixelsToBuffer(texture.pixels);
        texture.pixels.flip();
        return texture;
    }

    private final Runnable drawGif = new Runnable() {
        public void run() {
            if (closed || playing == null || playing.gif == null) return;
            long now = SystemClock.elapsedRealtime();
            if (playing.reaction.expired(now)) {
                playing = null;
                return;
            }
            try {
                playing.texture = gifFrame(playing.gif, now - playing.reaction.start);
                handler.postDelayed(this, 66);
            } catch (RuntimeException e) {
                // Keep the last valid frame for the rest of the replacement.
                gifErrorUntil = now + 2500;
            }
        }
    };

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
            if (vision == null) vision = new Vision(context, config);
            if (playing != null && playing.reaction.expired(now)) {
                playing = null;
                needMask = false;
            }
            if (needMask || now >= nextMask && config.mask) {
                vision.segment(background, rgba.duplicate(), width, height);
                lastMask = SystemClock.elapsedRealtime();
                nextMask = now + 550;
                if (needMask) {
                    if (playing.reaction.start > lastMask)
                        start(new Playback(new Reaction(playing.reaction.effect, lastMask), null, null));
                    else playing.updateMask(background);
                }
            }
            if (now >= blockedUntil && (config.hands || config.face)) {
                Trigger trigger = vision.recognize(rgba.duplicate(), width, height, now);
                Effect effect = Reaction.automatic(config.bindings.get(trigger),
                        playing != null && playing.reaction.effect == Effect.DUST);
                if (effect != null) {
                    last = trigger;
                    recognizedAt = now;
                    begin(trigger, effect, now);
                }
            }
            analyzed++;
        } catch (RuntimeException | LinkageError e) {
            if (needMask && playing != null) playing.texture = null;
            error = true;
        } finally {
            // At most one frame in flight, with headroom for the encoder on slow devices.
            long cost = SystemClock.elapsedRealtime() - now;
            nextFrame = now + Math.max(needMask ? 75 : config.hands ? 95 : 155, cost + cost / 3);
            busy = false;
        }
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
