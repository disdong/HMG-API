package kr.hscan.recorder;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * What the service and the screen share, and the small rules both use. Plain Java (no
 * Android), so test.sh checks it off the car.
 *
 * The screen talks to the service over the abstract socket @hscan_recorder: one line in
 * (a command), text out, then the service closes the connection. Answers to commands
 * are "ok <message>" or "err <message>"; status is key=value lines; values are
 * name, value, seconds since it changed (-1 never) and how many times, tab-separated.
 */
final class Proto {
    private Proto() {}

    static final String SOCKET = "hscan_recorder";
    static final String APP = "kr.hscan.recorder";
    static final String PACKAGE_ID = "hscan.recorder";
    static final String STATE = "/data/nemesis/state/" + PACKAGE_ID;
    static final String USB_DIR = "HscanRecorder";
    /** the second way in, TCP on 127.0.0.1 only (when the abstract socket can't be reached) */
    static final int TCP_PORT = 47811;

    static final long[] INTERVALS = { 500, 1000, 2000, 5000 };

    /** filesystems a USB stick shows up with on these units */
    private static final String[] STICK_FS = { "vfat", "exfat", "texfat", "sdfat", "ntfs", "tntfs", "fuseblk", "fuse" };

    /**
     * The USB stick's mount point from /proc/mounts, or "" when none: a writable mount whose
     * path has "usb" in it, on a stick filesystem. The raw mount (/mnt/media_rw) wins over
     * the views of it (/storage, fuse).
     */
    static String pickUsb(String mounts) {
        String best = "";
        int bestRank = 99;
        for (String l : mounts.split("\n")) {
            String[] p = l.trim().split(" ");
            if (p.length < 4) continue;
            String mp = p[1].replace("\\040", " ");
            if (!mp.toLowerCase(Locale.ROOT).contains("usb")) continue;
            boolean stick = false;
            for (String fs : STICK_FS) if (fs.equals(p[2])) stick = true;
            if (!stick) continue;
            if (("," + p[3] + ",").contains(",ro,")) continue;
            int rank = mp.startsWith("/mnt/media_rw/") ? 0 : mp.startsWith("/storage/") ? 1 : 2;
            if (rank < bestRank) { best = mp; bestRank = rank; }
        }
        return best;
    }

    /** words in a getter's name that point at what the owner wants to watch */
    private static final String[] WATCH = {
        "rpm", "oil", "cool", "temp", "tmp", "atf", "gear", "shift", "tire", "tpms", "press", "prs",
        "volt", "bat", "speed", "spd", "fuel", "eng", "trans", "odo", "accel", "brake", "throttle",
    };

    static boolean watched(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String w : WATCH) if (n.contains(w)) return true;
        return false;
    }

    /**
     * Who is on the other end of a TCP connection to 127.0.0.1:server from client port
     * `client`: the uid column of /proc/net/tcp (or tcp6, where IPv4 shows as
     * ::ffff:127.0.0.1) for the client's side of it. -1 when not found.
     */
    static int tcpUid(String table, int client, int server) {
        String cp = String.format(Locale.ROOT, ":%04X", client), sp = String.format(Locale.ROOT, ":%04X", server);
        for (String l : table.split("\n")) {
            String[] p = l.trim().split("\\s+");
            if (p.length < 8 || !p[1].toUpperCase(Locale.ROOT).endsWith(cp) || !p[2].toUpperCase(Locale.ROOT).endsWith(sp)) continue;
            String a = p[1].toUpperCase(Locale.ROOT), b = p[2].toUpperCase(Locale.ROOT);
            if (!a.startsWith("0100007F:") && !a.contains("FFFF00000100007F:")) continue;
            if (!b.startsWith("0100007F:") && !b.contains("FFFF00000100007F:")) continue;
            try { return Integer.parseInt(p[7]); } catch (NumberFormatException e) { return -1; }
        }
        return -1;
    }

    /** a package's uid from /data/system/packages.list ("name uid debug datadir ..."), -1 when not there */
    static int packageUid(String list, String pkg) {
        for (String l : list.split("\n")) {
            String[] p = l.trim().split(" ");
            if (p.length >= 2 && p[0].equals(pkg)) {
                try { return Integer.parseInt(p[1]); } catch (NumberFormatException e) { return -1; }
            }
        }
        return -1;
    }

    static Map<String, String> kv(String text) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (String l : text.split("\n")) {
            int i = l.indexOf('=');
            if (i > 0) m.put(l.substring(0, i), l.substring(i + 1));
        }
        return m;
    }

    /** one field of a tab-separated line: no tabs or line breaks inside */
    static String field(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    static String size(long b) {
        if (b < 1024) return b + "B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1fKB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1fMB", b / (1024.0 * 1024));
        return String.format(Locale.US, "%.2fGB", b / (1024.0 * 1024 * 1024));
    }

    static String duration(long s) {
        if (s < 60) return s + "초";
        if (s < 3600) return (s / 60) + "분 " + (s % 60) + "초";
        return (s / 3600) + "시간 " + (s % 3600 / 60) + "분";
    }

    /** a setting the screen may change, and whether the value is one it may take */
    static boolean validSetting(String key, String value) {
        if ("interval_ms".equals(key)) {
            for (long i : INTERVALS) if (String.valueOf(i).equals(value)) return true;
            return false;
        }
        if ("raw".equals(key) || "autostart".equals(key) || "autoexport".equals(key)) return "0".equals(value) || "1".equals(value);
        return false;
    }
}
