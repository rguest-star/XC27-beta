package id.terjun.agent;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Papan sasaran untuk Tes klik: mencatat di mana sentuhan benar-benar mendarat. */
@SuppressLint("ViewConstructor")
final class Aim extends View {
    // x, y relatif terhadap layar, lalu jari-jari dalam dp: ukuran tombol yang lazim
    private static final float[][] AT = {{.13f, .16f, 22}, {.50f, .11f, 14}, {.87f, .18f, 18}, {.28f, .38f, 12}, {.74f, .47f, 24}, {.10f, .66f, 14}, {.56f, .73f, 18}, {.90f, .90f, 12}};
    static final int COUNT = AT.length;
    /** Sentuhan terakhir di layar, atau null. */
    volatile float[] touched;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    Aim(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.WHITE);
        setClickable(true);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
    }

    /** Pusat dan jari-jari sasaran dalam piksel layar. */
    float[][] targets() {
        int[] o = new int[2];
        getLocationOnScreen(o);
        float[][] t = new float[COUNT][];
        for (int i = 0; i < COUNT; i++) t[i] = new float[]{o[0] + AT[i][0] * getWidth(), o[1] + AT[i][1] * getHeight(), AT[i][2] * dp};
        return t;
    }

    @Override protected void onDraw(Canvas c) {
        for (int i = 0; i < COUNT; i++) {
            float x = AT[i][0] * getWidth(), y = AT[i][1] * getHeight(), r = AT[i][2] * dp;
            p.setColor(i % 2 == 0 ? Glass.ACCENT : 0xFF2B2B31);
            c.drawCircle(x, y, r, p);
            p.setColor(Color.WHITE);
            p.setTextSize(r);
            c.drawText(String.valueOf((char) ('A' + i)), x, y + r * .36f, p);
        }
        p.setColor(0xFF8A8A92);
        p.setTextSize(13 * dp);
        c.drawText("Tes klik sedang berjalan. Jangan sentuh layar.", getWidth() / 2f, getHeight() * .27f, p);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) touched = new float[]{e.getRawX(), e.getRawY()};
        return true;
    }

    private static final Pattern PAIR = Pattern.compile("([A-H])\\s*[:=(]\\s*\\(?(\\d{1,4}(?:\\.\\d+)?)\\s*[,; ]\\s*(\\d{1,4}(?:\\.\\d+)?)");

    /** Jawaban AI "A:130,160 B:..." menjadi titik 0-1000; null untuk huruf yang tidak disebut. */
    static float[][] read(String s) {
        float[][] out = new float[COUNT][];
        Matcher m = PAIR.matcher(s.toUpperCase(Locale.ROOT));
        while (m.find()) out[m.group(1).charAt(0) - 'A'] = new float[]{Float.parseFloat(m.group(2)), Float.parseFloat(m.group(3))};
        return out;
    }
}
