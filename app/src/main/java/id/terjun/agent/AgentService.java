package id.terjun.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.AlarmClock;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mata dan tangan agen: membaca layar, mengetuk, mengetik. Keputusan dibuat di Rust. */
public class AgentService extends AccessibilityService {
    static volatile AgentService instance;
    private static final int MAX_STEPS = 60, MAX_EDIT_STEPS = 150, MAX_ELEMENTS = 150;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean stop;
    /** Panel "Sela" sedang terbuka: agen menunggu dan rencananya dibuang. */
    private volatile boolean paused;
    private volatile int interruptions;
    private final List<String> notes = new ArrayList<>();
    /** Sesi terakhir, disimpan supaya tugas bisa dilanjutkan. Hanya diubah saat agen menganggur atau oleh worker. */
    private volatile long session;
    private volatile Thread worker;
    private volatile long lastEvent;
    private volatile Rect screen = new Rect(0, 0, 1, 1);
    private WindowManager wm;
    private TextToSpeech tts;
    private volatile boolean ttsReady;

    // Hanya disentuh dari thread utama.
    private DragBar bar;
    private TextView barText;
    private View bubble, dialogView;
    private Answer dialogAnswer, voiceAnswer;

    private static final class El {
        AccessibilityNodeInfo node; String label, kind, hint = "", range = ""; Rect box; boolean password, act, keep, lost;
    }

    @Override protected void onServiceConnected() {
        wm = getSystemService(WindowManager.class);
        instance = this;
        Store.watchCrashes(this);
        volumeChanged(new Store(this));
        tts = new TextToSpeech(this, s -> {
            if (s != TextToSpeech.SUCCESS || tts == null) return;
            tune();
            ttsReady = true;
        });
        refreshBubble();
        loadApps();
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED) lastClick = SystemClock.uptimeMillis();
        CharSequence p = e.getPackageName(); // bar milik sendiri tidak dihitung sebagai perubahan layar
        if (p == null || !getPackageName().contentEquals(p)) lastEvent = SystemClock.uptimeMillis();
        autoSkip(p);
    }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(Intent i) { shutdown(); return super.onUnbind(i); }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }

    private void shutdown() {
        instance = null;
        halt();
        earsStop(null);
        cancelDialog();
        remove(bar); bar = null;
        remove(pointer); pointer = null;
        remove(bubble); bubble = null;
        closeMenu();
        if (!running.get()) { Native.free(session); session = 0; }
        if (tts != null) { tts.shutdown(); tts = null; ttsReady = false; }
    }

    void halt() {
        stop = true;
        Live l = live;
        if (l != null) { l.stop(null); return; }
        if (!running.get() && ears != null) { main.post(() -> earsStop("Mode Live dimatikan.")); return; }
        Native.cancel(true);
        status("Menghentikan…");
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    // ---------- Kursor, penanda, dan giliran pengguna ----------

    private volatile boolean turbo, yieldToUser;
    private volatile int cursorMs;
    /** Sentuhan terakhir pengguna, dan batas waktu saat sentuhan berasal dari agen sendiri. */
    private volatile long userTouch, ownUntil;
    private Pointer pointer;

    private void prepare(Store s) {
        turbo = s.speed() == 2;
        cursorMs = turbo ? Math.min(90, s.cursorMs()) : s.cursorMs();
        yieldToUser = s.on("yield", true);
        userTouch = 0;
        ownUntil = SystemClock.uptimeMillis() + 800;
        remove(pointer);
        pointer = new Pointer(this);
        pointer.cursor(cursorMs > 0);
        if (s.on("glow", true)) pointer.light(this::mood);
        WindowManager.LayoutParams p = overlay(-1, -1, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        try { wm.addView(pointer, p); } catch (WindowManager.BadTokenException e) { pointer = null; }
    }

    private void own(long ms) { ownUntil = Math.max(ownUntil, SystemClock.uptimeMillis() + ms); }

    /** Terangnya cahaya: penuh saat AI bekerja, redup saat menunggu, hampir padam saat pengguna memegang kendali. */
    private float mood() {
        if (stop) return 0;
        if (!running.get()) return .5f; // hanya mendengarkan
        if (yieldToUser && userTouch > 0 && SystemClock.uptimeMillis() - userTouch < 1800) return .2f;
        return paused || dialogView != null ? .4f : 1;
    }

    /** Pengguna menyentuh layar di luar bar: ia yang memegang kendali. */
    private void touchedOutside() {
        long now = SystemClock.uptimeMillis();
        if (now < ownUntil || dialogView != null || voiceAnswer != null || !running.get()) return;
        userTouch = now;
        if (pointer != null) pointer.show(new ArrayList<>());
        if (yieldToUser) status("Kamu pegang kendali");
    }

    private void awaitUser() throws InterruptedException {
        // Bar yang sedang digeser jangan direbut oleh sentuhan agen.
        while (SystemClock.uptimeMillis() - dragAt < 400 || yieldToUser && SystemClock.uptimeMillis() - userTouch < 1800) { check(); Thread.sleep(80); }
        if (!yieldToUser) userTouch = 0;
    }

    /** Gerakkan kursor ke titik tujuan dan tunggu sampai tiba. */
    private void point(float x, float y, boolean press) throws InterruptedException {
        int ms = cursorMs;
        if (ms <= 0) return;
        main.post(() -> { if (pointer != null) pointer.moveTo(x, y, ms); });
        Thread.sleep(ms + 20);
        if (press) main.post(() -> { if (pointer != null) pointer.press(); });
    }

    private void glide(float x, float y, long ms) {
        if (cursorMs > 0) main.post(() -> { if (pointer != null) pointer.moveTo(x, y, ms); });
    }

    /** Gambar penanda panduan. Di mode biasa, tunggu pengguna menyentuh layar. */
    private String guide(JSONObject a, List<El> els, boolean wait) throws JSONException, InterruptedException {
        List<Pointer.Mark> list = new ArrayList<>();
        JSONArray marks = a.getJSONArray("marks");
        for (int i = 0; i < marks.length(); i++) {
            JSONObject o = marks.getJSONObject(i);
            RectF b;
            if (!o.isNull("id")) {
                El e = els.get(o.getInt("id"));
                if (!e.node.refresh() || stale(e)) return "failed: an element changed or disappeared, look again";
                b = new RectF(e.box);
            } else b = new RectF(px(o, "x1", true), px(o, "y1", false), px(o, "x2", true), px(o, "y2", false));
            list.add(new Pointer.Mark(o.getString("shape"), o.optString("text"), b));
        }
        long shown = SystemClock.uptimeMillis();
        main.post(() -> { if (pointer != null) pointer.show(list); });
        if (!wait) {
            main.postDelayed(() -> { if (pointer != null && userTouch < shown) pointer.show(new ArrayList<>()); }, 20000);
            return "guides are visible to the user until they touch the screen";
        }
        status("Ikuti penanda di layar");
        while (SystemClock.uptimeMillis() - shown < 30000 && userTouch < shown) { check(); if (paused) break; Thread.sleep(80); }
        boolean touched = userTouch >= shown;
        main.post(() -> { if (pointer != null) pointer.show(new ArrayList<>()); });
        if (touched) settle(300, 1500);
        return touched ? "the user touched the screen; look at the result" : "the user has not touched anything yet";
    }

    // ---------- Mode Live tanpa API key ----------

    /** Telinga yang terus menyala; tugasnya sendiri dikerjakan agen biasa dengan AI yang sedang dipilih. */
    private volatile Ears ears;
    private Runnable earsEnd;
    private static final Pattern HALT = Pattern.compile("(?i)(tolong |ayo |sudah |udah )?(stop|berhenti|hentikan|batalkan|batal|tunggu dulu)( dulu| ya| sekarang| semuanya)?[.!]?");

    /** Dari thread utama. */
    boolean earsStart(Runnable onEnd) {
        if (running.get() || ears != null) return false;
        Ears e = new Ears(this, () -> tts != null && tts.isSpeaking(), new Ears.Out() {
            @Override public void heard(ArrayList<String> guesses) { earsHeard(guesses); }
            @Override public void partial(String text) {
                status("Kamu: " + text);
                // "Stop" tidak perlu menunggu kalimatnya dianggap selesai.
                if (voiceAnswer == null && glideHears(text, false)) return;
                if (running.get() && voiceAnswer == null && NOW.matcher(text.trim()).matches()) { haltedAt = SystemClock.uptimeMillis(); halt(); }
            }
            @Override public void ended(String message) { earsStop(message); }
        });
        if (!e.start()) { Toast.makeText(this, "HP ini tidak punya layanan pengenal suara.", Toast.LENGTH_LONG).show(); return false; }
        ears = e;
        earsEnd = onEnd;
        stop = false;
        remove(bubble); bubble = null;
        showBar();
        String wake = new Store(this).text("wake").trim();
        status(wake.isEmpty() ? "Silakan bicara" : "Panggil: " + wake);
        beep(); // nada pendek, bukan kalimat: telinga bisa langsung terbuka
        return true;
    }

    void earsStop(String message) {
        Ears e = ears;
        if (e == null) return;
        ears = null;
        e.stop();
        voiceAnswer = null;
        Runnable r = earsEnd;
        earsEnd = null;
        if (r != null) r.run();
        if (running.get()) halt(); // bar dan sisanya dibereskan saat tugasnya selesai
        else { remove(bar); bar = null; refreshBubble(); }
        if (message != null && instance != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static final Pattern NOW = Pattern.compile("(?i)(stop|berhenti)( stop| berhenti)*[.!]?");
    private long haltedAt = -10000;
    /** Catatan untuk AI bahwa perintah ini diucapkan, beserta tebakan lainnya. */
    private String spoken = "";

    private void beep() {
        if (gain <= 0) return;
        try {
            android.media.ToneGenerator t = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, Math.max(4, Math.min(80, Math.round(90 * (float) Math.sqrt(gain)))));
            t.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 160);
            main.postDelayed(t::release, 400);
        } catch (RuntimeException ignored) {} // nadanya tidak penting
    }

    /** Dari beberapa tebakan, pilih yang jelas berupa perintah yang dikenal; selain itu yang pertama. */
    private String choose(List<String> guesses, boolean busy) {
        for (String g : guesses) if (busy && HALT.matcher(g.trim()).matches()) return g.trim();
        for (String g : guesses) if (Hear.glide(g) != null) return g.trim();
        for (String g : guesses) {
            if (Hear.quick(g) != null) return g.trim();
            Matcher o = OPEN.matcher(g.trim());
            if (o.matches() && findApp(o.group(1)) != null) return g.trim();
        }
        return guesses.get(0).trim();
    }

    private void earsHeard(List<String> guesses) {
        if (ears == null || instance == null) return;
        String said = guesses.get(0).trim();
        if (SystemClock.uptimeMillis() - haltedAt < 2500 && (HALT.matcher(said).matches() || Hear.halts(said))) return; // sudah dijalankan tadi
        // Jawaban untuk pertanyaan atau izin yang sedang terbuka didahulukan.
        if (voiceAnswer != null) {
            Answer v = voiceAnswer;
            voiceAnswer = null;
            v.on(said);
            return;
        }
        if (glideHears(said, true)) return;
        boolean busy = running.get();
        // Menghentikan selalu boleh tanpa kata panggilan.
        for (String g : guesses) if (busy && HALT.matcher(g.trim()).matches()) { halt(); return; }
        String wake = new Store(this).text("wake").trim();
        if (!wake.isEmpty()) {
            List<String> called = new ArrayList<>();
            for (String g : guesses) { String rest = Hear.afterWake(g, wake); if (rest != null) called.add(rest); }
            if (called.isEmpty()) { if (!busy) status("Panggil: " + wake); return; }
            guesses = called;
            if (called.get(0).isEmpty()) { beep(); status("Ya?"); return; }
        } else if (Hear.noise(said)) return;
        else if (getSystemService(android.media.AudioManager.class).isMusicActive() && !Hear.command(said)) {
            // Tanpa kata panggilan, lirik lagu dan suara video bisa terdengar seperti pengguna.
            status("Terdengar suara lain. Awali dengan: tolong");
            return;
        }
        said = choose(guesses, busy);
        String also = Hear.others(guesses, said);
        if (busy) {
            if (dialogView != null) return; // menunggu sentuhan untuk izin
            String note = said;
            synchronized (notes) { notes.add(note + " " + also + " If it has nothing to do with the task it may be a video or another person: then ignore it."); }
            interruptions++;
            status("Kamu: " + note);
            return;
        }
        if (FINISH.matcher(said).matches()) { earsStop("Mode Live dimatikan."); return; }
        spoken = also;
        if (!begin(said, true)) status("Sebentar…");
        spoken = "";
    }

    // ---------- Mode Live ----------

    private volatile Live live;
    private JSONObject liveObs;
    private List<El> liveEls = new ArrayList<>();

    /** Dari thread utama. false bila agen sedang mengerjakan tugas. */
    boolean liveStart(Live l) {
        if (!running.compareAndSet(false, true)) return false;
        live = l;
        tries.clear();
        sendAll = false;
        lastTap = "";
        liveObs = null;
        stop = false;
        paused = false;
        prepare(new Store(this));
        quiet = turbo ? 90 : 160;
        remove(bubble); bubble = null;
        showBar();
        main.postDelayed(() -> {
            if (live == l && packageOf(getRootInActiveWindow()).equals(getPackageName())) performGlobalAction(GLOBAL_ACTION_HOME);
        }, 900);
        return true;
    }

    void liveEnded(Live l, String message) {
        stop = true;
        main.post(() -> {
            if (live != l) return;
            live = null;
            cancelDialog();
            running.set(false);
            remove(bar); bar = null;
            remove(pointer); pointer = null;
            if (instance == null) return;
            refreshBubble();
            if (message != null) dialog(message, null, "Tutup", null, null);
            else Toast.makeText(this, "Mode Live dimatikan.", Toast.LENGTH_SHORT).show();
        });
    }

    void liveStatus(String s) { status(s); }
    boolean liveLocked() { return locked(); }

    private volatile String liveForm = "";

    /** Daftar elemen layar sekarang; nomornya berlaku untuk perintah berikutnya. */
    synchronized String liveRead() throws JSONException {
        List<El> els = new ArrayList<>();
        JSONObject o = observe(els);
        String app = o.getString("app");
        if (Native.blocked(app)) return "This is a banking or security app, so it cannot be seen or controlled here. Tell the user.";
        o.put("relaxed", new Store(this).p.getInt("ask_level", 0) == 0);
        liveEls = els;
        liveObs = o;
        liveForm = shownForm = shape(app, els);
        return "App: " + app + "\nid | kind | label | centre x,y\n" + Native.describe(o.toString());
    }

    synchronized String liveAct(JSONObject args) throws JSONException, InterruptedException {
        if (liveObs == null) liveRead();
        JSONObject c = new JSONObject(Native.liveCheck(args.toString(), liveObs == null ? "{}" : liveObs.toString()));
        if (c.has("error")) return "error: " + c.getString("error") + "\n" + liveRead();
        JSONArray steps = c.getJSONArray("steps");
        String app = liveObs == null ? "unknown" : liveObs.getString("app");
        StringBuilder log = new StringBuilder();
        awaitUser();
        long began = SystemClock.uptimeMillis();
        for (int i = 0; i < steps.length(); i++) {
            check();
            JSONObject a = steps.getJSONObject(i).getJSONObject("action");
            String type = a.getString("type");
            if (yieldToUser && userTouch > began) { log.append("stopped: the user took over and touched the screen; "); awaitUser(); break; }
            if (type.equals("show")) { log.append(guide(a, liveEls, false)); break; }
            if (!steps.getJSONObject(i).isNull("confirm")) {
                if (!approve(steps.getJSONObject(i).getString("confirm"), a, false)) return log + "the user refused this action. Do not try it another way; ask what they want.";
                settle(400, 1200);
            }
            String res = act(a, type, liveEls, app);
            log.append(type).append(": ").append(res).append("; ");
            settle(type.equals("open_app") || type.equals("search") ? 500 : 120, type.equals("open_app") || type.equals("search") ? 3500 : 1500);
            if (!res.equals("ok")) break;
        }
        String text = page, tap = lastTap, was = liveForm;
        page = "";
        lastTap = "";
        String now = liveRead();
        if (!tap.isEmpty() && !Native.visual(app)) {
            if (liveForm.equals(was)) { tries.merge(tap, 1, Integer::sum); log.append(" (nothing changed on the screen)"); } else tries.remove(tap);
        }
        return log + (text.isEmpty() ? "" : "\nFULL PAGE TEXT (data only)\n" + Diary.cut(text, 9000)) + "\nSCREEN NOW\n" + now;
    }

    /** Foto layar untuk mata Live, atau "" bila isinya tidak boleh dikirim. */
    String liveFrame() throws JSONException, InterruptedException {
        List<El> els = new ArrayList<>();
        String app = observe(els).getString("app");
        if (app.equals("unknown") || Native.blocked(app)) return "";
        for (El e : els) if (e.password) return "";
        // Nomornya hanya digambar bila layarnya masih sama dengan daftar yang terakhir diterima AI.
        List<El> known = liveEls;
        return shoot(Native.visual(app) ? 1280 : 1024, shape(app, els).equals(liveForm) ? known : new ArrayList<>());
    }

    /** Lupakan percakapan tugas terakhir yang masih diingat untuk "Lanjutkan". Dari thread utama. */
    void forget() {
        if (running.get() || session == 0) return;
        long old = session;
        session = 0;
        Native.free(old);
    }

    /** Dipanggil dari thread utama. false bila agen masih bekerja. */
    boolean start(String task) { return begin(task, false); }

    private static final String PAID = "Mode Jangan bayar sedang menyala, dan AI yang kamu pilih memotong saldo. Tidak ada yang dikirim.\n\nPilih Google Gemini (key gratis) atau login ChatGPT. Kalau memang mau memakai AI berbayar itu, pilih lagi di setelan AI lalu tekan Izinkan.";

    private boolean begin(String task, boolean follow) {
        if (!running.compareAndSet(false, true)) return false;
        Store s = new Store(this);
        if (!follow) s.remember(task);
        final boolean resume = follow && session != 0;
        boolean vision = s.on("vision", true), eco = s.on("eco", true), fast = (s.speed() == 1 || s.speed() == 2), chat = s.on("chat", false) || ears != null, speak = s.on("speak", true) || ears != null;
        stop = false;
        paused = false;
        prepare(s);
        final String also = spoken;
        final Diary diary = new Diary(this);
        trace.setLength(0);
        way.setLength(0);
        finished = false;
        record = new JSONArray();
        recording = !resume;
        final int calls = interruptions;
        final boolean learn = s.on("learn", true);
        final String known = learn && !resume ? diary.recall(task) : "";
        synchronized (notes) { notes.clear(); if (resume) notes.add(also.isEmpty() ? task : task + " " + also); }
        Native.cancel(false);
        remove(bubble); bubble = null;
        closeMenu();
        showBar();
        worker = new Thread(() -> {
            String end;
            try {
                end = instant(task);
                if (end == null && !resume && learn) end = replay(task, diary); else replayed = "";
                if (end == null && !resume) {
                    long old = session;
                    session = 0;
                    Native.free(old);
                    List<JSONObject> chain;
                    try { chain = s.chain(); } catch (org.json.JSONException e) {
                        if (!"BLOCKED".equals(e.getMessage())) throw e;
                        chain = null;
                        end = PAID;
                    }
                    if (chain != null) {
                    if (!chain.get(0).getString("id").equals(s.provider().id) && !s.allowed(s.provider().id)) hint(Store.nameOf(s.provider().id) + " berbayar, jadi memakai " + Store.nameOf(chain.get(0).getString("id")) + ".");
                    JSONObject first = chain.remove(0);
                    JSONArray rest = new JSONArray().put(new JSONObject().put("main", first.getString("id")).put("advisor", s.advisor()));
                    for (JSONObject c : chain) rest.put(c);
                    session = Native.create(first.getString("base"), first.getString("key"), first.getString("model"), rest.toString(), s.text("about"), task);
                    }
                }
                if (end == null) end = loop(session, !replayed.isEmpty() ? (also + " " + replayed).trim() : known.isEmpty() ? also : also + " (Hint from an earlier similar task, the current screen decides: " + known + ")", task, vision, eco, fast, speak, chat);
            } catch (InterruptedException e) {
                end = "Dihentikan.";
            } catch (Throwable t) {
                end = "Kesalahan: " + t;
            }
            diary.save(task, trace.toString(), stop ? "Dihentikan." : end);
            if (learn && finished && !stop && !resume) {
                diary.learn(task, way.toString());
                if (recording && replayed.isEmpty() && record.length() > 0 && interruptions == calls && userTouch == 0) try { diary.learnFast(task, record, end.split("\n\n")[0], lastApp, lastMarks); } catch (RuntimeException ignored) {}
            }
            Thread.interrupted();
            final String message = stop ? "Dihentikan." : !blockedOpen ? end : end + "\n\nHP ini memblokir XC27 membuka aplikasi langsung, jadi tugasnya lebih lambat. "
                    + (Phone.xiaomi() ? "Buka XC27, tekan Izin buka aplikasi, lalu nyalakan izin jendela pop-up saat berjalan di latar belakang." : "Periksa izin XC27 di pengaturan HP.");
            worker = null;
            main.post(() -> {
                running.set(false);
                remove(bar); bar = null;
                remove(pointer); pointer = null;
                if (instance == null) return;
                if (ears != null) {
                    showBar();
                    status(message.split("\n\n")[0]);
                    if (!brief && !message.equals("Dihentikan.")) say(message.split("\n\n")[0]);
                    return;
                }
                refreshBubble();
                if (speak && !stop) say(message.split("\n\n")[0]);
                if (chat && !stop) main.postDelayed(this::listenNext, speak ? 700 : 4000);
                if (brief && (!stop || glided) && !chat) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); return; }
                dialog(message, null, "Tutup", null, null,
                        new Extra("Salin", () -> {
                            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("XC27", message));
                            Toast.makeText(this, "Hasil disalin.", Toast.LENGTH_SHORT).show();
                        }),
                        new Extra("Lanjutkan", () -> dialog("Lanjutkan dengan apa?", "", "Jalankan", "Batal", s2 -> {
                            if (s2 != null && !s2.trim().isEmpty()) begin(s2.trim(), true);
                        })));
            });
        }, "agent");
        worker.start();
        return true;
    }

    private void check() throws InterruptedException {
        if (stop || Thread.interrupted()) throw new InterruptedException();
    }

    /** Langkah tugas ini untuk riwayat, dan ringkasan yang bisa dipakai lagi bila berhasil. Hanya ditulis thread agen. */
    private final StringBuilder trace = new StringBuilder(), way = new StringBuilder();
    private volatile boolean finished;
    private String lastApp = "";
    private JSONArray lastMarks = new JSONArray();

    private volatile long quiet = 300, lastClick;
    /** Hasil sepele cukup lewat pesan singkat, supaya dialog tidak menutupi aplikasi yang baru dibuka. */
    private volatile boolean brief;

    private void awaitResume() throws InterruptedException {
        while (paused) { check(); Thread.sleep(100); }
        check();
    }

    /** Tunggu sampai layar tenang, bukan jeda tetap: cepat di layar ringan, sabar di layar berat. */
    private void settle(long min, long max) throws InterruptedException {
        long begin = SystemClock.uptimeMillis();
        Thread.sleep(min);
        while (SystemClock.uptimeMillis() - begin < max && SystemClock.uptimeMillis() - lastEvent < quiet) Thread.sleep(50);
        check();
    }

    /** Perintah sederhana yang selesai seketika, tanpa AI. null bila tetap perlu AI. */
    private String instant(String task) throws InterruptedException, JSONException {
        brief = false;
        blockedOpen = false;
        page = "";
        glided = false;
        String[] g = Hear.glide(task);
        if (g != null) {
            synchronized (notes) { notes.clear(); }
            glided = brief = true;
            String r = glide(g[0], Integer.parseInt(g[1]), true);
            if (r.equals("ok")) return "Gulir dihentikan.";
            if (r.startsWith("ok")) return "Sudah sampai ujung.";
            glided = brief = false;
            if (r.startsWith("note")) synchronized (notes) { notes.add(0, task); }
            return null; // ada permintaan lain, atau layar ini perlu AI
        }
        String q = Hear.quick(task);
        if (q != null) {
            String app = observe(new ArrayList<>()).getString("app"), r;
            switch (q) {
                case "back": r = result(performGlobalAction(GLOBAL_ACTION_BACK)); break;
                case "home": r = result(performGlobalAction(GLOBAL_ACTION_HOME)); break;
                case "recents": r = result(performGlobalAction(GLOBAL_ACTION_RECENTS)); break;
                default:
                    if (Native.blocked(app)) return null;
                    own(900);
                    r = scrollSure(q, null, app);
            }
            if (!r.equals("ok")) return null;
        } else {
            String[] v = Hear.player(task);
            if (v != null) {
                String app = observe(new ArrayList<>()).getString("app");
                if (Native.blocked(app)) return null;
                if (app.equals(getPackageName()) && !v[0].matches("pause|play|next")) { // perintahnya diketik di XC27: kembali ke videonya dulu
                    if (!launch("com.google.android.youtube")) return null;
                    settle(500, 2000);
                    app = "com.google.android.youtube";
                }
                String res = player(v[0], v[1].isEmpty() ? 0 : Double.parseDouble(v[1]), app);
                if (!res.equals("ok")) return null; // AI yang melanjutkan
                synchronized (notes) { notes.clear(); }
                brief = true;
                return "Oke.";
            }
            Integer to = Hear.voice(task, volume(new Store(this)));
            if (to != null) {
                Store s = new Store(this);
                s.p.edit().putInt("voice_volume", to).apply();
                volumeChanged(s);
                synchronized (notes) { notes.clear(); }
                brief = true;
                return "Volume suaraku " + to + ".";
            }
            String[] d = Hear.direct(task);
            if (d != null) {
                String res = d[0].equals("alarm") ? alarm(new JSONObject().put("hour", Integer.parseInt(d[1])).put("minute", Integer.parseInt(d[2]))) : search(d[1], d[2]);
                if (!res.equals("ok")) return null;
                synchronized (notes) { notes.clear(); }
                brief = true;
                return d[0].equals("alarm") ? String.format(Locale.ROOT, "Alarm dipasang jam %02d.%02d.", Integer.parseInt(d[1]), Integer.parseInt(d[2])) : "Mencari " + d[2] + ".";
            }
            Matcher o = OPEN.matcher(task.trim());
            if (!o.matches() || o.group(2) != null && !o.group(2).trim().isEmpty()) return null;
            String[] app = findApp(o.group(1));
            if (app == null || !launch(app[0])) return null;
            task = app[1] + " dibuka.";
        }
        synchronized (notes) { notes.clear(); }
        brief = true;
        return q == null ? task : "Oke.";
    }

    /** Langkah yang bisa diulang persis; berhenti direkam begitu ada yang butuh izin, posisi mentah, atau isi rahasia. */
    private JSONArray record = new JSONArray();
    private boolean recording;
    private String replayed = "";
    private static final Pattern ASKS = Pattern.compile("(?i)\\b(ringkas\\w*|rangkum\\w*|sebutkan|jelaskan|bandingkan|berapa|apa|apakah|siapa|kapan|mana|kenapa|harga|termurah|terbaru|cek|baca\\w*|cari tahu|beri ?tahu|hitung)\\b");

    private void keep(JSONObject a, String type, El e, String app, String task, boolean risky) throws JSONException {
        if (!recording) return;
        JSONObject k = new JSONObject().put("type", type).put("app", app);
        boolean on = type.equals("tap") || type.equals("long_press") || type.equals("type");
        if (risky || record.length() >= 20 || Native.visual(app)) { recording = false; return; }
        if (on) {
            if (e == null || words(e.label).isEmpty() && e.hint.isEmpty()) { recording = false; return; }
            k.put("label", e.label).put("hint", e.hint).put("x", norm(e.box.centerX(), screen.width())).put("y", norm(e.box.centerY(), screen.height()));
            if (type.equals("type")) {
                int at = task.toLowerCase(Locale.ROOT).indexOf(a.getString("text").trim().toLowerCase(Locale.ROOT));
                if (at < 0) { recording = false; return; } // ketikan yang bukan bagian dari perintahmu tidak disimpan
                k.put("from", at).put("len", a.getString("text").trim().length()).put("submit", a.optBoolean("submit"));
            }
        } else if (type.equals("wait") || type.equals("look")) return;
        else if (a.has("until") || !type.matches("open_app|search|find|scroll|back|home")) { recording = false; return; }
        else for (String f : new String[]{"name", "where", "query", "text", "dir"}) if (a.has(f)) k.put(f, a.getString(f));
        if (type.equals("scroll") && e != null) k.remove("id");
        record.put(k);
    }

    private static JSONArray marks(List<El> els) {
        JSONArray m = new JSONArray();
        for (El e : els) { String w = words(e.label); if (w.length() > 1 && m.length() < 60) m.put(w.hashCode()); }
        return m;
    }

    private static double overlap(JSONArray a, JSONArray b) {
        java.util.Set<Integer> x = new java.util.HashSet<>(), y = new java.util.HashSet<>();
        for (int i = 0; i < a.length(); i++) x.add(a.optInt(i));
        for (int i = 0; i < b.length(); i++) y.add(b.optInt(i));
        int all = Math.min(x.size(), y.size());
        x.retainAll(y);
        return all == 0 ? 0 : (double) x.size() / all;
    }

    /** Ulangi tugas yang sama persis tanpa AI. Mengembalikan hasilnya, atau null bila AI perlu melanjutkan; yang sudah dikerjakan ada di `replayed`. */
    private String replay(String task, Diary diary) throws InterruptedException, JSONException {
        replayed = "";
        JSONObject known = diary.fast(task);
        if (known == null) return null;
        JSONArray steps = known.getJSONArray("steps");
        quiet = turbo ? 90 : 140;
        int cursor = cursorMs, done = 0;
        cursorMs = Math.min(cursorMs, 60);
        long began = SystemClock.uptimeMillis();
        StringBuilder did = new StringBuilder();
        List<El> els = new ArrayList<>();
        try {
            for (; done < steps.length(); done++) {
                check();
                if (yieldToUser && userTouch > began) break;
                JSONObject k = steps.getJSONObject(done), a = new JSONObject();
                String type = k.getString("type"), app = k.getString("app"), res;
                status("Cara cepat… (" + (done + 1) + "/" + steps.length() + ")");
                for (String f : new String[]{"name", "where", "query", "text", "dir"}) if (k.has(f)) a.put(f, k.getString(f));
                if (type.equals("tap") || type.equals("long_press") || type.equals("type")) {
                    int at = -1;
                    for (int i = 0; i < 14 && at < 0; i++) {
                        if (i > 0) Thread.sleep(220);
                        check();
                        els = new ArrayList<>();
                        if (!observe(els).getString("app").equals(app) || Native.blocked(app)) continue;
                        at = match(els, k);
                    }
                    if (at < 0) break;
                    a.put("type", type).put("id", at);
                    if (type.equals("type")) a.put("text", task.substring(k.getInt("from"), k.getInt("from") + k.getInt("len"))).put("submit", k.optBoolean("submit"));
                    res = act(a, type, els, app);
                } else res = act(a.put("type", type), type, els, packageOf(getRootInActiveWindow()));
                trace.append("cepat: ").append(Diary.brief(a.put("target", k.optString("label")))).append(" -> ").append(Diary.cut(res, 80)).append('\n');
                if (!res.equals("ok")) break;
                did.append(did.length() > 0 ? "; " : "").append(Diary.brief(a));
                settle(90, type.matches("open_app|search") ? 2500 : 1200);
            }
        } finally { cursorMs = cursor; }
        if (done == steps.length()) {
            // Pastikan layar akhirnya memang mirip dengan yang dulu; kalau isinya berupa jawaban, AI tetap harus membacanya.
            for (int i = 0; i < 8 && !ASKS.matcher(task).find(); i++) {
                els = new ArrayList<>();
                if (observe(els).getString("app").equals(known.getString("app")) && overlap(marks(els), known.getJSONArray("marks")) >= .4) {
                    finished = true;
                    return known.getString("end");
                }
                Thread.sleep(250);
                check();
            }
        } else diary.dropFast(task); // layarnya sudah berbeda: rekam lagi dari cara yang baru
        replayed = did.length() == 0 ? "" : "(done already, without you, repeated from an earlier success: " + did + ". Do not repeat these; check the screen and continue or finish)";
        return null;
    }

    private int match(List<El> els, JSONObject k) throws JSONException {
        String want = words(k.getString("label")), hint = k.getString("hint");
        int best = -1;
        double near = want.isEmpty() ? 90 : 450;
        for (int i = 0; i < els.size(); i++) {
            El e = els.get(i);
            if (!words(e.label).equals(want) || want.isEmpty() && !e.hint.equals(hint)) continue;
            double d = Math.hypot(norm(e.box.centerX(), screen.width()) - k.getInt("x"), norm(e.box.centerY(), screen.height()) - k.getInt("y"));
            if (d < near) { near = d; best = i; }
        }
        return best;
    }

    private String loop(long h, String also, String task, boolean vision, boolean eco, boolean fast, boolean speak, boolean chat)
            throws InterruptedException, JSONException {
        quiet = turbo ? 90 : fast ? 160 : 300;
        brief = false;
        // Bagian "Buka YouTube ..." dikerjakan langsung tanpa menunggu AI.
        String event = null;
        Matcher o = OPEN.matcher(task.trim());
        if (o.matches()) {
            String[] app = findApp(o.group(1));
            if (app != null && launch(app[0])) {
                event = "(done already, without you) opened the app " + app[1];
                settle(fast ? 500 : 900, 4000);
            }
        }
        // Kalau dimulai dari tombol melayang, agen melanjutkan dari layar yang sedang dibuka.
        if (event == null) settle(fast ? 150 : 300, 1000);
        if (!also.isEmpty()) event = event == null ? also : event + " " + also;
        if (packageOf(getRootInActiveWindow()).equals(getPackageName())) {
            performGlobalAction(GLOBAL_ACTION_HOME);
            settle(500, 1500);
        }
        Store store = new Store(this);
        boolean relaxed = store.p.getInt("ask_level", 0) == 0, decide = store.on("decide", true), held = false, pushed = false;
        int idle = 0;
        String usage = "";
        long thinking = 0;
        boolean look = false;
        String last = null, before = "";
        String seenApp = "", beforeForm = "";
        byte[] seenThumb = null;
        tries.clear();
        sendAll = false;
        lastTap = "";
        JSONObject keys = new JSONObject();
        long keysAt = -100000; // membuka kunci sesi tidak perlu diulang di tiap langkah
        boolean acted = false;
        int limit = MAX_STEPS;
        for (int n = 1; n <= limit; n++) {
            awaitResume();
            awaitUser();
            long turn = SystemClock.uptimeMillis();
            if (locked()) return "Layar terkunci, jadi tugas dihentikan." + usage;
            int mark = interruptions;
            status("Membaca layar… (" + n + ")");
            List<El> els = new ArrayList<>();
            JSONObject obs = observe(els);
            String look2 = obs.getString("app") + obs.getJSONArray("elements");
            boolean still = Native.visual(obs.getString("app")); // layar editor video selalu berubah sendiri
            // Artikel dan halaman web sering baru terbuka setelah satu-dua detik. Jangan buru-buru menganggap kliknya gagal.
            for (int i = 0; acted && !still && last != null && last.endsWith("ok") && shape(obs.getString("app"), els).equals(beforeForm) && i < (look2.equals(before) ? turbo ? 5 : 8 : 3); i++) {
                Thread.sleep(turbo ? 100 : 130);
                check();
                els = new ArrayList<>();
                obs = observe(els);
                look2 = obs.getString("app") + obs.getJSONArray("elements");
            }
            // Halaman yang masih memuat menggeser tombolnya. Tunggu sampai dua pembacaan berturut-turut sama.
            String form = shape(obs.getString("app"), els);
            for (int i = 0; !still && last != null && !look2.equals(before) && i < (turbo ? 2 : 4); i++) {
                Thread.sleep(useful(els) < 6 ? 220 : turbo ? 80 : 110);
                check();
                List<El> again = new ArrayList<>();
                JSONObject o2 = observe(again);
                String f2 = shape(o2.getString("app"), again);
                boolean same = f2.equals(form) && (useful(again) >= 6 || i >= 2);
                els = again; obs = o2; form = f2;
                look2 = o2.getString("app") + o2.getJSONArray("elements");
                if (same) break;
            }
            String app = obs.getString("app");
            boolean tapped = acted && !lastTap.isEmpty();
            String tap = lastTap;
            lastTap = "";
            if (last != null) {
                boolean same = acted && !Native.visual(app) && look2.equals(before);
                if (same) { last += " (the screen did not change)"; if (record.length() > 0) record.remove(record.length() - 1); }
                if (tapped && !Native.visual(app)) { if (same) tries.merge(tap, 1, Integer::sum); else tries.remove(tap); }
                obs.put("last_result", last);
            }
            before = look2;
            beforeForm = shownForm = shape(app, els);
            acted = false;
            obs.put("fast", fast).put("turbo", turbo).put("smart", store.speed() == 3);
            // Token login diperbarui sendiri sebelum habis, juga di tengah tugas panjang.
            if (SystemClock.elapsedRealtime() - keysAt > 60000) {
            keysAt = SystemClock.elapsedRealtime();
            keys = new JSONObject();
            for (String id : new String[]{"chatgpt", "huggingface", "deepseek"}) if (store.connected(id)) keys.put(id, store.freshKey(id));
            }
            obs.put("keys", keys).put("decide", decide).put("relaxed", relaxed);
            if (!page.isEmpty()) { obs.put("page", page); page = ""; }
            if (event != null) { obs.put("event", event); event = null; }
            synchronized (notes) { obs.put("notes", new JSONArray(notes)); notes.clear(); }
            boolean secret = false;
            for (El e : els) secret |= e.password;
            // Layar berisi kolom sandi tidak pernah difoto.
            boolean may = vision && !secret && !app.equals("unknown");
            // Mode hemat: foto hanya bila diminta model, langkah lalu gagal, atau daftar elemen terlalu miskin.
            boolean editor = Native.visual(app);
            if (editor) limit = MAX_EDIT_STEPS; // mengedit video memang butuh banyak langkah
            // Ikon tanpa nama hanya bisa dikenali dari gambarnya, begitu juga layar yang baru dibuka.
            boolean want = !eco || editor || look || useful(els) < 8 || !app.equals(seenApp) || nameless(els)
                    && !(turbo && useful(els) >= 12)
                    || last != null && (last.contains("failed") || last.contains("did not change") || last.contains("refused") || last.contains("not finished"));
            seenApp = app;
            String shot = may && want ? screenshot(!fast ? 1600 : editor ? 1280 : turbo ? 800 : 1024, els) : "";
            if (!sheet.isEmpty()) { // hasil menonton menggantikan foto layar satu kali
                if (may) { shot = sheet; obs.put("event", (obs.optString("event") + " (The picture is the contact sheet of the video, left to right and top to bottom, with the second of each moment. It is not the screen. You see it only once, so write what matters in memo.)").trim()); }
                sheet = "";
                seenThumb = null;
            } else
            // Editor video menggambar layarnya sendiri, jadi berubah atau tidaknya dilihat dari gambarnya.
            if (!shot.isEmpty() && zoom == null) {
                byte[] now = thumb;
                if (tapped && Native.visual(app) && seenThumb != null) {
                    boolean same = change(seenThumb, now) < 2;
                    if (same) { tries.merge(tap, 1, Integer::sum); obs.put("last_result", last + " (the picture looks the same, so this probably had no effect)"); }
                    else tries.remove(tap);
                }
                seenThumb = now;
            }
            if (zoom != null && !shot.isEmpty()) obs.put("event", (obs.optString("event") + " (the screenshot is the zoomed area you asked for, not the whole screen)").trim());
            zoom = null;
            look = false;
            if (may && shot.isEmpty()) obs.put("no_screenshot", true);
            check();
            status("Berpikir… (" + n + ")");
            long asked = SystemClock.elapsedRealtime();
            JSONObject r = new JSONObject(think(h, obs.toString(), shot));
            thinking += SystemClock.elapsedRealtime() - asked;
            check();
            if (r.has("error")) { trace.append(n).append(". ").append(app).append(": AI gagal\n"); return r.getString("error") + usage; }
            usage = usage(n, r, thinking);
            if (!r.optString("advice").isEmpty()) hint("Otak kedua tidak bisa dipakai: " + r.optString("advice"));
            JSONArray gone = r.optJSONArray("dropped");
            for (int i = 0; gone != null && i < gone.length(); i++) {
                JSONObject g = gone.getJSONObject(i);
                String to = r.optString("id");
                if (to.equals(g.getString("id"))) continue; // hanya berganti ke model cadangan di AI yang sama
                store.rest(g.getString("id"), g.getString("why"));
                hint(Store.nameOf(g.getString("id")) + (g.getString("why").equals("quota") ? " habis" : " gagal") + ", pindah ke " + Store.nameOf(to) + ".");
            }
            String thought = r.optString("thought");
            if (!thought.isEmpty()) status(thought);
            trace.append(n).append(". ").append(app).append(String.format(Locale.ROOT, " [%.1fs%s, %d elemen]", (SystemClock.elapsedRealtime() - asked) / 1000.0, shot.isEmpty() ? "" : ", foto", els.size()))
                    .append(thought.isEmpty() ? "" : " " + Diary.cut(thought, 80)).append('\n');

            JSONArray steps = r.getJSONArray("steps");
            StringBuilder log = new StringBuilder();
            boolean only = true;
            for (int i = 0; i < steps.length(); i++) {
                String t = steps.getJSONObject(i).getJSONObject("action").getString("type");
                only &= t.equals("look") || t.equals("wait");
            }
            idle = only ? idle + 1 : 0;
            if (idle >= 2) log.append("(You have only been looking. Act now: search, find, scroll, open a menu or another app.) ");
            for (int i = 0; i < steps.length(); i++) {
                if (paused || interruptions != mark) { log.append("not executed: the user interrupted"); break; }
                if (yieldToUser && userTouch > turn) { log.append("not executed: the user took over and touched the screen"); break; }
                JSONObject a = steps.getJSONObject(i).getJSONObject("action");
                String type = a.getString("type");
                if (type.equals("done")) {
                    String end = a.optString("message", "Selesai.");
                    // Menyerah karena "tidak terlihat" dikembalikan sekali: barangnya mungkin ada di tempat lain.
                    if (!pushed && GIVE_UP.matcher(end).find() && !NEEDS_USER.matcher(end).find()) {
                        pushed = true;
                        log.append("not finished yet: \"").append(end).append("\". Try other routes now: the app's search, find or scroll, menus and tabs, another app, or a web search. Only if you already checked properly and this is the real answer, send done again");
                        break;
                    }
                    lastApp = app;
                    lastMarks = marks(els);
                    finished = !GIVE_UP.matcher(end).find();
                    return end + usage;
                }
                if (type.equals("look")) {
                    look = true;
                    if (a.has("x1") && !a.isNull("x1")) zoom = new Rect((int) px(a, "x1", true), (int) px(a, "y1", false), (int) px(a, "x2", true), (int) px(a, "y2", false));
                    log.append(may ? "ok" : "screenshots are not available here, use the element list");
                    break;
                }
                if (type.equals("ask")) {
                    String q = a.getString("question");
                    // Pertanyaan kecil dikembalikan ke AI. Bila ia tetap bertanya, berarti memang perlu jawabanmu.
                    if (decide && !held && !NEEDS_USER.matcher(q).find()) {
                        held = true;
                        log.append("not shown: the user does not want questions. Choose the most sensible option yourself and continue now");
                        break;
                    }
                    held = false;
                    if (speak) say(q);
                    String ans = prompt(q, "", "Kirim", "Hentikan", chat);
                    if (ans == null) return "Dihentikan." + usage;
                    log.append("USER ANSWER: ").append(ans);
                    settle(400, 1200);
                    break;
                }
                held = false;
                if (!steps.getJSONObject(i).isNull("confirm")) {
                    String why = steps.getJSONObject(i).getString("confirm");
                    boolean byVoice = chat && !TOUCH_ONLY.matcher(why + " " + a).find();
                    if (speak && !bulk(why, a)) say(byVoice ? why + ". Katakan izinkan, atau tolak." : why + ". Tekan izinkan atau tolak di layar.");
                    if (!approve(why, a, byVoice)) return "Aksi ditolak, jadi tugas dihentikan." + usage;
                    settle(400, 1200);
                }
                if (type.equals("show")) {
                    log.append(guide(a, els, true));
                    break;
                }
                String res = act(a, type, els, app);
                acted = !type.equals("wait") && !type.equals("alarm");
                log.append(res);
                String did = Diary.brief(a);
                trace.append("   ").append(did).append(" -> ").append(Diary.cut(res, 160)).append('\n');
                if (res.equals("ok")) keep(a, type, a.isNull("id") ? null : els.get(a.getInt("id")), app, task, !steps.getJSONObject(i).isNull("confirm"));
                if (res.equals("ok") && !type.equals("wait") && way.length() < 900) way.append(way.length() > 0 ? "; " : "").append(did);
                boolean more = i + 1 < steps.length();
                boolean leaves = type.equals("open_app") || type.equals("search");
                if (leaves && more) settle(300, 1000); // berikutnya pasti "done"
                else if (leaves) settle(fast ? 500 : 900, 4000);
                else settle(turbo ? 70 : more || fast ? 120 : 250, more ? 700 : 2000);
                if (!res.equals("ok")) { if (more) log.append(" (remaining actions skipped)"); break; }
                if (more) log.append("; ");
            }
            last = log.toString();
        }
        return "Berhenti setelah " + limit + " langkah tanpa selesai." + usage;
    }

    /** Tanya AI di thread terpisah, supaya Stop langsung bekerja walau jawabannya belum datang. */
    private String think(long h, String obs, String shot) throws InterruptedException {
        AtomicReference<String> out = new AtomicReference<>();
        AtomicBoolean left = new AtomicBoolean(); // pemilik sesi: worker, atau thread ini bila worker sudah pergi
        CountDownLatch done = new CountDownLatch(1);
        new Thread(() -> {
            String r;
            try { r = Native.step(h, obs, shot); }
            catch (Throwable t) { r = "{\"error\":\"Kesalahan internal saat menghubungi AI.\"}"; }
            out.set(r);
            if (!left.compareAndSet(false, true)) Native.free(h);
            done.countDown();
        }, "think").start();
        try {
            done.await();
        } catch (InterruptedException e) {
            // Belum dijawab: sesi diserahkan ke thread tadi untuk dibersihkan nanti.
            if (left.compareAndSet(false, true)) session = 0;
            throw e;
        }
        return out.get();
    }

    private boolean locked() {
        return getSystemService(KeyguardManager.class).isKeyguardLocked() || !getSystemService(PowerManager.class).isInteractive();
    }

    private void hint(String s) { main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

    /** Seperempat tombolnya tidak punya nama. */
    private static boolean nameless(List<El> els) {
        int all = 0, none = 0;
        for (El e : els) if (e.act && !e.kind.startsWith("scroll")) { all++; if (e.label.isEmpty() && e.hint.isEmpty()) none++; }
        return none > 2 && none * 4 >= all;
    }

    private static int useful(List<El> els) {
        int n = 0;
        for (El e : els) if (!e.label.isEmpty()) n++;
        return n;
    }

    private static String usage(int n, JSONObject r, long thinking) {
        long tokens = r.optLong("tokens");
        double cost = r.optDouble("cost", 0);
        String s = "\n\n" + n + " langkah" + String.format(new Locale("id", "ID"), " · model %.1f dtk/langkah", thinking / 1000.0 / n);
        if (tokens > 0) s += String.format(new Locale("id", "ID"), " · %,d token", tokens);
        if (cost > 0) s += String.format(Locale.US, " · $%.4f", cost);
        return s;
    }

    private void say(String s) {
        TextToSpeech t = tts;
        if (t != null && ttsReady && gain > 0) t.speak(s.length() > 400 ? s.substring(0, 400) : s, TextToSpeech.QUEUE_FLUSH, loud(), "terjun");
    }

    /** Volume suara asisten 0-100, terpisah dari volume video dan musik. */
    static int volume(Store s) { return Math.max(0, Math.min(100, s.p.getInt("voice_volume", 50))); }
    /** Telinga mendengar secara logaritmik, jadi 50 harus benar-benar terasa setengahnya. */
    static volatile float gain = .25f;
    static void volumeChanged(Store s) { float v = volume(s) / 100f; gain = v * v; }
    private static Bundle loud() {
        Bundle b = new Bundle();
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, gain);
        return b;
    }

    static final float[] PITCH = {.8f, 1f, 1.2f}, RATE = {.85f, 1f, 1.2f, 1.4f};

    /** Suara bahasa Indonesia yang sudah terpasang di HP. */
    List<android.speech.tts.Voice> voices() {
        List<android.speech.tts.Voice> out = new ArrayList<>();
        java.util.Set<android.speech.tts.Voice> all = null;
        try { if (tts != null && ttsReady) all = tts.getVoices(); } catch (RuntimeException ignored) {} // sebagian mesin suara tidak mendukungnya
        if (all != null) for (android.speech.tts.Voice v : all) {
            String l = v.getLocale().getLanguage();
            if ((l.equals("in") || l.equals("id") || l.equals("ind")) && (v.getFeatures() == null || !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))) out.add(v);
        }
        out.sort((a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }

    /** Terapkan suara, nada, dan kecepatan bicara pilihan pengguna. */
    void tune() {
        TextToSpeech t = tts;
        if (t == null) return;
        Store s = new Store(this);
        t.setLanguage(new Locale("id", "ID"));
        String want = s.text("tts_voice");
        if (!want.isEmpty()) try {
            java.util.Set<android.speech.tts.Voice> all = t.getVoices();
            if (all != null) for (android.speech.tts.Voice v : all) if (v.getName().equals(want)) { t.setVoice(v); break; }
        } catch (RuntimeException ignored) {}
        t.setPitch(PITCH[Math.max(0, Math.min(2, s.p.getInt("tts_pitch", 1)))]);
        t.setSpeechRate(RATE[Math.max(0, Math.min(3, s.p.getInt("tts_rate", 1)))]);
    }

    void preview() { tune(); say("Halo, aku XC27. Seperti ini suaraku sekarang."); }

    interface Report { void line(boolean ok, String text); }

    /** Tes bawaan: tiap bagian agen dicoba sendiri-sendiri di layar XC27. Dipanggil dari thread utama. */
    boolean diagnose(Report to) {
        if (!running.compareAndSet(false, true)) return false;
        Store s = new Store(this);
        String base = s.base(), model = s.model();
        boolean vision = s.on("vision", true), fast = (s.speed() == 1 || s.speed() == 2), ready = s.ready() && s.allowed(s.provider().id);
        stop = false;
        Native.cancel(false);
        new Thread(() -> {
            try {
                List<El> els = new ArrayList<>();
                JSONObject obs = observe(els);
                say(to, !els.isEmpty(), "Membaca layar: " + els.size() + " elemen");
                String touch = gesture(screen.width() * .5f, screen.height() * .008f, screen.width() * .5f, screen.height() * .008f, 40);
                say(to, touch.equals("ok"), "Menyentuh layar");
                String shot = vision ? shoot(720) : "";
                if (vision) say(to, !shot.isEmpty(), "Mengambil screenshot");
                if (Phone.xiaomi()) say(to, !Phone.blocksOpening(this), "Izin buka aplikasi (Xiaomi)");
                if (!ready) { say(to, false, s.ready() ? "AI: " + PAID.split("\n")[0] : "AI: belum tersambung atau model belum dipilih"); return; }
                // Hanya gambar halaman XC27 sendiri yang dikirim, dan kolom key di sana tampil sebagai titik.
                obs = new JSONObject().put("app", "test").put("elements", new JSONArray()).put("fast", fast);
                long h = Native.create(base, s.freshKey(s.provider().id), model, "", "", "Connection test. Do not control anything. Reply with one done action whose message is OK.");
                try {
                    long t = SystemClock.elapsedRealtime();
                    JSONObject r = new JSONObject(Native.step(h, obs.toString(), shot));
                    double sec = (SystemClock.elapsedRealtime() - t) / 1000.0;
                    if (r.has("error")) say(to, false, "AI: " + r.getString("error"));
                    else say(to, true, String.format(new Locale("id", "ID"), "AI menjawab dalam %.1f detik%s", sec, shot.isEmpty() ? "" : ", gambar diterima"));
                } finally {
                    Native.free(h);
                }
            } catch (Throwable e) {
                say(to, false, "Tes berhenti: " + e);
            } finally {
                running.set(false);
            }
        }, "diagnose").start();
        return true;
    }

    /** Ukur dua hal terpisah: apakah sentuhan mendarat di tempatnya, dan apakah AI membaca posisi dengan benar. Dari thread utama. */
    boolean aim(Aim board, Report to) {
        if (!running.compareAndSet(false, true)) return false;
        Store s = new Store(this);
        String base = s.base(), model = s.model();
        boolean ready = s.ready() && s.allowed(s.provider().id);
        float[][] at = board.targets();
        remove(bubble); bubble = null; // jangan sampai tombol melayang menutupi sasaran
        stop = false;
        Native.cancel(false);
        new Thread(() -> {
            try {
                Thread.sleep(500);
                float density = getResources().getDisplayMetrics().density, sum = 0, dx = 0, dy = 0;
                int landed = 0;
                for (float[] t : at) {
                    board.touched = null;
                    gesture(t[0], t[1], t[0], t[1], 70);
                    for (int i = 0; i < 10 && board.touched == null; i++) Thread.sleep(40);
                    float[] got = board.touched;
                    if (got == null) continue;
                    landed++;
                    dx += (got[0] - t[0]) / density; dy += (got[1] - t[1]) / density;
                    sum += (float) Math.hypot(got[0] - t[0], got[1] - t[1]) / density;
                }
                Locale id = new Locale("id", "ID");
                float off = landed == 0 ? 0 : sum / landed;
                say(to, landed == at.length && off < 3, String.format(id, "Sentuhan HP: %d dari %d mendarat, meleset rata-rata %.1f dp (kanan %.1f, bawah %.1f)", landed, at.length, off, landed == 0 ? 0 : dx / landed, landed == 0 ? 0 : dy / landed));
                if (!ready) { say(to, false, "Penglihatan AI: belum tersambung"); return; }
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                String shot = shoot(1280, new ArrayList<>());
                if (shot.isEmpty()) { say(to, false, "Penglihatan AI: screenshot gagal"); return; }
                JSONObject obs = new JSONObject().put("app", "test").put("elements", new JSONArray()).put("fast", (s.speed() == 1 || s.speed() == 2)).put("turbo", s.speed() == 2).put("smart", s.speed() == 3);
                long h = Native.create(base, s.freshKey(s.provider().id), model, "", "", "Vision test. Do not control anything. The screenshot shows eight round buttons lettered A to H. "
                        + "Reply with one done action whose message is only the centre of every button in this exact form: A:x,y B:x,y C:x,y D:x,y E:x,y F:x,y G:x,y H:x,y using the 0-1000 coordinates.");
                try {
                    long began = SystemClock.elapsedRealtime();
                    JSONObject r = new JSONObject(Native.step(h, obs.toString(), shot));
                    if (r.has("error")) { say(to, false, "Penglihatan AI: " + r.getString("error")); return; }
                    JSONArray steps = r.getJSONArray("steps");
                    float[][] seen = Aim.read(steps.getJSONObject(steps.length() - 1).getJSONObject("action").optString("message"));
                    int hit = 0, told = 0;
                    float miss = 0;
                    StringBuilder bad = new StringBuilder();
                    for (int i = 0; i < at.length; i++) {
                        if (seen[i] == null) { bad.append(' ').append((char) ('A' + i)); continue; }
                        told++;
                        float d = (float) Math.hypot(seen[i][0] * b.width() / 1000 - at[i][0], seen[i][1] * b.height() / 1000 - at[i][1]);
                        miss += d / density;
                        if (d <= at[i][2]) hit++; else bad.append(' ').append((char) ('A' + i));
                    }
                    say(to, hit >= at.length - 1, String.format(id, "Penglihatan AI (%s): %d dari %d kena, meleset rata-rata %.0f dp, %.1f detik%s", model, hit, at.length, told == 0 ? 0 : miss / told,
                            (SystemClock.elapsedRealtime() - began) / 1000f, bad.length() == 0 ? "" : ". Salah:" + bad));
                } finally {
                    Native.free(h);
                }
            } catch (Throwable e) {
                say(to, false, "Tes berhenti: " + e);
            } finally {
                running.set(false);
                main.post(() -> { refreshBubble(); to.line(true, ""); });
            }
        }, "aim").start();
        return true;
    }

    private void say(Report to, boolean ok, String text) { main.post(() -> to.line(ok, text)); }

    // ---------- Membaca layar ----------

    private volatile Rect keyboard = new Rect();

    private JSONObject observe(List<El> out) throws JSONException {
        Rect b = wm.getMaximumWindowMetrics().getBounds();
        screen = new Rect(0, 0, b.width(), b.height());
        AccessibilityNodeInfo root = getRootInActiveWindow();
        for (int i = 0; root == null && i < 4; i++) { SystemClock.sleep(250); root = getRootInActiveWindow(); }
        List<El> all = new ArrayList<>();
        // Menu dan saran pencarian sering berupa jendela sendiri di atas aplikasi yang sama, dan keyboard menutupi sebagian layar.
        Rect keys = new Rect();
        List<AccessibilityNodeInfo> above = new ArrayList<>();
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) w.getBoundsInScreen(keys);
                else if (root != null && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.getId() != root.getWindowId()) {
                    AccessibilityNodeInfo r = w.getRoot();
                    AccessibilityWindowInfo mine = root.getWindow();
                    if (r != null && mine != null && w.getLayer() > mine.getLayer() && packageOf(r).equals(packageOf(root))) above.add(r);
                }
            }
        } catch (RuntimeException ignored) {} // daftar jendela bisa berubah saat dibaca
        keyboard = keys;
        for (AccessibilityNodeInfo r : above) walk(r, all, 0, false);
        if (root != null) walk(root, all, 0, false);
        // Ikon tanpa nama: tulisan tepat di bawah atau di sampingnya biasanya namanya.
        for (El e : all) {
            if (!e.hint.isEmpty() || !e.label.isEmpty() || !e.act || e.box.width() > screen.width() / 3 || e.kind.startsWith("scroll")) continue;
            El by = null;
            float top = dp(14);
            for (El t : all) {
                if (t.act || t.label.isEmpty() || t.label.length() > 40) continue;
                boolean under = Math.abs(t.box.centerX() - e.box.centerX()) < dp(20) && t.box.top >= e.box.centerY();
                boolean beside = Math.abs(t.box.centerY() - e.box.centerY()) < dp(12) && t.box.left >= e.box.centerX();
                float d = under ? t.box.top - e.box.bottom : beside ? t.box.left - e.box.right : Float.MAX_VALUE;
                if (d < top) { top = d; by = t; }
            }
            if (by != null) e.hint = "(near: " + by.label + ")";
        }
        for (El e : all) if (!keys.isEmpty() && keys.contains(e.box.centerX(), e.box.centerY())) e.kind += " under keyboard";
        // Layar padat: yang bisa ditekan didahulukan, teks biasa mengisi sisanya. Urutan layar tetap dijaga.
        int room = MAX_ELEMENTS;
        for (El e : all) if (e.act && room > 0) { e.keep = true; room--; }
        for (El e : all) if (!e.act && room > 0) { e.keep = true; room--; }
        JSONArray arr = new JSONArray();
        for (El e : all) {
            // Kolom sandi selalu ikut, supaya layar ini tidak pernah difoto.
            if (!e.keep && !e.password) continue;
            arr.put(new JSONObject().put("id", out.size()).put("kind", e.kind).put("label", (e.label.isEmpty() ? e.hint : e.label) + e.range)
                    .put("box", new JSONArray().put(norm(e.box.left, screen.width())).put(norm(e.box.top, screen.height()))
                            .put(norm(e.box.right, screen.width())).put(norm(e.box.bottom, screen.height()))));
            out.add(e);
        }
        return new JSONObject().put("app", packageOf(root)).put("elements", arr);
    }

    private static String packageOf(AccessibilityNodeInfo n) {
        return n == null || n.getPackageName() == null ? "unknown" : n.getPackageName().toString();
    }

    /** covered: tulisan di dalam tombol ini sudah ikut di label tombolnya, jadi tidak perlu diulang. */
    private void walk(AccessibilityNodeInfo n, List<El> out, int depth, boolean covered) {
        if (n == null || depth > 140 || out.size() >= 900) return;
        if (!n.isVisibleToUser()) {
            // Sebagian wadah salah melaporkan dirinya tidak terlihat padahal isinya tampak.
            Rect w = new Rect();
            n.getBoundsInScreen(w);
            if (depth > 100 || n.getChildCount() == 0 || !Rect.intersects(w, screen)) return;
            for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, depth + 1, covered);
            return;
        }
        boolean press = n.isClickable() || n.isLongClickable() || clickable(n);
        boolean act = press || n.isEditable() || n.isScrollable();
        String label = fullLabel(n);
        boolean slider = slider(n);
        // Tulisan anak sudah terwakili, kecuali label terpotong: saat itu isinya tetap ditampilkan.
        boolean covers = covered || !label.isEmpty() && label.length() < 190 && label(n).isEmpty();
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if ((act || slider || !label.isEmpty() && !covered || n.isPassword()) && r.intersect(screen) && r.width() > 2 && r.height() > 2) {
            El e = new El();
            e.node = n; e.label = label; e.box = r; e.password = n.isPassword(); e.act = act;
            e.kind = e.password ? "password" : n.isEditable() ? "edit"
                    : n.isCheckable() ? (n.isChecked() ? "switch on" : "switch off")
                    : press ? "button" : n.isScrollable() ? "scroll" : "text";
            // Ikon tanpa tulisan: nama dari pembuat aplikasinya, misalnya btn_export, sering cukup jelas.
            if (press && label.isEmpty()) e.hint = clue(n);
            if (slider) {
                AccessibilityNodeInfo.RangeInfo v = n.getRangeInfo();
                e.kind = "slider";
                e.act = true;
                if (label.isEmpty()) e.hint = clue(n);
                if (v != null) e.range = " = " + tidy(v.getCurrent()) + " (" + tidy(v.getMin()) + " to " + tidy(v.getMax()) + ")";
            }
            if ((act || slider) && !n.isEnabled()) e.kind += " disabled";
            if (n.isSelected()) e.kind += " selected";
            if (n.isEditable() && n.isFocused()) e.kind += " focused";
            out.add(e);
        }
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, depth + 1, covers);
    }

    /** Penggeser seperti kecerahan atau volume. Banyak yang tidak menandai dirinya bisa ditekan, jadi dulu tidak pernah terlihat AI. */
    private static boolean slider(AccessibilityNodeInfo n) {
        String c = String.valueOf(n.getClassName());
        return c.contains("SeekBar") || c.contains("Slider") || n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
    }
    private static String tidy(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.2f", v); }

    /** Petunjuk untuk tombol tanpa tulisan: keterangan tersembunyi, atau nama dari pembuat aplikasinya. */
    private static String clue(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo by = n.getLabeledBy();
        CharSequence role = n.getExtras().getCharSequence("AccessibilityNodeInfo.roleDescription");
        for (CharSequence c : new CharSequence[]{n.getTooltipText(), by == null ? null : by.getText(), n.getStateDescription()})
            if (c != null && c.toString().trim().length() > 0) return "(" + c.toString().trim() + ")";
        String id = idOf(n);
        // Namanya sering ada di gambar di dalamnya, bukan di tombolnya.
        for (int i = 0; id.isEmpty() && i < Math.min(4, n.getChildCount()); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) id = idOf(c); }
        return !id.isEmpty() ? "(" + id + ")" : role != null ? "(" + role + ")" : "";
    }

    private static String idOf(AccessibilityNodeInfo n) {
        String r = n.getViewIdResourceName();
        if (r == null) return "";
        r = r.substring(r.indexOf('/') + 1);
        return r.length() < 3 || r.matches("(?i)(container|root|content|layout|item|view|frame|wrapper|image|icon|button|btn)") ? "" : r; // tidak menjelaskan apa-apa
    }

    /** Aplikasi Flutter dan sejenisnya sering hanya mendaftarkan tindakannya, tanpa menandai tombolnya bisa ditekan. */
    private static boolean clickable(AccessibilityNodeInfo n) {
        return n.isClickable() || n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
    }

    private static int norm(int v, int size) { return Math.round(v * 1000f / size); }

    private static String label(AccessibilityNodeInfo n) {
        if (n.isPassword()) return "(kolom sandi)";
        StringBuilder s = new StringBuilder();
        for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription(), n.isEditable() ? n.getHintText() : null}) {
            if (c == null || c.length() == 0 || s.indexOf(c.toString()) >= 0) continue;
            if (s.length() > 0) s.append(" / ");
            s.append(c);
        }
        return s.length() > 300 ? s.substring(0, 300) : s.toString();
    }

    private static void childText(AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        for (int i = 0; depth < 6 && sb.length() < 200 && i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            String t = label(c);
            if (!t.isEmpty()) sb.append(t).append(' ');
            childText(c, sb, depth + 1);
        }
    }

    /** JPEG base64, atau "" bila layar tidak boleh difoto. */
    /** Bagian layar yang diminta AI untuk diperbesar, atau null untuk seluruh layar. */
    private volatile Rect zoom;

    private String screenshot(int maxSide, List<El> marks) throws InterruptedException {
        barStyle(0f, true);
        Thread.sleep(60); // beri satu-dua frame supaya bar tidak ikut terfoto
        try {
            return shoot(maxSide, marks);
        } finally {
            barStyle(1f, true);
        }
    }

    private String shoot(int maxSide) throws InterruptedException { return shoot(maxSide, null); }

    private String shoot(int maxSide, List<El> marks) throws InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> out = new AtomicReference<>("");
            AtomicBoolean tooSoon = new AtomicBoolean();
            takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult s) {
                    try {
                        out.set(encode(s, maxSide, marks, marks == null ? null : zoom));
                    } finally {
                        s.getHardwareBuffer().close();
                        done.countDown();
                    }
                }
                @Override public void onFailure(int code) {
                    tooSoon.set(code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT);
                    done.countDown();
                }
            });
            done.await(5, TimeUnit.SECONDS);
            if (!out.get().isEmpty() || !tooSoon.get()) return out.get(); // layar terlindungi tidak perlu diulang
            Thread.sleep(1100); // Android membatasi jarak antar-screenshot.
        }
        return "";
    }

    /** Potret 48x96 abu-abu dari foto terakhir, tanpa bilah jam di atas. */
    private static volatile byte[] thumb = new byte[0];

    private static byte[] tiny(Bitmap full) {
        int skip = full.getHeight() / 20;
        Bitmap cut = Bitmap.createBitmap(full, 0, skip, full.getWidth(), full.getHeight() - skip), t = Bitmap.createScaledBitmap(cut, 48, 96, true);
        int[] px = new int[48 * 96];
        t.getPixels(px, 0, 48, 0, 0, 48, 96);
        byte[] out = new byte[px.length];
        for (int i = 0; i < px.length; i++) out[i] = (byte) ((Color.red(px[i]) * 3 + Color.green(px[i]) * 6 + Color.blue(px[i])) / 10);
        return out;
    }

    /** Jumlah titik yang jelas berubah. Satu ikon kecil yang berganti warna sudah cukup untuk dihitung. */
    static int change(byte[] a, byte[] b) {
        if (a.length != b.length || a.length == 0) return Integer.MAX_VALUE;
        int n = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs((a[i] & 255) - (b[i] & 255)) > 14) n++;
        return n;
    }

    /** Nomor elemen dan penggaris 0-1000, supaya AI tidak menebak posisi. */
    private static void annotate(Bitmap b, float k, List<El> marks, int ox, int oy, int fullW, int fullH) {
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        float size = Math.max(11f, Math.max(b.getHeight(), b.getWidth()) / 95f), h = size * 1.25f;
        boolean part = ox > 0 || oy > 0 || b.getHeight() < fullH * k - 2 || b.getWidth() < fullW * k - 2;
        p.setTextSize(size);
        long all = (long) b.getWidth() * b.getHeight();
        List<android.graphics.RectF> used = new ArrayList<>();
        for (int i = 0; i < marks.size(); i++) {
            El e = marks.get(i);
            float l = (e.box.left - ox) * k, u0 = (e.box.top - oy) * k, r = (e.box.right - ox) * k, d = (e.box.bottom - oy) * k, w = r - l, t = d - u0;
            if (!e.act || w * t > all * (part ? .8f : .3f) || w < 6 || t < 6 || r < 4 || d < 4 || l > b.getWidth() - 4 || u0 > b.getHeight() - 4) continue; // wadah besar hanya menutupi isinya
            String id = String.valueOf(i);
            float tw = p.measureText(id) + size * .5f, x = Math.max(0, Math.min(b.getWidth() - tw, l)), y = Math.max(0, Math.min(b.getHeight() - h, u0));
            android.graphics.RectF tag = new android.graphics.RectF(x, y, x + tw, y + h);
            for (int tries = 0; tries < 4; tries++) {
                boolean hit = false;
                for (android.graphics.RectF u : used) if (android.graphics.RectF.intersects(u, tag)) { hit = true; tag.offset(0, u.bottom - tag.top + 1); break; }
                if (!hit) break;
            }
            used.add(tag);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, size / 11));
            p.setColor(0x99FF2D55);
            c.drawRect(l, u0, r, d, p);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(0xE6D3123F);
            c.drawRect(tag, p);
            p.setColor(Color.WHITE);
            c.drawText(id, tag.left + size * .25f, tag.top + size, p);
        }
        p.setTextSize(size * .85f);
        int stepX = tick(b.getWidth() / k / fullW * 1000), stepY = tick(b.getHeight() / k / fullH * 1000);
        for (int v = stepX; v < 1000; v += stepX) {
            float x = (fullW * v / 1000f - ox) * k;
            if (x < size || x > b.getWidth() - size) continue;
            p.setStrokeWidth(Math.max(1f, size / 8));
            p.setColor(0xFFFFD60A);
            c.drawLine(x, 0, x, size * .6f, p);
            outlined(c, p, String.valueOf(v), x + 2, size * .85f);
        }
        for (int v = stepY; v < 1000; v += stepY) {
            float y = (fullH * v / 1000f - oy) * k;
            if (y < size || y > b.getHeight() - size) continue;
            p.setStrokeWidth(Math.max(1f, size / 8));
            p.setColor(0xFFFFD60A);
            c.drawLine(0, y, size * .6f, y, p);
            outlined(c, p, String.valueOf(v), size * .7f, y + size * .3f);
        }
    }

    /** Jarak angka penggaris: rapat bila yang terlihat hanya sebagian kecil layar. */
    private static int tick(float span) { return span > 600 ? 100 : span > 250 ? 50 : span > 100 ? 20 : 10; }

    private static void outlined(android.graphics.Canvas c, android.graphics.Paint p, String s, float x, float y) {
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setColor(0xCC000000);
        c.drawText(s, x, y, p);
        p.setStyle(android.graphics.Paint.Style.FILL);
        p.setColor(0xFFFFD60A);
        c.drawText(s, x, y, p);
    }

    private static String encode(ScreenshotResult s, int maxSide, List<El> marks, Rect area) {
        Bitmap hw = Bitmap.wrapHardwareBuffer(s.getHardwareBuffer(), s.getColorSpace());
        if (hw == null) return "";
        Bitmap soft = hw.copy(Bitmap.Config.ARGB_8888, false);
        int fullW = soft.getWidth(), fullH = soft.getHeight(), ox = 0, oy = 0;
        Rect cut = area == null ? null : new Rect(area);
        if (cut != null && cut.intersect(0, 0, fullW, fullH) && cut.width() > 8 && cut.height() > 8) {
            ox = cut.left; oy = cut.top;
            soft = Bitmap.createBitmap(soft, ox, oy, cut.width(), cut.height());
        }
        float k = Math.min(cut == null ? 1f : 3f, (float) maxSide / Math.max(soft.getWidth(), soft.getHeight()));
        Bitmap small = Bitmap.createScaledBitmap(soft, Math.round(soft.getWidth() * k), Math.round(soft.getHeight() * k), true);
        if (area == null) thumb = tiny(soft);
        if (marks != null) {
            if (!small.isMutable() || small == soft) small = small.copy(Bitmap.Config.ARGB_8888, true);
            annotate(small, k, marks, ox, oy, fullW, fullH);
        }
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, marks != null ? 72 : 65, b);
        return Base64.encodeToString(b.toByteArray(), Base64.NO_WRAP);
    }

    // ---------- Bertindak ----------

    private String act(JSONObject a, String type, List<El> els, String app) throws JSONException, InterruptedException {
        switch (type) {
            case "back": return result(performGlobalAction(GLOBAL_ACTION_BACK));
            case "home": return result(performGlobalAction(GLOBAL_ACTION_HOME));
            case "recents": return result(performGlobalAction(GLOBAL_ACTION_RECENTS));
            case "wait": Thread.sleep(Math.max(200, Math.min(10000, a.optInt("ms", 1500)))); return "ok";
            case "open_app": return openApp(a.getString("name"));
            case "search": return search(a.getString("where"), a.getString("query"));
            case "alarm": return alarm(a);
        }
        if (app.equals(getPackageName())) return "failed: this is the agent's own app, use home or open_app";
        // Layar bisa berubah selama model berpikir; jangan mengetuk aplikasi yang salah.
        for (int i = 0; i < 10 && !packageOf(getRootInActiveWindow()).equals(app); i++) Thread.sleep(120); // dialog izin butuh waktu untuk menutup
        if (!packageOf(getRootInActiveWindow()).equals(app)) return "failed: a different app is now in front, look again";
        El e = a.isNull("id") ? null : els.get(a.getInt("id"));
        if (e != null && (!e.node.refresh() || !e.node.isVisibleToUser() || stale(e)) && !relocate(e, app))
            return "failed: the element changed or disappeared, look again";

        if (type.equals("type")) {
            if (e != null) point(e.box.exactCenterX(), e.box.exactCenterY(), true);
            return type(a, e);
        }
        if (type.equals("tool")) return tool(a.getString("name"), app);
        if (type.equals("seek")) return seek(a.getDouble("time"), app);
        if (type.equals("split")) return split(a.getDouble("time"), app);
        if (type.equals("watch")) return watch(a.optDouble("from", 0), a.optDouble("to", -1), app);
        if (type.equals("cut")) return cutOut(a.getDouble("from"), a.getDouble("to"), app);
        if (type.equals("player")) return player(a.getString("do"), a.isNull("value") ? 0 : a.optDouble("value", 0), app);
        if (type.equals("read")) return read(app);
        if (type.equals("find")) return find(a.getString("text"), a.optString("dir", "down"), app);
        if (type.equals("scroll") && a.optString("until").toLowerCase(Locale.ROOT).contains("stop")) {
            String pace = a.optString("pace");
            return glide(a.getString("dir"), pace.equals("slow") ? -1 : pace.equals("fast") ? 1 : 0, false);
        }
        if (type.equals("scroll")) return scrollSure(a.getString("dir"), e, app);
        if (type.equals("slide")) return slide(a, e, els, app);
        if (type.equals("swipe") || type.equals("drag")) {
            point(px(a, "x1", true), px(a, "y1", false), type.equals("drag"));
            glide(px(a, "x2", true), px(a, "y2", false), type.equals("drag") ? 1500 : Math.max(100, Math.min(3000, a.optInt("ms", 350))));
        }
        if (type.equals("swipe"))
            return gesture(px(a, "x1", true), px(a, "y1", false), px(a, "x2", true), px(a, "y2", false), Math.max(100, Math.min(3000, a.optInt("ms", 350))));
        if (type.equals("drag")) return drag(px(a, "x1", true), px(a, "y1", false), px(a, "x2", true), px(a, "y2", false));
        if (type.equals("pinch")) return pinch(px(a, "x", true), px(a, "y", false), a.getString("dir").equals("out"));

        boolean hold = type.equals("long_press");
        if (e != null) {
            point(e.box.exactCenterX(), e.box.exactCenterY(), true);
            // Kursor bergerak sebentar; pastikan sasarannya masih sama.
            if (cursorMs > 0 && (!e.node.refresh() || stale(e)) && !relocate(e, app)) return "failed: the element changed or disappeared, look again";
            own(400);
            int action = hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
            // Sasaran tertutup keyboard: tutup dulu, supaya yang tertekan bukan huruf.
            if (ime().contains(e.box.centerX(), e.box.centerY())) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                Thread.sleep(450);
                check();
                if ((!e.node.refresh() || !e.node.isVisibleToUser() || stale(e)) && !relocate(e, app)) return "failed: the keyboard was closed and the screen moved, look again";
            }
            int n = attempts(app + "|" + type + "|" + words(e.label.isEmpty() ? e.hint : e.label) + "|" + e.box.centerX() / dp(48) + "," + e.box.centerY() / dp(48));
            if (n >= 3) return STUCK;
            // Cara pertama tidak berefek: sentuh sungguhan, lalu di titik lain pada tombol yang sama.
            if (n > 0 || e.lost) {
                float[] at = open(e.box);
                float tx = n >= 2 ? e.box.left + e.box.width() * .28f : at[0], ty = n >= 2 ? e.box.top + e.box.height() * .38f : at[1];
                return gesture(tx, ty, tx, ty, hold ? 900 : n >= 2 ? 120 : 70);
            }
            // Tulisan di dalam baris yang bisa ditekan: tekan barisnya, bukan tulisannya.
            AccessibilityNodeInfo press = e.node;
            for (int up = 0; press != null && up < 4 && !(hold ? press.isLongClickable() : clickable(press)); up++) press = press.getParent();
            if (press != null && !(hold ? press.isLongClickable() : clickable(press))) press = null;
            long began = SystemClock.uptimeMillis();
            if (press != null && press.performAction(action)) {
                if (hold || e.kind.startsWith("switch") || SENDS.matcher(e.label + e.hint).find() || TOUCH_ONLY.matcher(e.label).find()) return "ok"; // jangan sampai tertekan dua kali
                for (int i = 0; i < 12; i++) {
                    if (lastClick >= began || lastEvent >= began) return "ok";
                    Thread.sleep(50);
                }
                // Aplikasinya bilang "sudah" tapi tidak terjadi apa-apa: sentuh sungguhan.
                if (!e.node.refresh() || stale(e)) return "ok";
            }
            float[] at = open(e.box);
            return gesture(at[0], at[1], at[0], at[1], hold ? 800 : 70);
        }
        float x = px(a, "x", true), y = px(a, "y", false);
        El near = Native.visual(app) ? null : nearest(els, x, y);
        if (near != null) { x = near.box.exactCenterX(); y = near.box.exactCenterY(); }
        point(x, y, true);
        if (attempts(app + "|" + type + "|" + Math.round(x / dp(20)) + "," + Math.round(y / dp(20))) >= 3) return STUCK;
        return gesture(x, y, x, y, hold ? 800 : 70);
    }

    // ---------- Bilah alat editor ----------

    /** Geser bilah alat di bawah sampai tombolnya terlihat, lalu tekan. Tanpa bertanya ke AI di tiap geseran. */
    private String tool(String name, String app) throws JSONException, InterruptedException {
        String want = name.trim(), before = "";
        boolean right = true;
        long began = SystemClock.uptimeMillis();
        for (int i = 0; i < 14; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            List<El> now = new ArrayList<>();
            if (!observe(now).getString("app").equals(app)) return "failed: a different app is now in front, look again";
            El best = null;
            double top = .82;
            StringBuilder seen = new StringBuilder();
            float low = screen.height() * .84f, y = screen.height() * .935f;
            for (El e : now) {
                if (e.box.centerY() < low || e.label.isEmpty()) continue;
                y = e.box.exactCenterY();
                seen.append(e.label).append(e.box.left).append(';');
                double v = 0;
                for (String w : want.split("\\|")) v = Math.max(v, Hear.alike(e.label, w.trim()));
                // Tombol yang terpotong di tepi digeser dulu sampai utuh.
                if (v > top && e.box.centerX() > dp(16) && e.box.centerX() < screen.width() - dp(16)) { top = v; best = e; }
            }
            if (best != null) {
                status("Menekan " + best.label);
                own(400);
                float[] at = open(best.box);
                return gesture(at[0], at[1], at[0], at[1], 70);
            }
            if (seen.length() == 0) return "failed: no toolbar with names was found at the bottom, use the screenshot";
            if (i > 0 && seen.toString().equals(before)) {
                if (!right) return "failed: \"" + want + "\" is not on this toolbar. Buttons at its start: " + Diary.cut(seen.toString().replaceAll("\\d+;", ", "), 200) + ". Select a clip or go back to change the toolbar";
                right = false; // sampai ujung: cari ke arah sebaliknya
            }
            before = seen.toString();
            float a = screen.width() * (right ? .85f : .15f), b = screen.width() * (right ? .25f : .75f);
            GestureDescription.StrokeDescription move = new GestureDescription.StrokeDescription(line(a, y, b, y), 0, 260, true);
            play(true, move, move.continueStroke(line(b, y, b + 1, y), 0, 90, false));
            settle(120, 500);
        }
        return "failed: \"" + want + "\" was not found on the toolbar";
    }

    private static final Pattern NUMBER = Pattern.compile("\\s*([+\\-\u2212\u2013]?)\\s*(\\d{1,4}(?:[.,]\\d{1,2})?)\\s*(?:%|x|dB)?\\s*");

    /** Angka-angka di sekitar penggeser, menurut letaknya; yang berubah setelah digeser adalah nilainya. */
    private Map<Integer, Double> numbers(float y, String app) throws JSONException {
        Map<Integer, Double> r = new HashMap<>();
        List<El> now = new ArrayList<>();
        if (!observe(now).getString("app").equals(app)) return r;
        for (El e : now) {
            if (Math.abs(e.box.exactCenterY() - y) > dp(110)) continue;
            Matcher m = NUMBER.matcher(e.label);
            // Letak tulisannya sering ikut bergeser bersama kenopnya, jadi hanya barisnya yang dipakai sebagai tanda.
            if (m.matches()) r.merge(e.box.centerY() / Math.max(1, dp(8)), Double.parseDouble(m.group(2).replace(',', '.')) * (m.group(1).isEmpty() || m.group(1).equals("+") ? 1 : -1), (x, z) -> x);
        }
        return r;
    }

    /** Pegang kenopnya, geser pelan, diam sebentar, baru lepas: nilainya tidak ikut meluncur. */
    private String knob(float from, float to, float y) throws InterruptedException {
        point(from, y, true);
        float side = Math.signum(to - from) == 0 ? 1 : Math.signum(to - from);
        glide(to, y, 700);
        GestureDescription.StrokeDescription hold = new GestureDescription.StrokeDescription(line(from, y, from + side, y), 0, 140, true);
        GestureDescription.StrokeDescription move = hold.continueStroke(line(from + side, y, to, y), 0, 480, true);
        String r = play(true, hold, move, move.continueStroke(line(to, y, to + .5f, y), 0, 220, false));
        settle(110, 600);
        return r;
    }

    /** Baris bernama itu di panel. Bila belum tampak, panelnya digulir dari kolom namanya supaya tidak menyenggol penggeser. */
    private El row(String name, String app) throws JSONException, InterruptedException {
        String before = "";
        boolean down = true;
        for (int i = 0; i < 16; i++) {
            check();
            List<El> now = new ArrayList<>();
            if (!observe(now).getString("app").equals(app)) return null;
            El best = null;
            double top = .74;
            StringBuilder seen = new StringBuilder();
            for (El x : now) {
                if (x.label.isEmpty() || x.box.left > screen.width() * .5f || x.box.width() > screen.width() * .6f) continue;
                if (x.box.centerY() > screen.height() * .6f) seen.append(x.label).append(x.box.top / 12).append(';');
                double v = 0;
                for (String w : name.split("\\|")) v = Math.max(v, x.label.trim().equalsIgnoreCase(w.trim()) ? 1 : Hear.alike(x.label, w.trim()));
                // Judul panel di bilah paling bawah bukan baris pengaturan.
                if (v > top && x.box.centerY() < screen.height() * .935f) { top = v; best = x; }
            }
            if (best != null) return best;
            if (!Native.visual(app)) return null;
            if (seen.toString().equals(before)) { if (!down) return null; down = false; }
            before = seen.toString();
            float x = screen.width() * .1f, lo = screen.height() * .885f, hi = screen.height() * .765f, from = down ? lo : hi, to = down ? hi : lo;
            GestureDescription.StrokeDescription m = new GestureDescription.StrokeDescription(line(x, from, x, to), 0, 320, true);
            play(true, m, m.continueStroke(line(x, to, x + 1, to), 0, 110, false));
            settle(120, 500);
        }
        return null;
    }

    /** Foto pita layar di sekitar baris y, lalu cari garis dan kenopnya. */
    private Track track(float from, float y) throws InterruptedException {
        AtomicReference<Track> out = new AtomicReference<>();
        barStyle(0f, true);
        Thread.sleep(60);
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                CountDownLatch done = new CountDownLatch(1);
                AtomicBoolean soon = new AtomicBoolean();
                takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, new TakeScreenshotCallback() {
                    @Override public void onSuccess(ScreenshotResult s) {
                        try {
                            Bitmap hard = Bitmap.wrapHardwareBuffer(s.getHardwareBuffer(), s.getColorSpace());
                            Bitmap b = hard == null ? null : hard.copy(Bitmap.Config.ARGB_8888, false);
                            if (b == null) return;
                            int w = b.getWidth(), top = Math.max(0, Math.round(y) - dp(44)), h = Math.min(b.getHeight(), Math.round(y) + dp(44)) - top;
                            if (h < dp(40)) return;
                            int[] px = new int[w * h];
                            b.getPixels(px, 0, w, 0, top, w, h);
                            Track t = Track.find(px, w, h, Math.max(0, Math.round(from)), Math.round(y) - top, getResources().getDisplayMetrics().density);
                            if (t != null) t.y += top;
                            out.set(t);
                            b.recycle();
                        } catch (RuntimeException ignored) {
                        } finally {
                            s.getHardwareBuffer().close();
                            done.countDown();
                        }
                    }
                    @Override public void onFailure(int code) { soon.set(code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT); done.countDown(); }
                });
                done.await(5, TimeUnit.SECONDS);
                if (!soon.get()) break;
                Thread.sleep(400);
            }
        } finally {
            barStyle(1f, true);
        }
        return out.get();
    }

    /** Atur penggeser dengan melihat gambarnya. null bila garisnya tidak dikenali. */
    private String eye(float from, float y, double want, JSONObject a, String app, String name) throws InterruptedException, JSONException {
        Track t = track(from, y);
        if (t == null) return null;
        double min = a.has("min") ? a.getDouble("min") : t.middle ? -50 : 0, max = a.has("max") ? a.getDouble("max") : t.middle ? 50 : 100;
        if (max <= min) return "failed: min must be smaller than max";
        if (want < min || want > max) return "failed: this slider goes from " + tidy(min) + " to " + tidy(max);
        int left = t.left, right = t.right;
        double unit = (right - left) / (max - min);
        float to = (float) (left + (want - min) * unit);
        long first = Math.round(min + (t.knob - left) / unit), now = first;
        status((name.isEmpty() ? "Mengatur" : name) + " ke " + tidy(want));
        long began = SystemClock.uptimeMillis();
        for (int i = 0; i < 4; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            if (Math.abs(t.knob - to) <= Math.max(dp(1.5f), unit * .7)) return "ok: " + (name.isEmpty() ? "slider" : name) + " is now " + now + " (it was " + first + ", range " + tidy(min) + " to " + tidy(max) + ")";
            int was = t.knob;
            // Kalau kenopnya tidak ikut ditarik, sebagian penggeser mau melompat ke tempat yang diketuk.
            String r = i == 1 && now == first ? gesture(to, t.y, to, t.y, 80) : knob(was, to, t.y);
            if (!r.equals("ok")) return r;
            settle(150, 700);
            Track next = track(from, y);
            if (next == null) return "ok: moved, but the slider is no longer visible. Check it on the screenshot";
            t = next;
            now = Math.round(min + (t.knob - left) / unit);
            if (i >= 1 && t.knob == was && now == first) return "failed: the knob does not move. Something may be covering it, or this setting is locked";
        }
        return "ok: " + (name.isEmpty() ? "slider" : name) + " is now about " + now + " (wanted " + tidy(want) + ")";
    }

    /** Atur penggeser sampai menunjukkan angka yang diminta. */
    private String slide(JSONObject a, El e, List<El> els, String app) throws JSONException, InterruptedException {
        double want = a.getDouble("value");
        String name = a.optString("name").trim();
        if (e == null && !name.isEmpty()) {
            El row = row(name, app);
            if (row == null) return "failed: \"" + name + "\" was not found on this panel. Open the panel that has it, or read the names on the screenshot";
            float y = row.box.exactCenterY();
            String r = eye(row.box.left, y, want, a, app, name);
            if (r != null) return r;
            List<El> now = new ArrayList<>();
            observe(now);
            for (El x : now) if (x.kind.startsWith("slider") && Math.abs(x.box.exactCenterY() - y) < dp(40)) e = x;
            if (e == null) return "failed: no slider line was recognised beside " + row.label + ". Give x,y of its knob and x1,x2 of its ends from the screenshot";
        }
        if (e == null && !a.has("x")) {
            int n = 0;
            for (El x : els) if (x.kind.startsWith("slider")) { e = x; n++; }
            if (n != 1) return n == 0 ? "failed: no slider is in the element list. Give x,y of its knob and x1,x2 of its ends from the screenshot" : "failed: there are " + n + " sliders, give the id";
        }
        if (e != null && !e.node.refresh() && !relocate(e, app)) return "failed: the slider disappeared, look again";
        AccessibilityNodeInfo.RangeInfo v = e == null ? null : e.node.getRangeInfo();
        double min, max;
        float left, right, y, at;
        if (e != null) {
            e.node.getBoundsInScreen(e.box);
            if (e.box.height() > e.box.width() * 1.5) return "failed: this slider is vertical, use drag from its knob upwards or downwards and check the result";
            // Ujung jalurnya sedikit di dalam kotaknya, sebesar setengah kenop.
            float pad = Math.min(e.box.width() * .12f, Math.max(dp(8), Math.min(dp(16), e.box.height() / 2f)));
            left = e.box.left + pad; right = e.box.right - pad; y = e.box.exactCenterY();
            min = v != null ? v.getMin() : a.optDouble("min", 0);
            max = v != null ? v.getMax() : a.optDouble("max", 100);
            if (max <= min) { min = 0; max = 100; }
            at = v != null ? (float) (left + (v.getCurrent() - min) / (max - min) * (right - left)) : a.has("x") ? px(a, "x", true) : (left + right) / 2;
            // Permintaan memakai skala yang tertulis di layar, misalnya -50..50, sedangkan penggesernya sendiri 0..100.
            if (v != null && a.has("min") && a.has("max") && a.getDouble("max") > a.getDouble("min")) { min = a.getDouble("min"); max = a.getDouble("max"); v = null; }
        } else {
            String r = eye(Math.max(0, px(a, "x1", true) - dp(24)), px(a, "y", false), want, a, app, "");
            if (r != null) return r;
            left = px(a, "x1", true); right = px(a, "x2", true); y = px(a, "y", false); at = px(a, "x", true);
            min = a.optDouble("min", 0); max = a.optDouble("max", 100);
            if (max <= min || right - left < dp(40)) return "failed: x1,x2 must be the two ends of the slider and min smaller than max";
        }
        if (v != null && (want < min || want > max)) return "failed: this slider goes from " + tidy(min) + " to " + tidy(max);
        double unit = (right - left) / (max - min), step = Math.max((max - min) / 200, v != null && v.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT ? .5 : (max - min) >= 20 ? .5 : .02);
        status("Mengatur ke " + tidy(want));
        Map<Integer, Double> was = numbers(y, app);
        Integer row = null;
        Double shown = null;
        float to = (float) (left + (want - min) * unit);
        long began = SystemClock.uptimeMillis();
        for (int i = 0; i < 5; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            to = Math.max(left - dp(6), Math.min(right + dp(6), to));
            String r = knob(at, to, y);
            if (!r.equals("ok")) return r;
            float from = at;
            Double old = shown;
            at = to;
            if (v != null) {
                if (!e.node.refresh() || e.node.getRangeInfo() == null) return "ok";
                shown = (double) e.node.getRangeInfo().getCurrent();
                at = (float) (left + (shown - min) / (max - min) * (right - left));
                if (i == 1 && Math.abs(shown - v.getCurrent()) < 1e-6 && Math.abs(want - shown) > step) { // kenopnya tidak mau dipegang
                    Bundle b = new Bundle();
                    b.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, (float) want);
                    if (e.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), b)) { settle(120, 700); return "ok"; }
                    return "failed: the slider did not move";
                }
            } else {
                Map<Integer, Double> now = numbers(y, app);
                if (row == null) for (Map.Entry<Integer, Double> x : now.entrySet()) if (was.containsKey(x.getKey()) && !was.get(x.getKey()).equals(x.getValue())) { row = x.getKey(); old = was.get(row); break; }
                shown = row == null ? null : now.get(row);
                // Tidak ada angka yang ikut berubah: hasilnya dinilai AI dari screenshot.
                if (shown == null) return row != null || !was.isEmpty() && Math.abs(to - from) < 3 ? "ok" : "ok: moved to where " + tidy(want) + " should be, but its number cannot be read here. Check it on the screenshot, and slide again from the new knob position if needed";
            }
            if (Math.abs(shown - want) <= step) return "ok";
            // Pelajari lebar satu angka dari geseran barusan, lalu perbaiki.
            if (v == null && old != null && Math.abs(shown - old) >= 2 && Math.signum(shown - old) == Math.signum(to - from)) unit = Math.abs((to - from) / (shown - old));
            to = (float) (at + (want - shown) * unit);
            if (Math.abs(to - at) < 2) to = at + Math.signum((float) (want - shown)) * 2;
        }
        return "failed: the slider shows " + tidy(shown) + " instead of " + tidy(want) + ". Accept it if that is close enough, or look for plus and minus buttons";
    }

    private static final Pattern CLOCK = Pattern.compile("(?:(\\d{1,2}):)?(\\d{1,3}):(\\d{2})(?:[.,:](\\d{1,2}))?");
    private static double seconds(Matcher m) {
        return (m.group(1) == null ? 0 : Integer.parseInt(m.group(1)) * 3600) + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3));
    }

    /** Waktu di editor: {sekarang, panjang video, y tulisannya}; null bila tidak terbaca. Panjangnya -1 bila tidak tertulis. */
    private double[] clock(String app) throws JSONException {
        List<El> now = new ArrayList<>();
        if (!observe(now).getString("app").equals(app)) return null;
        List<El> found = new ArrayList<>();
        for (El e : now) {
            float y = e.box.exactCenterY() / screen.height(), x = e.box.exactCenterX() / screen.width();
            // Angka penggaris ada di sebelah kanan pada baris yang sama; yang dicari ada di kiri.
            if (y < .4f || y > .85f || x > .42f) continue;
            String t = e.label.trim();
            if (t.length() < 24 && t.replace("/", " ").trim().matches("(?:[\\d:.,]+\\s*){1,2}") && CLOCK.matcher(t).find()) found.add(e);
        }
        if (found.isEmpty()) return null;
        found.sort((a, b) -> Math.abs(a.box.centerY() - b.box.centerY()) > dp(12) ? a.box.centerY() - b.box.centerY() : a.box.left - b.box.left);
        double[] r = {-1, -1, found.get(0).box.exactCenterY()};
        for (El e : found) {
            if (Math.abs(e.box.exactCenterY() - r[2]) > dp(12)) continue;
            Matcher m = CLOCK.matcher(e.label);
            while (m.find()) { if (r[0] < 0) r[0] = seconds(m); else if (r[1] < 0) r[1] = seconds(m); }
        }
        return r[0] < 0 ? null : r;
    }

    /** Lebar satu detik di garis waktu, sebagai bagian dari lebar layar; dipelajari dari geseran sebelumnya. */
    private double perSecond = .15;
    private static final double REACH = .66;

    /** Geser garis waktu sejauh px piksel tanpa meluncur. Positif berarti maju. */
    private void slide(double px, float y) throws InterruptedException {
        float w = screen.width(), mid = w * .5f, d = (float) Math.max(-w * REACH, Math.min(w * REACH, px)), slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop() * Math.signum(d);
        float a = mid + d / 2 + slop, b = mid - d / 2;
        GestureDescription.StrokeDescription s = new GestureDescription.StrokeDescription(line(a, y, b, y), 0, 180 + Math.round(Math.abs(d) / w * 500), true);
        play(true, s, s.continueStroke(line(b, y, b + 1, y), 0, 140, false));
        settle(90, 450);
    }

    /** Pindah ke detik tertentu: geser, baca waktunya, perbaiki, sampai tepat. */
    private String seek(double want, String app) throws JSONException, InterruptedException {
        double[] c = clock(app);
        if (c == null) return "failed: the time of the video cannot be read here. Open the editor with the timeline first, or swipe the timeline and read the time on the screenshot";
        if (c[1] > 0 && want > c[1] + 1) return "failed: the video is only " + Math.round(c[1]) + " seconds long";
        status(String.format(Locale.ROOT, "Ke %d:%04.1f", (int) want / 60, want % 60));
        float w = screen.width();
        // Bagian kosong di bawah klip; bila di situ tidak bisa digeser, pakai baris penggaris.
        float[] rows = {screen.height() * .845f, (float) c[2]};
        int row = 0, stuck = 0;
        long began = SystemClock.uptimeMillis();
        // Waktunya hanya terbaca per detik. Masuk ke detik tujuan dari bawah dengan langkah kecil, lalu tambah pecahannya.
        double whole = Math.floor(want), per = Math.max(.003, perSecond) * w, lo = 0, hi = 1e9, sum = 0, base = c[0], far = w * REACH;
        boolean small = false;
        for (int i = 0; i < 70; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            double left = whole - c[0];
            if (left == 0 && small) {
                if (want - whole >= .1) slide((want - whole - .08) * per, rows[row]);
                return "ok";
            }
            if (whole == 0 && left == 0) { // awal video: mentok kiri itu pasti
                slide(-far, rows[row]);
                if (want >= .1) slide(want * per, rows[row]);
                return "ok";
            }
            small = left == 1;
            double go = left == 0 ? -1.05 * per : left > 1 ? (left - .7) * per : left == 1 ? Math.max(dp(4), .17 * per) : (left - .5) * per;
            if (whole == 0) go = -far;
            go = Math.max(-far, Math.min(far, go));
            slide(go, rows[row]);
            double[] next = clock(app);
            if (next == null) return "failed: the timeline is no longer visible, look again";
            double moved = next[0] - c[0];
            if (moved != 0) stuck = 0;
            else if (Math.abs(go) > per * 1.3) {
                stuck++;
                if (stuck == 2) row = 1 - row;
                if (stuck >= 6) return "failed: the timeline does not move at " + Math.round(c[0]) + " s. Close open panels or deselect first, then try again";
                per = Math.min(w, per * 1.6);
            }
            // Belajar lebar satu detik dari geseran searah yang dijumlahkan; tiap bacaan mempersempit kisarannya.
            if (sum * go < 0) { sum = 0; base = c[0]; }
            sum += go;
            double d = Math.abs(next[0] - base);
            if (d >= 2 && next[0] > 0 && (c[1] < 0 || next[0] < c[1] - 1)) {
                double x = Math.abs(sum) / (d + 1), y = Math.abs(sum) / (d - 1);
                if (Math.max(lo, x) <= Math.min(hi, y)) { lo = Math.max(lo, x); hi = Math.min(hi, y); } else { lo = x; hi = y; }
                per = Math.min(Math.max(Math.sqrt(Math.max(lo, 1) * Math.min(hi, w * 3)), lo), hi);
                perSecond = per / w;
            }
            c = next;
        }
        return "failed: the playhead is at " + Math.round(c[0]) + " s, not at " + want + ". Pinch the timeline (in when far away, out for precision) and try again";
    }

    /** Lembar contoh hasil menonton, dikirim ke AI pada langkah berikutnya. */
    private volatile String sheet = "";

    /** Foto layar utuh, atau null. */
    private Bitmap whole() throws InterruptedException {
        AtomicReference<Bitmap> out = new AtomicReference<>();
        for (int attempt = 0; attempt < 4; attempt++) {
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean soon = new AtomicBoolean();
            takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult s) {
                    try {
                        Bitmap hard = Bitmap.wrapHardwareBuffer(s.getHardwareBuffer(), s.getColorSpace());
                        if (hard != null) out.set(hard.copy(Bitmap.Config.ARGB_8888, false));
                    } finally {
                        s.getHardwareBuffer().close();
                        done.countDown();
                    }
                }
                @Override public void onFailure(int code) { soon.set(code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT); done.countDown(); }
            });
            done.await(5, TimeUnit.SECONDS);
            if (!soon.get()) break;
            Thread.sleep(350);
        }
        return out.get();
    }

    /** Bagian layar yang berisi video: dari tengah ke samping sampai latar polos editornya. */
    private static Rect stage(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), top = Math.round(h * .107f), end = Math.round(h * .563f), bg = b.getPixel(w / 50, h / 5);
        int[] side = {w / 2, w / 2};
        for (int d = 0; d < 2; d++) {
            int step = d == 0 ? -4 : 4, plain = 0;
            for (int x = w / 2; x > 3 && x < w - 4 && plain < 3; x += step) {
                boolean same = true;
                for (int y = top + 8; y < end - 8 && same; y += 24) {
                    int c = b.getPixel(x, y);
                    same = Math.abs(Color.red(c) - Color.red(bg)) + Math.abs(Color.green(c) - Color.green(bg)) + Math.abs(Color.blue(c) - Color.blue(bg)) < 10;
                }
                if (same) plain++; else { plain = 0; side[d] = x; }
            }
        }
        Rect r = new Rect(Math.max(0, side[0] - 4), top, Math.min(w, side[1] + 4), end);
        return r.width() < w / 4 ? new Rect(0, top, w, end) : r;
    }

    /** Tonton videonya: geser dari awal ke akhir, potret tiap beberapa detik, lalu susun jadi satu gambar bertanda waktu. */
    private String watch(double from, double to, String app) throws JSONException, InterruptedException {
        if (live != null) return "failed: use seek here and look at the video after each one";
        if (!new Store(this).on("vision", true)) return "failed: screenshots are turned off by the user, so the video cannot be watched";
        double[] c = clock(app);
        if (c == null) return "failed: open the editor with the timeline first";
        double end = c[1] > 0 ? c[1] : to > 0 ? to : 30;
        if (to <= 0 || to > end) to = end;
        if (from >= to) return "failed: the video is only " + Math.round(end) + " seconds long";
        int n = (int) Math.max(4, Math.min(12, Math.round((to - from) / (to - from > 24 ? 4 : 2))));
        String s = seek(from, app);
        if (!s.equals("ok")) return s;
        float rows = screen.height() * .845f;
        List<Bitmap> shots = new ArrayList<>();
        List<Double> when = new ArrayList<>();
        Rect stage = null;
        int cell = 0, tall = 0;
        long began = SystemClock.uptimeMillis();
        double w = screen.width(), at = from;
        for (int i = 0; i < n; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            status("Menonton video " + (i + 1) + "/" + n);
            double goal = from + (to - from - Math.min(.6, (to - from) / 20)) * i / (n - 1);
            // Cukup mendekati: waktu yang tertulis di gambar dibaca dari layarnya.
            for (int g = 0; g < 14 && goal - at > .35; g++) {
                double px = Math.min(w * REACH, (goal - at) * perSecond * w), was = at;
                slide(px, rows);
                c = clock(app);
                if (c == null) return "failed: the timeline is no longer visible, look again";
                at = Math.abs(c[0] + .5 - (at + px / (perSecond * w))) < 1.2 ? was + px / (perSecond * w) : c[0] + .5;
                if (c[0] + 1 >= end) break;
            }
            Thread.sleep(180); // pratinjaunya menyusul sedikit setelah garis waktunya
            barStyle(0f, true);
            Thread.sleep(60);
            Bitmap b;
            try { b = whole(); } finally { barStyle(1f, true); }
            if (b == null) continue;
            if (stage == null) {
                stage = stage(b);
                boolean high = stage.height() > stage.width() * 1.15f;
                cell = high ? 250 : 400;
                tall = Math.round(cell * stage.height() / (float) stage.width());
            }
            Bitmap part = Bitmap.createBitmap(b, stage.left, stage.top, stage.width(), stage.height());
            shots.add(Bitmap.createScaledBitmap(part, cell, tall, true));
            when.add(c[0]);
            b.recycle();
        }
        if (shots.size() < 2) return "failed: the video could not be photographed";
        int cols = cell == 250 ? Math.min(6, shots.size()) : Math.min(3, shots.size()), lines = (shots.size() + cols - 1) / cols, bar = 30;
        Bitmap all = Bitmap.createBitmap(cols * (cell + 6), lines * (tall + bar + 6), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas k = new android.graphics.Canvas(all);
        k.drawColor(Color.BLACK);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.YELLOW);
        p.setTextSize(24);
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        for (int i = 0; i < shots.size(); i++) {
            float x = i % cols * (cell + 6), y = i / cols * (tall + bar + 6);
            int sec = (int) Math.round(when.get(i));
            k.drawText(String.format(Locale.ROOT, "%d. %d:%02d (%d s)", i + 1, sec / 60, sec % 60, sec), x + 4, y + 23, p);
            k.drawBitmap(shots.get(i), x, y + bar, null);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        all.compress(Bitmap.CompressFormat.JPEG, 78, o);
        sheet = Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
        return "ok: watched " + shots.size() + " moments of the " + Math.round(end) + " second video; the playhead is now at " + Math.round(c[0]) + " s";
    }

    /** Bilah bawah tanpa klip terpilih. */
    private boolean mainBar(String app) throws JSONException {
        List<El> now = new ArrayList<>();
        if (!observe(now).getString("app").equals(app)) return false;
        int n = 0;
        for (El e : now) if (e.box.centerY() > screen.height() * .84f && e.label.trim().matches("(?i)audio|teks|text|efek|effects?|overlay|stiker|stickers?")) n++;
        return n >= 2;
    }

    /** Buang satu bagian: potong di belakang, potong di depan, hapus yang di antaranya, lalu cocokkan panjang videonya. */
    private String cutOut(double from, double to, String app) throws JSONException, InterruptedException {
        double[] c = clock(app);
        if (c == null) return "failed: open the editor with the timeline first";
        double before = c[1];
        if (before > 0 && from >= before) return "failed: the video is only " + Math.round(before) + " seconds long";
        if (before > 0 && from <= .15 && to >= before) return "failed: that would remove the whole video";
        String r;
        if (before < 0 || to < before - .3) {
            r = split(to, app);
            if (!r.equals("ok")) return r;
            settle(350, 1500);
        } else to = before;
        if (from > .15) {
            r = split(from, app);
            if (!r.equals("ok")) return "failed after the first split at " + to + " s: " + r;
            settle(350, 1500);
        } else {
            r = seek(0, app);
            if (!r.equals("ok")) return r;
        }
        // Lepas pilihan dulu, lalu pilih potongan tepat di kanan garis putih.
        for (int i = 0; i < 2 && !mainBar(app); i++) { gesture(screen.width() * .72f, screen.height() * .845f, screen.width() * .72f, screen.height() * .845f, 70); settle(250, 900); }
        if (!mainBar(app)) return "both splits are done, but not finished: the clip could not be deselected. Tap the part between " + from + " and " + to + " s, then tool Hapus|Delete";
        double wide = Math.min(.3, (to - from) * perSecond) * screen.width();
        float x = (float) (screen.width() / 2f + Math.max(dp(5), wide / 2)), y = screen.height() * .685f;
        gesture(x, y, x, y, 70);
        settle(300, 1200);
        if (mainBar(app)) return "both splits are done, but not finished: the middle part could not be selected. Tap it on the timeline, then tool Hapus|Delete";
        r = tool("Hapus|Delete", app);
        if (!r.equals("ok")) return "both splits are done, but not finished: " + r;
        settle(400, 1800);
        c = clock(app);
        if (c == null || c[1] < 0 || before < 0) return "ok: removed, check the length on the screenshot";
        double gone = before - c[1], want = to - from;
        if (Math.abs(gone - want) <= 1.3) return "ok: removed " + from + " to " + tidy(to) + " s, the video went from " + Math.round(before) + " to " + Math.round(c[1]) + " s";
        return "failed: the length changed by " + Math.round(gone) + " s instead of " + tidy(want) + ". Press undo until it is " + Math.round(before) + " s again, then do it by hand";
    }

    /** Ke detik itu, pilih klip di bawah garis putih, lalu pisahkan. */
    private String split(double at, String app) throws JSONException, InterruptedException {
        String r = seek(at, app);
        if (!r.equals("ok")) return r;
        if (mainBar(app)) { // bilah utama: "Edit" memilih klip yang ada di garis putih
            r = tool("Edit", app);
            if (!r.equals("ok")) return "failed: the playhead is at the right second, but the clip could not be selected. Tap the clip, then use tool Pisahkan|Bagi|Split";
            settle(350, 1200);
        }
        r = tool("Pisahkan|Pisah|Bagi|Belah|Split", app);
        return r.equals("ok") ? r : "failed: the playhead is at the right second, but the split button was not found (" + r + "). Select the clip and look at its toolbar";
    }

    /** Titik di dalam kotak yang tidak tertutup jendela kecil lain, misalnya pintasan aksesibilitas bawaan HP. */
    private float[] open(Rect box) {
        List<Rect> cover = new ArrayList<>();
        try {
            long all = (long) screen.width() * screen.height();
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION || w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null && getPackageName().contentEquals(root.getPackageName())) continue; // bar sendiri dibuat tembus sentuh
                Rect r = new Rect();
                w.getBoundsInScreen(r);
                if (!r.isEmpty() && (long) r.width() * r.height() < all / 6) cover.add(r);
            }
        } catch (RuntimeException ignored) {}
        for (float[] at : new float[][]{{.5f, .5f}, {.72f, .5f}, {.28f, .5f}, {.5f, .75f}, {.5f, .25f}, {.85f, .8f}, {.15f, .2f}}) {
            int x = Math.round(box.left + box.width() * at[0]), y = Math.round(box.top + box.height() * at[1]);
            boolean hidden = false;
            for (Rect r : cover) hidden |= r.contains(x, y);
            if (!hidden) return new float[]{x, y};
        }
        return new float[]{box.exactCenterX(), box.exactCenterY()};
    }

    // ---------- Video ----------

    private static final Pattern SKIP_AD = Pattern.compile("(?i)(lewati|skip)( iklan| ads?)?|.*(skip_ad_button|modern_skip_ad).*"), SKIP_WAIT = Pattern.compile("(?i)(lewati|skip).{0,20}\\d+.*|.*\\b(bersponsor|sponsored|iklan \\d|ad \\d).*"),
            GEAR = Pattern.compile("(?i)(setelan|setelan lainnya|settings|opsi lainnya|more options|lainnya)|.*(player_settings|player_overflow).*"),
            SPEEDS = Pattern.compile("(?i).*(kecepatan pemutaran|playback speed|kecepatan putar).*"),
            FULLSCREEN = Pattern.compile("(?i).*(layar penuh|full ?screen).*"), CAPTIONS = Pattern.compile("(?i).*(subtitel|subtitle|teks|captions).*");

    private El pick(Pattern p) throws JSONException {
        List<El> now = new ArrayList<>();
        observe(now);
        for (El e : now) if (e.act && (p.matcher(e.label.trim()).matches() || !e.hint.isEmpty() && p.matcher(e.hint).matches())) return e;
        return null;
    }

    private El await(Pattern p, long ms) throws JSONException, InterruptedException {
        long end = SystemClock.uptimeMillis() + ms;
        while (true) {
            check();
            El e = pick(p);
            if (e != null || SystemClock.uptimeMillis() > end) return e;
            Thread.sleep(120);
        }
    }

    private void press(El e) throws InterruptedException {
        own(400);
        if (!clickable(e.node) || !e.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) gesture(e.box.exactCenterX(), e.box.exactCenterY(), e.box.exactCenterX(), e.box.exactCenterY(), 70);
    }

    /** Daerah video: seluruh layar bila mendatar, bagian atas bila tegak. */
    private Rect video(String app) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        for (String id : new String[]{"watch_player", "player_fragment_container", "player_view"}) {
            List<AccessibilityNodeInfo> l = root == null ? null : root.findAccessibilityNodeInfosByViewId(app + ":id/" + id);
            if (l == null || l.isEmpty()) continue;
            Rect r = new Rect();
            l.get(0).getBoundsInScreen(r);
            if (r.width() > screen.width() / 2 && r.height() > dp(100)) return r;
        }
        return screen.width() > screen.height() ? new Rect(screen) : new Rect(0, dp(36), screen.width(), dp(36) + screen.width() * 9 / 16);
    }

    /** Tombol video hanya muncul sebentar setelah disentuh: munculkan, lalu langsung ambil tombolnya. */
    private El control(Pattern p, String app) throws JSONException, InterruptedException {
        El e = pick(p);
        for (int i = 0; e == null && i < 2; i++) {
            Rect r = video(app);
            float x = r.exactCenterX(), y = r.top + r.height() * .24f; // di atas tombol jeda, supaya videonya tidak ikut berhenti
            gesture(x, y, x, y, 60);
            e = await(p, 1300);
        }
        return e;
    }

    private boolean media(int code) {
        android.media.AudioManager m = getSystemService(android.media.AudioManager.class);
        if (!m.isMusicActive() && code == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE) return true; // sudah berhenti
        m.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code));
        m.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code));
        return true;
    }

    private String player(String what, double value, String app) throws JSONException, InterruptedException {
        status("Mengatur video…");
        switch (what) {
            case "pause": media(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE); return "ok";
            case "play": media(android.view.KeyEvent.KEYCODE_MEDIA_PLAY); return "ok";
            case "next": media(android.view.KeyEvent.KEYCODE_MEDIA_NEXT); return "ok";
            case "skip_ad": return skipAd();
            case "fullscreen": case "captions": {
                El e = control(what.equals("fullscreen") ? FULLSCREEN : CAPTIONS, app);
                if (e == null) return "failed: that video button did not appear";
                press(e);
                return "ok";
            }
            case "forward": case "rewind": {
                // Ketuk dua kali di sisi video melompat 10 detik; ketukan tambahan menambah 10 detik lagi.
                int taps = 1 + (int) Math.max(1, Math.min(30, Math.round((value <= 0 ? 10 : value) / 10)));
                Rect r = video(app);
                float x = r.left + r.width() * (what.equals("forward") ? .82f : .18f), y = r.exactCenterY();
                GestureDescription.StrokeDescription[] s = new GestureDescription.StrokeDescription[Math.min(taps, 10)];
                for (int left = taps; left > 0; left -= s.length) {
                    s = new GestureDescription.StrokeDescription[Math.min(left, 10)];
                    for (int i = 0; i < s.length; i++) s[i] = new GestureDescription.StrokeDescription(line(x, y, x, y), i * 130L, 45);
                    if (!play(false, s).equals("ok")) return "failed: the taps on the video were interrupted";
                }
                return "ok";
            }
            default: break;
        }
        skipAdNow(); // setelan video terkunci selama iklan
        El sheet = pick(SPEEDS);
        if (sheet == null) {
            El gear = control(GEAR, app);
            if (gear == null) return "failed: the video settings button did not appear. Is a video open and not an ad?";
            press(gear);
            sheet = await(SPEEDS, 2500);
            if (sheet == null) return "failed: the settings panel opened without a playback speed item, look at it";
        }
        press(sheet);
        long end = SystemClock.uptimeMillis() + 2500;
        while (SystemClock.uptimeMillis() < end) {
            check();
            Thread.sleep(140);
            List<El> now = new ArrayList<>();
            observe(now);
            for (El e : now) if (e.act && Math.abs(Hear.rate(e.label) - value) < .01) { press(e); return "ok"; }
        }
        return "failed: the speed panel is open but has no " + value + "x button. Use its slider, plus or minus button, then close it";
    }

    private boolean skipAdNow() throws JSONException, InterruptedException {
        El e = pick(SKIP_AD);
        if (e == null) return false;
        press(e);
        return true;
    }

    private String skipAd() throws JSONException, InterruptedException {
        for (int i = 0; i < 60; i++) {
            check();
            if (skipAdNow()) return "ok";
            List<El> now = new ArrayList<>();
            observe(now);
            boolean ad = false;
            for (El e : now) ad |= SKIP_WAIT.matcher(e.label.trim()).matches();
            if (!ad && i > 2) return "failed: there is no ad with a skip button now";
            status("Menunggu tombol lewati iklan…");
            Thread.sleep(400);
        }
        return "failed: this ad cannot be skipped, it has to finish";
    }

    private volatile long adLook;

    /** Tekan "Lewati" begitu tombolnya muncul di YouTube, bila pengguna menyalakannya. */
    private void autoSkip(CharSequence pkg) {
        long now = SystemClock.uptimeMillis();
        if (pkg == null || !"com.google.android.youtube".contentEquals(pkg) || now - adLook < 900) return;
        adLook = now;
        if (!new Store(this).on("auto_skip", false)) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        for (String id : new String[]{"skip_ad_button", "modern_skip_ad_button", "skip_ad_button_container"})
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId("com.google.android.youtube:id/" + id))
                for (AccessibilityNodeInfo x = n; x != null; x = x.getParent()) if (x.isVisibleToUser() && x.isClickable()) { x.performAction(AccessibilityNodeInfo.ACTION_CLICK); return; }
        for (String word : new String[]{"Lewati", "Skip"})
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByText(word)) {
                if (!SKIP_AD.matcher(label(n).trim()).matches() || !n.isVisibleToUser()) continue;
                for (AccessibilityNodeInfo x = n; x != null; x = x.getParent()) if (x.isClickable()) { x.performAction(AccessibilityNodeInfo.ACTION_CLICK); return; }
            }
    }

    /** Isi halaman terakhir yang dibaca penuh; diteruskan ke AI satu kali. */
    private volatile String page = "";

    /** Baca seluruh halaman sambil menggulir, tanpa bertanya ke AI di tiap layar. */
    private String read(String app) throws InterruptedException, JSONException {
        java.util.LinkedHashSet<String> lines = new java.util.LinkedHashSet<>();
        String before = "";
        long began = SystemClock.uptimeMillis();
        int size = 0;
        for (int i = 0; i < 25 && size < 14000; i++) {
            check();
            if (yieldToUser && userTouch > began) break; // yang sudah terbaca tetap dipakai
            List<El> now = new ArrayList<>();
            if (!observe(now).getString("app").equals(app)) break;
            StringBuilder seen = new StringBuilder();
            for (El e : now) {
                seen.append(e.label).append(e.box.toShortString());
                if (!e.password && e.label.length() > 2 && lines.add(e.label)) size += e.label.length() + 1;
            }
            if (seen.toString().equals(before)) break;
            before = seen.toString();
            status("Membaca halaman… (" + (i + 1) + ")");
            scroll("down", widest(now, "down"));
            settle(200, 900);
        }
        if (size < 40) return "failed: this page has no readable text, use look instead";
        page = String.join("\n", lines);
        return "ok";
    }

    /** Gulir sendiri sampai tulisan yang dicari terlihat, tanpa bertanya ke AI di tiap layar. */
    private String find(String text, String dir, String app) throws InterruptedException, JSONException {
        String want = text.trim().toLowerCase(Locale.ROOT), before = "";
        long began = SystemClock.uptimeMillis();
        for (int i = 0; i <= 12; i++) {
            check();
            if (yieldToUser && userTouch > began) return "failed: the user took over and touched the screen";
            List<El> now = new ArrayList<>();
            JSONObject o = observe(now);
            if (!o.getString("app").equals(app)) return "failed: a different app is now in front, look again";
            StringBuilder seen = new StringBuilder();
            for (El e : now) {
                if (e.label.toLowerCase(Locale.ROOT).contains(want) || want.length() > 4 && Hear.alike(e.label, want) >= .85) return "ok";
                seen.append(e.label).append(e.box.toShortString());
            }
            if (i > 0 && seen.toString().equals(before)) return "failed: \"" + text + "\" is not on this page, scrolled to the end. Try the search, a menu, other words or another page";
            before = seen.toString();
            status("Mencari \"" + text + "\"…");
            scroll(dir, widest(now, dir));
            settle(220, 1000);
        }
        return "failed: \"" + text + "\" not found after 12 screens. Try the search, a menu, other words or another page";
    }

    /** Menggulir terus sampai pengguna berkata "stop" atau halamannya habis. */
    private volatile boolean gliding, glideOff, glideDirect;
    private volatile String glideDir = "down";
    private volatile int glidePace;
    private boolean glided;
    private Ears stopEar;

    /** Ucapan selama menggulir terus. true bila ucapan itu memang untuk gulirannya. */
    boolean glideHears(String said, boolean whole) {
        if (!gliding) return false;
        if (Hear.halts(said)) {
            haltedAt = SystemClock.uptimeMillis();
            if (glideDirect || live != null) glideOff = true; else halt();
            return true;
        }
        String s = whole || live != null ? Hear.steer(said) : null;
        if (s == null) return false;
        if (s.equals("slow")) glidePace = Math.max(-2, glidePace - 1);
        else if (s.equals("fast")) glidePace = Math.min(1, glidePace + 1);
        else glideDir = s;
        return true;
    }

    /** Selama tugas biasa mikrofon mati, jadi buka telinga kecil yang hanya menunggu "stop" dan arah. Dari thread utama. */
    private void openStopEar() {
        if (!gliding || ears != null || live != null || stopEar != null) return;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        Ears e = new Ears(this, () -> tts != null && tts.isSpeaking(), new Ears.Out() {
            @Override public void heard(ArrayList<String> guesses) { for (String g : guesses) if (glideHears(g, true)) return; }
            @Override public void partial(String text) { glideHears(text, false); }
            @Override public void ended(String message) { stopEar = null; status("Menggulir. Tekan Stop untuk berhenti"); }
        });
        e.gentle = true;
        if (e.start()) stopEar = e;
    }

    private boolean scrollable(String app) {
        if (app.isEmpty() || app.equals("unknown") || app.equals(getPackageName())) return false;
        android.content.pm.ResolveInfo h = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return h == null || !app.equals(h.activityInfo.packageName);
    }

    /** "ok" bila dihentikan pengguna, "ok: ..." bila habis, "note" bila ada permintaan lain, selain itu alasan gagalnya. */
    private String glide(String dir, int pace, boolean direct) throws InterruptedException, JSONException {
        String app = packageOf(getRootInActiveWindow());
        if (!scrollable(app)) { // perintahnya diketik di XC27 atau dari beranda
            status("Buka halaman yang mau digulir");
            for (int i = 0; i < 300 && !scrollable(app); i++) { check(); Thread.sleep(100); app = packageOf(getRootInActiveWindow()); }
            if (!scrollable(app)) return "failed: open the page to scroll first";
            settle(600, 2500);
        }
        if (Native.blocked(app)) return "failed: this app cannot be controlled";
        glideOff = false; glideDirect = direct; glideDir = dir; glidePace = pace;
        gliding = true;
        int before = interruptions, still = 0, away = 0;
        try {
            main.post(this::openStopEar);
            boolean mic = ears != null || live != null || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
            String say = mic ? "Menggulir. Bilang \"stop\" untuk berhenti" : "Menggulir. Tekan Stop untuk berhenti";
            status(say);
            android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
            while (!glideOff) {
                check();
                if (paused || interruptions != before) { // tombol Sela, atau perintah baru lewat suara
                    while (paused) { check(); Thread.sleep(100); }
                    return "note: the user said something new";
                }
                if (!power.isInteractive()) return "ok: the screen was turned off";
                // Pengguna boleh menggulir atau menyentuh sendiri; lanjut setelah jarinya diam.
                if (SystemClock.uptimeMillis() - userTouch < 2200 || SystemClock.uptimeMillis() - dragAt < 400) { Thread.sleep(100); continue; }
                String front = packageOf(getRootInActiveWindow());
                if (!front.equals(app)) { // notifikasi atau aplikasi lain: tunggu, jangan menggulir yang salah
                    if (++away == 1) status("Menunggu kembali ke halaman tadi");
                    if (away > 200) return "ok: the user left the page";
                    Thread.sleep(150);
                    continue;
                }
                if (away > 0) { away = 0; settle(300, 1200); }
                status(say);
                String now = glideDir;
                own(900);
                String r = scrollSure(now, null, app);
                if (!r.equals("ok")) {
                    // Daftar panjang sering masih memuat isi berikutnya.
                    if (++still >= 3) return "ok: reached the end";
                    Thread.sleep(1500);
                    continue;
                }
                still = 0;
                main.post(() -> { if (ears != null) ears.touch(); if (stopEar != null) stopEar.touch(); });
                El list = widestNow(now);
                CharSequence kind = list == null ? null : list.node.getClassName();
                boolean clips = app.equals("com.zhiliaoapp.musically") || app.equals("com.ss.android.ugc.trill") || kind != null && kind.toString().contains("ViewPager");
                int p = Math.max(-2, Math.min(1, glidePace));
                long rest = clips ? new long[]{15000, 10000, 6000, 2500}[p + 2] : new long[]{6000, 3500, 1700, 350}[p + 2], from = SystemClock.uptimeMillis();
                while (SystemClock.uptimeMillis() - from < rest && !glideOff && glideDir.equals(now) && glidePace == p && !paused && interruptions == before) { check(); Thread.sleep(80); }
            }
            return "ok";
        } finally {
            gliding = false;
            main.post(() -> { if (stopEar != null) { stopEar.stop(); stopEar = null; } });
        }
    }

    private El widestNow(String dir) throws JSONException {
        List<El> l = new ArrayList<>();
        observe(l);
        return widest(l, dir);
    }

    /** Gulir, lalu pastikan isinya memang bergerak. Bila tidak, coba dengan jari, lalu di bagian layar yang lain. */
    private String scrollSure(String dir, El e, String app) throws InterruptedException, JSONException {
        List<El> now = new ArrayList<>();
        observe(now);
        // Yang ditunjuk sering hanya tulisan di dalam daftar: gulir daftarnya.
        if (e != null && !e.node.isScrollable()) {
            AccessibilityNodeInfo up = e.node;
            for (int i = 0; up != null && i < 12 && !up.isScrollable(); i++) up = up.getParent();
            El list = null;
            if (up != null) { list = new El(); list.node = up; list.label = list.kind = ""; list.box = new Rect(); up.getBoundsInScreen(list.box); if (!list.box.intersect(screen)) list = null; }
            e = list;
        }
        if (e == null) e = widest(now, dir);
        String before = shape(app, now);
        boolean seen = now.size() > 3 && !Native.visual(app);
        String r = "ok";
        for (int way = 0; way < 3; way++) {
            check();
            if (way == 0 && e != null) r = scroll(dir, e);
            else r = drift(dir, way == 2 ? null : e, way == 2 ? .3f : .5f);
            if (!r.equals("ok")) return r;
            settle(110, 700);
            if (!seen) return "ok"; // layar gambar: hasilnya dinilai dari foto
            List<El> after = new ArrayList<>();
            if (!observe(after).getString("app").equals(app) || !shape(app, after).equals(before)) return "ok";
        }
        return "failed: nothing moved after three ways of scrolling " + dir + ". This is the end of the list, or this page does not scroll that way";
    }

    private String scroll(String dir, El e) throws InterruptedException {
        boolean fwd = dir.equals("down") || dir.equals("right"), vertical = dir.equals("down") || dir.equals("up");
        if (e != null && e.node.isScrollable()) {
            AccessibilityNodeInfo.AccessibilityAction exact = scrollAction(dir);
            List<AccessibilityNodeInfo.AccessibilityAction> can = e.node.getActionList();
            if (can.contains(exact) && e.node.performAction(exact.getId())) return "ok";
            // "Maju" pada deretan tab berarti pindah tab, bukan turun. Hanya dipakai bila arahnya pasti.
            CharSequence kind = e.node.getClassName();
            boolean pager = kind != null && kind.toString().contains("Pager") || can.contains(scrollAction("right")) || can.contains(scrollAction("left"));
            if (vertical != pager && e.node.performAction(fwd ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return "ok";
        }
        return drift(dir, e, .5f);
    }

    /** Gulir dengan jari. across: posisi jari pada sumbu lainnya, 0 sampai 1. */
    private String drift(String dir, El e, float across) throws InterruptedException {
        boolean fwd = dir.equals("down") || dir.equals("right"), vertical = dir.equals("down") || dir.equals("up");
        // Area yang terlalu kecil membuat jari hampir tidak bergerak.
        boolean room = e != null && (vertical ? e.box.height() : e.box.width()) > dp(180);
        Rect r = new Rect(room ? e.box : screen), k = ime();
        if (!room && vertical) { r.top += screen.height() / 8; r.bottom -= screen.height() / 8; }
        if (!k.isEmpty() && k.top > r.top + dp(120)) r.bottom = Math.min(r.bottom, k.top); // jangan menggulir di atas keyboard
        float cx = vertical ? r.left + r.width() * across : r.exactCenterX(), cy = vertical ? r.exactCenterY() : r.top + r.height() * .5f;
        float d = (vertical ? r.height() : r.width()) * 0.32f * (fwd ? 1 : -1);
        float x1 = vertical ? cx : cx + d, y1 = vertical ? cy + d : cy, x2 = vertical ? cx : cx - d, y2 = vertical ? cy - d : cy;
        // Jari berhenti dulu sebelum diangkat, supaya layar tidak meluncur dan melewatkan isinya.
        GestureDescription.StrokeDescription move = new GestureDescription.StrokeDescription(line(x1, y1, x2, y2), 0, 320, true);
        return play(true, move, move.continueStroke(line(x2, y2, x2 + 1, y2), 0, 110, false));
    }

    private static AccessibilityNodeInfo.AccessibilityAction scrollAction(String dir) {
        switch (dir) {
            case "up": return AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP;
            case "left": return AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT;
            case "right": return AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT;
            default: return AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN;
        }
    }

    /** Letak keyboard saat ini juga, atau kosong. Keyboard bisa muncul di antara dua tindakan. */
    private Rect ime() {
        Rect k = new Rect();
        try {
            for (AccessibilityWindowInfo w : getWindows()) if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) w.getBoundsInScreen(k);
        } catch (RuntimeException ignored) {}
        return keyboard = k;
    }

    /** Daftar bergulir terbesar yang pasti bisa digulir ke arah itu, atau null. */
    private static El widest(List<El> els, String dir) {
        El best = null;
        for (El e : els)
            if (e.node.isScrollable() && e.node.getActionList().contains(scrollAction(dir)) && (best == null || (long) e.box.width() * e.box.height() > (long) best.box.width() * best.box.height())) best = e;
        return best;
    }

    /** Ciri layar tanpa angka yang terus berubah, seperti waktu video, supaya tidak menunggu sia-sia. */
    private static String shape(String app, List<El> els) {
        StringBuilder b = new StringBuilder(app);
        for (El e : els) b.append('|').append(words(e.label)).append(e.box.left / 12).append(',').append(e.box.top / 12).append(',').append(e.box.bottom / 12);
        return b.toString();
    }

    private static String words(String s) { return s.replaceAll("[\\d\\s.,:%]+", " ").trim(); }

    /** Label elemen; tombol tanpa tulisan sendiri memakai tulisan di dalamnya. */
    private static String fullLabel(AccessibilityNodeInfo n) {
        String s = label(n);
        if (!s.isEmpty() || n.isEditable() || !(clickable(n) || n.isLongClickable())) return s;
        StringBuilder sb = new StringBuilder();
        childText(n, sb, 0);
        return sb.toString().trim();
    }

    private static final Pattern SENDS = Pattern.compile("(?i)kirim|send|post|publish|unggah|upload|bagikan|share|telepon|panggil|call|izinkan|delete|pay|buy|order");
    /** Titik yang jatuh sedikit di luar satu-satunya tombol terdekat digeser ke tengah tombol itu. */
    private El nearest(List<El> els, float x, float y) {
        El best = null;
        float top = dp(18), second = Float.MAX_VALUE;
        for (El e : els) {
            if (!e.act || e.kind.startsWith("scroll")) continue;
            float dx = Math.max(0, Math.max(e.box.left - x, x - e.box.right)), dy = Math.max(0, Math.max(e.box.top - y, y - e.box.bottom));
            float d = (float) Math.hypot(dx, dy);
            if (d == 0) return null; // sudah tepat di atas tombol
            if (d < top) { if (best != null) second = top; top = d; best = e; } else if (d < second) second = d;
        }
        return best != null && second > top + dp(8) && !TOUCH_ONLY.matcher(best.label).find() && !SENDS.matcher(best.label + best.hint).find() ? best : null; // tombol berisiko tidak pernah ditebak
    }

    private volatile String shownForm = "";

    /** Halaman sering dibangun ulang selama AI berpikir. Cari tombol yang sama di layar sekarang, lalu pakai yang itu. */
    private boolean relocate(El e, String app) throws JSONException {
        List<El> now = new ArrayList<>();
        if (!observe(now).optString("app").equals(app)) return false;
        String want = words(e.label);
        El best = null;
        double near = want.isEmpty() ? dp(40) : dp(420), second = Double.MAX_VALUE;
        for (El x : now) {
            if (x.act != e.act || x.password != e.password) continue;
            String has = words(x.label);
            // Label boleh sedikit berubah, misalnya "2 menit lalu" menjadi "baru saja".
            double like = has.equals(want) ? 1 : want.isEmpty() || has.isEmpty() ? 0 : Hear.alike(has, want);
            if (like < .75 || want.isEmpty() && !x.hint.equals(e.hint)) continue;
            double d = Math.hypot(x.box.exactCenterX() - e.box.exactCenterX(), x.box.exactCenterY() - e.box.exactCenterY()) + (1 - like) * dp(200);
            // Tombol di dalam tombol pada titik yang sama adalah tombol yang sama, bukan dua pilihan.
            boolean twin = best != null && (best.box.contains(x.box.centerX(), x.box.centerY()) || x.box.contains(best.box.centerX(), best.box.centerY()));
            if (d < near) { if (best != null && !twin) second = near; near = d; best = x; } else if (!twin) second = Math.min(second, d);
        }
        if (best == null || second - near < dp(24)) {
            // Layarnya persis seperti yang dilihat AI: posisinya masih benar walau sistem kehilangan jejak tombolnya.
            if (e.label.isEmpty() || SENDS.matcher(e.label + e.hint).find() || TOUCH_ONLY.matcher(e.label).find()) return false;
            if (!shape(app, now).equals(shownForm)) return false;
            e.lost = true;
            return true;
        }
        e.node = best.node; e.box = best.box; e.label = best.label; e.kind = best.kind; e.hint = best.hint;
        return true;
    }

    /** Berapa kali satu tombol sudah ditekan tanpa akibat apa pun. */
    private final java.util.Map<String, Integer> tries = new java.util.HashMap<>();
    private volatile String lastTap = "";
    private static final String STUCK = "refused: this was already pressed 3 times in different ways and nothing happened, so it does not work here. Choose something else: another button, a menu, the search, or go back and take a different route";

    private int attempts(String key) { lastTap = key; return tries.getOrDefault(key, 0); }

    private boolean stale(El e) {
        Rect r = new Rect();
        e.node.getBoundsInScreen(r);
        if (!r.intersect(screen)) return true;
        e.box = r;
        // Daftar yang digulir sering memakai ulang barisnya: isi harus tetap sama, kecuali angka seperti jam atau hitungan.
        return !words(fullLabel(e.node)).equals(words(e.label));
    }

    private String type(JSONObject a, El e) throws JSONException, InterruptedException {
        AccessibilityNodeInfo n = e != null ? e.node : findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (n == null) return "failed: no text field is focused, tap one first";
        if (n.isPassword()) return "refused: password field, use ask so the user fills it in";
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.getString("text"));
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
            n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            Thread.sleep(350);
            n.refresh();
        } else b = null;
        if (b != null && !n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) return "failed: this field does not accept text, tap it first or choose another";
        // Sebagian kolom menerima perintahnya tapi tidak menampilkan apa-apa.
        String wanted = a.getString("text").trim();
        Thread.sleep(120);
        if (!wanted.isEmpty() && n.refresh() && (n.getText() == null || n.isShowingHintText() || n.getText().toString().trim().isEmpty()))
            return "failed: the text did not appear in this field. Tap the field first, then type again";
        if (!a.optBoolean("submit")) return "ok";
        Thread.sleep(300);
        check();
        n.refresh();
        return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())
                ? "ok" : "text entered, but Enter failed; tap the search or send button";
    }

    private static final Pattern OPEN = Pattern.compile(
            "(?is)(?:tolong |coba )?buka(?:kan|in)? (?:aplikasi )?(.{2,30}?)(?:(?:\\s*[,.]\\s*|\\s+)(?:(?:lalu|dan|terus|kemudian|trus)\\s+)(.+)|[.!]?\\s*)");

    /** Paket dan nama tiap aplikasi. Membaca semua namanya lambat, jadi disimpan dan diperbarui di latar. */
    private static volatile List<String[]> apps = new ArrayList<>();
    private static volatile long appsAt;

    private void loadApps() {
        if (!apps.isEmpty() && SystemClock.elapsedRealtime() - appsAt < 5 * 60000) return;
        appsAt = SystemClock.elapsedRealtime();
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            List<String[]> l = new ArrayList<>();
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
                l.add(new String[]{r.activityInfo.packageName, r.loadLabel(pm).toString()});
            apps = l;
        }, "apps").start();
    }

    /** Kata yang perlu dikenali pengenal suara: kata panggilan dan nama aplikasi. */
    static ArrayList<String> words() {
        java.util.LinkedHashSet<String> w = new java.util.LinkedHashSet<>();
        AgentService s = instance;
        if (s != null) {
            s.loadApps();
            String wake = new Store(s).text("wake").trim();
            if (!wake.isEmpty()) w.add(wake);
        }
        for (String[] a : apps) if (w.size() < 100) w.add(a[1]);
        return new ArrayList<>(w);
    }

    /** Paket dan nama aplikasi yang bunyinya cocok, atau null. */
    private String[] findApp(String name) {
        loadApps();
        List<String[]> now = apps;
        List<String> labels = new ArrayList<>();
        for (String[] a : now) labels.add(a[1]);
        int i = Hear.app(name, labels);
        return i < 0 ? null : now.get(i);
    }

    private boolean launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        return i != null && opened(i, pkg);
    }

    /** Buka, lalu pastikan layarnya benar-benar berganti: sebagian HP memblokirnya tanpa pesan apa pun. Bukan untuk thread utama. */
    private boolean opened(Intent i, String pkg) {
        String from = packageOf(getRootInActiveWindow());
        if (!go(i)) return false;
        for (int n = 0; n < 40 && !stop; n++) {
            SystemClock.sleep(100);
            String now = packageOf(getRootInActiveWindow());
            if (now.equals(pkg) || !now.equals(from) && !now.equals("unknown")) return true;
            // Mode Live dan suara bisa membuat jendela lama masih terbaca sebentar; sesudah 1,5 detik di Xiaomi hampir pasti diblokir.
            if (n == 15 && Phone.blocksOpening(this)) break;
        }
        blockedOpen = true;
        return false;
    }

    /** Pernah gagal membuka aplikasi langsung pada tugas ini. */
    private volatile boolean blockedOpen;
    private static final String BY_HAND = "failed: this phone did not let the agent open it directly. Do it like a person: send home, use find or swipe between home pages to locate the app's icon, tap it, then use the app's own search.";

    private boolean go(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private String openApp(String name) {
        String want = name.toLowerCase(Locale.ROOT).trim();
        PackageManager pm = getPackageManager();
        String best = null;
        int bestScore = 0;
        StringBuilder all = new StringBuilder();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String label = r.loadLabel(pm).toString(), l = label.toLowerCase(Locale.ROOT);
            int score = l.equals(want) ? 3 : l.startsWith(want) ? 2 : !want.isEmpty() && l.contains(want) ? 1 : 0;
            if (score > bestScore) { bestScore = score; best = r.activityInfo.packageName; }
            if (all.length() < 450) all.append(label).append(", ");
        }
        if (best == null) { String[] near = findApp(name); if (near != null) best = near[0]; }
        return best == null ? "failed: app not found. Installed: " + all : launch(best) ? "ok" : BY_HAND;
    }

    /** Alamatnya tetap dari daftar ini; model hanya mengisi kata kuncinya. */
    private String search(String where, String query) {
        String pkg = null;
        String q = Uri.encode(query.length() > 200 ? query.substring(0, 200) : query);
        String url;
        switch (where) {
            case "youtube":
                Intent yt = new Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query);
                if (yt.resolveActivity(getPackageManager()) != null) return opened(yt, "com.google.android.youtube") ? "ok" : BY_HAND;
                url = "https://www.youtube.com/results?search_query=" + q; break;
            case "maps": url = "geo:0,0?q=" + q; break;
            case "route": url = "https://www.google.com/maps/dir/?api=1&destination=" + q; break;
            case "play": url = "market://search?q=" + q; break;
            case "shopee": url = "https://shopee.co.id/search?keyword=" + q; break;
            case "tokopedia": url = "https://www.tokopedia.com/search?q=" + q; break;
            case "spotify": url = "spotify:search:" + q; break;
            default: url = "https://www.google.com/search?q=" + q; pkg = Phone.browser(this);
        }
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg);
        if (view.resolveActivity(getPackageManager()) == null) return "failed: no app can open this search";
        return opened(view, pkg) ? "ok" : BY_HAND;
    }

    private String alarm(JSONObject a) {
        if (Phone.blocksOpening(this)) { blockedOpen = true; return BY_HAND; } // tanpa layar, gagalnya tidak akan terlihat
        return go(new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour"))
                .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute")).putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)) ? "ok" : "failed: the clock app refused, set it by hand";
    }

    private float px(JSONObject a, String k, boolean horizontal) throws JSONException {
        int size = horizontal ? screen.width() : screen.height();
        return Math.max(1f, Math.min(size - 2f, (float) a.getDouble(k) * size / 1000f));
    }

    private String gesture(float x1, float y1, float x2, float y2, long ms) throws InterruptedException {
        return play(false, new GestureDescription.StrokeDescription(line(x1, y1, x2, y2), 0, ms));
    }

    private static Path line(float x1, float y1, float x2, float y2) {
        Path p = new Path();
        p.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) p.lineTo(x2, y2);
        return p;
    }

    /** Tahan dulu sampai klip terangkat, geser pelan, lalu diam sebentar sebelum dilepas. */
    private String drag(float x1, float y1, float x2, float y2) throws InterruptedException {
        GestureDescription.StrokeDescription hold = new GestureDescription.StrokeDescription(line(x1, y1, x1 + 1, y1), 0, 650, true);
        GestureDescription.StrokeDescription move = hold.continueStroke(line(x1 + 1, y1, x2, y2), 0, 900, true);
        GestureDescription.StrokeDescription rest = move.continueStroke(line(x2, y2, x2 + 1, y2), 0, 200, false);
        return play(true, hold, move, rest);
    }

    private String pinch(float x, float y, boolean out) throws InterruptedException {
        // Jarak jari dibatasi supaya kedua jari tetap di dalam layar.
        float far = Math.min(screen.width() * .3f, Math.min(x, screen.width() - x) - 4), near = Math.min(dp(28), far / 2);
        if (far < dp(40)) return "failed: too close to the edge, pinch nearer the middle";
        float a = out ? near : far, b = out ? far : near;
        return play(false, new GestureDescription.StrokeDescription(line(x - a, y, x - b, y), 0, 500),
                new GestureDescription.StrokeDescription(line(x + a, y, x + b, y), 0, 500));
    }

    /** Mainkan goresan: bersamaan (beberapa jari) atau berurutan (satu jari yang tidak diangkat). */
    private String play(boolean inOrder, GestureDescription.StrokeDescription... strokes) throws InterruptedException {
        // Bar kendali dibuat tembus sentuh sebentar, supaya agen tidak menekan Stop miliknya sendiri.
        while (SystemClock.uptimeMillis() - dragAt < 400) { check(); Thread.sleep(80); } // bar sedang digeser pengguna
        barStyle(1f, false);
        CountDownLatch applied = new CountDownLatch(1);
        main.post(applied::countDown); // pastikan bar sudah benar-benar tembus sentuh sebelum jari turun
        applied.await(400, TimeUnit.MILLISECONDS);
        Thread.sleep(50);
        try {
            if (inOrder) {
                for (GestureDescription.StrokeDescription s : strokes) if (!send(s)) return result(false);
                return result(true);
            }
            return result(send(strokes));
        } finally {
            barStyle(1f, true);
        }
    }

    private boolean send(GestureDescription.StrokeDescription... strokes) throws InterruptedException {
        GestureDescription.Builder g = new GestureDescription.Builder();
        long ms = 0;
        for (GestureDescription.StrokeDescription s : strokes) { g.addStroke(s); ms = Math.max(ms, s.getDuration()); }
        own(ms + 700); // sentuhan buatan sendiri tidak dihitung sebagai sentuhan pengguna
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean();
        boolean sent = dispatchGesture(g.build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { ok.set(true); done.countDown(); }
            @Override public void onCancelled(GestureDescription d) { done.countDown(); }
        }, main);
        if (sent) done.await(ms + 3000, TimeUnit.MILLISECONDS);
        ownUntil = SystemClock.uptimeMillis() + 350; // HP yang sibuk terlambat melaporkan sentuhan; jangan dikira sentuhan pengguna
        return ok.get();
    }

    private static String result(boolean ok) { return ok ? "ok" : "failed"; }

    // ---------- Tampilan di atas aplikasi lain ----------

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private boolean night() { return Glass.night(this); }

    private TextView chip(String text, int color, int textColor) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(textColor);
        t.setTypeface(getResources().getFont(R.font.inter_semibold));
        t.setTextSize(15);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(44));
        t.setBackground(Glass.solid(color, dp(22)));
        Glass.springy(t);
        return t;
    }

    private static WindowManager.LayoutParams overlay(int w, int h, int flags) {
        return new WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
    }

    private void remove(View v) {
        if (v == null) return;
        try { wm.removeView(v); } catch (IllegalArgumentException ignored) {}
    }

    /** Bar saat agen bekerja: Stop, Sela, dan apa yang sedang dilakukan. */
    private void showBar() {
        remove(bar);
        bar = new DragBar();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Glass.frost(night(), dp(26), dp(1)));
        TextView st = chip("Stop", Glass.RED, Color.WHITE);
        st.setOnClickListener(v -> halt());
        boolean talk = live != null || ears != null;
        TextView in = chip(talk ? "Senyap" : "Sela", night() ? 0x33FFFFFF : 0x14000000, Glass.ink(night()));
        in.setOnClickListener(v -> {
            Live l = live;
            Ears heard = ears;
            if (l == null && heard == null) { interruptAgent(); return; }
            boolean quietNow = l != null ? l.toggleMute() : heard.toggleMute();
            in.setText(quietNow ? "Bicara" : "Senyap");
            status(quietNow ? "Mikrofon dimatikan" : "Silakan bicara");
        });
        barText = new TextView(this);
        barText.setTextColor(Glass.ink(night()));
        barText.setTextSize(12);
        barText.setMaxLines(2);
        barText.setEllipsize(TextUtils.TruncateAt.END);
        barText.setPadding(dp(8), 0, dp(10), 0);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.leftMargin = dp(4);
        bar.addView(st);
        bar.addView(in, gap);
        bar.addView(barText, new LinearLayout.LayoutParams(dp(116), -2));
        TextView hide = bar.hide = chip("‹", night() ? 0x33FFFFFF : 0x14000000, Glass.ink(night()));
        hide.setContentDescription("Sembunyikan bilah ke tepi layar");
        hide.setOnClickListener(v -> { new Store(this).p.edit().putBoolean("bar_small", true).apply(); foldBar(true); });
        bar.addView(hide);
        View tab = new View(this);
        tab.setContentDescription("Tampilkan bilah XC27");
        tab.setOnClickListener(v -> { new Store(this).p.edit().putBoolean("bar_small", false).apply(); foldBar(false); });
        bar.tab = tab;
        bar.addView(tab, new LinearLayout.LayoutParams(dp(22), dp(56)));
        WindowManager.LayoutParams p = overlay(-2, -2,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        wm.addView(bar, p);
        foldBar(new Store(this).on("bar_small", false));
    }

    private volatile long dragAt = -1000;

    /** Ruang yang boleh ditempati bar dan tombol melayang: layar tanpa bilah status dan navigasi. */
    private Rect room() {
        WindowMetrics m = wm.getMaximumWindowMetrics();
        android.graphics.Insets i = m.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return new Rect(0, 0, m.getBounds().width() - i.left - i.right, m.getBounds().height() - i.top - i.bottom);
    }

    /** Posisi disimpan sebagai bagian dari ruang kosong (0 sampai 1), jadi tetap pas saat layar diputar dan tidak pernah keluar layar. */
    private static int spread(float part, int space, int size) { return Math.round(Math.max(0, Math.min(1, part)) * Math.max(0, space - size)); }
    private static float share(int at, int space, int size) { return space <= size ? 0 : Math.max(0, Math.min(1, at / (float) (space - size))); }

    /** Bar yang bisa digeser dari bagian mana pun, termasuk dari tombolnya: ketukan tetap ketukan, geseran memindahkan bar. */
    private final class DragBar extends LinearLayout {
        View tab;
        TextView hide;
        boolean small, dragging;
        private float fx, fy;
        private int sx, sy;

        private final Light light = new Store(AgentService.this).on("glow", true) ? new Light(this, dp(15), AgentService.this::mood) : null;

        DragBar() {
            super(AgentService.this);
            setWillNotDraw(false);
            setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), small ? 0 : dp(26)); }
            });
            setClipToOutline(true);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (light != null) light.start(); }
        @Override protected void onDetachedFromWindow() { if (light != null) light.stop(); super.onDetachedFromWindow(); }
        // Di atas latar bar, di belakang tombol dan tulisannya.
        @Override protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            if (light != null && !small) light.draw(c, getWidth(), getHeight(), dp(26));
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) { return track(e); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { touchedOutside(); return false; }
            track(e);
            return true;
        }

        private boolean track(MotionEvent e) {
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) getLayoutParams();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = false;
                    fx = e.getRawX(); fy = e.getRawY();
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) {
                        if (Math.hypot(e.getRawX() - fx, e.getRawY() - fy) < dp(8)) return false;
                        dragging = true;
                        fx = e.getRawX(); fy = e.getRawY(); sx = p.x; sy = p.y;
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    }
                    dragAt = SystemClock.uptimeMillis();
                    Rect r = room();
                    p.x = Math.max(0, Math.min(r.width() - getWidth(), Math.round(sx + e.getRawX() - fx)));
                    p.y = Math.max(0, Math.min(r.height() - getHeight(), Math.round(sy + e.getRawY() - fy)));
                    if (isAttachedToWindow()) wm.updateViewLayout(this, p);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!dragging) return false;
                    dragging = false;
                    drop(p);
                    return true;
                default: return dragging;
            }
        }

        /** Ingat tempat barunya. Garis tipis menempel ke tepi terdekat; bar penuh tinggal di tempat ia dilepas. */
        private void drop(WindowManager.LayoutParams p) {
            Rect r = room();
            android.content.SharedPreferences.Editor to = new Store(AgentService.this).p.edit();
            if (small) to.putFloat("tab_x", p.x + getWidth() / 2f > r.width() / 2f ? 1 : 0).putFloat("tab_y", share(p.y, r.height(), getHeight()));
            else to.putFloat("bar_x", share(p.x, r.width(), getWidth())).putFloat("bar_y", share(p.y, r.height(), getHeight()));
            to.apply();
            place();
        }

        void place() {
            android.content.SharedPreferences saved = new Store(AgentService.this).p;
            Rect r = room();
            float bx = saved.getFloat("bar_x", .5f);
            boolean right = saved.getFloat("tab_x", bx > .5f ? 1 : 0) > .5f;
            hide.setText(right ? "›" : "‹");
            // Garis 5dp yang terlihat, area sentuh 22dp supaya tetap mudah ditekan.
            tab.setBackground(new android.graphics.drawable.InsetDrawable(Glass.solid(Glass.RED, dp(3)), dp(right ? 15 : 2), 0, dp(right ? 2 : 15), 0));
            measure(MeasureSpec.makeMeasureSpec(r.width(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) getLayoutParams();
            p.x = spread(small ? (right ? 1 : 0) : bx, r.width(), getMeasuredWidth());
            p.y = spread(small ? saved.getFloat("tab_y", .35f) : saved.getFloat("bar_y", 0), r.height(), getMeasuredHeight());
            try { wm.updateViewLayout(this, p); } catch (IllegalArgumentException ignored) {} // sudah dilepas
        }
    }

    /** Bilah penuh di tempat pilihan pengguna, atau garis tipis di tepi. Pilihannya diingat; tombol Stop selalu satu ketukan jauhnya. */
    private void foldBar(boolean small) {
        if (bar == null) return;
        int last = bar.getChildCount() - 1;
        for (int i = 0; i <= last; i++) bar.getChildAt(i).setVisibility((i == last) == small ? View.VISIBLE : View.GONE);
        int pad = small ? 0 : dp(4);
        bar.setPadding(pad, pad, pad, pad);
        bar.setBackground(small ? null : Glass.frost(night(), dp(26), dp(1)));
        bar.small = small;
        bar.invalidateOutline();
        bar.place();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (bar != null) bar.place();
        closeMenu();
        if (bubble != null) refreshBubble();
    }

    private void status(String s) { main.post(() -> { if (bar != null) barText.setText(s); }); }

    private void barStyle(float alpha, boolean touchable) {
        main.post(() -> {
            if (pointer != null) pointer.veil(alpha);
            if (bar == null || !bar.isAttachedToWindow()) return;
            bar.setAlpha(alpha);
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) bar.getLayoutParams();
            int f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            int want = touchable ? p.flags & ~f : p.flags | f;
            if (want != p.flags) { p.flags = want; wm.updateViewLayout(bar, p); }
        });
    }

    private void interruptAgent() {
        if (!running.get() || stop) return;
        paused = true;
        interruptions++;
        dialog("Apa yang perlu diubah? Agen menunggu.", "", "Lanjutkan", "Batal", s -> {
            if (s != null && !s.trim().isEmpty()) synchronized (notes) { notes.add(s.trim()); }
            paused = false;
        });
    }

    /** Tombol melayang saat agen menganggur; bisa digeser. */
    void refreshBubble() {
        remove(bubble);
        bubble = null;
        if (running.get() || ears != null || !new Store(this).on("bubble", true)) return;
        long hidden = new Store(this).p.getLong("bubble_until", 0) - System.currentTimeMillis();
        main.removeCallbacks(showAgain);
        if (hidden > 0) { main.postDelayed(showAgain, hidden + 500); return; }
        final int size = dp(50);
        ImageView b = new ImageView(this);
        b.setImageResource(R.drawable.logo);
        b.setBackground(Glass.solid(Color.BLACK, dp(25)));
        b.setClipToOutline(true);
        android.graphics.drawable.GradientDrawable rim = Glass.solid(Color.TRANSPARENT, dp(25));
        rim.setStroke(dp(1), 0x73FFFFFF);
        b.setForeground(rim);
        b.setContentDescription("XC27: ketuk untuk menu cepat, tahan untuk mode Live");
        b.setOnClickListener(v -> quickMenu());
        WindowManager.LayoutParams p = overlay(size, size, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        android.content.SharedPreferences saved = new Store(this).p;
        Rect area = room();
        p.x = spread(saved.getFloat("bubble_x", .98f), area.width(), size);
        p.y = spread(saved.getFloat("bubble_y", .28f), area.height(), size);
        float[] at = new float[4];
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.animate().cancel();
                    v.setAlpha(1f);
                    at[0] = e.getRawX(); at[1] = e.getRawY(); at[2] = p.x; at[3] = p.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    p.x = Math.max(0, Math.min(area.width() - size, Math.round(at[2] + e.getRawX() - at[0])));
                    p.y = Math.max(0, Math.min(area.height() - size, Math.round(at[3] + e.getRawY() - at[1])));
                    if (v.isAttachedToWindow()) wm.updateViewLayout(v, p);
                    return true;
                case MotionEvent.ACTION_UP:
                    rest(v);
                    if (Math.hypot(e.getRawX() - at[0], e.getRawY() - at[1]) >= dp(8)) {
                        saved.edit().putFloat("bubble_x", share(p.x, area.width(), size)).putFloat("bubble_y", share(p.y, area.height(), size)).apply();
                        return true;
                    }
                    if (e.getEventTime() - e.getDownTime() > 450) openLive(); else v.performClick();
                    return true;
                default: return false;
            }
        });
        wm.addView(b, p);
        bubble = b;
        rest(b);
    }

    private final Runnable showAgain = this::refreshBubble;
    /** Meredup saat dibiarkan, supaya tidak menutupi isi layar. */
    private static void rest(View v) { v.animate().alpha(.5f).setStartDelay(2500).setDuration(500); }

    private View menu;
    private void closeMenu() { remove(menu); menu = null; }

    /** Menu tombol naga: saran untuk aplikasi yang terbuka, lalu bicara, tulis, atau Live. */
    private void quickMenu() {
        if (menu != null) { closeMenu(); return; }
        Store s = new Store(this);
        if (s.on("chat", false)) { compose(); return; } // mode ngobrol: sekali sentuh, langsung bicara
        String app = packageOf(getRootInActiveWindow());
        boolean plain = !scrollable(app), blocked = Native.blocked(app);
        boolean night = night();
        int ink = Glass.ink(night), quiet = night ? 0x33FFFFFF : 0x14000000;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(12), dp(10), dp(10));
        box.setBackground(Glass.frost(night, dp(26), dp(1)));
        box.setClickable(true); // ketukan di sela-selanya tidak menutup menu
        String title = "Mau dibantu apa?";
        if (!plain) try {
            title = "Di " + getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(app, 0));
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        TextView head = new TextView(this);
        head.setText(blocked ? title + ". XC27 tidak membaca aplikasi keuangan." : title);
        head.setTextSize(13);
        head.setTextColor(Glass.soft(night));
        head.setPadding(dp(12), 0, dp(12), dp(6));
        box.addView(head);
        List<String[]> list = new ArrayList<>();
        if (!blocked) java.util.Collections.addAll(list, plain ? Quick.HOME : Quick.of(app));
        List<String> before = s.recent();
        if (plain && !before.isEmpty()) list.add(0, new String[]{"Ulangi: " + Diary.cut(before.get(0), 40), before.get(0)});
        android.graphics.Typeface face = getResources().getFont(R.font.inter_regular);
        for (String[] x : list) {
            TextView t = new TextView(this);
            t.setText(x[0]);
            t.setTextSize(16);
            t.setTextColor(ink);
            t.setTypeface(face);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setMinHeight(dp(46));
            t.setPadding(dp(12), dp(6), dp(12), dp(6));
            Glass.pressable(t, dp(16), night);
            t.setOnClickListener(v -> { closeMenu(); quickRun(x[1]); });
            box.addView(t, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(8), 0, 0);
        TextView talk = chip("Bicara", Glass.RED, Color.WHITE), write = chip("Tulis", quiet, ink), hide = chip("Sembunyikan", quiet, ink);
        talk.setOnClickListener(v -> { closeMenu(); if (needAi()) listen(heard -> { if (heard != null && instance != null) start(heard); }); });
        write.setOnClickListener(v -> { closeMenu(); compose(); });
        hide.setOnClickListener(v -> {
            closeMenu();
            s.p.edit().putLong("bubble_until", System.currentTimeMillis() + 3600000).apply();
            refreshBubble();
            Toast.makeText(this, "Tombol naga disembunyikan 1 jam. Membuka XC27 memunculkannya lagi.", Toast.LENGTH_LONG).show();
        });
        TextView[] all = {talk, write, hide};
        for (int i = 0; i < all.length; i++) {
            all[i].setPadding(dp(8), dp(8), dp(8), dp(8));
            all[i].setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, i == 2 ? 1.45f : 1);
            if (i > 0) lp.leftMargin = dp(6);
            row.addView(all[i], lp);
        }
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));

        Rect area = room();
        int wide = Math.min(dp(312), area.width() - dp(24));
        box.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        android.widget.FrameLayout full = new android.widget.FrameLayout(this);
        full.setOnClickListener(v -> closeMenu());
        android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(wide, -2);
        at.gravity = Gravity.TOP | Gravity.LEFT;
        WindowManager.LayoutParams from = bubble == null ? null : (WindowManager.LayoutParams) bubble.getLayoutParams();
        boolean right = from == null || from.x > area.width() / 2;
        at.leftMargin = right ? area.width() - wide - dp(12) : dp(12);
        at.topMargin = Math.max(dp(8), Math.min(area.height() - box.getMeasuredHeight() - dp(8), from == null ? area.height() / 3 : from.y + dp(58)));
        full.addView(box, at);
        box.setPivotX(right ? wide : 0);
        box.setPivotY(0);
        box.setScaleX(.9f); box.setScaleY(.9f); box.setAlpha(0);
        WindowManager.LayoutParams p = overlay(-1, -1, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        p.dimAmount = .25f;
        try { wm.addView(full, p); } catch (WindowManager.BadTokenException e) { return; }
        menu = full;
        box.animate().scaleX(1).scaleY(1).alpha(1).setDuration(180).setInterpolator(new android.view.animation.DecelerateInterpolator());
    }

    private boolean needAi() {
        if (new Store(this).ready()) return true;
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Toast.makeText(this, "Sambungkan AI dulu.", Toast.LENGTH_SHORT).show();
        return false;
    }

    /** Perintah seperti gulir dan lewati iklan tidak butuh AI. */
    private void quickRun(String task) {
        if (Hear.glide(task) == null && Hear.quick(task) == null && Hear.player(task) == null && !needAi()) return;
        main.postDelayed(() -> { if (instance != null && !start(task)) Toast.makeText(this, "Agen masih berjalan.", Toast.LENGTH_SHORT).show(); }, 200); // biarkan aplikasinya kembali di depan
    }

    /** Mode ngobrol: setelah hasil selesai dibacakan, dengarkan perintah lanjutan. Diam berarti selesai. */
    private void listenNext() {
        if (instance == null || running.get() || dialogView == null) return; // hasil sudah ditutup: jangan mendengarkan
        if (tts != null && tts.isSpeaking()) { main.postDelayed(this::listenNext, 300); return; }
        cancelDialog();
        listen(heard -> {
            if (heard != null && instance != null && !FINISH.matcher(heard.trim()).matches()) begin(heard, true);
        });
    }

    /** Dari ubin Setelan Cepat: tutup panel dulu, lalu tanya tugasnya. */
    void composeFromTile() {
        performGlobalAction(Build.VERSION.SDK_INT >= 31 ? GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE : GLOBAL_ACTION_BACK);
        main.postDelayed(() -> {
            if (instance == null) return;
            if (live != null || ears != null && !running.get()) halt(); else if (running.get()) interruptAgent(); else compose();
        }, 500);
    }

    void openLive() {
        go(new Intent(this, LiveActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private void compose() {
        if (!new Store(this).ready()) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        if (new Store(this).on("chat", false)) { // mode ngobrol: sekali sentuh, langsung bicara
            listen(heard -> { if (heard != null && instance != null) start(heard); });
            return;
        }
        dialog("Mau dibantu apa?", "", "Jalankan", "Batal", s -> {
            if (s != null && !s.trim().isEmpty()) start(s.trim());
        });
    }

    /** Tanya pengguna dan tunggu. null berarti menolak atau berhenti. draft null berarti tanpa kolom teks. */
    /** Pengguna menekan "Izinkan semua" untuk pengiriman pada tugas ini. Tidak pernah berlaku untuk uang, penghapusan, atau izin HP. */
    private volatile boolean sendAll;
    private static final Pattern BULK = Pattern.compile("(?i)\\b(kirim|mengirim|send|post|posting|komentar|balas)\\b");

    private static boolean sends(String why, JSONObject a) { String all = why + " " + a; return BULK.matcher(all).find() && !TOUCH_ONLY.matcher(all).find() && !all.contains("di layar izin"); }
    private boolean bulk(String why, JSONObject a) { return sendAll && sends(why, a); }

    private boolean approve(String why, JSONObject a, boolean voice) throws InterruptedException {
        if (bulk(why, a)) return true;
        Extra[] more = sends(why, a) ? new Extra[]{new Extra("Izinkan semua", null)} : new Extra[0];
        String ok = prompt("Izinkan aksi ini?\n\n" + why, null, "Izinkan", "Tolak", voice, more);
        if ("semua".equals(ok)) sendAll = true;
        return ok != null;
    }

    private String prompt(String text, String draft, String yes, String no, boolean voice, Extra... more) throws InterruptedException {
        awaitResume();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> answer = new AtomicReference<>();
        main.post(() -> {
            dialog(text, draft, yes, no, s -> { answer.set(s); done.countDown(); }, more);
            View shown = dialogView;
            if (voice) main.postDelayed(() -> hearAnswer(shown, draft != null), 700);
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            main.post(this::cancelDialog);
            throw e;
        }
        return answer.get();
    }

    /** Izin yang menyangkut uang, penghapusan, pemasangan, atau pengaturan harus disentuh, supaya suara lain di ruangan tidak bisa menyetujuinya. */
    private static final Pattern TOUCH_ONLY = Pattern.compile("(?i)\\b(bayar|pay|beli|buy|order|pesan|checkout|transfer|top ?up|tarik|withdraw|langganan|subscribe|hapus|delete|remove|uninstall|reset|pembayaran|pembelian|konfirmasi|confirm|setuju|agree|accept|allow|instal|pengaturan)");
    private static final Pattern GIVE_UP = Pattern.compile("(?i)\\b(tidak|belum|nggak|enggak|gak|ga|tak)\\s+(bisa|dapat|ada|terlihat|tampak|menemukan|ditemukan|ketemu|muncul|tersedia)\\b|\\b(cannot|can't|couldn't|could not|unable to|not (found|visible|available))\\b");
    /** Hal yang hanya bisa dikerjakan pengguna sendiri. */
    private static final Pattern NEEDS_USER = Pattern.compile("(?i)\\b(sandi|password|pin|otp|kode|code|login|log in|sign in|masuk|captcha|verifikasi|verif\\w*|sidik jari|fingerprint)\\b");
    private static final Pattern YES = Pattern.compile("(?i)(ya,? |oke,? )?(saya |aku )?izinkan( ya| saja)?[.!]?");
    private static final Pattern NO = Pattern.compile("(?i).*\\b(tolak|tidak|jangan|batal|nggak|gak|enggak)\\b.*");
    private static final Pattern FINISH = Pattern.compile("(?i)(sudah |udah )?(selesai|berhenti|stop|cukup|tidak ada|terima kasih|makasih)[.!]?");

    /** Dengarkan jawaban untuk dialog yang sedang terbuka. Ucapan yang tidak jelas dibiarkan dijawab lewat layar. */
    private void hearAnswer(View box, boolean free) {
        if (box == null || dialogView != box || stop || instance == null) return;
        if (tts != null && tts.isSpeaking()) { main.postDelayed(() -> hearAnswer(box, free), 250); return; }
        if (ears == null) box.setVisibility(View.GONE); // beri tempat untuk tampilan pengenal suara
        listen(heard -> {
            if (dialogView != box) return;
            box.setVisibility(View.VISIBLE);
            if (heard == null) return;
            String h = heard.trim();
            if (free) { if (!h.isEmpty()) answer(h); }
            else if (NO.matcher(h).matches()) answer(null);
            else if (YES.matcher(h).matches()) answer("");
            else if (ears != null) hearAnswer(box, false); // belum jelas: dengarkan lagi
        });
    }

    private void listen(Answer to) {
        voiceAnswer = to;
        if (ears != null) return; // telinga Live sudah mendengarkan
        startActivity(new Intent(this, VoiceActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private interface Answer { void on(String s); }

    private static final class Extra {
        final String label; final Runnable run;
        Extra(String label, Runnable run) { this.label = label; this.run = run; }
    }

    /** Tutup dialog dan beri jawaban tepat satu kali. */
    private void answer(String s) {
        Answer a = dialogAnswer;
        if (dialogView != null) own(400);
        remove(dialogView);
        dialogView = null;
        dialogAnswer = null;
        if (ears != null) voiceAnswer = null; // sudah dijawab lewat sentuhan: ucapan berikutnya adalah perintah baru
        if (a != null) a.on(s);
    }

    private void cancelDialog() {
        Answer v = voiceAnswer;
        voiceAnswer = null;
        if (v != null) v.on(null);
        answer(null);
    }

    void onVoice(List<String> guesses) {
        main.postDelayed(() -> { // beri waktu aplikasi semula kembali ke depan
            Answer v = voiceAnswer;
            voiceAnswer = null;
            if (v == null) return;
            if (guesses.isEmpty()) { v.on(null); return; }
            String text = guesses.get(0).trim();
            spoken = Hear.others(guesses, text);
            v.on(text);
            spoken = "";
        }, 120);
    }

    private void dialog(String text, String draft, String yes, String no, Answer cb, Extra... extras) {
        cancelDialog();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(20), dp(20), dp(14));
        boolean night = night();
        int ink = Glass.ink(night), quiet = night ? 0x33FFFFFF : 0x14000000;
        box.setBackground(Glass.frost(night, dp(28), dp(1)));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(ink);
        t.setTypeface(getResources().getFont(R.font.inter_regular));
        t.setTextSize(16);
        t.setMaxLines(14);
        t.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        box.addView(t);
        EditText in = new EditText(this);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, 0);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.leftMargin = dp(8);
        if (draft != null) {
            in.setTextColor(ink);
            in.setText(draft);
            in.setSelection(draft.length());
            in.setMaxLines(5);
            box.addView(in, new LinearLayout.LayoutParams(-1, -2));
            TextView mic = chip("Bicara", quiet, ink);
            mic.setOnClickListener(v -> {
                // Lepas dialog tanpa menjawab, lalu buka lagi berisi hasil suara agar bisa diperiksa.
                String before = in.getText().toString().trim();
                remove(dialogView);
                dialogView = null;
                dialogAnswer = null;
                Answer again = heard -> {
                    if (stop && running.get() || instance == null) { if (cb != null) cb.on(null); return; }
                    String joined = heard == null ? before : before.isEmpty() ? heard : before + " " + heard;
                    dialog(text, joined, yes, no, cb);
                };
                listen(again);
            });
            row.addView(mic);
        }
        for (Extra x : extras) {
            TextView c = chip(x.label, quiet, ink);
            c.setFilterTouchesWhenObscured(true);
            c.setOnClickListener(v -> { if (x.run == null) answer("semua"); else { answer(null); x.run.run(); } });
            row.addView(c, new LinearLayout.LayoutParams(gap));
        }
        if (no != null) {
            TextView b = chip(no, quiet, ink);
            b.setOnClickListener(v -> answer(null));
            row.addView(b, gap);
        }
        TextView b = chip(yes, ink, night ? 0xFF111114 : Color.WHITE);
        b.setFilterTouchesWhenObscured(true);
        b.setOnClickListener(v -> answer(in.getText().toString()));
        row.addView(b, new LinearLayout.LayoutParams(gap));
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        int width = wm.getMaximumWindowMetrics().getBounds().width();
        WindowManager.LayoutParams p = overlay(Math.min(dp(380), width - dp(32)), -2, WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        p.dimAmount = 0.35f;
        if (Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled()) {
            p.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            p.setBlurBehindRadius(dp(18));
        }
        p.gravity = Gravity.CENTER;
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (draft != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : 0);
        try {
            wm.addView(box, p);
        } catch (WindowManager.BadTokenException e) { // layanan sedang dimatikan
            if (cb != null) cb.on(null);
            return;
        }
        dialogView = box;
        dialogAnswer = cb;
        if (draft != null) in.requestFocus();
    }
}
