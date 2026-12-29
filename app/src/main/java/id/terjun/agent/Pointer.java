package id.terjun.agent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;
import android.view.animation.PathInterpolator;

import java.util.ArrayList;
import java.util.List;

/** Lapisan tembus sentuh di atas layar: kursor XC27 dan penanda panduan. Hanya dipakai dari thread utama. */
final class Pointer extends View {
    static final class Mark {
        final String shape, text; final RectF box;
        Mark(String shape, String text, RectF box) { this.shape = shape; this.text = text; this.box = box; }
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final int[] at = new int[2];
    private final float dp;
    private List<Mark> marks = new ArrayList<>();
    private float x = -1, y = -1, ring = 1, glow = 1;
    private ValueAnimator move, pulse, breathe;
    private boolean cursor = true;
    /** Cahaya di tepi layar, atau null bila dimatikan. */
    private Light light;
    private float corner;

    Pointer(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        corner = 30 * dp;
        tp.setTextSize(15 * dp);
        tp.setTypeface(c.getResources().getFont(R.font.inter_semibold));
        // Panah kursor, ujungnya di titik (0,0)
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 21 * dp);
        arrow.lineTo(5.4f * dp, 16.2f * dp);
        arrow.lineTo(9.2f * dp, 24.4f * dp);
        arrow.lineTo(13 * dp, 22.6f * dp);
        arrow.lineTo(9.3f * dp, 14.6f * dp);
        arrow.lineTo(16.2f * dp, 14.2f * dp);
        arrow.close();
    }

    void light(Light.Mood mood) { light = new Light(this, 24 * dp, mood); }

    /** Disembunyikan seketika untuk screenshot, lalu menyala lagi perlahan supaya tidak berkedip. */
    void veil(float alpha) {
        if (alpha > 0 && getAlpha() == 0 && light != null) light.rekindle();
        setAlpha(alpha);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (light != null) light.start();
    }
    @Override protected void onDetachedFromWindow() {
        if (light != null) light.stop();
        super.onDetachedFromWindow();
    }
    @Override public android.view.WindowInsets onApplyWindowInsets(android.view.WindowInsets in) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.view.RoundedCorner k = in.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT);
            if (k != null) corner = k.getRadius();
        }
        return super.onApplyWindowInsets(in);
    }

    void cursor(boolean on) { cursor = on; invalidate(); }

    void moveTo(float tx, float ty, long ms) {
        if (move != null) move.cancel();
        if (x < 0 || ms <= 0) {
            if (x < 0 && ms > 0) { x = getWidth() / 2f; y = getHeight() * .6f; }
            else { x = tx; y = ty; invalidate(); return; }
        }
        float fx = x, fy = y;
        move = ValueAnimator.ofFloat(0, 1).setDuration(ms);
        move.setInterpolator(new PathInterpolator(.3f, 0f, .1f, 1f));
        move.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            x = fx + (tx - fx) * t;
            y = fy + (ty - fy) * t;
            invalidate();
        });
        move.start();
    }

    void press() {
        if (pulse != null) pulse.cancel();
        pulse = ValueAnimator.ofFloat(0, 1).setDuration(320);
        pulse.addUpdateListener(a -> { ring = (float) a.getAnimatedValue(); invalidate(); });
        pulse.start();
    }

    void show(List<Mark> list) {
        marks = list;
        if (breathe != null) { breathe.cancel(); breathe = null; }
        glow = 1;
        if (!list.isEmpty()) {
            breathe = ValueAnimator.ofFloat(1f, .45f).setDuration(700);
            breathe.setRepeatMode(ValueAnimator.REVERSE);
            breathe.setRepeatCount(5); // menarik perhatian sebentar, lalu diam
            breathe.addUpdateListener(a -> { glow = (float) a.getAnimatedValue(); invalidate(); });
            breathe.start();
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        if (light != null) light.draw(c, getWidth(), getHeight(), corner);
        getLocationOnScreen(at);
        c.translate(-at[0], -at[1]);
        for (int i = 0; i < marks.size(); i++) drawMark(c, marks.get(i), marks.size() > 1 ? i + 1 : 0);
        if (!cursor || x < 0) return;
        if (ring < 1) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * dp);
            p.setColor(Glass.ACCENT);
            p.setAlpha(Math.round(255 * (1 - ring)));
            c.drawCircle(x, y, (6 + 26 * ring) * dp, p);
        }
        c.save();
        c.translate(x, y);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Glass.ACCENT);
        p.setShadowLayer(5 * dp, 0, 2 * dp, 0x66000000);
        c.drawPath(arrow, p);
        p.clearShadowLayer();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(2 * dp);
        p.setColor(Color.WHITE);
        c.drawPath(arrow, p);
        c.restore();
    }

    private void drawMark(Canvas c, Mark m, int number) {
        RectF b = new RectF(m.box);
        b.inset(-6 * dp, -6 * dp);
        float r = 14 * dp;
        if (m.shape.equals("highlight")) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Glass.ACCENT);
            p.setAlpha(Math.round(70 * glow));
            c.drawRoundRect(b, r, r, p);
        }
        p.setStyle(Paint.Style.STROKE);
        // Garis putih di bawah garis merah, supaya terlihat di latar apa pun.
        for (int pass = 0; pass < 2; pass++) {
            p.setColor(pass == 0 ? Color.WHITE : Glass.ACCENT);
            p.setStrokeWidth((pass == 0 ? 6 : 3.4f) * dp);
            p.setAlpha(pass == 0 ? 200 : Math.round(255 * Math.max(.6f, glow)));
            if (m.shape.equals("circle")) {
                float need = Math.max(b.width(), 44 * dp) / 2 * 1.12f, tall = Math.max(b.height(), 44 * dp) / 2 * 1.2f;
                c.drawOval(b.centerX() - need, b.centerY() - tall, b.centerX() + need, b.centerY() + tall, p);
            } else c.drawRoundRect(b, r, r, p);
        }
        String s = (number > 0 ? number + ". " : "") + m.text;
        if (s.trim().isEmpty()) return;
        // Kotak panduan: di bawah penanda, atau di atasnya bila tidak muat.
        int max = Math.round(Math.min(getWidth() - 48 * dp, 280 * dp));
        if (max <= 0) return;
        tp.setColor(Color.WHITE);
        StaticLayout t = StaticLayout.Builder.obtain(s, 0, s.length(), tp, Math.min(max, (int) Math.ceil(tp.measureText(s)) + 1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(4).build();
        float w = t.getWidth() + 24 * dp, h = t.getHeight() + 16 * dp, gap = 14 * dp;
        float left = Math.max(12 * dp, Math.min(getWidth() - w - 12 * dp, b.centerX() - w / 2));
        float top = b.bottom + gap + h < getHeight() - 24 * dp ? b.bottom + gap : Math.max(24 * dp, b.top - gap - h);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xF01C1C20);
        c.drawRoundRect(left, top, left + w, top + h, 16 * dp, 16 * dp, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f * dp);
        p.setColor(0x80FFFFFF);
        c.drawRoundRect(left, top, left + w, top + h, 16 * dp, 16 * dp, p);
        c.save();
        c.translate(left + 12 * dp, top + 8 * dp);
        t.draw(c);
        c.restore();
    }
}
