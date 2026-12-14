package kr.hscan.recorder;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * HMG-API's car events (mod.json "car_events"). The head unit is about to shut down, or the
 * car is parked and left: stop recording so the file is closed and kept, not cut off.
 * Declared with the DEVICE_POWER permission, so only HMG-API (root) or the system reaches it.
 */
public class CarEvent extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String ev = intent.getStringExtra("event");
        if (!"shutdown".equals(ev) && !"parked".equals(ev)) return;
        Recorder r = Recorder.get(ctx);
        if (!r.recording) return;
        r.mark("자동: " + ("shutdown".equals(ev) ? "헤드유닛 종료" : "주차 후 하차"));
        r.stop();
        RecService.on(ctx, false);
    }
}
