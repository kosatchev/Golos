[Русский](README_RU.md)

<p align="center"><img src="docs/images/golos.svg" width="96" height="96" alt="Golos icon"></p>

# Golos

Record, edit and transcribe audio on Android.

**3.0.0** · Android 8.0 or later (API 26).

Golos is a fork of [Audio Recorder](https://github.com/Dimowner/AudioRecorder)
by Dmytro Ponomarenko.

## Screenshots

<p align="center">
  <img src="docs/images/player.png" width="250" alt="Recorder and audio player with transcript">
  <img src="docs/images/library.png" width="250" alt="Recording list with an expanded English transcript">
  <img src="docs/images/editor.png" width="250" alt="Audio editor with matching A–B waveform and transcript selections">
</p>

Sample recordings: [Aesop’s Fables, read by LibriVox volunteers](https://librivox.org/aesops-fables-volume-1-fables-1-25/).

## Features

- Record microphone or permitted system audio in M4A/AAC, WAV or 3GP, depending on the source; import files or receive audio shared from other apps.
- Play audio with a waveform, speed controls, repeat and a shaded A–B selection.
- Organize recordings in folders, add bookmarks and work with several selected files.
- Search recording names, descriptions and folders, or find words and phrases across transcripts. Previous/next arrows open the matching transcript and highlight the result.
- Play all recordings in a folder in the current filtered and sorted order. The mini-player shows the file counter; notification controls switch tracks. Opening the full player keeps the current file and position.
- Transcribe audio offline with the model bundled in your APK. Read timed text and follow the current word during playback.
- Trim, cut and split audio in the editor, preview changes and undo them before saving. Saving updates transcript timing and bookmarks.
- Skip pauses during playback, or shorten them in the editor within a selection or the whole recording. Timed transcript words are protected from pause cuts.
- Calculate a fixed automatic gain in the editor’s Level dialog.
- Recognize a selected A–B fragment again while preserving the surrounding transcript and audio. A ready timed transcript is required; words crossing the selection boundaries are included in full.
- Share an A–B audio fragment as M4A/AAC or share its transcript text from the player and editor menus. These actions are disabled without a suitable selection.
- Keep a custom recording-name template when switching between built-in formats. Optionally start recording when opening the app from its icon; this is off by default.
- Export audio and transcripts, and choose light, dark or dynamic colours.

## Installation and upgrade

Open [Releases](https://github.com/kosatchev/Golos/releases), choose the version and expand **Assets**. Preview versions are marked **Pre-release**. Install one of the two APKs:

| APK | Model | Model weights | Model license |
| --- | --- | --- | --- |
| `golos-3.0.0-gigaam-universal.apk` | GigaAM v3 E2E-RNN-T Q8_0, Russian | about 274 MB | MIT |
| `golos-3.0.0-parakeet-universal.apk` | Parakeet Ultra Q8_0, multilingual | about 740 MB | CC BY 4.0 |

The [current sources](docs/BUILDING.md#tinyasr-medium) also build
`golos-<version>-tinyasr-universal.apk` with TinyASR Medium (INT8) and TinyLID
(Apache 2.0) for Russian and English, plus Silero VAD (MIT). This option was
added after the 3.0.0 tag.

The table gives model sizes. The APK also includes the application. Each build
contains one speech recognition model. Installing a different model APK replaces
the current Golos app. Universal APKs support `arm64-v8a`, `armeabi-v7a`,
`x86_64` and `x86`.

Allow APK installation for the browser or file manager you use, then open the file. To update, install over your existing Golos installation: the application ID and signing lineage must match. This also applies when changing model APKs. Upstream Audio Recorder uses the same ID but may have a different signature. Export important recordings before switching builds; do not uninstall the app to bypass a signature error.

Legacy V1 screens and their SQLite migration were removed. This version does not import the old V1 database.

## Getting started

Start a recording and grant microphone access. For system audio, confirm Android’s screen/audio capture request each time. After stopping, play the recording or open its transcript and recognition actions.

The bottom bar opens the library on the left and the editor on the right. Settings is in the three-dot menu in both the player and editor. In the library, use the magnifying glass beside sorting to search, or the play button beside a folder to play all its recordings.

To share a fragment, set A–B in the player or select a range in the editor, then open the sharing actions in the three-dot menu. Editor changes stay in a draft until you save.

## Limitations

- Recognition runs locally; a first build needs network access for dependencies and the selected models.
- The model is bundled in the APK. Speed and available memory depend on the device; transcripts can contain errors.
- System-audio capture requires Android 10 or later and the playback app allowing capture.
- Debug builds support ARM64 only.

Golos 3.0.0 uses Room schema 10. Updating preserves the current library, transcripts and bookmarks; older builds using schema 9 or below cannot reopen the upgraded database.

## Roadmap

**[TinyASR Medium](docs/BUILDING.md#tinyasr-medium) is now the third build option
in the current sources.** It recognises Russian and English offline on CPU.
By default, Golos chooses one language from the first speech in a recording.
You can also select Russian or English in the transcription settings before
starting a job. The model and voice activity detector take 66.8 MB after
extraction. TinyLID runs directly from the APK. The regular
`tinyasr` APK replaces the other Golos variants of the same build type. The
existing 3.0.0 tag still offers GigaAM and Parakeet.

The [three ARM64 prototypes](docs/BUILDING.md#tinyasr-prototype) of
[Telegram’s TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) remain available. Small (INT4),
Medium (INT8) and Large (FP32) use the same model with different weight precision.
All three install side by side and recognise Russian offline. In our initial
test on 100 Russian FLEURS clips on a Huawei P30 Pro, the Small model ran faster
and used less memory than GigaAM. GigaAM made fewer word errors.
In a [comparison of all three TinyASR builds on 344 clips](docs/BUILDING.md#tinyasr-on-344-russian-clips),
Medium finished first and Small used the least memory. The word error rates
were too close to pick a clear winner. Next we’ll test long recordings and
noisy conversations.

Other ideas are listed roughly in order of effort. No release dates are set.

1. Add controls for sensitivity, minimum pause length and retained silence if listening tests show a need.
2. On first launch, show how to record or import audio, transcribe it and find a phrase.
3. Use dynamic gain to even out quiet and loud passages in speech.
4. Show pauses in the transcript so you can select, preview and remove them.
5. Support manual corrections to words, names and numbers while preserving word timing and bookmarks.
6. Reduce noise and preview the result before applying it.
7. Search all transcripts offline for passages that match the meaning of a query.
8. Test on-device speaker diarization for interviews. Show who spoke when, let the user rename speakers and jump from each turn to the audio.

## Build

Use JDK 21, Android SDK 37.1, NDK 28.2.13676358, CMake 3.22.1 and Python 3.11+. Use the checked-in wrapper and set `ANDROID_HOME`.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
```

Use `:app:assembleParakeetDebug` for Parakeet, `:app:assembleTinyasrDebug` for TinyASR Medium or `:app:assembleDebug` for all three. TinyASR requires [Rust and NumPy](docs/BUILDING.md#tinyasr-medium). The shared `exportDebug` and `exportRelease` tasks copy ready APKs to the root `artifacts/` directory. Flavored export tasks select one variant.

[Build, signing and checks](docs/BUILDING.md) · [Publishing](docs/RELEASING.md).

## Feedback

Report bugs and suggestions in [Issues](https://github.com/kosatchev/Golos/issues). Include the version, model, Android version and reproduction steps; avoid attaching private recordings unnecessarily.

## License and authors

Copyright 2019 Dmytro Ponomarenko. Golos retains upstream attribution; the app is licensed under [Apache 2.0](LICENCE). Native components and models retain their own licenses. See [third-party notices and attribution](THIRD_PARTY_NOTICES.md).

[Changelog](CHANGELOG.md) · [Release notes](docs/releases/3.0.0.md)

## F-Droid build profile

The source includes a [Parakeet-only F-Droid build recipe](tools/fdroid/README.md)
and English/Russian store metadata. This edition uses `io.github.kosatchev.golos`
and F-Droid signing, so it installs separately from the GitHub APKs; its library
is separate. The recipe does not mean that Golos has been accepted or published
in the F-Droid catalogue. Ordinary GitHub APK identities remain unchanged.
