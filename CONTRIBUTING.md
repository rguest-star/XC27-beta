# Ikut membantu

Terima kasih sudah mau membantu. Laporan masalah, ide, dan perbaikan kode semuanya berguna.

**Melapor masalah.** Sertakan versi XC27, merek HP, versi Android, AI dan model yang dipakai, perintahmu, dan Riwayat langkah. Hapus dulu isi pribadi, API key, dan token. Celah keamanan dilaporkan lewat SECURITY.md, bukan Issues.

**Mengirim kode.**
1. Buat cabang baru, lalu ubah satu hal dalam satu pull request.
2. Jalankan `cd rust && cargo test --locked`. Tambahkan tes bila mengubah logika di `rust/src`.
3. Jelaskan apa yang berubah dan di HP apa kamu mencobanya.

**Yang tidak diterima.** Login yang menyamar sebagai aplikasi resmi perusahaan lain, penghapusan izin untuk mengirim, membayar, atau menghapus, pembacaan kata sandi atau aplikasi keuangan, serta pelacak dan iklan.

**Letak kode.** `rust/src/agent.rs` berisi logika agen dan petunjuk untuk AI. `AgentService.java` membaca layar dan bertindak. `MainActivity.java` berisi tampilan. `Hear.java` memahami perintah suara tanpa AI.

Dengan mengirim kode, kamu setuju kodenya memakai lisensi MIT proyek ini.
