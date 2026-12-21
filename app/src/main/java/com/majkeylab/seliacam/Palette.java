package com.majkeylab.seliacam;

import android.content.res.Configuration;

final class Palette {
    static final int[] LABELS = {R.string.system, R.string.midnight, R.string.paper, R.string.amoled,
            R.string.ocean, R.string.orchid, R.string.sand, R.string.graphite, R.string.material};

    private static final Palette[] THEMES = {
        new Palette(R.style.Midnight, false, 0xff0C1114, 0xff192125, 0xff69E5B9, 0xff10392F),
        new Palette(R.style.Daylight, true, 0xffF3F7F6, 0xffFFFFFF, 0xff07694F, 0xffCDEFE4),
        new Palette(R.style.Black, false, 0xff000000, 0xff17191A, 0xffA4E8DE, 0xff143631),
        new Palette(R.style.Ocean, false, 0xff0D1524, 0xff19283E, 0xff82CFFF, 0xff133B59),
        new Palette(R.style.Orchid, false, 0xff18131F, 0xff2A2035, 0xffD7B3FF, 0xff482961),
        new Palette(R.style.Sand, true, 0xffFBF4E9, 0xffFFFCF5, 0xff964315, 0xffFFE2C4),
        new Palette(R.style.Graphite, false, 0xff141414, 0xff242424, 0xffFAFAFA, 0xff414141),
        new Palette(R.style.Material, true, 0xffF5F5FF, 0xffFFFFFF, 0xff3F51B5, 0xffDFE3FF)
    };
    final int style, background, panel, accent, selected;
    final boolean light;
    private Palette(int style, boolean light, int background, int panel, int accent, int selected) {
        this.style = style;
        this.light = light;
        this.background = background;
        this.panel = panel;
        this.accent = accent;
        this.selected = selected;
    }
    static Palette get(int index, Configuration config) {
        if (index >= 1 && index <= THEMES.length) return THEMES[index-1];
        return THEMES[(config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES ? 0 : 1];
    }
}
