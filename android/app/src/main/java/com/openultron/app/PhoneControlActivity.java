package com.openultron.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main Ultron screen on the phone: glowing orb, voice or typed commands,
 * and full phone control. Works with no internet and no API key.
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
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean resumed = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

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
        title.setTextColor(Color.parseColor("#00E5FF"));
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        orb = new OrbView(this);
        orb.setOnClickListener(v -> listen());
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
        access.setText("Accessibility");
        access.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        continuous = new CheckBox(this);
        continuous.setText("लगातार सुनो");
        continuous.setTextColor(Color.WHITE);
        row1.addView(access, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(continuous, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("कमांड लिखें, जैसे: WhatsApp खोलो");
        input.setHintTextColor(Color.parseColor("#6B7280"));
        input.setTextColor(Color.WHITE);
        input.setSingleLine(true);
        Button send = new Button(this);
        send.setAllCaps(false);
        send.setText("चलाओ");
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

        Button hud = new Button(this);
        hud.setAllCaps(false);
        hud.setText("PC वाला Ultron HUD खोलें (वैकल्पिक)");
        hud.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)));
        root.addView(hud);

        setContentView(root);

        tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("hi", "IN"));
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
        append("नमस्ते! ऑर्ब पर टैप करके बोलें या नीचे लिखें। 'मदद' बोलकर देखें मैं क्या-क्या कर सकता हूँ।");
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        boolean on = UltronAccessibilityService.instance != null;
        status.setText(on ? "फ़ोन कंट्रोल: चालू ✓"
                : "फ़ोन कंट्रोल: बंद ✗  (Accessibility बटन दबाकर 'Ultron Phone Control' चालू करें)");
        if (on) {
            info.setText("PC से कंट्रोल: http://" + localIp() + ":" + LocalControlServer.PORT
                    + "/command?q=...  token: " + LocalControlServer.getToken(this));
        } else {
            info.setText("");
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacksAndMessages(null);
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
        setState(OrbView.BUSY, "काम कर रहा हूँ...");
        pool.execute(() -> {
            final String r = CommandEngine.run(PhoneControlActivity.this, cmd);
            runOnUiThread(() -> {
                append("◀ " + r);
                speak(r);
            });
        });
    }

    private void speak(String s) {
        if (ttsReady && s != null) {
            String t = s.length() > 160 ? s.substring(0, 160) : s;
            tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "ultron");
        } else {
            afterSpeech();
        }
    }

    private void afterSpeech() {
        setState(OrbView.IDLE, "तैयार");
        if (continuous.isChecked() && resumed) {
            handler.postDelayed(() -> listen(), 400);
        }
    }

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            append("माइक की अनुमति दें, फिर ऑर्ब पर टैप करें।");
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
        if (ttsReady) {
            tts.stop();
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
        if (recognizer != null) {
            recognizer.destroy();
        }
        if (tts != null) {
            tts.shutdown();
        }
        pool.shutdown();
        super.onDestroy();
    }
}
