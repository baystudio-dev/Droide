---
name: cinematic-realistic-video
description: Use when the user asks for a cool, realistic, cinematic video (video keren realistis), product film, car reveal, or 3D motion piece. Plans acts, selects tools, checks availability and asks permission before installing anything, creates or sources realistic 3D assets, bakes Three.js plates on-device, composes Remotion motion graphics and procedural audio, sets up Chromium, renders and verifies the MP4.
---

# Cinematic Realistic Video

Workflow lengkap: brief → cek tools & izin → aset 3D realistis → plate Three.js → motion graphics Remotion → audio → render → QA.

## Output default

24 s · 720 frame · 30 fps · 1920×1080 · H.264 CRF 16 + AAC 320 kbps · letterbox 2.39:1 (bar 106 px).
Varian: 9:16, 4K, 60 fps, teaser 6–10 s.

## 0. Brief (maksimal 5 pertanyaan)

Subjek & aksi · durasi/aspect · mood/referensi · audio (musik/SFX/suara) · larangan.
Jika user minta langsung jalan: pakai default + palet netral (obsidian/bone) dengan 1 warna aksen yang cocok dengan subjek + soundtrack 120 BPM.

## 1. Cek tools & izin instalasi (WAJIB sebelum mulai)

1. **Deteksi read-only** dulu: `node -v`, `ffmpeg`/`ffprobe`, `command -v blender Xvfb`, `npx remotion --version`, `npm ls three esbuild`, dan binary Chromium (`references/chromium-setup.md`). Jangan berasumsi.
2. **Bila ada tool yang belum terpasang** (atau perlu unduhan > ±5 MB / `npm install` paket baru / `apt-get` / unduh Chromium / `droide_toolchain`): **JANGAN instal diam-diam**. Jelaskan ke user: tool apa, untuk tahap apa, ukuran & waktu, perlu root/tidak, serta alternatif tanpa instal. Lalu **minta izin eksplisit** dengan tool `question` (opsi rekomendasi pertama + label `(Recommended)`).
3. Tunggu jawaban. Jika diizinkan → instal ke proyek (sumber resmi), verifikasi, catat di `README.md`. Jika ditolak → pakai fallback dan jelaskan dampaknya. Jangan fabrikasi persetujuan lisensi.
4. Template pertanyaan, tabel perintah instal, dan contoh kasus: `references/tooling.md`.

## 2. Pilih jalur & tools

| Kebutuhan | Tool | Catatan |
| --- | --- | --- |
| Subjek 3D jadi hero | **Three.js** (GLB berlisensi / prosedural) → bake di browser Droide → Remotion | WebGL hanya di browser on-device Droide |
| Edit/optimasi model 3D | Blender headless (`blender -b -P`) | Hanya jika Blender ada + izin; jika tidak → GLB siap pakai / prosedural |
| Footage nyata | ffmpeg normalisasi → Remotion `<OffthreadVideo>` | `references/editing-footage.md` |
| Grafis gerak murni (tanpa 3D) | Remotion saja | Paling cepat |
| Motion graphic vertikal, iklan UI aplikasi + VO, video lirik diketik, beat sync | skill **remotion-motion-video** | Template & aturan lengkap di sana; skill ini untuk film 3D realistis |
| Motion graphic, judul, HUD, transisi | **Remotion** | Deterministik dari `useCurrentFrame()` |
| Audio | Node prosedural (`templates/make-audio.mjs`) / track berlisensi + ffmpeg | Cek `ebur128` |
| Kontak sheet, potong klip, verifikasi | **ffmpeg / ffprobe** | Wajib sebelum kirim |
| Render DOM Remotion | **chrome-headless-shell** + `--gl=egl` (+ flag chromium) | Fallback Chrome penuh + Xvfb `:99` |

Matriks lengkap & pohon keputusan: `references/tooling.md`.

## 3. Beat map 6 babak (default 24 s)

Struktur babaknya umum untuk subjek apa pun; isi tiap babak disesuaikan dengan subjek dari brief.

| Frame | Babak | Isi umum |
| --- | --- | --- |
| 0–104 | Ignition | gelap → subjek "bangun" (lampu, layar, kilau), flash di 2.13 s, satu kata pembuka |
| 105–239 | Reveal | subjek utuh 3/4, judul raksasa, subtitle, spec strip |
| 240–374 | Details | 3 close-up fitur paling khas subjek |
| 375–509 | Energy | puncak gerak: angka/gauge/kata kinetik yang relevan dengan subjek, streak, shake |
| 510–629 | Emotion | kutipan atau manfaat utama, gerak ditenangkan |
| 630–719 | End card | judul + spec + kredit/CTA, fade 705–719 |

Contoh pengisian per subjek:

| Subjek | Ignition | Details | Energy |
| --- | --- | --- | --- |
| Mobil (template `Root.tsx`, "ROSSO CORSA") | headlight menyala, “PRONTA.” | wheel → headlight → tail | speed 0→330, gauge, gear/RPM |
| Ponsel / gadget | layar menyala dari gelap | kamera → tepi bodi → port/tombol | angka spek (fps, mAh, nits) menghitung naik |
| Sepatu | lampu sorot menyapu siluet | sol → jahitan → logo | rotasi cepat, kata kinetik ringan/cepat |
| Botol / kemasan | embun & kilau kaca muncul | label → tutup → cairan | percikan, putaran 360° |
| Aplikasi / UI | layar boot / logo | 3 fitur utama di mockup | animasi UI cepat, angka pengguna |

Jangan memaksakan istilah mobil (speed, RPM, wheel) ke subjek lain. Musik 120 BPM mulai 3.5 s; impact 2.13 / 3.5 / 8 / 11.2 / 12.5 / 17 / 21 s. Arahan kreatif: `references/creative.md`.

## 4. Realisme 3D & scene

Model: skala meter, +Y up, depan -Z, origin di lantai (telapak Y=0), node bagian yang bergerak/menyala (roda, lampu, tutup, layar) terpisah dengan pivot benar, PBR + clearcoat/transmission, Draco. Inspeksi wajib: probe 6 arah + log bounds/node/material. Resep GLB siap pakai, prosedural, dan Blender: `references/modeling-3d.md`.
Scene: ACES + exposure 1.05, PMREM studio softbox, 1 key shadow + rim + fill, lantai reflektif + contact shadow, haze/volumetric cone/debu, flare hemat. Detail: `references/threejs-realism.md`.

## 5. Pipeline bake & Remotion

- Persiapan proyek: salin skrip dari `templates/` ke `scripts/` di proyek (`setup-chromium.sh`, `render.sh`, `os-patch.cjs`, `bake-server.mjs`, `make-audio.mjs`, `make-textures.mjs`) dan file Remotion ke `src/`. Semua perintah `scripts/...` di skill ini mengacu ke salinan itu. Peta lengkap: `templates/README.md`.
- Folder kerja di luar proyek (binary Chromium, log, PID) = `$WORK_DIR`, default `${TMPDIR:-/tmp}/cinematic-video`. Jangan tulis path agent lain secara hardcode.
- Bake: `bake/index.ts` → bundle esbuild (`--define:import.meta.url='"http://127.0.0.1:8130/bake.js"'`) → `scripts/bake-server.mjs` (simpan PID) → buka `bake.html` di browser Droide. Preview `scale=0.5`, final `scale=1`. Terputus? lanjut `from=N&resume=1` (frame lama aman). Jangan `pkill -f`.
- Remotion: font lokal (`@font-face` + `document.fonts.load` + `delayRender/continueRender`), plate `<Img>`, grade, HUD/letterbox, overlay per babak, flash/wipe, grain, `<Audio>`. Semua deterministik. Detail: `references/pipeline.md`, template: `templates/`.

## 6. Audio

WAV 48 kHz stereo prosedural; master ≈ −16 LUFS, true peak ≤ −0.8 dBFS; sub/kick di impact, riser sebelum cut, tail di akhir. Cek `ffmpeg ebur128`.

## 7. Setup Chromium, render & QA

- Chromium: cek binary yang ada → jika belum ada, **minta izin** → `bash scripts/setup-chromium.sh` (unduh `chrome-headless-shell` dari Chrome for Testing, ±190 MB) → verifikasi `--version` → pakai `--browser-executable` + `--gl=egl` + `--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'`. Detail & troubleshooting: `references/chromium-setup.md`, skrip: `templates/setup-chromium.sh`, `templates/render.sh`.
- Render DOM-only: `--concurrency=4`, `--crf=16`, `--codec=h264 --audio-codec=aac --audio-bitrate=320k`. Jangan jalankan proses berat lain bersamaan.
- QA wajib: `ffprobe` (720 f, 24.000 s, 1920×1080, 30/1, h264 High, AAC 48 kHz stereo), `ebur128`, contact sheet 16–18 titik, periksa frame cut/transisi & fade. Checklist: `references/checklist.md`.
- Kirim hasil akhir ke chat: `send_media` (agen bawaan) atau `droide_send_file` / `droide send <file>` (agen CLI). Ukuran bebas; video besar ditautkan ke file proyek, jadi jangan dipindah atau dihapus.

## Aturan keras

- Jangan sentuh file user di luar folder proyek.
- **Jangan instal/unduh tool atau paket baru tanpa izin eksplisit** — jelaskan dulu, tawarkan alternatif, tanya via `question`.
- Jangan pakai `Math.random()`/`Date.now()` untuk animasi.
- Jangan `pkill -f`; hentikan proses lewat PID. Jangan ulang otomatis aksi browser yang ditolak.
- WebGL/Three.js hanya di browser Droide; Chrome Linux hanya untuk render DOM Remotion.
- Simpan aset di `public/`, output di `out/`, dokumentasikan di `README.md`.

## Peta referensi & template

| File | Isi |
| --- | --- |
| `references/tooling.md` | Pemilihan tools, cek ketersediaan, **protokol izin instalasi**, cara pakai Remotion/Three.js/ffmpeg/Xvfb/Droide |
| `references/chromium-setup.md` | Setup Chromium headless shell, flag, fallback Xvfb, troubleshooting |
| `references/pipeline.md` | Arsitektur teknis bake server, bake page, Remotion, render, troubleshooting |
| `references/modeling-3d.md` | Membuat/menyiapkan file 3D realistis (GLB, prosedural, Blender, material) |
| `references/threejs-realism.md` | Resep scene Three.js: renderer, PMREM, lighting, material, lantai, flare, kamera |
| `references/creative.md` | Arahan kreatif, bahasa kamera per babak, tipografi, transisi |
| `references/editing-footage.md` | Jalur footage nyata (ffmpeg, Remotion OffthreadVideo, grading, mixing) |
| `references/checklist.md` | Checklist QA sebelum produksi sampai pengiriman |
| `../remotion-motion-video/` | Skill saudara: motion graphic, iklan, video lirik (Remotion 2D, beat map, timeline lirik) |
| `templates/` | `setup-chromium.sh`, `render.sh`, `os-patch.cjs`, `bake-server.mjs`, `make-audio.mjs`, `make-textures.mjs`, `Video.tsx`, `Root.tsx`, `remotion.config.ts`, `bake/`, `README.md` |
