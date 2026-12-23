# Video iklan / promo

Template: `templates/src/compositions/PromoAd.tsx` (id `PromoAd`, ±13.5 s, 1080×1920), data `src/data/promo.json`.

## 1. Naskah dulu

Tulis naskah sebelum animasi. Format (simpan sebagai `src/data/promo.json` → `cues`):

| Waktu | Layar (teks besar) | VO (yang diucapkan) | Visual |
| --- | --- | --- | --- |
| 0.0–1.5 | Hook pertanyaan/masalah | 1 kalimat | teks kinetik |
| 1.5–3.5 | Solusi singkat | 1 kalimat | UI asli muncul |
| 3.5–10.5 | 3 fitur (±2.3 s) | 1 kalimat per fitur | UI asli diketik/dijalankan |
| 10.5–12 | Manfaat / bukti | 1 kalimat | teks + stiker |
| 12–akhir | End card: nama, janji, CTA | CTA diucapkan | logo asli |

Aturan naskah: 1 ide per scene; teks layar ≠ VO kata per kata (layar = kata kunci, VO = kalimat); 15 s ≈ 30–38 kata VO; 30 s ≈ 65–75 kata. Bahasa sama dengan penonton.

## 2. Voice-over

- Rekam **terpisah** sebagai WAV (48 kHz, mono/stereo), ruangan sunyi, HP 15–20 cm dari mulut, satu kalimat per take.
- Bersihkan & gabung dengan musik: `bash scripts/mix-audio.sh public/audio/music.wav public/audio/vo.wav public/audio/mix.wav` (high-pass, kompresi, ducking musik, −14 LUFS).
- Isi `cues` dengan waktu nyata tiap kalimat (dengarkan WAV; atau `ffmpeg -af silencedetect=n=-35dB:d=0.25` untuk menemukan jeda antar kalimat).
- Tanpa VO: `vo: null`, musik penuh, `subtitles: false`. Dengan VO: `vo: "audio/vo.wav"`, `subtitles: true` (kebanyakan orang menonton tanpa suara).
- Tidak bisa mendengar? Jangan menebak isi VO; minta naskah final + waktu dari user.

## 3. Visual

- **UI asli**: rekaman layar (`<Device video={staticFile('footage/x.mp4')} />`, normalisasi dulu: `ffmpeg -i in.mp4 -r 30 -c:v libx264 -crf 16 -an public/footage/x.mp4`) atau screenshot asli, atau UI DOM yang setia (`CodeEditor`, `Terminal`, `Chat`) dengan warna dari aplikasinya. Kode **diketik** (`typeKeys`), output terminal muncul bertahap.
- Logo asli dari merek (PNG/SVG transparan) di `public/brand/`. Jangan menggambar ulang logo.
- Kamera di dalam scene selalu bergerak pelan (`camAt` 2 keyframe), mendekat ke bagian yang sedang dibicarakan.
- Judul scene di atas (dengan gradien gelap), HP di bawah; subtitle di dasar safe area.

## 4. End card & CTA

- `EndCard`: logo → nama → janji 1 baris → tombol CTA. **Tanpa URL di layar**: "Cari NamaApp", "Link di bio", "Unduh gratis".
- Tahan ≥ 2 s, drift pelan, fade 12 frame di akhir.

## 5. Transisi & ritme

Hook → masalah: `zoomThrough`; antar fitur: `whip` (kiri); ke manfaat: `zoomThrough`; ke end card: `fade`. Durasi 8–12 frame. Total = jumlah scene − jumlah transisi (`promoDuration()`).

## Checklist

- [ ] Naskah disetujui user sebelum render final.
- [ ] Hook terbaca < 1.5 s; tiap scene 1 ide.
- [ ] UI & logo asli, tidak ada fitur yang tidak ada di produk (jangan klaim palsu).
- [ ] Tidak ada link di layar; CTA jelas.
- [ ] VO jelas di atas musik (ducking), subtitle sesuai VO, −14 LUFS.
- [ ] Teks & CTA di safe area; tidak ada teks terpotong.
