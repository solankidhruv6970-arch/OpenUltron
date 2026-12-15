package com.openultron.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main Ultron screen on the phone: the real neural orb, voice or typed input,
 * normal conversation (chat brain), phone control, and Ultron's Edge neural voice.
 * Microphone: VoiceInput (noise suppression + Whisper) when a Groq/OpenAI key is set,
 * otherwise the system recognizer. With "लगातार सुनो" on, a foreground service keeps it
 * listening when locked or in the background.
 */
public class PhoneControlActivity extends Activity {

    private OrbView orb;
    private TextView stateText;
    private TextView status;
    private TextView info;
    private TextView log;
    private EditText input;
    private ScrollView scroll;
    private CheckBox continuous;
    private SpeechRecognizer recognizer;
    private VoiceInput voice;
    private TextToSpeech tts;
    private MediaPlayer player;
    private boolean ttsReady = false;
    private boolean resumed = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            if (resumed) {
                handler.postDelayed(this, 2000);
            }
        }
    };

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#05060A"));
        root.setPadding(dp(16), dp(32), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText("U L T R O N");
        title.setTextColor(Color.parseColor("#FF2A1F"));
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        orb = new OrbView(this);
        orb.setOnClickListener(v -> onOrbTap());
        root.addView(orb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)));

        stateText = new TextView(this);
        stateText.setTextColor(Color.WHITE);
        stateText.setTextSize(16);
        stateText.setGravity(Gravity.CENTER);
        stateText.setText("ऑर्ब पर टैप करके बोलें");
        root.addView(stateText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#B0B8C4"));
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(8), 0, dp(4));
        root.addView(status);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        Button access = new Button(this);
        access.setAllCaps(false);
        access.setTextSize(12);
        access.setText("Accessibility");
        access.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        Button brainBtn = new Button(this);
        brainBtn.setAllCaps(false);
        brainBtn.setTextSize(12);
        brainBtn.setText("AI ब्रेन");
        brainBtn.setOnClickListener(v -> brainDialog());
        Button voiceBtn = new Button(this);
        voiceBtn.setAllCaps(false);
        voiceBtn.setTextSize(12);
        voiceBtn.setText("माइक/आवाज़");
        voiceBtn.setOnClickListener(v -> VoiceInput.settingsDialog(this));
        row1.addView(access, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(brainBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(voiceBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row1);

        continuous = new CheckBox(this);
        continuous.setText("लगातार सुनो (लॉक/बैकग्राउंड में भी)");
        continuous.setTextColor(Color.WHITE);
        continuous.setOnCheckedChangeListener((b, on) -> {
            if (on) {
                KeepAliveService.start(this);
                askBatteryUnrestricted();
                listen();
            } else {
                KeepAliveService.stop(this);
            }
        });
        root.addView(continuous);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("बात करें या कमांड दें, जैसे: WhatsApp खोलो");
        input.setHintTextColor(Color.parseColor("#6B7280"));
        input.setTextColor(Color.WHITE);
        input.setSingleLine(true);
        Button send = new Button(this);
        send.setAllCaps(false);
        send.setText("भेजो");
        send.setOnClickListener(v -> {
            String cmd = input.getText().toString().trim();
            input.setText("");
            if (!cmd.isEmpty()) {
                execute(cmd);
            }
        });
        row2.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(send, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(row2);

        scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextColor(Color.parseColor("#E5E7EB"));
        log.setTextSize(14);
        log.setPadding(0, dp(8), 0, dp(8));
        scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        info = new TextView(this);
        info.setTextColor(Color.parseColor("#6B7280"));
        info.setTextSize(11);
        root.addView(info);

        setContentView(root);

        voice = new VoiceInput(this, new VoiceInput.Callback() {
            @Override
            public void onListening() {
                setState(OrbView.LISTENING, "सुन रहा हूँ...");
            }

            @Override
            public void onLevel(float level) {
                orb.setLevel(level);
            }

            @Override
            public void onProcessing() {
                setState(OrbView.BUSY, "समझ रहा हूँ...");
            }

            @Override
            public void onText(String text) {
                execute(text);
            }

            @Override
            public void onFail(String message, boolean quiet) {
                setState(OrbView.IDLE, "तैयार");
                if (!message.isEmpty()) {
                    append(message);
                }
                if (quiet && continuous.isChecked() && resumed) {
                    handler.postDelayed(() -> listen(), 300);
                }
            }
        });

        // Backup voice, used only if the Ultron neural voice can't be reached.
        tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("hi", "IN"));
                tts.setPitch(0.6f);
                tts.setSpeechRate(0.9f);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String id) {
                        runOnUiThread(() -> setState(OrbView.SPEAKING, "बोल रहा हूँ..."));
                    }

                    @Override
                    public void onDone(String id) {
                        runOnUiThread(() -> afterSpeech());
                    }

                    @Override
                    public void onError(String id) {
                        runOnUiThread(() -> afterSpeech());
                    }
                });
                ttsReady = true;
            }
        });

        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE}, 1);
        append("नमस्ते! ऑर्ब पर टैप करके बोलें या नीचे लिखें। मुझसे बात भी कर सकते हैं और फ़ोन भी चलवा सकते हैं। 'मदद' बोलकर देखें मैं क्या-क्या कर सकता हूँ।");

        // Ultron's own brain: downloads itself once, in the background (even when locked).
        BrainBootstrap.start(this);

        // First launch: ask once for a free key (one key = smart brain + accurate microphone).
        SharedPreferences bp = getSharedPreferences("brain", MODE_PRIVATE);
        if (bp.getString("key", "").isEmpty() && !bp.getBoolean("asked", false)) {
            bp.edit().putBoolean("asked", true).apply();
            handler.postDelayed(this::brainDialog, 3000);
        }
    }

    private void refreshStatus() {
        boolean on = UltronAccessibilityService.instance != null;
        status.setText((on ? "फ़ोन कंट्रोल: चालू ✓"
                : "फ़ोन कंट्रोल: बंद ✗  (Accessibility बटन दबाकर 'Ultron Phone Control' चालू करें)")
                + "\n" + BrainBootstrap.statusLine(this));
    }

    private void askBatteryUnrestricted() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        BrainBootstrap.start(this);
        boolean on = UltronAccessibilityService.instance != null;
        refreshStatus();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 2000);
        if (on) {
            info.setText("PC से कंट्रोल: http://" + localIp() + ":" + LocalControlServer.PORT
                    + "/command?q=...  token: " + LocalControlServer.getToken(this));
        } else {
            info.setText("");
        }
    }

    @Override
    protected void onPause() {
        // With "लगातार सुनो" on, keep listening in the background and on the lock screen.
        if (!continuous.isChecked()) {
            resumed = false;
            handler.removeCallbacksAndMessages(null);
        }
        super.onPause();
    }

    private String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "phone-ip";
    }

    private void setState(int s, String text) {
        orb.setState(s);
        stateText.setText(text);
    }

    private void append(String s) {
        log.append(s + "\n\n");
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    private void execute(final String cmd) {
        append("▶ " + cmd);
        setState(OrbView.BUSY, "सोच रहा हूँ...");
        pool.execute(() -> {
            final String r = CommandRouter.isCommand(PhoneControlActivity.this, cmd)
                    ? CommandEngine.run(PhoneControlActivity.this, cmd)
                    : ChatBrain.ask(PhoneControlActivity.this, cmd);
            runOnUiThread(() -> {
                append("◀ " + r);
                speak(r);
            });
        });
    }

    private void speak(final String s) {
        if (s == null || s.isEmpty()) {
            afterSpeech();
            return;
        }
        final String t = s.length() > 400 ? s.substring(0, 400) : s;
        pool.execute(() -> {
            final File f = EdgeTts.synth(PhoneControlActivity.this, t);
            runOnUiThread(() -> {
                if (f != null) {
                    play(f);
                } else {
                    backupVoice(t);
                }
            });
        });
    }

    private void play(final File f) {
        try {
            stopPlayer();
            player = new MediaPlayer();
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setDataSource(f.getAbsolutePath());
            player.setOnPreparedListener(m -> {
                setState(OrbView.SPEAKING, "बोल रहा हूँ...");
                m.start();
                f.delete();
            });
            player.setOnCompletionListener(m -> {
                stopPlayer();
                afterSpeech();
            });
            player.setOnErrorListener((m, what, extra) -> {
                stopPlayer();
                afterSpeech();
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            stopPlayer();
            backupVoice("");
        }
    }

    private void backupVoice(String t) {
        if (ttsReady && !t.isEmpty()) {
            tts.speak(t.length() > 160 ? t.substring(0, 160) : t, TextToSpeech.QUEUE_FLUSH, null, "ultron");
        } else {
            afterSpeech();
        }
    }

    private void stopPlayer() {
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void afterSpeech() {
        setState(OrbView.IDLE, "तैयार");
        if (continuous.isChecked() && resumed) {
            handler.postDelayed(() -> listen(), 400);
        }
    }

    private void brainDialog() {
        final SharedPreferences sp = getSharedPreferences("brain", MODE_PRIVATE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText url = field("API URL", sp.getString("url", ChatBrain.DEFAULT_URL));
        final EditText key = field("API key", sp.getString("key", ""));
        final EditText model = field("Model", sp.getString("model", ChatBrain.DEFAULT_MODEL));

        TextView hint = new TextView(this);
        hint.setText("एक फ़्री Groq key से Ultron का दिमाग (Llama 70B) और सटीक माइक (Whisper) दोनों चलते हैं। "
                + "1) नीचे 'key बनाओ' दबाकर Google से लॉगिन करें और key कॉपी करें। "
                + "2) 'Groq' दबाएँ, key चिपकाएँ और सेव करें।");
        hint.setTextSize(13);
        box.addView(hint);

        Button open = new Button(this);
        open.setAllCaps(false);
        open.setText("key बनाओ (console.groq.com)");
        open.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys")));
            } catch (Exception ignored) {
            }
        });
        box.addView(open);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        final String[][] p = {
                {"Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"},
                {"Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.5-flash"},
                {"OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "meta-llama/llama-3.3-70b-instruct:free"},
                {"Free", ChatBrain.DEFAULT_URL, ChatBrain.DEFAULT_MODEL}
        };
        for (final String[] x : p) {
            Button b = new Button(this);
            b.setAllCaps(false);
            b.setTextSize(11);
            b.setText(x[0]);
            b.setOnClickListener(v -> {
                url.setText(x[1]);
                model.setText(x[2]);
            });
            presets.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        box.addView(presets);
        box.addView(url);
        box.addView(key);
        box.addView(model);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("AI ब्रेन और माइक की key")
                .setView(sv)
                .setPositiveButton("सेव", (d, w) -> sp.edit()
                        .putString("url", url.getText().toString().trim())
                        .putString("key", key.getText().toString().trim())
                        .putString("model", model.getText().toString().trim())
                        .apply())
                .setNegativeButton("बाद में", null)
                .show();
    }

    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        return e;
    }

    private void onOrbTap() {
        if (voice != null && voice.isRunning()) {
            voice.stop();
            setState(OrbView.IDLE, "तैयार");
            return;
        }
        listen();
    }

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            append("माइक की अनुमति दें, फिर ऑर्ब पर टैप करें।");
            return;
        }
        stopPlayer();
        if (ttsReady) {
            tts.stop();
        }
        // Best mic: own recorder with noise suppression + Whisper (needs a Groq/OpenAI key).
        if (VoiceInput.available(this)) {
            voice.start();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            append("इस फ़ोन में आवाज़ पहचान उपलब्ध नहीं है। लिखकर कमांड दें।");
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new Listener());
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        recognizer.startListening(i);
        setState(OrbView.LISTENING, "सुन रहा हूँ...");
    }

    private class Listener implements RecognitionListener {
        @Override
        public void onReadyForSpeech(Bundle params) {
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
            orb.setLevel((rmsdB + 2f) / 12f);
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
            setState(OrbView.BUSY, "समझ रहा हूँ...");
        }

        @Override
        public void onError(int error) {
            setState(OrbView.IDLE, "तैयार");
            boolean quiet = error == SpeechRecognizer.ERROR_NO_MATCH
                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            if (quiet) {
                if (continuous.isChecked() && resumed) {
                    handler.postDelayed(() -> listen(), 600);
                }
                return;
            }
            append("आवाज़ नहीं समझ पाया (कोड " + error + ")। ऑर्ब पर फिर टैप करें।");
        }

        @Override
        public void onResults(Bundle results) {
            ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (list != null && !list.isEmpty()) {
                execute(list.get(0));
            }
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopPlayer();
        if (voice != null) {
            voice.stop();
        }
        if (recognizer != null) {
            recognizer.destroy();
        }
        if (tts != null) {
            tts.shutdown();
        }
        KeepAliveService.stop(this);
        pool.shutdown();
        super.onDestroy();
    }
}
