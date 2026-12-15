package com.openultron.app;

import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * The agent's eyes and hands: a numbered view of the screen, and actions on those numbers.
 * It uses the public API of UltronAccessibilityService.
 */
final class AgentHands {

    /** Elements of the last describe() call, so the brain can say "click number 7". */
    private static final List<AccessibilityNodeInfo> INDEXED = new ArrayList<>();

    private AgentHands() {
    }

    static synchronized String describe(UltronAccessibilityService svc) {
        INDEXED.clear();
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) {
            return "(screen not readable right now)";
        }
        DisplayMetrics m = svc.getResources().getDisplayMetrics();
        StringBuilder sb = new StringBuilder();
        sb.append("App: ").append(root.getPackageName()).append('\n');
        sb.append("Screen: ").append(m.widthPixels).append('x').append(m.heightPixels).append('\n');
        walk(root, sb, 0);
        if (INDEXED.isEmpty()) {
            sb.append("(no readable elements: this app may draw its own screen, so use tap/drag with x,y)\n");
        }
        return sb.toString();
    }

    private static void walk(AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        if (n == null || depth > 40 || INDEXED.size() >= 70 || sb.length() > 7000) {
            return;
        }
        if (!n.isVisibleToUser()) {
            return;
        }
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String label = "";
        if (t != null && t.length() > 0) {
            label = t.toString();
        } else if (d != null && d.length() > 0) {
            label = d.toString();
        }
        label = label.replace('\n', ' ').trim();
        if (label.length() > 60) {
            label = label.substring(0, 60);
        }
        boolean click = n.isClickable();
        boolean edit = n.isEditable();
        boolean scrolls = n.isScrollable();
        boolean longClick = n.isLongClickable();
        if (!label.isEmpty() || click || edit || scrolls || longClick) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (!r.isEmpty()) {
                sb.append('[').append(INDEXED.size()).append("] ");
                if (!label.isEmpty()) {
                    sb.append('"').append(label).append("\" ");
                }
                if (edit) {
                    sb.append("edit ");
                }
                if (click) {
                    sb.append("click ");
                }
                if (longClick) {
                    sb.append("longclick ");
                }
                if (scrolls) {
                    sb.append("scroll ");
                }
                sb.append('@').append(r.centerX()).append(',').append(r.centerY()).append('\n');
                INDEXED.add(n);
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            walk(n.getChild(i), sb, depth + 1);
        }
    }

    private static synchronized AccessibilityNodeInfo nodeAt(int index) {
        return (index >= 0 && index < INDEXED.size()) ? INDEXED.get(index) : null;
    }

    static boolean click(UltronAccessibilityService svc, int index) {
        AccessibilityNodeInfo n = nodeAt(index);
        if (n == null) {
            return false;
        }
        AccessibilityNodeInfo c = n;
        while (c != null && !c.isClickable()) {
            c = c.getParent();
        }
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true;
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return !r.isEmpty() && svc.tap(r.centerX(), r.centerY());
    }

    static boolean longClick(UltronAccessibilityService svc, int index) {
        AccessibilityNodeInfo n = nodeAt(index);
        if (n == null) {
            return false;
        }
        AccessibilityNodeInfo c = n;
        while (c != null && !c.isLongClickable()) {
            c = c.getParent();
        }
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return true;
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) {
            return false;
        }
        Path p = new Path();
        p.moveTo(r.centerX(), r.centerY());
        GestureDescription.StrokeDescription s = new GestureDescription.StrokeDescription(p, 0, 900);
        return svc.dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), null, null);
    }

    /** Puts text into the numbered field, replacing what was there (good for search boxes). */
    static boolean typeInto(int index, String text) {
        AccessibilityNodeInfo n = nodeAt(index);
        if (n == null) {
            return false;
        }
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    /** Swipe in a direction: "up", "down", "left" or "right" (the direction the finger moves). */
    static boolean swipeDir(UltronAccessibilityService svc, String dir) {
        DisplayMetrics m = svc.getResources().getDisplayMetrics();
        float cx = m.widthPixels / 2f;
        float cy = m.heightPixels / 2f;
        float dx = m.widthPixels * 0.3f;
        float dy = m.heightPixels * 0.3f;
        switch (dir) {
            case "up":
                return svc.swipe(cx, cy + dy, cx, cy - dy, 350);
            case "down":
                return svc.swipe(cx, cy - dy, cx, cy + dy, 350);
            case "left":
                return svc.swipe(cx + dx, cy, cx - dx, cy, 300);
            case "right":
                return svc.swipe(cx - dx, cy, cx + dx, cy, 300);
            default:
                return false;
        }
    }
}
