package com.openultron.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Ultron's chat brain on the phone: anything that is not a phone command goes here.
 * First choice is the on-device model (LocalBrain), which downloads itself on first launch.
 * Only if that is not ready yet does it try an OpenAI-compatible chat endpoint
 * (URL, key and model can be changed in the app).
 */
public class ChatBrain {

    public static final String DEFAULT_URL = "https://text.pollinations.ai/openai";
    public static final String DEFAULT_MODEL = "openai";

    private static final String SYSTEM = "You are Ultron, a calm, deep-voiced, confident voice assistant "
            + "living inside the user's phone. Reply in the language the user speaks (Hindi, Hinglish or "
            + "English). Keep every reply to one or two short spoken sentences. No markdown, no emojis, "
            + "no lists. You can open apps and control the phone when asked; for chat, just talk.";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build();
    private static final List<String[]> HIST = new ArrayList<>();

    public static String ask(Context c, String q) {
        // Multi-step jobs ("एजेंट ...", CapCut editing, ...) and "रुको" go to the agent.
        String agent = AgentBrain.handle(c, q);
        if (agent != null) {
            return agent;
        }
        BrainBootstrap.start(c);
        if (LocalBrain.isEnabled(c) && LocalBrain.isReady(c)) {
            String local = LocalBrain.ask(c, q);
            if (local != null && !local.isEmpty()) {
                return local;
            }
        }
        SharedPreferences sp = c.getSharedPreferences("brain", Context.MODE_PRIVATE);
        String url = sp.getString("url", DEFAULT_URL);
        String key = sp.getString("key", "");
        String model = sp.getString("model", DEFAULT_MODEL);
        String err = "";
        try {
            JSONArray msgs = new JSONArray();
            msgs.put(msg("system", SYSTEM));
            synchronized (HIST) {
                for (String[] h : HIST) {
                    msgs.put(msg(h[0], h[1]));
                }
            }
            msgs.put(msg("user", q));
            JSONObject body = new JSONObject().put("model", model).put("messages", msgs).put("max_tokens", 200);
            Request.Builder rb = new Request.Builder().url(url)
                    .post(RequestBody.create(body.toString(), MediaType.parse("application/json")));
            if (!key.isEmpty()) {
                rb.header("Authorization", "Bearer " + key);
            }
            try (Response r = HTTP.newCall(rb.build()).execute()) {
                String s = r.body() != null ? r.body().string() : "";
                if (r.isSuccessful()) {
                    String a = new JSONObject(s).getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").getString("content").trim();
                    remember(q, a);
                    return a;
                }
                err = "कोड " + r.code() + clip(s);
            }
        } catch (Exception e) {
            err = "त्रुटि: " + e.getClass().getSimpleName();
        }
        if (key.isEmpty()) {
            String a = fallback(q);
            if (a != null) {
                remember(q, a);
                return a;
            }
        }
        if (LocalBrain.isEnabled(c)) {
            if (LocalBrain.isReady(c)) {
                return "ऑफ़लाइन दिमाग चला नहीं (" + LocalBrain.lastError + ")। AI ब्रेन बटन से देखिए।";
            }
            return BrainBootstrap.statusLine(c) + " पूरा होते ही मैं बात कर पाऊँगा।";
        }
        return "ब्रेन से जवाब नहीं मिला (" + err + ")। AI ब्रेन बटन से सेटिंग जाँचिए।";
    }

    private static String fallback(String q) {
        try {
            String text = q.length() > 400 ? q.substring(0, 400) : q;
            String u = "https://text.pollinations.ai/" + enc(text) + "?system=" + enc(SYSTEM);
            Request req = new Request.Builder().url(u).get().build();
            try (Response r = HTTP.newCall(req).execute()) {
                if (!r.isSuccessful() || r.body() == null) {
                    return null;
                }
                String t = r.body().string().trim();
                return t.isEmpty() ? null : t;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void remember(String q, String a) {
        synchronized (HIST) {
            HIST.add(new String[]{"user", q});
            HIST.add(new String[]{"assistant", a});
            while (HIST.size() > 8) {
                HIST.remove(0);
            }
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
    }

    private static String clip(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        s = s.replace("\n", " ");
        return " " + (s.length() > 120 ? s.substring(0, 120) : s);
    }

    private static JSONObject msg(String role, String content) throws Exception {
        return new JSONObject().put("role", role).put("content", content);
    }
}
