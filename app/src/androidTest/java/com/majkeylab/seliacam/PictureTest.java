package com.majkeylab.seliacam;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;

/** Exercise the real GPU program on synthetic patches without opening a camera. */
public final class PictureTest extends Instrumentation {
    private static final int SIZE = 128;
    private volatile Exception failure;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        SharedPreferences prefs = getTargetContext().getSharedPreferences("picture_test", 0);
        prefs.edit().clear().apply();
        try (ImageReader sink = ImageReader.newInstance(SIZE, SIZE, PixelFormat.RGBA_8888, 3);
             Renderer renderer = new Renderer(new Size(SIZE, SIZE), sink.getSurface(), new Look(prefs),
                     (e, submitted) -> failure = e)) {
            check(new Look(prefs).preset == Look.Preset.NATURAL, "Upgrade changed defaults");
            int[][] original = render(renderer, sink);
            near(original[0], 200, 190, 100);
            near(original[1], 190, 130, 95);
            near(original[2], 128, 128, 128);
            near(original[3], 40, 100, 160);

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
            result.putString("stream", "Picture tests passed. Yellow patch G-B: 90 -> " + warmth);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable t) {
            result.putString("stream", android.util.Log.getStackTraceString(t));
            finish(Activity.RESULT_CANCELED, result);
        } finally {
            prefs.edit().clear().apply();
        }
    }

    private int[][] render(Renderer renderer, ImageReader sink) throws Exception {
        Surface input = renderer.input();
        Canvas canvas = input.lockCanvas(null);
        Paint paint = new Paint();
        int[] patches = {0xffc8be64, 0xffbe825f, 0xff808080, 0xff2864a0};
        for (int i = 0; i < patches.length; i++) {
            int x = i % 2 * 64, y = i / 2 * 64;
            paint.setColor(patches[i]);
            canvas.drawRect(x, y, x + 64, y + 64, paint);
        }
        input.unlockCanvasAndPost(canvas);
        long end = SystemClock.elapsedRealtime() + 3000;
        do {
            if (failure != null) throw failure;
            try (Image image = sink.acquireNextImage()) {
                if (image != null) {
                    Image.Plane plane = image.getPlanes()[0];
                    ByteBuffer bytes = plane.getBuffer();
                    int[][] rgb = new int[4][3];
                    for (int i = 0; i < rgb.length; i++) {
                        int offset = (32 + i % 2 * 64) * plane.getPixelStride()
                                + (32 + i / 2 * 64) * plane.getRowStride();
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
