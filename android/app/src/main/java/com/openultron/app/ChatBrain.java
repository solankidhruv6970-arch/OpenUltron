package com.openultron.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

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
 * Talks to any OpenAI-compatible chat endpoint; URL, key and model can be changed in the app.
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
        SharedPreferences sp = c.getSharedPreferences("brain", Context.MODE_PRIVATE);
        String url = sp.getString("url", DEFAULT_URL);
        String key = sp.getString("key", "");
        String model = sp.getString("model", DEFAULT_MODEL);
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
                if (!r.isSuccessful()) {
                    return "ब्रेन से जवाब नहीं मिला (कोड " + r.code() + ")। AI ब्रेन बटन से सेटिंग जाँचिए।";
                }
                String a = new JSONObject(s).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content").trim();
                synchronized (HIST) {
                    HIST.add(new String[]{"user", q});
                    HIST.add(new String[]{"assistant", a});
                    while (HIST.size() > 8) {
                        HIST.remove(0);
                    }
                }
                return a;
            }
        } catch (Exception e) {
            return "ब्रेन तक पहुँच नहीं पाया। इंटरनेट जाँचिए।";
        }
    }

    private static JSONObject msg(String role, String content) throws Exception {
        return new JSONObject().put("role", role).put("content", content);
    }
}
