package com.openultron.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.view.MotionEvent;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * The real Ultron neural orb (the same WebGL renderer as the desktop HUD), shown in a WebView.
 * The activity drives it with setState() and setLevel().
 */
public class OrbView extends WebView {

    public static final int IDLE = 0;
    public static final int LISTENING = 1;
    public static final int BUSY = 2;
    public static final int SPEAKING = 3;

    private boolean ready = false;
    private int pending = IDLE;
    private OnClickListener tap;

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    public OrbView(Context ctx) {
        super(ctx);
        setBackgroundColor(Color.TRANSPARENT);
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        WebSettings s = getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                ready = true;
                setState(pending);
            }
        });
        setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP && tap != null) {
                tap.onClick(this);
            }
            return true;
        });
        loadUrl("file:///android_asset/hud/index.html");
    }

    @Override
    public void setOnClickListener(OnClickListener l) {
        tap = l;
    }

    public void setState(int st) {
        pending = st;
        if (!ready) {
            return;
        }
        String p = st == LISTENING ? "listening" : st == BUSY ? "thinking" : st == SPEAKING ? "speaking" : "idle";
        js("U.phase('" + p + "')");
        js("U.level(0)");
    }

    public void setLevel(float l) {
        if (ready) {
            js("U.level(" + Math.max(0f, Math.min(1f, l)) + ")");
        }
    }

    private void js(String code) {
        evaluateJavascript("window.U&&" + code, null);
    }
}
