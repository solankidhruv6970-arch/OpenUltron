package com.openultron.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Gets Ultron's own offline brain (Qwen, ~547 MB) onto the phone without any manual step.
 * The download runs inside a foreground service (BrainDownloadService), so it keeps going when
 * the screen locks or the app is closed. It resumes from the partial file after a network drop
 * or if the system kills the app, so it never has to start again from zero.
 */
public final class BrainBootstrap {

    private static final long MIN_BYTES = 20000000L;
    private static final int MAX_TRIES = 40;

    private static final AtomicBoolean ACTIVE = new AtomicBoolean(false);
    private static volatile boolean askedNotifications = false;
    private static volatile long done = 0;
    private static volatile long total = 0;
    private static volatile String error = "";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build();

    private BrainBootstrap() {
    }

    public static boolean isDownloading() {
        return ACTIVE.get();
    }

    /** Download progress 0..100, or -1 if the size is not known yet. */
    public static int percent() {
        long t = total;
        return t > 0 ? (int) Math.min(100, done * 100 / t) : -1;
    }

    /** Makes sure the brain is being downloaded. Safe to call as often as you like. */
    public static void start(Context c) {
        final Context app = c.getApplicationContext();
        if (LocalBrain.isReady(app) || !LocalBrain.isEnabled(app)) {
            return;
        }
        askNotificationPermission(c);
        if (ACTIVE.get()) {
            return;
        }
        try {
            Intent i = new Intent(app, BrainDownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable t) {
            // Could not start the service (for example app is in the background): plain thread instead.
            Thread th = new Thread(() -> runBlocking(app), "ultron-brain-download");
            th.setDaemon(true);
            th.start();
        }
    }

    private static void askNotificationPermission(Context c) {
        if (askedNotifications || !(c instanceof Activity) || Build.VERSION.SDK_INT < 33) {
            return;
        }
        Activity a = (Activity) c;
        // Only after the microphone / call dialog is finished, so two dialogs never clash.
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true;
            a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 3);
        }
    }

    /** Blocking. Runs the whole download with retries and resume. Called from the service thread. */
    public static void runBlocking(Context app) {
        if (LocalBrain.isReady(app) || !LocalBrain.isEnabled(app)) {
            return;
        }
        if (!ACTIVE.compareAndSet(false, true)) {
            return;
        }
        try {
            error = "";
            for (int i = 1; i <= MAX_TRIES; i++) {
                try {
                    fetch(app);
                    if (LocalBrain.isReady(app)) {
                        error = "";
                        return;
                    }
                } catch (Throwable e) {
                    String m = e.getMessage();
                    error = e.getClass().getSimpleName() + (m == null ? "" : ": " + m);
                }
                try {
                    Thread.sleep(Math.min(30000L, 3000L * i));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } finally {
            ACTIVE.set(false);
        }
    }

    private static void fetch(Context app) throws Exception {
        String url = LocalBrain.getUrl(app);
        File part = new File(app.getFilesDir(), "ultron-brain.dl");
        long have = part.exists() ? part.length() : 0;
        Request.Builder rb = new Request.Builder().url(url);
        if (have > 0) {
            rb.header("Range", "bytes=" + have + "-");
        }
        try (Response r = HTTP.newCall(rb.build()).execute()) {
            int code = r.code();
            if (code == 416) {
                // Server says we already have everything it can give.
                if (have > MIN_BYTES) {
                    finish(app, part, url);
                    return;
                }
                part.delete();
                throw new Exception("सर्वर ने रेंज नहीं मानी, फिर से शुरू करेंगे");
            }
            if ((code != 200 && code != 206) || r.body() == null) {
                throw new Exception("सर्वर ने फ़ाइल नहीं दी (कोड " + code + ")");
            }
            boolean append = code == 206;
            if (!append) {
                have = 0;
            }
            long len = r.body().contentLength();
            total = len > 0 ? have + len : 0;
            done = have;
            try (InputStream in = r.body().byteStream();
                 OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                }
                out.flush();
            }
        }
        if (total > 0 && part.length() < total) {
            throw new Exception("डाउनलोड अधूरा रहा, फिर कोशिश करेंगे");
        }
        finish(app, part, url);
    }

    private static void finish(Context app, File part, String url) throws Exception {
        if (part.length() < MIN_BYTES) {
            part.delete();
            throw new Exception("फ़ाइल बहुत छोटी है");
        }
        File dst = LocalBrain.modelFile(app);
        if (dst.exists()) {
            dst.delete();
        }
        if (!part.renameTo(dst)) {
            throw new Exception("फ़ाइल सेव नहीं हो पाई");
        }
        String s = url.toLowerCase();
        app.getSharedPreferences("brain", Context.MODE_PRIVATE).edit()
                .putString("local_style", s.contains("gemma") ? "gemma" : "qwen").apply();
    }

    /** One short line describing the offline brain, for the screen and the notification. */
    public static String statusLine(Context c) {
        if (LocalBrain.isReady(c)) {
            return "ऑफ़लाइन दिमाग: तैयार ✓";
        }
        if (!LocalBrain.isEnabled(c)) {
            return "ऑफ़लाइन दिमाग: बंद";
        }
        if (ACTIVE.get()) {
            String retry = error.isEmpty() ? "" : " (नेटवर्क रुका, दोबारा कोशिश हो रही है)";
            if (total > 0) {
                return "ऑफ़लाइन दिमाग डाउनलोड हो रहा है: " + percent() + "% ("
                        + (done / 1000000L) + " / " + (total / 1000000L) + " MB)" + retry;
            }
            return "ऑफ़लाइन दिमाग डाउनलोड हो रहा है: " + (done / 1000000L) + " MB" + retry;
        }
        if (!error.isEmpty()) {
            return "ऑफ़लाइन दिमाग डाउनलोड नहीं हो पाया (" + error + ")। ऐप दोबारा खोलने पर वहीं से आगे बढ़ेगा।";
        }
        return "ऑफ़लाइन दिमाग: डाउनलोड शुरू हो रहा है";
    }
}
