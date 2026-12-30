# Olah Video Android

## Cara membuat APK
1. Buat repo GitHub baru, unggah semua isi folder ini (termasuk folder `.github`).
2. Tab **Actions** > **APK** > **Run workflow**.
3. Setelah selesai, unduh artifact `olah-video-apk`, ekstrak, pasang `app-debug.apk` (Android 10 ke atas).

Kalau build gagal, salin log error langkah yang merah.

## Susunan
- `rust/`: algoritma dari versi desktop (analisis gerak, koreksi, deteksi zoom, rolling shutter).
- `app/`: Media3 Transformer (ekspor), ExoPlayer (preview), shader OpenGL ES (warp).

## Status
Sudah diuji: kompilasi Rust di Linux + 1 uji simulasi stabilisasi; shader dikompilasi di WebGL.
Belum diuji: build APK dan semua yang berjalan di HP.

## Cek pertama di HP
1. Preview: bandingkan "Lihat asli" dan hasil; pastikan tidak terbalik dan getaran berkurang (bukan bertambah).
2. Video potret: arah koreksi benar.
3. Ekspor dengan 2 klip dan speed selain 1: gambar dan suara sinkron.

## Beda dengan desktop
- Pengurang noise (bintik, warna, antar-frame) dan "Cek noise" belum ada.
- Preview memakai resolusi penuh, tanpa menampung video di RAM.
- Panel setelan selalu mengikuti klip pada posisi timeline.
- Video HDR diubah ke SDR. Hasil: H.264 25 Mbps.
- Nilai rolling shutter harus diukur ulang di HP (tidak diambil dari PC).
- Proyek tidak tersimpan jika aplikasi ditutup.
