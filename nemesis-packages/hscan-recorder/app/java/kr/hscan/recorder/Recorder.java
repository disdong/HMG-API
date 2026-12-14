package kr.hscan.recorder;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Everything the service does with hscan, in one place. Files go to the package's own
 * folder (/data/nemesis/state/hscan.recorder/out) and Daemon's export moves them to the
 * USB stick. A file being written ends in .part; it's renamed when closed, so the export
 * never copies half a file.
 *
 *   methods-<time>.txt   every method of the service, readable or not and why
 *   snapshot-<time>.csv  every readable method read once (value, ms, error)
 *   rec-<time>.csv       name,value each time a value changes (+ a full row a minute)
 *   raw-<time>.bin       optional: the hscan_mux stream as received (HSR1 header, then
 *                        frames of [8-byte ms since start][4-byte length][bytes])
 */
final class Recorder {
    static final long FAST_MS = 100;                 // slower getters are left out of recording
    static final long FLUSH_MS = 5000;
    static final long FULL_ROW_MS = 60000;
    static final long ROTATE_MS = 60L * 60 * 1000;   // a new rec file every hour
    static final long RAW_LIMIT = 30L * 1024 * 1024;

    static final class Row {
        String value = "";
        long changedAt;                              // elapsedRealtime, 0 = never changed
        int changes;
    }

    interface Log { void log(String s); }

    final File out;
    final Log log;
    private Hscan hscan;
    private String hscanError = "";
    private List<Hscan.Fn> pollable;                 // from the last snapshot
    final Map<String, Row> rows = new LinkedHashMap<String, Row>();
    volatile String status = "준비됨";
    volatile boolean recording;
    volatile boolean rawOn;
    volatile long intervalMs = 1000;
    volatile long recStart;                          // elapsedRealtime of the current file
    volatile long recBegan;                          // elapsedRealtime of start()
    volatile long lines;                             // rows written since start()
    volatile long rawBytes;
    volatile String recName = "";
    private Thread loop, rawReader, rawWriter;
    private LocalSocket rawSock;
    private Writer rec;
    private File recPart;
    private int marks;

    Recorder(File out, Log log) {
        this.out = out;
        this.log = log;
        out.mkdirs();
    }

    static String stamp() { return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()); }
    static String clock() { return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()); }

    synchronized Hscan hscan() throws Exception {
        if (hscan == null) {
            try {
                hscan = Hscan.open(Recorder.class.getClassLoader());
                hscanError = "";
                int ok = 0;
                for (Hscan.Fn f : hscan.fns) if (f.readable()) ok++;
                log.log("hscan 연결됨: " + hscan.serviceName + ", 함수 " + hscan.fns.size() + "개 (읽기 가능 " + ok + "개)");
            } catch (Exception e) {
                hscanError = String.valueOf(e.getMessage() == null ? e : e.getMessage());
                throw e;
            }
        }
        return hscan;
    }

    /** "ok <n>/<readable>" or the reason it can't connect, for the status screen */
    synchronized String hscanState() {
        if (hscan == null) return hscanError.isEmpty() ? "미연결" : "오류: " + hscanError;
        int ok = 0;
        for (Hscan.Fn f : hscan.fns) if (f.readable()) ok++;
        return "연결됨 (함수 " + hscan.fns.size() + "개, 읽기 가능 " + ok + "개, 기록 대상 " + (pollable == null ? "-" : pollable.size()) + "개)";
    }

    /** the method list. Returns a one-line summary. */
    String saveMethodList() throws Exception {
        StringBuilder s = new StringBuilder();
        s.append("# hscan 기록기: 함수 목록 ").append(stamp()).append('\n');
        s.append("# 차량 빌드 ").append(Hscan.prop("ro.build.product")).append(" / ").append(Hscan.prop("ro.build.version.incremental"))
         .append(" / 지역 ").append(Hscan.prop("ro.mobis.targetdir")).append(" / Android ").append(Hscan.prop("ro.build.version.release")).append('\n');
        s.append("# hscan_mux 소켓: ").append(Hscan.muxPresent() ? "있음" : "못 찾음").append('\n');
        Hscan h;
        try {
            h = hscan();
        } catch (Exception e) {
            s.append("# hscan 서비스 연결 실패: ").append(e).append('\n');
            write(new File(out, "methods-" + stamp() + ".txt"), s.toString());
            throw e;
        }
        int ok = 0;
        for (Hscan.Fn f : h.fns) if (f.readable()) ok++;
        s.append("# 서비스 이름 ").append(h.serviceName).append(", 함수 ").append(h.fns.size()).append("개, 읽기 가능 ").append(ok).append("개\n");
        s.append("# 형식: [읽기] 또는 [제외: 이유] | 거래번호 | 함수\n\n");
        for (Hscan.Fn f : h.fns) {
            s.append(f.readable() ? "[읽기]" : "[제외: " + f.why + "]").append(" | ").append(f.code).append(" | ").append(f.signature()).append('\n');
        }
        write(new File(out, "methods-" + stamp() + ".txt"), s.toString());
        return "함수 " + h.fns.size() + "개 (읽기 가능 " + ok + "개) 목록 저장";
    }

    /** read every readable getter once; the fast ones that answered are the ones recorded */
    String snapshot() throws Exception {
        Hscan h = hscan();
        StringBuilder s = new StringBuilder("name,signature,value,ms,error\n");
        List<Hscan.Fn> fast = new ArrayList<Hscan.Fn>();
        int n = 0, failed = 0;
        for (Hscan.Fn f : h.fns) {
            if (!f.readable()) continue;
            status = "한 번 읽기 중: " + (++n) + " " + f.name();
            Hscan.Read r = h.read(f);
            s.append(Values.csv(f.name())).append(',').append(Values.csv(f.signature())).append(',')
             .append(Values.csv(r.value == null ? "" : r.value)).append(',').append(r.ms).append(',')
             .append(Values.csv(r.error == null ? "" : r.error)).append('\n');
            if (r.error == null) {
                if (r.ms <= FAST_MS) fast.add(f);
                update(key(f), r.value);
            } else {
                failed++;
            }
        }
        write(new File(out, "snapshot-" + stamp() + ".csv"), s.toString());
        synchronized (this) { pollable = fast; }
        String msg = n + "개 읽음 (실패 " + failed + "개, 기록 대상 " + fast.size() + "개)";
        status = "한 번 읽기 끝: " + msg;
        return msg;
    }

    static String key(Hscan.Fn f) { return f.m.getParameterTypes().length == 1 ? f.name() + "(0)" : f.name(); }

    private synchronized boolean update(String name, String value) {
        Row r = rows.get(name);
        if (r == null) { r = new Row(); rows.put(name, r); r.value = value; return true; }
        if (r.value.equals(value)) return false;
        r.value = value;
        r.changedAt = SystemClock.elapsedRealtime();
        r.changes++;
        return true;
    }

    /** a copy of the values, for the screen: name, value, seconds since it changed (-1 never), changes */
    synchronized List<String[]> values() {
        long now = SystemClock.elapsedRealtime();
        List<String[]> l = new ArrayList<String[]>(rows.size());
        for (Map.Entry<String, Row> e : rows.entrySet()) {
            Row r = e.getValue();
            l.add(new String[] { e.getKey(), r.value, String.valueOf(r.changedAt == 0 ? -1 : (now - r.changedAt) / 1000), String.valueOf(r.changes) });
        }
        return l;
    }

    void start() throws Exception {
        boolean need;
        synchronized (this) { need = pollable == null; }
        if (need) snapshot();                        // seconds long: not under the lock the screen reads with
        startPolling();
    }

    private synchronized void startPolling() throws Exception {
        if (recording) return;
        if (pollable.isEmpty()) throw new Exception("기록할 값이 없습니다 (한 번 읽기 결과를 확인하세요)");
        openRec();
        recording = true;
        recBegan = SystemClock.elapsedRealtime();
        lines = 0;
        loop = new Thread(new Runnable() { public void run() { pollLoop(); } }, "hscan-poll");
        loop.start();
        if (rawOn) startRaw();
        log.log("기록 시작: " + recName + " (간격 " + intervalMs + "ms, 대상 " + pollable.size() + "개" + (rawOn ? ", 원본 데이터 포함" : "") + ")");
    }

    private void openRec() throws Exception {
        recStart = SystemClock.elapsedRealtime();
        recPart = new File(out, "rec-" + stamp() + ".csv.part");
        recName = recPart.getName().substring(0, recPart.getName().length() - ".part".length());
        rec = new OutputStreamWriter(new BufferedOutputStream(new FileOutputStream(recPart), 65536), "UTF-8");
        rec.write("t_ms,time,name,value\n");
        rec.write("0," + clock() + ",#정보," + Values.csv("간격 " + intervalMs + "ms, 대상 " + pollable.size() + "개") + "\n");
    }

    private void closeRec() {
        if (rec == null) return;
        try { rec.close(); } catch (Exception ignored) { /* the .part stays; export skips it */ }
        rec = null;
        String n = recPart.getName();
        recPart.renameTo(new File(out, n.substring(0, n.length() - ".part".length())));
    }

    private void pollLoop() {
        long lastFlush = SystemClock.elapsedRealtime(), lastFull = 0;
        try {
            Hscan h = hscan();
            while (recording) {
                long t = SystemClock.elapsedRealtime();
                boolean full = t - lastFull >= FULL_ROW_MS;
                if (full) lastFull = t;
                List<Hscan.Fn> list;
                synchronized (this) { list = pollable; }
                for (Hscan.Fn f : list) {
                    if (!recording) break;
                    Hscan.Read r = h.read(f);
                    String v = r.error == null ? r.value : "!" + r.error;
                    boolean changed = update(key(f), v);
                    if (changed || full) line(t, key(f), v);
                }
                if (t - lastFlush >= FLUSH_MS) { synchronized (this) { if (rec != null) rec.flush(); } lastFlush = t; }
                if (t - recStart >= ROTATE_MS) rotate();
                status = "기록 중";
                long wait = intervalMs - (SystemClock.elapsedRealtime() - t);
                if (wait > 0) Thread.sleep(wait);
            }
        } catch (InterruptedException ignored) {
            // stopped
        } catch (Exception e) {
            status = "기록 오류: " + e;
            log.log("기록 오류, 멈춤: " + e);
            stop();
        }
    }

    private synchronized void line(long t, String name, String value) {
        if (rec == null) return;
        try {
            rec.write((t - recStart) + "," + clock() + "," + Values.csv(name) + "," + Values.csv(value) + "\n");
            lines++;
        } catch (Exception e) {
            status = "저장 오류: " + e;
        }
    }

    synchronized int mark(String label) {
        marks++;
        line(SystemClock.elapsedRealtime(), "#표시", marks + " " + label);
        log.log("표시 " + marks + ": " + label + (recording ? "" : " (기록 중이 아니라 파일에는 안 남음)"));
        return marks;
    }

    synchronized void stop() {
        boolean was = recording;
        recording = false;
        if (loop != null && loop != Thread.currentThread()) loop.interrupt();
        loop = null;
        stopRaw();
        closeRec();
        if (was) {
            status = "기록 멈춤";
            log.log("기록 멈춤: " + recName + ", " + lines + "줄");
        }
    }

    /** close the files being written and open new ones, so an export gets everything so far */
    synchronized void rotate() throws Exception {
        if (!recording) return;
        closeRec();
        openRec();
        if (rawSock != null) { stopRaw(); startRaw(); }
    }

    // ---- raw hscan_mux copy: a reader that never waits on the disk, a writer that drains ----

    private static final byte[] END = new byte[0];

    synchronized void startRaw() {
        if (rawReader != null) return;
        final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<byte[]>(256);
        final File part = new File(out, "raw-" + stamp() + ".bin.part");
        final long t0 = SystemClock.elapsedRealtime();
        final LocalSocket s = new LocalSocket();
        rawSock = s;
        rawBytes = 0;
        rawReader = new Thread(new Runnable() {
            public void run() {
                int dropped = 0;
                try {
                    s.connect(new LocalSocketAddress("hscan_mux", LocalSocketAddress.Namespace.ABSTRACT));
                    InputStream in = s.getInputStream();
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) {
                        byte[] c = new byte[n + 12];
                        long t = SystemClock.elapsedRealtime() - t0;
                        for (int i = 0; i < 8; i++) c[i] = (byte) (t >>> (56 - 8 * i));
                        for (int i = 0; i < 4; i++) c[8 + i] = (byte) (n >>> (24 - 8 * i));
                        System.arraycopy(buf, 0, c, 12, n);
                        if (!q.offer(c)) dropped++;
                    }
                } catch (Exception e) {
                    if (rawSock == s) log.log("원본 데이터 연결 끊김: " + e.getMessage());
                } finally {
                    if (dropped > 0) log.log("원본 데이터: 저장이 밀려 " + dropped + "조각 버림");
                    try { q.put(END); } catch (InterruptedException ignored) { /* writer ends on interrupt */ }
                }
            }
        }, "hscan-mux-read");
        rawWriter = new Thread(new Runnable() {
            public void run() {
                try {
                    DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(part), 65536));
                    try {
                        o.writeBytes("HSR1");
                        for (byte[] c; (c = q.poll(10, TimeUnit.SECONDS)) != END; ) {
                            if (c == null) { o.flush(); continue; }
                            if (rawBytes + c.length > RAW_LIMIT) { log.log("원본 데이터: 파일 30MB 도달, 이 파일은 여기까지"); break; }
                            o.write(c);
                            rawBytes += c.length;
                        }
                    } finally {
                        o.close();
                    }
                } catch (Exception e) {
                    log.log("원본 데이터 저장 오류: " + e.getMessage());
                } finally {
                    try { s.close(); } catch (Exception ignored) { /* already closed */ }
                    String n = part.getName();
                    part.renameTo(new File(out, n.substring(0, n.length() - ".part".length())));
                }
            }
        }, "hscan-mux-write");
        rawReader.start();
        rawWriter.start();
    }

    synchronized void stopRaw() {
        LocalSocket s = rawSock;
        rawSock = null;
        if (s != null) {
            try { s.shutdownInput(); } catch (Exception ignored) { /* closing anyway */ }
            try { s.close(); } catch (Exception ignored) { /* the reader ends */ }
        }
        rawReader = null;
        rawWriter = null;
    }

    static void write(File f, String text) throws Exception {
        File part = new File(f.getPath() + ".part");
        Writer w = new OutputStreamWriter(new FileOutputStream(part), "UTF-8");
        try { w.write(text); } finally { w.close(); }
        if (!part.renameTo(f)) throw new Exception("파일 이름 바꾸기 실패: " + f);
    }
}
