package id.terjun.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Menafsirkan ucapan yang tertangkap kurang tepat. Tanpa Android, supaya mudah diuji. */
final class Hear {
    private Hear() {}

    private static final String POLITE = "(?:tolong |coba |ayo |dong )?", END = "(?: dong| ya| lagi| deh| sekarang)*[.!]?";
    private static final Pattern BACK = Pattern.compile("(?i)" + POLITE + "(?:kembali|back|mundur)" + END);
    private static final Pattern HOME = Pattern.compile("(?i)" + POLITE + "(?:kembali |balik |pergi )?(?:ke )?(?:beranda|home|layar utama)" + END);
    private static final Pattern RECENTS = Pattern.compile("(?i)" + POLITE + "(?:buka |lihat )?aplikasi (?:terbaru|terakhir)" + END);
    private static final Pattern SCROLL = Pattern.compile("(?i)" + POLITE + "(?:scroll?|se?kroll?|gulir)(?:in|kan)?(?: layar(?:nya)?)?(?: lagi| sedikit| dikit)*(?:(?: ke)? (bawah|atas|kiri|kanan))?(?: sedikit| dikit)*" + END);
    private static final Pattern NOISE = Pattern.compile("(?i)(?:e+h*m*|h+m+|a+h*|o+h*|u+h*|hah|heh|nah|wah|loh|lah|oke|ok|iya|ya|he ?he|ha ?ha)(?:[ ,.]+(?:e+h*m*|h+m+|a+h*|oke|ok|iya|ya|ha|he))*[.!?]?");
    private static final Pattern COMMAND = Pattern.compile("(?i)(?:hai |hei |halo |oke |eh )?(?:tolong|coba|bisa|buka\\w*|tutup|cari\\w*|putar\\w*|mainkan|setel|kirim\\w*|tulis\\w*|ketik\\w*|balas|baca\\w*|lihat\\w*|tekan|klik|pilih|scroll|skrol|gulir|geser|kembali|balik|edit|potong|tambah\\w*|ganti|ubah|hapus|simpan|ekspor|bikin\\w*|buat\\w*|pasang|nyalakan|matikan|lanjut\\w*|telepon|hubungi|jadwalkan|ingatkan|bangunkan|download|unduh|unggah|upload|cek|apa|berapa|kapan|siapa|gimana|bagaimana|kenapa|stop|berhenti|selesai|cukup)\\b.*");

    private static final String ROLL = "scroll?(in|kan|nya)?|se?kroll?(in|kan|nya)?|gulir(kan|in)?|geser(in|kan)?|autoscroll";
    private static final String HOLD = "terus|menerus|sampai|sampe|sampek|hingga|otomatis|auto|autoscroll|jangan|tanpa";
    private static final String AROUND = "tolong|coba|ayo|dong|ya|deh|layar|layarnya|halaman|halamannya|ini|ke|secara|dengan|yang|lagi|lanjut|lanjutkan|aku|ku|saya|gue|gua|gw|kamu|bilang|kubilang|ngomong|berkata|mengatakan|katakan|kata|mengucapkan|ucapkan|suruh|kusuruh|menyuruh|minta|kuminta|stop|setop|berhenti|henti|hentikan|habis|mentok|ujung|akhir|paling|selesai|lebih|agak|sedikit|dikit|saja|aja";
    private static final String SLOW = "pelan|pelanin|perlahan|lambat|lambatin|santai", QUICK = "cepat|cepet|cepetin|percepat|kencang|kenceng|ngebut";

    private static String[] split(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L} -]", " ").replace('-', ' ').trim().split("\\s+"); }

    private static String way(String w) {
        switch (w) {
            case "atas": case "naik": return "up";
            case "bawah": case "turun": return "down";
            case "kiri": return "left";
            case "kanan": return "right";
            default: return null;
        }
    }

    /** "Scroll terus sampai aku bilang stop": {arah, tempo -1..1}. null bila bukan itu, atau bila ada syarat lain yang butuh AI. */
    static String[] glide(String s) {
        String dir = "down", before = "";
        int pace = 0;
        boolean roll = false, hold = false;
        for (String w : split(s)) {
            if (w.matches(ROLL)) { if (before.matches("jangan|stop|berhenti|hentikan")) return null; roll = true; }
            if (w.matches(HOLD)) hold = true;
            else if (way(w) != null) dir = way(w);
            else if (w.matches(SLOW)) pace = -1;
            else if (w.matches(QUICK)) pace = 1;
            else if (!w.matches(ROLL) && !w.matches(AROUND)) return null;
            before = w;
        }
        return roll && hold ? new String[]{dir, String.valueOf(pace)} : null;
    }

    /** Ucapan singkat selama menggulir terus: "up", "down", "slow", "fast"; null bila bukan. */
    static String steer(String s) {
        String[] l = split(s);
        String r = null;
        if (l.length > 5) return null;
        for (String w : l) {
            if (way(w) != null) r = way(w);
            else if (w.matches(SLOW)) r = "slow";
            else if (w.matches(QUICK)) r = "fast";
            else if (!w.matches(ROLL) && !w.matches("tolong|coba|dong|ya|ke|lebih|agak|lagi|sedikit|dikit|terlalu")) return null;
        }
        // "terlalu cepat" berarti minta lebih pelan
        return r != null && s.toLowerCase(Locale.ROOT).contains("terlalu") ? r.equals("fast") ? "slow" : r.equals("slow") ? "fast" : r : r;
    }

    private static final Pattern HALTS = Pattern.compile("(?i)(?:.*\\s)?(?:stop|setop|berhenti|hentikan|cukup)(?: dulu| ya| dong| scroll\\w*| gulir\\w*| di ?sini| sekarang)*[.!]?");
    /** Kata berhenti di ujung ucapan, walaupun didahului suara video. Hanya dipakai selama menggulir terus. */
    static boolean halts(String s) { return HALTS.matcher(s.trim()).matches(); }

    private static final String MINE = "(?:suara|volume|suara volume|volume suara) ?(?:asisten(?:nya|mu)?|kamu|mu|xc ?27|ai(?:nya)?|naga)";
    private static final Pattern VOICE_TO = Pattern.compile("(?i)" + POLITE + "(?:(?:atur|ubah|ganti|set|setel|kecilkan|kecilin|besarkan|besarin|turunkan|naikkan)(?:in|kan)? )?" + MINE + " (?:jadi |ke |menjadi )?(\\d{1,3})(?: ?%| persen)?" + END);
    private static final Pattern VOICE_BY = Pattern.compile("(?i)" + POLITE + "(kecilkan|kecilin|pelankan|pelanin|turunkan|turunin|besarkan|besarin|keraskan|kerasin|naikkan|naikin|matikan|matiin|bisukan) " + MINE + "(?: sedikit| dikit)?" + END);

    /** "Kecilkan suara asisten" atau "volume asisten 30": volume barunya 0-100, atau null. */
    static Integer voice(String s, int now) {
        String t = s.trim();
        Matcher m = VOICE_TO.matcher(t);
        if (m.matches()) return Math.min(100, Integer.parseInt(m.group(1)));
        m = VOICE_BY.matcher(t);
        if (!m.matches()) return null;
        String w = m.group(1).toLowerCase(Locale.ROOT);
        if (w.matches("mati.*|bisu.*")) return 0;
        return w.matches("besar.*|keras.*|naik.*") ? Math.min(100, now + 20) : Math.max(5, now - 20);
    }

    /** Tindakan yang bisa dikerjakan langsung tanpa AI, atau null. */
    static String quick(String s) {
        String t = s.trim();
        if (HOME.matcher(t).matches()) return "home";
        if (BACK.matcher(t).matches()) return "back";
        if (RECENTS.matcher(t).matches()) return "recents";
        Matcher m = SCROLL.matcher(t);
        if (!m.matches()) return null;
        switch (m.group(1) == null ? "" : m.group(1).toLowerCase(Locale.ROOT)) {
            case "atas": return "up";
            case "kiri": return "left";
            case "kanan": return "right";
            default: return "down";
        }
    }

    private static final String MORE = "(?i).*(,|\\b(lalu|terus|kemudian|trus|sebutkan|ringkas|bandingkan|jelaskan|rangkum|yang pertama|yang paling|dan (?:buka|putar|play|pilih|klik|kirim|tekan|beli|lihat|catat|baca|simpan))\\b).*";
    private static final String PLACE = "(youtube|yt|google|chrome|internet|shopee|tokopedia|spotify|play ?store|maps|google maps|gmaps)";
    private static final Pattern FIND_AT = Pattern.compile("(?i)" + POLITE + "(?:cari(?:kan|in)?|search) (.{2,80}?) (?:di|lewat|pakai) " + PLACE + END);
    private static final Pattern AT_FIND = Pattern.compile("(?i)" + POLITE + "(?:buka(?:in|kan)? )?(?:aplikasi )?" + PLACE + "(?: dan| lalu| terus|,)? (?:cari(?:kan|in)?|search) (.{2,80}?)[.!]?");
    private static final Pattern ROUTE = Pattern.compile("(?i)" + POLITE + "(?:cari(?:kan|in)? |tunjukkan )?(?:rute|arah|jalan|navigasi) (?:ke|menuju) (.{2,80}?)" + END);
    private static final Pattern ALARM = Pattern.compile("(?i)" + POLITE + "(?:pasang|setel|set|buat|bikin|nyalakan)(?:kan|in)? alarm (?:besok )?(?:untuk )?(?:jam|pukul) (setengah )?(\\d{1,2})(?:[.:](\\d{2})| lewat (\\d{1,2})(?: menit)?)?(?: (pagi|siang|sore|malam))?(?: besok)?" + END);

    /** Perintah lengkap yang tidak butuh AI: {"search", tempat, isi} atau {"alarm", jam, menit}; null bila ragu. */
    static String[] direct(String s) {
        String t = s.trim();
        Matcher m = ALARM.matcher(t);
        if (m.matches()) {
            int h = Integer.parseInt(m.group(2)), min = m.group(3) != null ? Integer.parseInt(m.group(3)) : m.group(4) != null ? Integer.parseInt(m.group(4)) : 0;
            if (m.group(1) != null) { if (min != 0 || h < 1 || h > 12) return null; h = h == 1 ? 12 : h - 1; min = 30; }
            String part = m.group(5) == null ? "" : m.group(5).toLowerCase(Locale.ROOT);
            if (h > 23 || min > 59 || !part.isEmpty() && h > 12) return null;
            switch (part) {
                case "pagi": if (h == 12) h = 0; break;
                case "siang": if (h < 6) h += 12; break;
                case "sore": if (h < 12) h += 12; break;
                case "malam": h = h == 12 ? 0 : h >= 6 ? h + 12 : h; break;
                default: if (m.group(1) != null && h == 12) return null; // setengah satu: siang atau malam?
            }
            return new String[]{"alarm", String.valueOf(h), String.valueOf(min)};
        }
        m = ROUTE.matcher(t);
        if (m.matches() && !m.group(1).matches(MORE)) return new String[]{"search", "route", m.group(1).trim()};
        String place = null, what = null;
        m = AT_FIND.matcher(t);
        if (m.matches()) { place = m.group(1); what = m.group(2); }
        else if ((m = FIND_AT.matcher(t)).matches()) { place = m.group(2); what = m.group(1); }
        if (what == null || what.matches(MORE)) return null;
        String w = place.toLowerCase(Locale.ROOT).replace(" ", "");
        String where = w.equals("yt") ? "youtube" : w.contains("maps") ? "maps" : w.equals("playstore") ? "play" : w.matches("google|chrome|internet") ? "web" : w;
        return new String[]{"search", where, what.trim()};
    }

    private static final Pattern SKIP = Pattern.compile("(?i)" + POLITE + "(?:lewati|lewatin|lewatkan|skip|skipin) (?:iklan(?:nya)?|ads?)" + END);
    private static final Pattern SPEED = Pattern.compile("(?i)" + POLITE + "(?:(?:atur|ubah|ganti|set|setel|jadikan|naikkan|turunkan|percepat|perlambat)(?:in|kan)? )?(?:kecepatan )?(?:video(?:nya)? |pemutaran |putar )?(?:jadi |ke |menjadi )?(\\d(?:[.,]\\d{1,2})?) ?(?:x|kali(?: lipat)?)" + END);
    private static final Pattern PACE = Pattern.compile("(?i)" + POLITE + "(?:(?:atur|ubah|ganti|set|setel|naikkan|turunkan)(?:in|kan)? )?kecepatan (?:video(?:nya)? |pemutaran |putar )?(?:jadi |ke |menjadi )?(\\d(?:[.,]\\d{1,2})?)" + END);
    private static final Pattern NORMAL = Pattern.compile("(?i)" + POLITE + "(?:kembalikan |atur |ubah )?kecepatan (?:video(?:nya)? )?(?:jadi |ke )?normal" + END);
    private static final Pattern JUMP = Pattern.compile("(?i)" + POLITE + "(maju|majukan|mundur|mundurkan|percepat|ulang)(?: video(?:nya)?)?(?: ke)? (\\d{1,3}) (detik|menit)" + END);
    private static final Pattern PAUSE = Pattern.compile("(?i)" + POLITE + "(?:jeda|pause|hentikan sebentar)(?:kan|in)?(?: video(?:nya)?| lagu(?:nya)?| musik(?:nya)?)?" + END);
    private static final Pattern PLAY = Pattern.compile("(?i)" + POLITE + "(?:putar|play|lanjutkan|lanjut)(?: lagi)? (?:video(?:nya)?|lagu(?:nya)?|musik(?:nya)?)" + END);
    private static final Pattern FULL = Pattern.compile("(?i)" + POLITE + "(?:buat |bikin |jadikan )?(?:video(?:nya)? )?(?:layar penuh|full ?screen)" + END);

    /** Perintah untuk video yang sedang tampil: {perintah, nilai}, atau null. */
    static String[] player(String s) {
        String t = s.trim();
        if (SKIP.matcher(t).matches()) return new String[]{"skip_ad", ""};
        if (NORMAL.matcher(t).matches()) return new String[]{"speed", "1"};
        Matcher m = SPEED.matcher(t);
        if (!m.matches()) m = PACE.matcher(t);
        if (m.matches()) {
            double v = Double.parseDouble(m.group(1).replace(',', '.'));
            return v < .25 || v > 4 ? null : new String[]{"speed", String.valueOf(v)};
        }
        m = JUMP.matcher(t);
        if (m.matches()) {
            int n = Integer.parseInt(m.group(2)) * (m.group(3).equalsIgnoreCase("menit") ? 60 : 1);
            return n < 1 || n > 600 ? null : new String[]{m.group(1).toLowerCase(Locale.ROOT).matches("mundur.*|ulang") ? "rewind" : "forward", String.valueOf(n)};
        }
        if (PAUSE.matcher(t).matches()) return new String[]{"pause", ""};
        if (PLAY.matcher(t).matches()) return new String[]{"play", ""};
        return FULL.matcher(t).matches() ? new String[]{"fullscreen", ""} : null;
    }

    private static final Pattern RATE = Pattern.compile("(\\d(?:[.,]\\d{1,2})?) ?(?:x|×|kali)?", Pattern.CASE_INSENSITIVE);

    /** Kecepatan yang tertulis di satu tombol, misalnya "1,25x" atau "Normal"; -1 bila bukan kecepatan. */
    static double rate(String label) {
        String t = label.trim();
        if (t.toLowerCase(Locale.ROOT).matches("normal|1(?:[.,]0+)?x? ?\\(?normal\\)?")) return 1;
        Matcher m = RATE.matcher(t);
        return m.matches() ? Double.parseDouble(m.group(1).replace(',', '.')) : -1;
    }

    static boolean noise(String s) { return NOISE.matcher(s.trim()).matches(); }
    static boolean command(String s) { return COMMAND.matcher(s.trim()).matches(); }

    /** Samakan ejaan yang bunyinya mirip: "yutub" dan "YouTube", "kap kat" dan "CapCut". */
    static String fold(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]+", "");
        t = t.replace("ou", "u").replace("oo", "u").replace("ee", "i").replace("ph", "f").replace("ck", "k").replace("ch", "k")
                .replace("wh", "w").replace("x", "ks").replace("c", "k").replace("q", "k").replace("v", "f").replace("z", "s").replace("y", "i");
        t = t.replaceAll("(.)\\1+", "$1");
        return t.length() > 4 && t.endsWith("e") ? t.substring(0, t.length() - 1) : t;
    }

    /** 1 berarti bunyinya sama, 0 berarti tidak mirip sama sekali. */
    static double alike(String a, String b) {
        String x = fold(a), y = fold(b);
        int n = Math.max(x.length(), y.length());
        if (n == 0) return 0;
        int[] prev = new int[y.length() + 1], now = new int[y.length() + 1];
        for (int j = 0; j < prev.length; j++) prev[j] = j;
        for (int i = 1; i <= x.length(); i++) {
            now[0] = i;
            for (int j = 1; j <= y.length(); j++)
                now[j] = Math.min(Math.min(now[j - 1], prev[j]) + 1, prev[j - 1] + (x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1));
            int[] t = prev; prev = now; now = t;
        }
        return 1 - (double) prev[y.length()] / n;
    }

    private static String full(String name) {
        switch (name.toLowerCase(Locale.ROOT).trim()) {
            case "wa": return "whatsapp";
            case "ig": return "instagram";
            case "yt": return "youtube";
            case "fb": return "facebook";
            case "gmaps": return "maps";
            default: return name;
        }
    }

    /** Nomor aplikasi yang dimaksud, atau -1 bila tidak ada yang cukup mirip atau dua sama miripnya. */
    static int app(String name, List<String> labels) {
        String want = full(name.trim());
        for (int i = 0; i < labels.size(); i++) if (labels.get(i).equalsIgnoreCase(want)) return i;
        if (fold(want).length() < 4) return -1;
        int best = -1;
        double top = 0, second = 0;
        for (int i = 0; i < labels.size(); i++) {
            double v = alike(want, labels.get(i));
            if (v > top) { second = top; top = v; best = i; } else if (v > second) second = v;
        }
        return top >= .8 && top - second >= .1 ? best : -1;
    }

    /** Isi perintah setelah kata panggilan, "" bila hanya dipanggil, atau null bila tidak dipanggil. */
    static String afterWake(String said, String wake) {
        int at = said.toLowerCase(Locale.ROOT).indexOf(wake.toLowerCase(Locale.ROOT));
        if (at >= 0) return tidy(said.substring(Math.min(said.length(), at + wake.length())));
        if (fold(wake).length() < 4) return null;
        String[] w = said.trim().split("\\s+");
        int size = wake.trim().split("\\s+").length;
        // Hanya di awal kalimat, supaya obrolan biasa tidak dianggap panggilan.
        for (int from = 0; from < Math.min(3, w.length); from++)
            for (int n = Math.max(1, size - 1); n <= size + 1 && from + n <= w.length; n++)
                if (alike(join(w, from, from + n), wake) >= .75) return tidy(join(w, from + n, w.length));
        return null;
    }

    private static String join(String[] w, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to; i++) b.append(i > from ? " " : "").append(w[i]);
        return b.toString();
    }
    private static String tidy(String s) { return s.replaceFirst("^[\\s,.!?]+", "").trim(); }

    /** Tebakan lain untuk AI, supaya ia bisa membetulkan kata yang salah dengar. */
    static String others(List<String> all, String chosen) {
        List<String> out = new ArrayList<>();
        for (String s : all) if (!s.trim().isEmpty() && !s.trim().equalsIgnoreCase(chosen) && !out.contains(s.trim()) && out.size() < 3) out.add(s.trim().replace('"', '\''));
        return "(This was spoken, so speech recognition may have misheard it. " + (out.isEmpty() ? "" : "Other guesses: \"" + String.join("\" / \"", out) + "\". ")
                + "Use the meaning that fits the installed apps, the screen and the task.)";
    }
}
