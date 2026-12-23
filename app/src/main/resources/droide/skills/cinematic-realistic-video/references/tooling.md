# Tooling: pemilihan tools, cek ketersediaan, izin instalasi & cara pakai

Panduan ini menjawab tiga hal: **tool apa yang dipakai untuk apa**, **apa yang dilakukan bila tool belum ada** (wajib minta izin), dan **bagaimana memakai tiap tool** termasuk setup Chromium.

## 1. Pohon keputusan jalur produksi

```
Ada footage dari user?
├─ Ya  → jalur FOOTAGE: ffmpeg normalisasi → Remotion <OffthreadVideo> + overlay → audio
└─ Tidak
   ├─ Hanya butuh gerak grafis (tipografi, shape, logo, transisi)? → REMOTION MURNI (paling cepat, tanpa 3D)
   ├─ Subjek punya model GLB berlisensi / bisa dibuat prosedural? → 3D HERO: Three.js → bake di Droide → Remotion
   │    ├─ Objek geometris (botol, kaleng, ponsel, speaker, jam) → prosedural Three.js (tanpa GLB)
   │    ├─ Model sudah ada tapi perlu dirapikan/di-decimate/re-pivot → BLENDER HEADLESS (hanya jika ada)
   │    └─ Model umum (mobil, motor, kamera, sepatu) → unduh GLB berlisensi lalu override material
   └─ Butuh 3D + footage nyata? → HYBRID: plate 3D untuk babak hero, footage untuk cutaway
```

## 2. Matriks pemilihan tools

| Kebutuhan | Tool utama | Alternatif | Kapan dipilih | Catatan di perangkat ini |
| --- | --- | --- | --- | --- |
| Plate 3D fotorealistis | **Three.js** + GLB (PBR, PMREM, Reflector) | Prosedural Three.js tanpa GLB | Subjek 3D jadi hero film | WebGL hanya jalan di browser on-device Droide; Chrome Linux crash → lihat `chromium-setup.md` |
| Render 3D ke gambar | Halaman `bake/` (Three.js → canvas → JPEG) via bake server lokal | `@remotion/three` `<ThreeCanvas>` | `@remotion/three` hanya jika WebGL di browser render terbukti stabil; di sini **tidak** | Bake 1080p ±0.5 s/frame; resumable `from=N&resume=1` |
| Model 3D kustom | **Blender headless** (`blender -b -P`) | GLB siap pakai / prosedural Three.js | Hanya bila perlu edit/optimasi file 3D dan Blender tersedia | Cek `command -v blender`; umumnya tidak ada di Android → jangan instal tanpa izin |
| Unduh model GLB | Sumber berlisensi (CC0/CC-BY/press kit) | Prosedural | Cepat, kualitas bagus | Catat lisensi & kredit di README; selalu inspeksi dengan probe 6 arah |
| Motion graphic, teks, HUD, transisi, komposisi | **Remotion** (React + CSS/SVG) | ffmpeg `drawtext`/`overlay` (terbatas) | Hampir selalu untuk komposisi final | Deterministik dari `useCurrentFrame()` |
| Edit & normalisasi footage | **ffmpeg** | — | User punya klip rekaman | Jangan pakai Remotion untuk transcode mentah |
| Compositing footage di timeline | Remotion `<OffthreadVideo>` | — | Setelah footage dinormalisasi ke 1080p30 | Lihat `editing-footage.md` |
| Soundtrack / SFX | **Node prosedural** (`templates/make-audio.mjs`) | Track berlisensi + mix ffmpeg | Default tanpa aset eksternal | Master ≈ −16 LUFS, cek `ebur128` |
| Loudness & verifikasi | **ffmpeg / ffprobe** | — | Wajib sebelum kirim | `ebur128=peak=true`, `ffprobe` |
| Contact sheet & ekstrak still | **ffmpeg** (`select`, `tile`, `-ss`) | — | QA visual | Simpan di `out/` |
| Browser untuk render DOM | **chrome-headless-shell** + `--gl=egl` | Chrome penuh + Xvfb `:99` + `--disable-headless` | Selalu untuk render Remotion | Setup: `chromium-setup.md`, skrip: `templates/setup-chromium.sh` |
| Runtime WebGL | **Browser Droide on-device** | — | Hanya untuk bake Three.js | Jangan pakai Chrome Linux untuk WebGL |
| Cek tipe | `tsc --noEmit` | esbuild | Sebelum render | `npx tsc --noEmit` |

**Anti-pola yang harus dihindari**

- Memakai Three.js untuk teks/overlay 2D → cukup Remotion DOM (lebih tajam & cepat).
- Memakai Remotion untuk mengonversi/memotong video mentah → ffmpeg.
- Memasang Blender untuk pekerjaan yang bisa diselesaikan GLB siap pakai atau prosedural.
- Memakai Chrome Linux untuk merender scene Three.js/WebGL → crash; bake hanya di Droide browser.
- Menjalankan bake berat bersamaan dengan render Remotion (rebutan CPU/RAM).

## 3. Cek tools sebelum mulai (read-only, tanpa mengubah apa pun)

```bash
node -v && npm -v
uname -srm
for c in ffmpeg ffprobe Xvfb blender curl unzip git; do
  printf "%-8s " "$c"; command -v "$c" || echo "MISSING"
done
# Di dalam folder proyek:
npx remotion --version 2>/dev/null || echo "remotion MISSING"
npm ls three esbuild --depth=0 2>/dev/null
# Browser untuk render:
bash scripts/setup-chromium.sh --check   # atau: ls -la "$REMOTION_BROWSER" / cek path di chromium-setup.md
```

Catat juga: arsitektur (`aarch64`/`x86_64`), ruang disk (`df -h /tmp`), dan apakah ada GPU WebGL (hanya Droide browser).

## 4. ATURAN WAJIB: bila tool belum ada → jelaskan & minta izin

> **Jangan pernah menginstal, mengunduh, atau menambah paket baru secara diam-diam.**

Yang termasuk "instalasi/unduhan" yang butuh izin: `npm install`/`npm i -D` paket baru, `apt-get install`, `pip install`, mengunduh Chromium/`npx remotion browser ensure`, mengunduh model GLB/font/audio eksternal (> ±5 MB), `droide_toolchain`, atau perintah lain yang mengubah sistem/menghabiskan kuota & waktu.

### Prosedur 6 langkah

1. **Deteksi dulu** dengan perintah read-only (bagian 3). Jangan berasumsi tool tidak ada/ada.
2. **Identifikasi dampak**: tool apa, untuk langkah mana, apa yang gagal tanpanya.
3. **Jelaskan ke user** dalam bahasa yang sama dengan user (default Indonesia): nama tool, fungsi, ukuran unduhan & perkiraan waktu, perlu root/tidak, serta **alternatif tanpa instal**.
4. **Minta izin eksplisit** — gunakan tool `question` (bukan sekadar pertanyaan di teks) dengan opsi, opsi rekomendasi ditaruh pertama dan diberi label `(Recommended)`.
5. **Tunggu jawaban.** Jangan menganggap "lanjutkan" sebagai izin untuk menginstal tool baru yang belum disebut. Jangan fabrikasi persetujuan lisensi (mis. `droide_toolchain`).
6. **Setelah diizinkan**: instal ke proyek (`devDependencies`) bila memungkinkan, dari sumber resmi, verifikasi versi, catat di `README.md` bagian tools/aset. Jika gagal → lapor singkat & tawarkan alternatif (minta izin lagi bila perlu).
   Jika **ditolak** → jalankan fallback yang disepakati dan jelaskan dampaknya pada hasil.

### Template pertanyaan izin (siap pakai)

```
Saya butuh **<nama tool>** untuk <tahap/langkah>.
Status : belum tersedia (<hasil cek, mis. "command -v blender → tidak ada">).
Rencana: <perintah unduh/instal> (±<ukuran>, ±<waktu>).
Alternatif tanpa instal: <alternatif A / B>.
Boleh saya lanjutkan?
```

Opsi `question` yang disarankan: `Instal <tool> sekarang (Recommended)` · `<Alternatif tanpa instal>` · `Lewati tahap ini`.

### Contoh situasi & apa yang harus dikatakan

| Situasi | Penjelasan ke user | Alternatif tanpa instal |
| --- | --- | --- |
| `blender` tidak ada | "Blender tidak terpasang dan paketnya besar (±300 MB+), umumnya tidak bisa di perangkat Android. Untuk model ini saya bisa buat prosedural di Three.js atau pakai GLB siap pakai." | Prosedural / GLB berlisensi |
| Chromium belum ada | "Render Remotion butuh Chromium. Saya akan unduh `chrome-headless-shell` untuk <platform> (±190 MB zip, ±380 MB terekstrak) ke `$WORK_DIR/chromium`." | Chrome penuh + Xvfb bila sudah ada; berhenti di aset |
| `ffmpeg`/`ffprobe` tidak ada | "ffmpeg dibutuhkan untuk verifikasi, audio, dan contact sheet. Perlu instal paket OS (±80 MB, butuh root)." | Remotion tetap bisa render tanpa verifikasi loudness (tidak disarankan) |
| Remotion belum ada di proyek | "Folder proyek belum punya Remotion. Saya perlu `npm i remotion@4.0.550 @remotion/cli@4.0.550 react react-dom` (±±150 MB `node_modules`)." | Tulis kode dulu, render nanti |
| `three`/`esbuild` belum ada | "Untuk bake 3D perlu `three` dan `esbuild` (±40 MB)." | Remotion murni tanpa 3D |
| Model GLB/audio berbayar | "Aset ini butuh lisensi/pembelian." | Cari CC0 / prosedural |

### Perintah instal (HANYA setelah izin eksplisit)

| Tool | Cek | Perintah | Catatan |
| --- | --- | --- | --- |
| Node/npm | `node -v` | (tidak bisa diinstal dari dalam skill — minta user / `droide_toolchain` bila tersedia) | Prasyarat semua tool JS |
| Remotion | `npx remotion --version` | `npm i remotion@4.0.550 @remotion/cli@4.0.550 react react-dom` | Versi disarankan seragam |
| Three.js | `npm ls three` | `npm i three@0.187.0 && npm i -D @types/three` | |
| esbuild | `npx esbuild --version` | `npm i -D esbuild` | |
| Font | `ls public/fonts` | `npm i @fontsource/anton @fontsource/barlow-condensed @fontsource/cormorant-garamond @fontsource/jetbrains-mono` lalu salin woff2 | Cek lisensi OFL |
| ffmpeg | `command -v ffmpeg` | `apt-get update && apt-get install -y ffmpeg` | Butuh root |
| Xvfb | `command -v Xvfb` | `apt-get install -y xvfb` | Hanya untuk fallback Chrome penuh |
| Chromium headless shell | `setup-chromium.sh --check` | `bash scripts/setup-chromium.sh` | Detail: `chromium-setup.md` |
| Blender | `command -v blender` | `apt-get install -y blender` atau unduh rilis resmi | Besar; biasanya tidak tersedia di Android |

## 5. Cara pakai tiap tool

### A. Node + npm (runtime & manajer paket)

- Semua skrip generator (`make-audio.mjs`, `make-textures.mjs`, `bake-server.mjs`) adalah ESM Node tanpa dependensi eksternal.
- Jalankan dari akar proyek. Jangan mengandalkan paket global bila bisa lokal (`npx --no-install <bin>`).

### B. Remotion (komposisi + render DOM)

```bash
# daftar komposisi
npx remotion compositions src/index.ts

# studio pratinjau (butuh browser juga)
npx remotion studio src/index.ts

# still satu frame (uji layout)
npx remotion still <CompId> out/poster.png --frame=150 <flag-browser>

# render penuh
npx remotion render <CompId> out/video.mp4 <flag-browser> \
  --concurrency=4 --crf=16 --codec=h264 --audio-codec=aac --audio-bitrate=320k

# render sebagian (uji cepat)
npx remotion render <CompId> out/clip.mp4 --frames=0-89 <flag-browser>

# troubleshooting
npx remotion render ... --log=verbose
```

`<flag-browser>` (headless shell, terbukti di perangkat ini):

```
--browser-executable=<path chrome-headless-shell> --gl=egl \
--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'
```

Aturan penting Remotion:

- Semua animasi = fungsi dari `useCurrentFrame()`; tanpa `Math.random()`/`Date.now()`.
- Font lokal: `@font-face` + `document.fonts.load()` + `delayRender()` / `continueRender()` (`templates/Video.tsx`).
- Aset via `staticFile('frames/...')` dari `public/`.
- `remotion.config.ts` untuk default (codec, crf, jpeg quality, concurrency). Flag CLI menimpa config.
- Di perangkat ini `NODE_OPTIONS="--require=./scripts/os-patch.cjs"` bila Remotion gagal memilih host lokal (`os.networkInterfaces` EACCES di Android).
- Kesalahan umum: lupa `--gl=egl` → GPU crash `exit_code=6`; `os` patch belum di-load; font belum di-load; `staticFile` path salah.

### C. Three.js (jalur bake)

```bash
# 1) bundle halaman bake
npx esbuild bake/index.ts --bundle --format=iife --minify \
  --define:import.meta.url='"http://127.0.0.1:8130/bake.js"' \
  --outfile=bake/dist/bake.js

# 2) server lokal
PORT=8130 FRAMES_DIR=public/frames node scripts/bake-server.mjs &   # simpan PID!

# 3) buka lewat browser Droide (WebGL GPU):
#    http://127.0.0.1:8130/bake.html?scale=0.5&q=0.94&frames=0,64,105,150   ← preview
#    http://127.0.0.1:8130/bake.html?scale=1&q=0.94&frames=all              ← final 1080p
#    ...&from=121&resume=1                                                  ← lanjut setelah pause
```

- WebGL **hanya** jalan di browser Droide; Chrome Linux crash untuk WebGL. Jadi bake tidak bisa lewat CLI Chrome.
- Query params bake page: `scale` (0.25–1), `q` (0.5–0.98), `frames=all|a,b,c`, `from=N`, `resume=1`.
- `--define:import.meta.url` wajib karena `GLTFLoader`/loader memakainya untuk locate worker Draco (`public/draco/`).
- Jangan `pkill -f`; simpan PID server dan `kill "$(cat ...pid)"`.
- Selama bake, jangan jalankan proses berat lain; app Droide harus di depan (jika di-background halaman di-pause → lanjutkan dengan `from=N&resume=1`).
- Detail realisme & scene: `threejs-realism.md`, model: `modeling-3d.md`.

### D. ffmpeg / ffprobe (verifikasi, audio, gambar QA)

```bash
# verifikasi stream
ffprobe -v error -show_entries format=duration,size,bit_rate \
  -show_entries stream=index,codec_name,profile,width,height,r_frame_rate,pix_fmt,sample_rate,channels,bit_rate,nb_frames \
  -of default=nw=1 out/video.mp4

# loudness (integrated + true peak)
ffmpeg -hide_banner -nostats -i out/video.mp4 -filter_complex ebur128=peak=true -f null - 2>&1 | grep -E "I:|LRA:|Peak:" | tail -4

# still pada detik t
ffmpeg -y -loglevel error -ss 14.4 -i out/video.mp4 -frames:v 1 -vf scale=640:-1 $WORK_DIR/s.jpg

# contact sheet 3x3 dari frame terpilih (file s00..s08)
ffmpeg -y -loglevel error -start_number 0 -i s%02d.jpg -frames:v 1 -vf "tile=3x3" sheet.jpg

# frame tertentu berdasarkan nomor (untuk cek cut)
ffmpeg -y -loglevel error -i out/video.mp4 -vf "select=eq(n\,104),scale=480:-1" -frames:v 1 f0104.jpg
```

### E. Xvfb (hanya fallback Chrome penuh)

```bash
Xvfb :99 -screen 0 1920x1080x24 -ac >$WORK_DIR/xvfb.log 2>&1 &
# lalu: DISPLAY=:99 npx remotion render ... --disable-headless --gl=egl --browser-executable=<chrome penuh>
```

Headless shell tidak butuh Xvfb dan ±2× lebih cepat. Cek `ps` / PID bila perlu mematikan Xvfb (jangan `pkill -f`).

### F. Browser Droide on-device (WebGL & bake)

- Cek status dulu (operation `status`); pastikan `paused:false` dan halaman di depan.
- Buka URL bake dengan `mode:"desktop"`, `width:1280`, `height:720` (atau sesuai), `wait_ms:4000`.
- Jangan mengulang otomatis aksi browser yang sebelumnya ditolak (DENIED).
- Pantau progres lewat server (`curl -s http://127.0.0.1:8130/status`, `tail` log server) — bukan dengan spam screenshot.
- Jika bake berhenti di frame N: hitung frame yang sudah ada, buka ulang dengan `from=N&resume=1`.

## 6. Verifikasi setelah instalasi

```bash
node -v; npm -v
npx remotion --version
npx tsc --noEmit
ffmpeg -version | head -1; ffprobe -version | head -1
bash scripts/setup-chromium.sh --check && "$REMOTION_BROWSER" --version 2>/dev/null || true
```

Sanity render: 1 still dari komposisi tersedia (atau komposisi `DomTest` 1 frame) sebelum render penuh.

## 7. Kapan harus berhenti dan bertanya lagi

- Tool yang dibutuhkan untuk langkah berikutnya tidak ada dan belum ada izin.
- Instalasi gagal (jaringan, izin root, dependensi sistem hilang) → lapor error singkat, tawarkan alternatif.
- Perangkat kehabisan RAM/disk saat render → tawarkan turunkan `--concurrency`, resolusi, atau hentikan proses lain (dengan izin).
- Aset yang diminta berbayar/berlisensi ketat → tawarkan alternatif CC0/prosedural.
