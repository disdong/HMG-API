package kr.hscan.recorder;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import hmgapi.client.HmgApi;

/**
 * One screen: the five steps as buttons, two options, and the values as they come in
 * (recently changed ones first, in colour). Every car call runs off the UI thread.
 */
public class MainActivity extends Activity {
    static final long[] INTERVALS = { 500, 1000, 2000, 5000 };
    static final String[] MARKS = { "시동 켬", "시동 끔", "가속 페달 밟음", "브레이크 밟음", "기어 바꿈 (P/R/N/D)",
            "변속 (단 바뀜)", "에어컨/히터 켬", "라이트 켬", "기타" };
    static final int ACCENT = Color.rgb(0x41, 0xae, 0xe5), FG = Color.rgb(0xee, 0xee, 0xee), DIM = Color.rgb(0x99, 0x99, 0x99);

    Recorder rec;
    Handler ui = new Handler();
    TextView status;
    Button bList, bSnap, bRec, bMark, bExport, bInterval, bRaw, bOnly;
    boolean onlyChanged, busy;
    final List<String> shown = new ArrayList<String>();
    final RowAdapter adapter = new RowAdapter();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        rec = Recorder.get(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(0x10, 0x12, 0x16));
        int pad = dp(16);
        root.setPadding(pad, dp(8), pad, dp(8));

        LinearLayout row1 = row(), row2 = row();
        bList = button(row1, "① 함수 목록 저장", new Runnable() { public void run() { step("함수 목록 저장 중…", new Job() { public String run() throws Exception { return rec.saveMethodList(); } }); } });
        bSnap = button(row1, "② 한 번 읽기", new Runnable() { public void run() { step("한 번 읽기 중…", new Job() { public String run() throws Exception { return rec.snapshot(); } }); } });
        bRec = button(row1, "③ 기록 시작", new Runnable() { public void run() { toggleRec(); } });
        bMark = button(row1, "표시 남기기", new Runnable() { public void run() { mark(); } });
        bExport = button(row1, "USB로 내보내기", new Runnable() { public void run() { export(); } });
        bInterval = button(row2, "", new Runnable() { public void run() { nextInterval(); } });
        bRaw = button(row2, "", new Runnable() { public void run() { rec.rawOn = !rec.rawOn; labels(); } });
        bOnly = button(row2, "", new Runnable() { public void run() { onlyChanged = !onlyChanged; labels(); refresh(); } });
        root.addView(row1);
        root.addView(row2);

        status = new TextView(this);
        status.setTextColor(ACCENT);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        status.setPadding(0, dp(6), 0, dp(6));
        root.addView(status);

        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setCacheColorHint(Color.TRANSPARENT);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        labels();
        tick();
    }

    interface Job { String run() throws Exception; }

    void step(final String doing, final Job job) {
        if (busy) return;
        busy = true;
        status.setText(doing);
        new Thread(new Runnable() {
            public void run() {
                String msg;
                try { msg = job.run(); } catch (Exception e) { msg = "실패: " + (e.getMessage() == null ? e.toString() : e.getMessage()); }
                final String m = msg;
                ui.post(new Runnable() { public void run() { busy = false; rec.status = m; labels(); refresh(); } });
            }
        }).start();
    }

    void toggleRec() {
        if (rec.recording) {
            rec.stop();
            RecService.on(this, false);
            rec.status = "기록 멈춤. 'USB로 내보내기'로 옮기세요";
            labels();
            return;
        }
        step("기록 준비 중…", new Job() {
            public String run() throws Exception {
                rec.start();
                RecService.on(MainActivity.this, true);
                return "기록 시작";
            }
        });
    }

    void mark() {
        if (!rec.recording) { rec.status = "기록 중일 때만 표시를 남길 수 있습니다"; return; }
        new AlertDialog.Builder(this).setTitle("지금 무엇을 했나요?").setItems(MARKS, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int which) {
                int n = rec.mark(MARKS[which]);
                rec.status = "표시 #" + n + " 저장: " + MARKS[which];
            }
        }).show();
    }

    void export() {
        step("USB로 내보내는 중…", new Job() {
            public String run() throws Exception {
                rec.rotate();
                if (rec.ready() == 0) return "내보낼 파일이 없습니다";
                HmgApi api = HmgApi.connect();
                if (!api.available()) return "HMG-API에 연결하지 못했습니다";
                int before = count(log(api));
                api.startService("export");
                for (int i = 0; i < 60; i++) {
                    Thread.sleep(500);
                    String l = log(api);
                    if (count(l) > before) {
                        String last = l.substring(l.lastIndexOf("RESULT "));
                        int nl = last.indexOf('\n');
                        if (nl > 0) last = last.substring(0, nl);
                        String[] p = last.trim().split(" ");
                        if (p.length >= 2 && "no-usb".equals(p[1])) return "USB 메모리를 찾지 못했습니다. 꽂고 다시 눌러 주세요";
                        if (p.length >= 5) {
                            String msg = p[2] + "개 파일을 USB로 옮겼습니다 (" + p[4] + ")" + ("0".equals(p[3]) ? "" : ", 실패 " + p[3] + "개");
                            HmgApi.toast(MainActivity.this, msg);
                            return msg;
                        }
                        return "내보내기 결과: " + last;
                    }
                }
                return "내보내기 응답이 없습니다 (HMG-API 로그를 확인하세요)";
            }
        });
    }

    static String log(HmgApi api) {
        try { return api.serviceLog("export"); } catch (Exception e) { return ""; }
    }

    static int count(String s) {
        int n = 0;
        for (int i = s.indexOf("RESULT "); i >= 0; i = s.indexOf("RESULT ", i + 1)) n++;
        return n;
    }

    void nextInterval() {
        if (rec.recording) { rec.status = "간격은 기록을 멈춘 뒤 바꿀 수 있습니다"; return; }
        int i = 0;
        while (i < INTERVALS.length && INTERVALS[i] != rec.intervalMs) i++;
        rec.intervalMs = INTERVALS[(i + 1) % INTERVALS.length];
        labels();
    }

    void labels() {
        bRec.setText(rec.recording ? "③ 기록 멈춤" : "③ 기록 시작");
        bInterval.setText("간격 " + (rec.intervalMs < 1000 ? "0.5" : String.valueOf(rec.intervalMs / 1000)) + "초");
        bRaw.setText("원본 데이터 저장: " + (rec.rawOn ? "켬" : "끔"));
        bOnly.setText(onlyChanged ? "바뀐 값만 보는 중" : "모든 값 보는 중");
        bRaw.setEnabled(!rec.recording);
    }

    void tick() {
        if (!busy) status.setText(rec.status + "   (내보낼 파일 " + rec.ready() + "개)");
        refresh();
        ui.postDelayed(new Runnable() { public void run() { tick(); } }, 1000);
    }

    void refresh() {
        shown.clear();
        synchronized (rec) {
            for (Map.Entry<String, Recorder.Row> e : rec.rows.entrySet()) {
                if (!onlyChanged || e.getValue().changes > 0) shown.add(e.getKey());
            }
            Collections.sort(shown, new Comparator<String>() {
                public int compare(String a, String b) {
                    long x = rec.rows.get(a).changedAt, y = rec.rows.get(b).changedAt;
                    return x != y ? (y > x ? 1 : -1) : a.compareTo(b);
                }
            });
        }
        adapter.notifyDataSetChanged();
    }

    class RowAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View v, ViewGroup parent) {
            TextView t = v instanceof TextView ? (TextView) v : new TextView(MainActivity.this);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            t.setPadding(0, dp(4), 0, dp(4));
            String name = shown.get(i);
            Recorder.Row r;
            synchronized (rec) { r = rec.rows.get(name); }
            long ago = r.changedAt == 0 ? -1 : (SystemClock.elapsedRealtime() - r.changedAt) / 1000;
            t.setText(name + "  =  " + r.value + (r.changes > 0 ? "    (변화 " + r.changes + "회, " + ago + "초 전)" : ""));
            t.setTextColor(ago >= 0 && ago < 3 ? ACCENT : r.changes > 0 ? FG : DIM);
            return t;
        }
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    Button button(LinearLayout parent, String text, final Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        b.setMinHeight(dp(64));
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { action.run(); } });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        parent.addView(b, lp);
        return b;
    }

    int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
}
