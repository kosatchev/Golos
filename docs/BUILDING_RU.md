[English](BUILDING.md)

# Сборка Golos

## Требования

- Linux, JDK 21 (Gradle), JVM target 17 (приложение), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 и CMake 3.22.1.
- Wrapper Gradle 9.9.3; AGP 9.5.3. Версии закреплены в [каталоге](../gradle/libs.versions.toml).

Задайте `ANDROID_HOME` или `sdk.dir` в игнорируемом `local.properties`.
Из корня репозитория запускайте `./gradlew`; системный Gradle не требуется.
Модели при первой сборке загружаются из сети; вместе их веса занимают около 1 ГБ.

## Модели и debug

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebugConfigDebug -PspeechModel=gigaam
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebugConfigDebug -PspeechModel=parakeet
```

`preBuild` запускает оба скрипта загрузки независимо от выбора модели. Скрипты проверяют размер и SHA-256. В APK попадает только выбранная модель. Их можно подготовить заранее:

```sh
python3 tools/fetch-gigaam-model.py
python3 tools/fetch-parakeet-model.py
```

Debug APK: `app/build/outputs/apk/debugConfig/debug/`, только ARM64, идентификатор `com.dimowner.audiorecorder.debug`. Исходники обеих моделей остаются в репозитории.

## Подпись релиза

Храните PKCS12 и файл настроек вне репозитория в защищённом каталоге. Скопируйте [пустой шаблон](../config/release.properties.example) туда и заполните локально. `storeFile` может быть абсолютным; относительный путь считается от корня проекта. Пример подключения (путь замените своим):

```sh
export GOLOS_RELEASE_PROPERTIES="/absolute/private/directory/release.properties"
```

Также поддерживается `-PreleaseSigningProperties=/absolute/private/directory/release.properties`. Параметр Gradle имеет приоритет перед `GOLOS_RELEASE_PROPERTIES`; без обоих используется игнорируемый `.signing/release.properties`. Значения `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` и `GOLOS_RELEASE_KEY_PASSWORD` имеют приоритет над соответствующими полями файла. Пароли передавайте через защищённое окружение, не через аргументы команд.

Используйте существующий ключ Golos. Сохранение package ID само по себе не обеспечивает совместимость обновления: нужна прежняя подпись. Не добавляйте ключ, пароли или их Base64 в Git.

## Два универсальных release APK

Релиз включает оба APK с четырьмя ABI: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`. ARM64 также содержит Vulkan runtime. На хосте с ограниченной памятью компилируйте, запускайте R8 и собирайте последовательно в отдельных JVM:

```sh
python3 tools/release_ci.py release
```

Эта команда использует те же ограниченные по памяти Gradle-вызовы, что и GitHub:
компиляция, release Lint, R8 и сборка выполняются последовательно для обеих моделей.
Каждый APK проверяется до следующей сборки. Готовый комплект находится в
`artifacts/<version>/`; отчёты — в `artifacts/reports/<version>/<model>/`.
Отдельные APK по-прежнему собираются задачей `:app:assembleReleaseConfigRelease`
с `-PspeechModel=gigaam` или `-PspeechModel=parakeet`; общий инструмент
экспортирует результаты по `output-metadata.json`, не выбирая случайные старые APK.
Для исторического checkout задайте `GOLOS_SOURCE_DIRECTORY`; контроллер экспортирует
комплект в свой корневой `artifacts/`. `GOLOS_ARTIFACTS_DIR` позволяет явно выбрать
другой корень результатов. `GOLOS_GRADLE_OFFLINE=1` допустим при полном локальном кеше.


Следующая модель может очистить variant-каталоги; сохраняйте APK и mapping сразу. Не применяйте ARM64-only настройки debug к релизу. Release ID: `com.dimowner.audiorecorder`. Версия и код берутся из `app/build.gradle.kts`.

## Проверки перед публикацией

Для каждого APK проверьте `apksigner verify --verbose --print-certs`, ID/версию, четыре ABI, выбранную модель и её хеш по fetch-скрипту. В APK должны быть `assets/licenses/manifest.json`, `assets/licenses/THIRD_PARTY_NOTICES.txt` и уведомления модели. Отпечаток сертификата Golos (SHA-256):

```text
cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a
```

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:testDebugConfigDebugUnitTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:lintDebugConfigDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:connectedDebugConfigDebugAndroidTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle jacocoTestReport
```

Проверки на устройстве требуют устройства или эмулятора. Используйте только свои тестовые данные, не удаляйте пользовательские записи. Локальная debug-сборка не проверяет всю release-матрицу. [GitHub Actions](RELEASING_RU.md) запускает unit-тесты и Lint перед использованием ключа; проверки на устройствах выполняются отдельно.

Для хоста с ограниченной памятью:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle --init-script gradle/bounded-tests.gradle --max-workers=1 :app:testDebugConfigDebugUnitTest
```

## Нативные проверки на хосте

Нужны CMake, Ninja и GCC/Clang в `PATH`, а также подготовленная модель Parakeet:

```sh
cmake -S tools/native-check -B .cache/native/parakeet-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build .cache/native/parakeet-host --target transcribe-cli recorder-native-check --parallel 1
.cache/native/parakeet-host/bin/recorder-native-check app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf third_party/transcribe.cpp/samples/jfk.wav third_party/transcribe.cpp/samples/fleurs-ru.wav
```

Это проверка CPU на хосте, она не заменяет проверку GPU и всех Android ABI.

[Структура репозитория](PROJECT_RU.md)

## Репозитории зависимостей

Локальные инструменты сборки и GitHub Actions подключают один версионный
`tools/gradle/repositories.init.gradle` из репозитория контроллера. Он направляет
Maven Central (плагины, buildscript и зависимости приложения) и загрузчик
runtime-зависимостей Robolectric на
`https://maven-central.storage-download.googleapis.com/maven2`. Google Maven,
Gradle Plugin Portal и специальные репозитории проекта сохраняют свои адреса.
Профили подписи и памяти не задают адреса репозиториев.

Для прямого запуска Gradle явно подключите тот же профиль:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebugConfigDebug -PspeechModel=gigaam
```

`-PandroidMavenCentralUrl=https://your-mirror.example/maven2` явно выбирает другой
HTTPS-адрес одновременно для Gradle и Robolectric. Исторические checkout используют
профиль текущего контроллера; исходный снимок не изменяется. Gradle `--offline`
требует кеша зависимостей Gradle; отдельному загрузчику runtime Robolectric также
нужны подготовленные зависимости перед запуском тестов.

## Политика Lint

`tools/gradle/lint-policy.init.gradle` подключается локальными и серверными
инструментами из текущего контроллера, в том числе для исторических исходников.
`GradleDependency`, `NewerVersionAvailable` и `AndroidGradlePluginVersion` остаются видимыми информационными
уведомлениями об обновлениях зависимостей и не блокируют сборку. Версии остаются
закреплёнными. Остальные уровни Lint и политика ошибок проекта сохраняются.
Этот профиль отделён от репозиториев, подписи и ограничения ресурсов.
