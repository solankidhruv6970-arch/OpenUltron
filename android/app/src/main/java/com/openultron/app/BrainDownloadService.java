package com.openultron.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Keeps the offline-brain download running when the screen is locked or the app is closed.
 * START_STICKY: if the system kills the app, the service comes back and the download resumes
 * from the partial file.
 */
public class BrainDownloadService extends Service {

    private static final String CHANNEL = "ultron_brain";
    private static final int NOTIF_ID = 4107;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private boolean started = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            notifyProgress();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
        if (!started) {
            started = true;
            final Context app = getApplicationContext();
            acquireLocks();
            handler.postDelayed(tick, 2000);
            Thread t = new Thread(() -> {
                try {
                    BrainBootstrap.runBlocking(app);
                } finally {
                    handler.post(() -> {
                        handler.removeCallbacks(tick);
                        releaseLocks();
                        stopForeground(true);
                        stopSelf();
                    });
                }
            }, "ultron-brain-service");
            t.setDaemon(true);
            t.start();
        }
        return START_STICKY;
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultron:brain-download");
            wakeLock.acquire(6L * 60L * 60L * 1000L);
        } catch (Throwable ignored) {
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ultron:brain-download");
            wifiLock.acquire();
        } catch (Throwable ignored) {
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private void notifyProgress() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, build());
        } catch (Throwable ignored) {
        }
    }

    private Notification build() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL, "Ultron brain download", NotificationManager.IMPORTANCE_LOW));
            }
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        int pct = BrainBootstrap.percent();
        b.setContentTitle("Ultron का दिमाग डाउनलोड हो रहा है")
                .setContentText(pct >= 0 ? pct + "% — फ़ोन लॉक करने पर भी चलता रहेगा" : "शुरू हो रहा है...")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (pct >= 0) {
            b.setProgress(100, pct, false);
        } else {
            b.setProgress(0, 0, true);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, PhoneControlActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        b.setContentIntent(pi);
        return b.build();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        releaseLocks();
        super.onDestroy();
    }
}
