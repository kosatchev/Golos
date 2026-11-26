[Русский](README_RU.md)

# Golos

Record, edit and transcribe audio on Android.

**Next beta · development sources** · Android 8.0 or later (API 26).

Golos is a fork of [Audio Recorder](https://github.com/Dimowner/AudioRecorder)
by Dmytro Ponomarenko.

## Features

- Record audio and browse a folder-based recording library.
- Play recordings with a waveform and playback controls.
- Trim and split recordings, preview edits, and import audio.
- Transcribe recordings on the device with GigaAM or Parakeet.
- Read timed transcripts, search text and follow playback.

The native runtime and model variants target the next beta. Published alpha APKs do not contain speech models.
| APK | Model | Model weights | Model license |
| --- | --- | --- | --- |
| `golos-gigaam-release-universal.apk` | GigaAM v3 E2E-RNN-T Q8_0, Russian | about 274 MB | MIT |
| `golos-parakeet-release-universal.apk` | Parakeet Ultra Q8_0, multilingual | about 740 MB | CC BY 4.0 |

Sizes above describe model weights, not total APK sizes. The model is selected at build time; there is no in-app selector. Both APKs install the same app and replace each other. Universal release APKs include `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86`.

## Limitations

- Recognition runs locally; building requires network access for dependencies and both models.
- The model is bundled in the APK. Speed and available memory depend on the device; transcripts can contain errors.
- System-audio capture depends on Android and the playback app allowing capture.
- Debug builds support ARM64 only.

## Build

Use JDK 21, Android SDK 37.1, NDK 28.2.13676358, CMake 3.22.1 and Python 3.11+. Use the checked-in wrapper and set `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebugConfigDebug -PspeechModel=gigaam
```

Use `-PspeechModel=parakeet` for Parakeet. Before building, Gradle downloads and verifies **both** models, then packages only the selected one.

[Build, signing and checks](docs/BUILDING.md) · [Publishing](docs/RELEASING.md).

## Feedback

Report bugs and suggestions in [Issues](https://github.com/kosatchev/Golos/issues). Include the version, model, Android version and reproduction steps; avoid attaching private recordings unnecessarily.

## License and authors

Copyright 2019 Dmytro Ponomarenko. Golos retains upstream attribution; the app is licensed under [Apache 2.0](LICENCE). Native components and models retain their own licenses. See [third-party notices and attribution](THIRD_PARTY_NOTICES.md).

[Changelog](CHANGELOG.md)
