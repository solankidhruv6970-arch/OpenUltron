package com.openultron.app;

import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Downloads Ultron's own offline brain (Qwen, ~547 MB) in the background the first time the app
 * opens, so no key, no online service and no manual step is needed.
 */
public final class BrainBootstrap {

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile long done = 0;
    private static volatile long total = 0;
    private static volatile String error = "";

    private BrainBootstrap() {
    }

    public static boolean isDownloading() {
        return RUNNING.get();
    }

    /** Starts the download if the brain is missing and not already downloading. Safe to call often. */
    public static void start(Context c) {
        final Context app = c.getApplicationContext();
        if (LocalBrain.isReady(app) || !LocalBrain.isEnabled(app)) {
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            return;
        }
        error = "";
        done = 0;
        total = 0;
        Thread t = new Thread(() -> {
            try {
                LocalBrain.download(app, LocalBrain.getUrl(app), (d, tot) -> {
                    done = d;
                    total = tot;
                });
            } catch (Throwable e) {
                String m = e.getMessage();
                error = e.getClass().getSimpleName() + (m == null ? "" : ": " + m);
            } finally {
                RUNNING.set(false);
            }
        }, "ultron-brain-download");
        t.setDaemon(true);
        t.start();
    }

    /** One short line describing the offline brain, for the screen. */
    public static String statusLine(Context c) {
        if (LocalBrain.isReady(c)) {
            return "ऑफ़लाइन दिमाग: तैयार ✓";
        }
        if (!LocalBrain.isEnabled(c)) {
            return "ऑफ़लाइन दिमाग: बंद";
        }
        if (RUNNING.get()) {
            if (total > 0) {
                return "ऑफ़लाइन दिमाग डाउनलोड हो रहा है: " + (done * 100 / total) + "% ("
                        + (done / 1000000L) + " / " + (total / 1000000L) + " MB)";
            }
            return "ऑफ़लाइन दिमाग डाउनलोड हो रहा है: " + (done / 1000000L) + " MB";
        }
        if (!error.isEmpty()) {
            return "ऑफ़लाइन दिमाग डाउनलोड नहीं हो पाया (" + error + ")। ऐप दोबारा खोलने पर फिर कोशिश होगी।";
        }
        return "ऑफ़लाइन दिमाग: डाउनलोड शुरू होने वाला है";
    }
}
