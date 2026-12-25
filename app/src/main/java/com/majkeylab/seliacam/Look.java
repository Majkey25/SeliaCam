package com.majkeylab.seliacam;

import android.content.SharedPreferences;

/** Picture adjustments and the presets built from them. */
final class Look {
    /** Sliders in display order. Zero leaves the camera picture unchanged. */
    enum Tone {
        TEMPERATURE(R.string.temperature, -100),
        TINT(R.string.tint, -100),
        YELLOW(R.string.yellow, -100),
        SATURATION(R.string.saturation, -100),
        BRIGHTNESS(R.string.brightness, -100),
        CONTRAST(R.string.contrast, -100),
        HIGHLIGHTS(R.string.highlights, -100),
        SHADOWS(R.string.shadows, -100),
        SHARPNESS(R.string.sharpness, 0),
        VIGNETTE(R.string.vignette, 0);

        final int label, min;
        final String key = "look." + name();
        Tone(int label, int min) {
            this.label = label;
            this.min = min;
        }
    }

    enum Preset {
        NATURAL(R.string.natural, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        MODERN(R.string.modern, -10, 0, -35, 5, 5, 10, -15, 15, 20, 0),
        BRIGHT(R.string.bright, -5, 0, -15, 5, 35, 5, -10, 35, 15, 0),
        VIVID(R.string.vivid, 0, 0, 0, 40, 5, 30, 0, 0, 30, 0),
        CINEMA(R.string.cinema, -10, -5, -20, -20, -5, 45, -20, -15, 20, 45),
        WARM(R.string.warm, 30, 5, 0, 10, 5, 5, 0, 10, 10, 0),
        COOL(R.string.cool, -35, 0, -20, 0, 5, 10, 0, 5, 15, 0),
        MONO(R.string.mono, 0, 0, 0, -100, 0, 35, -10, 0, 30, 20),
        CUSTOM(R.string.custom);

        final int label;
        private final int[] values;
        Preset(int label, int... values) {
            this.label = label;
            this.values = values;
        }
    }

    static final int STEP = 5;
    static final String KEY = "look";

    final Preset preset;
    private final int[] values = new int[Tone.values().length];

    Look(SharedPreferences p) {
        Preset saved = Preset.NATURAL;
        String name = p.getString(KEY, "");
        for (Preset candidate : Preset.values()) if (candidate.name().equals(name)) saved = candidate;
        preset = saved;
        for (Tone tone : Tone.values()) {
            int value = saved == Preset.CUSTOM ? p.getInt(tone.key, 0) : saved.values[tone.ordinal()];
            values[tone.ordinal()] = Math.max(tone.min, Math.min(100, value));
        }
    }

    int get(Tone tone) { return values[tone.ordinal()]; }

    static boolean hasCustom(SharedPreferences p) { return p.contains(Tone.YELLOW.key); }

    static void select(SharedPreferences p, Preset preset) { p.edit().putString(KEY, preset.name()).apply(); }

    /** Any manual change starts from the visible picture and becomes the custom look. */
    void adjust(SharedPreferences p, Tone changed, int value) {
        SharedPreferences.Editor edit = p.edit().putString(KEY, Preset.CUSTOM.name());
        for (Tone tone : Tone.values()) edit.putInt(tone.key, tone == changed ? value : get(tone));
        edit.apply();
    }
}
