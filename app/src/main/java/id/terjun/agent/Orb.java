package id.terjun.agent;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

/** Naga XC27 di dalam bola kaca. Cahayanya bernapas pelan; ditekan untuk mulai bicara. */
final class Orb extends FrameLayout {
    private final View halo;
    private ObjectAnimator breath;

    Orb(Context c, boolean night, int ballPx) {
        super(c);
        halo = new Halo(c, night, ballPx);
        addView(halo, new LayoutParams(-1, -1));
        addView(new Ball(c), new LayoutParams(ballPx, ballPx, android.view.Gravity.CENTER));
        setClipChildren(false);
    }

    @Override public void onVisibilityAggregated(boolean seen) {
        super.onVisibilityAggregated(seen);
        if (breath != null) { breath.cancel(); breath = null; }
        halo.setAlpha(.85f);
        if (!seen || !ValueAnimator.areAnimatorsEnabled()) return; // hormati setelan HP yang mematikan animasi
        breath = ObjectAnimator.ofPropertyValuesHolder(halo, PropertyValuesHolder.ofFloat(View.ALPHA, .6f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_X, .96f, 1.05f), PropertyValuesHolder.ofFloat(View.SCALE_Y, .96f, 1.05f));
        breath.setDuration(2600);
        breath.setRepeatCount(ValueAnimator.INFINITE);
        breath.setRepeatMode(ValueAnimator.REVERSE);
        breath.setInterpolator(new PathInterpolator(.45f, 0f, .55f, 1f));
        breath.start();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) press(.95f);
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) press(1f);
        return super.onTouchEvent(e);
    }
    private void press(float to) { getChildAt(1).animate().scaleX(to).scaleY(to).setDuration(140); }

    private static final class Halo extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean night;
        private final int ball;
        Halo(Context c, boolean night, int ball) { super(c); this.night = night; this.ball = ball; }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            float r = Math.min(w, h) / 2f, edge = Math.min(.9f, ball / 2f / Math.max(1f, r));
            int strong = night ? 0x8CE8352B : 0x61E8352B, weak = night ? 0x29E8352B : 0x1FE8352B;
            p.setShader(new RadialGradient(w / 2f, h / 2f, Math.max(1f, r), new int[]{strong, strong, weak, 0x00E8352B},
                    new float[]{0f, edge * .94f, edge + (1 - edge) * .5f, 1f}, Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas c) { c.drawRect(0, 0, getWidth(), getHeight(), p); }
    }

    private static final class Ball extends View {
        private final Bitmap logo;
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG), art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
                shade = new Paint(Paint.ANTI_ALIAS_FLAG), warm = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        Ball(Context c) {
            super(c);
            logo = BitmapFactory.decodeResource(getResources(), R.drawable.logo);
            base.setColor(0xFF0C0C0F);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.5f * getResources().getDisplayMetrics().density);
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            if (w == 0 || h == 0 || logo == null) return;
            float r = w / 2f, size = w * .89f;
            BitmapShader s = new BitmapShader(logo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setScale(size / logo.getWidth(), size / logo.getHeight());
            m.postTranslate((w - size) / 2, (h - size) / 2);
            s.setLocalMatrix(m);
            art.setShader(s);
            // Tepi gambar larut ke dalam bola, jadi tidak terlihat seperti stiker bundar.
            shade.setShader(new RadialGradient(r, r, r, new int[]{0x000C0C0F, 0x000C0C0F, 0xFF0C0C0F}, new float[]{0f, .60f, .88f}, Shader.TileMode.CLAMP));
            warm.setShader(new RadialGradient(r, h * 1.18f, r * 1.1f, new int[]{0x73E8352B, 0x00E8352B}, null, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, 0, 0, h, new int[]{0xB3FFFFFF, 0x33FFFFFF, 0x59FF7A70}, new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(Canvas c) {
            float r = getWidth() / 2f, in = rim.getStrokeWidth() / 2;
            c.drawCircle(r, r, r - in, base);
            if (logo == null) return;
            c.drawCircle(r, r, r * .885f, art);
            c.drawCircle(r, r, r - in, shade);
            c.drawCircle(r, r, r - in, warm);
            c.drawCircle(r, r, r - in, rim);
        }
    }
}
