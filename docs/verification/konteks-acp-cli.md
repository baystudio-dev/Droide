# Audit konteks chat CLI eksternal melalui ACP

3 Desember 2026. Pengukuran awal memakai source Droide pada commit `141fe49`. Pengujian membandingkan teks yang diterima CLI melalui `session/prompt` dan, secara terpisah, permintaan yang diteruskan dua CLI ke penyedia model lokal.

| Pengukuran | Sebelum | Sesudah |
| --- | ---: | ---: |
| Teks tambahan pada pesan biasa pertama | 3.727 byte | 465 byte |
| Teks tambahan per pesan biasa berikutnya dalam sesi aktif | 3.727 byte | 31 byte |
| Jumlah tambahan untuk 20 pesan beruntun | 74.540 byte | 1.054 byte |
| Salinan cuplikan teks 12.000 byte pada lampiran terstruktur | 2 | 1 |
| Katalog MCP lengkap dengan 14 alat, dalam JSON | 18.055 byte | 15.223 byte |
| Skema alat Droide dalam satu permintaan OpenCode ke model uji | 17.789 byte | 14.957 byte |

Tiga baris pertama menghitung byte UTF-8 pada teks tambahan Droide untuk percakapan tanpa lampiran, perintah khusus atau pemberitahuan sinkronisasi. Angka ini diukur sebelum tokenisasi. Pengurangan 98,6% berlaku untuk jumlah tambahan pada rangkaian 20 pesan itu.

## Apa yang diterima CLI

- Saat membuka sesi, Droide mengirim lokasi direktori kerja proyek dan konfigurasi server MCP. Pesan biasa membawa teks pengguna dan lampiran yang dipilih pada giliran itu. Agent bisa meminta buffer editor, instruksi proyek, diagnostik, atau bagian panduan sesuai kebutuhan.
- Panduan pendek menyertai giliran biasa pertama. Droide mengirimnya lagi setelah koneksi dipulihkan, sesudah perintah bawaan CLI yang dapat mengubah konteks, atau setelah balasan giliran sebelumnya menyatakan interupsi. Perintah bawaan yang dikenali tetap dikirim persis sebagaimana diketik.
- Saat CLI mendukung lampiran teks terstruktur, Droide mencocokkan cuplikan dengan berkas dan metadata sebelum menghilangkan salinan kedua. Kutipan yang ditulis pengguna dan cuplikan lama yang berbeda tetap ikut. CLI yang memakai jalur teks biasa tetap menerima pratinjau.
- Pada percakapan dengan lampiran lama yang masih tersedia, akses berkas asli memakai izin sementara per giliran. Dalam uji tanpa pilihan lampiran baru, petunjuk akses ini berukuran 384 byte pada mode Plan dan 517 byte pada mode Build. CLI dapat memakai izin baru untuk membaca lampiran dari giliran sebelumnya.
- Katalog alat disediakan lewat MCP `tools/list`. Perbandingan JSON menunjukkan seluruh nama alat, operasi, parameter, tipe data, batas, dan anotasi identik setelah kolom deskripsi dikesampingkan. Petunjuk pembuatan dokumen memakai batas aktual 256 karakter yang tercantum di skema. Hasil pengukuran skema ke model berlaku untuk konfigurasi OpenCode yang diuji.

## Verifikasi

- 451 pengujian regresi dan 3 pengukuran tambahan lulus dalam 57 kelas uji pada JVM, termasuk uji antarmuka Android dengan Robolectric. Pengujian meliputi pengiriman, Stop, pemulihan sesi, perintah bawaan, izin, lampiran, protokol MCP, riwayat, serta buffer editor yang belum disimpan.
- OpenCode 1.18.34 dan Codex ACP 2.1.0 dengan Codex CLI 0.159.1 dijalankan di Linux x86-64. Keduanya menerima pesan dari jalur ACP Droide dan mengirim permintaan ke penyedia uji lokal. Pemeriksaan isi permintaan menemukan penanda dari giliran sebelumnya, satu salinan cuplikan, serta pesan lama setelah proses CLI dihentikan dan sesi dimuat kembali dengan ID yang sama.
- Runner JVM memakai `droide.source` yang menunjuk ke root checkout untuk fixture DOCX dan `kotlinx.coroutines.stacktrace.recovery=false` untuk uji yang memeriksa identitas objek exception.
- Pengukuran memakai byte UTF-8 dan model uji lokal. Biaya token komersial serta latensi pada HP fisik belum diukur.

[Panduan CLI eksternal](../guides/external-agents.md) · [Uji pemulihan sesi](../../app/src/test/java/com/baystudio/droide/core/WorkspaceAcpHostTurnBoundaryR30Test.kt) · [Uji lampiran](../../app/src/test/java/com/baystudio/droide/core/AcpChatMediaTest.kt)
