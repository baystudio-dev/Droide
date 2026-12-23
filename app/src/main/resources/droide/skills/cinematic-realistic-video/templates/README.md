# Template siap pakai — `cinematic-realistic-video`

Salin file ke proyek baru, lalu sesuaikan teks/plate. Semua skrip tidak mengunduh atau menginstal apa pun
sendiri; jika ada tool yang belum ada, ikuti protokol izin di `../references/tooling.md`.

## Peta salin

| Template | Tujuan di proyek | Catatan |
| --- | --- | --- |
| `package.json` | `package.json` | Dependensi + script; cek dulu versi Node |
| `tsconfig.json` | `tsconfig.json` | |
| `remotion.config.ts` | `remotion.config.ts` | JPEG 95, h264 CRF 16, egl, concurrency 4 |
| `index.ts` | `src/index.ts` | `registerRoot` |
| `Root.tsx` | `src/Root.tsx` | `defaultProps` film — edit teks di sini |
| `Video.tsx` | `src/Video.tsx` | Komposisi `CinematicFilm` lengkap 6 babak |
| `scene.ts` | `src/scene.ts` (ganti dengan `src/scene/director.ts` milikmu) | Placeholder scene; kontrak `TOTAL_FRAMES`, `createDirector` |
| `bake/index.ts` | `bake/index.ts` | Halaman bake (resume `from=N&resume=1`, `scale`, `q`, `frames`) |
| `bake/dist/index.html` | `bake/dist/index.html` | Error logger + loader `/bake.js` |
| `bake-server.mjs` | `scripts/bake-server.mjs` | Server :8130 (`/frame`, `/reset`, `/log`, `/done`, `/status`, static `/bake.js`, `/bake.html`, `/public`) |
| `make-textures.mjs` | `scripts/make-textures.mjs` | 6 grain plate 720×405 PNG |
| `make-audio.mjs` | `scripts/make-audio.mjs` | Soundtrack prosedural 24 s 48 kHz stereo (−16 LUFS) |
| `os-patch.cjs` | `scripts/os-patch.cjs` | Patch `os.networkInterfaces()` untuk Remotion di Android |
| `setup-chromium.sh` | `scripts/setup-chromium.sh` | Cek / unduh `chrome-headless-shell` (butuh izin user; ±190 MB) |
| `render.sh` | `scripts/render.sh` | Render + still + partial dengan flag Chromium terbukti |

Setelah menyalin:

```bash
# 1. izin user dulu sebelum instal!
npm install

# 2. font lokal (salin woff2 dari @fontsource ke public/fonts)
mkdir -p public/fonts
cp node_modules/@fontsource/anton/files/anton-latin-400-normal.woff2 public/fonts/anton.woff2
cp node_modules/@fontsource/barlow-condensed/files/barlow-condensed-latin-{400,500,600,700}-normal.woff2 public/fonts/   # rename → barlow-condensed-400.woff2 dst.
cp node_modules/@fontsource/cormorant-garamond/files/cormorant-garamond-latin-{400,500,600}-italic.woff2 public/fonts/  # rename → cormorant-garamond-400-italic.woff2 dst.
cp node_modules/@fontsource/jetbrains-mono/files/jetbrains-mono-latin-{400,500,700}-normal.woff2 public/fonts/          # rename → jetbrains-mono-400.woff2 dst.
# (lihat daftar nama persis di FONT_CSS pada Video.tsx)

# 3. aset generatif
node scripts/make-textures.mjs public/textures
node scripts/make-audio.mjs public/audio/rosso-corsa.wav

# 4. cek tipe
npx tsc --noEmit

# 5. bake plate 3D (lihat references/pipeline.md)
npx esbuild bake/index.ts --bundle --format=iife --minify \
  --define:import.meta.url='"http://127.0.0.1:8130/bake.js"' --outfile=bake/dist/bake.js
PORT=8130 FRAMES_DIR=public/frames nohup node scripts/bake-server.mjs > $WORK_DIR/bake-server.log 2>&1 &
echo $! > $WORK_DIR/bake-server.pid
# buka http://127.0.0.1:8130/bake.html?scale=0.5&q=0.94&frames=0,64,150,270,310,355,440,480,560,690,712 lewat browser Droide

# 6. render (setelah Chromium ada + izin)
bash scripts/setup-chromium.sh --check || bash scripts/setup-chromium.sh
COMP=CinematicFilm bash scripts/render.sh out/rosso-corsa.mp4
STILL_FRAME=150 COMP=CinematicFilm bash scripts/render.sh out/poster.png
```

## Yang perlu disesuaikan dengan subjek baru

- `src/Root.tsx`: `title`, `subtitle`, `kicker`, `quote`, `kineticWords`, `details` (3), `specs` (4), `acts` (6, urutan tetap), `accent`.
- `src/scene.ts` (atau `src/three/*`): model GLB, material, lampu, koreografi kamera, lights, flare. Lihat `references/modeling-3d.md` & `references/threejs-realism.md`.
- `src/Video.tsx`: warna/font jika ingin look berbeda; posisi blok teks jika subjek berada di sisi lain.
- `make-audio.mjs`: melodi/tempo; `make-textures.mjs`: intensitas grain.
- `README.md` proyek: spesifikasi, tabel babak, kredit/lisensi model & font, tools yang diinstal.

## Catatan template `Video.tsx`

- 6 babak default: 0–104 ignition, 105–239 reveal, 240–374 details (3 sub-beat), 375–509 velocity, 510–629 emotion, 630–719 end card.
- Overlay memakai area gambar di antara bar (`top: bar, bottom: bar`); HUD berada di dalam bar hitam 106 px.
- Semua fungsi murni terhadap frame; `rand(seed)` deterministik.
- `Plate` memuat `public/${framesDir}/${framePrefix}0000.jpg`; bake dulu minimal frame yang dirender sebelum `remotion still`.
- `EmotionAct` memecah `quote` jadi 2 baris setara panjang; untuk kutipan 1–2 kata sesuaikan manual.
