# Panduan cepat Droide

Panduan ini membantu pengguna baru memasang Droide dan membuka proyek
pertama. Droide adalah lingkungan pengembangan Android dengan editor kode,
terminal Linux, Git, dan agen AI opsional.

## Persyaratan

- Android 10 atau lebih baru.
- Lingkungan Ubuntu memerlukan perangkat ARM64.

## 1. Pasang Droide

Unduh APK produksi terbaru dari
[GitHub Releases](https://github.com/baystudio-dev/Droide/releases) atau
[situs resmi](https://droide.rekacipta.biz.id), lalu pasang seperti aplikasi
Android biasa.

Untuk memperbarui, pasang APK resmi terbaru di atas instalasi yang sudah ada
agar proyek dan data aplikasi tetap tersimpan. Halaman rilis mencantumkan
sertifikat penandatanganan dan checksum APK untuk verifikasi.

## 2. Buka proyek pertama

Buat proyek baru atau impor proyek yang sudah ada. Saat diminta, pilih
**Instal environment** jika Anda memerlukan tools Linux, atau **Nanti**
untuk langsung mulai mengedit tanpa penyiapan tambahan.

Unduhan Ubuntu 24.04 pertama berukuran sekitar 30 MB, memerlukan internet,
dan berasal dari Canonical setelah Anda menyetujuinya. Instalasi yang
selesai dan paket yang sudah terpasang dipakai ulang pada peluncuran dan
pembaruan berikutnya. SDK compiler dipasang terpisah saat dibutuhkan.

## 3. Siapkan tools pengembangan

Pasang language service dan toolchain sesuai kebutuhan proyek Anda. Jika
diperlukan, atur provider AI atau agen eksternal dari pengaturan aplikasi.
Layanan AI bersifat opsional dan mungkin memerlukan akun, API key, atau
pembayaran dari provider masing-masing.

## Catatan penyimpanan

Akses file bersama (shared storage) memerlukan Android 11 atau lebih baru
dan izin yang diberikan secara eksplisit. Di Android 10, gunakan pemilih
file (file picker) dan alur ekspor untuk memindahkan file.

## Langkah berikutnya

Lihat [indeks dokumentasi](../README.md) untuk panduan workbench,
integrasi, dan struktur proyek.
