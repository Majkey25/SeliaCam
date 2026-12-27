package com.majkeylab.seliacam;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;

/** A small, session-only background plate. Fill unseen pixels from the surrounding room. */
final class Background {
    final int width, height;
    private final int[] room, age, fill, work, alpha;
    private final boolean[] known;
    boolean detected;
    private boolean tracked;

    Background(int w, int h) {
        width = w / 4;
        height = h / 4;
        int n = width * height;
        room = new int[n];
        known = new boolean[n];
        age = new int[n];
        alpha = new int[n];
        fill = new int[n];
        work = new int[n];
    }

    void clear() {
        Arrays.fill(known, false);
        Arrays.fill(age, 0);
        detected = tracked = false;
    }

    void update(ByteBuffer rgba, FloatBuffer mask) {
        int count = 0;
        for (int i = 0; i < age.length; i++) {
            int p = (i / width * width * 4 + i % width) * 4;
            float peak = 0;
            for (int dy = 0; dy < 4; dy++) {
                int row = p + dy * width * 4;
                for (int dx = 0; dx < 4; dx++) peak = Math.max(peak, mask.get(row + dx));
            }
            if (peak >= .48f) count++;
            age[i] = peak > .20f ? 3 : Math.max(0, age[i] - 1);
        }
        // A two-cell margin avoids retaining the edges of hair or a moving hand.
        detected = count > age.length / 150;
        // After tracking starts, an empty mask cannot distinguish an empty room from a miss.
        if (!detected && tracked) return;
        tracked = detected;
        for (int i = 0; i < age.length; i++) {
            int x = i % width, y = i / width;
            boolean covered = false;
            for (int r = Math.max(0, y - 2); r <= Math.min(height - 1, y + 2) && !covered; r++)
                for (int col = Math.max(0, x - 2); col <= Math.min(width - 1, x + 2); col++)
                    if (age[r * width + col] > 0) { covered = true; break; }
            if (!covered) {
                int p = ((y * 4 + 2) * width * 4 + x * 4 + 2) * 4;
                room[i] = ((rgba.get(p) & 255) << 16) | ((rgba.get(p + 1) & 255) << 8)
                        | (rgba.get(p + 2) & 255);
                known[i] = true;
            }
            alpha[i] = covered ? 255 : 0;
        }
    }

    // Expand known colors towards the middle of the silhouette, then smooth the seams.
    void write(ByteBuffer out) {
        int last = -1;
        for (int i = 0; i < fill.length; i++) {
            if (i % width == 0) last = -1;
            if (known[i]) last = room[i];
            fill[i] = last;
        }
        last = -1;
        for (int i = fill.length - 1; i >= 0; i--) {
            if (i % width == width - 1) last = -1;
            if (known[i]) last = room[i];
            if (fill[i] < 0) fill[i] = last;
            else if (!known[i] && last >= 0) fill[i] = mix(fill[i], last);
        }
        // Shoulders can cover a whole row. Extend the nearest visible row across the gap.
        for (int y = 0; y < height; ) {
            if (fill[y * width] >= 0) { y++; continue; }
            int above = y - 1, below = y + 1;
            while (below < height && fill[below * width] < 0) below++;
            for (; y < below; y++) {
                if (above < 0 && below == height) Arrays.fill(fill, y * width, (y + 1) * width, 0x11232a);
                else {
                    int source = above >= 0 && (below == height || y - above <= below - y) ? above : below;
                    System.arraycopy(fill, source * width, fill, y * width, width);
                }
            }
        }
        for (int i = 0; i < fill.length; i++) fill[i] = (fill[i] << 8) | alpha[i];
        for (int pass = 0; pass < 3; pass++) {
            for (int i = 0; i < fill.length; i++) {
                int x = i % width;
                work[i] = mix(fill[i], mix(fill[i - Math.min(1, x)], fill[i + Math.min(1, width - x - 1)]));
            }
            for (int i = 0; i < fill.length; i++) {
                int up = i < width ? i : i - width;
                int down = i + width >= fill.length ? i : i + width;
                fill[i] = mix(work[i], mix(work[up], work[down]));
            }
        }
        out.clear();
        // Pack explicitly in RGBA order regardless of CPU endianness.
        for (int pixel : fill) out.put((byte)(pixel >>> 24)).put((byte)(pixel >>> 16))
                .put((byte)(pixel >>> 8)).put((byte)pixel);
        out.flip();
    }

    private static int mix(int a, int b) {
        return (a & b) + (((a ^ b) & 0xfefefefe) >>> 1);
    }
}
