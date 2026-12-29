package id.terjun.agent;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

/** Layar transparan: memastikan izin, lalu menyalakan mode Live selagi XC27 terlihat (syarat Android untuk mikrofon). */
public class LiveActivity extends Activity {
    private boolean asking;

    @Override protected void onResume() {
        super.onResume();
        if (asking) return;
        Store s = new Store(this);
        if (AgentService.instance == null) { leave("Aktifkan dulu izin Aksesibilitas untuk XC27."); return; }
        boolean gemini = s.geminiLive();
        if (!gemini && !s.ready()) { leave("Login ke salah satu AI dan pilih modelnya dulu."); return; }
        String told = gemini ? "live_told" : "ears_told";
        if (!s.on(told, false)) {
            asking = true;
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Nyalakan mode Live?")
                    .setMessage(!gemini ? "Selama menyala, mikrofon mendengarkan terus lewat pengenal suara HP kamu, yang bisa mengirim suaranya ke penyedianya, misalnya Google. Setiap ucapan dianggap perintah, kecuali kamu mengisi kata panggilan di Setelan.\n\nLayar hanya dikirim ke AI yang kamu pilih saat ada tugas. Izin soal uang, penghapusan, dan pengaturan tetap harus disentuh."
                            : "Selama menyala, suara di sekitarmu dan isi layar dikirim terus ke Google Gemini. Pemakaian kuota dan baterainya lebih besar.\n\nLayar berisi kolom sandi dan aplikasi bank yang dikenali tidak dikirim. Aksi berisiko tetap harus kamu izinkan dengan sentuhan.")
                    .setPositiveButton("Nyalakan", (d, i) -> { s.p.edit().putBoolean(told, true).apply(); asking = false; onReady(); })
                    .setNegativeButton("Batal", (d, i) -> finish()).setOnCancelListener(d -> finish()).show();
            return;
        }
        onReady();
    }

    private void onReady() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            asking = true;
            requestPermissions(Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        asking = true;
        startForegroundService(new Intent(this, LiveService.class));
        getWindow().getDecorView().postDelayed(this::finish, 400);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { leave("Mode Live butuh izin mikrofon."); return; }
        asking = false; // dipanggil sebelum onResume, dan di sanalah sesi dinyalakan
    }

    private void leave(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        finish();
    }

    @Override public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
