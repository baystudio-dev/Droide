# Pipeline teknis: Three.js bake → Remotion composite → MP4

Dokumen ini adalah detail operasional untuk skill `cinematic-realistic-video`.
Contoh nyata yang sudah terbukti: proyek `car-motion/` (film “ROSSO CORSA — The Art of Speed”).

## 0. Prasyarat di perangkat ini

- Node + npm; Remotion **4.0.550** (global `remotion` atau lokal `@remotion/cli`).
- `esbuild`, `ffmpeg`/`ffprobe`.
- Chrome headless shell untuk render DOM:
  `$WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell`
  (butuh `--gl=egl` + `--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'`).
- Fallback DOM: Chrome penuh `$WORK_DIR/chrome-linux-arm64/chrome` + `Xvfb :99` + `--disable-headless`.
- **WebGL (Three.js) hanya jalan di browser on-device Droide** (`droide_browser`). Chrome Linux untuk WebGL selalu crash.
- `scripts/os-patch.cjs` (patch `os.networkInterfaces()`) untuk Remotion di environment ini; di-`--require` lewat `NODE_OPTIONS`.

## 1. Kerangka proyek

```
<project>/
├─ bake/            index.ts (scene → JPEG) · dist/ (bundle + index.html)
├─ scripts/         bake-server.mjs · make-audio.mjs · make-textures.mjs · os-patch.cjs
├─ public/          frames/ · fonts/ · textures/ · audio/ · models/ · draco/
├─ src/
│  ├─ three/        car.ts · studio.ts · director.ts · helpers.ts
│  ├─ motion/       theme.ts · Chrome.tsx · Act*.tsx
│  ├─ Video.tsx     komposisi utama + pemuat font
│  └─ Root.tsx
├─ out/             video.mp4 · poster.png · contact-sheet-*.jpg
├─ remotion.config.ts
└─ README.md
```

Inisialisasi dependensi:

```bash
npm i remotion@4.0.550 @remotion/cli@4.0.550 three react react-dom
npm i -D esbuild typescript @types/react @types/three @types/node
npm i @fontsource/anton @fontsource/barlow-condensed @fontsource/cormorant-garamond @fontsource/jetbrains-mono
```

Salin woff2 yang dipakai dari `node_modules/@fontsource/*/files/` ke `public/fonts/`.
Daftarkan semua weight/style di CSS `@font-face` dan panggil `document.fonts.load(...)` untuk tiap spesifikasi sebelum `continueRender`.

## 2. Sisi Three.js

- Renderer: `WebGLRenderer({canvas, antialias:true, preserveDrawingBuffer:true})`, `setPixelRatio(1)`, `ACESFilmicToneMapping`, exposure ~1.05, `SRGBColorSpace`, shadow map PCFSoft.
- Realisme:
  - Material PBR (metalness/roughness + clearcoat untuk cat), override material GLB bila perlu.
  - Environment: PMREM dari scene softbox buatan (panel area, orb specular) → `scene.environment`.
  - Lantai: planar `Reflector` + shader kustom (blur/gloss, pool warna, fade) untuk refleksi asli.
  - Haze / volumetric cone / dust / pilar tipis; flare sprite di lampu; contact shadow.
  - Koreografi kamera & lampu per frame di `director.ts` (tanpa RNG, pakai easing deterministik).
- Kamera: `PerspectiveCamera(31, 16/9, 0.1, 140)`; `lookAt(target)` lalu `rotateZ(roll)`.

## 3. Bake page & server

File: `templates/bake-server.mjs` (salin ke `scripts/bake-server.mjs`).

Endpoint:

| Method | Path | Fungsi |
| --- | --- | --- |
| POST | `/frame?i=N` | simpan body JPEG ke `<FRAMES_DIR>/frame-NNNN.jpg` |
| POST | `/log` | tulis log dari halaman |
| POST | `/reset` | reset state; `clean:true` menghapus semua frame |
| POST | `/done` | tandai selesai |
| GET | `/status` | JSON state + 6 frame terakhir |
| GET | `/bake.js`, `/bake.html`, `/models/*`, `/draco/*`, dll | static |

Halaman `bake/dist/index.html`: memuat `<script src="/bake.js?t=...">`, punya listener `error` + `unhandledrejection` yang POST ke `/log`.

`bake/index.ts` query params:

- `scale` (0.25–1; 0.5 untuk preview cepat) · `q` (kualitas JPEG, 0.94) · `label`.
- `frames=all` atau `frames=0,15,30` (daftar eksplisit).
- `from=N&resume=1` → mulai dari N tanpa menghapus frame lama (`clean:false`).

Loop: `director.renderFrame(f)` → `canvas.toBlob('image/jpeg', q)` → `await postFrame(f, blob)`; tiap 2 frame `setTimeout 0` agar compositor bernapas; log progress tiap 5 frame; POST `/done` di akhir.

Bundle (WAJIB pakai `--define` karena `GLTFLoader` memakai `import.meta.url`):

```bash
npx esbuild bake/index.ts --bundle --format=iife --minify \
  --define:import.meta.url='"http://127.0.0.1:8130/bake.js"' \
  --outfile=bake/dist/bake.js
```

## 4. Alur bake di Droide browser

```bash
PORT=8130 FRAMES_DIR=public/frames nohup node scripts/bake-server.mjs \
  > $WORK_DIR/bake-server.log 2>&1 &
echo $! > $WORK_DIR/bake-server.pid
```

1. Cek `droide_browser({operation:"status"})`; jika `paused:true` / `application_visible:false`, tunggu atau buka ulang.
2. `droide_browser({operation:"open", url:"http://127.0.0.1:8130/bake.html?run=1&scale=1&q=0.94&frames=all", mode:"desktop", width:1280, height:720, wait_ms:4000})`.
3. Pantau lewat shell: `tail -4 $WORK_DIR/bake-server.log`, `ls public/frames | wc -l`, `curl -s http://127.0.0.1:8130/status`. Jangan polling browser berlebihan.
4. Jika bake berhenti karena app di-background (proses JS beku), hitung frame terakhir yang ada (`N = jumlah file`), lalu buka:
   `.../bake.html?run=resume&scale=1&q=0.94&frames=all&from=N&resume=1`.
   Frame 0..N-1 tidak terhapus. Jangan mengulang dari 0.
5. Selesai: log berisi `[done] {...}` dan jumlah file = total frame (mis. 720). Verifikasi ukuran file wajar (>50 KB) dan resolusi `ffprobe`.

Estimasi: preview 0.5 ≈ 0.2 s/frame; final 1080p ≈ 0.5–0.6 s/frame (~3–4 menit untuk 599 frame di GPU on-device).

## 5. Aset pendukung

- **Grain**: `scripts/make-textures.mjs` → 6 PNG 720×405 grayscale noise (dengan zlib, tanpa dependensi). Di Remotion di-upscale + `mixBlendMode:'overlay'`, opacity ~0.2, offset berubah per frame.
- **Audio**: `scripts/make-audio.mjs` → WAV 24 s, 48 kHz stereo. Struktur: drone ignition → impact + arpeggio/synth reveal (120 BPM mulai 3.5 s) → pluck detail → bass/riser velocity → pad emotion → chord final + tail.
  Master: peak ≤ 0.9, target ≈ −16 LUFS integrated, true peak ≤ −0.8 dBFS. Cek `ffmpeg -i audio.wav -filter_complex ebur128=peak=true -f null -`.

## 6. Remotion

- `remotion.config.ts`: JPEG 95, h264, CRF 16, yuv420p, concurrency 2, overwrite.
- Komposisi: `durationInFrames=720, fps=30, width=1920, height=1080`.
- `Root.tsx` mendaftarkan komposisi; `Video.tsx` menyusun lapisan (zIndex naik):
  1. `Plate` — `<Img src={staticFile('frames/frame-NNNN.jpg')}>` + shake di babak velocity.
  2. `Grade` — vignette, falloff atas/bawah, tint hangat.
  3. Overlay per babak (Ignition, Reveal, Details, Velocity, Emotion, EndCard).
  4. `Flashes`, `Sweeps` (wipe anamorphic di cut), `LetterboxHud` (bar 106px, timecode, act label, progress rail), `Grain`, `FinalFade`.
  5. `<Audio src={staticFile('audio/...wav')}>`.
- Font dimuat lewat `useFonts()`: suntik `<style>@font-face</style>` + `document.fonts.load()` + `delayRender/continueRender`.
- Semua animasi = fungsi murni dari `useCurrentFrame()`; helper `up(f,a,b)`, `easeOutExpo`, `inOut`, `rand(seed)` deterministik.

## 7. Render

```bash
CHROME=$WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell
DISPLAY=:99 NODE_OPTIONS="--require=./scripts/os-patch.cjs" \
npx remotion render <CompId> out/video.mp4 \
  --browser-executable="$CHROME" --gl=egl \
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}' \
  --concurrency=4 --crf=16 --codec=h264 --audio-codec=aac --audio-bitrate=320k
```

- Still uji: `npx remotion still <CompId> out/poster.png --frame=150 ...` (flag sama).
- Headless shell tanpa `--gl=egl` → GPU process crash (`exit_code=6`, “ran out of memory”) dan screenshot gagal.
- Headless shell jauh lebih cepat dari Chrome penuh + Xvfb (±30–40 fpm vs ±15–20 fpm; total ~8–10 menit untuk 720 frame).
- `yuvj420p` yang muncul di ffprobe adalah perilaku normal Remotion dengan frame JPEG; tetap kompatibel luas.

## 8. Troubleshooting cepat

| Gejala | Penyebab | Solusi |
| --- | --- | --- |
| Bake berhenti di N | app di-background | resume `from=N&resume=1` |
| `import.meta.url` error di bundle | lupa `--define` | bundle ulang dengan define di atas |
| Font jatuh ke fallback | belum `document.fonts.load` | daftar semua weight/style di `FONT_SPECS` |
| Teks nabrak / terpotong | posisi absolut manual | cek still 1080p; pakai `sideLabel` (writing-mode + justify center) |
| Screenshot headless gagal | GPU crash | tambah `--gl=egl` + dua flag chromium |
| Remotion gagal buka server | `os.networkInterfaces` | `NODE_OPTIONS=--require=./scripts/os-patch.cjs` |
| Audio clipping | peak > 1 | normalisasi peak 0.9, cek `ebur128` |

## 9. Bersih-bersih

- Hentikan bake server via PID: `kill "$(cat $WORK_DIR/bake-server.pid)"` (jangan `pkill -f`).
- Hapus frame preview/sisa uji dari `out/`; sisakan `video.mp4`, `poster.png`, contact sheet.
- Tulis `README.md`: spesifikasi, tabel babak, arsitektur, perintah, catatan teknis.
