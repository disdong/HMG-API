package kr.hscan.recorder;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.StatFs;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * The recording service: NEMESIS starts svc/rec.sh as root at boot and keeps it running,
 * and rec.sh runs this class from the installed app with app_process. It reads hscan,
 * writes the files to its own folder (/data/nemesis/state/hscan.recorder/out), copies
 * them to a USB stick, and answers the app's screen on @hscan_recorder (Proto).
 *
 * Its log goes three ways: stdout (NEMESIS Manager › Logs), daemon.log next to the data
 * (copied to the stick with each export) and the last lines in memory for the screen.
 * The log says what the service did, never a value it read.
 */
public final class Daemon implements Recorder.Log {
    static final long STORE_CAP = 400L * 1024 * 1024;   // the oldest files go past this
    static final long MIN_FREE = 300L * 1024 * 1024;    // /data free space under this: recording stops
    static final long LOG_CAP = 512 * 1024;
    static final int RING = 400;

    final File state, out, cfgFile, logFile;
    final Properties cfg = new Properties();
    final Recorder rec;
    private final ArrayDeque<String> ring = new ArrayDeque<String>();
    final long born = SystemClock.elapsedRealtime();
    volatile String busy = "";
    volatile String exportState = "아직 안 함";
    volatile String usb = "";
    private volatile int appUid = -1;
    private final Object jobLock = new Object();

    Daemon(File state) {
        this.state = state;
        this.out = new File(state, "out");
        this.cfgFile = new File(state, "config");
        this.logFile = new File(state, "daemon.log");
        state.mkdirs();
        rec = new Recorder(out, this);
    }

    public static void main(String[] a) {
        Daemon d = new Daemon(new File(a.length > 0 ? a[0] : Proto.STATE));
        try {
            d.run();
        } catch (Throwable t) {
            d.log("멈춤: " + t);
            System.exit(1);
        }
    }

    // ---- log ----

    public void log(String s) {
        String l = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s;
        synchronized (ring) {
            ring.addLast(l);
            while (ring.size() > RING) ring.removeFirst();
            System.out.println(l);
            System.out.flush();
            try {
                if (logFile.length() > LOG_CAP) logFile.renameTo(new File(state, "daemon.log.1"));
                Writer w = new OutputStreamWriter(new FileOutputStream(logFile, true), "UTF-8");
                try { w.write(l + "\n"); } finally { w.close(); }
            } catch (IOException ignored) {
                // the ring and stdout still have it
            }
        }
    }

    // ---- settings ----

    private void loadCfg() {
        cfg.setProperty("interval_ms", "1000");
        cfg.setProperty("raw", "0");
        cfg.setProperty("autostart", "0");
        cfg.setProperty("autoexport", "1");
        Properties saved = new Properties();
        try {
            InputStream in = new FileInputStream(cfgFile);
            try { saved.load(in); } finally { in.close(); }
        } catch (IOException ignored) {
            // first start: the defaults
        }
        for (String k : saved.stringPropertyNames()) {
            if (Proto.validSetting(k, saved.getProperty(k))) cfg.setProperty(k, saved.getProperty(k));
        }
        apply();
    }

    private void apply() {
        rec.intervalMs = Long.parseLong(cfg.getProperty("interval_ms"));
        rec.rawOn = "1".equals(cfg.getProperty("raw"));
    }

    private void saveCfg() {
        try {
            OutputStream o = new FileOutputStream(cfgFile);
            try { cfg.store(o, "hscan.recorder"); } finally { o.close(); }
        } catch (IOException e) {
            log("설정 저장 실패: " + e.getMessage());
        }
    }

    boolean on(String k) { return "1".equals(cfg.getProperty(k)); }

    // ---- background jobs: one at a time ----

    interface Job { String run() throws Exception; }

    String job(final String what, final Job j) {
        synchronized (jobLock) {
            if (!busy.isEmpty()) return "err 다른 작업 중: " + busy;
            busy = what;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    String r = j.run();
                    if (r != null) log(what + ": " + r);
                } catch (Throwable t) {
                    log(what + " 실패: " + (t.getMessage() == null ? t.toString() : t.getMessage()));
                } finally {
                    busy = "";
                }
            }
        }, "job").start();
        return "ok " + what + " 시작";
    }

    // ---- main loop ----

    void run() throws Exception {
        log("서비스 시작 v" + Version.NAME + " (pid " + android.os.Process.myPid() + ", " + Hscan.prop("ro.build.product") + ")");
        appUid = appUid();
        recoverParts();
        log("앱 uid " + appUid + ", SELinux " + selinux() + ", 실행 환경 " + read("/proc/self/attr/current").trim());
        loadCfg();
        new Thread(new Runnable() { public void run() { housekeeping(); } }, "housekeeping").start();
        if (on("autostart")) {
            job("자동 기록 시작", new Job() {
                public String run() throws Exception {
                    // at boot hscan can come up after us: try for about five minutes
                    for (int i = 0; ; i++) {
                        try {
                            rec.start();
                            return null;
                        } catch (Exception e) {
                            if (i >= 20) throw e;
                            if (i == 0) log("hscan 준비 안 됨, 기다림: " + e.getMessage());
                            Thread.sleep(15000);
                        }
                    }
                }
            });
        } else {
            try { rec.hscan(); } catch (Exception e) { log("hscan 아직 연결 안 됨: " + e.getMessage()); }
        }
        serve();
    }

    private void serve() throws Exception {
        new Thread(new Runnable() { public void run() { serveTcp(); } }, "tcp").start();
        LocalServerSocket ss = null;
        for (int i = 0; ss == null; i++) {
            try {
                ss = new LocalServerSocket(Proto.SOCKET);
                log("@" + Proto.SOCKET + " 대기 중");
            } catch (IOException e) {
                if (i == 0) log("@" + Proto.SOCKET + " 를 못 엶 (" + e.getMessage() + "): 30초마다 다시 시도");
                Thread.sleep(30000);
            }
        }
        for (;;) {
            final LocalSocket c = ss.accept();
            new Thread(new Runnable() {
                public void run() {
                    try {
                        c.setSoTimeout(5000);
                        handle("소켓", c.getPeerCredentials().getUid(), c.getInputStream(), c.getOutputStream());
                    } catch (Exception e) {
                        // the screen went away
                    } finally {
                        try { c.close(); } catch (IOException ignored) { /* closed */ }
                    }
                }
            }, "client").start();
        }
    }

    /**
     * The second way in, for when the app can't reach the abstract socket: TCP on
     * 127.0.0.1 only. The caller's uid comes from the kernel's table of TCP connections
     * (/proc/net/tcp, tcp6), the same check as the socket's.
     */
    private void serveTcp() {
        java.net.ServerSocket ss = null;
        for (int i = 0; ss == null; i++) {
            try {
                ss = new java.net.ServerSocket(Proto.TCP_PORT, 8, java.net.InetAddress.getByName("127.0.0.1"));
                log("127.0.0.1:" + Proto.TCP_PORT + " 대기 중");
            } catch (IOException e) {
                if (i == 0) log("127.0.0.1:" + Proto.TCP_PORT + " 를 못 엶 (" + e.getMessage() + "): 30초마다 다시 시도");
                try { Thread.sleep(30000); } catch (InterruptedException x) { return; }
            }
        }
        for (;;) {
            final java.net.Socket c;
            try { c = ss.accept(); } catch (IOException e) { log("TCP 대기 오류: " + e.getMessage()); return; }
            new Thread(new Runnable() {
                public void run() {
                    try {
                        c.setSoTimeout(5000);
                        int uid = Proto.tcpUid(read("/proc/net/tcp") + read("/proc/net/tcp6"), c.getPort(), Proto.TCP_PORT);
                        handle("TCP", uid, c.getInputStream(), c.getOutputStream());
                    } catch (Exception e) {
                        // the screen went away
                    } finally {
                        try { c.close(); } catch (IOException ignored) { /* closed */ }
                    }
                }
            }, "tcp-client").start();
        }
    }

    private volatile int rejected;
    private volatile String lastWay = "";

    /** one request: a line in, the answer out. The line is always read first, so a refusal arrives as an answer, not a reset. */
    private void handle(String way, int uid, InputStream in, OutputStream o) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"), 1024);
        String line = r.readLine();
        if (line == null) return;
        if (line.length() > 300) line = line.substring(0, 300);
        String reply;
        if (!allowed(uid)) {
            reply = "err 연결 거절: uid " + uid + " (앱 uid " + appUid + ")";
            if (rejected++ % 100 == 0) log(way + " 연결 거절: uid " + uid + ", 앱 uid " + appUid + " (" + rejected + "번째)");
        } else {
            if (!way.equals(lastWay)) { lastWay = way; log("화면 앱 연결됨 (" + way + ", uid " + uid + ")"); }
            reply = command(line.trim());
        }
        o.write(reply.getBytes("UTF-8"));
        o.flush();
    }

    /** root, system and shell, and the app itself */
    private boolean allowed(int uid) {
        if (uid == 0 || uid == 1000 || uid == 2000) return true;
        if (uid < 0) return false;
        if (uid == appUid) return true;
        appUid = appUid();
        return uid == appUid;
    }

    /** the app's uid: the package manager's list, else the owner of its data folder */
    private static int appUid() {
        int u = Proto.packageUid(read("/data/system/packages.list"), Proto.APP);
        return u >= 0 ? u : ownerOf("/data/data/" + Proto.APP);
    }

    private static int ownerOf(String path) {
        try {
            Object os = Class.forName("libcore.io.Libcore").getField("os").get(null);
            Object st = os.getClass().getMethod("stat", String.class).invoke(os, path);
            return st.getClass().getField("st_uid").getInt(st);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ---- commands ----

    String command(String line) {
        int sp = line.indexOf(' ');
        String cmd = sp < 0 ? line : line.substring(0, sp);
        String arg = sp < 0 ? "" : line.substring(sp + 1).trim();
        try {
            if ("status".equals(cmd)) return status();
            if ("values".equals(cmd)) return values();
            if ("log".equals(cmd)) return logText();
            if ("files".equals(cmd)) return files();
            if ("list".equals(cmd)) return job("함수 목록 저장", new Job() { public String run() throws Exception { return rec.saveMethodList(); } });
            if ("snap".equals(cmd)) return job("한 번 읽기", new Job() { public String run() throws Exception { return rec.snapshot(); } });
            if ("start".equals(cmd)) {
                if (rec.recording) return "ok 이미 기록 중";
                return job("기록 시작", new Job() { public String run() throws Exception { rec.start(); return null; } });
            }
            if ("stop".equals(cmd)) { rec.stop(); return "ok 기록 멈춤"; }
            if ("mark".equals(cmd)) {
                String label = arg.isEmpty() ? "표시" : arg;
                if (label.length() > 60) label = label.substring(0, 60);
                return "ok 표시 " + rec.mark(label) + (rec.recording ? "" : " (기록 중이 아님)");
            }
            if ("export".equals(cmd)) return job("USB로 내보내기", new Job() { public String run() throws Exception { return export(); } });
            if ("set".equals(cmd)) return set(arg);
            return "err 모르는 명령: " + cmd;
        } catch (Exception e) {
            return "err " + e.getMessage();
        }
    }

    private String set(String arg) {
        String[] p = arg.split(" ");
        if (p.length != 2 || !Proto.validSetting(p[0], p[1])) return "err 잘못된 설정: " + arg;
        cfg.setProperty(p[0], p[1]);
        saveCfg();
        apply();
        if ("raw".equals(p[0]) && rec.recording) {
            if (rec.rawOn) rec.startRaw(); else rec.stopRaw();
        }
        log("설정 " + p[0] + " = " + p[1]);
        return "ok 설정 " + p[0] + " = " + p[1];
    }

    private String status() {
        StringBuilder s = new StringBuilder();
        long now = SystemClock.elapsedRealtime();
        kv(s, "ver", Version.NAME);
        kv(s, "up_s", String.valueOf((now - born) / 1000));
        kv(s, "product", Hscan.prop("ro.build.product"));
        kv(s, "hscan", rec.hscanState());
        kv(s, "rec", rec.recording ? "1" : "0");
        kv(s, "rec_file", rec.recording ? rec.recName : "");
        kv(s, "rec_s", rec.recording ? String.valueOf((now - rec.recBegan) / 1000) : "0");
        kv(s, "rec_lines", String.valueOf(rec.lines));
        kv(s, "raw_bytes", String.valueOf(rec.rawBytes));
        kv(s, "msg", rec.status);
        kv(s, "busy", busy);
        kv(s, "usb", usb);
        kv(s, "export", exportState);
        for (String k : new String[] { "interval_ms", "raw", "autostart", "autoexport" }) kv(s, k, cfg.getProperty(k));
        long[] f = finished();
        kv(s, "files_n", String.valueOf(f[0]));
        kv(s, "files_bytes", String.valueOf(f[1]));
        kv(s, "data_free", String.valueOf(free("/data")));
        return s.toString();
    }

    private static void kv(StringBuilder s, String k, String v) { s.append(k).append('=').append(Proto.field(v)).append('\n'); }

    private String values() {
        StringBuilder s = new StringBuilder();
        for (String[] v : rec.values()) {
            s.append(Proto.field(v[0])).append('\t').append(Proto.field(v[1])).append('\t').append(v[2]).append('\t').append(v[3]).append('\n');
        }
        return s.toString();
    }

    private String logText() {
        StringBuilder s = new StringBuilder();
        synchronized (ring) { for (String l : ring) s.append(l).append('\n'); }
        return s.toString();
    }

    private String files() {
        StringBuilder s = new StringBuilder();
        for (File f : sorted(out)) s.append(Proto.field(f.getName())).append('\t').append(f.length()).append('\n');
        return s.toString();
    }

    private static List<File> sorted(File dir) {
        File[] fs = dir.listFiles();
        List<File> l = new ArrayList<File>();
        if (fs == null) return l;
        Arrays.sort(fs);
        for (File f : fs) if (f.isFile()) l.add(f);
        return l;
    }

    /** files ready to copy (not .part): how many, and their size */
    private long[] finished() {
        long n = 0, b = 0;
        for (File f : sorted(out)) if (!f.getName().endsWith(".part")) { n++; b += f.length(); }
        return new long[] { n, b };
    }

    private static long free(String path) {
        try {
            StatFs st = new StatFs(path);
            return (long) st.getAvailableBlocks() * st.getBlockSize();
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * Files still ending in .part at start were being written when the last run ended
     * (the head unit restarted or the service was stopped). What was flushed is in
     * them, so they're finished as they are and go to the stick like the others.
     */
    private void recoverParts() {
        int n = 0;
        for (File f : sorted(out)) {
            String name = f.getName();
            if (!name.endsWith(".part")) continue;
            File done = new File(out, name.substring(0, name.length() - ".part".length()));
            if (f.length() == 0) { f.delete(); continue; }
            if (!done.exists() && f.renameTo(done)) n++;
        }
        if (n > 0) log("지난 실행에서 쓰던 파일 " + n + "개를 마무리함 (내보내기 대상)");
    }

    private static String selinux() {
        String e = read("/sys/fs/selinux/enforce").trim();
        if (e.isEmpty()) e = read("/selinux/enforce").trim();
        return "1".equals(e) ? "강제(enforcing)" : "0".equals(e) ? "허용(permissive)" : "없음";
    }

    // ---- USB ----

    private static String read(String path) {
        StringBuilder s = new StringBuilder();
        try {
            InputStream in = new FileInputStream(path);
            try {
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0; ) s.append(new String(b, 0, n, "UTF-8"));
            } finally {
                in.close();
            }
        } catch (IOException ignored) {
            // empty: no stick
        }
        return s.toString();
    }

    /** copies every finished file to <stick>/HscanRecorder, checks each copy, then deletes the original */
    String export() throws Exception {
        String u = usb;
        if (u.isEmpty()) { exportState = "USB 없음"; throw new Exception("USB가 꽂혀 있지 않습니다"); }
        File dir = new File(u, Proto.USB_DIR);
        dir.mkdirs();
        if (!dir.isDirectory()) { exportState = "USB에 폴더를 못 만듦"; throw new Exception(dir + " 를 만들 수 없습니다 (읽기 전용 USB?)"); }
        if (rec.recording) rec.rotate();                 // so what's been recorded so far goes too
        List<File> todo = new ArrayList<File>();
        for (File f : sorted(out)) if (!f.getName().endsWith(".part")) todo.add(f);
        int ok = 0, bad = 0;
        long bytes = 0;
        for (int i = 0; i < todo.size(); i++) {
            File f = todo.get(i);
            exportState = "복사 중 " + (i + 1) + "/" + todo.size() + " " + f.getName();
            try {
                copyChecked(f, new File(dir, f.getName()));
                bytes += f.length();
                if (!f.delete()) log(f.getName() + " 를 USB에 복사했지만 기기에서 지우지 못함");
                ok++;
            } catch (IOException e) {
                bad++;
                log(f.getName() + " 복사 실패: " + e.getMessage());
                if (!new File(u).isDirectory()) break;   // the stick went away
            }
        }
        // the service's own log, so a problem can be read on a computer
        try { copyChecked(logFile, new File(dir, "daemon.log")); } catch (IOException ignored) { /* the data matters more */ }
        String r = ok + "개 복사 (" + Proto.size(bytes) + ")" + (bad > 0 ? ", 실패 " + bad + "개" : "") + " → " + dir;
        exportState = (bad > 0 ? "일부 실패: " : "끝: ") + r;
        appendLine(new File(dir, "export-log.txt"), new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + r);
        return r;
    }

    private static void copyChecked(File src, File dst) throws IOException {
        File tmp = new File(dst.getPath() + ".part");
        InputStream in = new FileInputStream(src);
        try {
            FileOutputStream o = new FileOutputStream(tmp);
            try {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                o.flush();
                o.getFD().sync();
            } finally {
                o.close();
            }
        } finally {
            in.close();
        }
        if (!same(src, tmp)) { tmp.delete(); throw new IOException("복사본이 원본과 다름"); }
        if (dst.exists() && !dst.delete()) { tmp.delete(); throw new IOException(dst.getName() + " 가 이미 있고 지울 수 없음"); }
        if (!tmp.renameTo(dst)) { tmp.delete(); throw new IOException("이름 바꾸기 실패"); }
    }

    private static boolean same(File a, File b) throws IOException {
        if (a.length() != b.length()) return false;
        InputStream x = new FileInputStream(a), y = new FileInputStream(b);
        try {
            byte[] p = new byte[65536], q = new byte[65536];
            for (;;) {
                int n = x.read(p);
                if (n <= 0) return y.read() < 0;
                int m = 0;
                while (m < n) { int k = y.read(q, m, n - m); if (k <= 0) return false; m += k; }
                for (int i = 0; i < n; i++) if (p[i] != q[i]) return false;
            }
        } finally {
            x.close();
            y.close();
        }
    }

    private static void appendLine(File f, String l) {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8");
            try { w.write(l + "\r\n"); } finally { w.close(); }
        } catch (IOException ignored) {
            // only a note
        }
    }

    // ---- every few seconds: the stick, the space ----

    private void housekeeping() {
        long lastSpace = 0;
        for (;;) {
            try {
                String u = Proto.pickUsb(read("/proc/mounts"));
                if (!u.equals(usb)) {
                    String was = usb;
                    usb = u;
                    if (u.isEmpty()) log("USB 빠짐 (" + was + ")");
                    else {
                        log("USB 연결: " + u);
                        if (on("autoexport")) {
                            Thread.sleep(3000);                 // let the stick settle
                            String r = job("자동 내보내기", new Job() { public String run() throws Exception { return export(); } });
                            if (r.startsWith("err")) log("자동 내보내기 못 함: " + r.substring(4));
                        }
                    }
                }
                long now = SystemClock.elapsedRealtime();
                if (now - lastSpace > 60000) { lastSpace = now; space(); }
                Thread.sleep(5000);
            } catch (Throwable t) {
                log("점검 오류: " + t);
                try { Thread.sleep(30000); } catch (InterruptedException ignored) { /* go on */ }
            }
        }
    }

    private void space() {
        long total = 0;
        List<File> done = new ArrayList<File>();
        for (File f : sorted(out)) {
            total += f.length();
            if (!f.getName().endsWith(".part")) done.add(f);
        }
        for (int i = 0; total > STORE_CAP && i < done.size(); i++) {
            File f = done.get(i);
            total -= f.length();
            log("저장 공간 " + Proto.size(STORE_CAP) + " 초과: 가장 오래된 " + f.getName() + " 삭제 (USB로 내보내지 않음)");
            f.delete();
        }
        long fr = free("/data");
        if (fr >= 0 && fr < MIN_FREE && rec.recording) {
            log("기기 저장 공간 부족 (" + Proto.size(fr) + " 남음): 기록 멈춤");
            rec.stop();
        }
    }
}
