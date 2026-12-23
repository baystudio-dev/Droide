# Jalur footage nyata: edit sinematik dengan Remotion + ffmpeg

Dipakai bila user sudah punya video/foto (produk, kendaraan, travel, event) atau bila jalur 3D tidak masuk akal. Prinsipnya sama: **beat map → grade → motion graphics → sound → verifikasi**.

## 1. Inspeksi aset

```bash
ffprobe -v error -show_entries format=duration,size,bit_rate \
  -show_entries stream=index,codec_name,width,height,r_frame_rate,avg_frame_rate,pix_fmt,channels,sample_rate -of default=nw=1 clip.mp4
```

Catat: resolusi, fps, durasi, rotasi (`side_data_list`), ada audio atau tidak, color space/HDR. Jika ada nama file dengan spasi, kutip.

## 2. Normalisasi ke master 1080p30 (CFR)

```bash
mkdir -p public/footage
ffmpeg -y -i source.mp4 \
  -vf "scale=1920:1080:force_original_aspect_ratio=increase,crop=1920:1080,fps=30,format=yuv420p" \
  -c:v libx264 -preset slow -crf 14 -movflags +faststart -an \
  public/footage/shot-01.mp4
```

- HDR/HLG → tambahkan `zscale=t=linear:npl=100,tonemap=hable,zscale=t=bt709:m=bt709:r=tv,format=yuv420p` sebelum scale (jika `zscale` tersedia).
- Video dengan rotasi metadata → `-vf` di ffmpeg modern otomatis menerapkan rotasi; cek hasil still.
- Pecah per shot bernomor `shot-01.mp4`, `shot-02.mp4`, … di `public/footage/`. Trim dengan `-ss/-t` (akurat: taruh `-ss` setelah `-i`).
- Ekstrak still untuk memilih momen: `ffmpeg -y -ss 3.2 -i shot-01.mp4 -frames:v 1 -vf scale=960:-1 $WORK_DIR/ref-01.jpg` lalu lihat gambarnya.

## 3. Struktur edit di Remotion

Gunakan `<OffthreadVideo src={staticFile('footage/shot-01.mp4')} startFrom={...} muted />` untuk video, `<Img>` untuk foto, `<Audio>` untuk musik/SFX.

```tsx
<Sequence from={0} durationInFrames={105}>
  <OffthreadVideo src={staticFile('footage/shot-01.mp4')} startFrom={45} muted
    style={{width: '100%', height: '100%', objectFit: 'cover'}} />
</Sequence>
<Sequence from={105} durationInFrames={135}>
  <OffthreadVideo src={staticFile('footage/shot-02.mp4')} muted
    style={{width: '100%', height: '100%', objectFit: 'cover'}} />
</Sequence>
```

- Remotion menghitung `durationInFrames` dari fps proyek (30); 1 detik = 30 frame.
- Jangan pakai `<Video>` untuk footage yang butuh frame akurat; `<OffthreadVideo>` lebih andal untuk render.
- Untuk transisi antar shot: `@remotion/transitions` (`TransitionSeries`, `fade()`, `slide()`, `wipe()`) atau overlay sweep/flash buatan sendiri (lebih konsisten dengan gaya film).
- Beat map mengikuti musik user: jika BPM tidak diketahui, minta BPM/beat atau deteksi manual dari waveform (`ffmpeg -i track.wav -filter_complex "showwavespic=s=1600x240:colors=white" -frames:v 1 wave.png` lalu lihat gambar). Jangan mengarang sinkronisasi.

## 4. Grade sinematik

Pilihan A — filter CSS di Remotion (cepat, non-destruktif):

```tsx
// contoh: kontras + saturasi + tint hangat + vignette
filter: 'contrast(1.08) saturate(1.06) brightness(0.97) sepia(0.06)'
```

Pilihan B — ffmpeg (lebih kaya; hasilkan master ter-grade):

```bash
# curve kontras S + color balance + vignette + grain halus
ffmpeg -y -i public/footage/shot-01.mp4 \
  -vf "curves=master='0/0 0.22/0.16 0.5/0.52 0.78/0.84 1/1',eq=contrast=1.06:saturation=1.05:brightness=-0.01,colorbalance=rs=0.04:bs=-0.03:rh=0.03:bh=-0.04,vignette=PI/5,noise=alls=4:allf=t+u" \
  -c:v libx264 -preset slow -crf 14 -pix_fmt yuv420p -an public/footage/shot-01-graded.mp4
```

- Selalu sediakan versi tanpa teks (clean master) + overlay di Remotion agar teks tajam (tidak ikut terkompresi dua kali).
- Jangan pakai LUT acak tanpa melihat hasil; cek still before/after.
- Foto: tambahkan gerak Ken Burns deterministik (`scale = 1.06 + 0.06*t`, `translateX/Y` pelan) + grain + vignette agar tidak terasa slideshow.

## 5. Motion graphics overlay

- Pertahankan gaya yang sama dengan jalur 3D: letterbox 106 px, HUD act/timecode, micro label mono, judul display, serif italic untuk kutipan, grain, flash/whip di beat.
- Pilih area gelap/kosong dari tiap shot (lihat still) untuk penempatan teks; jika tidak ada, tambahkan scrim gradien di sisi teks.
- Caption/subtitle: tulis manual di Remotion (timing per frasa) atau hasilkan `.srt` lalu render `@remotion/captions`. Jangan andalkan auto-caption tanpa koreksi ejaan/nama diri.
- Lower-third produk: nama + 2–3 spec + harga/CTA; hindari lebih dari 2 baris.

## 6. Audio & mixing

- Musik: pakai track user atau generatif (`templates/make-audio.mjs`). SFX: whoosh di cut, impact di flash, riser sebelum reveal, sub drop di end card.
- Mix di ffmpeg:

```bash
# loudness normalisasi 2-pass (target -15 LUFS, true peak -1.2 dBTP, contoh sosial media)
ffmpeg -i mix.wav -af loudnorm=I=-15:TP=-1.2:LRA=7:print_format=json -f null -   # baca measured_* dari stderr
ffmpeg -y -i mix.wav -af "loudnorm=I=-15:TP=-1.2:LRA=7:measured_I=...:measured_TP=...:measured_LRA=...:measured_thresh=...:offset=...:linear=true" -ar 48000 -c:a pcm_s16le mix-master.wav
```

- Voice-over: `sidechaincompress` musik terhadap VO (`[music][vo]sidechaincompress=threshold=0.05:ratio=6:attack=20:release=350`) atau turunkan musik 8–12 dB saat VO.
- Cek akhir: `ffmpeg -i out/video.mp4 -filter_complex ebur128=peak=true -f null -` (target −14 s/d −16 LUFS untuk sosial, TP ≤ −1 dBTP).

## 7. Varian aspect ratio

- **9:16 (1080×1920)**: render ulang komposisi dengan width/height ditukar dan layout terpisah (judul atas, visual tengah, HUD bawah). Untuk footage: `scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920` atau background blur + video utama utuh di tengah.
- **1:1 (1080×1080)** untuk feed; **4:5 (1080×1350)** untuk Instagram.
- Selalu cek safe zone UI platform (± 250 px bawah untuk TikTok/Reels).

## 8. Kapan footage tidak cukup

- Jika tidak ada shot yang layak untuk babak velocity/detail, buat cutaway 3D/grafis (render plate Three.js via `pipeline.md`) atau motion graphic murni (tipografi + shape) — jangan paksakan zoom digital berlebihan hingga pecah.
- Jika resolusi sumber < 720p, perbesar maksimal 1.3× lalu beri grain dan jangan full-screen terlalu lama.
