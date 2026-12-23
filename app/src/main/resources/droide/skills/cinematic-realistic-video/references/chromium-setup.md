# Setup Chromium untuk render Remotion

Remotion merender komposisi DOM dengan mengemudikan Chromium. Ada dua mode browser di perangkat ini:

| Mode | Binary | Kecepatan | Kapan dipakai |
| --- | --- | --- | --- |
| **chrome-headless-shell** (utama) | `chrome-headless-shell` | ±0.5–0.8 s/frame (720 frame ≈ 8–10 menit, `--concurrency=4`) | Default render DOM |
| Chrome penuh + Xvfb (fallback) | `chrome` | ±2–2.5 s/frame (720 frame ≈ 25–35 menit) | Jika headless shell tidak bisa dijalankan |

> **Penting:** Chromium/Chrome **hanya dipakai untuk merender DOM Remotion** (plate JPEG + overlay teks/CSS/SVG + audio). Chromium Linux di perangkat ini **tidak bisa dipakai untuk WebGL/Three.js** — GPU process crash (`exit_code=6`). Bake plate 3D selalu lewat browser on-device Droide (`references/pipeline.md`).

## 1. Cek dulu apakah sudah ada (read-only)

```bash
# binary yang sudah terbukti di perangkat ini
ls -la $WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell
ls -la $WORK_DIR/chrome-linux-arm64/chrome

# cache Remotion (jika pernah pakai `remotion browser ensure`)
ls -la ~/.cache/remotion 2>/dev/null

# versi cepat
$WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell --version 2>&1 | head -1
```

Atau pakai skrip template: `bash scripts/setup-chromium.sh --check` (exit 0 + path jika ketemu, exit 1 jika tidak).

## 2. Jika belum ada → minta izin, lalu unduh

Unduhan ±190 MB (zip) / ±380 MB (terekstrak). **Wajib jelaskan & minta izin user dulu** (lihat `references/tooling.md` bagian 4). Contoh kalimat:

> "Render Remotion butuh browser Chromium. Saya akan unduh `chrome-headless-shell` untuk linux-arm64 (±190 MB zip, ±380 MB terekstrak) ke `$WORK_DIR/chromium`. Boleh saya unduh?" Opsi: `Unduh sekarang (Recommended)` / `Pakai Chrome penuh + Xvfb yang ada` / `Jangan unduh`.

Setelah diizinkan, jalankan skrip template (salin `templates/setup-chromium.sh` → `scripts/setup-chromium.sh`):

```bash
bash scripts/setup-chromium.sh            # unduh + ekstrak + cek versi, cetak path binary
bash scripts/setup-chromium.sh --check    # hanya cek, tanpa unduh
```

Cara kerja skrip:

1. Deteksi platform dari `uname -s` + `uname -m`: `x86_64 → linux64`, `aarch64/arm64 → linux-arm64` (macOS/Windows juga dipetakan).
2. Ambil daftar versi resmi dari Chrome for Testing:
   `https://googlechromelabs.github.io/chrome-for-testing/last-known-good-versions-with-downloads.json`
3. Pilih URL `chrome-headless-shell` (fallback: `chrome`) untuk platform tadi, unduh `chrome-headless-shell-<platform>.zip` dengan `curl -fL`, ekstrak ke `$WORK_DIR/chromium`, `chmod +x`, cetak `--version`.
4. Cetak path final untuk dipakai di `--browser-executable`.

Manual (bila skrip gagal):

```bash
mkdir -p $WORK_DIR/chromium && cd $WORK_DIR/chromium
curl -fL -o cft.json https://googlechromelabs.github.io/chrome-for-testing/last-known-good-versions-with-downloads.json
node -e '
const d=require("./cft.json");
const versions=Object.values(d.channels||{Stable:{}}).find(c=>c&&c.downloads)||(d.versions||[]).slice(-1)[0];
const p="chrome-headless-shell";
const arch=process.arch==="arm64"?"linux-arm64":"linux64";
const u=versions.downloads[p].find(x=>x.platform===arch);
console.log(u?u.url:"tidak ada");
' | tee url.txt
curl -fL -o shell.zip "$(cat url.txt)" && unzip -q -o shell.zip && find . -name chrome-headless-shell -type f
```

Alternatif standar Remotion: `npx remotion browser ensure` (mengunduh Chrome Headless Shell versi Remotion ke cache). Sering gagal di perangkat ini (jaringan/arsitektur); jangan diulang berkali-kali — pakai skrip di atas.

## 3. Flag render yang wajib (headless shell)

```bash
CHROME=$WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell
# atau path hasil setup-chromium.sh

npx remotion still RossoCorsa out/poster.png --frame=150 \
  --browser-executable="$CHROME" --gl=egl \
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'

npx remotion render RossoCorsa out/rosso-corsa.mp4 \
  --browser-executable="$CHROME" --gl=egl \
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}' \
  --concurrency=4 --crf=16 --codec=h264 --audio-codec=aac --audio-bitrate=320k
```

| Flag | Fungsi |
| --- | --- |
| `--browser-executable=<path>` | Pakai binary Chromium sendiri, lewati unduhan otomatis Remotion |
| `--gl=egl` | Render via EGL/ANGLE di headless shell. **Tanpa ini** GPU process crash (`exit_code=6`) → "Could not take a screenshot because Google Chrome ran out of memory or disk space" |
| `--chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}'` | Izinkan software GL (SwiftShader) untuk raster DOM + matikan sandbox GPU |
| `--concurrency=4` | 4 tab paralel; turunkan ke 2–3 jika RAM/disk sempit |
| `--gl=swangle` di `remotion.config.ts` | Diabaikan bila `--gl=egl` eksplisit diberikan; aman |

Konfigurasi bisa juga ditaruh di `remotion.config.ts`:

```ts
import {Config} from '@remotion/cli/config';
Config.setVideoImageFormat('jpeg');
Config.setJpegQuality(95);
Config.setCodec('h264');
Config.setCrf(16);
Config.setPixelFormat('yuv420p');
Config.setOverwriteOutput(true);
Config.setConcurrency(4);
// Config.setChromiumOpenGlRenderer('egl');
// Config.setBrowserExecutable('$WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell');
```

## 4. Fallback: Chrome penuh + Xvfb (`DISPLAY=:99`)

Dipakai bila headless shell tidak bisa dijalankan di mesin tersebut.

```bash
# 1) pastikan Xvfb jalan (cukup sekali)
pgrep -x Xvfb >/dev/null || (Xvfb :99 -screen 0 1920x1080x24 -ac >$WORK_DIR/xvfb.log 2>&1 & echo $! > $WORK_DIR/xvfb.pid)

# 2) render dengan Chrome penuh + --disable-headless
DISPLAY=:99 NODE_OPTIONS="--require=./scripts/os-patch.cjs" \
npx remotion render RossoCorsa out/rosso-corsa.mp4 \
  --browser-executable=$WORK_DIR/chrome-linux-arm64/chrome \
  --disable-headless --gl=egl \
  --chromium-flags='{"enable-unsafe-swiftshader":true,"disable-gpu-sandbox":true}' \
  --concurrency=2 --crf=16 --codec=h264 --audio-codec=aac --audio-bitrate=320k
```

- `--disable-headless` membuat Chrome membuka jendela di Xvfb; tanpa `DISPLAY` Chrome gagal start.
- `--concurrency` jangan > 2 di mode ini (RAM ketat, ±150–250 MB per tab + GPU process).
- Jangan hentikan paksa dengan `pkill -f`; pakai PID proses. Render yang terputus harus diulang dari awal (Remotion tidak resumable), jadi utamakan headless shell.

## 5. Perintah template siap pakai

`templates/render.sh` (salin ke `scripts/render.sh`):

```bash
# headless shell otomatis (cari dari env/REMOTION_BROWSER → cek path umum → tanya izin unduh via setup-chromium.sh)
COMP=RossaCorsa bash scripts/render.sh out/rosso-corsa.mp4

# fallback Chrome penuh + Xvfb
REMOTION_BROWSER=$WORK_DIR/chrome-linux-arm64/chrome BROWSER_MODE=full-xvfb bash scripts/render.sh out/rosso-corsa.mp4

# still 1 frame
COMP=RossoCorsa STILL_FRAME=150 bash scripts/render.sh out/poster.png
```

## 6. Troubleshooting Chromium

| Gejala | Penyebab | Solusi |
| --- | --- | --- |
| `exit_code=6`, "GPU process exited unexpectedly" / "ran out of memory or disk space" | headless shell tanpa EGL | Tambah `--gl=egl` + dua flag chromium; pastikan `--browser-executable` menunjuk headless shell |
| `error while loading shared libraries: libXXX.so` | Dependensi sistem kurang | `ldd <binary> \| grep "not found"`, lalu instal lib yang kurang (minta izin dulu) |
| `Cannot find module` / browser unduhan gagal | `remotion browser ensure` gagal di perangkat | Unduh manual via `setup-chromium.sh` |
| Remotion gagal membuka server / EACCES `os.networkInterfaces` | Android memblokir `uv_interface_addresses` | `NODE_OPTIONS="--require=./scripts/os-patch.cjs"` |
| `No protocol handler` / `Missing X server or $DISPLAY` | Full Chrome tanpa Xvfb | Jalankan `Xvfb :99` dan `DISPLAY=:99` atau pakai headless shell |
| Render sangat lambat (>2 s/frame) | Pakai Chrome penuh + Xvfb atau concurrency rendah | Ganti ke headless shell, `--concurrency=4`; jangan jalankan proses berat lain |
| Layar hitam / frame kosong | Font/aset belum siap atau `delayRender` tidak di-continue | Cek log verbose; pastikan `continueRender` dipanggil di semua cabang; cek `staticFile` |
| RAM habis / OOM saat render | `--concurrency` terlalu besar | Turunkan ke 2–3, tutup proses lain, pastikan swap/disk cukup |

## 7. Ukuran & lokasi penyimpanan

- Simpan binary di `$WORK_DIR/` (di luar proyek) agar `public/` & repo bersih; jangan commit.
- Headless shell terekstrak ±380 MB; Chrome penuh ±390 MB; zip ±190 MB (boleh dihapus setelah ekstrak).
- Di perangkat ini tersedia ±19 GB bebas di `/tmp`; tetap cek `df -h /tmp` sebelum mengunduh.
