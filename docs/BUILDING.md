[Русский](BUILDING_RU.md)

# Building Golos

The current source version is **3.1.0**, Android versionCode **959**. Gradle remains the version authority. Release output is `artifacts/3.1.0/` with one universal APK per model; debug builds remain separate and ARM64 only.

## Requirements

- Linux, JDK 21 (Gradle), JVM target 17 (app), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 and CMake 3.22.1.
- Gradle 9.9.3 wrapper; AGP 9.5.3. Versions are pinned in the [catalog](../gradle/libs.versions.toml).

Set `ANDROID_HOME` or `sdk.dir` in ignored `local.properties`.
Run `./gradlew` from the repository root; system Gradle is unnecessary.
The first build downloads the selected weights. TinyASR also downloads the
original checkpoint and the pinned Rust source before building offline.

## Models and debug

The `gigaam`, `parakeet` and `tinyasr` product flavors combine with `debug` and `release`.
For example:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleParakeetDebug
```

The requested variant prepares its model before merging assets. Download scripts
verify size and SHA-256; they can also be invoked explicitly:

```sh
python3 tools/fetch-gigaam-model.py
python3 tools/fetch-parakeet-model.py
```

Debug APKs are in `app/build/outputs/apk/<flavor>/debug/`, ARM64 only, with the
existing `com.dimowner.audiorecorder.debug` application ID. Each APK packages
only its flavor's speech model.

## TinyASR Medium

The regular `tinyasr` flavor uses the INT8 export and Silero VAD on CPU.
The transcription settings offer Automatic (default), Russian and English.
TinyLID selects one language for the recording from the first speech window.
Golos limits both detection and decoding to Russian and English even though
the upstream weights share the filename `en-ru-uk.tzf`.

The ASR model and Silero VAD take 66.8 MB in addition to the APK after first use.
TinyLID (4.4 MB uncompressed) loads directly from the APK in automatic mode.
The test APK includes English and Russian [FLEURS samples](../third_party/transcribe.cpp/samples/README.md)
to check language selection, silence, timestamps and model reuse.
CMake builds the Rust runtime and JNI bridge for the selected
ABIs. ARMv7 requires NEON. GigaAM and Parakeet keep their GGUF engine and
can be built independently without Rust or NumPy.

On Linux x86_64 use Python 3.11 or 3.12 with NumPy 1.26.4 and Rust 1.99.1.
For example, run these commands from the repository root with rustup installed.

```sh
python3 -m venv .cache/tinyasr-venv
. .cache/tinyasr-venv/bin/activate
python3 -m pip install numpy==1.26.4
export RUSTUP_TOOLCHAIN=1.99.1
rustup toolchain install "$RUSTUP_TOOLCHAIN" --profile minimal --target aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android
python3 tools/release_ci.py debug --variant tinyasr
```

For debug alone, only the `aarch64-linux-android` target is required.
Use `python3 tools/release_ci.py release --variant tinyasr` with release
signing configured. The Gradle export tasks are `:app:exportTinyasrDebug`
and `:app:exportTinyasrRelease`. Leave `tinyAsrPrototype` unset for both.
This flavor shares the normal Golos installation ID for each build type.

## TinyASR prototype

The three ARM64 debug builds use the same TinyASR engine and en-ru-uk vocabulary.
All three run offline on CPU with Russian selected, beam width 4 and 500 ms
of leading silence. The sizes refer to weight precision. The architecture
and parameter count stay the same.

| Variant | ASR weights | Android application ID | Installed weights including VAD |
| --- | --- | --- | ---: |
| Small (S) | Telegram INT4 pack with some INT8 layers | `com.dimowner.audiorecorder.tinyasr.debug` | 40.5 MB |
| Medium (M) | Per-row INT8 | `com.dimowner.audiorecorder.tinyasr.medium.debug` | 66.8 MB |
| Large (L) | FP32 | `com.dimowner.audiorecorder.tinyasr.large.debug` | 255.3 MB |

These are separate installations with independent libraries. Small updates the
original prototype when signed with the same debug key. Each app installs its own
weights at first recognition, in addition to the APK. The regular builds are unchanged.

Use Linux x86_64 with Rust and Cargo on `PATH` (tested with Rust 1.99.1).
Medium also requires NumPy for Python 3 (tested with 1.26.4). With rustup, run
the following from the repository root.

```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
rustup target add aarch64-linux-android
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PtinyAsrPrototype=true :app:exportDebug
```

The APKs are in `artifacts/tinyasr/debug/3.1.0/`. To build one size,
replace `:app:exportDebug` with `:app:exportTinyasrSmallDebug`,
`:app:exportTinyasrMediumDebug` or `:app:exportTinyasrLargeDebug`.

[The preparation script](../tools/tinyasr/prepare.py) pins the
[TinyASR runtime](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)
and [Telegram model files](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239).
The first build needs network access. SHA-256 checks cover the source, weights
and voice activity detector. Files are cached under `.cache/native/tinyasr/`.
The APK includes Apache 2.0 notices for TinyASR and the MIT license for Silero VAD.
The [TZF3 exporter](../tools/tinyasr/export_model.py) generates Medium and Large
from Telegram's original FP32 ASR checkpoint. The optional end-of-turn head comes
from the separate dequantized checkpoint. Higher precision alone does not establish
better transcription accuracy.

For a fresh Small installation, set `SERIAL` to the chosen ARM64 device's ADB serial.
The separate test APK uses one public Russian clip and silence. It checks word
times across windows, cancellation, queue processing, saving a timed document
and rerunning recognition for an A–B fragment. It removes its temporary records.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PtinyAsrPrototype=true :app:assembleTinyasrSmallDebugAndroidTest
adb -s "$SERIAL" install -t artifacts/tinyasr/debug/3.1.0/golos-3.1.0-tinyasr-small-debug-arm64.apk
adb -s "$SERIAL" install -t app/build/outputs/apk/androidTest/tinyasrSmall/debug/app-tinyasr-small-debug-androidTest.apk
adb -s "$SERIAL" shell am instrument -w -e class com.dimowner.audiorecorder.v2.transcription.TinyAsrSmokeTest com.dimowner.audiorecorder.tinyasr.debug.test/androidx.test.runner.AndroidJUnitRunner
```

### TinyASR on 344 Russian clips

We took the first reading of each of the 344 distinct sentences in the Russian
[Google FLEURS](https://huggingface.co/datasets/google/fleurs) test split
(CC BY 4.0). The clips totalled 67 min 12 s and 6,811 reference words.
On a Huawei P30 Pro (Android 10, USB power), the native engine ran with the
weights from each debug APK and four CPU threads. The three batches contained
100, 100 and 144 clips. Each variant ran once in each position.

| Variant | Word errors (WER) | Total time | Peak RSS | Debug APK |
| --- | ---: | ---: | ---: | ---: |
| Small | 439 (6.45%) | 140.40 s | 113.0 MiB | 74.5 MB |
| Medium | 425 (6.24%) | 120.76 s | 141.7 MiB | 99.9 MB |
| Large | 430 (6.31%) | 291.50 s | 323.0 MiB | 275.9 MB |

Time includes one model load per batch and excludes audio import, the UI and
storage in Golos. RSS is the highest peak across the three native processes.
Medium finished first in each batch. On the final 144 clips it took 47.69 s
compared with 63.58 s for Small. Repeating those two runs in reverse order
gave 47.77 s and 50.28 s respectively. The gap varied, while both variants
reproduced their own text and timestamps exactly.

The paired 95% bootstrap intervals for
all three WER differences included zero (10,000 resamples by sentence).
On Linux x86_64, all 775 recordings of those same sentences gave WERs of
5.87% for Small, 6.04% for Medium and 5.95% for Large. The samples overlap.

### Original INT4 benchmark

The script below compares Small, GigaAM and Parakeet on the first 100 clips.
To reproduce the CPU comparison, install NumPy, Ninja and curl, then
run the commands below. Allow about 1.2 GB of free phone storage. The script
runs in a new directory under `/data/local/tmp/` and removes its files on exit.

```sh
python3 tools/fetch-gigaam-model.py
python3 tools/fetch-parakeet-model.py
bash tools/tinyasr/benchmark.sh "$SERIAL"
```

The script uses the first 100 distinct Russian test sentences in
[Google FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0),
converted to mono 16 kHz PCM16. Each process uses four CPU threads. TinyASR
uses `ru`, beam width 4 and 500 ms of leading silence. WER ignores case and
punctuation and treats ё as е. Logs, word errors, elapsed seconds and peak
RSS are stored in the printed results directory. To recalculate scores, set `RUN`
to this directory and run `python3 tools/tinyasr/compare.py "$RUN/fixtures" --results "$RUN"/*.jsonl`.
These timings exclude the app UI and audio import.

On a Huawei P30 Pro (Android 10), the 100 clips contained 19 min 15 s of
speech recordings and 1,975 reference words. The device was powered over USB.

| CPU engine | Word errors (WER) | Batch time | Peak RSS |
| --- | ---: | ---: | ---: |
| TinyASR Small | 114 (5.77%) | 37.31 s | 122.3 MiB |
| GigaAM | 83 (4.20%) | 496.39 s | 314.6 MiB |
| Parakeet | 91 (4.61%) | 717.52 s | 1,203.2 MiB |

A second TinyASR run took 37.23 s and produced identical text and timestamps.
This sample covers short read sentences. Battery use, noisy conversations
and timestamp accuracy against manually marked words remain open.

## Release signing

Keep the PKCS12 and settings file outside the checkout in a protected directory. Copy the [empty template](../config/release.properties.example) there and fill it locally. `storeFile` may be absolute; relative paths resolve from the repository root. Select your private file explicitly:

```sh
export GOLOS_RELEASE_PROPERTIES="/absolute/private/directory/release.properties"
```

Alternatively use `-PreleaseSigningProperties=/absolute/private/directory/release.properties`. The Gradle property takes precedence over `GOLOS_RELEASE_PROPERTIES`; otherwise ignored `.signing/release.properties` is the fallback. `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` and `GOLOS_RELEASE_KEY_PASSWORD` override the corresponding file fields. Supply passwords through a protected environment, not command arguments.

Use the existing Golos key. Preserving the package ID alone does not ensure update compatibility: the signing lineage must match. Never add keys, passwords or their Base64 encoding to Git.

## Three universal release APKs

The default release from current sources includes all three APKs. Each supports
`arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86`. GigaAM and Parakeet include
the ARM64 Vulkan runtime. On memory-constrained hosts use the bounded controller.

```sh
python3 tools/release_ci.py release
```

This command uses the same bounded Gradle invocations as GitHub: compilation,
release lint, R8 and assembly run sequentially for each model. Each APK is
verified before the next build. The ready bundle is `artifacts/<version>/`;
reports are `artifacts/reports/<version>/<model>/`.
Individual APKs use `:app:assembleGigaamRelease`, `:app:assembleParakeetRelease` and `:app:assembleTinyasrRelease`.
The shared tool exports the actual `output-metadata.json` entry rather than
collecting arbitrary old APKs.
For a historical checkout, set `GOLOS_SOURCE_DIRECTORY`; the controller exports
to its own root `artifacts/`. `GOLOS_ARTIFACTS_DIR` explicitly selects a different
output root. `GOLOS_GRADLE_OFFLINE=1` is available when the local cache is complete.


Current flavors have separate variant directories. Historical source builds may reuse a directory, so the controller preserves each APK and mapping immediately. Do not apply debug ARM64-only settings to releases. Release ID: `com.dimowner.audiorecorder`. Version and code come from public `app.*` inputs in `gradle.properties`.

## Checks before publishing

For each APK, check `apksigner verify --verbose --print-certs`, app/version, all four ABIs, the selected model and its hash from the fetch script. Include `assets/licenses/manifest.json`, `assets/licenses/THIRD_PARTY_NOTICES.txt` and model notices. Golos certificate SHA-256:

```text
cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a
```

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:testGigaamDebugUnitTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:lintGigaamDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:connectedGigaamDebugAndroidTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle jacocoTestReport
```

Device checks require a device or emulator. Use owned test data and preserve user recordings. A debug build does not verify the full release matrix. [GitHub Actions](RELEASING.md) runs unit tests and lint before using the key; device checks remain separate.

For a memory-constrained host:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle --init-script gradle/bounded-tests.gradle --max-workers=1 :app:testGigaamDebugUnitTest
```

The controller keeps Gradle temporary files and resolved license inventories under
its own `.cache/build/sources/<checkout>/`, and test temporary files under
`.cache/tests/<checkout>/`. Each source checkout has a separate directory, so
building a historical tag does not create untracked caches in its sources.
For direct Gradle invocations, `-Dgolos.test.tmpdir=/path/on/disk` selects an
external test directory for the bounded profile; its default remains
`.cache/tests/robolectric-tmp` in the current project.

## Native host checks

Requires CMake, Ninja and GCC/Clang on `PATH`, plus the prepared Parakeet model:

```sh
cmake -S tools/native-check -B .cache/native/parakeet-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build .cache/native/parakeet-host --target transcribe-cli recorder-native-check --parallel 1
.cache/native/parakeet-host/bin/recorder-native-check app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf third_party/transcribe.cpp/samples/jfk.wav third_party/transcribe.cpp/samples/fleurs-ru.wav
```

This checks the host CPU path, not GPU support or all Android ABIs.

## License inventory

The Compose BOM in `gradle/libs.versions.toml` selects the Compose versions.
The `constraints` block in `app/build.gradle.kts` sets minimum versions for
transitive AndroidX and Guava modules. After a dependency update, compare the
resolved graph with `licenses/manifest.json` using the commands below.

Gradle runs `tools/lib/runtime_licenses.py` for each variant. The APK contains the
runtime inventory in `assets/licenses/manifest.json` and the application and Maven
notices in `assets/licenses/THIRD_PARTY_NOTICES.txt`. Identical texts share a
single copy with all source paths listed. GigaAM and Parakeet include
`assets/models/NATIVE_LICENSES.txt` and their own model notices. TinyASR includes
`assets/licenses/tinyasr*.txt`. The controller checks these files before export.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle --init-script gradle/license-inventory.gradle golosLicenseInventory
python3 tools/verify-licenses.py --resolved .cache/licenses/inventory.json
```

[Repository layout](PROJECT.md)

## Dependency repositories

Local build tools and GitHub Actions load the same checked-in
`tools/gradle/repositories.init.gradle` from the controller repository. It routes
Maven Central repositories (plugins, buildscript and application dependencies)
and Robolectric runtime downloads to
`https://maven-central.storage-download.googleapis.com/maven2`. Google Maven,
the Gradle Plugin Portal and project-specific repositories retain their own URLs.
Signing and memory profiles do not configure repository addresses.

For a direct Gradle invocation, pass the same profile explicitly:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
```

`-PandroidMavenCentralUrl=https://your-mirror.example/maven2` explicitly selects
a different HTTPS endpoint for both Gradle and Robolectric. Historical source
checkouts use the current controller's profile; the source snapshot is unchanged.
Gradle `--offline` requires cached Gradle dependencies; Robolectric's separate
runtime downloader also needs its dependencies available before running tests.

## Lint policy

`tools/gradle/lint-policy.init.gradle` is loaded by both local and CI build tools
from the current controller, including builds of historical sources.
`GradleDependency`, `NewerVersionAvailable` and `AndroidGradlePluginVersion` remain visible as informational
dependency-update notices and do not fail the build. Dependency versions stay
pinned. Other lint severities and the project's error policy are preserved.
This profile is separate from repository routing, signing and resource limits.

## Direct Gradle commands

The build uses Kotlin DSL. Public version, application ID and SDK inputs are in
`gradle.properties` (`app.*`); plugin/dependency versions are in
`gradle/libs.versions.toml`. Android behavior, signing, flavors and the small
export/metadata task block remain in `app/build.gradle.kts`. Edit these normal
files directly; no shared build plugin or external template is needed to build.

Use the same repository/lint profiles for direct wrapper commands:

```sh
. tools/env.sh  # optional: the owner's existing dev-tools installation
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleRelease
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportRelease
```

| Task | Result |
| --- | --- |
| `:app:build` | All variants and their normal Gradle verification tasks |
| `:app:assembleDebug` / `:app:assembleRelease` | All APK variants of that build type in `app/build/outputs/apk/` |
| `:app:assemble<Flavor>Debug` / `:app:assemble<Flavor>Release` | One flavor and build type |
| `:app:exportDebug` / `:app:exportRelease` | Build and copy all APKs of that type into root `artifacts/` |
| `:app:export<Flavor>Debug` / `:app:export<Flavor>Release` | Build and copy one variant |
| `:app:writeBuildInfo` | `app/build/reports/build-info.json`, without compiling APKs |
| `:app:tasks --all` | List the actual tasks |

`assemble` is the quick APK command; `build` also runs the attached checks.
`export` depends on assembly, so a separate `assemble` command is unnecessary.
Gradle reuses unchanged outputs; do not run `clean` for ordinary repeated builds.
Normal signed release tasks require the existing external signing configuration. Gradle exports
APKs and any R8 mappings, while the controller adds sources, public signatures,
`build.json` and `SHA256SUMS`. Debug exports go to
`artifacts/debug/<version>/`; an isolated `.qa` package uses `artifacts/qa/<version>/`.
Release exports go to `artifacts/<version>/`. `-Papp.artifactsDir=/absolute/path`
selects another export root without moving Gradle's intermediate files.

`writeBuildInfo` records actual application/version/SDK values and variant task,
APK and mapping paths. The controller consumes this JSON instead of parsing
Kotlin DSL. The small public `app.*` inputs also let CI select an installed SDK
before Gradle starts. Neither file contains signing credentials.

### All variants or one

Golos has `gigaam`, `parakeet` and `tinyasr` flavors. Example commands follow.

```sh
# All debug variants / one debug variant
python3 tools/release_ci.py debug --variant all
python3 tools/release_ci.py debug --variant parakeet
# All release variants / one release variant
python3 tools/release_ci.py release --variant all
python3 tools/release_ci.py release --variant gigaam
# Direct Gradle: keep the same init profiles as above
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportParakeetDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportGigaamRelease
```

Only the selected model is prepared. Release APKs are universal (four ABIs);
debug APKs remain ARM64. Controller `release` does not publish. Use `checks`
for unit/debug lint/license checks; release builds also run release lint.
Automatic push/PR CI selects `gigaam` to save time; manual CI can select `all`.

`--variant all` is the default. A flavor or full Gradle variant name selects one
variant; its debug/release counterpart is used for the corresponding checks.
An unknown name fails rather than silently building everything. A subset bundle
uses `artifacts/<version>-<selection>/` (and the same suffix under `debug/` or
`qa/`), so it does not replace a complete bundle. The receipt names the selected
set. Historical tags without `writeBuildInfo` keep their original controller
contract and use `--variant all`.

GitHub's manual CI and Release forms expose the same `variant` input. Release tag
pushes select `all`; `publish=false` builds a verified bundle without publication.
Application/device tests are separate commands; building APKs does not run device
tests. Small-memory hosts can still use the documented controller to split
compilation, lint, R8 and packaging into bounded Gradle processes.

Golos 3.1.0 keeps Room schema 10 from 3.0.0. Updating from RC1 applies migrations 8→9→10: the transcript search index, fragment-recognition jobs and alignment revisions are added while retaining records, documents, bookmarks and edit journals. Binaries using schema 9 or below cannot reopen the upgraded database; keep an independent backup before testing an older binary.

## F-Droid edition

`-Pfdroid=true -PunsignedRelease=true` selects only `parakeetRelease` with
`app.fdroidApplicationId` (`io.github.kosatchev.golos`). The source namespace stays
unchanged. The static recording shortcut and FileProvider use the selected ID.
F-Droid signs this unsigned APK with its own key; developer credentials are not
loaded, including when the CI signing init script is present.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -Pfdroid=true -PunsignedRelease=true :app:assembleParakeetRelease
```

Output: `app/build/outputs/apk/parakeet/release/app-parakeet-release-unsigned.apk`.
Use separate compile, R8 and assemble invocations with the same flags on small
hosts. `-PunsignedRelease=true` alone retains ordinary application IDs and flavors.
Without either flag, the normal signed three-model release contract applies.
Unsigned APKs require signing before installation. See the
[F-Droid recipe and submission instructions](../tools/fdroid/README.md).

F-Droid `exportRelease` writes `artifacts/fdroid/<version>/` with a `fdroid-unsigned` filename marker. Other unsigned exports use `artifacts/unsigned/<version>/`, keeping the signed release bundle separate. `-Papp.artifactsDir` explicitly overrides the export root.
