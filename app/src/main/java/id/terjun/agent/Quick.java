package id.terjun.agent;

/** Saran cepat di tombol naga, menurut aplikasi yang sedang terbuka: {judul, perintah}. Tanpa Android, supaya mudah diuji. */
final class Quick {
    private Quick() {}
    private static final String HERE = " Kerjakan di layar yang sedang terbuka sekarang, jangan pindah ke aplikasi lain.", DRAFT = " Tulis di kolom pesannya saja, jangan dikirim.";

    static String[][] of(String app) {
        String a = app.toLowerCase(java.util.Locale.ROOT);
        if (a.matches(".*(lvoverseas|capcut|kinemaster|inshot|camerasideas|vllo|powerdirector).*")) return new String[][]{
                {"Beri saran untuk video ini", "Tonton video di editor yang sedang terbuka, lalu sebutkan 5 perbaikan paling penting beserta detiknya. Jangan mengubah apa pun."},
                {"Atur warnanya otomatis", "Lihat video di editor yang sedang terbuka, lalu atur kecerahan, kontras, saturasi, dan ketajamannya lewat panel Sesuaikan supaya terlihat bagus dan alami. Sebutkan nilai yang dipakai."},
                {"Buang bagian yang membosankan", "Tonton video di editor yang sedang terbuka, lalu buang bagian yang diam, kosong, atau membosankan. Periksa sambungannya."},
                {"Tambah subtitle", "Di proyek yang sedang terbuka, tambahkan keterangan otomatis bahasa Indonesia, perbaiki kata yang salah, dan pakai gaya yang mudah dibaca."},
                {"Rapikan sampai selesai", "Jadilah editor profesional untuk proyek yang sedang terbuka. Tonton dulu, buat rencana, lalu rapikan potongan, warna, musik, dan teksnya. Tonton ulang sebelum selesai. Jangan diekspor."}};
        if (a.contains("youtube")) return new String[][]{
                {"Lewati iklan", "lewati iklan"},
                {"Putar 1,5x", "kecepatan 1.5x"},
                {"Ringkas video ini", "Ringkas video yang sedang terbuka dalam 5 poin. Pakai transkrip atau deskripsinya, dan bilang kalau hanya memakai deskripsi." + HERE},
                {"Ringkas komentarnya", "Baca komentar video ini, lalu ringkas pendapat orang dalam 4 poin." + HERE}};
        if (a.matches(".*(whatsapp|telegram|jp\\.naver\\.line|messenger|orca|mms|messaging|discord|signal).*")) return new String[][]{
                {"Buatkan balasan", "Baca obrolan yang terbuka, lalu tulis balasan yang cocok dan singkat dengan gaya bahasaku." + DRAFT},
                {"Balas dengan lebih sopan", "Baca obrolan yang terbuka, lalu tulis balasan yang sopan dan rapi." + DRAFT},
                {"Ringkas obrolan ini", "Baca obrolan yang terbuka ke atas beberapa layar, lalu ringkas isinya dan apa yang ditunggu dariku." + HERE},
                {"Terjemahkan pesannya", "Terjemahkan pesan yang terlihat di layar ke bahasa Indonesia." + HERE}};
        if (a.matches(".*(android\\.gm|outlook|mail).*")) return new String[][]{
                {"Ringkas email ini", "Ringkas email yang terbuka: intinya, batas waktunya, dan apa yang harus kulakukan." + HERE},
                {"Buatkan balasan", "Baca email yang terbuka, lalu tulis balasan yang sopan. Tulis sebagai draf saja, jangan dikirim."},
                {"Cek apakah penipuan", "Periksa email yang terbuka: alamat pengirim, isi, dan tautannya. Jelaskan apakah ini mencurigakan, dan jangan membuka tautannya."}};
        if (a.matches(".*(shopee|tokopedia|lazada|bukalapak|blibli|tiktokshop|amazon).*")) return new String[][]{
                {"Layak dibeli?", "Baca produk yang terbuka beserta ulasannya, lalu jelaskan kelebihan, kekurangan, dan apakah layak dibeli." + HERE},
                {"Ringkas ulasannya", "Baca ulasan produk ini, terutama yang bintang rendah, lalu ringkas keluhan dan pujiannya." + HERE},
                {"Cari yang lebih murah", "Cari produk yang sama dengan harga lebih murah di aplikasi ini, dari toko dengan penilaian bagus. Sebutkan 3 pilihan beserta harganya. Jangan membeli."}};
        if (a.matches(".*(musically|ugc\\.trill|instagram|facebook\\.katana|twitter|threads|snapchat|reddit).*")) return new String[][]{
                {"Gulir terus sampai kubilang stop", "scroll terus sampai aku bilang stop"},
                {"Ringkas komentarnya", "Baca komentar di postingan yang terbuka, lalu ringkas pendapat orang dalam 4 poin." + HERE},
                {"Jelaskan postingan ini", "Jelaskan isi postingan yang terbuka dengan singkat, termasuk konteksnya." + HERE},
                {"Buatkan caption", "Lihat postingan yang terbuka, lalu buatkan 3 pilihan caption bahasa Indonesia. Jangan memposting apa pun."}};
        if (a.matches(".*(chrome|browser|firefox|opera|edge|emmx|kiwi|duckduckgo|news|detik|kompas|quicksearchbox).*")) return new String[][]{
                {"Ringkas halaman ini", "Baca seluruh halaman yang terbuka, lalu ringkas dalam 5 poin." + HERE},
                {"Jelaskan dengan mudah", "Baca halaman yang terbuka, lalu jelaskan isinya dengan bahasa yang mudah dipahami." + HERE},
                {"Terjemahkan", "Baca halaman yang terbuka, lalu terjemahkan bagian pentingnya ke bahasa Indonesia." + HERE},
                {"Gulir terus sampai kubilang stop", "scroll terus sampai aku bilang stop"}};
        return new String[][]{
                {"Jelaskan layar ini", "Lihat layar yang sedang terbuka, lalu jelaskan isinya dan apa yang bisa kulakukan di sini." + HERE},
                {"Ringkas isinya", "Baca isi layar yang sedang terbuka sampai akhir, lalu ringkas dalam 5 poin." + HERE},
                {"Tunjukkan caranya", "Lihat layar ini, lalu tunjukkan dengan penanda tombol mana yang biasanya dipakai dan gunanya." + HERE},
                {"Gulir terus sampai kubilang stop", "scroll terus sampai aku bilang stop"}};
    }

    static final String[][] HOME = {
            {"Edit video terbaruku", "Edit video terbaruku di CapCut: buang bagian yang membosankan, rapikan warnanya, dan tambahkan musik pelan. Jangan diekspor dulu."},
            {"Cek pesan yang belum dibaca", "Buka WhatsApp, lihat obrolan yang belum dibaca di daftar tanpa membukanya, lalu ringkas siapa yang mengirim dan isinya."},
            {"Berita hari ini", "Cari berita utama Indonesia hari ini, lalu ringkas 5 berita terpenting."}};
}
