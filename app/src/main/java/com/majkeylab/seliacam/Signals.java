package com.majkeylab.seliacam;

import static com.majkeylab.seliacam.Motion.Trigger;

/** Time-based gates. A held gesture must be released before it can fire again. */
final class Signals {
    private static final class Hold {
        Trigger candidate;
        long since, last, released;
        boolean latched;
        Trigger sample(long now, Trigger value, int dwell) {
            if (now - last > 650) candidate = null;
            last = now;
            if (candidate != value) {
                candidate = value;
                since = now;
            }
            if (value == null) {
                if (now - released >= 230) latched = false;
            } else {
                released = now;
                if (!latched && now - since >= dwell) {
                    latched = true;
                    return value;
                }
            }
            return null;
        }
    }

    private final Hold hand = new Hold(), face = new Hold();
    private long touching = -1, pinched = -1;
    private boolean armed;

    // Distances are relative to palm size. This detects a visual pinch and release,
    // not the sound of fingers snapping.
    Trigger hand(long now, String pose, float confidence, float gap, boolean snap) {
        if (snap && gap >= 0 && gap < .28f) {
            if (pinched < 0 || now - pinched > 280) touching = now;
            pinched = now;
            if (now - touching >= 75) armed = true;
            hand.sample(now, null, 0);
            return null;
        }
        if (!snap || now - pinched > 360) armed = false;
        if (armed && gap > .56f) {
            armed = false;
            pinched = -1;
            return Trigger.SNAP;
        }
        Trigger t = confidence < .66f ? null : switch (pose) {
            case "Victory" -> Trigger.VICTORY;
            case "Open_Palm" -> Trigger.PALM;
            case "Closed_Fist" -> Trigger.FIST;
            case "Thumb_Up" -> Trigger.THUMB;
            case "ILoveYou" -> Trigger.HEART;
            default -> null;
        };
        return hand.sample(now, t, 300);
    }

    Trigger face(long now, float smile, float left, float right, float jaw, float brow) {
        boolean wink = Math.max(left, right) > .67f && Math.min(left, right) < .24f;
        Trigger t = wink ? Trigger.WINK : jaw > .42f && brow > .32f ? Trigger.SURPRISE
                : smile > .66f ? Trigger.SMILE : null;
        return face.sample(now, t, wink ? 125 : 360);
    }
}
