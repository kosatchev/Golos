[Русский](BUILDING_RU.md)

# Building Golos

## Requirements

- Linux, JDK 21 (Gradle), JVM target 17 (app), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 and CMake 3.22.1.
- Gradle 9.9.3 wrapper; AGP 9.5.3. Versions are pinned in the [catalog](../gradle/libs.versions.toml).

Set `ANDROID_HOME` or `sdk.dir` in ignored `local.properties`.
Run `./gradlew` from the repository root; system Gradle is unnecessary.
The first build downloads model weights from the network, about 1 GB combined.

## Models and debug

```sh
./gradlew :app:assembleDebugConfigDebug -PspeechModel=gigaam
./gradlew :app:assembleDebugConfigDebug -PspeechModel=parakeet
```

`preBuild` invokes both download scripts regardless of model selection. They check size and SHA-256. Only the selected model is packaged. You can prepare them explicitly:

```sh
python3 scripts/fetch-gigaam-model.py
python3 scripts/fetch-parakeet-model.py
```

Debug APK: `app/build/outputs/apk/debugConfig/debug/`, ARM64 only, application ID `com.dimowner.audiorecorder.debug`. Both model sources remain in the repository.

## Release signing

Keep the PKCS12 and settings file outside the checkout in a protected directory. Copy the [empty template](../config/release.properties.example) there and fill it locally. `storeFile` may be absolute; relative paths resolve from the repository root. Select your private file explicitly:

```sh
export GOLOS_RELEASE_PROPERTIES="/absolute/private/directory/release.properties"
```

Alternatively use `-PreleaseSigningProperties=/absolute/private/directory/release.properties`. The Gradle property takes precedence over `GOLOS_RELEASE_PROPERTIES`; otherwise ignored `.signing/release.properties` is the fallback. `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` and `GOLOS_RELEASE_KEY_PASSWORD` override the corresponding file fields. Supply passwords through a protected environment, not command arguments.

Use the existing Golos key. Preserving the package ID alone does not ensure update compatibility: the signing lineage must match. Never add keys, passwords or their Base64 encoding to Git.

## Two universal release APKs

A release includes both APKs with four ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`. ARM64 also includes the Vulkan runtime. On a memory-constrained host, compile, run R8 and assemble sequentially in separate JVMs:

```bash
set -e
mkdir -p app/build/outputs/releases
for model in gigaam parakeet; do
  ./gradlew --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:compileReleaseConfigReleaseKotlin :app:compileReleaseConfigReleaseJavaWithJavac
  ./gradlew --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:minifyReleaseConfigReleaseWithR8
  ./gradlew --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:assembleReleaseConfigRelease
  cp app/build/outputs/apk/releaseConfig/release/*.apk "app/build/outputs/releases/golos-${model}-release-universal.apk"
  cp app/build/outputs/mapping/releaseConfigRelease/mapping.txt "app/build/outputs/releases/golos-${model}-release-universal-mapping.txt"
done
```

The next model build can clear variant directories; preserve each APK and mapping immediately. Do not apply debug ARM64-only settings to releases. Release ID: `com.dimowner.audiorecorder`. Version and code come from `app/build.gradle.kts`.

## Checks before publishing

For each APK, check `apksigner verify --verbose --print-certs`, app/version, all four ABIs, the selected model and its hash from the fetch script. Include `assets/licenses/manifest.json`, `assets/licenses/THIRD_PARTY_NOTICES.txt` and model notices. Golos certificate SHA-256:

```text
cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a
```

```sh
./gradlew :app:testDebugConfigDebugUnitTest
./gradlew :app:lintDebugConfigDebug
./gradlew :app:connectedDebugConfigDebugAndroidTest
./gradlew jacocoTestReport
```

Device checks require a device or emulator. Use owned test data and preserve user recordings. A debug build does not verify the full release matrix. [GitHub Actions](RELEASING.md) runs unit tests and lint before using the key; device checks remain separate.

For a memory-constrained host:

```sh
./gradlew --init-script gradle/bounded-tests.gradle --max-workers=1 :app:testDebugConfigDebugUnitTest
```

## Native host checks

Requires CMake, Ninja and GCC/Clang on `PATH`, plus the prepared Parakeet model:

```sh
cmake -S scripts/native-check -B .toolchains/parakeet-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build .toolchains/parakeet-host --target transcribe-cli recorder-native-check --parallel 1
.toolchains/parakeet-host/bin/recorder-native-check app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf third_party/transcribe.cpp/samples/jfk.wav third_party/transcribe.cpp/samples/fleurs-ru.wav
```

This checks the host CPU path, not GPU support or all Android ABIs.

[Repository layout](PROJECT.md)
