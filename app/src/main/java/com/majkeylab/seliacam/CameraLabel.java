package com.majkeylab.seliacam;

import java.util.Locale;

final class CameraLabel {
    static final String DEFAULT = "Lensvia";
    static final String KEY = "cameraLabelV2";

    // Existing installs can store the old default explicitly.
    static String display(String saved, String legacy) {
        if (valid(saved)) return saved;
        return "SeliaCam".equals(legacy) || !valid(legacy) ? DEFAULT : legacy;
    }

    static String model(String manufacturer, String model) {
        String make = manufacturer == null ? "" : manufacturer.trim();
        String name = model == null ? "" : model.trim();
        if (!valid(name) || name.equalsIgnoreCase("unknown")) return DEFAULT;
        if (valid(make) && !make.equalsIgnoreCase("unknown") &&
                !name.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT)) &&
                valid(make + " " + name)) return make + " " + name;
        return name;
    }

    static boolean valid(String name) {
        if (name == null || name.length() > 63) return false;
        boolean visible = false;
        for (int i = 0; i < name.length();) {
            int cp = name.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0x200d) continue;
            int kind = Character.getType(cp);
            if (kind == Character.CONTROL || kind == Character.FORMAT || kind == Character.SURROGATE ||
                    kind == Character.LINE_SEPARATOR || kind == Character.PARAGRAPH_SEPARATOR) return false;
            if (!Character.isSpaceChar(cp)) visible = true;
        }
        return visible;
    }
}
