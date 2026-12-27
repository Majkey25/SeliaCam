package com.majkeylab.seliacam;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Movie;
import android.net.Uri;
import android.os.Build;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;

final class Motion {
    enum Trigger { SNAP, PALM, FIST, VICTORY, THUMB, HEART, SMILE, WINK, SURPRISE }
    enum Effect { OFF, DUST, RETURN, BOTH, PIXEL, PORTAL, CONFETTI, RANDOM, GIF }

    final EnumMap<Trigger, Effect> bindings = new EnumMap<>(Trigger.class);
    final boolean hands, face, mask;

    Motion(SharedPreferences prefs) {
        boolean h = false, f = false, m = false;
        if (enabled(prefs)) for (Trigger trigger : Trigger.values()) {
            Effect effect = effect(prefs, trigger);
            if (effect == Effect.OFF) continue;
            if (effect != Effect.CONFETTI && effect != Effect.GIF) m = true;
            bindings.put(trigger, effect);
            switch (trigger) {
                case SMILE, WINK, SURPRISE -> f = true;
                default -> h = true;
            }
        }
        hands = h;
        face = f;
        mask = m;
    }

    static boolean supported() { return Build.VERSION.SDK_INT >= 24; }
    static boolean enabled(SharedPreferences prefs) {
        return supported() && prefs.getBoolean("motionEnabled", false);
    }

    private static String key(Trigger trigger) { return "motion." + trigger.name(); }

    static Effect effect(SharedPreferences prefs, Trigger trigger) {
        Effect preset = switch (trigger) {
            case SNAP -> Effect.BOTH;
            case VICTORY -> Effect.RANDOM;
            default -> Effect.OFF;
        };
        try { return Effect.valueOf(prefs.getString(key(trigger), preset.name())); }
        catch (IllegalArgumentException obsolete) { return Effect.OFF; }
    }

    static synchronized void set(Context context, SharedPreferences prefs, Trigger trigger, Effect effect) {
        prefs.edit().putString(key(trigger), effect.name()).apply();
        if (effect != Effect.GIF) file(context, trigger).delete();
    }

    static synchronized void reset(Context context, SharedPreferences prefs) {
        SharedPreferences.Editor editor = prefs.edit();
        for (Trigger t : Trigger.values()) {
            editor.remove(key(t));
            file(context, t).delete();
        }
        editor.apply();
    }

    private static AtomicFile file(Context context, Trigger trigger) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "reaction-" + trigger.name() + ".gif"));
    }

    private static final int LIMIT = 6 * 1024 * 1024;
    private static final int MAX_PIXELS = 32 * 1024 * 1024;

    @SuppressWarnings("deprecation")
    static void importGif(Context context, Trigger trigger, Uri uri) throws IOException {
        if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("Invalid document");
        byte[] bytes;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("No data");
            bytes = readGif(input);
        }
        synchronized (Motion.class) {
            AtomicFile dest = file(context, trigger);
            FileOutputStream out = dest.startWrite();
            try {
                out.write(bytes);
                dest.finishWrite(out);
            } catch (IOException e) {
                dest.failWrite(out);
                throw e;
            }
            set(context, context.getSharedPreferences("settings", 0), trigger, Effect.GIF);
        }
    }

    static byte[] readGif(InputStream input) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        for (int n; (n = input.read(block)) != -1;) {
            if (n == 0 || data.size() + n > LIMIT) throw new IOException("GIF too large");
            data.write(block, 0, n);
        }
        byte[] bytes = data.toByteArray();
        decode(bytes);
        return bytes;
    }

    @SuppressWarnings("deprecation")
    private static Movie decode(byte[] bytes) throws IOException {
        if (bytes.length < 14 || bytes[0] != 'G' || bytes[1] != 'I' || bytes[2] != 'F'
                || bytes[3] != '8' || (bytes[4] != '9' && bytes[4] != '7') || bytes[5] != 'a')
            throw new IOException("Invalid GIF");
        checkFrames(bytes);
        Movie movie = Movie.decodeByteArray(bytes, 0, bytes.length);
        if (movie == null || movie.duration() <= 0 || movie.width() <= 0 || movie.height() <= 0)
            throw new IOException("Expected an animated GIF");
        return movie;
    }

    private static int word(byte[] data, int index) {
        return (data[index] & 255) | ((data[index + 1] & 255) << 8);
    }

    private static int palette(byte flags) {
        return (flags & 128) == 0 ? 0 : 6 << (flags & 7);
    }

    // Movie may expand every frame. Bound the total raster size before calling native code.
    private static void checkFrames(byte[] data) throws IOException {
        int width = word(data, 6), height = word(data, 8);
        if (width == 0 || height == 0 || width > 1280 || height > 1280)
            throw new IOException("Invalid GIF size");
        int frames = 0, pixels = 0, pos = 13 + palette(data[10]);
        while (pos < data.length) {
            int kind = data[pos++] & 255;
            if (kind == 0x3b && frames >= 2) return;
            if (kind == 0x2c && pos + 9 < data.length) {
                int w = word(data, pos + 4), h = word(data, pos + 6);
                if (w == 0 || h == 0 || w + word(data, pos) > width || h + word(data, pos + 2) > height)
                    throw new IOException("Invalid frame dimensions");
                pixels += w * h;
                if (++frames > 500 || pixels > MAX_PIXELS) throw new IOException("GIF too complex");
                pos += 10 + palette(data[pos + 8]); // descriptor, palette, LZW code size
            } else if (kind == 0x21) {
                pos++; // extension label
            } else break;
            while (pos < data.length) {
                int length = data[pos++] & 255;
                if (length == 0) break;
                pos += length;
            }
        }
        throw new IOException("Invalid animation");
    }

    @SuppressWarnings("deprecation")
    static synchronized Movie movie(Context context, Trigger trigger) throws IOException {
        return decode(file(context, trigger).readFully());
    }
}
