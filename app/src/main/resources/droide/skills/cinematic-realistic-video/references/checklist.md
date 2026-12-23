# Checklist QA & pengiriman

## A. Sebelum produksi

- [ ] Brief terkunci: subjek, durasi, aspect, mood, audio, larangan.
- [ ] Beat map & tabel babak ditulis (frame mulai–selesai tiap babak).
- [ ] Aset tersedia: model GLB (+ lisensi) atau footage, font woff2, denah warna, daftar shot.
- [ ] Folder kerja jelas (`public/`, `out/`); file user di luar proyek tidak disentuh.
- [ ] Cek tool (read-only): `node -v`, `npx remotion --version`, `ffmpeg -version`, `command -v blender`, `command -v Xvfb`, `bash scripts/setup-chromium.sh --check`.
- [ ] **Izin instalasi:** setiap tool/paket/unduhan baru (> ±5 MB, `npm i`, `apt-get`, Chromium, model GLB, `droide_toolchain`) sudah dijelaskan ke user (fungsi, ukuran, waktu, alternatif) dan **izin eksplisit diperoleh** sebelum menjalankannya (`references/tooling.md`).
- [ ] Bila izin ditolak / tool tidak tersedia: jalur fallback dipilih (prosedural / GLB siap pakai / Remotion murni / footage) dan dampaknya disampaikan.
- [ ] Chromium untuk render: binary ditemukan (`--version` jalan) atau diunduh setelah izin; flag `--gl=egl` + `--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'` siap; fallback Chrome penuh + Xvfb :99 diketahui.
- [ ] Jalur produksi dipilih dengan alasan: 3D hero / footage / hybrid / Remotion murni; catat di rencana singkat.

## B. Aset 3D (jika jalur Three.js)

- [ ] GLB di-inspeksi dengan probe 6 arah (depan -Z, belakang +Z, samping, 3/4).
- [ ] Bounds & skala masuk akal; telapak di Y=0; tidak ada skala non-uniform.
- [ ] Nama node roda/lampu/kaca terdeteksi; pivot roda benar.
- [ ] Material: cat clearcoat, kaca transmission, chrome, karet, emissive lampu; `envMapIntensity` diset.
- [ ] PMREM environment + 1 key shadow + rim + fill; exposure ACES 1.0–1.1.
- [ ] Lantai reflektif + contact shadow; tidak ada objek mengambang.
- [ ] Bundle esbuild memakai `--define:import.meta.url=...`; Draco wasm ada di `public/draco/`.
- [ ] Bake server hidup; WebGL dibuka di browser Droide (bukan Chrome Linux).
- [ ] Preview `scale=0.5` untuk minimal 8–12 frame kunci; periksa: gelap/terang, flare tidak whiteout, teks tidak menutupi subjek, komposisi tiap babak.
- [ ] Bake final 1080p: jumlah file = total frame, ukuran wajar (> 50 KB), log `[done]`, `/status` `done:true`.
- [ ] Frame yang terputus dilanjutkan `from=N&resume=1` (bukan mulai dari 0).

## C. Overlay Remotion

- [ ] Semua font dimuat via `@font-face` + `document.fonts.load()` + `delayRender/continueRender`.
- [ ] `tsc --noEmit` bersih (minimal file `src/motion`, `src/Video.tsx`, `src/Root.tsx`).
- [ ] Semua animasi deterministik (`useCurrentFrame`, `rand(seed)`), tanpa `Math.random`/tanggal.
- [ ] Timecode & label act cocok dengan frame; bar 106 px; teks penting di dalam safe area.
- [ ] Side label vertikal memakai `writing-mode: vertical-rl` + `justify-content: center` (tidak terpotong).
- [ ] Tidak ada teks yang bertumpuk/terpotong di still 1080p frame kunci.
- [ ] Flash & wipe sinkron dengan beat audio; tidak ada frame hitam tak sengaja.
- [ ] Grain halus (opacity 0.15–0.25); fade akhir sesuai rencana.
- [ ] Audio dimuat via `staticFile`, loudness & peak sesuai target.

## D. Render

- [ ] `remotion.config.ts`: JPEG 95, h264, CRF 16, yuv420p.
- [ ] Perintah render memakai headless shell + `--browser-executable` + `--gl=egl` + `enable-unsafe-swiftshader` + `disable-gpu-sandbox`, `--concurrency=4` (fallback: Chrome penuh + Xvfb `:99` + `--disable-headless`).
- [ ] `NODE_OPTIONS=--require=./scripts/os-patch.cjs` bila Remotion gagal membuka server.
- [ ] Render selesai tanpa error; proses tersisa bersih (server via PID, bukan `pkill -f`).

## E. Verifikasi file final

```bash
ffprobe -v error -show_entries format=duration,size,bit_rate \
  -show_entries stream=index,codec_name,profile,width,height,r_frame_rate,pix_fmt,sample_rate,channels,bit_rate,nb_frames \
  -of default=nw=1 out/video.mp4

ffmpeg -hide_banner -nostats -i out/video.mp4 -filter_complex ebur128=peak=true -f null - 2>&1 | grep -E "I:|LRA:|Peak:" | tail -4
```

- [ ] Video: H.264 High, 1920×1080, 30/1 fps, `nb_frames` = durasi×30 (mis. 720), durasi 24.000 s.
- [ ] Audio: AAC, 48 kHz, stereo, bitrate ±320 kbps.
- [ ] Loudness: −16 ± 1 LUFS (atau target brief); true peak ≤ −0.8 dBFS; tidak clipping.
- [ ] Contact sheet 16–18 titik waktu (termasuk tiap babak) dilihat: komposisi, warna, teks, tidak ada frame rusak.
- [ ] Frame cut & transisi (mis. 104–107, 239–241, 374–376, 509–511, 629–631, 705, 719) diekstrak & dilihat: sweep/flash/fade benar.
- [ ] Frame pertama & terakhir valid (tidak hitam total kecuali direncanakan).
- [ ] Poster & contact sheet disimpan di `out/`.

## F. Pengiriman & dokumentasi

- [ ] `out/video.mp4` (nama jelas), `out/poster.png`, `out/contact-sheet-*.jpg`.
- [ ] Hapus still uji/sisa preview dari `out/` dan folder preview sementara.
- [ ] Hentikan bake server via PID (`kill "$(cat $WORK_DIR/bake-server.pid)"`); cek port mati.
- [ ] `README.md`: spesifikasi, tabel babak, arsitektur, perintah reproduksi, catatan teknis, lisensi aset, daftar tool yang diinstal (setelah izin).
- [ ] Laporkan ke user: path file, spesifikasi hasil `ffprobe`, loudness, ringkasan isi tiap babak, dan tool/aset baru yang diunduh (jika ada).

## G. Tabel gejala umum

| Gejala | Penyebab | Tindakan |
| --- | --- | --- |
| Bake berhenti di N | app di-background / page beku | buka URL `from=N&resume=1`; frame lama aman |
| `whiteout` di close-up lampu | emissive/flare terlalu besar | turunkan emissiveIntensity/flare; cek frame |
| Model gelap/plastik | tanpa env map / roughness salah | pasang PMREM, turunkan roughness, clearcoat |
| Font jatuh ke default | belum di-load | tambah `document.fonts.load` untuk tiap weight/style |
| Teks vertikal di tengah/terpotong | rotasi manual | pakai `writing-mode: vertical-rl; justify-content:center` |
| Kutipan susah dibaca | kontras latar rendah | veil gelap + halo radial + gradient teks lebih terang |
| Screenshot headless gagal (`exit_code=6`) | GPU crash | pakai `--gl=egl` + dua flag chromium |
| Remotion tidak bisa buka port | `os.networkInterfaces` | `NODE_OPTIONS=--require=./scripts/os-patch.cjs` |
| Video terasa slideshow | tak ada gerak kamera/overlay | tambah gerak lambat, grain, flash, kinetic type, audio beat |
| Audio clipping | peak > 1 | master peak 0.9; cek `ebur128` |
