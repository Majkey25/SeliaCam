package com.majkeylab.seliacam;

import java.util.Set;

import static com.majkeylab.seliacam.Motion.Trigger;

/** Time-based gates. A held gesture must be released before it can fire again. */
final class Signals {
    private static final class Hold {
        Trigger candidate, latched;
        long since, last, released;
        Trigger sample(long now, Trigger value, int dwell, boolean directSwitch) {
            if (now - last > 650) candidate = null;
            last = now;
            if (candidate != value) {
                candidate = value;
                since = now;
            }
            if (value == null) {
                if (now - released >= 230) latched = null;
            } else {
                released = now;
                if ((latched == null || directSwitch && latched != value) && now - since >= dwell) {
                    latched = value;
                    return value;
                }
            }
            return null;
        }
    }

    private final Hold hand = new Hold(), face = new Hold();
    private final Set<Trigger> enabled;
    private long touching = -1, pinched = -1, lastHand = -1, releaseWindow;
    private boolean armed;

    Signals(Set<Trigger> enabled) { this.enabled = enabled; }

    // Distances are relative to palm size. This detects a visual pinch and release,
    // not the sound of fingers snapping.
    Trigger hand(long now, String pose, float confidence, float gap) {
        boolean snap = enabled.contains(Trigger.SNAP);
        long interval = lastHand < 0 ? 0 : now - lastHand;
        lastHand = now;
        if (snap && gap >= 0 && gap < .28f) {
            // Allow two consecutive pinch samples on slower devices, but never span a stall.
            if (pinched < 0 || now - pinched > Math.max(280, Math.min(520, interval))) {
                touching = now;
                armed = false;
            }
            pinched = now;
            if (now - touching >= 75) {
                armed = true;
                releaseWindow = Math.max(360, Math.min(600, interval + 100));
            }
            hand.sample(now, null, 0, true);
            return null;
        }
        if (!snap || now - pinched > releaseWindow) armed = false;
        if (gap > .56f) {
            pinched = -1;
            if (armed) {
                armed = false;
                return Trigger.SNAP;
            }
        }
        Trigger t = confidence < .66f ? null : switch (pose) {
            case "Victory" -> Trigger.VICTORY;
            case "Open_Palm" -> Trigger.PALM;
            case "Closed_Fist" -> Trigger.FIST;
            case "Thumb_Up" -> Trigger.THUMB;
            case "ILoveYou" -> Trigger.HEART;
            default -> null;
        };
        return hand.sample(now, t != null && enabled.contains(t) ? t : null, 300, true);
    }

    Trigger face(long now, float smile, float left, float right, float jaw, float brow) {
        boolean wink = enabled.contains(Trigger.WINK) && Math.max(left, right) > .67f && Math.min(left, right) < .24f;
        Trigger t = wink ? Trigger.WINK
                : enabled.contains(Trigger.SURPRISE) && jaw > .42f && brow > .32f ? Trigger.SURPRISE
                : enabled.contains(Trigger.SMILE) && smile > .66f ? Trigger.SMILE : null;
        return face.sample(now, t, wink ? 125 : 360, false);
    }
}
