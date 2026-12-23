# Arahan kreatif: bikin video terasa “film”, bukan render

## 1. Resep realisme

- **Tone & color**: ACES filmic, exposure 1.0–1.1, kontras tinggi dengan shadow dibiarkan jatuh ke hitam. Satu warna aksen kuat yang cocok dengan subjek (mis. merah Rosso untuk mobil sport), satu warna hangat sekunder (amber), sisanya netral obsidian + bone.
- **Material**: roughness bervariasi (cat glossy clearcoat, karet matte, logam gelap, kaca bening). Hindari semua permukaan sama rata.
- **Cahaya**: key softbox besar dari atas-samping, rim light kuat untuk memisahkan siluet dari latar, cool fill tipis, pool praktis di lantai (warna tail light). Haze tipis agar sinar terlihat volumetrik.
- **Lantai**: refleksi planar nyata + gloss bervariasi; mobil harus “menempel” (contact shadow + AO).
- **Lensa**: FOV 26–38°, low angle, jarak dekat pada detail. Kamera bergerak lambat dan disengaja (push-in, orbit 30–60°), berhenti sejenak di momen kunci. Roll kecil ±1–2° di babak velocity.
- **Motion blur & grain**: grain overlay halus (opacity 0.15–0.25), vignette, sedikit halation. Jangan berlebihan; flare hanya di lampu dan memudar cepat.
- **Suara**: 50% dari rasa film. Sub impact, riser, kick 120 BPM, arpeggio/synth, noise whoosh di transisi, reverb tail di akhir. Master −16 LUFS, true peak ≤ −0.8 dBFS.

## 2. Bahasa kamera per babak (contoh 24 s)

Tabel di bawah adalah contoh untuk mobil. Untuk subjek lain, pertahankan gerak kamera dan ritmenya, lalu ganti isi cahaya dan grafis sesuai subjek (lihat tabel contoh di `SKILL.md` bagian 3).

| Babak | Kamera | Cahaya | Grafis |
| --- | --- | --- | --- |
| Ignition 0–104 | orbit lambat ke 3/4 depan, gelap | lampu tidur, lalu headlight menyala di 2.13 s | boot panel, reticle scanner, “PRONTA.” |
| Reveal 105–239 | orbit depan 3/4, sedikit turun | studio penuh + halo | judul raksasa, subtitle serif italic, spec strip |
| Details 240–374 | 3 close-up: wheel → headlight → tail | fokus dramatis lokal | nomor babak outline, judul, spec rows, reticle |
| Velocity 375–509 | orbit cepat 28°→146° + shake | streak lampu, sorot kuat | speed counter 0→330, arc gauge, gear/RPM, kata kinetik |
| Emotion 510–629 | orbit pelan, berhenti di 3/4 | lembut + halo | veil gelap, kutipan serif italic 2 baris |
| End card 630–719 | statis pelan, mobil di kanan | hangat, tenang | blok judul kiri, spec, kredit, fade hitam |

## 3. Tipografi

- Display: **Anton** (judul, angka raksasa) — tracking lebar saat masuk, merapat saat tenang.
- Condensed: **Barlow Condensed 500–700** (label, spec value, HUD).
- Serif: **Cormorant Garamond Italic 400–600** (subtitle, kutipan).
- Mono: **JetBrains Mono 400–700** (micro label, timecode, technical readout), letter-spacing 0.2–0.46em.
- Judul utama 180–210 px; kutipan 96–112 px; spec value 22–52 px; micro 11–16 px.
- Teks penting selalu di area gelap / scrim / halo; safe area di dalam letterbox 106 px.

## 4. Grammar transisi

- **Impact beat**: flash putih-hangat radial + garis anamorphic horizontal (1–3 frame), lalu cepat redup (decay 2–3 frame).
- **Cut antar babak**: wipe sweep hangat miring (`skewX(-18deg)`) melintasi layar ±16 frame.
- **Kinetic word**: muncul dari bawah (mask overflow), skala 0.9→1, keluar ke atas; 1 kata per 18–22 frame.
- **Spec rows**: border-top tipis, masuk berurutan 4–8 frame, naik 10 px.
- **Angka**: tabular-nums, format 3 digit dengan nol depan (`078`), warna berubah emas saat mendekati puncak.

## 5. Larangan

- Jangan pakai RNG untuk gerak; semua deterministik.
- Jangan biarkan teks bertabrakan dengan subjek utama; cek still di 1080p.
- Jangan berlebihan flare/bloom sampai warna aksen pudar.
- Jangan pakai lebih dari 2 keluarga font utama + 1 mono.
- Jangan campur banyak gaya transisi; pilih 2–3 motif dan ulangi.

## 6. Varian cepat

- **9:16**: komposisi ulang — judul di atas, mobil tengah, HUD di bawah; atau crop 1080×1920 dengan plate di-render ulang aspect 9:16 (lebih baik).
- **Teaser 6–10 s**: ambil Ignition (flash) + 1 detail + Velocity + End card; audio potong dengan tail.
- **Look lain**: ganti palet (`obsidian + amber + bone` untuk vintage; `graphite + ice blue` untuk tech) dan ganti jenis musik; struktur babak tetap.
