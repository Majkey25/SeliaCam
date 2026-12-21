package com.majkeylab.seliacam;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import java.util.Map;

import static android.hardware.camera2.CameraCharacteristics.*;

/** A preset estimated from advertised modes. No camera is opened or benchmarked. */
final class LensChoice {
    final String id;
    final int width, height, fps, mbps;
    private final Lens lens;
    private final boolean timed;

    static LensChoice best(Map<String, CameraCharacteristics> cameras, boolean preferFps) {
        LensChoice best = null;
        for (Map.Entry<String, CameraCharacteristics> entry : cameras.entrySet()) {
            CameraCharacteristics c = entry.getValue();
            if (c == null) continue;
            try {
                StreamConfigurationMap map = c.get(SCALER_STREAM_CONFIGURATION_MAP);
                Size[] sizes = map == null ? null : map.getOutputSizes(MediaCodec.class);
                if (sizes == null) continue;
                SizeF sensor = c.get(SENSOR_INFO_PHYSICAL_SIZE);
                int[] af = c.get(CONTROL_AF_AVAILABLE_MODES);
                Lens lens = new Lens(entry.getKey(),
                        Integer.valueOf(LENS_FACING_BACK).equals(c.get(LENS_FACING)),
                        sensor == null ? 0 : sensor.getWidth() * sensor.getHeight(),
                        has(af, CONTROL_AF_MODE_CONTINUOUS_VIDEO) || has(af, CONTROL_AF_MODE_CONTINUOUS_PICTURE),
                        has(c.get(CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES), CONTROL_VIDEO_STABILIZATION_MODE_ON));
                Range<Integer>[] rates = c.get(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                if (rates != null) for (Range<Integer> r : rates) lens.range(r.getLower(), r.getUpper());
                for (Size s : sizes) {
                    long ns = 0;
                    try {
                        ns = map.getOutputMinFrameDuration(MediaCodec.class, s);
                    } catch (IllegalArgumentException ignored) {
                        // Some legacy cameras report sizes without timing information.
                    }
                    best = lens.consider(best, preferFps, s.getWidth(), s.getHeight(), ns);
                }
            } catch (RuntimeException ignored) {
                // One broken vendor metadata entry must not hide the other lenses.
            }
        }
        return best;
    }

    private static boolean has(int[] modes, int value) {
        if (modes != null) for (int mode : modes) if (mode == value) return true;
        return false;
    }

    /** Keep ranking independent of Android objects for synthetic tests. */
    static final class Lens {
        final String id;
        final boolean rear, autofocus, stabilized;
        final float area;
        final boolean[] fixed = new boolean[31];
        int maxFps;

        Lens(String id, boolean rear, float area, boolean autofocus, boolean stabilized) {
            this.id = id;
            this.rear = rear;
            this.area = area;
            this.autofocus = autofocus;
            this.stabilized = stabilized;
        }

        void range(int low, int high) {
            maxFps = Math.max(maxFps, high);
            if (low == high && high > 0 && high <= 30) fixed[high] = true;
        }

        LensChoice consider(LensChoice best, boolean preferFps, int w, int h, long ns) {
            if (w <= 0 || h <= 0 || w > 1920 || h > 1080 || (w | h) % 2 != 0) return best;
            int limit = maxFps > 0 ? maxFps : ns > 0 ? 30 : 15;
            // Accommodate fractional rates such as 29.97 fps.
            if (ns > 0) limit = (int) Math.min(limit, Math.round(1_000_000_000d / ns));
            if (limit < 15) return best;
            int rate = limit >= 30 ? 30 : limit >= 24 ? 24 : 15;
            LensChoice candidate = new LensChoice(this, w, h, rate, ns > 0);
            return best == null || candidate.beats(best, preferFps) ? candidate : best;
        }
    }

    private LensChoice(Lens lens, int w, int h, int rate, boolean timed) {
        this.lens = lens;
        id = lens.id;
        width = w;
        height = h;
        fps = rate;
        this.timed = timed;
        int pixels = w * h;
        if (pixels > 1280 * 720) mbps = rate == 30 ? 16 : rate == 24 ? 12 : 8;
        else if (pixels > 640 * 480) mbps = rate == 30 ? 8 : rate == 24 ? 6 : 4;
        else mbps = rate == 15 ? 2 : 4;
    }

    private boolean beats(LensChoice other, boolean preferFps) {
        if (preferFps && fps != other.fps) return fps > other.fps;
        if (!preferFps && width * height != other.width * other.height)
            return width * height > other.width * other.height;
        boolean wide = width * 9 == height * 16;
        if (wide != (other.width * 9 == other.height * 16)) return wide;
        if (preferFps) {
            if (timed != other.timed) return timed;
            if (lens.fixed[fps] != other.lens.fixed[fps]) return lens.fixed[fps];
            // Favor HD over Full HD at equal advertised fps to reduce encoder load.
            boolean hd = width == 1280 && height == 720;
            if (hd != (other.width == 1280 && other.height == 720)) return hd;
        }
        if (width * height != other.width * other.height) return width * height > other.width * other.height;
        if (fps != other.fps) return fps > other.fps;
        if (lens.autofocus != other.lens.autofocus) return lens.autofocus;
        if (lens.area != other.lens.area) return lens.area > other.lens.area;
        if (lens.stabilized != other.lens.stabilized) return lens.stabilized;
        if (lens.rear != other.lens.rear) return lens.rear;
        return id.compareTo(other.id) < 0;
    }
}
