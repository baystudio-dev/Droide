# Motion graphic

Template: `templates/src/compositions/MotionGraphic.tsx` (id `MotionGraphic`, 14 s, 1080×1920).

## Struktur (beat map 120 BPM, drop di ketukan 0)

| Bagian | Waktu | Isi | Gerak |
| --- | --- | --- | --- |
| Intro | 0 → drop | 1–2 baris pernyataan | reveal mask per kata, tenang |
| Hantaman | 2 ketukan/kata, 4–6 kata | 1 kata besar per layar, blok warna bergantian | `PopWord` + `BeatPump` |
| Data | 4 ketukan | 1 angka + cincin/diagram | `Counter`, SVG stroke draw |
| Poin | 2 ketukan/poin | 3 poin bernomor | masuk dari kiri, pegas |
| Lockup | 2–3 s | nama/judul + label | drift pelan, fade 12 frame |

Semua batas dihitung dari ketukan: `const B = (n) => beatFrame(beats, drop + n, fps)`. Ganti lagu → jalankan `analyze-beats.mjs`, timeline ikut sendiri.

## Beat map

- Lagu tempo tetap (EDM/pop): pakai `grid` (bpm + offset) agar stabil; live/dangdut/rubato: pakai `beats` (tracked).
- Kick → `BeatPump` skala; snare → aksen kecil (flash 0.2, stiker). Jangan efek di setiap hi-hat.
- Ganti scene di downbeat (`downbeats`) atau setiap 2/4 ketukan; hindari cut di offbeat kecuali disengaja (fill).

## Tipografi & visual

- Hantaman: Anton 200–300 px, 1 kata, maks. 8 huruf; ukuran dihitung dari lebar safe area.
- Data: angka besar + label kecil abu; satu bentuk saja (cincin/bar).
- Latar `Backdrop` (grid halus) — bukan blob glow.

## Transisi

Cut di ketukan + `Shot`; `Flash` 0.35 di awal tiap bagian; blok warna bergantian memberi ritme tanpa efek tambahan.

## Checklist

- [ ] Semua cut jatuh tepat di frame ketukan (cek `qa.sh` dengan nomor frame cut).
- [ ] Tidak ada kata terpotong; teks di safe area.
- [ ] Tidak ada frame beku > 1.5 s, tidak ada frame hitam tak sengaja.
- [ ] Efek ketukan halus (tanpa shake acak, tanpa RGB split).
- [ ] Loudness −14 ±1 LUFS, peak ≤ −1 dBTP.
