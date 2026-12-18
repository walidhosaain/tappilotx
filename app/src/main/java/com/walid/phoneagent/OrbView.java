package com.walid.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.View;

/** Animated glowing liquid-glass orb (canvas, accent-coloured). */
public class OrbView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float phase = 0f;
    private boolean running = true;
    // Voice states (v2.2): 0 idle, 1 listening, 2 thinking, 3 speaking.
    private int voiceState = 0;
    private float level = 0f; // mic RMS, decays
    private int fixedSizeDp = 148;
    /** Fixed square size (overlay orb uses 44dp so it stays perfectly round). */
    public void setFixedSizeDp(int dp) { fixedSizeDp = dp; requestLayout(); }
    public void setVoiceState(int s) { voiceState = s; invalidate(); }
    public void setLevel(float rms) {
        level = Math.max(level * 0.7f, Math.min(1f, Math.max(0f, rms) / 10f));
    }

    public OrbView(Context c) { super(c); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); running = true; invalidate(); }
    @Override protected void onDetachedFromWindow() { running = false; super.onDetachedFromWindow(); }
    @Override protected void onMeasure(int w, int h) {
        // Always square: respect exact specs, otherwise fixed size. The old
        // version forced 148dp even inside a 62dp overlay row, so the ball
        // was clipped vertically and looked oval (v2.5 fix).
        int fixed = Ui.dp(getContext(), fixedSizeDp);
        int mw = MeasureSpec.getMode(w) == MeasureSpec.EXACTLY
            ? MeasureSpec.getSize(w) : fixed;
        int mh = MeasureSpec.getMode(h) == MeasureSpec.EXACTLY
            ? MeasureSpec.getSize(h) : fixed;
        int s = Math.min(mw, mh);
        setMeasuredDimension(s, s);
    }
    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        level *= 0.92f;
        float amp = voiceState == 1 ? level * 0.16f
            : voiceState == 3 ? 0.05f + 0.05f * (float) Math.abs(Math.sin(phase * 2.2f))
            : 0f;
        float breathe = 1f + 0.035f * (float) Math.sin(phase) + amp;
        float r = Math.min(cx, cy) * (fixedSizeDp <= 60 ? 0.78f : 0.72f) * breathe;
        int accent = voiceState == 1 ? Color.WHITE
            : voiceState == 2 ? Color.parseColor("#BDBDBD") : Color.parseColor("#8A8A8A");
        // expanding rings while listening / speaking
        if (voiceState == 1 || voiceState == 3) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            for (int i = 0; i < 2; i++) {
                float f = ((phase * 0.55f) + i * 0.5f) % 1f;
                paint.setStrokeWidth(Ui.dp(getContext(), 2));
                paint.setColor(Color.argb((int) (110 * (1f - f)),
                    Color.red(accent), Color.green(accent), Color.blue(accent)));
                canvas.drawCircle(cx, cy, r * (1.08f + f * 0.38f), paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }
        // outer glow
        paint.setShader(new RadialGradient(cx, cy, r * 1.55f,
            new int[]{Color.argb(72, Color.red(accent), Color.green(accent), Color.blue(accent)),
                      Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent)),
                      Color.TRANSPARENT},
            new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 1.55f, paint);
        // swirling liquid body
        float rot = phase * 40f;
        canvas.save(); canvas.rotate(rot, cx, cy);
        paint.setShader(new SweepGradient(cx, cy,
            new int[]{Color.BLACK, accent, Color.WHITE,
                      Color.parseColor("#5A5A5A"), Color.parseColor("#171717"), accent, Color.BLACK},
            null));
        canvas.drawCircle(cx, cy, r, paint);
        canvas.restore();
        // inner depth + glass highlight
        paint.setShader(new RadialGradient(cx - r * .35f, cy - r * .4f, r * 1.25f,
            new int[]{Color.argb(120, 255, 255, 255), Color.argb(40, 255, 255, 255), Color.argb(90, 0, 0, 0)},
            new float[]{0f, .35f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 2));
        paint.setColor(Color.argb(200, 255, 255, 255));
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -150 + (float)Math.sin(phase) * 18, 105, false, paint);
        paint.setStyle(Paint.Style.FILL);
        phase += (voiceState == 2 ? 0.075f : 0.028f) * Ui.SPEED;
        if (running) postInvalidateDelayed(33);
    }
}
