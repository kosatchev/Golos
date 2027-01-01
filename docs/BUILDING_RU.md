[English](BUILDING.md)

# Сборка Golos

Текущая версия исходников — **3.1.0**, Android versionCode **959**. Источником версии остаётся Gradle. Релизный комплект находится в `artifacts/3.1.0/`: по одному универсальному APK на модель; debug-сборки отдельные и только ARM64.

## Требования

- Linux, JDK 21 (Gradle), JVM target 17 (приложение), Python 3.11+.
- Android SDK 37.1, NDK 28.2.13676358 и CMake 3.22.1.
- Wrapper Gradle 9.9.3; AGP 9.5.3. Версии закреплены в [каталоге](../gradle/libs.versions.toml).

Задайте `ANDROID_HOME` или `sdk.dir` в игнорируемом `local.properties`.
Из корня репозитория запускайте `./gradlew`; системный Gradle не требуется.
При первой сборке загружаются веса выбранной модели. Для TinyASR также нужны
исходные веса до квантования и закреплённая версия исходников на Rust.

## Модели и debug

Для моделей `gigaam`, `parakeet` и `tinyasr` доступны сборки `debug` и `release`.
Например:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleParakeetDebug
```

Выбранный вариант подготавливает свою модель перед объединением assets.
Скрипты загрузки проверяют размер и SHA-256; их можно вызвать отдельно:

```sh
python3 tools/fetch-gigaam-model.py
python3 tools/fetch-parakeet-model.py
```

Debug APK лежат в `app/build/outputs/apk/<flavor>/debug/`, только ARM64, с прежним
Android-ID `com.dimowner.audiorecorder.debug`. Каждый APK включает только
выбранную модель распознавания речи.

## TinyASR Medium

В обычной сборке `tinyasr` используются веса INT8 и детектор речи Silero VAD.
Распознавание работает на CPU. В настройках расшифровки доступны «Автоматически»
(по умолчанию), «Русский» и «Английский». По первому фрагменту с речью TinyLID
выбирает один язык для всей записи. В общем файле весов `en-ru-uk.tzf` три
языка, но Golos использует только русский и английский.

При первом запуске распознавания веса и Silero VAD занимают ещё 66,8 МБ
дополнительно к APK. В автоматическом режиме TinyLID (4,4 МБ без сжатия)
читается прямо из APK. В тестовый APK входят русская и английская
[записи FLEURS](../third_party/transcribe.cpp/samples/README.md) для проверки
выбора языка, тишины, меток слов и повторного использования модели.
CMake собирает движок
на Rust и мост JNI для выбранных ABI. На ARMv7 требуется NEON. Варианты GigaAM
и Parakeet сохраняют движок GGUF и собираются отдельно без Rust и NumPy.

В Linux x86_64 используйте Python 3.11 или 3.12 с NumPy 1.26.4 и Rust 1.99.1.
Если установлен rustup, выполните команды из корня репозитория.

```sh
python3 -m venv .cache/tinyasr-venv
. .cache/tinyasr-venv/bin/activate
python3 -m pip install numpy==1.26.4
export RUSTUP_TOOLCHAIN=1.99.1
rustup toolchain install "$RUSTUP_TOOLCHAIN" --profile minimal --target aarch64-linux-android,armv7-linux-androideabi,i686-linux-android,x86_64-linux-android
python3 tools/release_ci.py debug --variant tinyasr
```

Для одной отладочной сборки достаточно цели `aarch64-linux-android`.
После настройки подписи соберите релиз командой
`python3 tools/release_ci.py release --variant tinyasr`. Для экспорта через
Gradle доступны `:app:exportTinyasrDebug` и `:app:exportTinyasrRelease`.
Оставьте `tinyAsrPrototype` незаданным. Для каждого типа сборки используется
обычный идентификатор Golos.

## Прототип TinyASR

Три отладочные сборки ARM64 используют общий движок TinyASR и словарь en-ru-uk.
Все три работают без сети на CPU. Выбраны русский язык, ширина поиска 4 и
пауза 500 мс в начале. Размеры обозначают разную точность хранения весов.
Архитектура и число параметров одинаковы.

| Вариант | Веса распознавания речи | Android ID | Установленные веса с детектором речи |
| --- | --- | --- | ---: |
| Small (S) | Пакет Telegram INT4 с частью слоёв в INT8 | `com.dimowner.audiorecorder.tinyasr.debug` | 40,5 МБ |
| Medium (M) | INT8 с масштабом для каждой строки | `com.dimowner.audiorecorder.tinyasr.medium.debug` | 66,8 МБ |
| Large (L) | FP32 | `com.dimowner.audiorecorder.tinyasr.large.debug` | 255,3 МБ |

Все три приложения устанавливаются рядом и ведут отдельные библиотеки. Small
обновляет исходный прототип при совпадении отладочной подписи. При первом
распознавании каждый вариант устанавливает свои веса дополнительно к APK.
Обычные варианты Golos сохраняют прежние ID.

Нужны Linux x86_64 и доступные через `PATH` Rust и Cargo. Проверено с Rust 1.99.1.
Для Medium также нужен NumPy для Python 3. Проверено с версией 1.26.4.
При использовании rustup выполните команды из корня репозитория.

```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
rustup target add aarch64-linux-android
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PtinyAsrPrototype=true :app:exportDebug
```

Готовые APK находятся в `artifacts/tinyasr/debug/3.1.0/`. Для одного размера
замените `:app:exportDebug` на `:app:exportTinyasrSmallDebug`,
`:app:exportTinyasrMediumDebug` или `:app:exportTinyasrLargeDebug`.

[Скрипт подготовки](../tools/tinyasr/prepare.py) закрепляет версии
[движка TinyASR](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)
и [моделей Telegram](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239).
При первой сборке нужен доступ к сети. Скрипт проверяет SHA-256 исходников, весов
и детектора речи и сохраняет их в `.cache/native/tinyasr/`. APK содержит
лицензии Apache 2.0 для TinyASR и MIT для Silero VAD.
[Экспортёр TZF3](../tools/tinyasr/export_model.py) создаёт Medium и Large
из оригинальных весов распознавателя Telegram в FP32. Вспомогательный модуль
определения конца реплики взят из отдельного файла с восстановленными весами.
Более высокая точность весов сама по себе не гарантирует меньше ошибок в тексте.

Для первой установки Small укажите в `SERIAL` серийный номер устройства ARM64 из ADB.
Отдельный тестовый APK использует открытую запись русской речи и тишину. Он проверяет
метки слов на границе фрагментов, отмену, работу очереди, сохранение документа
с метками и повторное распознавание A–B. Временные записи тест удаляет сам.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PtinyAsrPrototype=true :app:assembleTinyasrSmallDebugAndroidTest
adb -s "$SERIAL" install -t artifacts/tinyasr/debug/3.1.0/golos-3.1.0-tinyasr-small-debug-arm64.apk
adb -s "$SERIAL" install -t app/build/outputs/apk/androidTest/tinyasrSmall/debug/app-tinyasr-small-debug-androidTest.apk
adb -s "$SERIAL" shell am instrument -w -e class com.dimowner.audiorecorder.v2.transcription.TinyAsrSmokeTest com.dimowner.audiorecorder.tinyasr.debug.test/androidx.test.runner.AndroidJUnitRunner
```

### TinyASR на 344 русских записях

Для каждой из 344 разных фраз русского тестового набора
[Google FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0)
взяли первое прочтение. Всего 67 минут 12 секунд аудио и 6 811 слов в эталоне.
На Huawei P30 Pro (Android 10, питание по USB) запускали нативный движок
с весами из каждого отладочного APK в четыре потока CPU. Записи разделили на
три блока по 100, 100 и 144 файла. Каждый вариант один раз запускали первым,
один раз вторым и один раз третьим.

| Вариант | Ошибок в словах (WER) | Общее время | Пик RSS | Отладочный APK |
| --- | ---: | ---: | ---: | ---: |
| Small | 439 (6,45%) | 140,40 с | 113,0 МиБ | 74,5 МБ |
| Medium | 425 (6,24%) | 120,76 с | 141,7 МиБ | 99,9 МБ |
| Large | 430 (6,31%) | 291,50 с | 323,0 МиБ | 275,9 МБ |

Время учитывает одну загрузку весов на блок. Импорт аудио, интерфейс
и сохранение в Golos исключены. Для RSS взяли наибольший пик из трёх запусков.
Medium был быстрее всех в каждом блоке. На последних 144 записях Medium потратил
47,69 с, Small — 63,58 с. При повторе в обратном порядке разрыв сократился.
Medium потратил 47,77 с, Small — 50,28 с. Каждый из вариантов в точности
воспроизвёл свой текст и временные метки.

Для всех пар вариантов 95%-е интервалы
разницы WER включают ноль (парный бутстрэп по фразам, 10 000 повторов).
На Linux x86_64 по всем 775 записям тех же фраз WER составил 5,87% у Small,
6,04% у Medium и 5,95% у Large. Выборки пересекаются.

### Первый тест INT4

Скрипт ниже сравнивает Small, GigaAM и Parakeet на первых 100 записях.
Для повторения теста на CPU установите NumPy, Ninja и curl.
Понадобится около 1,2 ГБ свободного места на телефоне. Скрипт создаёт отдельную
папку внутри `/data/local/tmp/` и удаляет свои файлы при завершении.

```sh
python3 tools/fetch-gigaam-model.py
python3 tools/fetch-parakeet-model.py
bash tools/tinyasr/benchmark.sh "$SERIAL"
```

Скрипт берёт первые 100 разных фраз из русского тестового набора
[Google FLEURS](https://huggingface.co/datasets/google/fleurs) (CC BY 4.0)
и приводит звук к моно PCM16 с частотой 16 кГц. Каждый движок использует четыре
потока CPU. Для TinyASR заданы `ru`, ширина поиска 4 и 500 мс тишины в начале.
При подсчёте ошибок в словах (WER) игнорируются регистр, пунктуация и различие
между «ё» и «е». Скрипт печатает путь к папке с журналами. Укажите его в `RUN`
и повторите расчёт командой `python3 tools/tinyasr/compare.py "$RUN/fixtures" --results "$RUN"/*.jsonl`.
Время и пиковая память процесса (RSS) учитывают работу движка. Замер исключает
интерфейс и импорт звука в приложение.

На Huawei P30 Pro (Android 10) проверены 100 записей общей длиной 19 минут
15 секунд. В эталонном тексте 1 975 слов. Телефон получал питание по USB.

| Движок на CPU | Ошибок в словах (WER) | Время на все записи | Пик RSS |
| --- | ---: | ---: | ---: |
| TinyASR Small | 114 (5,77%) | 37,31 с | 122,3 МиБ |
| GigaAM | 83 (4,20%) | 496,39 с | 314,6 МиБ |
| Parakeet | 91 (4,61%) | 717,52 с | 1 203,2 МиБ |

Повторный запуск TinyASR занял 37,23 с и дал те же текст и временные метки.
В выборке короткие фразы, прочитанные вслух. Ещё предстоит измерить расход
заряда, проверить разговоры в шуме и сверить метки слов с ручной разметкой.

## Подпись релиза

Храните PKCS12 и файл настроек вне репозитория в защищённом каталоге. Скопируйте [пустой шаблон](../config/release.properties.example) туда и заполните локально. `storeFile` может быть абсолютным; относительный путь считается от корня проекта. Пример подключения (путь замените своим):

```sh
export GOLOS_RELEASE_PROPERTIES="/absolute/private/directory/release.properties"
```

Также поддерживается `-PreleaseSigningProperties=/absolute/private/directory/release.properties`. Параметр Gradle имеет приоритет перед `GOLOS_RELEASE_PROPERTIES`; без обоих используется игнорируемый `.signing/release.properties`. Значения `GOLOS_RELEASE_STORE_FILE`, `GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` и `GOLOS_RELEASE_KEY_PASSWORD` имеют приоритет над соответствующими полями файла. Пароли передавайте через защищённое окружение, не через аргументы команд.

Используйте существующий ключ Golos. Сохранение package ID само по себе не обеспечивает совместимость обновления: нужна прежняя подпись. Не добавляйте ключ, пароли или их Base64 в Git.

## Три универсальных релизных APK

По умолчанию из текущих исходников собираются три APK. Каждый поддерживает
`arm64-v8a`, `armeabi-v7a`, `x86_64` и `x86`. Для GigaAM и Parakeet на ARM64
также доступен Vulkan. На компьютере с ограниченной памятью используйте контроллер.

```sh
python3 tools/release_ci.py release
```

Эта команда использует те же ограниченные по памяти Gradle-вызовы, что и GitHub:
компиляция, release Lint, R8 и сборка выполняются последовательно для каждой модели.
Каждый APK проверяется до следующей сборки. Готовый комплект находится в
`artifacts/<version>/`; отчёты — в `artifacts/reports/<version>/<model>/`.
Отдельные APK собираются задачами `:app:assembleGigaamRelease`,
`:app:assembleParakeetRelease` и `:app:assembleTinyasrRelease`. Общий инструмент экспортирует фактический элемент
`output-metadata.json`, а не случайные старые APK.
Для исторического checkout задайте `GOLOS_SOURCE_DIRECTORY`; контроллер экспортирует
комплект в свой корневой `artifacts/`. `GOLOS_ARTIFACTS_DIR` позволяет явно выбрать
другой корень результатов. `GOLOS_GRADLE_OFFLINE=1` допустим при полном локальном кеше.


У текущих flavors отдельные variant-каталоги. Исторические сборки могут повторно использовать один каталог, поэтому контроллер сразу сохраняет каждый APK и mapping. Не применяйте ARM64-only настройки debug к релизу. Release ID: `com.dimowner.audiorecorder`. Версия и код берутся из публичных `app.*` в `gradle.properties`.

## Проверки перед публикацией

Для каждого APK проверьте `apksigner verify --verbose --print-certs`, ID/версию, четыре ABI, выбранную модель и её хеш по fetch-скрипту. В APK должны быть `assets/licenses/manifest.json`, `assets/licenses/THIRD_PARTY_NOTICES.txt` и уведомления модели. Отпечаток сертификата Golos (SHA-256):

```text
cb541223dd0cc27fe623123f04afaa599a894cdfc860ca3849407479c3ba032a
```

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:testGigaamDebugUnitTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:lintGigaamDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:connectedGigaamDebugAndroidTest
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle jacocoTestReport
```

Проверки на устройстве требуют устройства или эмулятора. Используйте только свои тестовые данные, не удаляйте пользовательские записи. Локальная debug-сборка не проверяет всю release-матрицу. [GitHub Actions](RELEASING_RU.md) запускает unit-тесты и Lint перед использованием ключа; проверки на устройствах выполняются отдельно.

Для хоста с ограниченной памятью:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle --init-script gradle/bounded-tests.gradle --max-workers=1 :app:testGigaamDebugUnitTest
```

Контроллер хранит временные файлы Gradle и resolved-инвентари лицензий в своём
`.cache/build/sources/<checkout>/`, а временные файлы тестов — в
`.cache/tests/<checkout>/`. У каждого checkout отдельный каталог, поэтому сборка
исторического тега не создаёт неотслеживаемые кеши среди его исходников.
При прямом вызове Gradle параметр `-Dgolos.test.tmpdir=/путь/на/диске` задаёт
внешний каталог тестов для bounded-профиля; по умолчанию он использует
`.cache/tests/robolectric-tmp` в текущем проекте.

## Нативные проверки на хосте

Нужны CMake, Ninja и GCC/Clang в `PATH`, а также подготовленная модель Parakeet:

```sh
cmake -S tools/native-check -B .cache/native/parakeet-host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build .cache/native/parakeet-host --target transcribe-cli recorder-native-check --parallel 1
.cache/native/parakeet-host/bin/recorder-native-check app/src/parakeet/assets/models/parakeet-ultra-Q8_0.gguf third_party/transcribe.cpp/samples/jfk.wav third_party/transcribe.cpp/samples/fleurs-ru.wav
```

Это проверка CPU на хосте, она не заменяет проверку GPU и всех Android ABI.

## Учёт лицензий

Версии компонентов Compose задаёт BOM в `gradle/libs.versions.toml`.
Блок `constraints` в `app/build.gradle.kts` задаёт минимальные версии
транзитивных зависимостей AndroidX и Guava. После обновления зависимостей
сверьте граф Gradle с `licenses/manifest.json` командами ниже.

Gradle запускает `tools/lib/runtime_licenses.py` для каждого варианта. В APK
список зависимостей находится в `assets/licenses/manifest.json`, лицензии
приложения и библиотек Maven — в `assets/licenses/THIRD_PARTY_NOTICES.txt`.
У одинаковых текстов перечислены все пути к источникам. Сборки GigaAM и
Parakeet содержат `assets/models/NATIVE_LICENSES.txt` и уведомления выбранной
модели. В TinyASR они находятся в `assets/licenses/tinyasr*.txt`. Контроллер
проверяет эти файлы перед экспортом.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle --init-script gradle/license-inventory.gradle golosLicenseInventory
python3 tools/verify-licenses.py --resolved .cache/licenses/inventory.json
```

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
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleGigaamDebug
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

## Прямые команды Gradle

Сборка использует Kotlin DSL. Публичные версия, Android-ID и SDK задаются в
`gradle.properties` (`app.*`); версии плагинов и зависимостей — в
`gradle/libs.versions.toml`. Настройки Android, подпись, flavors и небольшой блок
задач экспорта/метаданных остаются в `app/build.gradle.kts`. Это обычные файлы
для ручной правки; внешний шаблон или общий build-плагин для сборки не нужен.

При прямом запуске wrapper подключайте те же профили репозиториев и lint:

```sh
. tools/env.sh  # необязательно: существующая среда dev-tools владельца
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleRelease
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportRelease
```

| Задача | Результат |
| --- | --- |
| `:app:build` | Все варианты и стандартные проверки Gradle |
| `:app:assembleDebug` / `:app:assembleRelease` | Все APK этого типа в `app/build/outputs/apk/` |
| `:app:assemble<Flavor>Debug` / `:app:assemble<Flavor>Release` | Один flavor и тип сборки |
| `:app:exportDebug` / `:app:exportRelease` | Собрать и скопировать все APK этого типа в корневой `artifacts/` |
| `:app:export<Flavor>Debug` / `:app:export<Flavor>Release` | Собрать и скопировать один вариант |
| `:app:writeBuildInfo` | `app/build/reports/build-info.json` без компиляции APK |
| `:app:tasks --all` | Список действующих задач |

`assemble` — быстрая команда получения APK; `build` также запускает связанные
проверки. `export` зависит от сборки: отдельный запуск `assemble` перед ним не
нужен. Gradle повторно использует неизменившиеся результаты; для обычной сборки
не запускайте `clean`. Обычный подписанный release требует существующую внешнюю конфигурацию подписи.
Gradle экспортирует APK и используемые R8 mappings; контроллер добавляет
исходники, публичные подписи, `build.json` и `SHA256SUMS`. Debug экспортируется в
`artifacts/debug/<version>/`, изолированный пакет `.qa` — в `artifacts/qa/<version>/`,
release — в `artifacts/<version>/`. `-Papp.artifactsDir=/absolute/path` выбирает
другой корень экспорта, не перемещая промежуточные файлы Gradle.

`writeBuildInfo` записывает реальные Android-ID, версию, SDK, задачи вариантов,
пути APK и mappings. Контроллер читает JSON вместо разбора Kotlin DSL. Публичные
входы `app.*` также позволяют CI выбрать установленный SDK до запуска Gradle.
Секретных параметров подписи в этих файлах нет.

### Все варианты или один

Для Golos доступны `gigaam`, `parakeet` и `tinyasr`. Примеры команд приведены ниже.

```sh
# Все debug-варианты / один debug-вариант
python3 tools/release_ci.py debug --variant all
python3 tools/release_ci.py debug --variant parakeet
# Все release-варианты / один release-вариант
python3 tools/release_ci.py release --variant all
python3 tools/release_ci.py release --variant gigaam
# Прямой Gradle: те же init-профили, что выше
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportParakeetDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportGigaamRelease
```

Подготавливается только выбранная модель. Release остаётся универсальным
(четыре ABI), debug — ARM64. Команда контроллера `release` не публикует релиз.
`checks` запускает unit/debug lint/проверку лицензий; release-сборка также запускает
release lint. Автоматический CI push/PR выбирает `gigaam` для экономии времени;
в ручном CI можно выбрать `all`.

По умолчанию используется `--variant all`. Имя flavor или полное имя варианта
Gradle выбирает один вариант; для соответствующих проверок используется его
debug/release-пара. Неизвестное имя останавливает сборку, а не включает все
варианты. Неполный комплект сохраняется в `artifacts/<version>-<selection>/`
(такой же суффикс используется внутри `debug/` и `qa/`) и не заменяет полный.
Метаданные перечисляют выбранный набор. Исторические теги без `writeBuildInfo`
сохраняют прежний договор контроллера и используют `--variant all`.

В ручных формах CI и Release на GitHub есть такой же вход `variant`. Push тега
выбирает `all`; `publish=false` собирает проверенный комплект без публикации.
Тесты приложения и телефона запускаются отдельно; получение APK не означает
запуск телефонных тестов. На маломощном хосте контроллер по-прежнему разделяет
компиляцию, lint, R8 и упаковку по Gradle-процессам с ограничением памяти.

В Golos 3.1.0 сохранена схема Room 10 из версии 3.0.0. Обновление с RC1 применяет миграции 8→9→10: добавляются поисковый индекс расшифровок, задания распознавания фрагментов и ревизии привязки, а записи, документы, закладки и журналы монтажа сохраняются. Бинарники со схемой 9 и ниже не откроют обновлённую базу; перед проверкой старого бинарника нужна независимая резервная копия.

## Редакция F-Droid

`-Pfdroid=true -PunsignedRelease=true` выбирает только `parakeetRelease` с
`app.fdroidApplicationId` (`io.github.kosatchev.golos`). Namespace исходников
сохраняется. Статический ярлык записи и FileProvider используют выбранный ID.
F-Droid подписывает неподписанный APK своим ключом; параметры ключа разработчика
не загружаются, в том числе при подключённом CI init-script подписи.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -Pfdroid=true -PunsignedRelease=true :app:assembleParakeetRelease
```

Результат: `app/build/outputs/apk/parakeet/release/app-parakeet-release-unsigned.apk`.
На маломощном хосте разделяйте компиляцию, R8 и assemble с одинаковыми флагами.
Один `-PunsignedRelease=true` сохраняет обычные Android-ID и набор моделей.
Без этих флагов по умолчанию собираются три подписанных APK.
Для установки неподписанный APK требуется подписать. См.
[рецепт F-Droid и инструкции подачи](../tools/fdroid/README_RU.md).

В режиме F-Droid `exportRelease` пишет в `artifacts/fdroid/<version>/` с пометкой `fdroid-unsigned` в имени. Прочие неподписанные экспорты используют `artifacts/unsigned/<version>/`, сохраняя комплект подписанного выпуска отдельно. `-Papp.artifactsDir` явно переопределяет корень экспорта.
