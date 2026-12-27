package com.majkeylab.seliacam;

import java.util.Random;
import static com.majkeylab.seliacam.Motion.Effect;
import static com.majkeylab.seliacam.Motion.Trigger;

public final class SignalsTest {
    private static void check(boolean pass) {
        if (!pass) throw new AssertionError();
    }
    public static void main(String[] args) {
        Signals signals = new Signals();
        check(signals.hand(0, "Victory", .80f, 1, true) == null);
        check(signals.hand(330, "Victory", .80f, 1, true) == Trigger.VICTORY);
        check(signals.hand(800, "Victory", .80f, 1, true) == null);
        check(signals.hand(1010, "", 0, -1, true) == null);
        check(signals.hand(1100, "Victory", .80f, 1, true) == null);
        check(signals.hand(1510, "Victory", .80f, 1, true) == null);
        check(signals.hand(1770, "", 0, -1, true) == null);
        check(signals.hand(1900, "Closed_Fist", .9f, .9f, true) == null);
        check(signals.hand(2220, "Closed_Fist", .9f, .9f, true) == Trigger.FIST);
        check(signals.hand(2300, "", 0, .1f, true) == null);
        check(signals.hand(2390, "", 0, .2f, true) == null);
        check(signals.hand(2480, "", 0, -1, true) == null);
        check(signals.hand(2570, "", 0, .72f, true) == Trigger.SNAP);
        check(signals.hand(2700, "", 0, 1, true) == null);
        check(signals.hand(2800, "", 0, .1f, true) == null);
        check(signals.hand(2950, "", 0, .2f, true) == null);
        check(signals.hand(3400, "", 0, 1, true) == null);
        check(signals.face(0, 0, .9f, .9f, 0, 0) == null);
        check(signals.face(180, 0, .9f, .9f, 0, 0) == null);
        check(signals.face(260, 0, .9f, .1f, 0, 0) == null);
        check(signals.face(420, 0, .9f, .1f, 0, 0) == Trigger.WINK);
        check(signals.face(800, 0, 0, 0, .8f, .1f) == null);
        check(signals.face(1000, 0, 0, 0, .8f, .7f) == null);
        check(signals.face(1400, 0, 0, 0, .8f, .7f) == Trigger.SURPRISE);
        Reaction dust = new Reaction(Effect.DUST, 0);
        Reaction reveal = new Reaction(Effect.RETURN, 0);
        Reaction both = new Reaction(Effect.BOTH, 0);
        check(dust.position(0) == 0 && !dust.expired(9000) && dust.position(9000) == 1);
        check(reveal.position(0) == 1 && reveal.position(1500) == 0 && reveal.expired(1500));
        check(both.position(0) == 0 && both.position(1680) == 1 && both.position(3500) == 0);
        check(new Reaction(Effect.GIF, 0).expired(4000));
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
