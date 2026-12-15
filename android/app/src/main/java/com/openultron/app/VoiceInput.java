package com.openultron.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Ultron's microphone system. Instead of the plain system recognizer it records itself:
 * noise suppression + echo cancel + auto gain, an adaptive voice-activity detector (so room
 * noise is ignored and it stops when you stop), an optional "only my voice" filter (loudness and
 * pitch learned from you), and accurate Whisper speech-to-text (Hindi, English, Hinglish).
 * Needs a Groq or OpenAI key in the AI ब्रेन box; without one the activity uses the system recognizer.
 */
public class VoiceInput {

    public interface Callback {
        void onListening();

        void onLevel(float level);

        void onProcessing();

        void onText(String text);

        /** quiet = nothing worth showing (silence, other voice); the caller may just listen again. */
        void onFail(String message, boolean quiet);
    }

    private static final int SR = 16000;
    private static final String[] JUNK = {"thank you", "thanks for watching", "you", "bye", "धन्यवाद",
            "thank you.", "bye.", "you.", "subtitles by the amara.org community"};
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS).build();

    private final Context ctx;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean cancelled = false;

    public VoiceInput(Context c, Callback callback) {
        ctx = c.getApplicationContext();
        cb = callback;
    }

    /** {url, key, model} of a speech-to-text API, or null when none is set up. */
    private static String[] sttConfig(Context c) {
        SharedPreferences sp = c.getSharedPreferences("brain", Context.MODE_PRIVATE);
        String url = sp.getString("url", "");
        String key = sp.getString("key", "");
        if (key.isEmpty()) {
            return null;
        }
        if (url.contains("api.groq.com")) {
            return new String[]{"https://api.groq.com/openai/v1/audio/transcriptions", key, "whisper-large-v3-turbo"};
        }
        if (url.contains("api.openai.com")) {
            return new String[]{"https://api.openai.com/v1/audio/transcriptions", key, "whisper-1"};
        }
        return null;
    }

    public static boolean available(Context c) {
        return sttConfig(c) != null;
    }

    public boolean isRunning() {
        return running;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        cancelled = false;
        new Thread(this::loop, "ultron-mic").start();
    }

    public void stop() {
        cancelled = true;
        running = false;
    }

    // ---- recording ----

    private static final class Rec {
        AudioRecord ar;
        NoiseSuppressor ns;
        AutomaticGainControl agc;
        AcousticEchoCanceler aec;

        static Rec open() {
            Rec r = new Rec();
            int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int size = Math.max(min, SR);
            int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC};
            for (int s : sources) {
                try {
                    AudioRecord a = new AudioRecord(s, SR, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, size);
                    if (a.getState() == AudioRecord.STATE_INITIALIZED) {
                        r.ar = a;
                        break;
                    }
                    a.release();
                } catch (Exception ignored) {
                }
            }
            if (r.ar == null) {
                return null;
            }
            int id = r.ar.getAudioSessionId();
            try {
                if (NoiseSuppressor.isAvailable()) {
                    r.ns = NoiseSuppressor.create(id);
                    if (r.ns != null) {
                        r.ns.setEnabled(true);
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                if (AutomaticGainControl.isAvailable()) {
                    r.agc = AutomaticGainControl.create(id);
                    if (r.agc != null) {
                        r.agc.setEnabled(true);
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    r.aec = AcousticEchoCanceler.create(id);
                    if (r.aec != null) {
                        r.aec.setEnabled(true);
                    }
                }
            } catch (Exception ignored) {
            }
            return r;
        }

        void close() {
            try {
                ar.stop();
            } catch (Exception ignored) {
            }
            try {
                ar.release();
            } catch (Exception ignored) {
            }
            if (ns != null) {
                ns.release();
            }
            if (agc != null) {
                agc.release();
            }
            if (aec != null) {
                aec.release();
            }
        }
    }

    private static double rms(short[] f, int n) {
        double e = 0;
        for (int i = 0; i < n; i++) {
            double v = f[i] / 32768.0;
            e += v * v;
        }
        return Math.sqrt(e / Math.max(1, n));
    }

    private void loop() {
        Rec rec = Rec.open();
        if (rec == null) {
            running = false;
            fail("माइक चालू नहीं हो पाया। अनुमति जाँचिए।", false);
            return;
        }
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        double thr = 0.012;
        boolean talking = false;
        try {
            rec.ar.startRecording();
            main.post(cb::onListening);
            final int frame = SR / 50;
            short[] fr = new short[frame];
            ArrayDeque<short[]> pre = new ArrayDeque<>();
            double floor = 0.004;
            int voiced = 0;
            int silent = 0;
            int talkFrames = 0;
            long t0 = System.currentTimeMillis();
            while (running) {
                int n = rec.ar.read(fr, 0, frame);
                if (n < 0) {
                    break;
                }
                if (n == 0) {
                    continue;
                }
                double r = rms(fr, n);
                final float lv = (float) Math.min(1.0, r * 12.0);
                main.post(() -> cb.onLevel(lv));
                if (!talking) {
                    floor = Math.min(0.05, floor * 0.97 + r * 0.03);
                    thr = Math.max(0.012, floor * 3.5);
                    pre.addLast(fr.clone());
                    if (pre.size() > 15) {
                        pre.removeFirst();
                    }
                    if (r > thr) {
                        voiced++;
                        if (voiced >= 3) {
                            talking = true;
                            for (short[] p : pre) {
                                write(pcm, p, p.length);
                            }
                            talkFrames = pre.size();
                        }
                    } else {
                        voiced = 0;
                    }
                    if (System.currentTimeMillis() - t0 > 9000) {
                        break;
                    }
                } else {
                    write(pcm, fr, n);
                    talkFrames++;
                    silent = r < thr * 0.7 ? silent + 1 : 0;
                    if (silent >= 40 || talkFrames > 1000) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            fail("माइक में गड़बड़ी: " + e.getClass().getSimpleName(), false);
            running = false;
            return;
        } finally {
            rec.close();
        }
        boolean was = running;
        running = false;
        if (!was || cancelled) {
            return;
        }
        if (!talking || pcm.size() < SR * 2 / 3) {
            fail("", true);
            return;
        }
        byte[] raw = pcm.toByteArray();
        short[] samples = new short[raw.length / 2];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (short) ((raw[2 * i] & 0xff) | (raw[2 * i + 1] << 8));
        }
        if (!passesVoiceGate(samples, thr)) {
            fail("दूसरी आवाज़ अनदेखी की", true);
            return;
        }
        main.post(cb::onProcessing);
        try {
            final String text = transcribe(wav(raw));
            String low = text.toLowerCase(Locale.ROOT).trim();
            boolean junk = low.length() < 2;
            for (String j : JUNK) {
                if (low.equals(j)) {
                    junk = true;
                }
            }
            if (junk) {
                fail("", true);
            } else if (!cancelled) {
                main.post(() -> cb.onText(text));
            }
        } catch (Exception e) {
            fail("आवाज़ पहचानने में दिक्कत (" + e.getMessage() + ")। इंटरनेट या key जाँचिए।", false);
        }
    }

    private static void write(ByteArrayOutputStream o, short[] s, int n) {
        for (int i = 0; i < n; i++) {
            o.write(s[i] & 0xff);
            o.write((s[i] >> 8) & 0xff);
        }
    }

    private void fail(final String msg, final boolean quiet) {
        if (!cancelled) {
            main.post(() -> cb.onFail(msg, quiet));
        }
    }

    // ---- "only my voice" ----

    private boolean passesVoiceGate(short[] s, double thr) {
        SharedPreferences sp = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE);
        if (!sp.getBoolean("lock", false) || sp.getFloat("lvl", 0f) <= 0f) {
            return true;
        }
        double[] a = analyze(s, thr);
        double myLevel = sp.getFloat("lvl", 0f);
        double myPitch = sp.getFloat("f0", 0f);
        if (a[0] < myLevel * 0.45) {
            return false;
        }
        if (myPitch > 0 && a[1] > 0 && Math.abs(a[1] - myPitch) / myPitch > 0.25) {
            return false;
        }
        return true;
    }

    /** {average level of speech windows, median pitch in Hz (0 if unknown), voiced windows} */
    private static double[] analyze(short[] p, double thr) {
        List<Double> f0s = new ArrayList<>();
        double sum = 0;
        int cnt = 0;
        final int w = 640;
        final int hop = 320;
        double[] nr = new double[201];
        for (int i = 0; i + w <= p.length; i += hop) {
            double e = 0;
            for (int k = 0; k < w; k++) {
                double v = p[i + k] / 32768.0;
                e += v * v;
            }
            double r = Math.sqrt(e / w);
            if (r < thr) {
                continue;
            }
            sum += r;
            cnt++;
            double best = 0;
            for (int lag = 40; lag <= 200; lag++) {
                double s = 0;
                for (int k = 0; k + lag < w; k++) {
                    s += (p[i + k] / 32768.0) * (p[i + k + lag] / 32768.0);
                }
                nr[lag] = s / (e + 1e-9);
                best = Math.max(best, nr[lag]);
            }
            if (best > 0.45) {
                for (int lag = 40; lag <= 200; lag++) {
                    if (nr[lag] >= best * 0.85) {
                        f0s.add((double) SR / lag);
                        break;
                    }
                }
            }
        }
        Collections.sort(f0s);
        double med = f0s.isEmpty() ? 0 : f0s.get(f0s.size() / 2);
        return new double[]{cnt == 0 ? 0 : sum / cnt, med, f0s.size()};
    }

    // ---- speech to text ----

    private static byte[] wav(byte[] pcm) {
        int n = pcm.length;
        byte[] h = new byte[44];
        put(h, 0, "RIFF");
        le(h, 4, 36 + n, 4);
        put(h, 8, "WAVEfmt ");
        le(h, 16, 16, 4);
        le(h, 20, 1, 2);
        le(h, 22, 1, 2);
        le(h, 24, SR, 4);
        le(h, 28, SR * 2, 4);
        le(h, 32, 2, 2);
        le(h, 34, 16, 2);
        put(h, 36, "data");
        le(h, 40, n, 4);
        byte[] out = new byte[44 + n];
        System.arraycopy(h, 0, out, 0, 44);
        System.arraycopy(pcm, 0, out, 44, n);
        return out;
    }

    private static void put(byte[] b, int o, String s) {
        for (int i = 0; i < s.length(); i++) {
            b[o + i] = (byte) s.charAt(i);
        }
    }

    private static void le(byte[] b, int o, int v, int len) {
        for (int i = 0; i < len; i++) {
            b[o + i] = (byte) ((v >> (8 * i)) & 0xff);
        }
    }

    private String transcribe(byte[] wav) throws Exception {
        String[] cfg = sttConfig(ctx);
        if (cfg == null) {
            throw new IOException("key नहीं है");
        }
        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "speech.wav", RequestBody.create(wav, MediaType.parse("audio/wav")))
                .addFormDataPart("model", cfg[2])
                .addFormDataPart("response_format", "json")
                .addFormDataPart("temperature", "0")
                .addFormDataPart("prompt", "Ultron. फ़ोन कमांड: खोलो, कॉल करो, वॉल्यूम, टॉर्च, सर्च, WhatsApp, YouTube. हिंदी या English.")
                .build();
        Request req = new Request.Builder().url(cfg[0]).header("Authorization", "Bearer " + cfg[1]).post(body).build();
        try (Response r = HTTP.newCall(req).execute()) {
            String s = r.body() != null ? r.body().string() : "";
            if (!r.isSuccessful()) {
                throw new IOException("कोड " + r.code());
            }
            return new JSONObject(s).optString("text", "").trim();
        }
    }

    // ---- settings / learn my voice ----

    public static void settingsDialog(final Activity a) {
        final SharedPreferences sp = a.getSharedPreferences("voice", Context.MODE_PRIVATE);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView info = new TextView(a);
        info.setTextSize(13);
        info.setText(available(a)
                ? "माइक: शोर हटाने वाला + Whisper से सटीक पहचान चालू ✓"
                : "माइक: साधारण मोड। शोर हटाने और सटीक पहचान के लिए AI ब्रेन में Groq key डालिए।");
        box.addView(info);

        final CheckBox lock = new CheckBox(a);
        lock.setText("सिर्फ़ मेरी आवाज़ पर चलो (बीटा)");
        lock.setChecked(sp.getBoolean("lock", false));
        lock.setOnCheckedChangeListener((b, on) -> sp.edit().putBoolean("lock", on).apply());
        box.addView(lock);

        final TextView st = new TextView(a);
        st.setTextSize(12);
        st.setText(sp.getFloat("lvl", 0f) > 0 ? "आपकी आवाज़ सीखी जा चुकी है ✓" : "पहले अपनी आवाज़ सिखाइए।");
        final Button learn = new Button(a);
        learn.setAllCaps(false);
        learn.setText("मेरी आवाज़ सीखो (6 सेकंड बोलते रहिए)");
        learn.setOnClickListener(v -> {
            learn.setEnabled(false);
            st.setText("बोलिए... कोई भी बात, आराम से, जैसे रोज़ बोलते हैं।");
            new Thread(() -> {
                final String result = learnVoice(a, sp);
                a.runOnUiThread(() -> {
                    st.setText(result);
                    learn.setEnabled(true);
                });
            }).start();
        });
        box.addView(learn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(st);

        new AlertDialog.Builder(a).setTitle("माइक और आवाज़").setView(box)
                .setPositiveButton("ठीक है", null).show();
    }

    private static String learnVoice(Context c, SharedPreferences sp) {
        Rec rec = Rec.open();
        if (rec == null) {
            return "माइक चालू नहीं हो पाया। अनुमति जाँचिए।";
        }
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        double quiet = 1;
        try {
            rec.ar.startRecording();
            short[] fr = new short[SR / 50];
            long t0 = System.currentTimeMillis();
            while (System.currentTimeMillis() - t0 < 6000) {
                int n = rec.ar.read(fr, 0, fr.length);
                if (n <= 0) {
                    continue;
                }
                quiet = Math.min(quiet, rms(fr, n));
                write(pcm, fr, n);
            }
        } finally {
            rec.close();
        }
        byte[] raw = pcm.toByteArray();
        short[] s = new short[raw.length / 2];
        for (int i = 0; i < s.length; i++) {
            s[i] = (short) ((raw[2 * i] & 0xff) | (raw[2 * i + 1] << 8));
        }
        double[] a = analyze(s, Math.max(0.012, quiet * 3.5));
        if (a[2] < 8 || a[0] <= 0) {
            return "आवाज़ साफ़ नहीं आई। शांत जगह पर फिर कोशिश कीजिए।";
        }
        sp.edit().putFloat("lvl", (float) a[0]).putFloat("f0", (float) a[1]).apply();
        return "आवाज़ सीख ली ✓ (पिच करीब " + (int) a[1] + " Hz)। अब 'सिर्फ़ मेरी आवाज़' चालू कर सकते हैं।";
    }
}
