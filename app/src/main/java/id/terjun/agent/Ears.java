package id.terjun.agent;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.function.BooleanSupplier;

/** Mendengarkan terus lewat pengenal suara bawaan HP, tanpa API key. Hanya dipakai dari thread utama. */
final class Ears implements RecognitionListener {
    interface Out { void heard(ArrayList<String> guesses); void partial(String text); void ended(String message); }

    private static final int IDLE_MS = 10 * 60 * 1000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Out out;
    private final BooleanSupplier speaking;
    private SpeechRecognizer engine;
    private boolean on, muted, busy, segmented = Build.VERSION.SDK_INT >= 33;
    private int fails;
    private long active = SystemClock.elapsedRealtime(), opened, ownAt, grew;
    private String partial = "";
    private final AudioManager audio;
    /** Mengecilkan lagu atau video selama pengguna bicara, supaya suaranya tidak ikut tertangkap. */
    private final AudioFocusRequest duck = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();
    private boolean ducked;
    /** Jangan mengecilkan suara video, misalnya saat hanya menunggu kata "stop". */
    boolean gentle;

    Ears(Context c, BooleanSupplier speaking, Out out) {
        context = c; this.speaking = speaking; this.out = out;
        audio = c.getSystemService(AudioManager.class);
    }

    private void duck(boolean want) {
        if (want == ducked || want && gentle) return;
        ducked = want;
        if (want) audio.requestAudioFocus(duck); else audio.abandonAudioFocusRequest(duck);
    }

    boolean start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return false;
        on = true;
        main.post(tick);
        return true;
    }

    void stop() {
        on = false;
        main.removeCallbacks(tick);
        close();
    }

    boolean toggleMute() {
        muted = !muted;
        if (muted) close();
        return muted;
    }

    void touch() { active = SystemClock.elapsedRealtime(); }

    /** Detak kecil: diam selama XC27 sendiri bicara, dan buka lagi telinga begitu selesai. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!on) return;
            if (SystemClock.elapsedRealtime() - active > IDLE_MS) { stop(); out.ended("Mode Live dimatikan karena lama tidak ada percakapan."); return; }
            boolean own = speaking.getAsBoolean();
            if (own) { ownAt = SystemClock.elapsedRealtime(); if (busy) pause(); }
            else if (!busy) listen();
            // Kalimat sudah tidak bertambah: selesaikan sekarang, jangan menunggu batas hening bawaan HP.
            else if (!segmented && !partial.isEmpty() && SystemClock.elapsedRealtime() - grew > 800) { partial = ""; engine.stopListening(); }
            main.postDelayed(this, 120);
        }
    };

    private void listen() {
        if (on && !busy && !muted && !speaking.getAsBoolean() && SystemClock.elapsedRealtime() - ownAt > 150) open(); // gema ucapan sendiri
    }

    /** Berhenti mendengarkan tanpa membuang mesinnya, supaya terbuka lagi dengan cepat. */
    private void pause() {
        busy = false;
        partial = "";
        duck(false);
        if (engine != null) engine.cancel();
    }

    private void open() {
        // Setelah gagal, beri jeda yang makin panjang supaya layanan suara tidak dibanjiri.
        if (SystemClock.elapsedRealtime() - opened < Math.min(4000, 250L * (1 + fails * 2))) return;
        opened = SystemClock.elapsedRealtime();
        if (engine == null) {
            engine = SpeechRecognizer.createSpeechRecognizer(context);
            engine.setRecognitionListener(this);
        }
        Intent i = VoiceActivity.intent(AgentService.words()).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 650);
        if (segmented) i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS);
        partial = "";
        busy = true;
        engine.startListening(i);
    }

    private void close() {
        busy = false;
        partial = "";
        duck(false);
        if (engine == null) return;
        engine.setRecognitionListener(null);
        engine.destroy();
        engine = null;
    }

    private static String best(Bundle b) {
        ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return l == null || l.isEmpty() || l.get(0) == null ? "" : l.get(0).trim();
    }

    private void take(Bundle b) {
        partial = "";
        duck(false);
        if (best(b).isEmpty() || !on || muted) return;
        fails = 0;
        touch();
        out.heard(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION));
    }

    @Override public void onResults(Bundle b) {
        if (!busy) return; // sisa dari sesi yang sudah dijeda
        busy = false;
        take(b);
        listen(); // langsung buka lagi supaya kalimat berikutnya tidak terpotong
    }
    @Override public void onSegmentResults(Bundle b) { if (busy) take(b); }
    @Override public void onEndOfSegmentedSession() { busy = false; partial = ""; duck(false); }
    @Override public void onPartialResults(Bundle b) {
        String s = best(b);
        if (s.isEmpty() || !on || !busy) return;
        if (!s.equals(partial)) { partial = s; grew = SystemClock.elapsedRealtime(); }
        touch();
        duck(true);
        out.partial(s);
    }

    @Override public void onError(int code) {
        if (!busy) return;
        busy = false;
        partial = "";
        duck(false);
        if (!on) return;
        if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return; // hanya hening
        if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { stop(); out.ended("Izin mikrofon belum diberikan."); return; }
        close();
        fails++;
        if (fails == 3) segmented = false; // sebagian HP tidak mendukung sesi panjang
        if (fails >= 10) { stop(); out.ended("Pengenal suara HP terus gagal (kode " + code + "). Periksa internet dan aplikasi Google, lalu coba lagi."); }
    }

    @Override public void onReadyForSpeech(Bundle b) {}
    @Override public void onBeginningOfSpeech() { if (on && busy && !segmented) duck(true); }
    @Override public void onRmsChanged(float v) {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int t, Bundle b) {}
}
