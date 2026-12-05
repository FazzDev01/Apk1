# Video Stabilizer

Aplikasi Android untuk menstabilkan video yang goyang/geter (mirip fitur Stabilize di Google Foto).

- Stabilisasi: FFmpeg `vidstab` (2 tahap). Kalau build FFmpeg tidak punya vidstab, otomatis pakai `deshake`.
- Encoder: coba `libx264`, lalu `h264_mediacodec`, lalu `mpeg4`.
- Hasil disimpan ke `Movies/VideoStabilizer` dan bisa dibagikan.

## Build lewat GitHub Actions

1. Buat repo baru di GitHub, upload semua isi folder ini.
2. Buka tab **Actions** -> workflow **Build APK** (jalan otomatis saat push, atau klik *Run workflow*).
3. Setelah hijau, unduh APK dari bagian **Artifacts** (`VideoStabilizer-debug`).
4. Install APK di HP (Android 10+, arsitektur arm64).
