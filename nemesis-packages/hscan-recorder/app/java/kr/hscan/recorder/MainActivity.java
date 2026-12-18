package kr.hscan.recorder;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The screen: what the recording service (Daemon, root) is doing, the values it reads,
 * its log and the files waiting for the USB stick. It only asks the service over
 * @hscan_recorder; it reads nothing from the car itself and keeps no data of its own.
 */
public class MainActivity extends Activity {
    static final int BG = 0xff101418, PANEL = 0xff1a2027, TEXT = 0xffe6e6e6, DIM = 0xff8a949e;
    static final int GOOD = 0xff3ddc84, BAD = 0xffff5c5c, WARN = 0xffffc04d, ACCENT = 0xff4da3ff;
    static final int TAB_VALUES = 0, TAB_LOG = 1, TAB_FILES = 2;
    static final String[] FILTERS = { "관심 항목만", "전체", "바뀐 것만" };
    static final String[] MARKS = { "급가속", "정속 주행", "공회전", "변속", "시동 직후", "언덕/오르막", "이상 증상", "기타" };

    private final Handler ui = new Handler();
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private volatile boolean refreshing, shown;
    private int tab = TAB_VALUES, filter = 0;

    private TextView dotService, dotHscan, dotRec, dotUsb, details, logView, empty;
    private Button recBtn, markBtn, exportBtn, listBtn, snapBtn, intervalBtn, rawBtn, autoBtn, autoExpBtn, filterBtn;
    private final Button[] tabs = new Button[3];
    private ListView valueList, fileList;
    private ScrollView logScroll;
    private final RowAdapter values = new RowAdapter(true), files = new RowAdapter(false);
    private Map<String, String> st = Collections.emptyMap();

    // ---- talking to the service ----

    /** which way reached the service last (the app tries it first next time), and why the last try failed */
    static volatile boolean viaTcp;
    static volatile String lastError = "";

    /** one command to the service: the abstract socket, else TCP on 127.0.0.1 */
    static String ask(String cmd) throws IOException {
        IOException first;
        try {
            String r = viaTcp ? askTcp(cmd) : askSocket(cmd);
            lastError = "";
            return r;
        } catch (IOException e) {
            first = e;
        }
        try {
            String r = viaTcp ? askSocket(cmd) : askTcp(cmd);
            viaTcp = !viaTcp;
            lastError = "";
            return r;
        } catch (IOException e) {
            String a = viaTcp ? "TCP" : "소켓", b = viaTcp ? "소켓" : "TCP";
            lastError = a + ": " + why(first) + " / " + b + ": " + why(e);
            throw e;
        }
    }

    private static String why(IOException e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

    private static String askSocket(String cmd) throws IOException {
        LocalSocket s = new LocalSocket();
        try {
            s.connect(new LocalSocketAddress(Proto.SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(4000);
            return exchange(cmd, s.getInputStream(), s.getOutputStream());
        } finally {
            s.close();
        }
    }

    private static String askTcp(String cmd) throws IOException {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", Proto.TCP_PORT), 2000);
            s.setSoTimeout(4000);
            return exchange(cmd, s.getInputStream(), s.getOutputStream());
        } finally {
            s.close();
        }
    }

    private static String exchange(String cmd, InputStream in, OutputStream o) throws IOException {
        o.write((cmd + "\n").getBytes("UTF-8"));
        o.flush();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        String r = b.toString("UTF-8");
        // an empty answer is a real one (no values or files yet), not a failed connection
        if (r.startsWith("err 연결 거절")) throw new IOException(r.substring(4).trim());
        return r;
    }

    private void send(final String cmd) {
        net.execute(new Runnable() {
            public void run() {
                String r;
                try { r = ask(cmd); } catch (IOException e) { r = "err 기록 서비스에 연결할 수 없습니다 (" + lastError + ")"; }
                final String msg = r.startsWith("ok ") ? r.substring(3) : r.startsWith("err ") ? "안 됨: " + r.substring(4) : r;
                ui.post(new Runnable() { public void run() { Toast.makeText(MainActivity.this, msg.trim(), Toast.LENGTH_SHORT).show(); } });
                refreshSoon();
            }
        });
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!shown) return;
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    private void refreshSoon() { ui.postDelayed(new Runnable() { public void run() { refresh(); } }, 300); }

    private void refresh() {
        if (refreshing) return;
        refreshing = true;
        final int t = tab;
        net.execute(new Runnable() {
            public void run() {
                String s = null, body = null;
                try {
                    s = ask("status");
                    body = ask(t == TAB_VALUES ? "values" : t == TAB_LOG ? "log" : "files");
                } catch (IOException e) {
                    // service not running
                }
                final String fs = s, fb = body;
                ui.post(new Runnable() { public void run() { refreshing = false; show(fs, fb, t); } });
            }
        });
    }

    // ---- what's on screen ----

    private void show(String status, String body, int forTab) {
        if (status == null) {
            st = Collections.emptyMap();
            dot(dotService, "서비스 꺼짐", BAD);
            dot(dotHscan, "hscan ?", DIM);
            dot(dotRec, "기록 ?", DIM);
            dot(dotUsb, "USB ?", DIM);
            details.setText("기록 서비스에 연결할 수 없습니다.\n\n"
                + "• 설치 직후나 부팅 직후라면 30초쯤 기다리세요.\n"
                + "• NEMESIS Manager › 패키지 › hscan 기록기에서 서비스(rec)가 켜져 있는지 보세요.\n"
                + "• 같은 곳의 로그(Logs)에 이유가 남습니다.\n\n"
                + "연결 오류: " + (lastError.isEmpty() ? "-" : lastError));
            setButtons(false);
            return;
        }
        st = Proto.kv(status);
        boolean recording = "1".equals(g("rec"));
        String hscan = g("hscan");
        dot(dotService, "서비스 v" + g("ver"), GOOD);
        dot(dotHscan, hscan.startsWith("연결됨") ? "hscan 연결" : hscan.startsWith("오류") ? "hscan 오류" : "hscan 대기", hscan.startsWith("연결됨") ? GOOD : hscan.startsWith("오류") ? BAD : WARN);
        dot(dotRec, recording ? "기록 중 " + Proto.duration(num("rec_s")) : "기록 멈춤", recording ? BAD : DIM);
        dot(dotUsb, g("usb").isEmpty() ? "USB 없음" : "USB 연결", g("usb").isEmpty() ? DIM : GOOD);
        if (recording) dotRec.setTextColor(BAD);

        StringBuilder d = new StringBuilder();
        line(d, "차량 빌드", g("product"));
        line(d, "서비스 실행", Proto.duration(num("up_s")) + (viaTcp ? " (TCP로 연결)" : ""));
        line(d, "hscan", hscan);
        if (recording) {
            line(d, "기록 파일", g("rec_file"));
            line(d, "기록 시간", Proto.duration(num("rec_s")) + ", " + g("rec_lines") + "줄");
            if (num("raw_bytes") > 0) line(d, "원본 데이터", Proto.size(num("raw_bytes")));
        }
        line(d, "상태", g("msg"));
        if (!g("busy").isEmpty()) line(d, "작업 중", g("busy"));
        line(d, "내보낼 파일", g("files_n") + "개, " + Proto.size(num("files_bytes")));
        line(d, "기기 남은 공간", num("data_free") < 0 ? "?" : Proto.size(num("data_free")));
        line(d, "USB", g("usb").isEmpty() ? "없음" : g("usb") + "/" + Proto.USB_DIR);
        line(d, "내보내기", g("export"));
        details.setText(d.toString().trim());

        recBtn.setText(recording ? "■ 기록 멈춤" : "● 기록 시작");
        recBtn.setTextColor(recording ? BAD : GOOD);
        intervalBtn.setText("읽는 간격: " + (num("interval_ms") >= 1000 ? num("interval_ms") / 1000 + "초" : num("interval_ms") / 1000.0 + "초"));
        rawBtn.setText("원본 데이터(hscan_mux): " + onOff("raw"));
        autoBtn.setText("부팅하면 자동 기록: " + onOff("autostart"));
        autoExpBtn.setText("USB 꽂으면 자동 내보내기: " + onOff("autoexport"));
        setButtons(true);
        exportBtn.setEnabled(!g("usb").isEmpty() && g("busy").isEmpty());

        if (body == null || forTab != tab) return;
        if (forTab == TAB_LOG) {
            boolean atEnd = logScroll.getScrollY() + logScroll.getHeight() >= logView.getHeight() - 40;
            logView.setText(body.isEmpty() ? "(아직 로그 없음)" : body);
            if (atEnd) logScroll.post(new Runnable() { public void run() { logScroll.fullScroll(View.FOCUS_DOWN); } });
        } else if (forTab == TAB_VALUES) {
            List<String[]> rows = new ArrayList<String[]>();
            for (String l : body.split("\n")) {
                String[] p = l.split("\t");
                if (p.length < 4) continue;
                if (filter == 0 && !Proto.watched(p[0])) continue;
                if (filter == 2 && "-1".equals(p[2])) continue;
                rows.add(p);
            }
            Collections.sort(rows, new Comparator<String[]>() {
                public int compare(String[] a, String[] b) {
                    long x = ago(a), y = ago(b);
                    if (x != y) return x < y ? -1 : 1;
                    return a[0].compareToIgnoreCase(b[0]);
                }
            });
            values.set(rows);
            empty.setText(rows.isEmpty() ? (g("hscan").startsWith("연결됨") ? "값이 없습니다. '한 번 읽기'나 '기록 시작'을 누르세요." : "hscan에 아직 연결되지 않았습니다.") : "");
        } else {
            List<String[]> rows = new ArrayList<String[]>();
            for (String l : body.split("\n")) {
                String[] p = l.split("\t");
                if (p.length < 2) continue;
                boolean part = p[0].endsWith(".part");
                rows.add(new String[] { p[0], Proto.size(Long.parseLong(p[1])), part ? "쓰는 중" : "내보내기 대기", "" });
            }
            files.set(rows);
            empty.setText(rows.isEmpty() ? "기기에 남은 파일이 없습니다 (모두 USB로 나갔거나 아직 기록 전)." : "");
        }
    }

    private static long ago(String[] r) { long v = parse(r[2]); return v < 0 ? Long.MAX_VALUE : v; }

    private String g(String k) { String v = st.get(k); return v == null ? "" : v; }
    private long num(String k) { return parse(g(k)); }
    private static long parse(String s) { try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; } }
    private String onOff(String k) { return "1".equals(g(k)) ? "켬" : "끔"; }
    private static void line(StringBuilder d, String k, String v) { d.append(k).append(": ").append(v.isEmpty() ? "-" : v).append('\n'); }

    private void dot(TextView t, String text, int color) { t.setText("● " + text); t.setTextColor(color); }

    private void setButtons(boolean on) {
        for (Button b : new Button[] { recBtn, markBtn, exportBtn, listBtn, snapBtn, intervalBtn, rawBtn, autoBtn, autoExpBtn }) b.setEnabled(on);
    }

    // ---- building the screen ----

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private TextView text(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(8), dp(12), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(22, TEXT);
        title.setText("hscan 기록기");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dotService = text(16, DIM); dotHscan = text(16, DIM); dotRec = text(16, DIM); dotUsb = text(16, DIM);
        for (TextView t : new TextView[] { dotService, dotHscan, dotRec, dotUsb }) {
            t.setPadding(dp(14), 0, 0, 0);
            head.addView(t);
        }
        Button close = button("닫기", new View.OnClickListener() { public void onClick(View v) { finish(); } });
        head.addView(close);
        root.addView(head);

        LinearLayout body = new LinearLayout(this);
        body.setPadding(0, dp(6), 0, 0);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // left: what the service is doing, and the buttons
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(PANEL);
        left.setPadding(dp(10), dp(8), dp(10), dp(8));
        details = text(15, TEXT);
        details.setLineSpacing(dp(2), 1);
        left.addView(details);
        recBtn = button("● 기록 시작", new View.OnClickListener() {
            public void onClick(View v) { send("1".equals(g("rec")) ? "stop" : "start"); }
        });
        markBtn = button("표시 남기기", new View.OnClickListener() { public void onClick(View v) { askMark(); } });
        exportBtn = button("USB로 내보내기", new View.OnClickListener() { public void onClick(View v) { send("export"); } });
        listBtn = button("함수 목록 저장", new View.OnClickListener() { public void onClick(View v) { send("list"); } });
        snapBtn = button("한 번 읽기", new View.OnClickListener() { public void onClick(View v) { send("snap"); } });
        left.addView(pair(recBtn, markBtn));
        left.addView(pair(exportBtn, null));
        left.addView(pair(listBtn, snapBtn));
        TextView setHead = text(14, DIM);
        setHead.setText("설정");
        setHead.setPadding(0, dp(8), 0, 0);
        left.addView(setHead);
        intervalBtn = button("읽는 간격", new View.OnClickListener() {
            public void onClick(View v) {
                long cur = num("interval_ms"), next = Proto.INTERVALS[0];
                for (int i = 0; i < Proto.INTERVALS.length; i++) if (Proto.INTERVALS[i] == cur) next = Proto.INTERVALS[(i + 1) % Proto.INTERVALS.length];
                send("set interval_ms " + next);
            }
        });
        rawBtn = toggle("raw");
        autoBtn = toggle("autostart");
        autoExpBtn = toggle("autoexport");
        for (Button x : new Button[] { intervalBtn, rawBtn, autoBtn, autoExpBtn }) left.addView(x);
        ScrollView leftScroll = new ScrollView(this);
        leftScroll.addView(left);
        body.addView(leftScroll, new LinearLayout.LayoutParams(dp(400), ViewGroup.LayoutParams.MATCH_PARENT));

        // right: values, log, files
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(10), 0, 0, 0);
        LinearLayout tabRow = new LinearLayout(this);
        String[] names = { "값", "로그", "파일" };
        for (int i = 0; i < 3; i++) {
            final int n = i;
            tabs[i] = button(names[i], new View.OnClickListener() { public void onClick(View v) { setTab(n); } });
            tabRow.addView(tabs[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        filterBtn = button(FILTERS[0], new View.OnClickListener() {
            public void onClick(View v) { filter = (filter + 1) % FILTERS.length; filterBtn.setText(FILTERS[filter]); refreshSoon(); }
        });
        tabRow.addView(filterBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        right.addView(tabRow);

        FrameLayout content = new FrameLayout(this);
        valueList = new ListView(this);
        valueList.setAdapter(values);
        fileList = new ListView(this);
        fileList.setAdapter(files);
        logView = text(13, TEXT);
        logView.setTypeface(Typeface.MONOSPACE);
        logScroll = new ScrollView(this);
        logScroll.addView(logView);
        empty = text(16, DIM);
        empty.setGravity(Gravity.CENTER);
        content.addView(valueList);
        content.addView(fileList);
        content.addView(logScroll);
        content.addView(empty);
        right.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        body.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        setContentView(root);
        setTab(TAB_VALUES);
    }

    private LinearLayout pair(Button a, Button b) {
        LinearLayout r = new LinearLayout(this);
        r.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (b != null) r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    private Button toggle(final String key) {
        return button(key, new View.OnClickListener() {
            public void onClick(View v) { send("set " + key + " " + ("1".equals(g(key)) ? "0" : "1")); }
        });
    }

    private void setTab(int t) {
        tab = t;
        valueList.setVisibility(t == TAB_VALUES ? View.VISIBLE : View.GONE);
        logScroll.setVisibility(t == TAB_LOG ? View.VISIBLE : View.GONE);
        fileList.setVisibility(t == TAB_FILES ? View.VISIBLE : View.GONE);
        filterBtn.setVisibility(t == TAB_VALUES ? View.VISIBLE : View.INVISIBLE);
        for (int i = 0; i < 3; i++) tabs[i].setTextColor(i == t ? ACCENT : TEXT);
        empty.setText("");
        refreshSoon();
    }

    private void askMark() {
        new AlertDialog.Builder(this).setTitle("어떤 순간인가요? (기록 파일에 표시)")
            .setItems(MARKS, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) { send("mark " + MARKS[which]); }
            }).setNegativeButton("취소", null).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        shown = true;
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        shown = false;
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        net.shutdownNow();
        super.onDestroy();
    }

    // ---- list rows: values (name, value, when it changed) or files (name, size, state) ----

    private final class RowAdapter extends BaseAdapter {
        private final boolean isValues;
        private List<String[]> rows = new ArrayList<String[]>();

        RowAdapter(boolean isValues) { this.isValues = isValues; }

        void set(List<String[]> r) { rows = r; notifyDataSetChanged(); }

        public int getCount() { return rows.size(); }
        public Object getItem(int i) { return rows.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View v, ViewGroup parent) {
            LinearLayout row;
            TextView name, value, sub;
            if (v == null) {
                row = new LinearLayout(MainActivity.this);
                row.setPadding(dp(8), dp(6), dp(8), dp(6));
                row.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout l = new LinearLayout(MainActivity.this);
                l.setOrientation(LinearLayout.VERTICAL);
                name = text(16, TEXT);
                sub = text(12, DIM);
                l.addView(name);
                l.addView(sub);
                row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                value = text(20, TEXT);
                value.setTypeface(Typeface.DEFAULT_BOLD);
                value.setGravity(Gravity.RIGHT);
                value.setMaxWidth(dp(360));
                row.addView(value);
                row.setTag(new TextView[] { name, value, sub });
            } else {
                row = (LinearLayout) v;
            }
            TextView[] t = (TextView[]) row.getTag();
            String[] r = rows.get(i);
            t[0].setText(r[0]);
            t[1].setText(r[1]);
            if (isValues) {
                long ago = parse(r[2]);
                t[2].setText(ago < 0 ? "바뀐 적 없음" : ago + "초 전에 바뀜 · " + r[3] + "번");
                boolean fresh = ago >= 0 && ago < 5;
                t[1].setTextColor(r[1].startsWith("!") ? BAD : fresh ? WARN : TEXT);
                row.setBackgroundColor(fresh ? 0xff2a2416 : Color.TRANSPARENT);
            } else {
                t[2].setText(r[2]);
                t[1].setTextColor(TEXT);
                row.setBackgroundColor(Color.TRANSPARENT);
            }
            return row;
        }
    }
}
