package kr.hscan.recorder;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/** Keeps the app's process in the foreground while it records, so leaving the screen doesn't stop it. */
public class RecService extends Service {
    static void on(Context ctx, boolean on) {
        Intent i = new Intent(ctx, RecService.class);
        if (on) ctx.startService(i); else ctx.stopService(i);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        Notification n = new Notification.Builder(this)
                .setContentTitle("hscan 기록 중")
                .setContentText("눌러서 기록기 열기")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentIntent(open)
                .setOngoing(true)
                .getNotification();
        startForeground(1, n);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
