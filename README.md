# XC27

Agen AI untuk Android: kamu memberi tugas, model membaca layar lewat ChatGPT, Hugging Face, 9Router, atau layanan lain yang kompatibel dengan OpenAI, lalu aplikasi mengetuk dan mengetik. Rust memegang logika agen, Java memegang izin Android. Butuh Android 11 ke atas.

> **Baca dulu.** XC27 memakai layanan Aksesibilitas: ia bisa membaca layar, mengambil screenshot, dan mengetuk atas namamu. Isi layar dikirim ke AI yang kamu pilih. AI bisa salah, jadi awasi pekerjaannya dan jangan pakai untuk perbankan, kata sandi, atau data rahasia. Aplikasi ini masih tahap percobaan dan diberikan tanpa jaminan.
>
> XC27 adalah proyek independen. Tidak dibuat, didukung, atau disetujui oleh OpenAI, Google, Anthropic, Hugging Face, ByteDance (CapCut), 9Router, atau pihak lain yang namanya disebut di sini.

Lihat juga [PRIVACY.md](PRIVACY.md) dan [SECURITY.md](SECURITY.md).

## In English
XC27 is an experimental, open-source Android agent. You give it a task, the AI model you choose reads the screen, and the app taps, types, scrolls and edits videos for you. Agent logic is written in Rust, the Android side in Java. It uses the Accessibility service and sends screen content to the AI provider you select, so supervise it and keep it away from banking apps and secrets. The interface is in Indonesian. Contributions are welcome.

## Membuat APK lewat GitHub
Tiap perubahan di cabang `main` membuat APK di tab Actions (`XC27-APK`). Tanpa kunci rilis, tiap APK memakai kunci sementara yang berbeda, jadi versi baru tidak bisa menimpa versi lama.

Untuk kunci rilis tetap, buat sekali di komputer sendiri. Di Windows, jalankan `buat-kunci.bat`. Di Linux atau Mac:

    keytool -genkeypair -keystore release.p12 -storetype PKCS12 -alias xc27 -keyalg RSA -keysize 4096 -validity 10950
    base64 < release.p12 | tr -d '\n' > KEYSTORE_B64.txt

Buka Settings > Secrets and variables > Actions, lalu tambahkan `KEYSTORE_B64` (isi KEYSTORE_B64.txt) dan `STORE_PASSWORD`. Simpan cadangan kuncinya, dan jangan pernah mengunggahnya ke repositori.

## Membuat APK di komputer
Butuh Android SDK, NDK, Rust, JDK 17, dan Gradle 8.9.

    export ANDROID_NDK_HOME=/path/ke/ndk
    ./build-rust.sh && gradle assembleRelease

## Pemakaian
1. Pasang APK. Jika izin Aksesibilitas abu-abu: Info aplikasi > menu titik tiga > Izinkan setelan terbatas.
2. Aktifkan Aksesibilitas untuk XC27, pilih AI (ChatGPT, Hugging Face, Gemini, OpenAI, Claude, Grok, atau 9Router), login atau tempel API key, lalu pilih model.
3. Beri tugas dari aplikasi, atau lewat tombol melayang di atas aplikasi apa pun.
4. Saat agen bekerja: "Stop" menghentikan, "Sela" menjeda dan mengubah arah tugas lewat teks atau suara.

5. Setelah selesai: "Salin" menyalin hasil, "Lanjutkan" memberi tugas susulan dengan ingatan tugas tadi.
6. Opsional: tambahkan ubin XC27 di Setelan Cepat.

Untuk 9Router: isi alamat API dengan IP Wi-Fi laptop, misalnya http://192.168.1.5:20128/v1, dan API key-nya.

## Mode Live
Tahan tombol melayang, atau tekan "Mode Live" di layar utama. Tanpa API key: pengenal suara HP mendengarkan terus, dan tugasnya dikerjakan AI yang sedang dipilih.
Dengan API key Gemini: memakai Gemini Live API, suara dua arah dan layar dilihat terus.
Suara mikrofon dan layar (paling banyak 1 gambar per detik) dikirim selama menyala. Notifikasi selalu tampil, dan sesi mati sendiri setelah 4 menit tanpa percakapan.

## Pindah 3 tingkat

Nyalakan di bagian AI. XC27 memakai AI Langganan dulu, lalu Murah, lalu Gratis. AI yang kuotanya habis diistirahatkan 1 jam, key atau login yang ditolak 24 jam (atau sampai disambungkan lagi), gangguan sementara 5 menit. Isi layar terkirim ke AI yang sedang dipakai.

## Login Hugging Face

Satu login ini dipakai untuk Hugging Face dan DeepSeek. Pemakaiannya memotong kredit Hugging Face; akun gratis perlu membeli kredit atau PRO.

Lewat browser HP ini, atau dengan kode yang diketik di perangkat mana pun.

## Login ChatGPT
Memakai "Sign in with ChatGPT" resmi untuk aplikasi open-source dan yang dijalankan sendiri: https://developers.openai.com/siwc/token-sharing-open-source
XC27 mendaftar dengan namanya sendiri. Jangan dijual atau dijadikan layanan berbayar dengan jalur ini; OpenAI meminta aplikasi komersial mendaftar lewat program terpisah.

## Lisensi
MIT, lihat LICENSE. Pustaka Rust yang dipakai memakai lisensi permisif masing-masing (terutama MIT dan Apache-2.0); daftarnya ada di `rust/Cargo.lock`.

## Batasan
- Berhenti setelah 60 langkah, atau bila mengulang langkah yang sama terus.
- Konfirmasi muncul untuk aksi seperti Kirim, Bayar, dan Hapus. Deteksinya memakai label tombol dan penilaian model, jadi tetap awasi.
- Agen berhenti di aplikasi keuangan yang ia kenali. Daftarnya ada di `rust/src/agent.rs` (BLOCKED) dan tidak lengkap.
- Kolom sandi tidak pernah diisi, dan layar yang memuatnya tidak difoto.
- API key dienkripsi dengan Android Keystore. Alamat http:// hanya diterima untuk perangkat sendiri dan jaringan lokal, dan tidak terenkripsi; pakai hanya di Wi-Fi yang kamu percaya.

## Lisensi huruf
Inter, hak cipta The Inter Project Authors, lisensi SIL Open Font License 1.1 (https://openfontlicense.org).

## Ikut membantu
Lihat [CONTRIBUTING.md](CONTRIBUTING.md).
