package com.majkeylab.seliacam;

import java.util.Collections;

/** Synthetic capabilities only. The Android SDK is needed at compile time. */
public final class LensChoiceTest {
    private static void expect(LensChoice result, String id, int width, int height, int fps, int mbps) {
        if (result == null || !id.equals(result.id) || result.width != width || result.height != height
                || result.fps != fps || result.mbps != mbps) {
            throw new AssertionError("Expected " + id + " " + width + "x" + height
                    + " at " + fps + " fps, " + mbps + " Mb/s");
        }
    }

    public static void main(String[] args) {
        if (LensChoice.best(Collections.emptyMap(), true) != null) throw new AssertionError("No lenses");
        LensChoice.Lens rear = new LensChoice.Lens("rear", true, 24, true, true);
        rear.range(15, 60);
        rear.range(30, 30);
        long ntsc = 33_366_667L;
        if (rear.consider(null, true, 3840, 2160, ntsc) != null
                || rear.consider(null, true, 1279, 720, ntsc) != null
                || rear.consider(null, true, 1920, 1080, 100_000_000L) != null) {
            throw new AssertionError("Unsupported modes");
        }

        LensChoice hd = rear.consider(null, false, 1280, 720, ntsc);
        expect(hd, "rear", 1280, 720, 30, 8);
        expect(rear.consider(hd, false, 1920, 1080, 41_666_667L), "rear", 1920, 1080, 24, 12);
        expect(rear.consider(hd, true, 1920, 1080, 41_666_667L), "rear", 1280, 720, 30, 8);
        expect(rear.consider(hd, true, 1920, 1080, ntsc), "rear", 1280, 720, 30, 8);
        expect(rear.consider(hd, false, 1920, 1080, 16_666_667L), "rear", 1920, 1080, 30, 16);
        expect(rear.consider(hd, false, 1440, 1080, ntsc), "rear", 1440, 1080, 30, 16);

        LensChoice.Lens legacy = new LensChoice.Lens("legacy", true, 0, false, false);
        expect(legacy.consider(null, true, 640, 360, 0), "legacy", 640, 360, 15, 2);
        legacy.range(10, 20);
        expect(legacy.consider(null, false, 640, 480, 0), "legacy", 640, 480, 15, 2);
        LensChoice.Lens front = new LensChoice.Lens("front", false, 24, true, true);
        front.range(15, 30);
        expect(front.consider(hd, false, 1280, 720, ntsc), "rear", 1280, 720, 30, 8);
        expect(front.consider(hd, true, 1920, 1080, 0), "rear", 1280, 720, 30, 8);
        LensChoice.Lens large = new LensChoice.Lens("large", false, 42, true, true);
        large.range(15, 30);
        expect(large.consider(hd, false, 1280, 720, ntsc), "large", 1280, 720, 30, 8);
        expect(large.consider(hd, true, 1280, 720, ntsc), "rear", 1280, 720, 30, 8);
        System.out.println("LensChoice tests passed");
    }
}
