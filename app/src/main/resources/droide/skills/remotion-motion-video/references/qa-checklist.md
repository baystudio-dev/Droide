# Checklist QA sebelum kirim

```bash
bash scripts/qa.sh out/video.mp4 <frame-cut-1> <frame-cut-2> …
```

Menulis `out/qa/<nama>-sheet.jpg` (contact sheet 16 titik) + `out/qa/<nama>-f<N>.jpg`. **Lihat gambarnya**, jangan hanya membaca angka.

## Teknis

- [ ] `ffprobe`: h264, 1080×1920 (atau 1080×2400), 30/1 fps, `nb_frames` = durasi × fps, yuv420p, AAC 48 kHz stereo.
- [ ] Loudness −14 ±1 LUFS, peak ≤ −1 dBTP.
- [ ] `blackdetect`: tidak ada frame hitam kecuali disengaja (fade akhir).
- [ ] `freezedetect`: tidak ada gambar beku ≥ 1.5 s (end card juga harus drift).
- [ ] `npx tsc --noEmit` bersih.

## Visual

- [ ] Contact sheet: tiap bagian terlihat, komposisi rapi, tidak ada scene kosong.
- [ ] Frame di setiap cut/transisi: tidak ada kedip putih penuh, tidak ada frame setengah render.
- [ ] Tidak ada kata terpotong tepi layar; teks penting di safe area (render still dengan `showGuides: true` untuk mengecek).
- [ ] Font benar di frame 0 (bukan font fallback); emoji tampil (bukan kotak).
- [ ] Efek ketukan halus, tidak ada frame blur karena zoom instan.

## Sinkron

- [ ] Klik `beat-preview` menempel di ketukan.
- [ ] Lirik/subtitle muncul pas suara (cek still di waktu kata pertama 3–4 baris).
- [ ] Cut jatuh di frame ketukan yang direncanakan.

## Isi & etika

- [ ] UI dan logo asli; tidak ada klaim palsu; tidak ada URL di layar.
- [ ] Lagu berhak cipta: user sudah diingatkan.
- [ ] Data pribadi (nama folder, notifikasi, email) tidak terlihat di rekaman layar — blur/crop bila ada.

## Laporan ke user

Path file, durasi/ukuran/fps (dari ffprobe), loudness, ringkasan isi per bagian, apa yang masih perkiraan (mis. waktu lirik), dan tool/paket yang diinstal (setelah izin).
