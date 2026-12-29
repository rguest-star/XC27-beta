package id.terjun.agent;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/** Dua cahaya merah yang berlari mengelilingi tepi sebuah bidang. Dipakai di tepi layar dan di bar. */
final class Light {
    /** Seberapa terang saat ini, 0 sampai 1. Makin terang, makin cepat berputar, tetapi selalu tenang. */
    interface Mood { float now(); }

    static final String GLOW = "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float depth;\n"
            + "uniform float turn;\n"
            + "uniform float level;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 h = size * 0.5;\n"
            + "  float2 c = p - h;\n"
            + "  float2 q = abs(c) - h + radius;\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float t = clamp(1.0 + d / depth, 0.0, 1.0);\n"
            + "  float a = fract(2.0 * (atan(c.y / h.y, c.x / h.x) / 6.2831853 - turn) + 2.0);\n"
            + "  float run = 0.5 + 0.5 * cos(6.2831853 * a);\n"
            + "  run = run * run * run;\n"
            + "  float hot = run * run * t * t * t;\n"
            + "  float3 rgb = mix(mix(float3(0.78, 0.10, 0.10), float3(1.0, 0.33, 0.20), run), float3(1.0, 0.80, 0.70), hot * 0.6);\n"
            + "  float al = t * t * t * (0.16 + 0.74 * run) * level;\n"
            + "  return half4(half3(rgb * al), half(al));\n"
            + "}";
    private static final int[] TINT = {0xE6FF8A6B, 0x80F04A33, 0x29C71A1A, 0x29C71A1A, 0x80F04A33, 0xE6FF8A6B, 0x80F04A33, 0x29C71A1A, 0x29C71A1A, 0x80F04A33, 0xE6FF8A6B};
    private static final float[] STOP = {0f, .08f, .18f, .32f, .42f, .5f, .58f, .68f, .82f, .92f, 1f};
    private static final int LAYERS = 7;

    private final View view;
    private final Mood mood;
    private final float depth;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RectF r = new RectF();
    private Object shader; // RuntimeShader, hanya ada di Android 13+
    private Shader sweep;
    private float sweepW, sweepH, turn, level;
    private long last;
    private ValueAnimator clock;

    Light(View view, float depthPx, Mood mood) {
        this.view = view; this.mood = mood; depth = depthPx;
        if (Build.VERSION.SDK_INT >= 33) try { shader = new RuntimeShader(GLOW); } catch (RuntimeException e) { shader = null; }
    }

    void start() {
        stop();
        if (!ValueAnimator.areAnimatorsEnabled()) { level = mood.now(); view.invalidate(); return; } // cahaya diam
        last = SystemClock.uptimeMillis();
        clock = ValueAnimator.ofFloat(0, 1).setDuration(1000);
        clock.setRepeatCount(ValueAnimator.INFINITE);
        clock.addUpdateListener(a -> {
            long now = SystemClock.uptimeMillis(), dt = now - last;
            if (dt < 22) return; // sekitar 40 gambar per detik: halus, tanpa membebani HP saat AI bekerja
            last = now;
            float s = Math.min(dt, 100) / 1000f, want = mood.now();
            level += (want - level) * Math.min(1, s * 2.2f);
            turn = (turn + s * (.015f + .045f * level)) % 1f;
            if (view.getAlpha() > 0) view.invalidate();
        });
        clock.start();
    }

    void stop() { if (clock != null) { clock.cancel(); clock = null; } }

    /** Menyala lagi perlahan, misalnya setelah disembunyikan untuk screenshot. */
    void rekindle() { if (clock != null) level *= .6f; }

    float level() { return level; }

    void draw(Canvas c, float w, float h, float radius) {
        if (level < .01f || w <= 0 || h <= 0) return;
        if (Build.VERSION.SDK_INT >= 33 && shader != null && c.isHardwareAccelerated()) {
            RuntimeShader s = (RuntimeShader) shader;
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("radius", radius);
            s.setFloatUniform("depth", depth);
            s.setFloatUniform("turn", turn);
            s.setFloatUniform("level", level);
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(255);
            p.setShader(s);
            // Hanya pita di tepi yang digambar, bagian tengahnya tidak pernah disentuh.
            float b = Math.min(depth + radius * .3f, h / 2);
            c.drawRect(0, 0, w, b, p);
            c.drawRect(0, h - b, w, h, p);
            if (h > 2 * b) {
                float side = Math.min(b, w / 2);
                c.drawRect(0, b, side, h - b, p);
                c.drawRect(w - side, b, w, h - b, p);
            }
            return;
        }
        if (sweep == null || sweepW != w || sweepH != h) { sweep = new SweepGradient(0, 0, TINT, STOP); sweepW = w; sweepH = h; }
        m.setRotate(turn * 360);
        m.postScale(w / h, 1);
        m.postTranslate(w / 2, h / 2);
        sweep.setLocalMatrix(m);
        p.setShader(sweep);
        p.setStyle(Paint.Style.STROKE);
        r.set(0, 0, w, h);
        for (int i = 0; i < LAYERS; i++) {
            float k = (i + 1f) / LAYERS;
            p.setStrokeWidth(2 * depth * k);
            p.setAlpha(Math.round(level * 110 * (1 - k * .85f)));
            c.drawRoundRect(r, radius, radius, p);
        }
        p.setAlpha(255);
    }
}
