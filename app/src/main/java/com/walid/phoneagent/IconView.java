package com.walid.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Crisp stroke vector icons (Lucide-style), drawn on canvas — no emoji, no assets. */
public class IconView extends View {
    public static final int HOME = 0, TASKS = 1, FLOWS = 2, AGENTS = 3, SETTINGS = 4,
        MIC = 5, SEND = 6, EDIT = 7, TRASH = 8, RERUN = 9, PLUS = 10, CHEVRON_DOWN = 11,
        CHEVRON_UP = 12, PLAY = 13, PAUSE = 14, STOP = 15, CLOCK = 16, WIFI = 17,
        MESSAGE = 18, GRID = 19, SEARCH = 20, CHECK = 21, X = 22, MENU = 23,
        ACTIVITY = 24, ZAP = 25, KEY = 26, EYE = 27, EYE_OFF = 28, ARROW_UP = 29,
        PERSON = 41, CHIP = 42, LOCK = 43, SHIZUKU = 44, BOX = 45, DATABASE = 46,
        INFO = 47, GEAR = 48, GITHUB = 49, INSTAGRAM = 50, TIKTOK = 51,
        ARROW_DOWN = 30, TYPE = 31, HAND = 32, WAIT = 33, BACK = 34, SWIPE = 35,
        SHIELD = 36, SPARKLE = 37, LIST = 38, GAUGE = 39, HISTORY = 40;

    private final int icon;
    private int color;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    public IconView(Context c, int icon, int color, float sizeDp) {
        super(c);
        this.icon = icon;
        this.color = color;
        int s = Ui.dp(c, sizeDp);
        setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }
    public void setColor(int c) { color = c; invalidate(); }
    @Override protected void onMeasure(int w, int h) {
        int s = getLayoutParams() != null && getLayoutParams().width > 0
            ? getLayoutParams().width : Ui.dp(getContext(), 22);
        setMeasuredDimension(s, s);
    }
    // coordinates in a 24x24 grid
    private float X(float v) { return v / 24f * getWidth(); }
    private float Y(float v) { return v / 24f * getHeight(); }
    private void line(Canvas c, float x1, float y1, float x2, float y2) {
        c.drawLine(X(x1), Y(y1), X(x2), Y(y2), p);
    }
    private void path(Canvas c, float... pts) {
        Path path = new Path();
        path.moveTo(X(pts[0]), Y(pts[1]));
        for (int i = 2; i < pts.length; i += 2) path.lineTo(X(pts[i]), Y(pts[i + 1]));
        c.drawPath(path, p);
    }
    private void rrect(Canvas c, float l, float t, float r, float b, float rad) {
        c.drawRoundRect(new RectF(X(l), Y(t), X(r), Y(b)), X(rad), Y(rad), p);
    }
    private void circle(Canvas c, float cx, float cy, float r) { c.drawCircle(X(cx), Y(cy), X(r), p); }
    private void dot(Canvas c, float cx, float cy, float r) {
        Paint.Style old = p.getStyle(); p.setStyle(Paint.Style.FILL);
        c.drawCircle(X(cx), Y(cy), X(r), p); p.setStyle(old);
    }
    private void arc(Canvas c, float l, float t, float r, float b, float start, float sweep) {
        c.drawArc(new RectF(X(l), Y(t), X(r), Y(b)), start, sweep, false, p);
    }

    @Override protected void onDraw(Canvas c) {
        p.setColor(color);
        p.setStrokeWidth(Math.max(1.4f, getWidth() / 24f * 1.9f));
        switch (icon) {
            case HOME:
                path(c, 4, 11, 12, 4, 20, 11);
                path(c, 6, 9.5f, 6, 20, 18, 20, 18, 9.5f);
                path(c, 10, 20, 10, 14.5f, 14, 14.5f, 14, 20);
                break;
            case TASKS:
                rrect(c, 4, 4, 20, 20, 4);
                path(c, 8.5f, 12.5f, 11, 15, 15.5f, 9.5f);
                break;
            case FLOWS:
                rrect(c, 3, 3, 10, 10, 2.5f);
                rrect(c, 14, 14, 21, 21, 2.5f);
                path(c, 6.5f, 10, 6.5f, 17.5f, 14, 17.5f);
                break;
            case AGENTS: // bot
                rrect(c, 4.5f, 9, 19.5f, 20, 3.5f);
                line(c, 12, 9, 12, 5.5f); dot(c, 12, 4.2f, 1.1f);
                dot(c, 9, 13.5f, 1.15f); dot(c, 15, 13.5f, 1.15f);
                line(c, 9.5f, 17, 14.5f, 17);
                line(c, 2.8f, 13, 4.5f, 13); line(c, 19.5f, 13, 21.2f, 13);
                break;
            case SETTINGS: // sliders
                line(c, 5, 7, 19, 7); circle(c, 15, 7, 2.4f);
                line(c, 5, 12, 19, 12); circle(c, 9, 12, 2.4f);
                line(c, 5, 17, 19, 17); circle(c, 16, 17, 2.4f);
                break;
            case MIC:
                rrect(c, 9, 3, 15, 14, 3);
                arc(c, 5.5f, 8, 18.5f, 19, 15, 150);
                line(c, 12, 18.5f, 12, 21.5f);
                break;
            case SEND:
                path(c, 20.5f, 3.5f, 10.8f, 13.2f);
                path(c, 20.5f, 3.5f, 14.2f, 20.5f, 10.8f, 13.2f, 3.5f, 9.8f, 20.5f, 3.5f);
                break;
            case EDIT:
                path(c, 14.5f, 4.5f, 19.5f, 9.5f, 9, 20, 4, 20, 4, 15, 14.5f, 4.5f);
                line(c, 12.8f, 6.2f, 17.8f, 11.2f);
                break;
            case TRASH:
                line(c, 4, 6.5f, 20, 6.5f);
                path(c, 6, 6.5f, 7, 20, 17, 20, 18, 6.5f);
                path(c, 9.5f, 6.5f, 9.5f, 4, 14.5f, 4, 14.5f, 6.5f);
                line(c, 10, 10.5f, 10, 16.5f); line(c, 14, 10.5f, 14, 16.5f);
                break;
            case RERUN:
                arc(c, 4.5f, 4.5f, 19.5f, 19.5f, -60, 300);
                path(c, 19.8f, 3.8f, 19.2f, 8.6f, 14.8f, 7.2f);
                break;
            case PLUS:
                line(c, 12, 5, 12, 19); line(c, 5, 12, 19, 12);
                break;
            case CHEVRON_DOWN: path(c, 6, 9.5f, 12, 15.5f, 18, 9.5f); break;
            case CHEVRON_UP: path(c, 6, 14.5f, 12, 8.5f, 18, 14.5f); break;
            case PLAY: path(c, 7, 4.5f, 19, 12, 7, 19.5f, 7, 4.5f); break;
            case PAUSE: line(c, 8.5f, 5, 8.5f, 19); line(c, 15.5f, 5, 15.5f, 19); break;
            case STOP: rrect(c, 6, 6, 18, 18, 2.5f); break;
            case CLOCK:
                circle(c, 12, 12, 8.5f);
                path(c, 12, 7.5f, 12, 12, 15.5f, 14);
                break;
            case WIFI:
                arc(c, 3.5f, 5.5f, 20.5f, 17, 205, 130);
                arc(c, 6.5f, 9, 17.5f, 18, 205, 130);
                dot(c, 12, 18.2f, 1.3f);
                break;
            case MESSAGE:
                path(c, 4, 5, 20, 5, 20, 16, 12, 16, 6.5f, 20, 6.5f, 16, 4, 16, 4, 5);
                break;
            case GRID:
                rrect(c, 4, 4, 10.5f, 10.5f, 2); rrect(c, 13.5f, 4, 20, 10.5f, 2);
                rrect(c, 4, 13.5f, 10.5f, 20, 2); rrect(c, 13.5f, 13.5f, 20, 20, 2);
                break;
            case SEARCH:
                circle(c, 11, 11, 6.5f);
                line(c, 15.8f, 15.8f, 20.5f, 20.5f);
                break;
            case CHECK: path(c, 5, 12.5f, 10, 17.5f, 19, 7); break;
            case X: line(c, 6, 6, 18, 18); line(c, 18, 6, 6, 18); break;
            case MENU:
                line(c, 4, 7, 20, 7); line(c, 4, 12, 20, 12); line(c, 4, 17, 20, 17);
                break;
            case ACTIVITY:
                path(c, 3, 12, 8, 12, 10.5f, 5.5f, 13.5f, 18.5f, 16, 12, 21, 12);
                break;
            case ZAP:
                path(c, 13, 2.5f, 5, 13.5f, 11, 13.5f, 9.5f, 21.5f, 19, 10, 12.5f, 10, 13, 2.5f);
                break;
            case KEY:
                circle(c, 8, 15.5f, 4.5f);
                path(c, 11.2f, 12.3f, 20, 3.5f);
                line(c, 16.5f, 7, 19.5f, 10); line(c, 13.8f, 9.7f, 16.3f, 12.2f);
                break;
            case EYE:
                path(c, 2.5f, 12, 7, 6.5f, 12, 6.5f, 17, 6.5f, 21.5f, 12, 17, 17.5f, 12, 17.5f, 7, 17.5f, 2.5f, 12);
                circle(c, 12, 12, 3.2f);
                break;
            case EYE_OFF:
                path(c, 4, 4, 20, 20);
                arc(c, 3, 6, 21, 18, 200, 140);
                arc(c, 3, 6, 21, 18, 20, 140);
                break;
            case ARROW_UP: path(c, 12, 19, 12, 5); path(c, 6, 10.5f, 12, 4.8f, 18, 10.5f); break;
            case ARROW_DOWN: path(c, 12, 5, 12, 19); path(c, 6, 13.5f, 12, 19.2f, 18, 13.5f); break;
            case TYPE:
                path(c, 5, 6, 19, 6); line(c, 12, 6, 12, 19);
                line(c, 8.5f, 19, 15.5f, 19);
                break;
            case HAND: // pointer tap
                circle(c, 12, 8, 3.4f);
                path(c, 12, 11.4f, 12, 20.5f);
                arc(c, 6.5f, 2.5f, 17.5f, 13.5f, 200, 140);
                break;
            case WAIT:
                circle(c, 12, 12, 8.5f);
                path(c, 12, 8, 12, 12.5f, 14.8f, 14.2f);
                break;
            case BACK:
                path(c, 9, 6, 4.5f, 10.5f, 9, 15);
                path(c, 4.5f, 10.5f, 14, 10.5f, 19.5f, 13.5f, 19.5f, 19.5f);
                break;
            case SWIPE:
                path(c, 12, 3.5f, 12, 20.5f);
                path(c, 7, 8, 12, 3.2f, 17, 8);
                path(c, 7, 16, 12, 20.8f, 17, 16);
                break;
            case SHIELD:
                path(c, 12, 3, 19, 5.5f, 19, 11, 16.5f, 17.5f, 12, 21, 7.5f, 17.5f, 5, 11, 5, 5.5f, 12, 3);
                path(c, 9, 11.8f, 11.2f, 14, 15.2f, 9.8f);
                break;
            case SPARKLE:
                path(c, 12, 3.5f, 13.8f, 10.2f, 20.5f, 12, 13.8f, 13.8f, 12, 20.5f, 10.2f, 13.8f, 3.5f, 12, 10.2f, 10.2f, 12, 3.5f);
                break;
            case LIST:
                line(c, 9, 6, 20, 6); line(c, 9, 12, 20, 12); line(c, 9, 18, 20, 18);
                dot(c, 5, 6, 1.2f); dot(c, 5, 12, 1.2f); dot(c, 5, 18, 1.2f);
                break;
            case GAUGE:
                arc(c, 3.5f, 5, 20.5f, 19.5f, 180, 180);
                path(c, 12, 15.5f, 16, 9.5f);
                dot(c, 12, 15.5f, 1.2f);
                break;
            case HISTORY:
                arc(c, 4.5f, 5, 19.5f, 19.5f, 130, 290);
                path(c, 4.2f, 4.2f, 4.6f, 9.2f, 9.4f, 8);
                path(c, 12, 8.5f, 12, 12.3f, 15, 14);
                break;
            case PERSON:
                circle(c, 12, 8, 3.6f);
                arc(c, 5, 13.5f, 19, 24, 180, 180);
                break;
            case CHIP:
                rrect(c, 7, 7, 17, 17, 2);
                rrect(c, 10.2f, 10.2f, 13.8f, 13.8f, 1);
                line(c, 9.5f, 7, 9.5f, 4); line(c, 14.5f, 7, 14.5f, 4);
                line(c, 9.5f, 20, 9.5f, 17); line(c, 14.5f, 20, 14.5f, 17);
                line(c, 7, 9.5f, 4, 9.5f); line(c, 7, 14.5f, 4, 14.5f);
                line(c, 20, 9.5f, 17, 9.5f); line(c, 20, 14.5f, 17, 14.5f);
                break;
            case LOCK:
                rrect(c, 5.5f, 10.5f, 18.5f, 20.5f, 2.5f);
                arc(c, 8, 4, 16, 14, 180, 180);
                dot(c, 12, 15.2f, 1.4f);
                break;
            case SHIZUKU: // abstract B/W Shizuku-like droplet mark
                path(c, 12, 3, 18.5f, 10.5f, 18.5f, 15, 15.5f, 19.5f, 12, 21, 8.5f, 19.5f, 5.5f, 15, 5.5f, 10.5f, 12, 3);
                circle(c, 12, 13.5f, 3.2f);
                dot(c, 12, 13.5f, 1.1f);
                break;
            case BOX:
                path(c, 12, 3.5f, 20, 7.5f, 20, 16.5f, 12, 20.5f, 4, 16.5f, 4, 7.5f, 12, 3.5f);
                path(c, 4, 7.5f, 12, 11.5f, 20, 7.5f);
                line(c, 12, 11.5f, 12, 20.5f);
                break;
            case DATABASE:
                arc(c, 5, 3.5f, 19, 9.5f, 0, 360);
                path(c, 5, 6.5f, 5, 17.5f, 19, 17.5f, 19, 6.5f);
                arc(c, 5, 11.5f, 19, 17.5f, 0, 180);
                arc(c, 5, 14.5f, 19, 20.5f, 0, 180);
                break;
            case INFO:
                circle(c, 12, 12, 8.5f);
                dot(c, 12, 8, 1.3f);
                line(c, 12, 11.5f, 12, 16.5f);
                break;
            case GEAR:
                circle(c, 12, 12, 3.2f);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    line(c, (float)(12 + 5.6 * Math.cos(a)), (float)(12 + 5.6 * Math.sin(a)),
                            (float)(12 + 8.2 * Math.cos(a)), (float)(12 + 8.2 * Math.sin(a)));
                }
                break;

            case GITHUB: // cat head: ears, face, eyes
                path(c, 6, 9, 5, 4.5f, 9.5f, 6.5f);
                path(c, 18, 9, 19, 4.5f, 14.5f, 6.5f);
                arc(c, 4.5f, 5.5f, 19.5f, 20.5f, 0, 360);
                dot(c, 9.3f, 12.5f, 1.05f); dot(c, 14.7f, 12.5f, 1.05f);
                path(c, 9.5f, 20.5f, 9.5f, 17.5f, 14.5f, 17.5f, 14.5f, 20.5f);
                break;
            case INSTAGRAM:
                rrect(c, 3.5f, 3.5f, 20.5f, 20.5f, 5.5f);
                circle(c, 12, 12, 4.2f);
                dot(c, 17.4f, 6.6f, 1.15f);
                break;
            case TIKTOK: // musical note
                path(c, 14.5f, 4, 14.5f, 15.5f);
                path(c, 14.5f, 4, 19.5f, 5.5f, 19.5f, 9);
                arc(c, 7, 12, 14.5f, 20, 0, 360);
                break;
            default: circle(c, 12, 12, 7); break;
        }
    }
}
