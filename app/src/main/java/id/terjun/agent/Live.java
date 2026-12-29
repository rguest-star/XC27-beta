package id.terjun.agent;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Satu sesi Live: telinga, mulut, mata, dan tangan berjalan bersamaan di thread masing-masing. */
final class Live {
    private static final int IN = 16000, OUT = 24000, IDLE_MS = 4 * 60 * 1000;
    private final AgentService svc;
    private final Runnable onEnd;
    private final String key, about;
    private final LinkedBlockingQueue<byte[]> speech = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<JSONObject> calls = new LinkedBlockingQueue<>();
    private final Set<String> cancelled = ConcurrentHashMap.newKeySet();
    private final StringBuilder said = new StringBuilder();
    private volatile boolean on = true, ready, muted;
    private volatile long h, playing, active = SystemClock.elapsedRealtime();
    private volatile AudioTrack speaker;
    private volatile Thread hands;
    private volatile int link;

    Live(AgentService svc, String key, String about, Runnable onEnd) {
        this.svc = svc; this.key = key; this.about = about; this.onEnd = onEnd;
    }

    void start() {
        h = Native.liveOpen(key, about, String.join("\n", AgentService.words()), new Store(svc).on("decide", true), new Store(svc).text("live_voice"), Store.LEVELS[new Store(svc).liveMind()]);
        svc.liveStatus("Menyambung…");
        thread("live-mic", this::listen);
        thread("live-speaker", this::speak);
        thread("live-events", this::events);
        thread("live-eyes", this::look);
        hands = thread("live-hands", this::act);
    }

    private interface Work { void run() throws Exception; }

    private Thread thread(String name, Work w) {
        Thread t = new Thread(() -> {
            try { w.run(); }
            catch (InterruptedException ignored) {}
            catch (Throwable e) { stop("Mode Live berhenti: " + e.getMessage()); }
        }, name);
        t.start();
        return t;
    }

    boolean toggleMute() { muted = !muted; if (muted) hush(); return muted; }

    /** Boleh dipanggil dari thread mana pun, dan hanya bekerja sekali. */
    void stop(String message) {
        synchronized (this) { if (!on) return; on = false; }
        Native.liveClose(h);
        Thread t = hands;
        if (t != null) t.interrupt();
        hush();
        svc.liveEnded(this, message);
        onEnd.run();
    }

    // ---------- Telinga ----------

    @SuppressLint("MissingPermission") // sudah dipastikan LiveActivity sebelum sesi dimulai
    private void listen() throws Exception {
        int min = AudioRecord.getMinBufferSize(IN, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, IN,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, IN / 5 * 2));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) { mic.release(); throw new IllegalStateException("mikrofon tidak bisa dibuka"); }
        AcousticEchoCanceler echo = AcousticEchoCanceler.isAvailable() ? AcousticEchoCanceler.create(mic.getAudioSessionId()) : null;
        NoiseSuppressor noise = NoiseSuppressor.isAvailable() ? NoiseSuppressor.create(mic.getAudioSessionId()) : null;
        try {
            if (echo != null) echo.setEnabled(true);
            if (noise != null) noise.setEnabled(true);
            boolean clean = echo != null && echo.getEnabled();
            mic.startRecording();
            byte[] b = new byte[IN / 25 * 2]; // 40 milidetik
            while (on) {
                int n = mic.read(b, 0, b.length);
                if (n < 0) throw new IllegalStateException("mikrofon terputus");
                // Tanpa peredam gema, suara AI sendiri akan terdengar seperti pengguna: tunggu sampai ia selesai.
                boolean own = !clean && SystemClock.elapsedRealtime() < playing + 250;
                if (n > 0 && ready && !muted && !own) Native.liveSend(h, 0, Base64.encodeToString(b, 0, n, Base64.NO_WRAP));
            }
        } finally {
            if (echo != null) echo.release();
            if (noise != null) noise.release();
            mic.release();
        }
    }

    // ---------- Mulut ----------

    private void speak() throws Exception {
        int min = AudioTrack.getMinBufferSize(OUT, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(OUT).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, OUT / 5 * 2)).build();
        speaker = t;
        try {
            t.play();
            float heard = -1;
            while (on) {
                byte[] b = speech.poll(200, TimeUnit.MILLISECONDS);
                if (b == null) continue;
                playing = Math.max(playing, SystemClock.elapsedRealtime()) + b.length * 1000L / (OUT * 2);
                // Potongan kecil, supaya selaan langsung terasa.
                for (int i = 0; on && i < b.length && playing > 0; ) {
                    if (heard != AgentService.gain) t.setVolume(heard = AgentService.gain);
                    int n = t.write(b, i, Math.min(1920, b.length - i));
                    if (n <= 0) break;
                    i += n;
                }
            }
        } finally {
            speaker = null;
            t.release();
        }
    }

    /** Diam seketika: buang semua suara yang belum diputar. */
    private void hush() {
        speech.clear();
        playing = 0;
        AudioTrack t = speaker;
        if (t == null) return;
        try { t.pause(); t.flush(); t.play(); } catch (IllegalStateException ignored) {}
    }

    // ---------- Peristiwa dari AI ----------

    private void events() throws Exception {
        while (on) {
            String s = Native.livePoll(h, 500);
            if (SystemClock.elapsedRealtime() - active > IDLE_MS) { stop("Mode Live dimatikan karena lama tidak ada percakapan."); return; }
            if (s.isEmpty()) continue;
            JSONObject e = new JSONObject(s);
            switch (e.getString("type")) {
                case "ready": ready = true; active = SystemClock.elapsedRealtime(); svc.liveStatus("Silakan bicara"); break;
                case "reconnecting": ready = false; link++; calls.clear(); svc.liveStatus("Menyambung ulang…"); break;
                case "audio": if (!muted) speech.add(Base64.decode(e.getString("data"), Base64.DEFAULT)); break;
                case "interrupted": hush(); said.setLength(0); break;
                case "heard": active = SystemClock.elapsedRealtime(); svc.glideHears(e.getString("text"), false); svc.liveStatus("Kamu: " + e.getString("text").trim()); break;
                case "said":
                    active = SystemClock.elapsedRealtime();
                    said.append(e.getString("text"));
                    svc.liveStatus(said.length() > 90 ? "…" + said.substring(said.length() - 90) : said.toString());
                    break;
                case "busy":
                    active = SystemClock.elapsedRealtime();
                    if (e.optBoolean("on") && said.length() == 0) svc.liveStatus("Berpikir…");
                    break;
                case "turn": said.setLength(0); break;
                case "call": active = SystemClock.elapsedRealtime(); calls.add(e); break;
                case "cancel": cancelled.add(e.optString("id")); break;
                case "closed": stop(e.optString("text").isEmpty() ? null : "Mode Live terputus: " + e.getString("text")); return;
            }
        }
    }

    // ---------- Tangan ----------

    private void act() throws Exception {
        while (on) {
            JSONObject c = calls.take();
            String id = c.optString("id"), name = c.optString("name"), r;
            if (cancelled.remove(id)) continue;
            int from = link;
            try {
                switch (name) {
                    case "read_screen": r = svc.liveRead(); break;
                    case "control_phone": r = svc.liveAct(c.getJSONObject("args")); break;
                    case "end_session":
                        long until = SystemClock.elapsedRealtime() + 6000; // selesaikan salam penutup
                        Thread.sleep(800);
                        while (SystemClock.elapsedRealtime() < Math.min(until, playing + 300)) Thread.sleep(100);
                        stop(null);
                        return;
                    default: r = "unknown function";
                }
            } catch (JSONException e) {
                r = "error: " + e.getMessage();
            }
            active = SystemClock.elapsedRealtime();
            if (from == link) Native.liveResult(h, id, name, r); // sambungan baru tidak mengenal perintah lama
        }
    }

    // ---------- Mata ----------

    private void look() throws Exception {
        String last = "";
        while (on) {
            long began = SystemClock.elapsedRealtime();
            if (svc.liveLocked()) { stop("Layar terkunci, jadi mode Live dimatikan."); return; }
            if (ready) {
                String f = svc.liveFrame();
                // Layar yang tidak berubah tidak perlu dikirim lagi.
                if (!f.isEmpty() && !f.equals(last) && on) { Native.liveSend(h, 1, f); last = f; }
            }
            Thread.sleep(Math.max(100, 1050 - (SystemClock.elapsedRealtime() - began))); // batasnya 1 gambar per detik
        }
    }
}
