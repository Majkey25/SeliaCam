package com.majkeylab.seliacam;

import java.util.Random;
import static com.majkeylab.seliacam.Motion.Effect;

/** Playback position is independent of frame rate. A reveal retraces the dust path. */
final class Reaction {
    private static final Effect[] RANDOM = {Effect.BOTH, Effect.PIXEL, Effect.PORTAL, Effect.CONFETTI};
    final Effect effect;
    final Motion.Trigger gifTrigger;
    final long start;
    final int duration;

    Reaction(Effect effect, long start) {
        this(effect, start, null);
    }

    Reaction(Effect effect, long start, Motion.Trigger trigger) {
        this.effect = effect;
        gifTrigger = effect == Effect.GIF ? trigger : null;
        this.start = start;
        duration = switch (effect) {
            case RETURN -> 1500;
            case BOTH -> 3500;
            case PIXEL, PORTAL -> 2400;
            case CONFETTI -> 2600;
            case GIF -> 4000;
            default -> 0;
        };
    }

    static Effect random(Random random, Effect previous) {
        int i = random.nextInt(RANDOM.length);
        return RANDOM[i] == previous ? RANDOM[(i + 1) % RANDOM.length] : RANDOM[i];
    }

    static Effect automatic(Effect requested, boolean hidden) {
        if (hidden) return requested == Effect.BOTH || requested == Effect.RETURN ? Effect.RETURN : null;
        return requested == Effect.RETURN ? null : requested;
    }

    boolean expired(long now) { return effect != Effect.DUST && now - start >= duration; }

    boolean replacesVideo(long now) {
        return effect == Effect.DUST || effect == Effect.GIF && !expired(now);
    }

    float position(long now) {
        long time = Math.max(0, now - start);
        return switch (effect) {
            case DUST -> Math.min(1f, time / 1500f);
            case RETURN -> Math.max(0f, 1f - time / 1500f);
            case BOTH -> Math.max(0f, Math.min(1f, Math.min(time, duration - time) / 1350f));
            case PIXEL, PORTAL -> Math.max(0f, Math.min(1f, Math.min(time, duration - time) / 1060f));
            case CONFETTI, GIF -> Math.min(1f, time / (float)duration);
            default -> 0;
        };
    }
}
