package com.majkeylab.seliacam;

import java.util.EnumSet;
import java.util.Random;
import static com.majkeylab.seliacam.Motion.Effect;
import static com.majkeylab.seliacam.Motion.Trigger;

public final class SignalsTest {
    private static void check(boolean pass) {
        if (!pass) throw new AssertionError();
    }
    public static void main(String[] args) {
        Signals signals = new Signals(EnumSet.allOf(Trigger.class));
        check(signals.hand(0, "Victory", .80f, 1) == null);
        check(signals.hand(330, "Victory", .80f, 1) == Trigger.VICTORY);
        check(signals.hand(800, "Victory", .80f, 1) == null);
        check(signals.hand(1010, "", 0, -1) == null);
        check(signals.hand(1100, "Victory", .80f, 1) == null);
        check(signals.hand(1510, "Victory", .80f, 1) == null);
        check(signals.hand(1770, "", 0, -1) == null);
        check(signals.hand(1900, "Closed_Fist", .9f, .9f) == null);
        check(signals.hand(2220, "Closed_Fist", .9f, .9f) == Trigger.FIST);
        Signals direct = new Signals(EnumSet.of(Trigger.FIST, Trigger.PALM));
        check(direct.hand(0, "Closed_Fist", .9f, .9f) == null);
        check(direct.hand(310, "Closed_Fist", .9f, .9f) == Trigger.FIST);
        check(direct.hand(420, "Open_Palm", .9f, 1) == null);
        check(direct.hand(740, "Open_Palm", .9f, 1) == Trigger.PALM);
        check(direct.hand(1200, "Open_Palm", .9f, 1) == null);
        // A single miss after a playback pause is not a release.
        check(direct.hand(4400, "", 0, -1) == null);
        check(direct.hand(4500, "Open_Palm", .9f, 1) == null);
        check(direct.hand(4900, "Open_Palm", .9f, 1) == null);
        check(direct.hand(5100, "", 0, -1) == null);
        check(direct.hand(5400, "", 0, -1) == null);
        check(direct.hand(5500, "Open_Palm", .9f, 1) == null);
        check(direct.hand(5900, "Open_Palm", .9f, 1) == Trigger.PALM);
        check(signals.hand(2300, "", 0, .1f) == null);
        check(signals.hand(2390, "", 0, .2f) == null);
        check(signals.hand(2480, "", 0, -1) == null);
        check(signals.hand(2570, "", 0, .72f) == Trigger.SNAP);
        check(signals.hand(2700, "", 0, 1) == null);
        check(signals.hand(2800, "", 0, .1f) == null);
        check(signals.hand(2950, "", 0, .2f) == null);
        check(signals.hand(3400, "", 0, 1) == null);
        Signals slow = new Signals(EnumSet.of(Trigger.SNAP));
        check(slow.hand(100, "", 0, .1f) == null);
        check(slow.hand(400, "", 0, .1f) == null);
        check(slow.hand(780, "", 0, .7f) == Trigger.SNAP);
        check(slow.hand(1100, "", 0, .1f) == null);
        check(slow.hand(1400, "", 0, .1f) == null);
        check(slow.hand(3000, "", 0, .1f) == null);
        check(slow.hand(3300, "", 0, .9f) == null);
        for (int i = 0; i < 4; i++)
            check(slow.hand(3700 + 100 * i, "", 0, i % 2 == 0 ? .1f : .8f) == null);
        Signals limited = new Signals(EnumSet.of(Trigger.PALM, Trigger.SMILE));
        check(limited.hand(0, "Closed_Fist", .9f, .1f) == null);
        check(limited.hand(310, "Closed_Fist", .9f, .1f) == null);
        check(limited.hand(420, "Open_Palm", .9f, 1) == null);
        check(limited.hand(740, "Open_Palm", .9f, 1) == Trigger.PALM);
        check(limited.face(0, .9f, .9f, .1f, 0, 0) == null);
        check(limited.face(390, .9f, .9f, .1f, 0, 0) == Trigger.SMILE);
        check(signals.face(0, 0, .9f, .9f, 0, 0) == null);
        check(signals.face(180, 0, .9f, .9f, 0, 0) == null);
        check(signals.face(260, 0, .9f, .1f, 0, 0) == null);
        check(signals.face(420, 0, .9f, .1f, 0, 0) == Trigger.WINK);
        check(signals.face(500, .9f, 0, 0, 0, 0) == null);
        check(signals.face(890, .9f, 0, 0, 0, 0) == null);
        check(signals.face(940, 0, 0, 0, .8f, .1f) == null);
        check(signals.face(1200, 0, 0, 0, .8f, .1f) == null);
        check(signals.face(1300, 0, 0, 0, .8f, .7f) == null);
        check(signals.face(1700, 0, 0, 0, .8f, .7f) == Trigger.SURPRISE);
        Reaction dust = new Reaction(Effect.DUST, 0);
        Reaction reveal = new Reaction(Effect.RETURN, 0);
        Reaction both = new Reaction(Effect.BOTH, 0);
        check(Reaction.automatic(Effect.RETURN, false) == null);
        check(Reaction.automatic(Effect.BOTH, true) == Effect.RETURN);
        check(Reaction.automatic(Effect.RETURN, true) == Effect.RETURN);
        check(Reaction.automatic(Effect.CONFETTI, true) == null);
        check(Reaction.automatic(Effect.BOTH, false) == Effect.BOTH);
        check(dust.position(0) == 0 && !dust.expired(9000) && dust.position(9000) == 1);
        check(reveal.position(0) == 1 && reveal.position(1500) == 0 && reveal.expired(1500));
        check(both.position(0) == 0 && both.position(1680) == 1 && both.position(3500) == 0);
        check(new Reaction(Effect.GIF, 0).expired(4000));
        Reaction gif = new Reaction(Effect.GIF, 100, Trigger.THUMB);
        check(gif.gifTrigger == Trigger.THUMB && gif.replacesVideo(4099) && !gif.replacesVideo(4100));
        Random r = new Random(7);
        Effect last = null;
        for (int i = 0; i < 80; i++) {
            Effect next = Reaction.random(r, last);
            check(next != last && next != Effect.GIF && new Reaction(next, 0).duration > 0);
            last = next;
        }
        System.out.println("Gesture gates, snap, expression, timeline and random tests passed");
    }
}
