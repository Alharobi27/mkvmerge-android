# Mkvmerge-android

If you are familiar with MKVToolNix GUI, MKV Packer is the android version app that has the same functionalities: allowing you mux, extract, and edit mkv files without re-encoding video or audio.

## Fitur (versi 3)
- Gabung video, audio, subtitle, chapter (OGM, XML Matroska, FFmetadata), gambar, dan font ke MKV
- Atur urutan track, nama, bahasa, delay, default, dan forced
- Sambung video berformat sama; split per durasi atau ukuran (perkiraan), chapter ikut ke tiap bagian
- Batch gabung (file dipasangkan menurut nama) dan batch ekstrak
- Pilihan saat gagal: tanya, berhenti, ulangi, lewati, atau lanjut dengan peringatan
- Ekstrak video, audio, subtitle, lampiran, chapter (OGM), timestamp v2, dan tags (XML)
- Edit judul, tagline, deskripsi, dan cover
- Berjalan di latar belakang dengan notifikasi progres
- Bahasa Indonesia dan Inggris; tema otomatis, terang, atau gelap

## Tech Stack:
- Bahasa : Java 17
- Platform : Android 5.0+ (minSdk 21, targetSdk 35)
- Mesin media : FFmpeg melalui FFmpegKit 6.0 LTS (dirakit dari sumber)
- Arsitektur : armeabi-v7a, arm64-v8a, x86, x86_64
- Build : Gradle 8.9, Android Gradle Plugin 8.7.3
- CI : GitHub Action


## Lisensi
- Kode aplikasi: MIT (lihat [LICENSE](LICENSE))
- [FFmpeg](https://ffmpeg.org) dan [FFmpegKit](https://github.com/arthenica/ffmpeg-kit): LGPL v3.0
  ([teks lisensi](app/src/main/assets/LGPL-3.0.txt))
- [smart-exception](https://github.com/arthenica/smart-exception): BSD 3-Clause

## Note
I didn't build the code myself, i did that in Claude. You may experience some bugs (e.g.; you can't demand multiple processes at one time, you need to wait for one process to be done before merging or extracting another file, otherwise you will get some errors).

English is available for the latest update, the screenshot is just for preview:

<img width="325" height="286" alt="2d669a79-b2f7-44c9-a35d-ff894b48ed57" src="https://github.com/user-attachments/assets/ed121a1d-6fea-4770-8cf1-8d2993561de4" />

