#!/bin/sh
# Off-car checks for what decides which hscan methods get called (SafeFilter) and what a
# value may show (Values). Plain javac; no Android SDK or car needed.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/src/kr/hscan/recorder" "$W/classes"
cp "$HERE/app/java/kr/hscan/recorder/SafeFilter.java" "$HERE/app/java/kr/hscan/recorder/Values.java" "$W/src/kr/hscan/recorder/"
cat > "$W/src/kr/hscan/recorder/FilterTest.java" <<'EOF'
package kr.hscan.recorder;

public class FilterTest {
    static int fails;
    static final Class<?>[] NONE = {};
    static final Class<?>[] UNIT = { byte.class };

    static void reads(String name, Class<?>[] p, Class<?> r) { check(name, SafeFilter.whyNot(name, p, r), true); }
    static void skips(String name, Class<?>[] p, Class<?> r) { check(name, SafeFilter.whyNot(name, p, r), false); }
    static void check(String name, String why, boolean want) {
        if (why.isEmpty() != want) { fails++; System.out.println("FAIL " + name + ": " + (want ? "should be read, got: " + why : "should be skipped")); }
    }
    static void eq(String what, String got, String want) {
        if (!got.equals(want)) { fails++; System.out.println("FAIL " + what + ": got [" + got + "], want [" + want + "]"); }
    }

    public static void main(String[] a) {
        // getters HMG-API already reads on cars (docs/hook-points.md): all readable
        reads("getCarSpeed", UNIT, float.class);
        reads("IsCarMoving", NONE, boolean.class);
        reads("navi_getSasAngleVal", NONE, float.class);
        reads("getAccelPdlVal", NONE, float.class);
        reads("getCylPrsrVal", NONE, float.class);
        reads("getBatSoc", NONE, int.class);
        reads("getXEV_Bms_GDS_SOH", NONE, int.class);
        reads("getBATSNSRInvalid", NONE, byte.class);
        reads("get_BAT_AuxBattOpt", NONE, byte.class);
        reads("getGearPosition", NONE, int.class);
        reads("getEngineRpm", NONE, float.class);
        reads("getLatAccel", NONE, float.class);
        reads("isDoorOpen", NONE, boolean.class);
        reads("getVehicleModelName", NONE, String.class);
        reads("getTpmsData", NONE, byte[].class);
        reads("getOdometer", UNIT, float.class);

        // writes, requests, personal data, arguments, objects: never called
        skips("setCanSignalValue", new Class<?>[] { int.class, int.class }, void.class);
        skips("requestDiag", NONE, int.class);
        skips("resetDrivingInfo", NONE, void.class);
        skips("requestModemReset", NONE, void.class);
        skips("setValetModeOnOff", new Class<?>[] { boolean.class }, void.class);
        skips("reqResetSignals", NONE, void.class);
        skips("getVIN", NONE, String.class);
        skips("getVinNumber", NONE, String.class);
        skips("getSerialNo", NONE, String.class);
        skips("getPhoneNumber", NONE, String.class);
        skips("getIMEI", NONE, String.class);
        skips("getGpsLatitude", NONE, double.class);
        skips("getDtcList", NONE, int[].class);
        skips("getDiagResult", NONE, int.class);
        skips("getUserProfile", NONE, int.class);
        skips("registerCallback", new Class<?>[] { Object.class }, void.class);
        skips("getSignal", new Class<?>[] { int.class }, int.class);
        skips("getInfo", NONE, Object.class);
        skips("asBinder", NONE, Object.class);
        skips("navi_setSomething", NONE, void.class);
        skips("getAndResetCounter", NONE, int.class);
        skips("getMacAddress", NONE, String.class);

        eq("words", SafeFilter.words("getXEV_Bms_GDS_SOH").toString(), "[get, xev, bms, gds, soh]");
        eq("words", SafeFilter.words("getVINNumber").toString(), "[get, vin, number]");
        eq("words", SafeFilter.words("IsCarMoving").toString(), "[is, car, moving]");
        eq("words", SafeFilter.words("getBATSNSRInvalid").toString(), "[get, batsnsr, invalid]");

        // values: personal-looking text hidden, numbers as they are, CSV-safe
        eq("vin", Values.text("KNAL1234567890123"), Values.HIDDEN);
        eq("phone", Values.text("010-1234-5678"), Values.HIDDEN);
        eq("email", Values.text("a@b.kr"), Values.HIDDEN);
        eq("mac", Values.text("00:11:22:aa:bb:cc"), Values.HIDDEN);
        eq("model", Values.text("K7 PREMIER"), "K7 PREMIER");
        eq("float", Values.text(Float.valueOf(87.5f)), "87.5");
        eq("bytes", Values.text(new byte[] { 1, (byte) 0xff }), "0x01ff");
        eq("ints", Values.text(new int[] { 32, 33 }), "[32, 33]");
        eq("csv", Values.csv("a,b"), "\"a,b\"");
        eq("csv", Values.csv("x\"y"), "\"x\"\"y\"");
        eq("csv", Values.csv("12"), "12");

        if (fails > 0) { System.out.println(fails + " failed"); System.exit(1); }
        System.out.println("hscan-recorder filter: ok");
    }
}
EOF
javac -encoding UTF-8 -nowarn -d "$W/classes" "$W"/src/kr/hscan/recorder/*.java
java -cp "$W/classes" kr.hscan.recorder.FilterTest
