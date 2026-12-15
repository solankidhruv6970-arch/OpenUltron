package com.openultron.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;

/**
 * Setup screen for Ultron's own on-device brain: download or pick the model file,
 * turn it on or off, and test it.
 */
public class OfflineBrainActivity extends Activity {

    private static final int PICK = 11;

    private TextView status;
    private TextView progressText;
    private TextView result;
    private ProgressBar bar;
    private EditText url;
    private CheckBox enable;
    private volatile boolean busy = false;

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView label(String text, int size, String color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(Color.parseColor(color));
        t.setPadding(0, dp(6), 0, dp(6));
        return t;
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#05060A"));
        root.setPadding(dp(16), dp(32), dp(16), dp(16));

        root.addView(label("ऑफलाइन ब्रेन (फ़ोन के अंदर)", 20, "#00E5FF"));

        status = label("", 15, "#FFFFFF");
        root.addView(status);

        enable = new CheckBox(this);
        enable.setText("बातचीत के लिए यही दिमाग इस्तेमाल करो");
        enable.setTextColor(Color.WHITE);
        enable.setChecked(LocalBrain.isEnabled(this));
        enable.setOnCheckedChangeListener((b, on) -> LocalBrain.setEnabled(this, on));
        root.addView(enable);

        root.addView(label("मॉडल फ़ाइल का पता (.task):", 13, "#9AA0A6"));
        url = new EditText(this);
        url.setTextColor(Color.WHITE);
        url.setTextSize(12);
        url.setText(LocalBrain.getUrl(this));
        root.addView(url);

        Button download = button("मॉडल डाउनलोड करें (लगभग 550 MB)");
        download.setOnClickListener(v -> startDownload());
        root.addView(download);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        progressText = label("", 13, "#E5E7EB");
        root.addView(progressText);

        Button pick = button("फ़ोन से .task फ़ाइल चुनें");
        pick.setOnClickListener(v -> pickFile());
        root.addView(pick);

        Button test = button("जाँचें (टेस्ट)");
        test.setOnClickListener(v -> runTest());
        root.addView(test);

        Button delete = button("मॉडल हटाएँ");
        delete.setOnClickListener(v -> {
            LocalBrain.deleteModel(this);
            progressText.setText("मॉडल हटा दिया।");
            refresh();
        });
        root.addView(delete);

        result = label("", 14, "#E5E7EB");
        root.addView(result);

        root.addView(label("ध्यान रखें: डाउनलोड के लिए वाई-फाई और पूरी बैटरी रखें। पहली बार जवाब में 10 से 30 सेकंड लग सकते हैं। "
                + "छोटा मॉडल हिंदी में कमज़ोर होता है; बेहतर हिंदी के लिए Gemma 3 1B की .task फ़ाइल "
                + "Hugging Face से लॉगिन करके उतारें और 'फ़ोन से चुनें' से डालें।", 12, "#6B7280"));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#05060A"));
        sv.addView(root);
        setContentView(sv);
        refresh();
    }

    private void refresh() {
        File f = LocalBrain.modelFile(this);
        if (LocalBrain.isReady(this)) {
            status.setText("मॉडल तैयार ✓  (" + (f.length() / 1048576L) + " MB)");
        } else {
            status.setText("मॉडल अभी नहीं है ✗  (नीचे से डाउनलोड करें)");
        }
    }

    private void showProgress(long done, long total) {
        long mb = done / 1048576L;
        if (total > 0) {
            int pct = (int) (done * 100L / total);
            bar.setProgress(pct);
            progressText.setText("डाउनलोड: " + mb + " / " + (total / 1048576L) + " MB (" + pct + "%)");
        } else {
            progressText.setText("डाउनलोड: " + mb + " MB");
        }
    }

    private void startDownload() {
        if (busy) {
            return;
        }
        final String u = url.getText().toString().trim();
        if (!u.startsWith("http")) {
            progressText.setText("पता http से शुरू होना चाहिए।");
            return;
        }
        LocalBrain.setUrl(this, u);
        beginBusy("डाउनलोड शुरू...");
        new Thread(() -> {
            String msg;
            try {
                LocalBrain.download(this, u, (done, total) -> runOnUiThread(() -> showProgress(done, total)));
                msg = "डाउनलोड पूरा ✓";
            } catch (Exception e) {
                msg = "डाउनलोड नहीं हुआ: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            endBusy(msg);
        }).start();
    }

    private void pickFile() {
        if (busy) {
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        final String name = displayName(uri);
        final long size = fileSize(uri);
        beginBusy("फ़ाइल कॉपी हो रही है: " + name);
        new Thread(() -> {
            String msg;
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) {
                    throw new Exception("फ़ाइल नहीं खुली");
                }
                LocalBrain.copyFrom(this, in, name, size, (done, total) -> runOnUiThread(() -> showProgress(done, total)));
                msg = "फ़ाइल डाल दी ✓";
            } catch (Exception e) {
                msg = "नहीं हुआ: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            endBusy(msg);
        }).start();
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    return c.getString(i);
                }
            }
        } catch (Exception ignored) {
        }
        return "model.task";
    }

    private long fileSize(Uri u) {
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0) {
                    return c.getLong(i);
                }
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private void runTest() {
        if (busy) {
            return;
        }
        if (!LocalBrain.isReady(this)) {
            result.setText("पहले मॉडल डाउनलोड या चुनें।");
            return;
        }
        beginBusy("टेस्ट चल रहा है (पहली बार में कुछ सेकंड लगते हैं)...");
        result.setText("");
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            String a = LocalBrain.ask(this, "नमस्ते, तुम कौन हो?");
            long sec = (System.currentTimeMillis() - t0) / 1000L;
            final String shown = a != null
                    ? "जवाब (" + sec + " सेकंड): " + a
                    : "टेस्ट फ़ेल: " + LocalBrain.lastError;
            runOnUiThread(() -> result.setText(shown));
            endBusy(a != null ? "टेस्ट पूरा ✓" : "टेस्ट फ़ेल ✗");
        }).start();
    }

    private void beginBusy(String text) {
        busy = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bar.setProgress(0);
        progressText.setText(text);
    }

    private void endBusy(final String text) {
        runOnUiThread(() -> {
            busy = false;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            progressText.setText(text);
            refresh();
        });
    }
}
