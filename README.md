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
- Transcribe audio offline with the GigaAM or Parakeet model bundled in the chosen APK. Read timed text and follow the current word during playback.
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

Sizes above describe model weights, not total APK sizes. The model is selected at build time; there is no in-app selector. Both APKs install the same app and replace each other. Universal release APKs include `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86`.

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

Possible next steps, roughly ordered from smaller to larger work. Priorities may change; no release dates are set.

1. Optional pause controls: sensitivity, minimum pause length and retained silence, if listening feedback shows a need.
2. Speech volume leveling: dynamic gain to reduce differences between quiet and loud passages.
3. Pauses in the transcript: visible pause markers that can be selected, previewed and removed.
4. Noise reduction with a preview before applying it.
5. Offline semantic search: find transcript passages by meaning.
6. Offline speaker separation: prototype detection of different speakers before choosing models and designing transcript labels.

## Build

Use JDK 21, Android SDK 37.1, NDK 28.2.13676358, CMake 3.22.1 and Python 3.11+. Use the checked-in wrapper and set `ANDROID_HOME`.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
```

Use `:app:assembleParakeetDebug` for Parakeet or `:app:assembleDebug` for both. Gradle prepares only the requested model variants. The shared `exportDebug` / `exportRelease` tasks copy ready APKs to root `artifacts/`; flavored export tasks select one variant.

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
