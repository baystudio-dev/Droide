---
name: remotion-motion-video
description: Use when the user asks for a professional motion graphic video, an ad/promo video (video iklan, promo aplikasi/produk, with or without voice-over), or a lyric video (video lirik, lirik diketik di terminal/editor/chat, beat sync, jedag jedug) made with Remotion, usually vertical 1080x1920 or 1080x2400 for TikTok/Reels/Shorts. Plans the piece, checks tools and asks permission before installing, builds deterministic Remotion scenes from tested templates (kinetic type, typed terminal/editor/chat UI, tilted phone camera, beat map from audio, lyric timeline, transitions, end card), mixes audio, renders and QA-checks the MP4. For photoreal 3D/Three.js films use the sibling skill cinematic-realistic-video.
---

# Remotion Motion Video (motion graphic · iklan · lirik)

Alur: brief → cek tools & izin → audio & beat map → naskah/lirik berwaktu → scene Remotion dari template → render cepat → QA → render final.

## Output default

30 fps · 1080×1920 (9:16) · H.264 CRF 18 yuv420p + AAC 320 kbps · audio −14 LUFS, true peak ≤ −1 dBTP.
Varian: 1080×2400 (20:9, layar HP asli — semua layout membaca `useVideoConfig()`), 1080×1080, 1920×1080, 60 fps.
Durasi umum: motion graphic 8–20 s · iklan 15 s / 30 s · lirik = panjang potongan lagu (15–60 s).

## 0. Brief (maks. 5 pertanyaan)

Jenis (motion graphic / iklan / lirik) · durasi & rasio · audio (lagu/musik + file, VO, waktu lirik) · aset nyata (rekaman layar, screenshot, logo, warna merek) · larangan.
Kalau user bilang "langsung jalan": pakai default + palet gelap dengan 1 warna aksen dari merek + `make-test-music.mjs` sebagai musik sementara, dan bilang itu sementara.

## 1. Cek tools & izin (WAJIB sebelum mulai)

1. Deteksi **read-only** dulu: `node -v`, `ffmpeg -version`, `ffprobe`, `npx --no-install remotion --version`, `ls node_modules/@remotion`, `bash scripts/setup-chromium.sh --check`, `fc-list | grep -i emoji`, `df -h`.
2. Yang belum ada (`npm install` paket Remotion ±60–150 MB, unduh Chromium ±130–190 MB, `apt-get`, aset luar > ±5 MB): **jangan instal diam-diam.** Jelaskan tool apa, untuk tahap apa, ukuran, perlu root/tidak, dan alternatif tanpa instal. Minta izin eksplisit lewat tool `question` (opsi rekomendasi pertama, label `(Recommended)`).
3. Tunggu jawaban. Diizinkan → instal ke proyek, verifikasi versi, catat di `README.md`. Ditolak → fallback (tulis kode saja / render di tempat lain) dan jelaskan dampaknya.
4. Protokol lengkap, tabel perintah, Chromium & flag render: `references/tooling-render.md`.

## 2. Pilih jalur

| Kebutuhan | Pakai | Template |
| --- | --- | --- |
| Tipografi kinetik, angka, bentuk, logo | Remotion DOM/SVG | `MotionGraphic.tsx`, `Kinetic.tsx` |
| Iklan aplikasi/produk + UI asli + VO | Remotion + `Device` + rekaman/screenshot asli | `PromoAd.tsx`, `Device.tsx`, `Code.tsx`, `Chat.tsx` |
| Lirik diketik (terminal → editor → chat agen) | Remotion + `TiltCamera` + timeline lirik | `LyricVideo.tsx`, `Camera.tsx`, `lyrics.ts` |
| Caption lirik besar (karaoke) | `LyricCaption` | `Lyric.tsx` |
| Potong/normalisasi footage, audio, QA | ffmpeg | `scripts/*.sh` |
| 3D realistis (mobil, produk, Three.js) | skill **cinematic-realistic-video** | — |

## 3. Struktur per jenis (detail + checklist di references)

- **Motion graphic** (`references/motion-graphic.md`): intro tenang sebelum drop → hantaman kata tiap 1–2 ketukan → satu angka/visual data → 3 poin → lockup. Setiap ganti scene jatuh di frame ketukan.
- **Iklan** (`references/promo-ad.md`): hook 0–1.5 s → masalah → produk (UI asli) → 3 fitur → manfaat/bukti → end card CTA. **Naskah dulu**, VO direkam terpisah (WAV), subtitle untuk penonton tanpa suara, **tanpa link di layar**.
- **Lirik** (`references/lyric-video.md`): kamera dekat & miring di atas UI asli, lirik **diketik pas saat dinyanyikan**, ganti scene di ketukan, pull-back + end card. Tidak boleh terlihat seperti iklan.

## 4. Aturan craft (hasil video yang di-ACC)

- Semua gerak = fungsi `useCurrentFrame()`. **Tanpa `Math.random()`/`Date.now()`** (pakai `random(seed)`/`hash01`).
- Gerak halus: `spring`/easing (`SPRING.snappy|bouncy|soft`, `EASE`). Efek ketukan = **pegas** (`BeatPump`, `springImpulse`): mulai dari 0, naik halus, memantul kecil. **Jangan** zoom/shake instan acak dan **jangan RGB split** — itu bikin frame blur dan ditolak.
- Lirik: **tidak ada kata terpotong** (kamera `zoomToFit` + baris dipecah `chunkWords`, caption `fitText`), waktu tiap kata = waktu nyanyi (`keysFromWords`), muncul tidak telat.
- Tampilkan **UI asli & logo asli** (rekaman/screenshot dari user, atau UI DOM yang setia); kode diketik, bukan ditempel. Hindari "AI slop": blob glow acak, gradien stok, mockup palsu, teks pengisi.
- Teks penting di **safe area** (`safeArea()`, `SafeAreaGuide` saat layout): atas ±160 px, bawah ±420 px, kanan ±150 px (1080×1920).
- Transisi pendek (6–12 frame) dan mendarat di ketukan; flash maks. opasitas 0.5; tiap scene punya gerak (`Shot`) — tidak ada frame beku > 1.5 s.
Rincian tipografi, warna, kamera, transisi: `references/craft.md`.

## 5. Audio, ketukan & lirik

- Beat map: `node scripts/analyze-beats.mjs <audio> src/data/beats.json` → `beats` (mengikuti tempo yang goyang), `grid` (tempo tetap), `kicks`, `snares`, `env` per frame. **Cek dengan telinga**: `node scripts/beat-preview.mjs <audio> src/data/beats.json out/beat-check.wav`.
- Lirik berwaktu: `.lrc` (enhanced LRC = waktu per kata), `.srt`, atau TSV → `node scripts/lyrics-to-json.mjs`. Tanpa waktu per kata hasilnya **perkiraan** — bilang ke user dan cocokkan dengan telinga/rekaman. Kalau tidak bisa mendengar audio, minta waktu baris dari user (atau ambil dari caption video referensinya).
- Mix: `bash scripts/mix-audio.sh <musik> <vo|-> public/audio/mix.wav` (ducking + loudnorm −14 LUFS).
- Lagu berhak cipta: ingatkan risiko di TikTok/Reels; jangan menyalin lirik lagu orang ke dalam skill/sampel.
Detail: `references/beat-sync.md`, `references/audio.md`.

## 6. Proyek, render & QA

- Salin `templates/` jadi proyek (peta: `templates/README.md`) → izin → `npm install` → `npm run fonts` → `npx tsc --noEmit`.
- Folder di luar proyek (Chromium, log) = `$WORK_DIR`, default `${TMPDIR:-/tmp}/remotion-video`. Tanpa path agent hardcode. Hentikan proses lewat **PID**, jangan `pkill -f`.
- Uji: `STILL_FRAME=n` di frame kunci → `FRAMES=0-89` → render penuh `COMP=<Id> bash scripts/render.sh out/<nama>.mp4` (chrome-headless-shell + `--gl=egl` + flag chromium, sudah di skrip).
- QA wajib: `bash scripts/qa.sh out/<nama>.mp4 <frame-cut…>` → cek ffprobe (fps, ukuran, frame), loudness, frame hitam/beku, contact sheet, frame tiap cut. Checklist: `references/qa-checklist.md`.
- Kirim hasil akhir ke chat: `send_media` (agen bawaan) atau `droide_send_file` / `droide send out/<nama>.mp4` (agen CLI). Ukuran bebas; video besar ditautkan ke file proyek, jadi jangan dipindah atau dihapus.

## Aturan keras

- Jangan sentuh file user di luar folder proyek. Aset di `public/`, data di `src/data/`, hasil di `out/`, dokumentasi di `README.md`.
- **Jangan instal/unduh apa pun tanpa izin eksplisit** (`question`).
- Jangan `Math.random()`/`Date.now()`; jangan `pkill -f`; jangan ulang otomatis aksi yang ditolak user.
- Jangan tampilkan link/URL di layar; CTA berupa "Cari …" / "Link di bio".
- Jangan klaim hasil sinkron/lolos QA sebelum `qa.sh` dan still frame dilihat.

## Peta referensi & template

| File | Isi |
| --- | --- |
| `references/tooling-render.md` | Cek tools, protokol izin, instal, Chromium headless, flag render, patch Android, troubleshooting |
| `references/craft.md` | Tipografi, warna, gerak & pegas, kamera miring, transisi, safe area, anti "AI slop" |
| `references/motion-graphic.md` | Struktur, beat map, tipografi, transisi, checklist motion graphic |
| `references/promo-ad.md` | Naskah, VO, struktur 15/30 s, UI asli, end card CTA, checklist iklan |
| `references/lyric-video.md` | Timing lirik, rencana scene, kamera, aturan sinkron & no-clip, checklist video lirik |
| `references/beat-sync.md` | Analisa ketukan, grid vs tracked, cek telinga, BeatPump, cut & drum fill |
| `references/audio.md` | Loudness, mix VO + musik, ducking, lisensi |
| `references/remotion-api.md` | Pola Remotion: Sequence/Series/TransitionSeries, staticFile, Audio/OffthreadVideo, font, props, ukur teks |
| `references/qa-checklist.md` | Checklist QA sebelum kirim |
| `templates/` | Proyek Remotion lengkap (3 komposisi + varian 1080×2400, komponen siap pakai, lib, skrip beat/lirik/mix/render/QA) |
