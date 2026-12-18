package com.walid.phoneagent;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.animation.ValueAnimator;
import android.view.ViewConfiguration;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v3.2 design system: pure black & white liquid glass — black page,
 * translucent white glass surfaces, white text, grey hierarchy only.
 * API kept compatible with v2.0 callers (AgentService overlay included).
 */
public class Ui {
    // palette
    public static int BG = Color.parseColor("#000000");
    public static int SURFACE = Color.parseColor("#141414");
    public static int SURFACE2 = Color.parseColor("#1F1F1F");
    public static int BORDER = Color.argb(38, 255, 255, 255);      // rgba(255,255,255,0.08)
    public static int TEXT = Color.parseColor("#FFFFFF");
    public static int MUTED = Color.parseColor("#A8A8A8");
    public static int FAINT = Color.parseColor("#737373");
    public static int ACCENT = Color.WHITE;
    public static final int VIOLET = Color.parseColor("#BDBDBD");
    public static final int DANGER = Color.parseColor("#E5E5E5");
    public static final int OK = Color.WHITE;
    public static final int WARN = Color.parseColor("#CFCFCF");
    public static boolean LIGHT = false;
    public static float FONT = 1f;
    public static float SPEED = 1f;

    public static void configure(Context c, Prefs p) {
        // v3.2: black & white always (stored theme/accent ignored).
        LIGHT = false;
        ACCENT = Color.WHITE;
        FONT = p.fontScale();
        SPEED = Math.max(0.25f, p.animSpeed());
        BG = Color.BLACK;
        SURFACE = Color.parseColor("#141414");
        SURFACE2 = Color.parseColor("#1F1F1F");
        BORDER = Color.argb(38, 255, 255, 255);
        TEXT = Color.WHITE;
        MUTED = Color.parseColor("#A8A8A8");
        FAINT = Color.parseColor("#737373");
    }
    public static long dur(long base) { return Math.max(50, Math.round(base / SPEED)); }
    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
    public static int tint(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    // ---------- surfaces ----------
    public static GradientDrawable surface(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#1C1C1C"), SURFACE});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1) / 2), BORDER);
        return g;
    }
    public static GradientDrawable surface2(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#2A2A2A"), SURFACE2});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1) / 2), BORDER);
        return g;
    }
    /** Liquid glass: translucent white fill, bright hairline edge. */
    public static GradientDrawable glass(Context c, int fillAlpha, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.argb(46, 255, 255, 255), Color.argb(18, 255, 255, 255)});
        g.setCornerRadius(dp(c, Math.min(radiusDp, 24)));
        g.setStroke(Math.max(1, dp(c, 1) / 2), Color.argb(64, 255, 255, 255));
        return g;
    }
    public static GradientDrawable accentBg(Context c) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Color.WHITE, Color.parseColor("#D9D9D9")});
        g.setCornerRadius(dp(c, 13));
        g.setStroke(Math.max(1, dp(c, 1) / 2), tint(Color.WHITE, 90));
        return g;
    }
    public static GradientDrawable accentSoft(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(52, 255, 255, 255));
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1) / 2), Color.argb(110, 255, 255, 255));
        return g;
    }
    public static int blend(int a, int b, float t) {
        return Color.rgb(
            Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
            Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
            Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }
    public static GradientDrawable pageBg() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#111111"), Color.BLACK, Color.BLACK});
    }

    // ---------- motion ----------
    /** Subtle press: quick scale-down, smooth settle (no overshoot wobble). */
    public static void pressable(View v) {
        v.setOnTouchListener((view, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(.97f).scaleY(.97f).setDuration(dur(90))
                    .setInterpolator(new DecelerateInterpolator()).start();
            } else if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(dur(220))
                    .setInterpolator(new DecelerateInterpolator(1.6f)).start();
            }
            return false;
        });
    }
    public static void enter(View v, String transition) {
        if ("none".equals(transition)) return;
        v.setAlpha(0f);
        if ("fade".equals(transition)) {
            v.animate().alpha(1f).setDuration(dur(260)).start();
        } else if ("zoom".equals(transition)) {
            v.setScaleX(.985f); v.setScaleY(.985f);
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(dur(320))
                .setInterpolator(new DecelerateInterpolator(1.8f)).start();
        } else {
            v.setTranslationY(dp(v.getContext(), 14));
            v.animate().alpha(1f).translationY(0).setDuration(dur(340))
                .setInterpolator(new DecelerateInterpolator(1.9f)).start();
        }
    }

    // ---------- type ----------
    public static TextView text(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(size * FONT); t.setTextColor(color);
        t.setLineSpacing(dp(c, 2), 1.12f);
        t.setTypeface(bold ? Typeface.create("sans-serif-medium", Typeface.BOLD)
                           : Typeface.create("sans-serif", Typeface.NORMAL));
        if (bold && size >= 20) t.setLetterSpacing(-0.015f);
        return t;
    }
    public static TextView title(Context c, String s) { return text(c, s, 26, TEXT, true); }
    public static TextView section(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.US), 11, FAINT, true);
        t.setTag("section:" + s);
        t.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(c, 2), dp(c, 14), 0, dp(c, 6));
        t.setLayoutParams(lp);
        return t;
    }
    public static TextView tabular(Context c, String s, float size, int color) {
        TextView t = text(c, s, size, color, true);
        t.setFontFeatureSettings("tnum");
        t.setLetterSpacing(-0.01f);
        return t;
    }
    public static TextView badge(Context c, String s, int color) {
        TextView t = text(c, s, 11, color, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(tint(color, LIGHT ? 30 : 36));
        g.setCornerRadius(dp(c, 999));
        g.setStroke(Math.max(1, dp(c, 1) / 2), tint(color, 80));
        t.setBackground(g);
        t.setPadding(dp(c, 9), dp(c, 3), dp(c, 9), dp(c, 3));
        return t;
    }
    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, 1) / 2));
        lp.setMargins(0, dp(c, 10), 0, dp(c, 10));
        v.setLayoutParams(lp);
        return v;
    }

    // ---------- components ----------
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(surface(c, 16));
        int p = dp(c, 16); l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 6), 0, dp(c, 6));
        l.setLayoutParams(lp);
        return l;
    }
    public static Button button(Context c, String s, boolean primary) {
        Button b = new Button(c);
        b.setText(s); b.setAllCaps(false); b.setTextSize(15 * FONT);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setTextColor(primary ? Color.BLACK : TEXT);
        b.setBackground(primary ? accentBg(c) : surface2(c, 13));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        b.setMinHeight(dp(c, 50));
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 5), 0, dp(c, 5));
        b.setLayoutParams(lp);
        pressable(b);
        return b;
    }
    public static Button chip(Context c, String s) {
        Button b = new Button(c);
        b.setText(s); b.setAllCaps(false); b.setTextSize(13.5f * FONT);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(TEXT);
        b.setBackground(surface2(c, 12));
        b.setPadding(dp(c, 13), dp(c, 7), dp(c, 13), dp(c, 7));
        b.setMinHeight(dp(c, 42));
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(c, 4), dp(c, 8), dp(c, 4));
        b.setLayoutParams(lp);
        pressable(b);
        return b;
    }
    /** Segmented-control option: selected = soft accent fill, unselected = transparent. */
    public static void styleSegment(Context c, Button b, boolean selected) {
        b.setBackground(selected ? accentBg(c) : null);
        b.setTextColor(selected ? Color.BLACK : MUTED);
        b.setTypeface(Typeface.create("sans-serif-medium", selected ? Typeface.BOLD : Typeface.NORMAL));
    }
    public static LinearLayout segmentedContainer(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setBackground(surface2(c, 12));
        l.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 4), 0, dp(c, 8));
        l.setLayoutParams(lp);
        return l;
    }
    /**
     * v3.9 liquid-glass segmented control (music-app video reference):
     * a translucent white glass bubble sits behind the selected label.
     * Tap -> bubble springs (overshoot) to that option. Press-and-drag ->
     * bubble follows the finger, stretches/morphs with movement like liquid,
     * labels darken as the bubble passes over them, and on release it snaps
     * to the nearest option with a spring settle. Selection callback fires
     * only after the settle, so a screen rebuild never cuts the animation.
     */
    public interface SegmentListener { void onSelect(int index); }

    public static class LiquidSegmented extends FrameLayout {
        private final String[] labels;
        private final TextView[] texts;
        private final View bubble;
        private final SegmentListener listener;
        private int selected;
        private float bubbleX = -1f;      // bubble left edge, px
        private float downX, lastX;
        private boolean dragging, moved;
        private ValueAnimator anim;

        public LiquidSegmented(Context c, String[] labels, int selected,
                               SegmentListener listener) {
            super(c);
            this.labels = labels;
            this.selected = Math.max(0, Math.min(selected, labels.length - 1));
            this.listener = listener;
            setBackground(glass(c, 30, 999));
            setClipChildren(false);
            setClipToPadding(false);
            bubble = new View(c);
            GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.argb(235, 255, 255, 255),
                          Color.argb(205, 255, 255, 255),
                          Color.argb(175, 235, 235, 235)});
            g.setCornerRadius(dp(c, 999));
            g.setStroke(Math.max(1, dp(c, 1) / 2), Color.argb(160, 255, 255, 255));
            bubble.setBackground(g);
            bubble.setElevation(dp(c, 6));
            addView(bubble, new LayoutParams(10, dp(c, 42)));
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            texts = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                TextView t = text(c, labels[i], 13.5f, MUTED, false);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts[i] = t;
                row.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
            }
            addView(row, new LayoutParams(-1, -1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(c, 50));
            lp.setMargins(0, dp(c, 4), 0, dp(c, 8));
            setLayoutParams(lp);
            setClickable(true);
        }

        private float slot() { return getWidth() / (float) labels.length; }
        private float targetX(int i) { return i * slot() + dp(getContext(), 4); }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int bw = Math.max(10, (int) slot() - dp(getContext(), 8));
            LayoutParams blp = (LayoutParams) bubble.getLayoutParams();
            if (blp.width != bw) {
                blp.width = bw;
                blp.gravity = Gravity.CENTER_VERTICAL;
                bubble.setLayoutParams(blp);
            }
            if (bubbleX < 0) bubbleX = targetX(selected);
            bubble.setTranslationX(bubbleX);
            paintLabels();
        }

        private void paintLabels() {
            if (getWidth() == 0) return;
            float centre = bubbleX + bubble.getWidth() / 2f;
            for (int i = 0; i < texts.length; i++) {
                float c = (i + 0.5f) * slot();
                float d = Math.min(1f, Math.abs(centre - c) / slot());
                texts[i].setTextColor(blend(Color.BLACK, MUTED, d));
                texts[i].setTypeface(Typeface.create("sans-serif-medium",
                    d < 0.5f ? Typeface.BOLD : Typeface.NORMAL));
                float s = 1f + 0.05f * (1f - d);
                texts[i].setScaleX(s); texts[i].setScaleY(s);
            }
        }

        private void springTo(int index, boolean fire) {
            if (anim != null) anim.cancel();
            float from = bubbleX, to = targetX(index);
            anim = ValueAnimator.ofFloat(from, to);
            anim.setDuration(dur(380));
            anim.setInterpolator(new OvershootInterpolator(1.15f));
            anim.addUpdateListener(a -> {
                bubbleX = (Float) a.getAnimatedValue();
                bubble.setTranslationX(bubbleX);
                float frac = a.getAnimatedFraction();
                float stretch = 1f + 0.16f * (float) Math.sin(Math.PI * Math.min(1f, frac))
                    * Math.min(1f, Math.abs(to - from) / Math.max(1f, slot()));
                bubble.setScaleX(stretch);
                bubble.setScaleY(2f - stretch > 1f ? 1f : 2f - stretch);
                paintLabels();
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    bubble.setScaleX(1f); bubble.setScaleY(1f);
                    bubbleX = to; bubble.setTranslationX(to); paintLabels();
                    if (fire && index != selected) {
                        selected = index;
                        if (listener != null) listener.onSelect(index);
                    } else selected = index;
                }
            });
            anim.start();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (getWidth() == 0) return super.onTouchEvent(e);
            int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (anim != null) anim.cancel();
                    downX = lastX = e.getX(); dragging = true; moved = false;
                    bubble.animate().scaleY(1.10f).setDuration(dur(140)).start();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) return true;
                    float dx = e.getX() - downX;
                    if (Math.abs(dx) > slop) {
                        moved = true;
                        if (getParent() != null)
                            getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (moved) {
                        float want = e.getX() - bubble.getWidth() / 2f;
                        float min = dp(getContext(), 4);
                        float max = getWidth() - bubble.getWidth() - dp(getContext(), 4);
                        // soft rubber-band past the ends, like liquid glass
                        if (want < min) want = min + (want - min) * 0.35f;
                        if (want > max) want = max + (want - max) * 0.35f;
                        float vel = e.getX() - lastX;
                        bubbleX = want;
                        bubble.setTranslationX(bubbleX);
                        float stretch = 1f + Math.min(0.28f, Math.abs(vel) / dp(getContext(), 90));
                        bubble.setScaleX(stretch);
                        bubble.setScaleY(1.10f - (stretch - 1f) * 0.45f);
                        paintLabels();
                    }
                    lastX = e.getX();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    if (getParent() != null)
                        getParent().requestDisallowInterceptTouchEvent(false);
                    int index;
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        index = selected; // parent took over (vertical scroll)
                    } else if (moved) {
                        float centre = bubbleX + bubble.getWidth() / 2f;
                        index = Math.max(0, Math.min(labels.length - 1,
                            (int) (centre / slot())));
                    } else {
                        index = Math.max(0, Math.min(labels.length - 1,
                            (int) (e.getX() / slot())));
                    }
                    bubble.animate().cancel();
                    springTo(index, e.getActionMasked() == MotionEvent.ACTION_UP);
                    performClick();
                    return true;
            }
            return super.onTouchEvent(e);
        }
        @Override public boolean performClick() { super.performClick(); return true; }
        public int selectedIndex() { return selected; }
        public void setSelected(int index, boolean animate) {
            index = Math.max(0, Math.min(index, labels.length - 1));
            if (animate && getWidth() > 0) springTo(index, false);
            else { selected = index; bubbleX = getWidth() > 0 ? targetX(index) : -1f;
                   bubble.setTranslationX(Math.max(0, bubbleX)); paintLabels(); }
        }
    }

    public static EditText input(Context c, String hint, String value, boolean password, int minLines) {
        EditText e = new EditText(c);
        e.setHint(hint); e.setText(value);
        e.setHintTextColor(FAINT);
        e.setTextColor(TEXT); e.setTextSize(15 * FONT);
        e.setBackground(surface2(c, 12));
        int p = dp(c, 14);
        e.setPadding(p, dp(c, 12), p, dp(c, 12));
        e.setMinLines(minLines);
        e.setGravity(minLines > 1 ? Gravity.TOP : Gravity.CENTER_VERTICAL);
        if (password) e.setInputType(0x00000081);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 5), 0, dp(c, 8));
        e.setLayoutParams(lp);
        return e;
    }
    public static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(c, hDp)));
        return v;
    }
}
