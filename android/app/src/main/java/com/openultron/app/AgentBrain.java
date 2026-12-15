package com.openultron.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Ultron's agent: for a goal like "CapCut खोलकर नया प्रोजेक्ट बनाओ" it repeats
 * look at the screen -> ask the brain for ONE action -> do it, until the goal is done.
 * Works with any app that the Accessibility service can read.
 */
public final class AgentBrain {

    public interface Listener {
        void onStep(String text);
    }

    private static final int MAX_STEPS = 25;

    private static volatile boolean running = false;
    private static volatile boolean cancelled = false;

    private static final String NEED_ACCESS =
            "पहले Accessibility चालू करें (Ultron का पहला बटन)।";

    private static final String SYSTEM = "You operate an Android phone for the user through the accessibility "
            + "service. Every turn you get the goal, the actions done so far, and the current screen as a "
            + "numbered list. Reply with exactly ONE JSON object and nothing else.\n"
            + "Actions:\n"
            + "{\"action\":\"open_app\",\"name\":\"capcut\"}\n"
            + "{\"action\":\"click\",\"index\":N}\n"
            + "{\"action\":\"long_click\",\"index\":N}\n"
            + "{\"action\":\"type\",\"index\":N,\"text\":\"...\"}  (omit index to use the focused field)\n"
            + "{\"action\":\"enter\"}\n"
            + "{\"action\":\"scroll\",\"direction\":\"down\"|\"up\"}\n"
            + "{\"action\":\"swipe\",\"direction\":\"left\"|\"right\"|\"up\"|\"down\"}\n"
            + "{\"action\":\"tap\",\"x\":N,\"y\":N}\n"
            + "{\"action\":\"drag\",\"x1\":N,\"y1\":N,\"x2\":N,\"y2\":N}\n"
            + "{\"action\":\"back\"}  {\"action\":\"home\"}  {\"action\":\"wait\",\"seconds\":N}\n"
            + "{\"action\":\"done\",\"message\":\"short result for the user\"}\n"
            + "{\"action\":\"ask_user\",\"message\":\"question for the user\"}\n"
            + "Rules: one action per turn. Use element numbers from the CURRENT screen only. If the target is "
            + "not visible, scroll or go back. If an action did not change the screen, try a different way "
            + "instead of repeating it. Never enter passwords, OTP codes or card details, and never confirm "
            + "payments, purchases, transfers, account changes or deleting data, and never send or post "
            + "anything the user did not ask for: use ask_user instead. When the goal is complete reply with "
            + "done. Write messages in the user's language (Hindi, Hinglish or English).";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build();

    public static volatile String lastError = "";

    private AgentBrain() {
    }

    /** One call to the online brain from the "AI ब्रेन" settings. Returns null if it fails. */
    private static String askBrain(Context c, String system, String user) {
        SharedPreferences sp = c.getSharedPreferences("brain", Context.MODE_PRIVATE);
        String url = sp.getString("url", ChatBrain.DEFAULT_URL);
        String key = sp.getString("key", "");
        String model = sp.getString("model", ChatBrain.DEFAULT_MODEL);
        try {
            JSONArray msgs = new JSONArray();
            msgs.put(new JSONObject().put("role", "system").put("content", system));
            msgs.put(new JSONObject().put("role", "user").put("content", user));
            JSONObject body = new JSONObject().put("model", model).put("messages", msgs)
                    .put("max_tokens", 300).put("temperature", 0.2);
            Request.Builder rb = new Request.Builder().url(url)
                    .post(RequestBody.create(body.toString(), MediaType.parse("application/json")));
            if (!key.isEmpty()) {
                rb.header("Authorization", "Bearer " + key);
            }
            try (Response r = HTTP.newCall(rb.build()).execute()) {
                String s = r.body() != null ? r.body().string() : "";
                if (r.isSuccessful()) {
                    lastError = "";
                    return new JSONObject(s).getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").getString("content").trim();
                }
                lastError = "कोड " + r.code();
            }
        } catch (Exception e) {
            lastError = "त्रुटि: " + e.getClass().getSimpleName();
        }
        return null;
    }

    /** Opens an installed app by (part of) its name. */
    private static String openApp(Context c, String name) {
        String q = name.toLowerCase(Locale.ROOT).trim();
        if (q.isEmpty()) {
            return "no app name given";
        }
        String flat = q.replace(" ", "");
        PackageManager pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null;
        int bestScore = 0;
        String bestLabel = "";
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            String label = r.loadLabel(pm).toString().toLowerCase(Locale.ROOT);
            String pkg = r.activityInfo.packageName.toLowerCase(Locale.ROOT);
            int score = 0;
            if (label.equals(q)) {
                score = 4;
            } else if (label.startsWith(q)) {
                score = 3;
            } else if (label.contains(q)) {
                score = 2;
            } else if (flat.length() >= 4 && pkg.contains(flat)) {
                score = 1;
            }
            if (score > bestScore) {
                bestScore = score;
                best = r;
                bestLabel = label;
            }
        }
        if (best == null) {
            return "app not found: " + name;
        }
        Intent li = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (li == null) {
            return "cannot launch " + bestLabel;
        }
        try {
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(li);
            return "opened " + bestLabel;
        } catch (Exception e) {
            return "open failed: " + bestLabel;
        }
    }

    public static boolean isRunning() {
        return running;
    }

    public static void cancel() {
        cancelled = true;
    }

    private static boolean isStopWord(String raw) {
        String n = raw.toLowerCase(Locale.ROOT).trim();
        return n.contains("रुको") || n.contains("रुक जा") || n.contains("रोको") || n.equals("stop")
                || n.startsWith("stop ") || n.contains("cancel");
    }

    /** True when this sentence belongs to the agent: a multi-step job, or "stop" while it runs. */
    public static boolean wantsAgent(String raw) {
        if (raw == null) {
            return false;
        }
        return running ? isStopWord(raw) : isAgentTask(raw);
    }

    /** Handles agent sentences. Returns the reply to speak, or null if this is not for the agent. */
    public static String handle(Context ctx, String raw) {
        if (!wantsAgent(raw)) {
            return null;
        }
        if (running) {
            cancel();
            return "ठीक है, एजेंट को रोक रहा हूँ।";
        }
        if (UltronAccessibilityService.instance == null) {
            return NEED_ACCESS;
        }
        final Context app = ctx.getApplicationContext();
        final String goal = goalOf(raw);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String r = AgentBrain.run(app, goal, null);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(app, "Ultron: " + r, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "ultron-agent").start();
        return "ठीक है, काम शुरू कर रहा हूँ। रोकने के लिए 'रुको' बोलें। नतीजा स्क्रीन पर संदेश में दिखेगा।";
    }

    /** True when the sentence is a multi-step job rather than a single quick command. */
    public static boolean isAgentTask(String raw) {
        String n = raw.toLowerCase(Locale.ROOT).trim();
        if (n.isEmpty()) {
            return false;
        }
        if (stripPrefix(n) != null) {
            return true;
        }
        int words = n.split("\\s+").length;
        boolean justOpen = words <= 3 && (n.contains("खोल") || n.contains("open") || n.contains("चला")
                || n.contains("kholo") || n.contains("launch"));
        if (justOpen) {
            return false;
        }
        String padded = " " + n + " ";
        String[] keys = {"capcut", "कैपकट", "कैप कट", "एडिट", " edit ", "और फिर", "उसके बाद", "इसके बाद",
                " then ", "फिर उसमें", "फिर उस"};
        for (String k : keys) {
            if (padded.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Returns the goal without the "agent" / "एजेंट" prefix, or null if there is no prefix. */
    private static String stripPrefix(String n) {
        String[] prefixes = {"agent ", "एजेंट ", "ऑटो ", "auto ", "task ", "टास्क "};
        for (String p : prefixes) {
            if (n.startsWith(p)) {
                return n.substring(p.length()).trim();
            }
        }
        return null;
    }

    public static String goalOf(String raw) {
        String n = raw.trim();
        String s = stripPrefix(n.toLowerCase(Locale.ROOT));
        return s == null ? n : n.substring(n.length() - s.length()).trim();
    }

    /** Blocking: call from a background thread. Returns the final sentence for the user. */
    public static String run(Context ctx, String goal, Listener l) {
        if (running) {
            return "एजेंट पहले से चल रहा है। रोकने के लिए 'रुको' बोलें।";
        }
        if (UltronAccessibilityService.instance == null) {
            return NEED_ACCESS;
        }
        running = true;
        cancelled = false;
        try {
            List<String> hist = new ArrayList<>();
            String lastKey = "";
            int repeats = 0;
            int bad = 0;
            for (int step = 1; step <= MAX_STEPS; step++) {
                if (cancelled) {
                    return "एजेंट रोक दिया।";
                }
                UltronAccessibilityService svc = UltronAccessibilityService.instance;
                if (svc == null) {
                    return NEED_ACCESS;
                }
                String screen = AgentHands.describe(svc);
                StringBuilder u = new StringBuilder();
                u.append("Goal: ").append(goal).append("\n\nActions so far:\n");
                if (hist.isEmpty()) {
                    u.append("(none)\n");
                }
                int from = Math.max(0, hist.size() - 8);
                for (int i = from; i < hist.size(); i++) {
                    u.append(i + 1).append(". ").append(hist.get(i)).append('\n');
                }
                u.append("\nCurrent screen:\n").append(screen).append("\nReply with the next single JSON action.");

                String reply = askBrain(ctx, SYSTEM, u.toString());
                if (reply == null) {
                    return "ब्रेन से जवाब नहीं मिला। इंटरनेट और 'AI ब्रेन' सेटिंग जाँचें। " + lastError;
                }
                JSONObject a = parse(reply);
                if (a == null) {
                    bad++;
                    hist.add("(your last reply was not valid JSON, reply with one JSON object only)");
                    if (bad >= 3) {
                        return "ब्रेन का जवाब समझ नहीं आया। कुछ मज़बूत मॉडल सेट करके देखें।";
                    }
                    continue;
                }
                String act = a.optString("action", "");
                String key = a.toString();
                repeats = key.equals(lastKey) ? repeats + 1 : 0;
                lastKey = key;
                if (repeats >= 3) {
                    return "एक ही काम बार-बार हो रहा है, इसलिए रोक दिया। थोड़ा और साफ़ बताकर फिर कोशिश करें।";
                }

                String result;
                long wait = 1400;
                switch (act) {
                    case "done":
                        return a.optString("message", "काम पूरा हुआ।");
                    case "ask_user":
                        return a.optString("message", "आगे क्या करूँ?");
                    case "open_app": {
                        String name = a.optString("name", "");
                        result = openApp(svc, name);
                        wait = 2800;
                        break;
                    }
                    case "click":
                        result = AgentHands.click(svc, a.optInt("index", -1)) ? "clicked" : "click failed";
                        break;
                    case "long_click":
                        result = AgentHands.longClick(svc, a.optInt("index", -1)) ? "long-pressed" : "long-press failed";
                        break;
                    case "type": {
                        String text = a.optString("text", "");
                        boolean ok = a.has("index")
                                ? AgentHands.typeInto(a.optInt("index", -1), text) : svc.typeText(text);
                        result = ok ? "typed" : "typing failed (no input field)";
                        break;
                    }
                    case "enter":
                        result = svc.pressEnter() ? "enter pressed" : "enter failed";
                        break;
                    case "scroll":
                        result = svc.scroll("down".equals(a.optString("direction", "down"))) ? "scrolled" : "scroll failed";
                        break;
                    case "swipe":
                        result = AgentHands.swipeDir(svc, a.optString("direction", "up")) ? "swiped" : "swipe failed";
                        break;
                    case "tap":
                        result = svc.tap((float) a.optDouble("x", 0), (float) a.optDouble("y", 0)) ? "tapped" : "tap failed";
                        break;
                    case "drag":
                        result = svc.swipe((float) a.optDouble("x1", 0), (float) a.optDouble("y1", 0),
                                (float) a.optDouble("x2", 0), (float) a.optDouble("y2", 0), 700)
                                ? "dragged" : "drag failed";
                        wait = 1800;
                        break;
                    case "back":
                        result = svc.back() ? "went back" : "back failed";
                        break;
                    case "home":
                        result = svc.home() ? "went home" : "home failed";
                        break;
                    case "wait": {
                        long s = Math.min(8, Math.max(1, a.optInt("seconds", 2)));
                        wait = s * 1000L;
                        result = "waited " + s + "s";
                        break;
                    }
                    default:
                        result = "unknown action";
                        break;
                }
                bad = 0;
                String line = act + describe(a) + " -> " + result;
                hist.add(line);
                if (l != null) {
                    l.onStep("स्टेप " + step + ": " + line);
                }
                sleep(wait);
            }
            return "25 स्टेप में काम पूरा नहीं हुआ, इसलिए रुक गया। जहाँ तक हुआ वहीं स्क्रीन पर है।";
        } finally {
            running = false;
        }
    }

    private static String describe(JSONObject a) {
        StringBuilder sb = new StringBuilder();
        for (String k : new String[]{"name", "index", "text", "direction", "x", "y", "x1", "y1", "x2", "y2"}) {
            if (a.has(k)) {
                sb.append(' ').append(k).append('=').append(a.opt(k));
            }
        }
        return sb.toString();
    }

    private static JSONObject parse(String reply) {
        try {
            int s = reply.indexOf('{');
            int e = reply.lastIndexOf('}');
            if (s < 0 || e <= s) {
                return null;
            }
            return new JSONObject(reply.substring(s, e + 1));
        } catch (Exception ex) {
            return null;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
