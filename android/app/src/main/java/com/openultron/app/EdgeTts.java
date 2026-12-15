package com.openultron.app;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Ultron's voice on the phone: the same Edge neural voices the PC version uses
 * (en-US-ChristopherNeural, and hi-IN-MadhurNeural for Hindi), same pitch and rate.
 * Needs internet. synth() returns an mp3 file, or null so the caller can fall back.
 */
public class EdgeTts {

    private static final String TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
    private static final String VERSION = "1-130.0.2849.68";
    private static final String VOICE_EN = "en-US-ChristopherNeural";
    private static final String VOICE_HI = "hi-IN-MadhurNeural";
    private static final String PITCH = "-12Hz";
    private static final String RATE = "-6%";
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS).build();
    private static volatile long skew = 0;

    /** Blocking: call off the main thread. */
    public static File synth(Context c, String text) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                File f = once(c, text);
                if (f != null) {
                    return f;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static File once(Context c, String text) throws Exception {
        final ByteArrayOutputStream audio = new ByteArrayOutputStream();
        final CountDownLatch done = new CountDownLatch(1);
        final String id = UUID.randomUUID().toString().replace("-", "");
        boolean hindi = text.matches("(?s).*[\\u0900-\\u097F].*");
        final String ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='"
                + (hindi ? "hi-IN" : "en-US") + "'><voice name='" + (hindi ? VOICE_HI : VOICE_EN)
                + "'><prosody pitch='" + PITCH + "' rate='" + RATE + "' volume='+0%'>" + esc(text)
                + "</prosody></voice></speak>";
        String url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
                + "?TrustedClientToken=" + TOKEN + "&Sec-MS-GEC=" + gec()
                + "&Sec-MS-GEC-Version=" + VERSION + "&ConnectionId=" + UUID.randomUUID().toString().replace("-", "");
        Request req = new Request.Builder().url(url)
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache")
                .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0")
                .build();
        WebSocket ws = HTTP.newWebSocket(req, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket w, Response r) {
                String ts = stamp();
                w.send("X-Timestamp:" + ts + "\r\nContent-Type:application/json; charset=utf-8\r\n"
                        + "Path:speech.config\r\n\r\n{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":"
                        + "{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},"
                        + "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n");
                w.send("X-RequestId:" + id + "\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:" + ts
                        + "Z\r\nPath:ssml\r\n\r\n" + ssml);
            }

            @Override
            public void onMessage(WebSocket w, String t) {
                if (t.contains("Path:turn.end")) {
                    done.countDown();
                }
            }

            @Override
            public void onMessage(WebSocket w, ByteString b) {
                byte[] d = b.toByteArray();
                if (d.length < 2) {
                    return;
                }
                int hl = ((d[0] & 0xff) << 8) | (d[1] & 0xff);
                if (d.length < 2 + hl) {
                    return;
                }
                String head = new String(d, 2, hl, StandardCharsets.UTF_8);
                if (head.contains("Path:audio")) {
                    audio.write(d, 2 + hl, d.length - 2 - hl);
                }
            }

            @Override
            public void onFailure(WebSocket w, Throwable t, Response r) {
                if (r != null && r.code() == 403) {
                    fixSkew(r.header("Date"));
                }
                done.countDown();
            }

            @Override
            public void onClosed(WebSocket w, int code, String reason) {
                done.countDown();
            }
        });
        done.await(20, TimeUnit.SECONDS);
        ws.close(1000, null);
        if (audio.size() == 0) {
            return null;
        }
        File f = new File(c.getCacheDir(), "ultron-" + System.nanoTime() + ".mp3");
        try (FileOutputStream o = new FileOutputStream(f)) {
            audio.writeTo(o);
        }
        return f;
    }

    private static String gec() throws Exception {
        long s = System.currentTimeMillis() / 1000 + skew + 11644473600L;
        s -= s % 300;
        byte[] d = MessageDigest.getInstance("SHA-256")
                .digest((s * 10000000L + TOKEN).getBytes(StandardCharsets.US_ASCII));
        StringBuilder sb = new StringBuilder();
        for (byte x : d) {
            sb.append(String.format("%02X", x));
        }
        return sb.toString();
    }

    private static void fixSkew(String date) {
        if (date == null) {
            return;
        }
        try {
            SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            skew = f.parse(date).getTime() / 1000 - System.currentTimeMillis() / 1000;
        } catch (Exception ignored) {
        }
    }

    private static String stamp() {
        SimpleDateFormat f = new SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date()) + " GMT+0000 (Coordinated Universal Time)";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
