package id.terjun.agent;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int PLAIN = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    private static final int LONG = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
    private Store store;
    private boolean night;
    private Typeface regular, semibold;
    private Glass.Sky sky;
    private final List<View> glass = new ArrayList<>();
    private EditText wake, base, key, model, backup, about, task;
    private Switch vision, eco, yield, speak, chat, bubble;
    private Cell keySaved, voice, pitch, rate, asking, liveMind, liveVoice, loud, second, stepOpen, opening, stepAccess, stepLogin, stepModel, access, ai, account, speed, cursor;
    private static final String[] SPEEDS = {"Santai", "Cepat (bawaan)", "Tercepat", "Terpintar"}, CURSORS = {"Disembunyikan", "Pelan", "Sedang", "Cepat"};
    private Orb orb;
    private TextView orbText, chipModel, chipSpeed, recentHead, recentClear;
    private LinearLayout chips;
    private View setup, baseRow, keyRow, composer, gear, back;
    private LinearLayout recent;
    private final java.util.Map<String, Cell> accounts = new java.util.HashMap<>();
    /** AI yang halaman API key-nya baru dibuka; key yang disalin akan ditawarkan saat kembali. */
    private String awaiting = "";
    private ScrollView home, settings;
    private int top, bottom;
    private boolean queued;
    /** Penyedia dan key yang sedang tampil, supaya isian tidak tersimpan ke penyedia lain. */
    private String shown = "", loadedKey = "";

    private static final class Cell { View row; TextView title, value; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Store.watchCrashes(this);
        store = new Store(this);
        night = Glass.night(this);
        regular = getResources().getFont(R.font.inter_regular);
        semibold = getResources().getFont(R.font.inter_semibold);
        sky = new Glass.Sky(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(sky);
        home = page();
        settings = page();
        settings.setVisibility(View.GONE);
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        root.addView(settings, new FrameLayout.LayoutParams(-1, -1));
        buildHome((LinearLayout) home.getChildAt(0));
        buildSettings((LinearLayout) settings.getChildAt(0));

        // Kendali kaca melayang di atas isi halaman.
        gear = round(R.drawable.ic_tune, "Setelan", () -> show(true));
        back = round(R.drawable.ic_back, "Kembali", this::goBack);
        back.setVisibility(View.GONE);
        composer = composer();
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.END);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.START);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(gear, gp);
        root.addView(back, bp);
        root.addView(composer, cp);
        composer.addOnLayoutChangeListener((v, l, t, r, bo, ol, ot, or, ob) -> { if (bo - t != ob - ot) v.post(this::arrange); });
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            top = i.top;
            bottom = i.bottom;
            gp.topMargin = bp.topMargin = i.top + dp(8);
            gp.rightMargin = i.right + dp(16);
            bp.leftMargin = i.left + dp(16);
            cp.setMargins(i.left + dp(12), 0, i.right + dp(12), i.bottom + dp(10));
            gear.setLayoutParams(gp);
            back.setLayoutParams(bp);
            composer.setLayoutParams(cp);
            home.setPadding(i.left, 0, i.right, 0);
            settings.setPadding(i.left, 0, i.right, 0);
            arrange();
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS | WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
            bars.setSystemBarsAppearance(night ? 0 : light, light);
        }
        fill();
        if (store.has(shown) && !shown.equals("custom") && s(model).isEmpty()) autoModel(); // sudah tersambung tapi belum ada modelnya
        SharedPreferences crash = getSharedPreferences("crash", MODE_PRIVATE);
        String last = crash.getString("last", "");
        if (!last.isEmpty()) {
            crash.edit().clear().apply();
            open(dialog("XC27 sempat berhenti").setMessage("Salin catatan error ini, lalu kirim ke pembuatnya supaya bisa diperbaiki.")
                    .setPositiveButton("Salin", (d, i) -> copy(last)).setNegativeButton("Tutup", null).create());
        }
    }

    private void copy(String s) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("XC27", s));
        toast("Disalin.");
    }

    private void arrange() {
        View h = home.getChildAt(0), s = settings.getChildAt(0);
        h.setPadding(dp(16), top + dp(8), dp(16), bottom + composer.getHeight() + dp(30));
        s.setPadding(dp(16), top + dp(8), dp(16), bottom + dp(32));
        reflect();
    }

    /** Segarkan pantulan kaca, paling banyak sekali per frame. */
    private void reflect() {
        if (queued) return;
        queued = true;
        home.postOnAnimation(() -> {
            queued = false;
            sky.capture(home.getVisibility() == View.VISIBLE ? home : settings);
            for (View v : glass) v.invalidate();
        });
    }

    private ScrollView page() {
        ScrollView sv = new ScrollView(this);
        sv.setClipToPadding(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOnScrollChangeListener((v, x, y, ox, oy) -> reflect());
        sv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> reflect());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        return sv;
    }

    private void buildHome(LinearLayout col) {
        TextView name = text("XC27", 18, Glass.ink(night), true);
        name.setGravity(Gravity.CENTER);
        col.addView(name, new LinearLayout.LayoutParams(-1, dp(48)));

        orb = new Orb(this, night, dp(176));
        orb.setOnClickListener(v -> orbTapped());
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(dp(268), dp(268));
        op.gravity = Gravity.CENTER_HORIZONTAL;
        op.topMargin = dp(-8);
        col.addView(orb, op);
        orbText = text("", 26, Glass.ink(night), true);
        orbText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
        tp.topMargin = dp(-14);
        col.addView(orbText, tp);
        chips = row();
        chips.setGravity(Gravity.CENTER);
        chipModel = chip(() -> pickModel(model));
        chipSpeed = chip(() -> choose("Kecepatan", SPEEDS, "speed"));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.leftMargin = dp(8);
        chips.addView(chipModel);
        chips.addView(chipSpeed, gap);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(14);
        col.addView(chips, hp);
        TextView cut = chip(this::pickEdit);
        cut.setText("Edit video");
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(-2, -2);
        ep.gravity = Gravity.CENTER_HORIZONTAL;
        ep.topMargin = dp(10);
        col.addView(cut, ep);

        LinearLayout s = group(col, "Siapkan dulu", null);
        setup = (View) s.getParent();
        stepAccess = cell(s, "Izin Aksesibilitas", this::openAccess);
        stepOpen = cell(s, "Izin buka aplikasi", this::openPopup);
        stepLogin = cell(s, "", this::connectOrSettings);
        stepModel = cell(s, "Model", () -> pickModel(model));

        recent = group(col, "Tugas terakhir", null);
        LinearLayout box = (LinearLayout) recent.getParent(), head = row();
        recentHead = (TextView) box.getChildAt(0);
        box.removeView(recentHead);
        recentHead.setPadding(dp(16), dp(10), dp(16), dp(7)); // sejajar dengan tombol Hapus
        head.addView(recentHead, new LinearLayout.LayoutParams(0, -2, 1));
        recentClear = text("Hapus", 14, Glass.link(night), true);
        recentClear.setPadding(dp(16), dp(10), dp(16), dp(7));
        recentClear.setContentDescription("Hapus riwayat tugas");
        Glass.pressable(recentClear, dp(16), night);
        recentClear.setOnClickListener(v -> clearHistory());
        head.addView(recentClear);
        box.addView(head, 0);
    }

    private void forgetOne(String r) {
        open(dialog("Hapus tugas ini?").setMessage(r + "\n\nRiwayat langkahnya ikut terhapus.").setPositiveButton("Hapus", (d, i) -> {
            store.forget(r);
            new Diary(this).forget(r);
            if (s(task).equals(r)) task.setText("");
            save();
            refresh();
        }).setNegativeButton("Batal", null).create());
    }

    private void clearHistory() {
        open(dialog("Hapus semua riwayat?").setMessage("Tugas terakhir, riwayat langkah, dan cara yang dipelajari XC27 akan dihapus dari HP ini. Akun dan setelan tidak berubah.").setPositiveButton("Hapus semua", (d, i) -> {
            store.forget(null);
            new Diary(this).clear();
            task.setText("");
            if (AgentService.instance != null) AgentService.instance.forget();
            save();
            refresh();
            toast("Riwayat dihapus.");
        }).setNegativeButton("Batal", null).create());
    }

    /** Siap: mulai bicara. Belum siap: langsung ke langkah yang masih kurang. */
    private void orbTapped() {
        save();
        if (AgentService.instance == null) openAccess();
        else if (Phone.blocksOpening(this)) openPopup();
        else if (!store.ready()) { if (s(model).isEmpty() && store.has(shown)) pickModel(model); else connectOrSettings(); }
        else startActivity(new Intent(this, LiveActivity.class));
    }

    private static final String[][] EDITS = {
            {"Editor profesional", "Jadilah editor profesional untuk video terbaruku di CapCut. Tonton dulu videonya, pilih gaya yang paling cocok, buat rencana, lalu kerjakan sampai rapi: pembuka yang kuat, potongan bersih, warna, musik, dan teks. Tonton ulang dan perbaiki sebelum selesai. Jangan diekspor dulu."},
            {"Rapikan otomatis", "Edit video terbaruku di CapCut: buang bagian diam dan yang salah, mulai dari momen paling menarik, rapikan warnanya, lalu tambahkan musik pelan. Jangan diekspor dulu."},
            {"Potong bagian tertentu", "Edit video terbaruku di CapCut: buang bagian dari detik 5 sampai detik 9, lalu periksa sambungannya."},
            {"Subtitle otomatis", "Edit video terbaruku di CapCut: tambahkan keterangan otomatis bahasa Indonesia, perbaiki kata yang salah, dan pakai gaya yang mudah dibaca."},
            {"Jedag jedug", "Edit video terbaruku di CapCut jadi jedag jedug: tambahkan musik yang cocok, nyalakan ketukan otomatis, potong video mengikuti ketukannya, lalu beri zoom ringan."},
            {"Slow motion", "Edit video terbaruku di CapCut: buat gerak lambat 0.5x dari detik 3 sampai detik 6, bagian lain tetap normal."},
            {"Jadikan 9:16", "Edit video terbaruku di CapCut: ubah rasionya jadi 9:16 untuk TikTok, atur supaya objek utamanya tetap di tengah."},
            {"Gabungkan beberapa video", "Buat proyek CapCut dari 3 video terbaruku: urutkan, ambil bagian terbaiknya, beri transisi sederhana dan satu musik."}};

    /** Contoh perintah edit yang masuk ke kotak tugas, supaya bisa disesuaikan dulu. */
    private void pickEdit() {
        String[] names = new String[EDITS.length];
        for (int i = 0; i < names.length; i++) names[i] = EDITS[i][0];
        open(dialog("Edit video").setItems(names, (d, i) -> {
            task.setText(EDITS[i][1]);
            task.requestFocus();
            task.setSelection(task.length());
        }).create());
    }

    private TextView chip(Runnable r) {
        TextView t = text("", 15, Glass.ink(night), false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        t.setMaxWidth(dp(220));
        t.setMinHeight(dp(40));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable d = Glass.solid(night ? 0x1FFFFFFF : 0x99FFFFFF, dp(20));
        d.setStroke(dp(1), night ? 0x40FFFFFF : 0xFFFFFFFF);
        t.setBackground(d);
        Glass.pressable(t, dp(20), night);
        Glass.springy(t);
        t.setOnClickListener(v -> r.run());
        return t;
    }

    /** Kotak tugas berbentuk kapsul kaca di bawah, dekat jempol. */
    private View composer() {
        LinearLayout c = row();
        c.setGravity(Gravity.BOTTOM);
        c.setPadding(dp(7), dp(7), dp(7), dp(7));
        glass(c, 30);
        c.setElevation(dp(10));
        ImageView mic = icon(R.drawable.ic_mic, "Ucapkan tugas", Glass.ink(night), this::listen);
        c.addView(mic, new LinearLayout.LayoutParams(dp(46), dp(46)));
        task = input("Mau dibantu apa?", LONG);
        task.setTextSize(17);
        task.setMaxLines(6);
        task.setMinHeight(dp(46));
        task.setGravity(Gravity.CENTER_VERTICAL);
        task.setPadding(dp(4), dp(10), dp(8), dp(10));
        task.setText(store.p.getString("task", ""));
        c.addView(task, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView go = icon(R.drawable.ic_send, "Jalankan", Color.WHITE, this::run);
        go.setBackground(Glass.solid(Glass.ACCENT, dp(23)));
        c.addView(go, new LinearLayout.LayoutParams(dp(46), dp(46)));
        return c;
    }

    private void buildSettings(LinearLayout col) {
        heading = text("Setelan", 18, Glass.ink(night), true);
        heading.setGravity(Gravity.CENTER);
        col.addView(heading, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout root = col;
        buildMenu(root);

        col = part(root, ACCOUNTS);
        LinearLayout list = group(col, null, "Tekan untuk menyambungkan. Tingkatnya bisa diubah dengan menekan AI yang sudah tersambung.");
        for (Store.Provider x : Store.PROVIDERS)
            accounts.put(x.id, cell(list, x.name.replace(" (login)", "").replace(" (API key)", ""), () -> tapAccount(x)));

        LinearLayout a = group(col, "Sedang dipakai", "Jangan bayar: AI yang memotong saldo baru dipakai setelah kamu izinkan satu per satu. Untuk Gemini, pakai key dari proyek tanpa penagihan. Pindah 3 tingkat: XC27 memakai AI Langganan dulu, lalu Murah, lalu Gratis. Yang habis diistirahatkan 1 jam, lalu dicoba lagi. Isi layar akan terkirim ke AI mana pun yang sedang dipakai.");
        ai = cell(a, "AI", this::chooseProvider);
        account = cell(a, "", this::connect);
        account.title.setTextColor(Glass.link(night));
        base = entry(a, "Alamat", "http://192.168.1.5:20128/v1", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, null);
        baseRow = (View) base.getTag();
        key = entry(a, "API key", "Tempel di sini", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, null);
        keyRow = (View) key.getTag();
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        keySaved = cell(a, "API key", this::manageKey);
        model = entry(a, "Model", "Belum dipilih", PLAIN, () -> pickModel(model));
        backup = entry(a, "Cadangan", "Tidak ada", PLAIN, () -> pickModel(backup));

        toggle(a, "Jangan bayar", "free_only");
        toggle(a, "Pindah 3 tingkat", "switch");

        col = part(root, VOICE);
        LinearLayout v = group(col, null, "Mode Live: tahan tombol melayang, lalu bicara. Tanpa API key, ia memakai pengenal suara HP dan AI pilihanmu. Kata panggilan kosong berarti semua ucapan dianggap perintah. Mode ngobrol: jawab pertanyaan, beri izin, dan lanjutkan tugas dengan suara. Izin soal uang, penghapusan, dan pengaturan HP tetap harus disentuh.");
        speak = toggle(v, "Bacakan hasil", "speak");
        voice = cell(v, "Suara", this::pickVoice);
        loud = cell(v, "Volume suara asisten", this::pickVolume);
        pitch = cell(v, "Nada", () -> tone("Nada suara", PITCHES, "tts_pitch"));
        rate = cell(v, "Kecepatan bicara", () -> tone("Kecepatan bicara", RATES, "tts_rate"));
        liveMind = cell(v, "Kecerdasan Live Gemini", this::pickLiveMind);
        liveVoice = cell(v, "Suara Live Gemini", this::pickLiveVoice);
        chat = toggle(v, "Mode ngobrol", "chat");
        toggle(v, "Live lewat Gemini bila ada key", "live_gemini");
        wake = entry(v, "Panggilan", "Contoh: halo naga", PLAIN, null);
        wake.setText(store.text("wake"));

        col = part(root, WORK);
        LinearLayout p = group(col, null, "Tercepat: berpikir paling singkat, jadi bisa lebih sering keliru. Terpintar: berpikir dalam di tiap langkah dan memeriksa ulang hasilnya, jadi lebih lama dan lebih banyak memakai kuota. Otak kedua: Claude dipanggil hanya untuk rencana, saat macet, dan pemeriksaan akhir. Jarang bertanya: XC27 memilih sendiri hal kecil dan hanya meminta izin untuk tindakan penting. Utamakan sentuhanku: agen menunggu selama kamu menyentuh layar. Mode hemat mengirim screenshot hanya saat perlu. Animasi cahaya: tepi layar dan bar menyala selama XC27 bekerja.");
        speed = cell(p, "Kecepatan", () -> choose("Kecepatan", SPEEDS, "speed"));
        cursor = cell(p, "Gerak kursor", () -> choose("Gerak kursor", CURSORS, "cursor"));
        second = cell(p, "Otak kedua", this::pickSecond);
        asking = cell(p, "Minta izin", this::pickAsking);
        toggle(p, "Jarang bertanya", "decide");
        toggle(p, "Animasi cahaya", "glow");
        toggle(p, "Lewati iklan YouTube otomatis", "auto_skip");
        yield = toggle(p, "Utamakan sentuhanku", "yield");
        eco = toggle(p, "Mode hemat", "eco");
        vision = toggle(p, "Izinkan screenshot", "vision");
        bubble = toggle(p, "Tombol melayang", "bubble");

        col = part(root, ABOUT);
        LinearLayout c = group(col, null, "Dikirim ke AI bersama setiap tugas, supaya pilihannya cocok dengan kebiasaanmu.");
        about = input("Contoh: musik pakai Spotify, belanja di Shopee", LONG);
        about.setMinHeight(dp(52));
        about.setPadding(dp(16), dp(12), dp(16), dp(12));
        about.setText(store.text("about"));
        c.addView(about, new LinearLayout.LayoutParams(-1, -2));

        col = part(root, CHECKS);
        LinearLayout e = group(col, null, "Isi layar dikirim ke AI yang kamu pilih. Tugas yang sama persis diulang tanpa AI, jadi jauh lebih cepat. Riwayat dan caranya disimpan di HP ini; ketikan hanya diingat kalau memang bagian dari perintahmu, dan cara dari tugas serupa ikut dikirim ke AI sebagai petunjuk. Agen berhenti di aplikasi bank dan dompet digital yang ia kenali, tapi daftarnya tidak lengkap.");
        access = cell(e, "Aksesibilitas", this::openAccess);
        opening = cell(e, "Izin buka aplikasi", this::openPopup);
        cell(e, "Tes agen", this::diagnose);
        cell(e, "Tes klik", this::testAim);
        cell(e, "Riwayat langkah", this::showLogs);
        toggle(e, "Ulangi cara yang berhasil", "learn");
        cell(e, "Hapus semua riwayat", this::clearHistory);
    }

    private static final String ACCOUNTS = "Akun AI", VOICE = "Suara", WORK = "Cara kerja", ABOUT = "Tentang kamu", CHECKS = "Izin dan pemeriksaan";
    private final java.util.Map<String, View> parts = new java.util.HashMap<>();
    private TextView heading, whoText;
    private Cell menuAi, menuVoice, menuWork, menuCheck;
    /** Bagian setelan yang terbuka, atau "" untuk daftar utamanya. */
    private String section = "";

    private LinearLayout part(LinearLayout root, String name) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setVisibility(name.isEmpty() ? View.VISIBLE : View.GONE);
        root.addView(l, new LinearLayout.LayoutParams(-1, -2));
        parts.put(name, l);
        return l;
    }

    private void buildMenu(LinearLayout root) {
        LinearLayout col = part(root, ""), who = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setBackground(Glass.solid(Color.BLACK, dp(30)));
        logo.setClipToOutline(true);
        GradientDrawable ring = Glass.solid(Color.TRANSPARENT, dp(30));
        ring.setStroke(Math.max(1, dp(1.4f)), night ? 0x59FFFFFF : 0x33000000);
        logo.setForeground(ring);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        who.addView(logo, new LinearLayout.LayoutParams(dp(60), dp(60)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(14), 0, 0, 0);
        words.addView(text("XC27 " + version(), 24, Glass.ink(night), true));
        whoText = text("", 15, Glass.soft(night), false);
        words.addView(whoText);
        who.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-1, -2);
        wp.setMargins(dp(6), dp(22), dp(6), 0);
        col.addView(who, wp);
        LinearLayout a = group(col, null, null);
        menuAi = cell(a, ACCOUNTS, R.drawable.ic_spark, () -> openPart(ACCOUNTS));
        menuVoice = cell(a, VOICE, R.drawable.ic_wave, () -> openPart(VOICE));
        menuWork = cell(a, WORK, R.drawable.ic_gauge, () -> openPart(WORK));
        cell(a, ABOUT, R.drawable.ic_person, () -> openPart(ABOUT));
        menuCheck = cell(group(col, null, null), CHECKS, R.drawable.ic_shield, () -> openPart(CHECKS));
    }

    private void openPart(String name) {
        save();
        if (s(key).isEmpty()) replacing = false; // batal mengganti: key lama tetap dipakai
        boolean deeper = !name.isEmpty();
        section = name;
        for (java.util.Map.Entry<String, View> e : parts.entrySet()) e.getValue().setVisibility(e.getKey().equals(name) ? View.VISIBLE : View.GONE);
        heading.setText(deeper ? name : "Setelan");
        settings.scrollTo(0, 0);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(home.getWindowToken(), 0);
        refresh();
        enter(parts.get(name), deeper);
    }

    /** Halaman baru bergeser sedikit dari arah datangnya. */
    private void enter(View v, boolean fromRight) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationX(dp(fromRight ? 32 : -32));
        v.animate().alpha(1f).translationX(0f).setDuration(240).setInterpolator(new android.view.animation.PathInterpolator(.2f, .8f, .2f, 1f)).withEndAction(this::reflect);
    }

    // ---------- Komponen ----------

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private void glass(View v, float radius) {
        v.setBackground(new Glass.Panel(v, sky, dp(radius)));
        glass.add(v);
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(bold ? semibold : regular);
        return t;
    }

    private ImageView icon(int res, String label, int tint, Runnable r) {
        ImageView v = new ImageView(this);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setImageTintList(ColorStateList.valueOf(tint));
        v.setContentDescription(label);
        Glass.pressable(v, dp(24), night);
        v.setOnClickListener(x -> r.run());
        return v;
    }

    private View round(int res, String label, Runnable r) {
        ImageView v = icon(res, label, Glass.ink(night), r);
        glass(v, 24);
        Glass.springy(v);
        v.setElevation(dp(6));
        return v;
    }

    /** Kelompok daftar bersudut membulat, dengan judul dan catatan kecil opsional. */
    private LinearLayout group(LinearLayout into, String head, String foot) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        if (head != null) {
            TextView h = text(head, 14, Glass.soft(night), false);
            h.setPadding(dp(16), 0, dp(16), dp(7));
            box.addView(h);
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheet = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, night ? new int[]{0xD92C2C32, 0xD9222227} : new int[]{0xE6FFFFFF, 0xD1FFFFFF});
        sheet.setCornerRadius(dp(24));
        sheet.setStroke(Math.max(1, dp(.8f)), night ? 0x24FFFFFF : 0xFFFFFFFF);
        card.setBackground(sheet);
        card.setClipToOutline(true);
        box.addView(card);
        if (foot != null) {
            TextView f = text(foot, 13, Glass.soft(night), false);
            f.setPadding(dp(16), dp(7), dp(16), 0);
            box.addView(f);
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(22);
        into.addView(box, p);
        return card;
    }

    /** Bungkus baris dengan garis pemisah tipis di atasnya, kecuali baris pertama. */
    private LinearLayout slot(LinearLayout card) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (card.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(night ? 0x26FFFFFF : 0x1A000000);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(.6f)));
            p.leftMargin = dp(16);
            wrap.addView(line, p);
        }
        card.addView(wrap, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private Cell cell(LinearLayout card, String title, Runnable r) { return cell(card, title, 0, r); }

    private Cell cell(LinearLayout card, String title, int icon, Runnable r) {
        Cell c = new Cell();
        LinearLayout wrap = slot(card), line = row();
        line.setMinimumHeight(dp(54));
        line.setPadding(dp(16), dp(6), dp(12), dp(6));
        if (icon != 0) {
            ImageView tile = new ImageView(this);
            tile.setImageResource(icon);
            tile.setPadding(dp(6), dp(6), dp(6), dp(6));
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF5A5A62, 0xFF35353B});
            bg.setCornerRadius(dp(9));
            tile.setBackground(bg);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(32), dp(32));
            ip.rightMargin = dp(12);
            line.addView(tile, ip);
        }
        c.title = text(title, 17, Glass.ink(night), false);
        c.title.setSingleLine(true);
        c.title.setEllipsize(TextUtils.TruncateAt.END);
        c.value = text("", 16, Glass.soft(night), false);
        c.value.setSingleLine(true);
        c.value.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        c.value.setGravity(Gravity.END);
        c.value.setPadding(dp(12), 0, dp(4), 0);
        c.value.setVisibility(View.GONE);
        line.addView(c.title, new LinearLayout.LayoutParams(0, -2, 1));
        c.value.setMaxWidth(dp(190));
        line.addView(c.value, new LinearLayout.LayoutParams(-2, -2)); // nama di kiri mendapat semua sisa ruang
        ImageView go = new ImageView(this);
        go.setImageResource(R.drawable.ic_next);
        go.setImageTintList(ColorStateList.valueOf(night ? 0x66FFFFFF : 0x4D000000));
        line.addView(go, new LinearLayout.LayoutParams(dp(20), dp(20)));
        line.setForeground(new RippleDrawable(ColorStateList.valueOf(night ? 0x26FFFFFF : 0x14000000), null, new ColorDrawable(Color.WHITE)));
        line.setOnClickListener(v -> r.run());
        wrap.addView(line, new LinearLayout.LayoutParams(-1, -2));
        c.row = wrap;
        return c;
    }

    private static void value(Cell c, String s) {
        c.value.setText(s);
        c.value.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextSize(17);
        e.setTextColor(Glass.ink(night));
        e.setHintTextColor(Glass.soft(night));
        e.setBackground(null);
        e.setTypeface(regular);
        return e;
    }

    private EditText entry(LinearLayout card, String label, String hint, int type, Runnable pick) {
        LinearLayout wrap = slot(card), line = row();
        line.setPadding(dp(16), 0, dp(12), 0);
        TextView l = text(label, 17, Glass.ink(night), false);
        line.addView(l, new LinearLayout.LayoutParams(dp(96), -2));
        EditText e = input(hint, type);
        e.setSingleLine(true);
        e.setTextSize(16);
        e.setMinHeight(dp(52));
        e.setPadding(0, 0, dp(6), 0);
        e.setId(View.generateViewId());
        e.setTag(wrap);
        l.setLabelFor(e.getId());
        line.addView(e, new LinearLayout.LayoutParams(0, -2, 1));
        if (pick != null) {
            TextView b = text("Pilih", 16, Glass.link(night), true);
            b.setGravity(Gravity.CENTER);
            b.setContentDescription("Pilih " + label);
            b.setOnClickListener(v -> pick.run());
            Glass.pressable(b, dp(16), night);
            line.addView(b, new LinearLayout.LayoutParams(dp(60), dp(48)));
        }
        wrap.addView(line, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private Switch toggle(LinearLayout card, String label, String pref) {
        Switch c = new Switch(this);
        c.setText(label);
        c.setTextSize(17);
        c.setTextColor(Glass.ink(night));
        c.setTypeface(regular);
        c.setMinHeight(dp(52));
        c.setPadding(dp(16), 0, dp(14), 0);
        GradientDrawable dot = Glass.solid(Color.WHITE, dp(14));
        dot.setSize(dp(32), dp(24));
        c.setThumbDrawable(new InsetDrawable(dot, dp(2)));
        StateListDrawable track = new StateListDrawable();
        track.addState(new int[]{android.R.attr.state_checked}, track(Glass.GREEN));
        track.addState(new int[]{}, track(night ? 0xFF45454B : 0xFFD5D5DB));
        c.setTrackDrawable(track);
        c.setThumbTintList(null);
        c.setTrackTintList(null);
        c.setSwitchMinWidth(dp(60));
        c.setChecked(store.on(pref, !pref.equals("chat") && !pref.equals("switch") && !pref.equals("auto_skip")));
        c.setOnCheckedChangeListener((v, on) -> {
            store.p.edit().putBoolean(pref, on).apply();
            AgentService svc = AgentService.instance;
            if (pref.equals("bubble") && svc != null) svc.refreshBubble();
            if (pref.equals("free_only") && svc != null) svc.forget(); // jangan melanjutkan percakapan dengan AI yang lama
            if (pref.equals("switch") || pref.equals("free_only")) refresh();
        });
        slot(card).addView(c, new LinearLayout.LayoutParams(-1, -2));
        return c;
    }

    private GradientDrawable track(int color) {
        GradientDrawable d = Glass.solid(color, dp(14));
        d.setSize(dp(60), dp(28));
        return d;
    }

    /** Dialog bawaan dengan sudut membulat dan latar yang diburamkan bila HP mendukung. */
    private AlertDialog.Builder dialog(String title) { return new AlertDialog.Builder(this).setTitle(title); }

    private AlertDialog open(AlertDialog d) {
        Window w = d.getWindow();
        if (w != null) {
            float px = getResources().getDisplayMetrics().density;
            w.setBackgroundDrawable(new InsetDrawable(Glass.frost(night, 28 * px, px), dp(16)));
            if (Build.VERSION.SDK_INT >= 31) {
                w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                w.getAttributes().setBlurBehindRadius(dp(18));
            }
        }
        d.show();
        return d;
    }

    // ---------- Perilaku ----------

    private void show(boolean set) {
        save();
        home.setVisibility(set ? View.GONE : View.VISIBLE);
        settings.setVisibility(set ? View.VISIBLE : View.GONE);
        gear.setVisibility(set ? View.GONE : View.VISIBLE);
        composer.setVisibility(set ? View.GONE : View.VISIBLE);
        back.setVisibility(set ? View.VISIBLE : View.GONE);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(home.getWindowToken(), 0);
        if (set) openPart(""); else { refresh(); enter(home.getChildAt(0), false); }
    }

    @Override public void onBackPressed() {
        if (settings.getVisibility() == View.VISIBLE) goBack(); else super.onBackPressed();
    }

    private void goBack() { if (section.isEmpty()) show(false); else openPart(""); }

    @Override protected void onResume() {
        super.onResume();
        boolean stale = !shown.equals(store.provider().id) || s(key).equals(loadedKey) && !visibleKey().equals(loadedKey);
        if (stale) fill(); else refresh();
        if (store.p.contains("bubble_until")) { // tombol naga yang disembunyikan sementara muncul lagi
            store.p.edit().remove("bubble_until").apply();
            if (AgentService.instance != null) AgentService.instance.refreshBubble();
        }
    }

    private void refresh() {
        Store.Provider x = store.provider();
        boolean open = AgentService.instance != null, custom = x.id.equals("custom"), plan = store.plan(), managed = store.managed();
        boolean in = custom ? !s(base).isEmpty() : managed ? store.connected(x.id) : !usedKey().isEmpty(), chosen = !s(model).isEmpty();
        value(stepAccess, open ? "Aktif" : "Aktifkan");
        stepLogin.title.setText(x.name);
        value(stepLogin, in ? "Tersambung" : managed ? "Login" : "Sambungkan");
        value(stepModel, chosen ? "Dipilih" : "Pilih");
        boolean stuck = Phone.blocksOpening(this);
        value(stepOpen, stuck ? "Aktifkan" : "Aktif");
        value(opening, stuck ? "Nonaktif" : "Aktif");
        stepOpen.row.setVisibility(stuck ? View.VISIBLE : View.GONE);
        opening.row.setVisibility(Phone.xiaomi() ? View.VISIBLE : View.GONE);
        boolean ready = open && in && chosen && !stuck;
        setup.setVisibility(ready ? View.GONE : View.VISIBLE);
        orbText.setText(ready ? "Ketuk untuk bicara" : "Tinggal sedikit lagi");
        orb.setContentDescription(ready ? "Mulai bicara dengan XC27" : "Lanjutkan persiapan");
        chips.setVisibility(ready ? View.VISIBLE : View.GONE);
        chipModel.setText(s(model));
        chipSpeed.setText(SPEEDS[store.speed()].replace(" (bawaan)", ""));
        whoText.setText(ready ? "Siap dengan " + Store.nameOf(x.id) : "Persiapannya belum selesai");
        value(menuAi, in ? Store.nameOf(x.id) : "Belum tersambung");
        value(menuVoice, store.text("tts_voice_label").replace(" (perlu internet)", ""));
        value(menuWork, SPEEDS[store.speed()].replace(" (bawaan)", ""));
        value(menuCheck, !open || stuck ? "Perlu dicek" : "");
        value(access, open ? "Aktif" : "Nonaktif");
        value(ai, x.name);
        for (Store.Provider o : Store.PROVIDERS) {
            boolean has = o.id.equals("custom") && custom ? !s(base).isEmpty() : store.has(o.id);
            boolean used = o.id.equals(x.id), rests = store.smart() && store.resting(o.id);
            Cell row = accounts.get(o.id);
            value(row, !has ? "Sambungkan" : (rests ? "Istirahat" : used ? "Dipakai" : "Tersambung") + (store.smart() ? ", " + Store.TIERS[store.tier(o.id)].toLowerCase(java.util.Locale.ROOT) : ""));
            row.value.setTextColor(has && used && !rests ? (night ? Glass.GREEN : 0xFF1E8E3E) : Glass.soft(night));
        }
        value(speed, SPEEDS[store.speed()]);
        value(second, store.has("claude") && store.allowed("claude") ? SECONDS[secondNow()].replaceAll(" \\(.*", "") : "Mati");
        value(asking, store.p.getInt("ask_level", 0) == 0 ? "Penting saja" : "Setiap yang berisiko");
        String label = store.text("tts_voice_label");
        value(voice, label.isEmpty() ? "Bawaan" : label);
        value(loud, AgentService.volume(store) == 0 ? "Bisu" : AgentService.volume(store) + "%");
        value(pitch, PITCHES[store.p.getInt("tts_pitch", 1)]);
        value(rate, RATES[store.p.getInt("tts_rate", 1)]);
        value(liveVoice, liveName(store.text("live_voice")));
        value(liveMind, MINDS[store.liveMind()]);
        liveMind.row.setVisibility(store.has("gemini") ? View.VISIBLE : View.GONE);
        liveVoice.row.setVisibility(store.has("gemini") ? View.VISIBLE : View.GONE);
        value(cursor, CURSORS[store.p.getInt("cursor", 2)]);
        boolean kept = !managed && !store.key().isEmpty() && !replacing;
        keyRow.setVisibility(managed || kept ? View.GONE : View.VISIBLE);
        keySaved.row.setVisibility(kept ? View.VISIBLE : View.GONE);
        value(keySaved, "Disembunyikan");
        value(account, plan && in ? store.text("chatgpt_email") : "");
        account.title.setText(managed ? in ? "Akun" : plan ? "Continue with ChatGPT" : "Login dengan Hugging Face" : "Ambil API key " + x.name.replace(" (API key)", ""));
        account.row.setVisibility(custom ? View.GONE : View.VISIBLE);
        baseRow.setVisibility(custom ? View.VISIBLE : View.GONE);

        recent.removeAllViews();
        List<String> l = store.recent();
        boolean first = l.isEmpty();
        recentHead.setText(first ? "Coba salah satu" : "Tugas terakhir");
        recentClear.setVisibility(first ? View.GONE : View.VISIBLE);
        if (first) l = java.util.Arrays.asList("Buka YouTube dan cari lagu tidur", "Pasang alarm jam 5 pagi", "Cari artikel tentang manfaat tidur, lalu ringkas");
        for (String r : l.subList(0, Math.min(4, l.size())))
        {
            Cell c = cell(recent, r, () -> { task.setText(r); task.setSelection(task.length()); });
            if (!first) ((LinearLayout) c.row).getChildAt(((LinearLayout) c.row).getChildCount() - 1).setOnLongClickListener(v -> { forgetOne(r); return true; });
        }
        reflect();
    }

    /** Key yang tersimpan tidak pernah dimuat ke layar; kolomnya hanya untuk mengetik key baru. */
    private String visibleKey() { return ""; }
    private String usedKey() { return s(key).isEmpty() ? store.key() : s(key); }
    private boolean replacing;

    /** Isi kolom dari setelan penyedia yang sedang dipilih. */
    private void fill() {
        shown = store.provider().id;
        loadedKey = visibleKey();
        replacing = false;
        base.setText(store.base());
        key.setText(loadedKey);
        model.setText(store.model());
        backup.setText(store.backup());
        refresh();
    }

    @Override protected void onPause() { super.onPause(); save(); }

    private void save() {
        String id = shown;
        SharedPreferences.Editor e = store.p.edit();
        if (id.equals("custom")) e.putString("base_custom", s(base));
        e.putString("task", s(task)).putString("model_" + id, s(model)).putString("backup_" + id, s(backup))
                .putString("about", s(about)).putString("wake", s(wake)).apply();
        if (store.managed() || s(key).equals(loadedKey) || !shown.equals(store.provider().id)) return;
        if (store.setKey(s(key))) { key.setText(""); replacing = false; }
        else toast("API key tidak bisa disimpan di HP ini.");
    }

    private static String s(EditText e) { return e.getText().toString().trim(); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    /** Izin khusus Xiaomi. Tanpa ini perintah "buka aplikasi" gagal tanpa pesan. */
    private void openPopup() {
        open(dialog("Izin buka aplikasi").setMessage("Xiaomi memblokir XC27 membuka aplikasi lain sampai kamu mengizinkannya.\n\nDi layar berikutnya, cari \"Tampilkan jendela pop-up saat berjalan di latar belakang\" (namanya bisa sedikit berbeda), lalu pilih Selalu izinkan.")
                .setPositiveButton("Buka pengaturan", (d, i) -> {
                    try { startActivity(Phone.permissions(this)); }
                    catch (ActivityNotFoundException | SecurityException x) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
                }).setNegativeButton("Batal", null).create());
    }

    private void openAccess() { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }

    private void connectOrSettings() {
        show(true);
        openPart(ACCOUNTS);
    }

    /** Geser untuk mengatur, lepas untuk mendengar contohnya. */
    private void pickVolume() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(4));
        int now = AgentService.volume(store);
        TextView shown = text(now + "%", 30, Glass.ink(night), true);
        shown.setGravity(Gravity.CENTER);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(100);
        bar.setProgress(now);
        bar.setContentDescription("Volume suara asisten");
        bar.setMinimumHeight(dp(48));
        bar.setProgressTintList(ColorStateList.valueOf(Glass.ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(Glass.ACCENT));
        TextView note = text("Hanya suara XC27. Volume video dan musik tidak berubah.", 14, Glass.soft(night), false);
        note.setGravity(Gravity.CENTER);
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int v, boolean user) {
                shown.setText(v == 0 ? "Bisu" : v + "%");
                store.p.edit().putInt("voice_volume", v).apply();
                AgentService.volumeChanged(store);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {
                if (b.getProgress() > 0) hearVoice();
            }
        });
        box.addView(shown);
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(-1, -2);
        wide.topMargin = dp(8);
        box.addView(bar, wide);
        box.addView(note);
        AlertDialog d = dialog("Volume suara asisten").setView(box).setPositiveButton("Selesai", null).create();
        d.setOnDismissListener(x -> refresh());
        open(d);
    }

    private static final String[] PITCHES = {"Rendah", "Normal", "Tinggi"}, RATES = {"Pelan", "Normal", "Cepat", "Sangat cepat"};
    private static final String[][] LIVE_VOICES = {{"", "Bawaan"}, {"Kore", "Kore, tegas"}, {"Puck", "Puck, ceria"}, {"Charon", "Charon, informatif"}, {"Fenrir", "Fenrir, bersemangat"},
            {"Leda", "Leda, muda"}, {"Aoede", "Aoede, ringan"}, {"Sulafat", "Sulafat, hangat"}, {"Achernar", "Achernar, lembut"}, {"Achird", "Achird, ramah"}, {"Gacrux", "Gacrux, dewasa"}, {"Algenib", "Algenib, serak"}};

    private static String liveName(String id) {
        for (String[] x : LIVE_VOICES) if (x[0].equals(id)) return x[1];
        return id;
    }

    /** Tiap pilihan langsung diperdengarkan; dialog ditutup sendiri oleh pengguna. */
    private void tone(String title, String[] options, String pref) {
        open(dialog(title).setSingleChoiceItems(options, store.p.getInt(pref, 1), (d, i) -> {
            store.p.edit().putInt(pref, i).apply();
            refresh();
            hearVoice();
        }).setPositiveButton("Selesai", null).create());
    }

    private void hearVoice() {
        if (AgentService.instance != null) AgentService.instance.preview(); else toast("Aktifkan izin Aksesibilitas untuk mendengar contohnya.");
    }

    private void pickVoice() {
        AgentService svc = AgentService.instance;
        if (svc == null) { toast("Aktifkan dulu izin Aksesibilitas untuk XC27."); return; }
        java.util.List<android.speech.tts.Voice> l = svc.voices();
        AlertDialog.Builder d = dialog("Suara XC27").setPositiveButton("Selesai", null).setNeutralButton("Tambah suara", (x, i) -> {
            try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); } catch (ActivityNotFoundException e) { toast("Buka Setelan HP, lalu cari: teks ke ucapan."); }
        });
        if (l.isEmpty()) { open(d.setMessage("Belum ada pilihan suara bahasa Indonesia di HP ini. Tekan Tambah suara, pilih mesin Google, lalu unduh data suara Indonesia.").create()); return; }
        String[] names = new String[l.size()];
        int now = -1;
        for (int i = 0; i < names.length; i++) {
            names[i] = "Suara " + (i + 1) + (l.get(i).isNetworkConnectionRequired() ? " (perlu internet)" : "");
            if (l.get(i).getName().equals(store.text("tts_voice"))) now = i;
        }
        open(d.setSingleChoiceItems(names, now, (x, i) -> {
            store.p.edit().putString("tts_voice", l.get(i).getName()).putString("tts_voice_label", names[i]).apply();
            refresh();
            svc.preview();
        }).create());
    }

    private static final String[] MINDS = {"Paling cepat", "Pintar", "Terpintar"};

    private void pickLiveMind() {
        open(dialog("Kecerdasan Live Gemini").setSingleChoiceItems(new String[]{"Paling cepat, untuk perintah sederhana", "Pintar", "Terpintar, untuk tugas banyak langkah"}, store.liveMind(), (d, i) -> {
            store.p.edit().putInt("live_mind", i).apply();
            refresh();
            d.dismiss();
            toast("Dipakai saat mode Live berikutnya.");
        }).create());
    }

    private void pickLiveVoice() {
        String[] names = new String[LIVE_VOICES.length];
        int now = 0;
        for (int i = 0; i < names.length; i++) { names[i] = LIVE_VOICES[i][1]; if (LIVE_VOICES[i][0].equals(store.text("live_voice"))) now = i; }
        open(dialog("Suara Live Gemini").setSingleChoiceItems(names, now, (d, i) -> {
            store.p.edit().putString("live_voice", LIVE_VOICES[i][0]).apply();
            refresh();
            d.dismiss();
            toast("Dipakai saat mode Live berikutnya.");
        }).create());
    }

    private void choose(String title, String[] options, String pref) {
        int now = pref.equals("speed") ? store.speed() : store.p.getInt(pref, 2);
        open(dialog(title).setSingleChoiceItems(options, now, (d, i) -> {
            store.p.edit().putInt(pref, i).apply();
            refresh();
            d.dismiss();
        }).create());
    }

    private static final String[] SECONDS = {"Mati", "Claude Fable 5.2 (terpintar)", "Claude Opus 5.6", "Claude Sonnet 5.6 (hemat)"};
    private int secondNow() {
        for (int i = 1; i < Store.MINDS2.length; i++) if (Store.MINDS2[i].equals(store.text("advisor"))) return i;
        return 0;
    }

    /** AI utama mengerjakan langkah biasa; otak kedua hanya dipanggil di saat yang menentukan. */
    private void pickSecond() {
        if (!store.allowed("claude")) {
            payFor("claude", this::pickSecond);
            return;
        }
        if (!store.has("claude")) {
            open(dialog("Otak kedua").setMessage("Claude menyusun rencana, membantu saat AI utamamu macet, dan memeriksa hasil akhirnya. Paling banyak 8 kali per tugas.\n\nSimpan dulu API key Claude: buka AI, pilih penyedia Anthropic Claude, lalu tempel key-nya. Setelah itu kamu boleh kembali memilih AI utamamu.")
                    .setPositiveButton("Mengerti", null).create());
            return;
        }
        open(dialog("Otak kedua").setSingleChoiceItems(SECONDS, secondNow(), (d, i) -> {
            store.p.edit().putString("advisor", Store.MINDS2[i]).apply();
            refresh();
            d.dismiss();
        }).create());
    }

    private void pickAsking() {
        open(dialog("Minta izin").setSingleChoiceItems(new String[]{"Penting saja: kirim, bayar, hapus, dan izin HP", "Setiap tindakan yang berisiko"}, store.p.getInt("ask_level", 0), (d, i) -> {
            store.p.edit().putInt("ask_level", i).apply();
            refresh();
            d.dismiss();
        }).create());
    }

    private void manageKey() {
        Store.Provider x = store.provider();
        open(dialog("API key " + Store.nameOf(x.id)).setItems(new String[]{"Ganti", "Hapus dari HP ini"}, (d, i) -> {
            if (i == 0) {
                replacing = true;
                refresh();
                key.requestFocus();
                getSystemService(InputMethodManager.class).showSoftInput(key, 0);
                return;
            }
            store.setKey("");
            fill();
            toast("API key dihapus. Kalau pernah bocor, hapus juga di situs " + Store.nameOf(x.id) + ".");
        }).setNegativeButton("Batal", null).create());
    }

    private void chooseProvider() {
        ArrayAdapter<Store.Provider> list = new ArrayAdapter<Store.Provider>(this, android.R.layout.simple_list_item_2, android.R.id.text1, Store.PROVIDERS) {
            @Override public View getView(int i, View old, android.view.ViewGroup into) { return priced(super.getView(i, old, into), getItem(i).name, Store.price(getItem(i).id)); }
        };
        open(dialog("Pakai AI yang mana?").setAdapter(list, (d, i) -> {
            save();
            String id = Store.PROVIDERS[i].id;
            payFor(id, () -> { store.select(id); fill(); });
        }).create());
    }

    /** Baris dua tingkat: nama, lalu keterangan biayanya. */
    private View priced(View v, String name, String price) {
        TextView a = v.findViewById(android.R.id.text1), b = v.findViewById(android.R.id.text2);
        a.setText(name);
        b.setText(price);
        b.setTextColor(price.startsWith("Gratis untuk") || price.equals("Gratis") ? Glass.GREEN : price.startsWith("Berbayar") ? Glass.link(night) : Glass.soft(night));
        return v;
    }

    /** AI berbayar baru dipakai setelah diizinkan sekali untuk AI itu. */
    private void payFor(String id, Runnable go) {
        if (store.allowed(id)) { go.run(); return; }
        open(dialog(Store.nameOf(id) + " berbayar").setMessage("Setiap tugas memotong saldo di akunmu. Izinkan XC27 memakainya?")
                .setPositiveButton("Izinkan", (d, i) -> { store.p.edit().putBoolean("pay_ok_" + id, true).apply(); go.run(); })
                .setNegativeButton("Batal", null).create());
    }

    private void tapAccount(Store.Provider x) {
        save();
        boolean custom = x.id.equals("custom");
        if (!store.has(x.id)) {
            payFor(x.id, () -> {
                store.select(x.id);
                fill();
                if (custom) toast("Isi alamatnya di bagian Sedang dipakai."); else connect();
            });
            return;
        }
        String redo = Store.managed(x.id) ? "Login ulang" : custom ? "Ubah alamat" : "Ganti API key";
        open(dialog(x.name).setItems(new String[]{"Pakai AI ini", redo, "Putuskan", "Tingkat: " + Store.TIERS[store.tier(x.id)]}, (d, i) -> {
            if (i == 3) {
                open(dialog("Tingkat " + Store.nameOf(x.id)).setSingleChoiceItems(new String[]{"Langganan (dipakai pertama)", "Murah (kedua)", "Gratis (terakhir)"}, store.tier(x.id), (e, t) -> {
                    store.p.edit().putInt("tier_" + x.id, t).apply();
                    e.dismiss();
                    refresh();
                }).create());
                return;
            }
            if (i == 0 && !store.allowed(x.id)) { payFor(x.id, () -> { store.select(x.id); fill(); if (s(model).isEmpty()) autoModel(); }); return; }
            if (i < 2) { store.select(x.id); fill(); }
            if (i == 0 && s(model).isEmpty()) autoModel();
            if (i == 1) { if (x.id.equals("chatgpt")) signIn(x.id); else if (Store.managed(x.id)) signInHf(x.id); else if (!custom) connect(); }
            if (i == 2) {
                if (Store.managed(x.id)) { leave(x.id, false); return; }
                store.disconnect(x.id);
                fill();
            }
        }).create());
    }

    /** Setelah kembali dari halaman API key yang dibuka lewat Sambungkan: pakai langsung key yang baru disalin. */
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) loginReturned();
        if (!focus || awaiting.isEmpty() || !awaiting.equals(store.provider().id)) return;
        ClipboardManager clip = getSystemService(ClipboardManager.class);
        ClipData data = clip.getPrimaryClip();
        CharSequence raw = data == null || data.getItemCount() == 0 ? null : data.getItemAt(0).getText();
        String found = raw == null ? "" : raw.toString().trim();
        if (!looksLikeKey(awaiting, found) || found.equals(store.key())) return;
        awaiting = "";
        if (!store.setKey(found)) { toast("API key tidak bisa disimpan di HP ini."); return; }
        clip.clearPrimaryClip(); // jangan biarkan key tertinggal di papan klip
        fill();
        autoModel();
    }

    /** Setelah tersambung: ambil daftar model, pilih yang paling cocok, sekaligus membuktikan key-nya berfungsi. */
    private void autoModel() {
        String id = shown, b = s(base), typed = usedKey();
        boolean managed = store.managed();
        toast("Memeriksa sambungan…");
        new Thread(() -> {
            String r = Native.models(b, managed ? store.freshKey(id) : typed);
            runOnUiThread(() -> {
                if (isDestroyed() || !id.equals(shown)) return;
                String chosen = null;
                try {
                    JSONArray a = new JSONObject(r).optJSONArray("models");
                    if (a != null) {
                        String[] names = new String[a.length()];
                        for (int i = 0; i < names.length; i++) names[i] = a.getString(i);
                        chosen = Pick.best(id, names);
                    }
                } catch (JSONException ignored) {}
                if (chosen == null) { showModels(r, model); return; } // gagal atau tidak yakin: tampilkan pesan atau daftarnya
                if (s(model).isEmpty()) model.setText(chosen);
                save();
                refresh();
                toast("Siap dipakai dengan " + s(model) + ".");
            });
        }).start();
    }

    static boolean looksLikeKey(String id, String s) {
        if (!s.matches("[A-Za-z0-9._\\-]{20,300}")) return false;
        switch (id) {
            case "gemini": return s.startsWith("AIza") || s.startsWith("AQ.");
            case "claude": return s.startsWith("sk-ant-");
            case "openai": return s.startsWith("sk-") && !s.startsWith("sk-ant-");
            case "grok": return s.startsWith("xai-");
            default: return s.startsWith("sk-");
        }
    }

    private void connect() {
        Store.Provider x = store.provider();
        if (store.managed()) { account(); return; }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(x.keyUrl)));
            awaiting = x.id;
            toast("Login, buat API key, lalu salin. Kembali ke sini dan XC27 akan mengisinya.");
        } catch (ActivityNotFoundException e) {
            toast("Tidak bisa membuka browser.");
        }
    }

    /** Mencari tahu apakah klik yang meleset berasal dari HP atau dari AI. */
    private void testAim() {
        save();
        AgentService svc = AgentService.instance;
        if (svc == null) { toast("Aktifkan dulu izin Aksesibilitas untuk XC27."); return; }
        Aim board = new Aim(this);
        FrameLayout root = (FrameLayout) home.getParent();
        board.setElevation(dp(20));
        root.addView(board, new FrameLayout.LayoutParams(-1, -1));
        StringBuilder out = new StringBuilder("Tes klik XC27 " + version() + ", Android " + Build.VERSION.RELEASE + ", " + Build.MODEL + "\n");
        boolean[] good = {true, true};
        Runnable end = () -> {
            root.removeView(board);
            out.append(!good[0] ? "\n\nSentuhan di HP ini tidak tepat. Kirim hasil ini ke pembuat XC27."
                    : !good[1] ? "\n\nSentuhannya tepat, tapi AI salah membaca posisi. Coba model lain yang lebih kuat, lalu tes lagi."
                    : "\n\nKeduanya tepat. Kalau tugas masih salah klik, penyebabnya pilihan AI atau halaman yang berubah: kirim Riwayat langkahnya.");
            open(dialog("Hasil tes klik").setMessage(out).setPositiveButton("Salin", (d, i) -> copy(out.toString())).setNegativeButton("Tutup", null).create());
        };
        board.post(() -> {
            boolean started = svc.aim(board, (ok, line) -> {
                if (isDestroyed()) return;
                if (line.isEmpty()) { end.run(); return; }
                if (!ok) good[line.startsWith("Sentuhan") ? 0 : 1] = false;
                out.append(ok ? "\n✓ " : "\n✗ ").append(line);
            });
            if (!started) { root.removeView(board); toast("Agen masih berjalan."); }
        });
    }

    /** Tiap langkah tugas terakhir, untuk mencari tahu di mana ia salah. */
    private void showLogs() {
        JSONArray l = new Diary(this).logs();
        if (l.length() == 0) { toast("Belum ada tugas yang dicatat."); return; }
        String[] names = new String[l.length()];
        for (int i = 0; i < names.length; i++) names[i] = l.optJSONObject(i).optString("task");
        open(dialog("Riwayat langkah").setItems(names, (d, i) -> {
            JSONObject o = l.optJSONObject(i);
            String out = "XC27 " + version() + ", Android " + Build.VERSION.RELEASE + ", " + Build.MODEL + "\nAI: " + store.model()
                    + "\nTugas: " + o.optString("task") + "\n\n" + o.optString("steps") + "\nAkhir: " + o.optString("end");
            open(dialog("Langkahnya").setMessage(out).setPositiveButton("Salin", (x, k) -> copy(out)).setNegativeButton("Tutup", null).create());
        }).setNegativeButton("Tutup", null).create());
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return "?"; }
    }

    private void diagnose() {
        save();
        AgentService svc = AgentService.instance;
        if (svc == null) { toast("Aktifkan dulu izin Aksesibilitas untuk XC27."); return; }
        toast("Mengetes… tunggu sebentar dan jangan pindah layar.");
        StringBuilder out = new StringBuilder("XC27 " + version() + " di Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL + "\n");
        boolean started = svc.diagnose((ok, line) -> {
            if (isDestroyed()) return;
            out.append(ok ? "\n✓ " : "\n✗ ").append(line);
            if (!line.startsWith("AI") && !line.startsWith("Tes berhenti")) return;
            open(dialog("Hasil tes").setMessage(out).setPositiveButton("Salin", (d, i) -> copy(out.toString()))
                    .setNegativeButton("Tutup", null).create());
        });
        if (!started) toast("Agen masih berjalan.");
    }

    private void run() {
        save();
        AgentService svc = AgentService.instance;
        if (svc == null) { toast("Aktifkan dulu izin Aksesibilitas untuk XC27."); return; }
        if (s(task).isEmpty()) { toast("Tulis tugasnya dulu."); return; }
        if (!store.ready()) { toast("Sambungkan AI, lalu pilih model."); return; }
        if (!svc.start(s(task))) toast("Agen masih berjalan.");
    }

    private void pickModel(EditText target) {
        save();
        if (s(base).isEmpty() || (store.managed() ? !store.connected(shown) : usedKey().isEmpty() && !shown.equals("custom"))) { toast("Sambungkan AI dulu."); return; }
        toast("Mengambil daftar model…");
        String b = s(base), typed = usedKey();
        boolean managed = store.managed();
        String id = shown;
        new Thread(() -> {
            String r = Native.models(b, managed ? store.freshKey(id) : typed);
            runOnUiThread(() -> { if (!isDestroyed()) showModels(r, target); });
        }).start();
    }

    private void showModels(String json, EditText target) {
        AlertDialog.Builder d = new AlertDialog.Builder(this);
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("error")) {
                open(d.setTitle("Gagal").setMessage(o.getString("error")).setPositiveButton("Tutup", null).create());
                return;
            }
            JSONArray a = o.getJSONArray("models");
            String[] names = new String[a.length()];
            for (int i = 0; i < names.length; i++) names[i] = a.getString(i);
            if (names.length == 0) open(d.setMessage("Terhubung, tapi tidak ada model yang tersedia.").setPositiveButton("Tutup", null).create());
            else chooser(d, names, target);
        } catch (JSONException e) {
            toast("Balasan tidak terbaca: " + e.getMessage());
        }
    }

    private void chooser(AlertDialog.Builder d, String[] all, EditText target) {
        final String[] names = all.clone();
        java.util.Arrays.sort(names);
        String from = store.provider().id;
        ArrayAdapter<String> list = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_2, android.R.id.text1, new ArrayList<>(java.util.Arrays.asList(names))) {
            @Override public View getView(int i, View old, android.view.ViewGroup into) { return priced(super.getView(i, old, into), getItem(i), Store.price(from, getItem(i))); }
        };
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText find = input("Cari model, misalnya: gemini", PLAIN);
        find.setPadding(dp(4), dp(8), dp(4), dp(8));
        find.setMinHeight(dp(48));
        find.setSingleLine(true);
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setAdapter(list);
        box.addView(find);
        box.addView(lv);
        AlertDialog dlg = d.setTitle("Pilih model").setView(box).create();
        lv.setOnItemClickListener((p, v, i, id) -> { target.setText(list.getItem(i)); save(); refresh(); dlg.dismiss(); });
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                String q = e.toString().trim().toLowerCase(Locale.ROOT);
                list.clear();
                for (String n : names) if (n.toLowerCase(Locale.ROOT).contains(q)) list.add(n);
            }
        });
        open(dlg);
    }

    /** Akun yang loginnya resmi disediakan untuk aplikasi seperti ini: ChatGPT dan Hugging Face. */
    private void account() {
        String id = store.provider().id;
        boolean gpt = store.plan();
        if (!store.connected(id)) {
            if (!gpt) { signInHf(id); return; }
            if (store.on("chatgpt_told", false)) { signIn(id); return; }
            open(dialog("Memakai paket ChatGPT kamu").setMessage("Permintaan AI dari XC27 akan memakai jatah paket ChatGPT kamu, sama seperti saat kamu memakai ChatGPT. Pemakaian dan izinnya bisa dilihat atau dicabut di pengaturan ChatGPT.\n\nXC27 tidak bisa membaca percakapan ChatGPT kamu.")
                    .setPositiveButton("Lanjut", (d, i) -> { store.p.edit().putBoolean("chatgpt_told", true).apply(); signIn(id); })
                    .setNegativeButton("Batal", null).create());
            return;
        }
        open(dialog(gpt ? "Akun ChatGPT" : "Akun Hugging Face").setItems(new String[]{"Kelola pemakaian", "Login ulang", "Pakai akun lain", "Keluar"}, (d, i) -> {
            if (i == 0) browse(gpt ? "https://chatgpt.com/" : "https://huggingface.co/settings/billing", null);
            if (i == 1) { if (gpt) signIn(id); else signInHf(id); }
            if (i > 1) leave(id, i == 2);
        }).create());
    }

    private void leave(String id, boolean other) {
        toast("Mengeluarkan akun…");
        new Thread(() -> {
            boolean ok = store.logout(id);
            if (other) store.forgetClient(id);
            runOnUiThread(() -> {
                toast(ok ? "Sudah keluar." : "Sudah keluar dari HP ini, tapi pencabutan izinnya belum terkonfirmasi. Cabut XC27 di pengaturan akunnya.");
                if (isDestroyed()) return;
                refresh();
                if (other) signIn(id);
            });
        }).start();
    }

    private boolean browse(String url, Bundle extras) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            // Pakai browser bawaan, jangan sampai aplikasi lain ikut menangkap halaman loginnya.
            i.setPackage(Phone.browser(this));
            startActivity(extras == null ? i : i.putExtras(extras));
            return true;
        } catch (ActivityNotFoundException e) {
            toast("Tidak bisa membuka browser.");
            return false;
        }
    }

    private void signInHf(String id) {
        open(dialog("Login Hugging Face").setItems(new String[]{"Lewat browser HP ini", "Pakai kode, dari perangkat mana pun"}, (d, i) -> {
            if (i == 0) signIn(id); else signInCode(id);
        }).create());
    }

    /** Login dengan kode: tidak perlu browser di HP ini. */
    private void signInCode(String id) {
        toast("Meminta kode login…");
        new Thread(() -> {
            String error = null;
            AlertDialog[] shown = new AlertDialog[1];
            try {
                JSONObject o = new JSONObject(Native.hfCode(store.savedClient(id)));
                if (o.has("error")) error = o.getString("error");
                else {
                    String url = o.getString("url"), code = o.getString("code");
                    runOnUiThread(() -> {
                        if (isDestroyed()) { Native.loginCancel(); return; }
                        shown[0] = dialog("Kode: " + code).setMessage("1. Buka " + url + " di HP ini atau perangkat lain.\n2. Masukkan kode di atas, lalu setujui.\n\nXC27 tersambung sendiri setelah itu. Masukkan hanya kode yang kamu minta sendiri di sini.")
                                .setPositiveButton("Salin dan buka", null).setNegativeButton("Batal", (d, i) -> Native.loginCancel())
                                .setCancelable(false).create();
                        open(shown[0]);
                        // Dipasang setelah tampil supaya kodenya tetap terlihat saat kembali dari browser.
                        shown[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { copy(code); browse(url, new Bundle()); });
                    });
                    o = new JSONObject(Native.hfCodeWait());
                    if (o.optBoolean("cancelled")) { runOnUiThread(() -> { if (shown[0] != null && !isDestroyed()) shown[0].dismiss(); }); return; }
                    if (o.has("error")) error = o.getString("error");
                    else if (!store.saveSession(id, o.getJSONObject("session"))) error = "Sesi login tidak bisa disimpan di HP ini.";
                    else store.select(id);
                }
            } catch (JSONException e) {
                error = "Balasan login tidak terbaca.";
            }
            final String problem = error;
            runOnUiThread(() -> {
                toast(problem == null ? "Login berhasil." : problem);
                if (isDestroyed()) return;
                if (shown[0] != null) shown[0].dismiss();
                if (problem != null) return;
                fill();
                if (s(model).isEmpty()) autoModel();
            });
        }).start();
    }

    /** Halaman login yang sedang ditunggu, atau "". Statis supaya tetap ada saat layar ini dibuat ulang. */
    private static volatile String pendingUrl = "";
    private static volatile long pendingAt;
    private AlertDialog waiting;

    /** Kembali dari browser tapi login belum selesai: callback bisa ditempel sendiri. */
    private void loginReturned() {
        if (pendingUrl.isEmpty() || android.os.SystemClock.elapsedRealtime() - pendingAt < 3000) return;
        ClipData data = getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence c = data == null || data.getItemCount() == 0 ? null : data.getItemAt(0).getText();
        if (c != null && c.toString().trim().matches("http://127\\.0\\.0\\.1:\\d+/\\S*[?&]state=\\S+")) {
            getSystemService(ClipboardManager.class).clearPrimaryClip();
            pasteLogin(c.toString());
            return;
        }
        setup.postDelayed(() -> {
            if (pendingUrl.isEmpty() || isDestroyed() || !hasWindowFocus() || waiting != null && waiting.isShowing()) return;
            waiting = dialog("Menunggu login").setMessage("Kalau sudah menyetujui, tunggu sebentar.\n\nKalau halaman terakhir di browser gagal dibuka, salin alamatnya (diawali http://127.0.0.1), lalu tekan Tempel alamat.")
                    .setPositiveButton("Tempel alamat", (d, i) -> {
                        EditText e = input("http://127.0.0.1…", PLAIN);
                        open(dialog("Tempel alamat dari browser").setView(e).setPositiveButton("Lanjut", (d2, k) -> pasteLogin(s(e))).setNegativeButton("Batal", null).create());
                    })
                    .setNeutralButton("Buka lagi", (d, i) -> browse(pendingUrl, null))
                    .setNegativeButton("Batalkan", (d, i) -> { pendingUrl = ""; Native.loginCancel(); }).create();
            open(waiting);
        }, 1500);
    }

    private void pasteLogin(String address) {
        new Thread(() -> {
            String bad;
            try { bad = new JSONObject(Native.loginPaste(address)).optString("error"); } catch (JSONException e) { bad = "Balasan login tidak terbaca."; }
            if (!bad.isEmpty()) { String why = bad; runOnUiThread(() -> toast(why)); }
        }).start();
    }

    /** Alasan gagal ditampilkan sampai ditutup, bukan sekadar pesan sekilas. */
    private void loginFailed(String id, String why) {
        String full = "Login " + Store.nameOf(id) + " gagal: " + why;
        open(dialog("Login belum berhasil").setMessage(why + "\n\nCoba dari awal akan mendaftarkan ulang XC27 ke akunmu.")
                .setPositiveButton("Coba dari awal", (d, i) -> { store.forgetClient(id); signIn(id); })
                .setNeutralButton("Salin pesan", (d, i) -> copy(full))
                .setNegativeButton("Tutup", null).create());
    }

    private void signIn(String id) { signIn(id, false); }

    /** again: percobaan kedua yang dimulai sendiri setelah kode login ditolak. */
    private void signIn(String id, boolean again) {
        LoginService.start(this);
        boolean gpt = id.equals("chatgpt");
        toast("Membuka halaman login…");
        new Thread(() -> {
            String error = null;
            boolean retry = false;
            try {
                JSONObject o = new JSONObject(gpt ? Native.chatgptStart(store.savedClient(id), store.host()) : Native.hfStart(store.savedClient(id)));
                if (o.has("error")) error = o.getString("error");
                else {
                    String url = o.getString("url");
                    pendingUrl = url;
                    pendingAt = android.os.SystemClock.elapsedRealtime();
                    runOnUiThread(() -> {
                        Bundle tab = new Bundle();
                        tab.putBinder("android.support.customtabs.extra.SESSION", null);
                        browse(url, tab);
                    });
                    o = new JSONObject(gpt ? Native.chatgptWait() : Native.hfWait());
                    if (o.optBoolean("cancelled")) { if (pendingUrl.isEmpty()) LoginService.stop(this); return; } // selain itu login baru sudah menggantikannya
                    pendingUrl = "";
                    if (o.optBoolean("again")) { store.keepClient(id, o.optString("client_id")); retry = !again; }
                    if (o.has("error")) error = o.getString("error");
                    else if (!store.saveSession(id, o.getJSONObject("session"))) error = "Sesi login tidak bisa disimpan di HP ini.";
                    else store.select(id);
                }
            } catch (JSONException e) {
                error = "Balasan login tidak terbaca.";
            }
            final String problem = error;
            final boolean once = retry;
            LoginService.stop(this);
            runOnUiThread(() -> {
                if (waiting != null) { waiting.dismiss(); waiting = null; }
                if (problem == null) toast("Login berhasil.");
                if (isDestroyed()) { if (problem != null) toast(problem); return; }
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                if (once) { toast("Kode login sudah tidak berlaku. Mencoba sekali lagi…"); setup.postDelayed(() -> { if (!isDestroyed()) signIn(id, true); }, 900); return; }
                if (problem != null) { loginFailed(id, problem); return; }
                fill();
                if (s(model).isEmpty()) autoModel();
            });
        }).start();
    }

    private void listen() {
        try {
            startActivityForResult(VoiceActivity.intent(AgentService.words()), 1);
        } catch (ActivityNotFoundException e) {
            toast("HP ini tidak punya layanan pengenal suara.");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        String heard = VoiceActivity.read(res, data);
        if (req == 1 && heard != null) task.setText(heard);
    }
}
