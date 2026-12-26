package com.majkeylab.seliacam;

import android.content.SharedPreferences;

final class Settings {
    final String camera;
    final int width, height, fps, bitrate, ev, rotation;
    final boolean torch, autoTorch, stabilization, lockFocus, lockWhiteBalance, mirror, mic;
    final float zoom;

    static String cameraLabel(SharedPreferences prefs) {
        return CameraLabel.display(prefs.getString(CameraLabel.KEY, null),
                prefs.getString("cameraLabel", null));
    }

    Settings(SharedPreferences p) {
        camera = p.getString("camera", "0");
        width = p.getInt("width", 1280);
        height = p.getInt("height", width * 9 / 16);
        fps = p.getInt("fps", 30);
        bitrate = p.getInt("mbps", 6) * 1000000;
        ev = p.getInt("ev", 0);
        rotation = p.getInt("rotation", 0);
        torch = p.getBoolean("torch", true);
        autoTorch = p.getBoolean("autoTorch", false);
        mic = p.getBoolean("mic", false);
        stabilization = p.getBoolean("stabilization", false);
        lockFocus = p.getBoolean("lockFocus", false);
        lockWhiteBalance = p.getBoolean("lockWhiteBalance", false);
        mirror = p.getBoolean("mirror", false);
        zoom = p.getFloat("zoom", 1f);
    }
}
