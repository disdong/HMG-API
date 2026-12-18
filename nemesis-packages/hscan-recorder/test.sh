#!/bin/sh
# Off-car checks: what decides which hscan methods get called (SafeFilter), what a value
# may show (Values), the service's small rules (Proto: which mount is the USB stick, the
# settings it takes), then the package's scripts against a fake head unit (scripts-test.sh).
# Plain javac and sh; no Android SDK or car needed.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/src/kr/hscan/recorder" "$W/classes"
cp "$HERE/app/java/kr/hscan/recorder/SafeFilter.java" "$HERE/app/java/kr/hscan/recorder/Values.java" "$HERE/app/java/kr/hscan/recorder/Proto.java" "$W/src/kr/hscan/recorder/"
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

        // the USB stick: the raw mount first, never a read-only one or a system mount
        String m = "/dev/block/vold/8:1 /mnt/media_rw/usb0 vfat rw,dirsync,nosuid 0 0\n"
                 + "/dev/fuse /storage/usb0 fuse rw,nosuid,nodev 0 0\n"
                 + "/dev/block/mmcblk0p9 /system ext4 ro,relatime 0 0\n";
        eq("usb", Proto.pickUsb(m), "/mnt/media_rw/usb0");
        eq("usb view only", Proto.pickUsb("/dev/fuse /storage/usb1 fuse rw,nosuid 0 0\n"), "/storage/usb1");
        eq("usb read-only", Proto.pickUsb("/dev/block/vold/8:1 /mnt/media_rw/usb0 vfat ro,nosuid 0 0\n"), "");
        eq("usb debugfs", Proto.pickUsb("none /sys/kernel/debug/usb debugfs rw 0 0\n"), "");
        eq("no usb", Proto.pickUsb("rootfs / rootfs ro 0 0\n"), "");
        eq("watched rpm", String.valueOf(Proto.watched("getEngineRpm")), "true");
        eq("watched oil", String.valueOf(Proto.watched("getEngOilTemp")), "true");
        eq("not watched", String.valueOf(Proto.watched("getAudioMode")), "false");
        eq("setting", String.valueOf(Proto.validSetting("interval_ms", "1000")), "true");
        eq("setting bad", String.valueOf(Proto.validSetting("interval_ms", "1")), "false");
        eq("setting raw", String.valueOf(Proto.validSetting("raw", "1")), "true");
        eq("setting unknown", String.valueOf(Proto.validSetting("rm", "1")), "false");
        eq("kv", Proto.kv("a=1\nb=x=y\n").toString(), "{a=1, b=x=y}");
        eq("field", Proto.field("a\tb\nc"), "a b c");
        eq("size", Proto.size(1536), "1.5KB");
        // TCP fallback: the caller's uid from /proc/net/tcp(6); the app's uid from packages.list
        String tcp = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                   + "   0: 0100007F:BAC3 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 1001\n"
                   + "   1: 0100007F:BAC3 0100007F:A1B2 01 00000000:00000000 00:00000000 00000000     0        0 1002\n"
                   + "   2: 0100007F:A1B2 0100007F:BAC3 01 00000000:00000000 00:00000000 00000000 10057        0 1003\n";
        eq("tcp uid", String.valueOf(Proto.tcpUid(tcp, 0xA1B2, 47811)), "10057");
        eq("tcp uid unknown port", String.valueOf(Proto.tcpUid(tcp, 0xA1B3, 47811)), "-1");
        String tcp6 = "   0: 0000000000000000FFFF00000100007F:A1B2 0000000000000000FFFF00000100007F:BAC3 01 00000000:00000000 00:00000000 00000000 10058 0 7\n";
        eq("tcp6 uid", String.valueOf(Proto.tcpUid(tcp6, 0xA1B2, 47811)), "10058");
        eq("tcp not loopback", String.valueOf(Proto.tcpUid("   0: 0A00000A:A1B2 0100007F:BAC3 01 0:0 0:0 0 10059 0 7\n", 0xA1B2, 47811)), "-1");
        String pl = "com.android.foo 10011 0 /data/data/com.android.foo default 3003\nkr.hscan.recorder 10123 0 /data/data/kr.hscan.recorder default 3003\n";
        eq("package uid", String.valueOf(Proto.packageUid(pl, "kr.hscan.recorder")), "10123");
        eq("package uid missing", String.valueOf(Proto.packageUid(pl, "kr.other")), "-1");

        if (fails > 0) { System.out.println(fails + " failed"); System.exit(1); }
        System.out.println("hscan-recorder filter: ok");
    }
}
EOF
javac -encoding UTF-8 -nowarn -d "$W/classes" "$W"/src/kr/hscan/recorder/*.java
java -cp "$W/classes" kr.hscan.recorder.FilterTest
sh "$HERE/scripts-test.sh"
