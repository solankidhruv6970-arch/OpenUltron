package com.openultron.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Decides whether an utterance is a phone command (goes to CommandEngine) or normal
 * conversation (goes to ChatBrain). Plain words like "hi" must never launch an app.
 */
public class CommandRouter {

    private static final String[] ASCII_KEYS = {
            "open", "launch", "back", "home", "recent", "recents", "notification", "notifications",
            "scroll", "click", "tap", "type", "enter", "screenshot", "volume", "mute", "torch",
            "flashlight", "call", "search", "battery", "help", "time", "screen"
    };
    private static final String[] HINDI_KEYS = {
            "खोल", "वापस", "होम", "रीसेंट", "नोटिफिकेशन", "स्क्रॉल", "क्लिक", "लिखो", "एंटर",
            "स्क्रीन", "वॉल्यूम", "वोल्यूम", "आवाज", "टॉर्च", "फ्लैश", "कॉल", "सर्च", "बैटरी",
            "समय", "कितने बजे", "मदद", "म्यूट", "awaaz", "kitne baje"
    };

    public static boolean isCommand(Context c, String raw) {
        if (AgentBrain.wantsAgent(raw)) {
            return false;
        }
        String n = raw.toLowerCase(Locale.ROOT).replaceAll("[।?!.,]", " ").replaceAll("\\s+", " ").trim();
        if (n.isEmpty()) {
            return false;
        }
        for (String k : ASCII_KEYS) {
            if (Pattern.compile("(^|[^a-z])" + k + "($|[^a-z])").matcher(n).find()) {
                return true;
            }
        }
        for (String k : HINDI_KEYS) {
            if (n.contains(k)) {
                return true;
            }
        }
        return isExactAppName(c, n);
    }

    private static boolean isExactAppName(Context c, String n) {
        String key = n.replace(" ", "");
        PackageManager pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            String label = r.loadLabel(pm).toString().toLowerCase(Locale.ROOT).replace(" ", "");
            if (label.equals(key)) {
                return true;
            }
        }
        return false;
    }
}
