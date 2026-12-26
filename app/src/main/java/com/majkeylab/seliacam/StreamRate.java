package com.majkeylab.seliacam;

/** Per-connection measurements, based on completed writes rather than the requested frame rate. */
final class StreamRate {
    private final int ceiling;
    private int target;
    private long start = -1, bytes, busy;
    private int frames, stalls, clearWindows;
    private boolean previousBusy, previousPlateau;
    private int fps, kbps;
    private int beforeCutFps, beforeCutKbps;

    StreamRate(int ceiling) {
        this.ceiling = target = ceiling;
    }

    int target() { return target; }
    int fps() { return fps; }
    int kbps() { return kbps; }

    boolean sent(int size, long beforeMs, long afterMs) {
        // Exclude camera startup and the initial key frame from the first interval.
        if (start < 0) {
            start = afterMs;
            return false;
        }
        frames++;
        bytes += size;
        long write = afterMs - beforeMs;
        busy += write;
        if (write >= 25) stalls++;
        long elapsed = afterMs - start;
        if (elapsed < 1000) return false;
        fps = (int) ((frames * 1000L + elapsed / 2) / elapsed);
        kbps = (int) ((bytes * 8 + elapsed / 2) / elapsed);

        // A single slow key frame or a slow camera is not evidence of link congestion.
        // Back off only when writes repeatedly block the encoder. Recover more slowly.
        boolean congested = busy * 4 >= elapsed * 3;
        if (congested && (stalls >= 3 || previousBusy)) {
            // A receiver limited by frames per second can stay blocked even with
            // smaller packets. Confirm twice, since a link slowdown can coincide
            // with the first cut. Keep the comparison across borderline windows.
            boolean plateau = beforeCutKbps > 0 && Math.abs(fps - beforeCutFps) <= (fps >= 15 ? 1 : 0)
                    && kbps * 10L < beforeCutKbps * 9L;
            if (!plateau || !previousPlateau) {
                beforeCutFps = fps;
                beforeCutKbps = kbps;
                target = Math.min(ceiling, Math.max(1_000_000, target * 3 / 4));
            }
            previousPlateau = plateau;
            clearWindows = 0;
        } else if (target < ceiling && busy * 2 < elapsed && stalls < 3) {
            if (++clearWindows >= 5) {
                target = Math.min(ceiling, target + Math.max(250_000, target / 8));
                beforeCutKbps = 0;
                previousPlateau = false;
                clearWindows = 0;
            }
        } else {
            clearWindows = 0;
        }
        previousBusy = congested;
        start = afterMs;
        frames = stalls = 0;
        busy = bytes = 0;
        return true;
    }
}
