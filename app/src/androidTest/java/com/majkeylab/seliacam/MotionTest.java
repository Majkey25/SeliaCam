package com.majkeylab.seliacam;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.majkeylab.seliacam.Motion.Effect;
import static com.majkeylab.seliacam.Motion.Trigger;

final class MotionTest {
    private final PictureTest test;
    private final Context app;
    private final SharedPreferences prefs;

    MotionTest(PictureTest test, SharedPreferences prefs) {
        this.test = test;
        app = test.getTargetContext();
        this.prefs = prefs;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    void models() throws Exception {
        check(!Motion.enabled(prefs), "Upgrades must not enable recognition");
        if (!Motion.supported()) return;
        try {
            Class.forName("com.google.android.datatransport.runtime.TransportRuntime");
            throw new AssertionError("Unexpected telemetry library");
        } catch (ClassNotFoundException expected) { }
        prefs.edit().putBoolean("motionEnabled", true).apply();
        try {
            recognize("thumb_up", Trigger.THUMB);
            recognize("victory", Trigger.VICTORY);
            recognize("fist", Trigger.FIST);
            recognize("portrait", Trigger.SMILE);
        } finally {
            Motion.reset(app, prefs);
            prefs.edit().clear().apply();
        }
    }

    private void recognize(String photo, Trigger expected) throws Exception {
        Motion.set(app, prefs, expected, Effect.CONFETTI);
        Motion config = new Motion(prefs);
        try (InputStream input = test.getContext().getAssets().open(photo + ".jpg");
             Vision vision = new Vision(app, config)) {
            Bitmap full = BitmapFactory.decodeStream(input);
            int w = 320, h = Math.round(full.getHeight() * 80f / full.getWidth()) * 4;
            Bitmap small = Bitmap.createScaledBitmap(full, w, h, true);
            ByteBuffer rgba = ByteBuffer.allocateDirect(w * h * 4);
            small.copyPixelsToBuffer(rgba);
            rgba.flip();
            if (expected == Trigger.SMILE) {
                Background plate = new Background(w, h);
                vision.segment(plate, rgba.duplicate(), w, h);
                check(plate.detected, "Missing portrait mask");
                ByteBuffer texture = ByteBuffer.allocateDirect(plate.width * plate.height * 4);
                plate.write(texture);
                int covered = 0;
                for (int i = 3; i < texture.limit(); i += 4) if ((texture.get(i) & 255) > 160) covered++;
                check(covered > plate.width * plate.height / 12 && covered < plate.width * plate.height * .95f,
                        "Mask must separate the person and room");
                MotionWorker.Playback dust = new MotionWorker.Playback(new Reaction(Effect.DUST, 0), null, null);
                dust.updateMask(plate);
                check(dust.texture != null, "Missing initial mask");
                plate.update(rgba, java.nio.FloatBuffer.allocate(w * h));
                dust.updateMask(plate);
                check(dust.texture == null, "Stale silhouette after losing the person");
                vision.segment(plate, rgba.duplicate(), w, h);
                dust.updateMask(plate);
                check(dust.texture != null, "Mask did not recover");
            }
            int fired = 0;
            for (int time = 1000; time <= 2000; time += 160) {
                Trigger result = vision.recognize(rgba.duplicate(), w, h, time);
                if (result == expected) fired++;
            }
            check(fired == 1, photo + " expected one " + expected + ", got " + fired);
            small.recycle();
            full.recycle();
        }
    }

    void graphics(Renderer renderer, android.media.ImageReader sink) throws Exception {
        Background lost = new Background(16, 16);
        ByteBuffer redFrame = ByteBuffer.allocate(16 * 16 * 4);
        java.nio.FloatBuffer person = java.nio.FloatBuffer.allocate(16 * 16);
        java.util.Arrays.fill(person.array(), 1);
        for (int i = 0; i < 16 * 16; i++) redFrame.put(i * 4, (byte)255);
        lost.update(redFrame, java.nio.FloatBuffer.allocate(16 * 16));
        lost.update(redFrame, person);
        ByteBuffer filled = ByteBuffer.allocate(4 * 4 * 4);
        lost.write(filled);
        check((filled.get(0) & 255) < 100, "First missed mask learned foreground as background");
        for (int i = 0; i < 4; i++) lost.update(redFrame, java.nio.FloatBuffer.allocate(16 * 16));
        lost.update(redFrame, person);
        lost.write(filled);
        check((filled.get(0) & 255) < 100, "Lost masks learned foreground as background");
        lost.clear();
        java.util.Arrays.fill(person.array(), 0, 192, 0);
        lost.update(redFrame, person);
        lost.write(filled);
        check((filled.get(48) & 255) > 240, "Full-width shoulders produced a dark band");
        renderer.motion(app, new Motion(prefs), new Settings(prefs));
        renderer.play(null, Effect.DUST);
        for (int i = 0; i < 10; i++) {
            test.render(renderer, sink);
            SystemClock.sleep(70);
        }
        check(!renderer.motionError(), "GL or analysis failed");
        SystemClock.sleep(1450);
        int[] hidden = test.render(renderer, sink)[0];
        check(hidden[0] < 130, "Dust did not reach encoder");
        if (Motion.supported()) check(renderer.analyzed() > 0, "No analysis frames");
        renderer.motion(app, new Motion(prefs), new Settings(prefs));
        check(test.render(renderer, sink)[0][0] < 130, "Settings revealed the camera");
        Reaction hiddenState = renderer.replacement();
        check(hiddenState != null && hiddenState.effect == Effect.DUST, "Missing session state");
        renderer.play(null, Effect.DUST);
        SystemClock.sleep(80);
        check(test.render(renderer, sink)[0][0] < 130 && renderer.replacement() == hiddenState,
                "Repeated vanish restarted animation");
        reconnect(hiddenState);
        Look.select(prefs, Look.Preset.MONO);
        renderer.look(new Look(prefs));
        for (int[] pixel : test.render(renderer, sink))
            check(Math.abs(pixel[0] - pixel[1]) <= 3 && Math.abs(pixel[1] - pixel[2]) <= 3,
                    "Dust bypassed the monochrome look");
        Look.select(prefs, Look.Preset.NATURAL);
        renderer.look(new Look(prefs));
        for (Effect effect : new Effect[]{Effect.CONFETTI, Effect.PIXEL, Effect.PORTAL, Effect.GIF, Effect.RANDOM}) {
            renderer.play(Trigger.THUMB, effect);
            SystemClock.sleep(50);
            check(test.render(renderer, sink)[0][0] < 130 && renderer.replacement() == hiddenState,
                    effect + " revealed camera");
        }
        renderer.play(null, Effect.OFF);
        int[] normal = test.render(renderer, sink)[0];
        check(Math.abs(normal[0] - 200) <= 3 && renderer.replacement() == null, "Clear did not restore camera");

        // Two one-pixel frames, red then green. The real Android GIF decoder must advance.
        byte[] gif = Base64.decode("R0lGODlhAQABAIAAAP8AAAD/ACH5BAAKAAAALAAAAAABAAEAAAICRAEAIfkEAAoAAAAsAAAAAAEAAQAAAgJMAQA7", 0);
        try {
            Motion.readGif(new ByteArrayInputStream(new byte[20]));
            throw new AssertionError("Non-GIF accepted");
        } catch (IOException expected) { }
        byte[] badFrame = gif.clone();
        badFrame[32] = 100;
        try {
            Motion.readGif(new ByteArrayInputStream(badFrame));
            throw new AssertionError("Oversized GIF frame accepted");
        } catch (IOException expected) { }
        byte[] large = gif.clone();
        large[7] = 9;
        try {
            Motion.readGif(new ByteArrayInputStream(large));
            throw new AssertionError("Large GIF accepted");
        } catch (IOException expected) { }
        File file = new File(app.getNoBackupFilesDir(), "reaction-THUMB.gif");
        try {
            renderer.play(Trigger.THUMB, Effect.GIF);
            long deadline = SystemClock.elapsedRealtime() + 2000;
            while (!renderer.gifError() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20);
            check(renderer.gifError() && !renderer.motionError(), "Bad GIF disabled recognition");
            try (FileOutputStream stream = new FileOutputStream(file)) {
                stream.write(Motion.readGif(new ByteArrayInputStream(gif)));
            }
            renderer.play(Trigger.THUMB, Effect.GIF);
            boolean red = false, green = false;
            for (int i = 0; i < 24 && !(red && green); i++) {
                SystemClock.sleep(45);
                int[] color = test.render(renderer, sink)[0];
                red |= color[0] > 230 && color[1] < 20;
                green |= color[1] > 230 && color[0] < 20;
            }
            check(red && green, "Missing GIF frame");
            prefs.edit().putBoolean("mirror", true).apply();
            renderer.motion(app, new Motion(prefs), new Settings(prefs));
            int[] resumed = test.render(renderer, sink)[0];
            check(resumed[0] > 230 && resumed[1] < 20 || resumed[1] > 230 && resumed[0] < 20,
                    "Settings interrupted GIF");
            reconnect(renderer.replacement());
            if (Motion.supported()) {
                renderer.play(null, Effect.OFF);
                prefs.edit().putBoolean("motionEnabled", true).putInt("rotation", 90)
                        .putBoolean("mirror", true).apply();
                Motion.set(app, prefs, Trigger.THUMB, Effect.GIF);
                renderer.motion(app, new Motion(prefs), new Settings(prefs));
                try (InputStream input = test.getContext().getAssets().open("thumb_up.jpg")) {
                    Bitmap thumb = BitmapFactory.decodeStream(input);
                    boolean replaced = false;
                    long until = SystemClock.elapsedRealtime() + 5500;
                    while (SystemClock.elapsedRealtime() < until && !replaced) {
                        SystemClock.sleep(60);
                        int[] color = test.render(renderer, sink, thumb)[0];
                        replaced = renderer.lastTrigger() == Trigger.THUMB &&
                                (color[0] > 230 && color[1] < 20 || color[1] > 230 && color[0] < 20);
                    }
                    thumb.recycle();
                    check(replaced, "Gesture to GIF failed, analyzed=" + renderer.analyzed()
                            + " error=" + renderer.motionError());
                }
            }
        } finally {
            renderer.play(null, Effect.OFF);
            Motion.reset(app, prefs);
            prefs.edit().clear().apply();
            renderer.motion(app, new Motion(prefs), new Settings(prefs));
        }
        check(!file.exists(), "GIF not removed");
    }

    private void reconnect(Reaction state) throws Exception {
        check(state != null, "Lost replacement timeline");
        try (android.media.ImageReader next = android.media.ImageReader.newInstance(128, 128,
                android.graphics.PixelFormat.RGBA_8888, 3);
             Renderer reconnected = new Renderer(new android.util.Size(128, 128), next.getSurface(),
                     new Look(prefs), state, (e, submitted) -> android.util.Log.e("MotionTest", "Reconnect", e))) {
            reconnected.motion(app, new Motion(prefs), new Settings(prefs));
            int[] first = test.render(reconnected, next)[0];
            check(Math.abs(first[0] - 200) > 10 && reconnected.replacement() == state,
                    "Reconnect revealed first frame");
            if (state.effect == Effect.GIF) {
                SystemClock.sleep(160);
                int[] pixel = test.render(reconnected, next)[0];
                check(pixel[0] > 230 && pixel[1] < 20 || pixel[1] > 230 && pixel[0] < 20, "GIF did not resume");
            }
        }
    }

    // Only invoked explicitly, in the isolated debug package. No microphone, network or file sink.
    String camera() throws Exception {
        Activity activity = test.startActivitySync(new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        prefs.edit().clear().putBoolean("torch", false).putBoolean("mic", false)
                .putBoolean("motionEnabled", true).apply();
        AtomicInteger frames = new AtomicInteger();
        CountDownLatch first = new CountDownLatch(1);
        try (Capture capture = new Capture(app, new Settings(prefs), prefs, new Capture.Listener() {
            public void ready(int w, int h, boolean flash, boolean effects) {}
            public boolean frame(CaptureAvc.Packet packet, long pts) {
                frames.incrementAndGet();
                first.countDown();
                return true;
            }
            public void measured(int fps, int rate) {}
            public void error(String reason) { frames.set(-10000); }
            public void reconnect() { frames.set(-10000); }
        })) {
            capture.start(null);
            check(first.await(5, TimeUnit.SECONDS), "No frames");
            Renderer renderer = capture.renderer();
            check(renderer != null, "Camera bypassed GL");
            SystemClock.sleep(1200);
            renderer.play(null, Effect.BOTH);
            int start = frames.get();
            long time = SystemClock.elapsedRealtime();
            SystemClock.sleep(4500);
            int count = frames.get() - start;
            long elapsed = SystemClock.elapsedRealtime() - time;
            check(!renderer.motionError() && renderer.analyzed() > 0 && count > 0, "Live effects");
            return count + " encoded in " + elapsed + " ms, " + renderer.analyzed() + " analyzed";
        } finally {
            prefs.edit().clear().apply();
            test.runOnMainSync(activity::finish);
        }
    }
}
