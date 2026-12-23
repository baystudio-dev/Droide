# Video lirik

Template: `templates/src/compositions/LyricVideo.tsx` (id `LyricVideo` 1080×1920 dan `LyricVideoTall` 1080×2400).

## Gaya yang disetujui

- Kamera **dekat dan miring** di atas UI aplikasi asli (terminal → editor kode → chat agen AI), tepi blur (DOF), sudut berganti tiap scene.
- Lirik **diketik** pas saat dinyanyikan: di terminal (`echo "…"` + output), di editor (string kode), di chat (user mengetik di kolom input lalu kirim; agen membalas baris berikutnya).
- **Tidak boleh terlihat seperti iklan**: tanpa montase fitur, tanpa ekstensi/game/promo di tengah. Promosi hanya di end card kecil.
- Beat: pegas halus dari kick (zoom 2–3 %, sway rotasi), tanpa shake/RGB split.

## 1. Data waktu lirik

1. Dapatkan waktu: dari user (paling akurat), dari caption video referensi (baca still 4–5 fps: `ffmpeg -i ref.mp4 -vf fps=5,scale=360:-1 s/%04d.jpg`), atau dengarkan sendiri bila bisa.
2. Tulis `.lrc` (`[mm:ss.xx]baris`) — enhanced LRC `<mm:ss.xx>kata` untuk waktu per kata; atau `.srt`/TSV.
3. `node scripts/lyrics-to-json.mjs data/lirik.lrc src/data/lyrics.json [--beats=src/data/beats.json --snap=2]`. Tanpa waktu per kata → `wordTiming: "estimated"`: **bilang ke user**, render preview, betulkan kata pertama tiap baris lebih dulu.
4. Lagu berhak cipta: lirik hanya di data proyek user, bukan di skill; ingatkan risiko klaim hak cipta saat unggah.
5. Potong outro platform (jingle TikTok di akhir video referensi) sebelum dianalisa: `ffmpeg -i ref.mp4 -t <detik> -vn audio.wav`.

## 2. Rencana scene

`plan` = scene per baris lirik: `'terminal' | 'editor' | 'chat-user' | 'chat-agent'`. Baris berurutan dengan jenis sama digabung jadi satu scene. Scene mulai 0.5 s sebelum baris pertamanya (di ketukan), berakhir saat scene berikut mulai; `outro` = detik pull-back + end card.

Pola yang enak (30–60 s): terminal (2–3 baris) → editor (3–5) → chat: user mengetik 1 baris, agen membalas baris berikutnya (punchline) → editor → pull-back → end card.

## 3. Sinkron (wajib)

- Tiap kata mulai diketik **tepat di waktu kata itu** dan selesai ≤ 6 frame kemudian (`keysFromWords`). Prefix kode (`  let l1 = "`) diketik sebelum kata pertama.
- Caption besar (opsional): `LyricCaption` — kata muncul dengan pegas di waktunya, kata yang sedang dinyanyikan berwarna aksen.
- Lead maksimal 0–2 frame. Telat terasa jauh lebih buruk daripada cepat.

## 4. No-clip (wajib)

- Baris lirik > 18–22 karakter dipecah ke baris kode berikutnya (`chunkWords`).
- Kamera membingkai seluruh baris aktif + baris sebelumnya (`zoomToFit` dengan rentang dari tepi kiri baris), zoom min 1.2 supaya teks tetap besar.
- Chat: kolom input menampilkan **ujung** teks yang sedang diketik; gelembung ≤ 86 % lebar.
- Cek: still di tengah tiap baris + `qa.sh` frame tiap pergantian baris; tidak ada kata lirik yang terpotong tepi layar atau masuk zona UI TikTok.

## 5. Emoji & punchline

Agen boleh membalas dengan punchline lucu + emoji (mis. 😹) bila diminta. Pastikan font emoji ada (`fc-list | grep -i emoji`), ukuran ≥ teks, tampil HD.

## Checklist

- [ ] Waktu lirik dari sumber yang jelas; bila perkiraan, user sudah diberi tahu.
- [ ] Setiap kata muncul pas dengan suara (cek 3–4 baris dengan preview ber-audio).
- [ ] Tidak ada kata terpotong; teks besar & tajam di zona fokus.
- [ ] UI asli/setia, tidak ada elemen yang terasa promosi sebelum end card.
- [ ] Efek ketukan halus; tidak ada frame blur/beku/hitam tak sengaja.
- [ ] Outro jingle platform dari audio referensi sudah dipotong; ekor audio di-fade/echo.
