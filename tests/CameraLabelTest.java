package com.majkeylab.seliacam;

public final class CameraLabelTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    public static void main(String[] args) {
        check(CameraLabel.model("HUAWEI", "YAL-L21").equals("HUAWEI YAL-L21"));
        check(CameraLabel.model("Huawei", "HUAWEI YAL-L21").equals("HUAWEI YAL-L21"));
        check(CameraLabel.model(null, "unknown").equals("SeliaCam"));
        check(CameraLabel.valid("Studio \u017d \ud83d\udcf7"));
        check(CameraLabel.valid("x".repeat(63)));
        for (String bad : new String[]{null, " ", "\u200d", "x".repeat(64), "a\nb", "\u202e", "\ud800"})
            check(!CameraLabel.valid(bad));
        System.out.println("CameraLabel tests passed");
    }
}
