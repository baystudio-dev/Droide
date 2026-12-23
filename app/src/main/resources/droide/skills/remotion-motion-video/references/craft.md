# Craft: tipografi, warna, gerak, kamera, transisi

Aturan ini diambil dari video yang disetujui klien. Ikuti kecuali brief bilang lain.

## Tipografi

- Satu keluarga untuk judul (Inter 800/900), satu mono untuk kode (JetBrains Mono), satu condensed untuk hantaman/angka (Anton). Maks. 3.
- Ukuran 1080×1920: hook 120–150 px · judul scene 90–110 · hantaman kata 200–300 · body/subtitle 44–56 · label mono 30–34. Letter-spacing judul −3 %.
- Teks muncul dari **balik tepi mask** (naik dari bawah garis) dengan pegas `snappy`, per kata stagger 3–4 frame. Jangan fade-in polos ukuran penuh.
- Satu kata aksen per baris (`*kata*` → warna aksen). Jangan semua kata berwarna.
- Baris panjang dipecah seimbang (`balance()`), ukuran dicocokkan lebar (`FitLine`, `fitText`). **Kata tidak boleh terpotong tepi layar.**
- Angka pakai `tabular-nums` (`Counter`) supaya tidak goyang saat menghitung.

## Warna

- Dasar gelap (ink `#07090D`), teks putih, abu `#8C95A8` untuk info kedua, **satu** warna aksen dari merek. Ganti di `src/lib/theme.ts`.
- Saat menampilkan UI aplikasi asli, ambil warna dari screenshot aplikasinya (sampling piksel), jangan menebak.
- Kontras teks ≥ 4.5:1 di atas footage: pakai gradien gelap di belakang teks (lihat `FeatureScene`).

## Gerak

- Easing kamera `EASE` (bezier .65,0,.35,1); masuk `OUT`; keluar `IN`. Pegas: `snappy` (UI/teks), `bouncy` (stiker/hantaman), `soft` (objek besar).
- Efek ketukan = `BeatPump`/`springImpulse`: skala 2–5 %, rotasi 0.6–1.2° bergantian kiri/kanan, geser 6–14 px. Pegas mulai dari 0 di ketukan → tidak ada lompatan → tidak ada frame blur.
- **Dilarang**: zoom instan per kick, shake acak, RGB split/chromatic aberration, motion blur subframe pada ketukan. (Versi dengan efek ini ditolak karena gambar jadi kabur.)
- Drum fill / bagian ramai: dorong kamera (push-in) + roll kecil, tetap pegas.
- Tiap scene selalu bergerak sedikit (drift 1–4 % sepanjang scene). Frame beku > 1.5 s terbaca sebagai error.

## Kamera "POV HP" (video lirik & UI)

- `TiltCamera`: zoom 1.2–2.4, rotateX 8–16°, rotateY −10…10°, rotateZ −4…4°, DOF tepi 6–10 px. Bagian yang sedang dibaca selalu di zona tajam.
- Kamera **mengikuti teks yang sedang diketik** (`follow()`, half-life 0.12–0.22 s) dan **zoom keluar secukupnya** agar seluruh potongan lirik muat (`zoomToFit`). Kalau baris terlalu panjang, pecah ke baris berikutnya (`chunkWords`, ≤ 18–22 karakter) — jangan zoom keluar sampai teks kecil.
- Ganti sudut (kiri/kanan) di setiap ganti scene, mendarat di ketukan.

## Transisi

- Hard cut di ketukan + `Shot` (masuk dari 1.08× ke 1 dalam 8 frame) = default yang paling bersih.
- `zoomThrough` untuk "lalu…", `whip` untuk deretan fitur, `fade` hanya ke end card. Durasi 6–12 frame.
- `Flash` hanya di pergantian bagian besar, puncak ≤ 0.5.

## Safe area (9:16)

1080×1920: atas 160, bawah 420, kiri 64, kanan 150 px. 1080×2400: atas 210, bawah 520. Nyalakan `showGuides: true` saat layout, matikan saat render final.

## Anti "AI slop"

Bangun dari bahan asli (rekaman layar, screenshot, logo, UI yang setia). Hindari: blob glow acak, gradien pelangi, partikel tanpa makna, mockup HP generik berisi UI palsu, teks pengisi ("Revolusioner!"), emoji berlebihan. Setiap elemen harus punya alasan.
