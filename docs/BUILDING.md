[Русский](BUILDING_RU.md)

# Building Golos

The current source version is **3.0.0**, Android versionCode **958**. Gradle remains the version authority. Release output is `artifacts/3.0.0/` with one universal APK per model; debug builds remain separate and ARM64 only.

## Requirements

- Linux, JDK 21 (Gradle), JVM target 17 (app), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 and CMake 3.22.1.
- Gradle 9.9.3 wrapper; AGP 9.5.3. Versions are pinned in the [catalog](../gradle/libs.versions.toml).

Set `ANDROID_HOME` or `sdk.dir` in ignored `local.properties`.
Run `./gradlew` from the repository root; system Gradle is unnecessary.
The first build downloads model weights from the network, about 1 GB combined.

## Models and debug

The `gigaam` and `parakeet` product flavors combine with `debug` and `release`.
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
existing `com.dimowner.audiorecorder.debug` application ID. Both model sources
remain in the repository; each APK packages only its flavor's model.

## Release signing

Keep the PKCS12 and settings file outside the checkout in a protected directory. Copy the [empty template](../config/release.properties.example) there and fill it locally. `storeFile` may be absolute; relative paths resolve from the repository root. Select your private file explicitly:

```sh
export GOLOS_RELEASE_PROPERTIES="/absolute/private/directory/release.properties"
```

Alternatively use `-PreleaseSigningProperties=/absolute/private/directory/release.properties`. The Gradle property takes precedence over `GOLOS_RELEASE_PROPERTIES`; otherwise ignored `.signing/release.properties` is the fallback. `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` and `GOLOS_RELEASE_KEY_PASSWORD` override the corresponding file fields. Supply passwords through a protected environment, not command arguments.

Use the existing Golos key. Preserving the package ID alone does not ensure update compatibility: the signing lineage must match. Never add keys, passwords or their Base64 encoding to Git.

## Two universal release APKs

By default a release includes both APKs with four ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`. ARM64 also includes the Vulkan runtime. On a memory-constrained host, compile, run R8 and assemble sequentially in separate JVMs:

```sh
python3 tools/release_ci.py release
```

This command uses the same bounded Gradle invocations as GitHub: compilation,
release lint, R8 and assembly run sequentially for both models. Each APK is
verified before the next build. The ready bundle is `artifacts/<version>/`;
reports are `artifacts/reports/<version>/<model>/`.
Individual APKs use `:app:assembleGigaamRelease` and `:app:assembleParakeetRelease`.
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

Gradle runs `tools/lib/runtime_licenses.py` for each variant. The APK contains the
runtime inventory in `assets/licenses/manifest.json` and the application and Maven
notices in `assets/licenses/THIRD_PARTY_NOTICES.txt`. Identical texts share a
single copy with all source paths listed. GigaAM and Parakeet include
`assets/models/NATIVE_LICENSES.txt` and their own model notices. The controller checks these files before export.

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

Golos has `gigaam` and `parakeet` flavors. For example:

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

Golos 3.0.0 uses Room schema 10. Updating from RC1 applies migrations 8→9→10: the transcript search index, fragment-recognition jobs and alignment revisions are added while retaining records, documents, bookmarks and edit journals. Binaries using schema 9 or below cannot reopen the upgraded database; keep an independent backup before testing an older binary.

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
Without either flag, the normal signed two-model release contract applies.
Unsigned APKs require signing before installation. See the
[F-Droid recipe and submission instructions](../tools/fdroid/README.md).

F-Droid `exportRelease` writes `artifacts/fdroid/<version>/` with a `fdroid-unsigned` filename marker. Other unsigned exports use `artifacts/unsigned/<version>/`, keeping the signed release bundle separate. `-Papp.artifactsDir` explicitly overrides the export root.
