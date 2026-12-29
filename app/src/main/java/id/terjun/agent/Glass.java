package id.terjun.agent;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;

/** Tampilan XC27: latar lembut, dan kaca cair yang membiaskan isi layar di belakangnya. */
final class Glass {
    static final int ACCENT = 0xFFE8352B, GREEN = 0xFF30C255, RED = 0xFFE5342B;
    private Glass() {}

    static boolean night(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
    static int ink(boolean night) { return night ? Color.WHITE : 0xFF111114; }
    static int soft(boolean night) { return night ? 0xFFA1A1AA : 0xFF66666E; }

    /** Aksen untuk tulisan; lebih terang di mode gelap supaya terbaca. */
    static int link(boolean night) { return night ? 0xFFFF6257 : 0xFFD42A21; }

    /** Latar warna lembut; juga memotret isi halaman dalam ukuran kecil untuk dibiaskan kaca. */
    static final class Sky extends Drawable {
        // x, y, jari-jari relatif terhadap lebar layar, warna siang, warna malam
        private static final float[][] AT = {{.0f, .02f, .8f}, {.5f, .25f, 1.0f}, {.0f, .72f, .95f}, {.95f, .98f, 1.0f}};
        private static final int[] DAY = {0xDCDFE8, 0xFFD3CD, 0xE6E8EF, 0xFFDAD2}, NIGHT = {0x26282F, 0x5A1713, 0x1B1D23, 0x47120F};
        static final int DOWN = 6;
        final boolean night;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Bitmap[] shots = new Bitmap[2];
        private Bitmap base;
        private int turn;
        Bitmap small;

        Sky(Context c) { night = Glass.night(c); }

        @Override protected void onBoundsChange(android.graphics.Rect b) {
            if (b.isEmpty()) return;
            int w = Math.max(1, b.width() / DOWN), h = Math.max(1, b.height() / DOWN);
            base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(base);
            c.drawColor(night ? 0xFF08080B : 0xFFF3F4F8);
            for (int i = 0; i < AT.length; i++) {
                int rgb = night ? NIGHT[i] : DAY[i];
                paint.setShader(new RadialGradient(AT[i][0] * w, AT[i][1] * h, AT[i][2] * w,
                        new int[]{rgb | (night ? 0xB0 : 0xD0) << 24, rgb | 0x58 << 24, rgb}, new float[]{0f, .5f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, paint);
            }
            paint.setShader(null);
            shots[0] = shots[1] = null;
            small = base;
        }

        /** Potret kecil halaman, supaya tulisan yang lewat di balik kaca ikut terlihat membias. */
        void capture(View page) {
            if (base == null || page.getWidth() == 0) return;
            turn = 1 - turn;
            if (shots[turn] == null) shots[turn] = Bitmap.createBitmap(base.getWidth(), base.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(shots[turn]);
            c.drawBitmap(base, 0, 0, null);
            c.scale(1f / DOWN, 1f / DOWN);
            c.translate(page.getLeft() - page.getScrollX(), page.getTop() - page.getScrollY());
            page.draw(c);
            small = shots[turn];
        }

        @Override public void draw(Canvas c) { if (base != null) c.drawBitmap(base, null, getBounds(), paint); }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    // Pembiasan di tepi panel: makin dekat tepi, langit makin digeser, seperti lensa cembung.
    // Warna dipecah sedikit di tepi, seperti cahaya yang lewat kaca tebal; garis terang mengikuti arah cahaya dari kiri atas.
    static final String LENS = "uniform shader bg;\n"
            + "uniform float2 size;\n"
            + "uniform float2 origin;\n"
            + "uniform float radius;\n"
            + "uniform float edge;\n"
            + "uniform float dp;\n"
            + "uniform float4 tint;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 h = size * 0.5;\n"
            + "  float2 c = p - h;\n"
            + "  float2 q = abs(c) - h + radius;\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float t = clamp(1.0 + d / edge, 0.0, 1.0);\n"
            + "  float2 n = float2(0.0, 1.0);\n"
            + "  if (q.x > 0.0 && q.y > 0.0) { n = normalize(q); } else if (q.x > q.y) { n = float2(1.0, 0.0); }\n"
            + "  n = n * sign(c);\n"
            + "  float face = dot(n, float2(-0.55, -0.835));\n"
            + "  float line = smoothstep(-1.5 * dp, -0.5 * dp, d);\n"
            + "  float bend = (1.0 - sqrt(max(0.0, 1.0 - t * t))) * edge * 2.1;\n"
            + "  float2 o = p + origin;\n"
            + "  float s = dp * mix(9.5, 3.0, t);\n"
            + "  float2 at = o - n * bend;\n"
            + "  float3 b = float3(bg.eval(at).rgb) * 2.0;\n"
            + "  for (int i = 0; i < 8; i++) {\n"
            + "    float g = float(i) * 0.7853982;\n"
            + "    float2 k = float2(cos(g), sin(g));\n"
            + "    b += float3(bg.eval(at + k * s).rgb) + float3(bg.eval(at + k.yx * s * 0.5 + k * dp).rgb) * 1.5;\n"
            + "  }\n"
            + "  b /= 22.0;\n"
            + "  float2 split = n * t * t * 2.2 * dp;\n"
            + "  b.r += (float(bg.eval(at + split).r) - float(bg.eval(at).r)) * 0.35 * t;\n"
            + "  b.b += (float(bg.eval(at - split).b) - float(bg.eval(at).b)) * 0.35 * t;\n"
            + "  float lum = dot(b, float3(0.30, 0.59, 0.11));\n"
            + "  if (tint.a < 0.2) { b /= 1.0 + 4.0 * max(0.0, lum - 0.16) * (1.0 - t); }\n"
            + "  b = mix(float3(dot(b, float3(0.30, 0.59, 0.11))), b, 1.4);\n"
            + "  float3 rgb = mix(b, tint.rgb, tint.a * (1.0 - 0.65 * t * t));\n"
            + "  rgb *= 1.0 - 0.10 * t * t * t * max(0.0, -face);\n"
            + "  rgb += t * t * t * (0.05 + 0.15 * max(0.0, face));\n"
            + "  float rim = pow(abs(face), 2.5);\n"
            + "  rgb += line * (0.10 + 0.62 * rim * (face > 0.0 ? 1.0 : 0.6));\n"
            + "  return half4(half3(clamp(rgb, float3(0.0), float3(1.0))), 1.0);\n"
            + "}\n";

    // Kaca untuk jendela di atas aplikasi lain: bening di tepi, lebih pekat di tengah supaya tulisan tetap terbaca.
    static final String SHELL = "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float edge;\n"
            + "uniform float dp;\n"
            + "uniform float4 tint;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 h = size * 0.5;\n"
            + "  float2 c = p - h;\n"
            + "  float2 q = abs(c) - h + radius;\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float t = clamp(1.0 + d / edge, 0.0, 1.0);\n"
            + "  float2 n = float2(0.0, 1.0);\n"
            + "  if (q.x > 0.0 && q.y > 0.0) { n = normalize(q); } else if (q.x > q.y) { n = float2(1.0, 0.0); }\n"
            + "  n = n * sign(c);\n"
            + "  float face = dot(n, float2(-0.55, -0.835));\n"
            + "  float line = smoothstep(-1.5 * dp, -0.5 * dp, d);\n"
            + "  float y = p.y / size.y;\n"
            + "  float al = tint.a * (1.0 - 0.30 * t * t);\n"
            + "  float3 rgb = tint.rgb * (1.12 - 0.24 * y);\n"
            + "  float shine = t * t * t * (0.05 + 0.17 * max(0.0, face)) + 0.05 * (1.0 - smoothstep(0.0, 0.5, y));\n"
            + "  shine += line * (0.13 + 0.66 * pow(abs(face), 2.5) * (face > 0.0 ? 1.0 : 0.6));\n"
            + "  rgb = min(rgb * al + float3(shine), float3(1.0));\n"
            + "  return half4(half3(rgb), half(min(1.0, max(al + shine * 0.6, max(rgb.r, max(rgb.g, rgb.b))))));\n"
            + "}\n";

    static final class Panel extends Drawable {
        private final View view;
        private final Sky sky;
        private final float radius, dp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), veil = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final int[] at = new int[2];
        private Bitmap source;
        private BitmapShader image;
        private Object lens; // RuntimeShader, hanya ada di Android 13+

        Panel(View view, Sky sky, float radius) {
            this.view = view; this.sky = sky; this.radius = radius;
            dp = view.getResources().getDisplayMetrics().density;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1.2f * dp);
            veil.setColor(sky.night ? 0x21FFFFFF : 0x80FFFFFF);
            if (Build.VERSION.SDK_INT >= 33) {
                try { lens = new RuntimeShader(LENS); } catch (RuntimeException e) { lens = null; }
            }
        }

        @Override protected void onBoundsChange(android.graphics.Rect b) {
            rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    sky.night ? new int[]{0x99FFFFFF, 0x1FFFFFFF, 0x4DFFFFFF} : new int[]{0xFFFFFFFF, 0x4DFFFFFF, 0xCCFFFFFF},
                    new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override public void draw(Canvas c) {
            r.set(getBounds());
            float rad = Math.min(radius, Math.min(r.width(), r.height()) / 2);
            if (sky.small == null || rad <= 0) return;
            if (source != sky.small) {
                source = sky.small;
                image = new BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            view.getLocationInWindow(at);
            Matrix m = new Matrix();
            m.setScale(Sky.DOWN, Sky.DOWN);
            if (Build.VERSION.SDK_INT >= 33 && lens != null && c.isHardwareAccelerated()) {
                image.setLocalMatrix(m);
                RuntimeShader s = (RuntimeShader) lens;
                s.setInputShader("bg", image);
                s.setFloatUniform("size", r.width(), r.height());
                s.setFloatUniform("origin", at[0], at[1]);
                s.setFloatUniform("radius", rad);
                s.setFloatUniform("edge", Math.min(rad, 22 * dp));
                s.setFloatUniform("dp", dp);
                s.setFloatUniform("tint", 1f, 1f, 1f, sky.night ? .09f : .46f);
                fill.setShader(s);
                c.drawRoundRect(r, rad, rad, fill);
                return; // garis tepinya sudah termasuk di shader
            }
            m.postTranslate(-at[0], -at[1]);
            image.setLocalMatrix(m);
            fill.setShader(image);
            c.drawRoundRect(r, rad, rad, fill);
            c.drawRoundRect(r, rad, rad, veil);
            float in = rim.getStrokeWidth() / 2;
            r.inset(in, in);
            c.drawRoundRect(r, rad - in, rad - in, rim);
        }

        @Override public void getOutline(Outline o) { o.setRoundRect(getBounds(), Math.min(radius, getBounds().height() / 2f)); }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Kaca untuk jendela di atas aplikasi lain, yang latarnya tidak bisa kita baca. */
    static Drawable frost(boolean night, float radiusPx, float dp) { return new Shell(night, radiusPx, dp); }

    private static final class Shell extends Drawable {
        private final boolean night;
        private final float radius, dp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final GradientDrawable plain;
        private Object glass; // RuntimeShader, hanya ada di Android 13+

        Shell(boolean night, float radius, float dp) {
            this.night = night; this.radius = radius; this.dp = dp;
            plain = new GradientDrawable(GradientDrawable.Orientation.TL_BR, night ? new int[]{0xE63A3A3E, 0xDB1C1C1F} : new int[]{0xF2FFFFFF, 0xE0F0F1F6});
            plain.setCornerRadius(radius);
            plain.setStroke(Math.max(1, Math.round(1.2f * dp)), night ? 0x66FFFFFF : 0xFFFFFFFF);
            if (Build.VERSION.SDK_INT >= 33) try { glass = new RuntimeShader(SHELL); } catch (RuntimeException e) { glass = null; }
        }

        @Override protected void onBoundsChange(android.graphics.Rect b) { plain.setBounds(b); }

        @Override public void draw(Canvas c) {
            r.set(getBounds());
            float rad = Math.min(radius, Math.min(r.width(), r.height()) / 2);
            if (rad <= 0) return;
            if (Build.VERSION.SDK_INT < 33 || glass == null || !c.isHardwareAccelerated()) { plain.draw(c); return; }
            RuntimeShader s = (RuntimeShader) glass;
            s.setFloatUniform("size", r.width(), r.height());
            s.setFloatUniform("radius", rad);
            s.setFloatUniform("edge", Math.min(rad, 16 * dp));
            s.setFloatUniform("dp", dp);
            if (night) s.setFloatUniform("tint", .135f, .135f, .15f, .84f);
            else s.setFloatUniform("tint", .95f, .955f, .97f, .86f);
            fill.setShader(s);
            c.save();
            c.translate(r.left, r.top);
            c.drawRoundRect(0, 0, r.width(), r.height(), rad, rad, fill);
            c.restore();
        }

        @Override public void getOutline(Outline o) { o.setRoundRect(getBounds(), Math.min(radius, getBounds().height() / 2f)); }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Menciut saat ditekan lalu membal kembali, seperti tetesan cair. */
    static void springy(View v) {
        android.animation.StateListAnimator a = new android.animation.StateListAnimator();
        a.addState(new int[]{android.R.attr.state_pressed}, scale(v, .92f, 110, new android.view.animation.DecelerateInterpolator()));
        a.addState(new int[]{}, scale(v, 1f, 380, new android.view.animation.OvershootInterpolator(3f)));
        v.setStateListAnimator(a);
    }
    private static android.animation.Animator scale(View v, float to, long ms, android.animation.TimeInterpolator how) {
        android.animation.ObjectAnimator o = android.animation.ObjectAnimator.ofPropertyValuesHolder(v,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, to), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, to));
        o.setDuration(ms);
        o.setInterpolator(how);
        return o;
    }

    static GradientDrawable solid(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** Riak saat disentuh, dengan sudut yang sama seperti tombolnya. */
    static void pressable(View v, float radiusPx, boolean night) {
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(night ? 0x26FFFFFF : 0x14000000), null, solid(Color.WHITE, radiusPx)));
    }
}
