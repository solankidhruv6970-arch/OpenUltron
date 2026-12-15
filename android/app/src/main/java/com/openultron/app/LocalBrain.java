package com.openultron.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.mediapipe.tasks.genai.llminference.LlmInference;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Ultron's own brain: a small AI model that runs inside the phone (no internet, no API key).
 * The model file is downloaded once (or picked from the phone) and kept in app storage.
 */
public final class LocalBrain {

    public interface Progress {
        void onProgress(long done, long total);
    }

    public static final String DEFAULT_URL =
            "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/"
                    + "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task";

    private static final String SYSTEM = "You are Ultron, a calm, confident voice assistant living inside "
            + "the user's phone. Reply in the same language the user speaks (Hindi, Hinglish or English). "
            + "Answer in one or two short sentences. No lists, no markdown, no emojis.";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build();
    private static final List<String[]> HIST = new ArrayList<>();

    private static LlmInference engine;
    private static String enginePath = "";

    public static volatile String lastError = "";

    private LocalBrain() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("brain", Context.MODE_PRIVATE);
    }

    public static File modelFile(Context c) {
        return new File(c.getFilesDir(), "ultron-brain.task");
    }

    public static boolean isReady(Context c) {
        File f = modelFile(c);
        return f.exists() && f.length() > 20000000L;
    }

    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean("local_enabled", true);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("local_enabled", on).apply();
    }

    public static String getUrl(Context c) {
        return prefs(c).getString("local_url", DEFAULT_URL);
    }

    public static void setUrl(Context c, String u) {
        prefs(c).edit().putString("local_url", u).apply();
    }

    private static String getStyle(Context c) {
        return prefs(c).getString("local_style", "qwen");
    }

    private static void setStyleFor(Context c, String nameOrUrl) {
        String s = nameOrUrl == null ? "" : nameOrUrl.toLowerCase();
        prefs(c).edit().putString("local_style", s.contains("gemma") ? "gemma" : "qwen").apply();
    }

    // ---- getting the model onto the phone ----

    public static void download(Context c, String url, Progress p) throws Exception {
        File tmp = new File(c.getFilesDir(), "ultron-brain.part");
        Request req = new Request.Builder().url(url).build();
        try (Response r = HTTP.newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) {
                throw new Exception("सर्वर ने फ़ाइल नहीं दी (कोड " + r.code() + ")");
            }
            long total = r.body().contentLength();
            try (InputStream in = r.body().byteStream()) {
                writeTo(tmp, in, total, p);
            }
        }
        install(c, tmp, url);
    }

    public static void copyFrom(Context c, InputStream in, String name, long total, Progress p) throws Exception {
        File tmp = new File(c.getFilesDir(), "ultron-brain.part");
        try (InputStream src = in) {
            writeTo(tmp, src, total, p);
        }
        install(c, tmp, name);
    }

    private static void writeTo(File dst, InputStream in, long total, Progress p) throws Exception {
        try (OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            long done = 0;
            long last = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                if (p != null && done - last > 1000000L) {
                    last = done;
                    p.onProgress(done, total);
                }
            }
            out.flush();
        }
    }

    private static synchronized void install(Context c, File tmp, String nameOrUrl) throws Exception {
        if (tmp.length() < 20000000L) {
            tmp.delete();
            throw new Exception("फ़ाइल बहुत छोटी है, शायद गलत पता है");
        }
        closeEngine();
        File dst = modelFile(c);
        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            throw new Exception("फ़ाइल सेव नहीं हो पाई");
        }
        setStyleFor(c, nameOrUrl);
        synchronized (HIST) {
            HIST.clear();
        }
    }

    public static synchronized void deleteModel(Context c) {
        closeEngine();
        modelFile(c).delete();
    }

    private static void closeEngine() {
        if (engine != null) {
            try {
                engine.close();
            } catch (Throwable ignored) {
            }
            engine = null;
            enginePath = "";
        }
    }

    // ---- thinking ----

    /** Blocking and slow on a phone: call off the main thread. Returns null on any failure. */
    public static synchronized String ask(Context c, String q) {
        try {
            String path = modelFile(c).getAbsolutePath();
            if (engine == null || !enginePath.equals(path)) {
                closeEngine();
                LlmInference.LlmInferenceOptions opts = LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(path)
                        .setMaxTokens(512)
                        .build();
                engine = LlmInference.createFromOptions(c.getApplicationContext(), opts);
                enginePath = path;
            }
            String question = q.length() > 300 ? q.substring(0, 300) : q;
            String out = clean(engine.generateResponse(buildPrompt(c, question)));
            if (out.isEmpty()) {
                lastError = "मॉडल ने खाली जवाब दिय";
                return null;
            }
            remember(question, out);
            lastError = "";
            return out;
        } catch (Throwable t) {
            closeEngine();
            String m = t.getMessage();
            lastError = t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
            return null;
        }
    }

    private static String buildPrompt(Context c, String q) {
        boolean gemma = "gemma".equals(getStyle(c));
        StringBuilder sb = new StringBuilder();
        if (gemma) {
            boolean needSystem = true;
            synchronized (HIST) {
                for (String[] h : HIST) {
                    boolean user = h[0].equals("user");
                    sb.append("<start_of_turn>").append(user ? "user" : "model").append('\n');
                    if (user && needSystem) {
                        sb.append(SYSTEM).append("\n\n");
                        needSystem = false;
                    }
                    sb.append(h[1]).append("<end_of_turn>\n");
                }
            }
            sb.append("<start_of_turn>user\n");
            if (needSystem) {
                sb.append(SYSTEM).append("\n\n");
            }
            sb.append(q).append("<end_of_turn>\n<start_of_turn>model\n");
        } else {
            sb.append("<|im_start|>system\n").append(SYSTEM).append("<|im_end|>\n");
            synchronized (HIST) {
                for (String[] h : HIST) {
                    sb.append("<|im_start|>").append(h[0]).append('\n').append(h[1]).append("<|im_end|>\n");
                }
            }
            sb.append("<|im_start|>user\n").append(q).append("<|im_end|>\n<|im_start|>assistant\n");
        }
        return sb.toString();
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replace("<|im_end|>", "").replace("<|endoftext|>", "")
                .replace("<end_of_turn>", "").replace("<eos>", "").trim();
        if (t.length() > 400) {
            String cut = t.substring(0, 400);
            int k = Math.max(Math.max(cut.lastIndexOf('।'), cut.lastIndexOf('.')),
                    Math.max(cut.lastIndexOf('?'), cut.lastIndexOf('!')));
            t = k > 60 ? cut.substring(0, k + 1) : cut;
        }
        return t;
    }

    private static void remember(String q, String a) {
        String aa = a.length() > 200 ? a.substring(0, 200) : a;
        synchronized (HIST) {
            HIST.add(new String[]{"user", q});
            HIST.add(new String[]{"assistant", aa});
            while (HIST.size() > 4) {
                HIST.remove(0);
            }
        }
    }
}
