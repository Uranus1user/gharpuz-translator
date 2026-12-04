# Third-party components

Full license texts are in the [`licenses/`](licenses) folder, and are also
shipped inside the APK (`assets/licenses/`).

| Component | Copyright | License | Text |
|---|---|---|---|
| FFmpegKit (ffmpeg-kit-video 6.0.3) and FFmpeg | ARTHENICA / FFmpeg developers | LGPL-3.0 | licenses/LGPL-3.0-FFmpegKit.txt, licenses/GPL-3.0.txt |
| whisper.cpp (whisper-android AAR) | The ggml authors | MIT | licenses/MIT-whisper.cpp.txt |
| llama.cpp (llama-android AAR) | The ggml authors | MIT | licenses/MIT-llama.cpp.txt |
| ExoPlayer 2.19.1 | The Android Open Source Project | Apache-2.0 | licenses/Apache-2.0.txt |
| AndroidX AppCompat, Material Components | The Android Open Source Project | Apache-2.0 | licenses/Apache-2.0.txt |
| smart-exception-java | its authors | Apache-2.0 | licenses/Apache-2.0.txt |
| Google ML Kit Translate / Text Recognition / Language ID | Google LLC | ML Kit Terms of Service (https://developers.google.com/ml-kit/terms) | — |
| Vazirmatn font | The Vazirmatn Project Authors (Saber Rastikerdar) | SIL OFL 1.1 | licenses/OFL-Vazirmatn.txt |
| Samim font | Saber Rastikerdar (glyphs from Open Sans, Apache-2.0) | SIL OFL 1.1 | licenses/OFL-Samim.txt |
| Shabnam font | Saber Rastikerdar (glyphs from Roboto, Apache-2.0) | SIL OFL 1.1 | licenses/OFL-Shabnam.txt |
| Sahel font | Saber Rastikerdar | SIL OFL 1.1 | licenses/OFL-Sahel.txt |

## Notes

- **FFmpegKit / FFmpeg (LGPL-3.0):** used unmodified as a separate dynamically
  linked library (`.so` files). Source code: https://github.com/arthenica/ffmpeg-kit
  and https://ffmpeg.org. You may replace these libraries with your own build.
- **Fonts (OFL 1.1):** bundled unmodified, not sold on their own. Font names
  are kept as the authors released them.
- **Models** (Whisper, GGUF, ML Kit language packs) are not part of this
  repository; they are downloaded by the user and remain under their own
  licenses.
- Gharpuz Translator is not affiliated with or endorsed by any of the projects above.
