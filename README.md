# CleanYourTV — Indonesia & Liquid Glass Edition

> Fork kustom dari [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv) yang dirancang khusus untuk **Android TV & STB Indonesia** (teruji di FiberHome HG680FJ Android 10 & kompatibel dengan Android TV / Google TV 8.0+).  
> Ringan (**APK ~3,8 MB**), bebas iklan, tanpa *bloatware*, dengan tampilan **Light Liquid Glass + Google Sans Flex** bergaya Apple tvOS dan segudang fitur pintar harian.

---

## Tangkapan Layar

| Beranda (Light Liquid Glass + Logo TV + Dock Dinamis) | Control Center & Cuaca 5 Hari |
| :---: | :---: |
| ![Beranda CleanYourTV](docs/showcase/home-dashboard.png) | ![Control Center](docs/showcase/control-center.png) |

| Prakiraan Cuaca 5 Hari & Per Jam (Auto Lokasi STB) | Sports Hub (15 Liga & Kompetisi Live) |
| :---: | :---: |
| ![Prakiraan Cuaca 5 Hari](docs/showcase/weather-5day.png) | ![Sports Hub](docs/showcase/sports-hub.png) |

| Panduan Jadwal TV Harian (80 Siaran WIB) | Speed Test Internet & Ping di TV |
| :---: | :---: |
| ![Jadwal TV EPG](docs/showcase/tv-guide-epg.png) | ![Speed Test TV](docs/showcase/speed-test.png) |

| Peringatan Gempa BMKG Real-Time (Jarak Riil) | Karaoke Lirik Kata-per-Kata Real-Time |
| :---: | :---: |
| ![Gempa BMKG](docs/showcase/bmkg-alert.png) | ![Lirik Karaoke](docs/showcase/lyrics-karaoke.png) |

---

## Fitur Utama

### 1. Antarmuka Apple tvOS & Light Liquid Glass
- **Desain Light Liquid Glass** simetris untuk widget **Game Day** (kiri) dan **Jadwal Sholat / Now Playing** (kanan) dengan *focus rim* putih tajam dan tipografi **Google Sans Flex**.
- **Dock Dinamis** dengan nama aplikasi yang muncul halus saat difokuskan, serta **Preview Channels & Lanjutkan Menonton** (YouTube, Netflix, Vidio, Vision+, Viu, dll.) yang *scroll* naik-turun mulus tanpa tersendat.
- **Control Center** bergaya tvOS di sisi kanan layar: akses cepat Wi-Fi (tahan OK: Speed Test), Bluetooth, Penyimpanan, Boost RAM, Klasemen Bola, Remote Web & QR, Jadwal TV, Jadwal Sholat, Sleep Timer, Screensaver, dan Setelan TV.

### 2. Lokasi Otomatis (GPS / Lokasi STB) + Opsi Manual
- Membaca lokasi perangkat otomatis langsung dari **LocationManager STB** (fallback geolokasi IP jika layanan lokasi mati) dan mendukung pemilihan kota **Manual** (pencarian kota bebas atau daftar kota Indonesia).
- Perubahan lokasi langsung tersinkron otomatis ke **Cuaca Header**, **Prakiraan Cuaca 5 Hari**, **Jadwal Sholat & Alarm Adzan/Imsak**, serta **perhitungan jarak gempa BMKG**.

### 3. Jadwal Sholat, Waktu Imsak, Kalender Hijriah & Popup Adzan
- Menampilkan **Imsak (`Subuh - 10 menit`)**, **Subuh**, **Dzuhur**, **Ashar**, **Maghrib**, **Isya**, *countdown* waktu berikutnya, dan **Kalender Hijriah** Bahasa Indonesia di beranda.
- **Popup Adzan & Imsak** bergaya *Dark Liquid Glass* muncul tidak mengganggu di pojok kanan bawah saat sedang menonton TV/film.
- Widget Jadwal Sholat bisa langsung diklik untuk membuka detail jadwal penuh (tahan OK untuk preview popup).

### 4. Sparkle TV Recent Channels + Logo TV Otomatis + EPG Multi-Region
- **Logo Stasiun TV Resmi Otomatis** menggantikan teks nama siaran di *Recent Channels Sparkle TV* (110+ logo transparan kurasi + sinkronisasi indeks global `iptv-org` untuk 400+ siaran Indonesia & ribuan siaran Asia/global; logo monokrom gelap seperti HBO otomatis diubah putih tajam).
- **Live Transparent Preview** siaran TV langsung di latar belakang saat memilih Sparkle TV atau kartu channel-nya.
- **Pustaka EPG Multi-Region (`ID` + `MY` + `SG` + RCTI)** untuk 80 siaran (TV Nasional Indonesia, beIN Sports, SPOTV, Astro, HBO, Cinemax, AXN, Warner TV, Kids, Docs) dengan layar **Jadwal TV Hari Ini** (1 klik untuk tonton LIVE atau pasang pengingat acara).

### 5. Game Day & Sports Hub (15 Liga & Kompetisi Live)
- Widget **Game Day** di beranda menampilkan logo tim, logo liga, jadwal WIB, dan saluran siaran (*Vidio / Vision+ / RCTI / NBA TV*) untuk **BRI Super League**, **Liga 2**, **Timnas Indonesia**, **Premier League**, **La Liga**, **Serie A**, **Bundesliga**, **Champions League**, **Badminton BWF**, dan **NBA**.
- Klik widget Game Day untuk membuka **Sports Hub** (klasemen & skor live untuk **15 liga**: BRI Super League, WCQ Asia, AFC Champions, Premier League, La Liga, Serie A, Bundesliga, Ligue 1, Eredivisie, Champions League, Europa League, FA Cup, Saudi Pro League, MLS, dan NBA Basket).

### 6. Smart Web Remote HP + Transfer File Wi-Fi (Pengganti *Send Files to TV*) & Wallpaper
- Server Web lokal built-in di `http://<IP-TV>:8765` (scan langsung lewat **QR Code** offline di TV):
  - **Remote Fisik Virtual** lengkap (D-pad, OK, Back, Home, Volume, Channel, Numpad, shortcut aplikasi).
  - **📤 Kirim File & APK dari HP ke TV** (*streaming* biner cepat via Wi-Fi ke `/storage/emulated/0/Download/CleanYourTV/` dengan *progress bar*, notifikasi di layar TV, serta tombol 1-klik **Buka/Install di TV**).
  - **🖼 Pasang Wallpaper TV dari Galeri HP** langsung tampil *real-time* di beranda + tombol **Reset Wallpaper**.
  - **Semua Aplikasi STB** dengan pencarian & ikon otomatis, kirim link YouTube, setel pengingat tayangan, kirim pesan kaca ke layar TV, dan atur lokasi TV.

### 7. Now Playing, Lirik Karaoke Kata-per-Kata & Ambient Music Mode
- Kartu **Now Playing** (Spotify, YouTube Music, dll.) di beranda dengan kontrol **Prev / Play-Pause / Next / Lirik / Buka App**.
- Layar **Lirik Real-Time Kata-per-Kata** (sumber utama `lrc.red` TTML + fallback `LRCLIB`), *seek bar* `±5d` / `±10d`, dan latar adaptif warna sampul album.
- **Mode Ambient Musik Otomatis** (opsional, non-destruktif terhadap screensaver sistem): masuk ke layar lirik elegan setelah 60 detik *idle* khusus saat musik sedang diputar.

### 8. Asisten Pintar & Utilitas TV
- **Gemini AI Assistant** langsung di TV (mendukung input suara Bahasa Indonesia & teks, histori tersimpan; pengguna memasukkan API key gratis sendiri dari [Google AI Studio](https://aistudio.google.com/apikey) — *zero* kredensial tertanam di repo).
- **Info Gempa Terkini BMKG Real-Time** (`data.bmkg.go.id`) dengan jarak otomatis dari lokasi STB.
- **Pengingat Jadwal Tayangan TV** (suara / ketik manual) dengan popup pengingat di kanan bawah.
- **1-Klik Boost RAM & Pembersih Cache Semua Aplikasi** + monitor penyimpanan rendah & *Auto-Clean* mingguan.
- **Speed Test Internet & Ping** instan di TV lengkap dengan status kelayakan streaming (*4K HDR / Full HD / HD*).

---

## Cara Instalasi (Siap Pakai Tanpa Compile)

1. Unduh **`CleanYourTV-Pack.zip`** (atau APK satuan) dari halaman [**Releases**](https://github.com/ihsnazdl/cleanyourtv/releases/latest).
2. Ekstrak `CleanYourTV-Pack.zip` di PC/HP/Termux yang terhubung di Wi-Fi yang sama dengan Android TV / STB.
3. Aktifkan **USB Debugging / ADB** di Android TV, lalu jalankan skrip instalasi otomatis:
   - **Linux / macOS / Android Termux:**
     ```bash
     bash scripts/install-to-tv.sh <IP_TV_ANDA>
     ```
   - **Windows:**
     ```bat
     scripts\install-to-tv.bat <IP_TV_ANDA>
     ```
4. Skrip otomatis memasang seluruh APK (Launcher + Prayer Times + Weather + Game Day + Sleep Timer), memberikan izin lokasi/overlay/storage/aksesibilitas, dan langsung membuka beranda **CleanYourTV**!

> **Catatan Privasi:** Repo ini tidak menyimpan API key atau data pribadi apa pun. Untuk mengaktifkan menu **Gemini AI**, buka ikon bintang di pojok kanan atas TV lalu masukkan API key gratis Anda sendiri dari [Google AI Studio](https://aistudio.google.com/apikey).

---

## Kredit & Lisensi
Proyek ini adalah fork dari [**Gathin23/cleanyourtv**](https://github.com/Gathin23/cleanyourtv). Seluruh lisensi asli dari proyek hulu tetap dipertahankan.
