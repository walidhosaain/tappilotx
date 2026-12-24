package com.walid.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.hardware.HardwareBuffer;
import android.util.Base64;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.Executors;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads the active window's UI tree and performs actions for the agent.
 *  Element indices in the serialized snapshot map to {@link #elements}. */
public class PhoneAccessService extends AccessibilityService {
    public static volatile PhoneAccessService instance;

    public static class Element {
        public int index;
        public String text = "", desc = "", cls = "", viewId = "";
        public Rect bounds = new Rect();
        public boolean clickable, editable, scrollable, checkable, checked, password, focused, enabled = true;
        // v3.34: slider (SeekBar) state — without this the agent could
        // not see the current font-size/brightness level at all and a
        // centre click set the slider to its middle value.
        public boolean slider;
        public float rangeMin, rangeMax, rangeCurrent;
        public AccessibilityNodeInfo node; // valid until next snapshot; recycled by system later

        public String label() {
            if (!text.isEmpty()) return text;
            if (!desc.isEmpty()) return desc;
            return cls;
        }
        /** v3.36: user-facing label — never leak raw class names such
         *  as android.view.View into the overlay/toast/log. */
        public String displayLabel() {
            if (!text.trim().isEmpty()) return text.trim();
            if (!desc.trim().isEmpty()) return desc.trim();
            return "item";
        }
        public boolean unnamed() {
            return text.trim().isEmpty() && desc.trim().isEmpty();
        }
        String serialize() {
            StringBuilder s = new StringBuilder();
            s.append('[').append(index).append("] ");
            if (!text.isEmpty()) s.append('"').append(clip(text)).append("\" ");
            if (!desc.isEmpty() && !desc.equals(text)) s.append("desc=\"").append(clip(desc)).append("\" ");
            s.append(shortClass(cls));
            if (!viewId.isEmpty()) {
                int slash = viewId.lastIndexOf('/');
                s.append(" id=").append(slash >= 0 ? viewId.substring(slash + 1) : viewId);
            }
            List<String> flags = new ArrayList<>();
            if (clickable) flags.add("clickable");
            if (editable) flags.add("editable");
            if (scrollable) flags.add("scrollable");
            if (checkable) flags.add(checked ? "checked" : "unchecked");
            if (password) flags.add("PASSWORD");
            if (focused) flags.add("focused");
            String lowLabel = (text + " " + desc).toLowerCase(Locale.US);
            if (lowLabel.contains("sponsored") || lowLabel.startsWith("ad \u2022")
                    || lowLabel.startsWith("ad \u00b7"))
                flags.add("SPONSORED-AD");
            if (slider) flags.add("slider value=" + fmtNum(rangeCurrent)
                + " range=" + fmtNum(rangeMin) + ".." + fmtNum(rangeMax)
                + " use action=adjust text=increase|decrease, NEVER click its centre");
            if (!enabled) flags.add("disabled");
            if (!flags.isEmpty()) s.append(" (").append(join(flags)).append(')');
            s.append(" @").append(bounds.centerX()).append(',').append(bounds.centerY());
            return s.toString();
        }
        private static String fmtNum(float v) {
            return v == Math.round(v) ? String.valueOf(Math.round(v))
                : String.valueOf(Math.round(v * 100f) / 100f);
        }
        private static String clip(String v) {
            v = v.replace('\n', ' ').trim();
            return v.length() > 60 ? v.substring(0, 60) + "…" : v; // v3.37 compact prompt
        }
        private static String shortClass(String c) {
            int i = c.lastIndexOf('.');
            return i >= 0 ? c.substring(i + 1) : c;
        }
        private static String join(List<String> l) {
            StringBuilder s = new StringBuilder();
            for (String x : l) { if (s.length() > 0) s.append(','); s.append(x); }
            return s.toString();
        }
    }

    private final List<Element> elements = new ArrayList<>();
    private volatile String foregroundPackage = "";

    @Override public void onServiceConnected() { instance = this; }
    @Override public boolean onUnbind(Intent intent) { if (instance == this) instance = null; return super.onUnbind(intent); }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getPackageName() != null) foregroundPackage = event.getPackageName().toString();
    }
    @Override public void onInterrupt() {}

    public String foregroundPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && root.getPackageName() != null) return root.getPackageName().toString();
        return foregroundPackage;
    }

    public synchronized List<Element> elements() { return new ArrayList<>(elements); }

    /** Fresh snapshot: rebuilds element list, returns compact text for the LLM. */
    public synchronized String snapshot() {
        elements.clear();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "(screen unavailable — accessibility root is null)";
        String pkg = root.getPackageName() == null ? "?" : root.getPackageName().toString();
        collect(root, 0);
        StringBuilder s = new StringBuilder();
        s.append("Foreground app package: ").append(pkg).append('\n');
        s.append("Screen ").append(screenWidth()).append('x').append(screenHeight())
         .append(" @x,y=centre. Click by [index].\n");
        if (elements.isEmpty()) s.append("(no readable elements)\n");
        // v3.37 dedupe identical label+bounds lines (YouTube/Settings
        // trees repeat rows); indices printed stay valid for elementAt.
        java.util.Set<String> seenLines = new java.util.HashSet<>();
        for (Element e : elements) {
            String line = e.serialize();
            String key = e.label() + "|" + e.bounds.centerX() + "," + e.bounds.centerY()
                + "|" + e.checked;
            if (!seenLines.add(key)) continue;
            s.append(line).append('\n');
        }
        Rect ime = imeWindowBounds();
        boolean focusedEditable = false;
        for (Element e : elements) if (e.editable && e.focused) focusedEditable = true;
        if (ime != null || focusedEditable) {
            s.append("KEYBOARD: on-screen keyboard is ")
             .append(ime != null ? "visible" : "probably open")
             .append(" but its keys are NOT in the element list above. ")
             .append("To submit a search/form use action=ime_action with text=search ")
             .append("(or go/done/send/next/enter) — that presses the keyboard's ")
             .append("search/enter key for you. Never hunt for a keyboard search button ")
             .append("in the elements.\n");
        }
        return s.toString();
    }

    private void collect(AccessibilityNodeInfo node, int depth) {
        if (node == null || elements.size() >= 90 || depth > 40) return; // v3.37 compact
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        String text = node.getText() == null ? "" : node.getText().toString().trim();
        String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString().trim();
        AccessibilityNodeInfo.RangeInfo range = null;
        try { range = node.getRangeInfo(); } catch (Exception ignored) {}
        String clsName = node.getClassName() == null ? "" : node.getClassName().toString();
        boolean interesting = !text.isEmpty() || !desc.isEmpty()
            || node.isClickable() || node.isEditable() || node.isScrollable() || node.isCheckable()
            || range != null || clsName.contains("SeekBar");
        if (interesting && r.width() > 0 && r.height() > 0 && node.isVisibleToUser()) {
            Element e = new Element();
            e.index = elements.size();
            e.text = text; e.desc = desc;
            e.cls = node.getClassName() == null ? "" : node.getClassName().toString();
            e.viewId = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName();
            e.bounds = r;
            e.clickable = node.isClickable();
            e.editable = node.isEditable();
            e.scrollable = node.isScrollable();
            e.checkable = node.isCheckable();
            e.checked = node.isChecked();
            e.password = node.isPassword();
            e.focused = node.isFocused();
            e.enabled = node.isEnabled();
            if (range != null) {
                e.slider = true;
                e.rangeMin = range.getMin(); e.rangeMax = range.getMax();
                e.rangeCurrent = range.getCurrent();
            } else if (clsName.contains("SeekBar")) {
                e.slider = true; // range unknown; adjust uses scroll actions
            }
            e.node = AccessibilityNodeInfo.obtain(node);
            elements.add(e);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) collect(child, depth + 1);
        }
    }

    public Element elementAt(int index) {
        List<Element> copy = elements();
        return (index >= 0 && index < copy.size()) ? copy.get(index) : null;
    }

    public int elementCount() { return elements().size(); }

    public int screenWidth() { return getResources().getDisplayMetrics().widthPixels; }
    public int screenHeight() { return getResources().getDisplayMetrics().heightPixels; }

    /** v3.0 analyse-before-tap: wait until the UI tree stops changing
     *  (two identical snapshots 300ms apart) or timeout. Returns last snapshot. */
    public String waitForStableScreen(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        String prev = snapshot();
        while (System.currentTimeMillis() < end) {
            try { Thread.sleep(150); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); break; }
            String cur = snapshot();
            if (cur.hashCode() == prev.hashCode()) return cur;
            prev = cur;
        }
        return prev;
    }

    /** Re-find an element by exact label near a previous centre after a
     *  fresh snapshot (indices shift; label+bounds are the stable identity).
     *  Returns new index or -1. */
    public int findMatchingIndex(String label, int cx, int cy) {
        return findMatchingIndex(label, "", cx, cy);
    }
    /** v3.32 stale guard: resource-id match wins over label match. */
    public int findMatchingIndex(String label, String viewId, int cx, int cy) {
        if (viewId != null && !viewId.isEmpty()) {
            int bestId = -1; long bestIdDist = Long.MAX_VALUE;
            for (Element e : elements()) {
                if (!viewId.equals(e.viewId)) continue;
                long dx = e.bounds.centerX() - cx, dy = e.bounds.centerY() - cy;
                long d = dx * dx + dy * dy;
                if (d < bestIdDist) { bestIdDist = d; bestId = e.index; }
            }
            int maxD = Math.max(screenWidth(), screenHeight()) / 3;
            if (bestId >= 0 && bestIdDist <= (long) maxD * maxD) return bestId;
        }
        if (label == null || label.isEmpty()) return -1;
        int best = -1; long bestDist = Long.MAX_VALUE;
        int maxD = Math.max(screenWidth(), screenHeight()) / 3;
        for (Element e : elements()) {
            if (!label.equals(e.label())) continue;
            long dx = e.bounds.centerX() - cx, dy = e.bounds.centerY() - cy;
            long d = dx * dx + dy * dy;
            if (d < bestDist) { bestDist = d; best = e.index; }
        }
        // v3.25: a far-away same-label element is a different target.
        if (best >= 0 && bestDist > (long) maxD * maxD) return -1;
        return best;
    }

    /** Result of a vision screenshot: base64 JPEG + sizes for coordinate
     *  scaling (image is downscaled; model must answer in SCREEN pixels). */
    public static class Shot {
        public String base64; public int imgW, imgH, screenW, screenH;
    }

    /**
     * Screenshot via AccessibilityService.takeScreenshot (API 30+,
     * canTakeScreenshot in config). Used ONLY when the agent is stuck
     * (empty tree / repeated failures) for Gemini vision grounding (v2.6).
     * Returns null on API<30, secure window, or failure. Worker thread only.
     */
    /** @param marks the EXACT element list the prompt text was built
     *  from (v3.13): badges are drawn from this captured list, never
     *  from a later re-snapshot, so badge N == prompt element [N]. */
    public Shot takeScreenshotJpeg(List<Element> marks) {
        if (Build.VERSION.SDK_INT < 30) return null;
        final List<Element> markList = marks == null
            ? new ArrayList<>() : new ArrayList<>(marks);
        final CountDownLatch latch = new CountDownLatch(1);
        final Shot[] out = {null};
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, Executors.newSingleThreadExecutor(),
                new TakeScreenshotCallback() {
                    @Override public void onSuccess(ScreenshotResult result) {
                        try {
                            HardwareBuffer hb = result.getHardwareBuffer();
                            Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                            if (bmp != null) {
                                Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, true);
                                bmp.recycle();
                                if (copy != null) {
                                    Shot shot = new Shot();
                                    shot.screenW = copy.getWidth();
                                    shot.screenH = copy.getHeight();
                                    int maxW = 1024; // v3.25 smaller = faster vision
                                    Bitmap scaled = copy;
                                    if (copy.getWidth() > maxW) {
                                        int h = Math.max(1, copy.getHeight() * maxW / copy.getWidth());
                                        scaled = Bitmap.createScaledBitmap(copy, maxW, h, true);
                                    }
                                    drawMarks(scaled, shot.screenW, shot.screenH, markList);
                                    shot.imgW = scaled.getWidth();
                                    shot.imgH = scaled.getHeight();
                                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 72, bos);
                                    shot.base64 = Base64.encodeToString(
                                        bos.toByteArray(), Base64.NO_WRAP);
                                    if (scaled != copy) scaled.recycle();
                                    copy.recycle();
                                    out[0] = shot;
                                }
                            }
                            hb.close();
                        } catch (Exception ignored) {
                        } finally { latch.countDown(); }
                    }
                    @Override public void onFailure(int errorCode) { latch.countDown(); }
                });
        } catch (Exception e) {
            return null;
        }
        try { latch.await(4, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return out[0];
    }

    /** v3.0 set-of-marks/grid calibration: draw a labelled grid over the
     *  screenshot. Labels are SCREEN-pixel coordinates, so the model can
     *  read exact tap coordinates off the nearest grid intersection
     *  instead of estimating (canvas/game/top-area targets). */
    private static void drawGrid(Bitmap bmp, int screenW, int screenH) {
        try {
            Bitmap mutable = bmp.isMutable() ? bmp
                : bmp.copy(Bitmap.Config.ARGB_8888, true);
            if (mutable == null) return;
            // drawGrid receives scaled bitmap; if copy was needed caller still
            // encodes original — so only draw when mutable in place. Scaled
            // bitmaps from createScaledBitmap are mutable; full-size copy too.
            Canvas c = new Canvas(mutable);
            Paint line = new Paint();
            line.setColor(Color.argb(140, 255, 0, 128));
            line.setStrokeWidth(Math.max(1f, bmp.getWidth() / 540f));
            Paint text = new Paint();
            text.setColor(Color.argb(235, 255, 255, 0));
            text.setTextSize(Math.max(11f, bmp.getWidth() / 60f));
            text.setFakeBoldText(true);
            Paint shadow = new Paint(text);
            shadow.setColor(Color.argb(200, 0, 0, 0));
            boolean landscape = screenW > screenH;
            int cols = landscape ? 10 : 5, rows = landscape ? 5 : 10;
            for (int i = 0; i <= cols; i++) {
                float x = bmp.getWidth() * i / (float) cols;
                c.drawLine(x, 0, x, bmp.getHeight(), line);
                String lab = String.valueOf(screenW * i / cols);
                c.drawText(lab, Math.min(x + 3, bmp.getWidth() - text.measureText(lab) - 2),
                    text.getTextSize() + 2, shadow);
                c.drawText(lab, Math.min(x + 2, bmp.getWidth() - text.measureText(lab) - 3),
                    text.getTextSize() + 1, text);
            }
            for (int i = 0; i <= rows; i++) {
                float y = bmp.getHeight() * i / (float) rows;
                c.drawLine(0, y, bmp.getWidth(), y, line);
                String lab = String.valueOf(screenH * i / rows);
                float ty = Math.max(text.getTextSize(), y - 3);
                c.drawText(lab, 4, ty + 1, shadow);
                c.drawText(lab, 3, ty, text);
            }
        } catch (Exception ignored) {}
    }

    /** v3.12 set-of-marks: red numbered badge at each clickable/editable
     *  element centre; badge number == [index] in the text list, so the
     *  model grounds visually then clicks by index (exact bounds).
     *  v3.13: draws ONLY from the captured prompt list passed in. */
    private void drawMarks(Bitmap bmp, int screenW, int screenH,
                           List<Element> marks) {
        try {
            if (!bmp.isMutable()) return;
            Canvas c = new Canvas(bmp);
            float sx = bmp.getWidth() / (float) Math.max(1, screenW);
            float sy = bmp.getHeight() / (float) Math.max(1, screenH);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(Color.argb(235, 220, 30, 40));
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE); ring.setColor(Color.WHITE);
            ring.setStrokeWidth(Math.max(1.5f, bmp.getWidth() / 500f));
            Paint tx = new Paint(Paint.ANTI_ALIAS_FLAG);
            tx.setColor(Color.WHITE); tx.setFakeBoldText(true);
            tx.setTextAlign(Paint.Align.CENTER);
            float r = Math.max(11f, bmp.getWidth() / 46f);
            tx.setTextSize(r * 1.05f);
            int drawn = 0;
            for (Element e : marks) {
                if (drawn >= 70) break;
                if (!(e.clickable || e.editable || e.checkable)) continue;
                if (e.password) continue;
                float x = e.bounds.centerX() * sx, y = e.bounds.centerY() * sy;
                if (x < 0 || y < 0 || x > bmp.getWidth() || y > bmp.getHeight()) continue;
                c.drawCircle(x, y, r, bg);
                c.drawCircle(x, y, r, ring);
                String num = String.valueOf(e.index);
                tx.setTextSize(r * (num.length() >= 3 ? 0.72f : 1.05f));
                c.drawText(num, x, y + tx.getTextSize() * 0.36f, tx);
                drawn++;
            }
        } catch (Exception ignored) {}
    }

    public boolean hasPasswordField() {
        for (Element e : elements()) if (e.password) return true;
        return false;
    }

    // ---------- actions ----------

    public boolean clickIndex(int index) {
        return !"failed".equals(clickIndexDetailed(index, false));
    }

    /**
     * Click with method reporting so the caller can verify the screen really
     * changed and fall back: returns "node" (ACTION_CLICK accepted — note:
     * some apps, Chrome web content included, accept it but do nothing),
     * "gesture" (dispatchGesture tap at the element bounds centre), or
     * "failed". forceGesture skips the node action entirely.
     */
    public String clickIndexDetailed(int index, boolean forceGesture) {
        return clickIndexDetailed(index, forceGesture, false);
    }
    /** nodeOnly (accessibility-only tasks): ACTION_CLICK only, never a
     *  coordinate gesture fallback. Slider elements are never centre-
     *  clicked (that jumps the value to the middle) — use adjust. */
    public String clickIndexDetailed(int index, boolean forceGesture, boolean nodeOnly) {
        Element e = elementAt(index);
        if (e == null) return "failed";
        if (e.slider) return "slider";
        if (nodeOnly) {
            AccessibilityNodeInfo fresh = findFresh(e);
            if (fresh != null && tryClickNode(fresh)) return "node";
            return tryClickNode(e.node) ? "node" : "failed";
        }
        if (!forceGesture) {
            // The snapshot node may be stale by the time the LLM replied:
            // re-find a fresh node with the same label near the same place.
            AccessibilityNodeInfo fresh = findFresh(e);
            if (fresh != null && tryClickNode(fresh)) return "node";
            if (tryClickNode(e.node)) return "node";
        }
        // Gesture at the FRESH bounds centre (re-read node), never stale.
        AccessibilityNodeInfo fresh2 = findFresh(e);
        Rect b = e.bounds;
        if (fresh2 != null) { Rect r = new Rect(); fresh2.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) b = r; }
        return tap(b.centerX(), b.centerY(), 50) ? "gesture" : "failed";
    }

    public String longClickIndexDetailed(int index, boolean forceGesture) {
        return longClickIndexDetailed(index, forceGesture, false);
    }
    public String longClickIndexDetailed(int index, boolean forceGesture, boolean nodeOnly) {
        Element e = elementAt(index);
        if (e == null) return "failed";
        if (nodeOnly) {
            AccessibilityNodeInfo cur = e.node;
            for (int i = 0; i < 6 && cur != null; i++) {
                if (cur.isLongClickable()
                        && cur.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "node";
                cur = cur.getParent();
            }
            return "failed";
        }
        if (!forceGesture) {
            AccessibilityNodeInfo cur = e.node;
            for (int i = 0; i < 6 && cur != null; i++) {
                if (cur.isLongClickable()
                        && cur.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "node";
                cur = cur.getParent();
            }
        }
        AccessibilityNodeInfo fresh2 = findFresh(e);
        Rect b = e.bounds;
        if (fresh2 != null) { Rect r = new Rect(); fresh2.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) b = r; }
        return tap(b.centerX(), b.centerY(), 650) ? "gesture" : "failed";
    }

    private boolean tryClickNode(AccessibilityNodeInfo start) {
        AccessibilityNodeInfo cur = start;
        for (int i = 0; i < 6 && cur != null; i++) {
            boolean hasClick = cur.isClickable();
            if (!hasClick) {
                for (AccessibilityNodeInfo.AccessibilityAction a : cur.getActionList())
                    if (a.getId() == AccessibilityNodeInfo.ACTION_CLICK) { hasClick = true; break; }
            }
            if (hasClick && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            cur = cur.getParent();
        }
        return false;
    }

    /** Fresh node matching the snapshot element's label + approximate centre. */
    private AccessibilityNodeInfo findFresh(Element e) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        return findFresh(root, e, 0);
    }
    private AccessibilityNodeInfo findFresh(AccessibilityNodeInfo node, Element e, int depth) {
        if (node == null || depth > 40) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        String text = node.getText() == null ? "" : node.getText().toString().trim();
        String desc = node.getContentDescription() == null ? ""
            : node.getContentDescription().toString().trim();
        String vid = node.getViewIdResourceName() == null ? ""
            : node.getViewIdResourceName();
        boolean labelMatch = (!e.viewId.isEmpty() && e.viewId.equals(vid))
            || (!e.text.isEmpty() && e.text.equals(text))
            || (!e.desc.isEmpty() && e.desc.equals(desc));
        if (labelMatch && Math.abs(r.centerX() - e.bounds.centerX()) < 60
                && Math.abs(r.centerY() - e.bounds.centerY()) < 60)
            return AccessibilityNodeInfo.obtain(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo hit = findFresh(node.getChild(i), e, depth + 1);
            if (hit != null) return hit;
        }
        return null;
    }

    /** v3.34: move a slider exactly one level via accessibility.
     *  Discrete ranges (font size steps etc.) use ACTION_SET_PROGRESS
     *  current +/- 1; continuous ranges use the node's own scroll
     *  increment, falling back to 1/20 of the range. Returns a result
     *  string, or "FAILED ..." (incl. already at min/max). */
    public String adjustIndex(int index, int direction) {
        Element e = elementAt(index);
        if (e == null) return "FAILED adjust: no element [" + index + "]";
        AccessibilityNodeInfo node = findFresh(e);
        if (node == null) node = e.node;
        if (node == null) return "FAILED adjust: element node is gone";
        AccessibilityNodeInfo.RangeInfo ri = null;
        try { ri = node.getRangeInfo(); } catch (Exception ignored) {}
        if (ri == null && e.slider) {
            // Range unknown (custom SeekBar): native increment only.
            int act = direction > 0 ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            return node.performAction(act)
                ? "adjusted slider [" + index + "] one level via accessibility scroll"
                : "FAILED adjust: slider exposes no range/scroll action";
        }
        if (ri == null) return "FAILED adjust: element [" + index + "] is not a slider";
        float min = ri.getMin(), max = ri.getMax(), cur = ri.getCurrent();
        boolean discrete = (max - min) <= 30 && cur == Math.round(cur)
            && min == Math.round(min) && max == Math.round(max);
        float step = discrete ? 1f : Math.max((max - min) / 20f, 0.01f);
        float target = Math.max(min, Math.min(max, cur + direction * step));
        if (target == cur)
            return "FAILED adjust: slider already at " + (direction > 0 ? "maximum" : "minimum")
                + " (" + Element.fmtNum(cur) + " of " + Element.fmtNum(min)
                + ".." + Element.fmtNum(max) + ") — do not adjust again";
        if (discrete) {
            Bundle args = new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target);
            if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args))
                return "adjusted slider [" + index + "] exactly one level: "
                    + Element.fmtNum(cur) + " -> " + Element.fmtNum(target)
                    + " (range " + Element.fmtNum(min) + ".." + Element.fmtNum(max)
                    + ") via accessibility set-progress";
        }
        int act = direction > 0 ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        if (node.performAction(act))
            return "adjusted slider [" + index + "] one level from "
                + Element.fmtNum(cur) + " via accessibility scroll (range "
                + Element.fmtNum(min) + ".." + Element.fmtNum(max) + ")";
        Bundle args = new Bundle();
        args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target);
        if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args))
            return "adjusted slider [" + index + "] " + Element.fmtNum(cur)
                + " -> " + Element.fmtNum(target) + " via accessibility set-progress";
        return "FAILED adjust: slider rejected set-progress and scroll actions";
    }

    public boolean longClickIndex(int index) {
        return !"failed".equals(longClickIndexDetailed(index, false));
    }

    /** Editable target for index (or focused/first editable). Null if none/password. */
    private Element editableTarget(int index) {
        Element target = null;
        if (index >= 0) target = elementAt(index);
        if (target == null || !target.editable) {
            for (Element e : elements()) if (e.editable && e.focused) { target = e; break; }
        }
        if (target == null) {
            for (Element e : elements()) if (e.editable) { target = e; break; }
        }
        return (target == null || target.password) ? null : target;
    }

    private boolean setNodeText(AccessibilityNodeInfo n, String text) {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    /** Set text into element {@code index} (or focused editable if index < 0).
     *  Refuses password fields — hard rule, no override. */
    public boolean typeText(int index, String text) {
        Element target = editableTarget(index);
        if (target == null) return false;
        AccessibilityNodeInfo n = target.node;
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        return setNodeText(n, text);
    }

    /**
     * Type like a keyboard (v2.4): focus the field, optionally clear it,
     * then grow the text character by character with small pauses so the
     * app's search suggestions / text watchers fire as with real key
     * presses (plain ACTION_SET_TEXT once — copy-paste style — sometimes
     * leaves YouTube/Chrome search boxes un-submittable). Falls back to a
     * single set-text if incremental typing is rejected.
     */
    public boolean typeKeyboard(int index, String text, boolean clearFirst) {
        Element target = editableTarget(index);
        if (target == null || text == null) return false;
        AccessibilityNodeInfo n = target.node;
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        String base = "";
        if (clearFirst) {
            setNodeText(n, "");
        } else {
            CharSequence cur = n.getText();
            // Hint text masquerades as text in some apps; only keep short real content.
            if (cur != null && cur.length() > 0 && cur.length() < 200
                    && !cur.toString().equals(target.desc)) base = cur.toString();
        }
        boolean ok = true;
        StringBuilder growing = new StringBuilder(base);
        for (int i = 0; i < text.length(); i++) {
            growing.append(text.charAt(i));
            if (!setNodeText(n, growing.toString())) { ok = false; break; }
            try { Thread.sleep(text.length() > 60 ? 8 : 30); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        if (!ok) ok = setNodeText(n, base + text);
        // Move cursor to end so IME action submits the full query.
        Bundle sel = new Bundle();
        int end = (base + text).length();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, end);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
        return ok;
    }

    /** Clear an editable field (index, or focused/first editable). */
    public boolean clearText(int index) {
        Element target = editableTarget(index);
        if (target == null) return false;
        target.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        return setNodeText(target.node, "");
    }

    /** Bounds of the on-screen keyboard window, or null if not visible. */
    public Rect imeWindowBounds() {
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    Rect r = new Rect();
                    w.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0) return r;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Press the keyboard's action key (search/go/done/send/next/enter) —
     * the key the agent cannot see in the element list (v2.4; YouTube
     * search typed "Alfaz" but could never submit). Primary path:
     * ACTION_IME_ENTER on the focused editable node (API 30+). Fallback:
     * gesture tap on the keyboard window's bottom-right action-key area.
     * Returns "ime", "gesture", or "failed".
     */
    public String imeAction(int index, String kind) { return imeAction(index, kind, false); }
    public String imeAction(int index, String kind, boolean nodeOnly) {
        Element target = editableTarget(index);
        if (target != null) {
            AccessibilityNodeInfo n = target.node;
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (Build.VERSION.SDK_INT >= 30) {
                int imeId = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId();
                // Try the node, then walk up: some apps expose it on a parent.
                AccessibilityNodeInfo cur = n;
                for (int i = 0; i < 4 && cur != null; i++) {
                    for (AccessibilityNodeInfo.AccessibilityAction a : cur.getActionList()) {
                        if (a.getId() == imeId && cur.performAction(imeId)) return "ime";
                    }
                    // Some nodes accept it without advertising it.
                    if (i == 0 && cur.performAction(imeId)) return "ime";
                    cur = cur.getParent();
                }
            }
        }
        if (nodeOnly) return "failed"; // no coordinate tap on the keyboard
        Rect ime = imeWindowBounds();
        if (ime != null) {
            // Gboard/MIUI keyboards: search/enter key sits bottom-right,
            // roughly the last key of the bottom row.
            float x = ime.right - ime.width() * 0.065f;
            float y = ime.bottom - ime.height() * 0.075f;
            if (tap(x, y, 50)) return "gesture";
        }
        return "failed";
    }

    public boolean isPasswordTarget(int index) {
        Element e = elementAt(index);
        if (e != null) return e.password;
        for (Element x : elements()) if (x.editable && x.focused) return x.password;
        return false;
    }

    /** Gesture tap that WAITS for completion (dispatchGesture alone only
     *  says "accepted" — the tap may still be cancelled, e.g. by an overlay). */
    public boolean tap(float x, float y, long durationMs) {
        // Clamp inside the real display (no inset guessing: top-area
        // targets keep their exact y, only off-screen coords are pulled in).
        x = Math.max(1, Math.min(screenWidth() - 1, x));
        y = Math.max(1, Math.min(screenHeight() - 1, y));
        Path p = new Path(); p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, durationMs)).build();
        return dispatchAndWait(g);
    }

    public boolean swipe(float x1, float y1, float x2, float y2, long durationMs) {
        Path p = new Path(); p.moveTo(x1, y1); p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, durationMs)).build();
        return dispatchAndWait(g);
    }

    private boolean dispatchAndWait(GestureDescription g) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] completed = {false};
        boolean accepted = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gd) {
                completed[0] = true; latch.countDown();
            }
            @Override public void onCancelled(GestureDescription gd) { latch.countDown(); }
        }, new Handler(Looper.getMainLooper()));
        if (!accepted) return false;
        try { latch.await(2, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return completed[0];
    }

    /** Normalise a CONTENT direction: where the user wants to GO in the
     *  content. "down" = see content below, "up" = content above. */
    public static String normalizeContentDirection(String direction) {
        String d = direction == null ? "" : direction.trim().toLowerCase(Locale.US);
        if (d.contains("down") || d.contains("below") || d.contains("niche")
                || d.contains("forward") || d.contains("next")) return "down";
        if (d.contains("up") || d.contains("above") || d.contains("upore")
                || d.contains("backward") || d.contains("previous")) return "up";
        if (d.contains("left")) return "left";
        if (d.contains("right")) return "right";
        return "down";
    }

    // ---- v3.43 controlled scroll (Walid phone test 2026-12-24) ----
    // Problems: node ACTION_SCROLL jumps a full page (items skipped in
    // lists), LLM coordinate swipes could be diagonal (drift left/right),
    // and the 380ms gesture + cursor/verify waits felt laggy on YouTube.
    // Fix: every scroll is a straight-line gesture (constant x for
    // vertical, constant y for horizontal) centred in the largest
    // scrollable element, small by default, faster only on text-only
    // screens with (almost) nothing actionable to tap.
    public volatile String lastScrollInfo = "";

    /** Text-only screen = at most 2 actionable elements in viewport. */
    public static boolean isFastScroll(int actionableCount) {
        return actionableCount <= 2;
    }
    /** Fraction of the scrollable viewport travelled per scroll. */
    public static float scrollAmountFraction(int actionableCount, float distanceScale) {
        float base = isFastScroll(actionableCount) ? 0.68f : 0.40f;
        return Math.max(0.15f, Math.min(0.85f, base * Math.max(0.5f, distanceScale)));
    }
    public static long scrollDurationMs(int actionableCount) {
        return isFastScroll(actionableCount) ? 240 : 220;
    }
    /** Straight-line endpoints {x1,y1,x2,y2} in pixels for a CONTENT
     *  direction inside bounds (l,t,r,b). Vertical: x1==x2==centre x.
     *  Horizontal: y1==y2==centre y. No diagonal component, ever. */
    public static float[] scrollEndpoints(String contentDirection, int actionableCount,
            float distanceScale, int l, int t, int r, int b) {
        String dir = normalizeContentDirection(contentDirection);
        float cx = (l + r) / 2f, cy = (t + b) / 2f;
        float frac = scrollAmountFraction(actionableCount, distanceScale);
        float dx = (r - l) * frac / 2f, dy = (b - t) * frac / 2f;
        switch (dir) {
            case "up":    return new float[]{cx, cy - dy, cx, cy + dy};
            case "left":  return new float[]{cx - dx, cy, cx + dx, cy};
            case "right": return new float[]{cx + dx, cy, cx - dx, cy};
            default:      return new float[]{cx, cy + dy, cx, cy - dy}; // down
        }
    }
    /** Snap an arbitrary swipe to its dominant axis (straight line). */
    public static float[] straightenSwipe(float x1, float y1, float x2, float y2) {
        if (Math.abs(x2 - x1) > Math.abs(y2 - y1)) {
            float y = (y1 + y2) / 2f;
            return new float[]{x1, y, x2, y};
        }
        float x = (x1 + x2) / 2f;
        return new float[]{x, y1, x, y2};
    }
    /** Legacy fractions kept for compatibility: now the small-scroll
     *  straight geometry (40% viewport, centred). */
    public static float[] scrollGestureFractions(String contentDirection) {
        float[] e = scrollEndpoints(contentDirection, 99, 1f, 0, 0, 1000, 1000);
        return new float[]{e[0] / 1000f, e[1] / 1000f, e[2] / 1000f, e[3] / 1000f};
    }

    /** Scroll toward a CONTENT direction (down = reveal below). */
    public boolean scrollContent(String direction) { return scrollContent(direction, 1f); }

    /** distanceScale >1 = longer swipe (retry when a scroll did not move). */
    public boolean scrollContent(String direction, float distanceScale) {
        return scrollContent(direction, distanceScale, false);
    }
    /** nodeOnly kept for call-site compatibility: v3.43 still uses the
     *  controlled straight gesture (a node ACTION_SCROLL jumps a full
     *  page and skips list items); node action is only the fallback if
     *  the gesture itself is rejected. No screenshot/coordinate tap. */
    public boolean scrollContent(String direction, float distanceScale, boolean nodeOnly) {
        String dir = normalizeContentDirection(direction);
        int w = screenWidth(), h = screenHeight();
        int actionable = 0;
        Rect best = null; long bestArea = 0;
        for (Element e : elements()) {
            if (e.enabled && (e.clickable || e.checkable || e.editable)
                    && e.bounds.width() > 0 && e.bounds.height() > 0
                    && e.bounds.bottom > 0 && e.bounds.top < h)
                actionable++;
            if (e.scrollable && e.bounds.width() > w / 4 && e.bounds.height() > h / 6) {
                long area = (long) e.bounds.width() * e.bounds.height();
                if (area > bestArea) { bestArea = area; best = e.bounds; }
            }
        }
        // Centre inside the scrollable element, clamped to safe zones
        // (never top pull-to-refresh / edge-gesture strips).
        int l = best != null ? Math.max(best.left, (int) (w * 0.08f)) : (int) (w * 0.08f);
        int r = best != null ? Math.min(best.right, (int) (w * 0.92f)) : (int) (w * 0.92f);
        int t = best != null ? Math.max(best.top, (int) (h * 0.15f)) : (int) (h * 0.15f);
        int b = best != null ? Math.min(best.bottom, (int) (h * 0.90f)) : (int) (h * 0.90f);
        if (r - l < w / 5 || b - t < h / 6) { // degenerate bounds: screen
            l = (int) (w * 0.08f); r = (int) (w * 0.92f);
            t = (int) (h * 0.15f); b = (int) (h * 0.90f);
        }
        float[] e = scrollEndpoints(dir, actionable, distanceScale, l, t, r, b);
        long dur = scrollDurationMs(actionable);
        boolean fast = isFastScroll(actionable);
        lastScrollInfo = "scroll " + dir + " " + (fast
                ? "fast (text only, " + actionable + " actionable)"
                : "small (options visible, " + actionable + " actionable)")
            + ", straight " + Math.round(scrollAmountFraction(actionable, distanceScale) * 100)
            + "% viewport, " + dur + "ms";
        long t0 = System.currentTimeMillis();
        boolean ok = swipe(e[0], e[1], e[2], e[3], dur);
        if (!ok) { // gesture rejected: node action as last resort
            for (Element el : elements()) {
                if (!el.scrollable) continue;
                int action = ("down".equals(dir) || "right".equals(dir))
                    ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                if (el.node.performAction(action)) { ok = true; break; }
            }
            if (ok) lastScrollInfo += " (node fallback)";
        }
        lastScrollInfo += ", took " + (System.currentTimeMillis() - t0) + "ms";
        return ok;
    }

    public boolean scrollDown() { return scrollContent("down"); }
    public boolean scrollUp() { return scrollContent("up"); }
    public boolean scrollLeft() { return scrollContent("left"); }
    public boolean scrollRight() { return scrollContent("right"); }

    /** Legacy name kept: now CONTENT direction, same as scrollContent. */
    public boolean scroll(String direction) { return scrollContent(direction); }

    /** Explicit FINGER swipe direction (swipe action / saved flows):
     *  finger up reveals content below, finger down reveals content above
     *  (starts mid-screen, avoiding pull-to-refresh). */
    public boolean swipeFinger(String direction) {
        String d = direction == null ? "up" : direction.trim().toLowerCase(Locale.US);
        if (d.contains("down")) return scrollContent("up");
        if (d.contains("left")) return scrollContent("right");
        if (d.contains("right")) return scrollContent("left");
        return scrollContent("down"); // finger up
    }

    public boolean global(int action) { return performGlobalAction(action); }

    /** Open by exact package name, or by visible app label (fuzzy contains). */
    public String openApp(String query) {
        if (query == null || query.trim().isEmpty()) return null;
        query = query.trim();
        PackageManager pm = getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(query);
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
            return query;
        }
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        String q = query.toLowerCase(Locale.US);
        ResolveInfo best = null; int bestScore = -1;
        for (ResolveInfo ri : apps) {
            String label = ri.loadLabel(pm).toString();
            String l = label.toLowerCase(Locale.US);
            int score = -1;
            if (l.equals(q)) score = 100;
            else if (l.startsWith(q)) score = 80;
            else if (l.contains(q)) score = 60;
            else if (ri.activityInfo.packageName.toLowerCase(Locale.US).contains(q.replace(" ", ""))) score = 40;
            if (score > bestScore) { bestScore = score; best = ri; }
        }
        if (best == null) return null;
        String pkg = best.activityInfo.packageName;
        Intent i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) return null;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        return pkg + " (" + best.loadLabel(pm) + ")";
    }

    /** Human list of launchable apps, capped, to help the LLM pick names. */
    public String launchableApps(int cap) {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        StringBuilder s = new StringBuilder();
        int n = 0;
        for (ResolveInfo ri : apps) {
            if ((ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && ri.activityInfo.packageName.startsWith("com.android.")) continue;
            if (n++ >= cap) break;
            s.append(ri.loadLabel(pm)).append("=").append(ri.activityInfo.packageName).append("; ");
        }
        return s.toString();
    }
}
