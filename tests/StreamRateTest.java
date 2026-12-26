package com.majkeylab.seliacam;

public final class StreamRateTest {
    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static long window(StreamRate rate, long now, int writeMs) {
        for (int i = 0; i < 25; ++i) {
            now += 40;
            require(rate.sent(50_000, now - writeMs, now) == (i == 24));
        }
        return now;
    }

    public static void main(String[] args) {
        StreamRate rate = new StreamRate(16_000_000);
        require(!rate.sent(800_000, 300, 2400));
        long now = window(rate, 2400, 3);
        require(rate.fps() == 25 && rate.kbps() == 10_000 && rate.target() == 16_000_000);
        // A single large key frame cannot lower the quality.
        now += 1000;
        require(rate.sent(750_000, now - 900, now));
        require(rate.target() == 16_000_000);
        now = window(rate, now, 35);
        require(rate.target() == 12_000_000);
        for (int i = 0; i < 4; i++) now = window(rate, now, 3);
        require(rate.target() == 12_000_000);
        now = window(rate, now, 3);
        require(rate.target() == 13_500_000);
        for (int i = 0; i < 20; i++) now = window(rate, now, 3);
        require(rate.target() == 16_000_000);
        for (int i = 0; i < 20; i++) now = window(rate, now, 39);
        require(rate.target() == 1_000_000);
        StreamRate manual = new StreamRate(2_000_000);
        manual.sent(1, 0, 0);
        window(manual, 0, 3);
        require(manual.target() == 2_000_000);
        StreamRate slow = new StreamRate(16_000_000);
        slow.sent(1, 0, 0);
        for (int i = 0; i < 4; i++) slow.sent(50_000, i * 550, (i + 1) * 550);
        require(slow.target() == 12_000_000);
        StreamRate camera = new StreamRate(16_000_000);
        camera.sent(1, 0, 0);
        for (int i = 1; i <= 8; i++) camera.sent(50_000, i * 550 - 5, i * 550);
        require(camera.target() == 16_000_000);
        System.out.println("Stream rate, congestion and recovery tests passed");
    }
}
