# Tooling, izin instalasi, Chromium & render

## 1. Cek read-only (tanpa mengubah apa pun)

```bash
node -v && npm -v                     # Remotion 4 butuh Node ≥ 18 (disarankan 20/22)
uname -srm                            # aarch64 (HP/Droide) atau x86_64
for c in ffmpeg ffprobe curl unzip; do printf "%-8s " "$c"; command -v "$c" || echo MISSING; done
npx --no-install remotion --version 2>/dev/null || echo "remotion MISSING"
ls node_modules/@remotion 2>/dev/null
bash scripts/setup-chromium.sh --check          # exit 0 + path bila ada
fc-list | grep -iE "emoji|noto" | head -3       # emoji butuh font warna (Noto Color Emoji)
df -h "${TMPDIR:-/tmp}" .
```

## 2. Protokol izin (wajib)

Butuh izin eksplisit: `npm install`/`npm i` paket baru, unduh Chromium, `apt-get`, `pip`, aset luar (font/musik/footage) > ±5 MB.

1. Deteksi dulu (bagian 1). 2. Sebutkan dampak bila tidak ada. 3. Jelaskan dalam bahasa user: nama, fungsi, ukuran, waktu, perlu root/tidak, alternatif. 4. Tanya lewat tool `question`. 5. Tunggu. "Lanjut" untuk hal lain ≠ izin instal. 6. Setelah diizinkan: instal ke proyek, verifikasi, catat di README.

Template pertanyaan:

```
Saya butuh **<tool>** untuk <tahap>.
Status : belum ada (<hasil cek>).
Rencana: <perintah> (±<ukuran>, ±<waktu>).
Tanpa instal: <alternatif>.
Boleh saya lanjutkan?
```
Opsi: `Instal sekarang (Recommended)` · `<alternatif>` · `Lewati`.

| Tool | Cek | Instal (setelah izin) | Catatan |
| --- | --- | --- | --- |
| Paket proyek | `ls node_modules/@remotion` | `npm install` (versi dikunci di `package.json`) | ±60–150 MB `node_modules` |
| Font | `ls public/fonts` | `npm run fonts` (menyalin dari @fontsource, sudah ikut `npm install`) | SIL OFL |
| Chromium | `bash scripts/setup-chromium.sh --check` | `bash scripts/setup-chromium.sh` | ±130–190 MB zip |
| ffmpeg | `command -v ffmpeg` | `apt-get install -y ffmpeg` | butuh root |
| Emoji | `fc-list \| grep -i emoji` | `apt-get install -y fonts-noto-color-emoji` | tanpa ini emoji jadi kotak |

## 3. Chromium headless shell

Sama dengan skill `cinematic-realistic-video` (`references/chromium-setup.md` di sana). Ringkas:

```bash
bash scripts/setup-chromium.sh --check      # cari binary yang sudah ada (termasuk milik skill cinematic)
bash scripts/setup-chromium.sh              # unduh chrome-headless-shell dari Chrome for Testing (SETELAH izin)
CHROME_VERSION=158.0.8127.2 bash scripts/setup-chromium.sh   # bila googlechromelabs.github.io diblokir: unduh versi pasti
```

`npx remotion browser ensure` sering gagal di jaringan terbatas (host remotion.media); pakai skrip di atas, jangan diulang-ulang.

Flag render (sudah di `scripts/render.sh`):

```
--browser-executable=<chrome-headless-shell> --gl=egl
--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'
```

Di Android/Droide Remotion kadang gagal membuka server lokal (`os.networkInterfaces` EACCES) → `render.sh` otomatis memakai `NODE_OPTIONS=--require=./scripts/os-patch.cjs`.

## 4. Perintah render

```bash
COMP=LyricVideo STILL_FRAME=120 bash scripts/render.sh out/still.png         # 1 frame (cek layout)
COMP=LyricVideo FRAMES=0-89 bash scripts/render.sh out/uji.mp4               # potongan
COMP=LyricVideo SCALE=0.5 bash scripts/render.sh out/preview.mp4             # pratinjau cepat
COMP=PromoAd PROPS=src/data/promo.props.json bash scripts/render.sh out/iklan.mp4
npx remotion compositions src/index.ts --browser-executable="$REMOTION_BROWSER"   # daftar komposisi
npx remotion studio src/index.ts                                               # studio (butuh browser)
```

Kecepatan acuan (x86 cloud, concurrency 4): 420 frame 1080×1920 ≈ 70 s. Di HP turunkan `CONCURRENCY=2` bila RAM sempit. Jangan jalankan render lain bersamaan. Render yang putus diulang (atau render per bagian `FRAMES=` lalu gabung dengan ffmpeg concat).

## 5. Troubleshooting

| Gejala | Sebab | Solusi |
| --- | --- | --- |
| `exit_code=6` / "ran out of memory" saat screenshot | GPU crash tanpa EGL | `--gl=egl` + dua flag chromium (sudah di `render.sh`) |
| `getaddrinfo ENOTFOUND remotion.media` | unduh browser otomatis diblokir | `setup-chromium.sh` / `REMOTION_BROWSER=` |
| EACCES `os.networkInterfaces` | Android | `os-patch.cjs` |
| Font jatuh ke default di frame awal | font belum dimuat | `loadFonts()` di Root, `useFontsReady()` sebelum mengukur |
| Emoji kotak | tidak ada font emoji | instal Noto Color Emoji (izin) atau ganti emoji dengan gambar PNG berlisensi |
| Teks hasil `fitText` terlalu besar/kecil | diukur sebelum font siap | pakai `FitLine`/`LyricCaption` (sudah menunggu font) |
| Video patah-patah / slideshow | scene tanpa gerak | `Shot`, drift kamera, `BeatPump` |
| Frame blur di ketukan | zoom instan / motion blur subframe / shake acak | ganti ke `BeatPump` (pegas), matikan motion blur |
| Audio tidak sinkron | offset beat map salah | `beat-preview.mjs`, geser `offset`, pakai `grid` atau `beats` |
| `Cannot use frame N` | frame di luar durasi | cek `durationInFrames` di Root |
