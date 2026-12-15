package com.openultron.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Ultron's chat brain on the phone: anything that is not a phone command goes here.
 * Order: multi-step agent jobs first, then the online brain (much smarter; your own API key
 * from the AI ब्रेन button, or the free default), and only when there is no internet or the
 * online brain fails, the small on-device model (LocalBrain).
 */
public class ChatBrain {

    public static final String DEFAULT_URL = "https://text.pollinations.ai/openai";
    public static final String DEFAULT_MODEL = "openai";

    private static final String SYSTEM = "You are Ultron, a calm, deep-voiced, confident and very capable "
            + "voice assistant living inside the user's phone, like a sharp personal assistant. Think "
            + "carefully and answer correctly. Reply in the language the user speaks (Hindi, Hinglish or "
            + "English). Your answer is spoken aloud, so keep it short: one to three sentences unless the "
            + "user asks for detail. No markdown, no emojis, no lists, no asterisks. If you are not sure, "
            + "say so honestly instead of guessing. You can open apps and control the phone when asked; "
            + "for normal questions and chat, just talk.";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build();
    private static final List<String[]> HIST = new ArrayList<>();

    public static String ask(Context c, String q) {
        // Multi-step jobs ("एजेंट ...", CapCut editing, ...) and "रुको" go to the agent.
        String agent = AgentBrain.handle(c, q);
        if (agent != null) {
            return agent;
        }
        BrainBootstrap.start(c);

        // 1. Online brain: smartest option.
        StringBuilder err = new StringBuilder();
        String online = online(c, q, err);
        if (online != null) {
            remember(q, online);
            return online;
        }

        // 2. On-device brain: works with no internet.
        if (LocalBrain.isEnabled(c) && LocalBrain.isReady(c)) {
            String local = LocalBrain.ask(c, q);
            if (local != null && !local.isEmpty()) {
                return local;
            }
            return "ऑफ़लाइन दिमाग चला नहीं (" + LocalBrain.lastError + ")। AI ब्रेन बटन से देखिए।";
        }
        if (LocalBrain.isEnabled(c)) {
            return BrainBootstrap.statusLine(c) + " पूरा होते ही बिना इंटरनेट के भी बात कर पाऊँगा।";
        }
        return "ब्रेन से जवाब नहीं मिला (" + err + ")। इंटरनेट या AI ब्रेन बटन की सेटिंग जाँचिए।";
    }

    private static String online(Context c, String q, StringBuilder err) {
        SharedPreferences sp = c.getSharedPreferences("brain", Context.MODE_PRIVATE);
        String url = sp.getString("url", DEFAULT_URL);
        String key = sp.getString("key", "");
        String model = sp.getString("model", DEFAULT_MODEL);
        try {
            JSONArray msgs = new JSONArray();
            String now = new SimpleDateFormat("EEEE, d MMMM yyyy, hh:mm a", Locale.ENGLISH).format(new Date());
            msgs.put(msg("system", SYSTEM + " Current date and time: " + now + "."));
            synchronized (HIST) {
                for (String[] h : HIST) {
                    msgs.put(msg(h[0], h[1]));
                }
            }
            msgs.put(msg("user", q));
            JSONObject body = new JSONObject().put("model", model).put("messages", msgs)
                    .put("max_tokens", 350).put("temperature", 0.6);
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
                    if (!a.isEmpty()) {
                        return a;
                    }
                }
                err.append("कोड ").append(r.code()).append(clip(s));
            }
        } catch (Exception e) {
            err.append("त्रुटि: ").append(e.getClass().getSimpleName());
        }
        if (key.isEmpty()) {
            return fallback(q);
        }
        return null;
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
            while (HIST.size() > 12) {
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
