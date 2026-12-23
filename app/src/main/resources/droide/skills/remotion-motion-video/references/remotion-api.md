# Pola Remotion yang dipakai

Versi di template: `remotion` / `@remotion/cli` / `@remotion/transitions` / `@remotion/layout-utils` 4.0.550, React 19. Selaraskan semua paket `@remotion/*` di versi yang sama.

## Waktu & frame

- `useCurrentFrame()` (lokal di dalam `<Sequence>`), `useVideoConfig()` → `fps, width, height, durationInFrames`.
- Detik → frame: `secToFrame(s, fps)`. Data (lirik, beat, cue) disimpan dalam **detik**.
- `interpolate(frame, [a, b], [x, y], {easing, extrapolateLeft: 'clamp', extrapolateRight: 'clamp'})` — selalu clamp.
- `spring({frame: frame - delay, fps, config})`.
- Acak: `random('seed')` dari remotion atau `hash01(seed)`; jangan `Math.random()`.

## Susunan

- `<Sequence from durationInFrames>` untuk scene; `<Series>` untuk scene berurutan tanpa overlap.
- `<TransitionSeries>` + `<TransitionSeries.Transition presentation timing>`; total durasi berkurang sebesar durasi transisi. Presentasi bawaan: `fade`, `slide`, `wipe`, `flip`, `clockWipe`; kustom di `src/lib/transitions.tsx` (`zoomThrough`, `whip`).
- `<AbsoluteFill>` untuk layer.

## Aset

- Taruh di `public/`, panggil `staticFile('audio/x.wav')`. Jangan URL internet saat render.
- Gambar `<Img>`, video `<OffthreadVideo src trimBefore muted>` (frame akurat), audio `<Audio src volume={(f) => …}>`.
- Footage dinormalisasi dulu ke 30 fps H.264 dengan ffmpeg (keyframe rapat mempercepat seek): `-g 30`.

## Font & ukur teks

- `loadFonts()` sekali di `Root.tsx` (FontFace + `delayRender`/`continueRender`).
- Komponen yang mengukur teks (`fitText`, `measureText` dari `@remotion/layout-utils`) memakai `useFontsReady()` agar ukuran dihitung setelah font siap.
- Mono: lebar karakter JetBrains Mono = 0.6 em → posisi kursor dihitung tanpa DOM (`MONO_ADVANCE`).

## Props & data

- `defaultProps` di `<Composition>`; ganti saat render: `--props=file.json` (`PROPS=` di `render.sh`).
- Data JSON di-import (`resolveJsonModule`) — ganti file, render ulang.
- Durasi dinamis: `calculateMetadata` di `<Composition>` (mis. dari panjang audio) bila perlu.

## Performa

- Kamera yang mengikuti target (`follow`) disimulasikan dari frame 0 setiap frame: murah untuk ≤ 3 menit; untuk video panjang pecah per scene (frame lokal).
- `TiltCamera` dengan `dof` merender isi dua kali; matikan (`dof={0}`) untuk preview cepat.
- `--scale=0.5` untuk preview; concurrency 2–4 di HP.
