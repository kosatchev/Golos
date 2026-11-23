[English](BUILDING.md)

# Сборка Golos

## Требования

- Linux, JDK 21 (Gradle), JVM target 17 (приложение), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 и CMake 3.22.1.
- Wrapper Gradle 9.7.1; AGP 9.4.0. Версии закреплены в [каталоге](../gradle/libs.versions.toml).

Задайте `ANDROID_HOME` или `sdk.dir` в игнорируемом `local.properties`.
Из корня репозитория запускайте `./gradlew`; системный Gradle не требуется.
Модели при первой сборке загружаются из сети; вместе их веса занимают около 1 ГБ.

## Модели и debug

```sh
./gradlew :app:assembleDebugConfigDebug -PspeechModel=gigaam
./gradlew :app:assembleDebugConfigDebug -PspeechModel=parakeet
```

`preBuild` запускает оба скрипта загрузки независимо от выбора модели. Скрипты проверяют размер и SHA-256. В APK попадает только выбранная модель. Их можно подготовить заранее:

```sh
python3 scripts/fetch-gigaam-model.py
python3 scripts/fetch-parakeet-model.py
```

Debug APK: `app/build/outputs/apk/debugConfig/debug/`, только ARM64, идентификатор `com.dimowner.audiorecorder.debug`. Исходники обеих моделей остаются в репозитории.

## Подпись релиза

В этой версии Gradle не читает `.signing/release.properties` сам. Для подписанной локальной сборки задайте четыре переменные `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS`, `GOLOS_RELEASE_KEY_PASSWORD` в защищённом окружении. Добавляйте ко **всем** приведённым ниже release-командам `CI_SIGNED_BUILD=true` и `--init-script scripts/release-signing.init.gradle`. Без init-скрипта release APK не подписан. GitHub Actions делает это автоматически.

Используйте существующий ключ Golos. Сохранение package ID само по себе не обеспечивает совместимость обновления: нужна прежняя подпись. Не добавляйте ключ, пароли или их Base64 в Git.

## Два универсальных release APK

Релиз включает оба APK с четырьмя ABI: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`. ARM64 также содержит Vulkan runtime. На хосте с ограниченной памятью компилируйте, запускайте R8 и собирайте последовательно в отдельных JVM:

```bash
set -e
mkdir -p app/build/outputs/releases
for model in gigaam parakeet; do
  CI_SIGNED_BUILD=true ./gradlew --init-script scripts/release-signing.init.gradle --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:compileReleaseConfigReleaseKotlin :app:compileReleaseConfigReleaseJavaWithJavac
  CI_SIGNED_BUILD=true ./gradlew --init-script scripts/release-signing.init.gradle --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:minifyReleaseConfigReleaseWithR8
  CI_SIGNED_BUILD=true ./gradlew --init-script scripts/release-signing.init.gradle --no-daemon --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1280m -XX:NewRatio=4 -XX:ActiveProcessorCount=1 -XX:+UseSerialGC' -Pkotlin.compiler.execution.strategy=in-process -PspeechModel="$model" :app:assembleReleaseConfigRelease
  cp app/build/outputs/apk/releaseConfig/release/*.apk "app/build/outputs/releases/golos-${model}-release-universal.apk"
  cp app/build/outputs/mapping/releaseConfigRelease/mapping.txt "app/build/outputs/releases/golos-${model}-release-universal-mapping.txt"
done
```

Следующая модель может очистить variant-каталоги; сохраняйте APK и mapping сразу. Не применяйте ARM64-only настройки debug к релизу. Release ID: `com.dimowner.audiorecorder`. Версия и код берутся из `app/build.gradle.kts`.

## Проверки перед публикацией

Для каждого APK проверьте `apksigner verify --verbose --print-certs`, ID/версию, четыре ABI, выбранную модель и её хеш по fetch-скрипту. В APK должны быть `assets/licenses/manifest.json`, `assets/licenses/THIRD_PARTY_NOTICES.txt` и уведомления модели. Отпечаток сертификата Golos (SHA-256):

```text
cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a
```

```sh
./gradlew :app:testDebugConfigDebugUnitTest
./gradlew :app:lintDebugConfigDebug
./gradlew :app:connectedDebugConfigDebugAndroidTest
./gradlew jacocoTestReport
```

Проверки на устройстве требуют устройства или эмулятора. Используйте только свои тестовые данные, не удаляйте пользовательские записи. Локальная debug-сборка не проверяет всю release-матрицу. [GitHub Actions](RELEASING_RU.md) запускает unit-тесты и Lint перед использованием ключа; проверки на устройствах выполняются отдельно.

## Нативные проверки на хосте

Нужны CMake, Ninja и GCC/Clang в `PATH`, а также подготовленная модель Parakeet:

```sh
cmake -S scripts/native-check -B .toolchains/parakeet-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build .toolchains/parakeet-host --target transcribe-cli recorder-native-check --parallel 1
.toolchains/parakeet-host/bin/recorder-native-check app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf third_party/transcribe.cpp/samples/jfk.wav third_party/transcribe.cpp/samples/fleurs-ru.wav
```

Это проверка CPU на хосте, она не заменяет проверку GPU и всех Android ABI.

[Структура репозитория](PROJECT_RU.md)
