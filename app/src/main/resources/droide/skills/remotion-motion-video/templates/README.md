# Template proyek — `remotion-motion-video`

Proyek Remotion siap pakai: 3 komposisi contoh yang sudah dites render (1080×1920, 30 fps) + varian 1080×2400.
Skrip di sini **tidak pernah** mengunduh/menginstal apa pun sendiri; ikuti protokol izin di `../references/tooling-render.md`.

## Mulai

```bash
cp -r templates/ ~/proyek-video && cd ~/proyek-video      # salin ke folder proyek
npm install                       # SETELAH izin user (±60–150 MB)
npm run fonts                     # salin font ke public/fonts
npm run test-music                # musik sementara 120 BPM (atau taruh lagu user di public/audio/music.wav)
npm run beats                     # → src/data/beats.json
npm run lyrics                    # data/lyrics.lrc → src/data/lyrics.json (video lirik)
npm run check                     # tsc --noEmit
bash scripts/setup-chromium.sh --check || bash scripts/setup-chromium.sh   # Chromium (izin dulu)
COMP=LyricVideo STILL_FRAME=120 bash scripts/render.sh out/still.png
COMP=LyricVideo bash scripts/render.sh out/lyric.mp4
bash scripts/qa.sh out/lyric.mp4
```

`data/lyrics.example.lrc` berisi lirik contoh buatan sendiri (bukan lagu orang). Salin ke `data/lyrics.lrc` lalu ganti.

## Komposisi (`src/Root.tsx`)

| Id | Durasi | Isi |
| --- | --- | --- |
| `MotionGraphic` | 14 s | intro → hantaman kata per 2 ketukan → angka + cincin → 3 poin → lockup |
| `PromoAd` | 13.5 s | hook → masalah → 3 fitur dengan UI hidup di HP → manfaat → end card (TransitionSeries) |
| `LyricVideo` | 16 s | lirik diketik: terminal → editor → chat (user + agen) → end card, kamera miring + DOF |
| `LyricVideoTall` | 16 s | sama, 1080×2400 |

## Peta file

| File | Isi |
| --- | --- |
| `src/lib/timing.ts` | `BeatMap`, `beatFrame`, `beatIndexAt`, `snapToBeat`, `envAt`, `secToFrame` |
| `src/lib/motion.ts` | easing, `SPRING`, `springAt`, `tween`, `springImpulse` (pegas ketukan), `camAt`, `follow`, `hash01` |
| `src/lib/typing.ts` | model mengetik: `typedAt`, `typeKeys` (manusiawi), `keysFromWords` (sinkron lirik), `cursorOn` |
| `src/lib/lyrics.ts` | tipe lirik, `currentLine`, `wordFrames`, `balance`, `chunkWords` |
| `src/lib/safe-area.ts` | `safeArea`, `safeRect` (TikTok/Reels/Shorts) |
| `src/lib/theme.ts` | font, warna, tema kode — ganti per merek |
| `src/lib/fonts.ts` | `loadFonts()`, `useFontsReady()` |
| `src/lib/transitions.tsx` | presentasi `zoomThrough`, `whip` untuk TransitionSeries |
| `src/components/Kinetic.tsx` | `KineticText`, `PopWord`, `Sticker`, `Counter`, `FitLine` |
| `src/components/Code.tsx` | `Terminal`, `CodeEditor` (+ popup autocomplete), highlighter, `termCursor`, `editorCursor` |
| `src/components/Chat.tsx` | chat agen AI: ketik di input, thinking, streaming, blok kode |
| `src/components/Camera.tsx` | `TiltCamera` (POV HP miring + DOF), `zoomToFit` |
| `src/components/BeatPump.tsx` | pegas di tiap ketukan (tanpa shake/RGB split) |
| `src/components/Device.tsx` | bingkai HP: screenshot, rekaman layar, atau UI React |
| `src/components/Lyric.tsx` | `LyricCaption` (karaoke, auto-fit), `Subtitles` (VO) |
| `src/components/Overlays.tsx` | `Grain`, `Vignette`, `Flash`, `Backdrop`, `SafeAreaGuide` |
| `src/components/EndCard.tsx` | logo, nama, tagline, CTA tanpa URL |
| `src/components/Shot.tsx` | pembungkus scene: push-in masuk, push keluar |
| `scripts/analyze-beats.mjs` | audio → beat map (tracked + grid + kick/snare + envelope) |
| `scripts/beat-preview.mjs` | audio + klik ketukan untuk cek telinga |
| `scripts/lyrics-to-json.mjs` | LRC / enhanced LRC / SRT / TSV → lyrics.json |
| `scripts/make-test-music.mjs` | musik sementara bebas hak cipta pada BPM tertentu |
| `scripts/mix-audio.sh` | musik + VO → ducking + loudnorm −14 LUFS |
| `scripts/render.sh` | render/still/potongan dengan Chromium lokal + flag terbukti |
| `scripts/setup-chromium.sh` | cek/unduh chrome-headless-shell (izin dulu; `CHROME_VERSION=` bila JSON diblokir) |
| `scripts/qa.sh` | ffprobe, loudness, frame hitam/beku, contact sheet, frame tertentu |
| `scripts/os-patch.cjs` | patch `os.networkInterfaces` untuk Android |

## Menyesuaikan

- Merek: `src/lib/theme.ts` (aksen, font), logo di `public/brand/`, teks di `src/data/promo.json` / props di `Root.tsx`.
- Lirik: ganti `plan` (scene per baris) dan `outro` di `Root.tsx`; `MAX_CHARS` di `LyricVideo.tsx` untuk panjang baris.
- UI aplikasi asli: ganti `CodeEditor`/`Terminal`/`Chat` dengan `<Device video={staticFile('footage/x.mp4')} />` atau screenshot; sampel warna dari aplikasinya ke `CODE` di theme.
- Durasi: `durationInFrames` di `Root.tsx` (atau `calculateMetadata`).
