# Third-party notices (Glint)

- **LibrePods** (https://github.com/librepods-org/librepods), GPL-3.0. Glint is a fork; see LICENSE.
- **Inter** font by Rasmus Andersson and the Inter Project Authors (https://github.com/rsms/inter),
  SIL Open Font License 1.1. Bundled as `android/app/src/main/res/font/inter_variable.ttf`; the full
  licence ships in the app as `res/raw/inter_font_license.txt`.
- Android libraries (Jetpack Compose, Kyant backdrop, Haze, and others) are listed in the app under
  Settings > Open source licenses.
- The AirPods pictures (`res/drawable-nodpi/airpods_pro_2*.png`) and 3D clips (`res/raw/connected.mp4`,
  `res/raw-night/connected.mp4`, `res/raw/island.mp4`) are the ones LibrePods ships, kept as they are
  (the buds picture is only scaled down to 1024 px). The still frames next to them
  (`connected_poster.webp`, `island_poster.png`) are single frames taken from those clips.
- The Glint icon and the replacements for Apple's SF Symbols (`presentation/glint/GlintSymbols.kt`) are
  original work for this project (GPL-3.0).
- **Microsoft ONNX Runtime** (`com.microsoft.onnxruntime:onnxruntime-android`), MIT License. Bundled for
  ARM64 (`arm64-v8a`) on-device speech inference inside the isolated `:asr` process.
- **Cohere Transcribe 2.0 Nano** (`CohereLabs/cohere-transcribe-2.0-nano`) and **Whisperian ONNX**
  quantized mobile bundle (`whisperian/cohere-transcribe-2.0-nano-onnx`), Apache License 2.0. Downloaded
  on demand into app-private storage only when the user enables offline local dictation; not bundled inside the APK.
- "AirPods" is a trademark of Apple Inc.; Glint is not affiliated with Apple or with LibrePods.
