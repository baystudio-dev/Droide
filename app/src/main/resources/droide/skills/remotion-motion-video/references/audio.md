# Audio

## Target

| Platform | Integrated | True peak |
| --- | --- | --- |
| TikTok / Reels / Shorts | −14 LUFS ±1 | ≤ −1.0 dBTP |
| Film/presentasi (skill cinematic) | −16 LUFS | ≤ −0.8 dBTP |

Cek: `bash scripts/qa.sh out/video.mp4` (bagian loudness) atau `ffmpeg -i x -filter_complex ebur128=peak=true -f null -`.

## Mix

```bash
bash scripts/mix-audio.sh public/audio/music.wav public/audio/vo.wav public/audio/mix.wav   # musik + VO, ducking
bash scripts/mix-audio.sh public/audio/music.wav - public/audio/music-norm.wav              # musik saja, dinormalisasi
bash scripts/mix-audio.sh - public/audio/vo.wav public/audio/vo-norm.wav                    # VO saja
```

Isi: high-pass 80 Hz + kompresi ringan di VO, musik −8 dB lalu ducking ±8 dB saat VO bicara (sidechain), loudnorm 2-pass ke −14 LUFS.
Alternatif di Remotion: `<Audio volume={(f) => bicara(f) ? 0.32 : 0.9} />` (lihat `PromoAd`), tetap cek loudness hasil akhir.

## Musik

- Lagu user: potong outro platform (jingle TikTok), fade/echo tail 1–2 s di akhir.
- Lagu berhak cipta: ingatkan risiko klaim/mute di platform. Jangan masukkan lirik/lagu orang ke dalam skill.
- Musik sementara untuk tata letak: `node scripts/make-test-music.mjs public/audio/music.wav --bpm=120 --seconds=20` (drum + bass + pad, bebas hak cipta). Tandai sebagai sementara.
- Bass/kick ingin lebih tebal: `ffmpeg -i in.wav -af "bass=g=6:f=90,equalizer=f=55:t=q:w=1:g=2.5,alimiter=limit=0.85" out.wav`, lalu normalisasi lagi.

## SFX

Whoosh di transisi (−18 dB di bawah musik), klik halus saat mengetik (sangat pelan, opsional). Sedikit lebih baik daripada ramai.
