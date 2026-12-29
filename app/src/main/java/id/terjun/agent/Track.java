package id.terjun.agent;

/** Mengenali penggeser dari gambar layar: garis mendatar dengan kenop bulat. Tanpa Android, supaya bisa diuji di komputer. */
final class Track {
    int left, right, knob, y;
    /** Nol berada di tengah, misalnya kontras -50 sampai 50. */
    boolean middle;

    private static int gap(int a, int b) {
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255));
    }

    /** Cari di sekitar baris cy, mulai dari kolom from. dp: piksel per dp pada gambar ini. null bila tidak ada. */
    static Track find(int[] px, int w, int h, int from, int cy, float dp) {
        int reach = Math.round(16 * dp), off = Math.max(3, Math.round(5 * dp)), best = 0;
        Track t = null;
        for (int y = Math.max(reach, cy - reach); y <= Math.min(h - reach - 1, cy + reach); y++) {
            // Garisnya tipis: berbeda dari latar di atas dan di bawahnya. Lubang sebesar kenop dimaafkan.
            int start = -1, last = -1, hits = 0;
            for (int x = from; x <= w; x++) {
                boolean on = false;
                if (x < w) {
                    int c = px[y * w + x];
                    on = gap(c, px[(y - off) * w + x]) > 60 && gap(c, px[(y + off) * w + x]) > 60;
                }
                if (on) { if (start < 0) { start = x; hits = 0; } last = x; hits++; }
                if (start >= 0 && (x == w || x - last > 26 * dp)) {
                    int len = last - start;
                    if (len > 90 * dp && hits > len * .7 && hits > best) { best = hits; t = new Track(); t.left = start; t.right = last; t.y = y; }
                    start = -1;
                }
            }
        }
        if (t == null) return null;
        // Kenop: satu-satunya bagian yang juga ada di atas dan di bawah garis, dengan tinggi yang sama.
        int lo = Math.max(0, t.left - Math.round(12 * dp)), hi = Math.min(w - 1, t.right + Math.round(12 * dp)), bg = px[Math.max(0, t.y - reach) * w + (t.left + t.right) / 2];
        long sum = 0, all = 0;
        int peak = 0;
        int[] tall = new int[hi - lo + 1];
        for (int x = lo; x <= hi; x++) {
            int n = 0;
            for (int d = -Math.round(9 * dp); d <= Math.round(9 * dp); d++) {
                int yy = t.y + d;
                if (Math.abs(d) > 2 * dp && yy >= 0 && yy < h && gap(px[yy * w + x], bg) > 90) n++;
            }
            tall[x - lo] = n;
            peak = Math.max(peak, n);
        }
        if (peak < 3 * dp) return null;
        for (int x = lo; x <= hi; x++) if (tall[x - lo] > peak * .3) { sum += (long) x * tall[x - lo]; all += tall[x - lo]; }
        t.knob = (int) (sum / all);
        int r = Math.round(11 * dp), edge = Math.round(4 * dp);
        // Ujung garis tertutup kenop yang mentok.
        if (t.right - t.knob < 12 * dp) t.right = t.knob + Math.round(dp);
        if (t.knob - t.left < 12 * dp && t.left < t.knob - Math.round(8 * dp)) t.left = t.knob - Math.round(dp);
        t.left = Math.min(t.left, t.knob);
        t.right = Math.max(t.right, t.knob);
        boolean first = t.knob - t.left < r + edge, end = t.right - t.knob < r + edge;
        if (!first && !end) t.middle = gap(px[t.y * w + t.left + edge], px[t.y * w + t.right - edge]) < 60;
        else if (first) t.middle = gap(px[t.y * w + Math.min(w - 1, t.knob + r + edge)], px[t.y * w + t.right - edge]) > 60;
        else t.middle = gap(px[t.y * w + t.left + edge], px[t.y * w + Math.max(0, t.knob - r - edge)]) > 60;
        return t;
    }
}
