# Sinkron ketukan (beat sync)

## 1. Analisa

```bash
node scripts/analyze-beats.mjs public/audio/music.wav src/data/beats.json [--fps=30] [--min-bpm=70] [--max-bpm=190]
```

Isi `beats.json`:

| Field | Arti | Pakai untuk |
| --- | --- | --- |
| `beats` | semua ketukan hasil tracking (ikut tempo yang goyang) | live, dangdut, rubato |
| `grid` | `{bpm, offset}` garis lurus terbaik (least squares dari kick) | EDM/pop/tempo tetap |
| `downbeats` | indeks ketukan awal bar (tebakan) | ganti scene |
| `kicks`, `snares` | waktu pukulan bass drum / snare-hat | `BeatPump`, aksen |
| `onsets` | semua serangan kuat + kekuatan | fill, efek kecil |
| `env.low/mid/high` | energi per frame video 0..1 | gerak kontinu (pump, glow) |

Metode: spectral flux STFT → tempo autocorrelation (prior 120 BPM) → dynamic programming beat tracking. Diuji pada lagu sintetis 120 & 114 BPM: tempo ±0.03 BPM (grid), kick meleset < 10 ms.

## 2. Cek dengan telinga (wajib)

```bash
node scripts/beat-preview.mjs public/audio/music.wav src/data/beats.json out/beat-check.wav          # tracked
node scripts/beat-preview.mjs public/audio/music.wav src/data/beats.json out/beat-check-grid.wav --grid
```

Klik harus menempel di kick/snare. Masalah umum: intro tanpa drum ditrack di offbeat (pakai `grid` atau mulai timeline dari kick pertama); tempo kebaca 2× / ½× (atur `--min-bpm/--max-bpm`); seluruh klik telat sedikit (geser `offset`). Tidak bisa mendengar? Bandingkan `kicks` dengan grid, dan render 5 s video dengan `Flash` di tiap ketukan lalu periksa waveform (`ffmpeg -filter_complex showwavespic`).

## 3. Memakai ketukan di Remotion

```tsx
import beats from './data/beats.json';
const B = (n: number) => beatFrame(beats as BeatMap, n, fps);       // frame ketukan ke-n
<Sequence from={B(8)} durationInFrames={B(10) - B(8)}>…</Sequence>   // scene 2 ketukan
<BeatPump hits={beats.kicks} scale={0.035} rot={0.8}>…</BeatPump>     // pegas di tiap kick
envAt(beats, 'low', frame, fps)                                      // energi bass sekarang
```

Di dalam `<Sequence from={X}>` frame menjadi lokal: geser hit ke waktu lokal (`hits.map(h => h - X / fps)`).

## 4. Aturan rasa

- Cut besar di downbeat; cut kecil tiap 2 ketukan; jangan tiap ketukan kecuali bagian klimaks singkat.
- Pegas, bukan lompatan: `springImpulse` freq 2.6–3.5 Hz, damping 0.4–0.5.
- Sway kiri-kanan bergantian per ketukan cocok untuk dangdut/koplo; push-in untuk EDM drop.
- Drum fill: tandai jendela fill (dari `onsets` rapat) → push-in kamera + roll kecil + aksen tiap onset.
- Teks lirik mengikuti **suara**, bukan ketukan. Ketukan hanya untuk kamera, cut, efek.
