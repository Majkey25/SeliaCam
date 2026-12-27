package com.majkeylab.seliacam;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Exercise the real GPU program on synthetic patches without opening a camera. */
public final class PictureTest extends Instrumentation {
    private static final int SIZE = 128;
    private volatile Exception failure;
    private boolean camera;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        camera = args != null && "yes".equals(args.getString("live"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        SharedPreferences prefs = getTargetContext().getSharedPreferences("picture_test", 0);
        prefs.edit().clear().apply();
        try (ImageReader sink = ImageReader.newInstance(SIZE, SIZE, PixelFormat.RGBA_8888, 3);
             Renderer renderer = new Renderer(new Size(SIZE, SIZE), sink.getSurface(), new Look(prefs), null,
                     (e, submitted) -> failure = e)) {
            check(new Look(prefs).preset == Look.Preset.NATURAL, "Upgrade changed defaults");
            int[][] original = render(renderer, sink);
            near(original[0], 200, 190, 100);
            near(original[1], 190, 130, 95);
            near(original[2], 128, 128, 128);
            near(original[3], 40, 100, 160);
            testPreview(renderer, sink);

            new Look(prefs).adjust(prefs, Look.Tone.YELLOW, -100);
            renderer.look(new Look(prefs));
            int[][] selective = render(renderer, sink);
            near(selective[0], 183, 183, 183);
            near(selective[1], 190, 130, 95);
            near(selective[2], 128, 128, 128);
            near(selective[3], 40, 100, 160);

            Look.select(prefs, Look.Preset.MODERN);
            Look modern = new Look(prefs);
            renderer.look(modern);
            int[] yellow = render(renderer, sink)[0];
            int warmth = yellow[1] - yellow[2];
            check(warmth > 25 && warmth < 80, "Modern must reduce yellow without removing it");
            modern.adjust(prefs, Look.Tone.TINT, 25);
            Look.select(prefs, Look.Preset.MONO);
            renderer.look(new Look(prefs));
            for (int[] patch : render(renderer, sink)) near(patch, patch[0], patch[0], patch[0]);
            Look.select(prefs, Look.Preset.CUSTOM);
            Look restored = new Look(prefs);
            for (Look.Tone t : Look.Tone.values()) {
                check(restored.get(t) == (t == Look.Tone.TINT ? 25 : modern.get(t)), "Lost " + t);
            }
            Look.select(prefs, Look.Preset.NATURAL);
            renderer.look(new Look(prefs));
            near(render(renderer, sink)[0], 200, 190, 100);
            testFilm(prefs, renderer, sink, original);
            prefs.edit().clear().apply();
            renderer.look(new Look(prefs));
            MotionTest motion = new MotionTest(this, prefs);
            motion.models();
            motion.graphics(renderer, sink);
            result.putString("motion", "Recognition, mask, playback and GIF passed");
            if (camera) result.putString("camera", motion.camera());
            long login = new LinkTest(getTargetContext()).run();
            result.putString("stream", "Picture tests passed. Yellow patch G-B: 90 -> " + warmth
                    + ". Link tests passed. Login deadline: " + login + " ms.");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable t) {
            result.putString("stream", android.util.Log.getStackTraceString(t));
            finish(Activity.RESULT_CANCELED, result);
        } finally {
            prefs.edit().clear().apply();
        }
    }

    private void testPreview(Renderer renderer, ImageReader sink) throws Exception {
        Size hd = new Size(1920, 1080);
        check(Renderer.previewSize(hd, 960, 600).equals(new Size(960, 540)), "Preview aspect ratio");
        check(Renderer.previewSize(hd, 2560, 1440).equals(hd), "Preview upscale");
        if (android.os.Build.VERSION.SDK_INT < 26) return;
        SurfaceTexture texture = new SurfaceTexture(false);
        Capture.Preview small = new Capture.Preview(texture, 48, 48);
        CountDownLatch arrived = new CountDownLatch(1);
        texture.setOnFrameAvailableListener(t -> arrived.countDown());
        try {
            renderer.preview(small);
            render(renderer, sink);
            check(arrived.await(2, TimeUnit.SECONDS), "Missing preview");
            // A second encoder draw must restore the full viewport.
            int[][] full = render(renderer, sink);
            near(full[0], 200, 190, 100);
            near(full[3], 40, 100, 160);
        } finally {
            renderer.preview(null);
            small.surface.release();
            texture.release();
        }
    }

    private void testFilm(SharedPreferences prefs, Renderer renderer, ImageReader sink, int[][] original)
            throws Exception {
        new Look(prefs).adjust(prefs, Look.Tone.RETRO, 100);
        renderer.look(new Look(prefs));
        int[] print = render(renderer, sink)[0];
        check(print[0] - print[1] > 18, "No warm highlights");
        new Look(prefs).strength(prefs, 50);
        renderer.look(new Look(prefs));
        near(render(renderer, sink)[0], (print[0] + 200) / 2, (print[1] + 190) / 2, (print[2] + 100) / 2);
        new Look(prefs).adjust(prefs, Look.Tone.GRAIN, 100);
        Look.select(prefs, Look.Preset.FILM);
        check(new Look(prefs).effectCount() >= 3, "Missing film layers");
        Look.select(prefs, Look.Preset.CUSTOM);
        Look stack = new Look(prefs);
        check(stack.get(Look.Tone.RETRO) == 100 && stack.get(Look.Tone.GRAIN) == 100
                && stack.strength == 50, "Lost custom layers or strength");
        renderer.look(stack);
        int[][] first = render(renderer, sink);
        int[][] second = render(renderer, sink);
        int change = 0;
        for (int i = 4; i < first.length; i++) change += Math.abs(first[i][0] - second[i][0]);
        check(change > 100, "Film grain is static");
        stack.strength(prefs, 0);
        new Look(prefs).adjust(prefs, Look.Tone.SATURATION, -100);
        check(new Look(prefs).strength == 0, "Edit reactivated a bypassed look");
        new Look(prefs).clearEffects(prefs);
        check(new Look(prefs).strength == 0, "Clearing effects reactivated a bypassed look");
        renderer.look(new Look(prefs));
        int[][] bypass = render(renderer, sink);
        for (int i = 0; i < original.length; i++) near(bypass[i], original[i][0], original[i][1], original[i][2]);
        Look.select(prefs, Look.Preset.FILM);
        new Look(prefs).adjust(prefs, Look.Tone.SATURATION, -100);
        renderer.look(new Look(prefs));
        for (int[] patch : render(renderer, sink)) near(patch, patch[0], patch[0], patch[0]);
        new Look(prefs).clearEffects(prefs);
        Look clear = new Look(prefs);
        check(clear.effectCount() == 0 && clear.get(Look.Tone.SATURATION) == -100, "Clear changed adjustments");
        for (Look.Tone effect : new Look.Tone[]{Look.Tone.VHS, Look.Tone.LEAK, Look.Tone.GLOW, Look.Tone.VIGNETTE}) {
            Look.select(prefs, Look.Preset.NATURAL);
            new Look(prefs).adjust(prefs, effect, 100);
            renderer.look(new Look(prefs));
            int[][] filtered = render(renderer, sink);
            boolean changed = false;
            for (int i = 0; i < filtered.length; i++) {
                if (Math.abs(filtered[i][0] - original[i][0]) > 5) changed = true;
            }
            check(changed, "Missing effect " + effect);
        }
    }

    int[][] render(Renderer renderer, ImageReader sink) throws Exception {
        return render(renderer, sink, null);
    }

    int[][] render(Renderer renderer, ImageReader sink, Bitmap gesture) throws Exception {
        Surface input = renderer.input();
        Canvas canvas = input.lockCanvas(null);
        Paint paint = new Paint();
        int[] patches = {0xffc8be64, 0xffbe825f, 0xff808080, 0xff2864a0};
        for (int i = 0; i < patches.length; i++) {
            int x = i % 2 * 64, y = i / 2 * 64;
            paint.setColor(patches[i]);
            canvas.drawRect(x, y, x + 64, y + 64, paint);
        }
        if (gesture != null) {
            float scale = (float)SIZE / Math.max(gesture.getWidth(), gesture.getHeight());
            float x = gesture.getWidth() * scale / 2, y = gesture.getHeight() * scale / 2;
            canvas.drawColor(0xff505050);
            canvas.translate(SIZE / 2f, SIZE / 2f);
            canvas.rotate(-90);
            canvas.scale(-1, 1);
            canvas.drawBitmap(gesture, null, new RectF(-x, -y, x, y), new Paint(Paint.FILTER_BITMAP_FLAG));
        }
        input.unlockCanvasAndPost(canvas);
        long end = SystemClock.elapsedRealtime() + 3000;
        do {
            if (failure != null) throw failure;
            try (Image image = sink.acquireNextImage()) {
                if (image != null) {
                    Image.Plane plane = image.getPlanes()[0];
                    ByteBuffer bytes = plane.getBuffer();
                    // Four patch centers, followed by a strip of the same flat gray.
                    int[][] rgb = new int[32][3];
                    for (int i = 0; i < rgb.length; i++) {
                        int x = i < 4 ? 32 + i % 2 * 64 : 4 + (i - 4) * 2;
                        int y = i < 4 ? 32 + i / 2 * 64 : 94 + i % 4;
                        int offset = x * plane.getPixelStride() + y * plane.getRowStride();
                        for (int j = 0; j < 3; j++) rgb[i][j] = bytes.get(offset + j) & 255;
                    }
                    return rgb;
                }
            }
            SystemClock.sleep(10);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("Missing frame");
    }

    private static void near(int[] rgb, int r, int g, int b) {
        check(Math.abs(rgb[0] - r) <= 3 && Math.abs(rgb[1] - g) <= 3 && Math.abs(rgb[2] - b) <= 3,
                "Expected " + r + "," + g + "," + b + " got " + java.util.Arrays.toString(rgb));
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
