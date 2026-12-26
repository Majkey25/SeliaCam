package com.majkeylab.seliacam;

import android.content.SharedPreferences;

/** A complete picture recipe. Manual edits also preserve the other layers of the recipe. */
final class Look {
    enum Tone {
        TEMPERATURE(R.string.temperature, R.drawable.ic_temperature),
        TINT(R.string.tint, R.drawable.ic_drop),
        YELLOW(R.string.yellow, R.drawable.ic_sun),
        SATURATION(R.string.saturation, R.drawable.ic_color),
        BRIGHTNESS(R.string.brightness, R.drawable.ic_sun),
        CONTRAST(R.string.contrast, R.drawable.ic_contrast),
        HIGHLIGHTS(R.string.highlights, R.drawable.ic_spark),
        SHADOWS(R.string.shadows, R.drawable.ic_moon),
        SHARPNESS(R.string.sharpness, R.drawable.ic_focus, 0),
        VIGNETTE(R.string.vignette, R.drawable.ic_vignette, 45),
        RETRO(R.string.retro, R.drawable.ic_retro, 65),
        GRAIN(R.string.grain, R.drawable.ic_grain, 40),
        VHS(R.string.vhs, R.drawable.ic_vhs, 60),
        LEAK(R.string.leak, R.drawable.ic_leak, 50),
        GLOW(R.string.glow, R.drawable.ic_glow, 50);

        final int label, icon, min, quickLevel;
        final String key = "look." + name();

        Tone(int label, int icon) { this(label, icon, -1); }

        Tone(int label, int icon, int quickLevel) {
            this.label = label;
            this.icon = icon;
            this.quickLevel = quickLevel;
            min = quickLevel < 0 ? -100 : 0;
        }

        boolean isEffect() { return quickLevel > 0; }
    }

    enum Preset {
        NATURAL(R.string.natural, R.drawable.ic_camera),
        MODERN(R.string.modern, R.drawable.ic_spark, -10, 0, -35, 5, 5, 10, -15, 15, 20),
        BRIGHT(R.string.bright, R.drawable.ic_sun, -5, 0, -15, 5, 35, 5, -10, 35, 15),
        VIVID(R.string.vivid, R.drawable.ic_color, 0, 0, 0, 40, 5, 30, 0, 0, 30),
        CINEMA(R.string.cinema, R.drawable.ic_film, -10, -5, -20, -20, -5, 45, -20, -15, 20, 45),
        WARM(R.string.warm, R.drawable.ic_sunset, 30, 5, 0, 10, 5, 5, 0, 10, 10),
        COOL(R.string.cool, R.drawable.ic_cool, -35, 0, -20, 0, 5, 10, 0, 5, 15),
        MONO(R.string.mono, R.drawable.ic_contrast, 0, 0, 0, -100, 0, 35, -10, 0, 30, 20),
        FILM(R.string.film, R.drawable.ic_roll, 5, 5, -10, -10, 0, 15, -20, 5, 10, 30, 55, 40, 0, 15, 20),
        TAPE(R.string.tape, R.drawable.ic_vhs, -5, 5, 0, 15, 5, 20, -15, 0, 0, 25, 20, 25, 70),
        FADED(R.string.faded, R.drawable.ic_retro, 15, 5, 0, -35, 10, -15, -25, 10, 0, 40, 90, 20, 0, 50, 25),
        CUSTOM(R.string.custom, R.drawable.ic_tune);

        final int label, icon;
        private final int[] values;
        Preset(int label, int icon, int... values) {
            this.label = label;
            this.icon = icon;
            // Omitted trailing controls are neutral.
            this.values = java.util.Arrays.copyOf(values, Tone.values().length);
        }
    }

    static final int STEP = 5;
    static final String KEY = "look";
    private static final String STRENGTH = "look.strength";

    final Preset preset;
    final int strength;
    private final int[] values = new int[Tone.values().length];

    Look(SharedPreferences p) {
        Preset saved = Preset.NATURAL;
        String name = p.getString(KEY, "");
        for (Preset candidate : Preset.values()) if (candidate.name().equals(name)) saved = candidate;
        preset = saved;
        strength = saved == Preset.NATURAL ? 100 : Math.max(0, Math.min(100, p.getInt(STRENGTH, 100)));
        for (Tone tone : Tone.values()) {
            int value = saved == Preset.CUSTOM ? p.getInt(tone.key, 0) : saved.values[tone.ordinal()];
            values[tone.ordinal()] = Math.max(tone.min, Math.min(100, value));
        }
    }

    int get(Tone tone) { return values[tone.ordinal()]; }

    int effectCount() {
        int count = 0;
        for (Tone tone : Tone.values()) if (tone.isEffect() && get(tone) > 0) count++;
        return count;
    }

    static boolean hasCustom(SharedPreferences p) { return p.contains(Tone.YELLOW.key); }

    static void select(SharedPreferences p, Preset preset) {
        p.edit().putString(KEY, preset.name()).putInt(STRENGTH,
                preset == Preset.CUSTOM ? p.getInt("look.customStrength", 100) : 100).apply();
    }

    void strength(SharedPreferences p, int level) {
        SharedPreferences.Editor edit = p.edit().putInt(STRENGTH, level);
        if (preset == Preset.CUSTOM) edit.putInt("look.customStrength", level);
        edit.apply();
    }

    private SharedPreferences.Editor custom(SharedPreferences p) {
        SharedPreferences.Editor edit = p.edit().putString(KEY, Preset.CUSTOM.name());
        edit.putInt(STRENGTH, strength).putInt("look.customStrength", strength);
        for (Tone tone : Tone.values()) edit.putInt(tone.key, get(tone));
        return edit;
    }

    void adjust(SharedPreferences p, Tone changed, int value) {
        custom(p).putInt(changed.key, value).apply();
    }

    void clearEffects(SharedPreferences p) {
        SharedPreferences.Editor edit = custom(p);
        for (Tone tone : Tone.values()) if (tone.isEffect()) edit.putInt(tone.key, 0);
        edit.apply();
    }
}
