[English](README.md)

# Golos для F-Droid

Для основного каталога F-Droid подготовлена **только редакция Parakeet** с
Android-ID `io.github.kosatchev.golos`. Это отдельная идентичность форка
Audio Recorder: редакция устанавливается рядом с обычными APK Golos с GitHub.
Закрытая библиотека у неё отдельная; автоматического переноса между установками
нет. Namespace исходников и атрибуция upstream сохраняются.

F-Droid собирает неподписанный APK и подписывает его своим ключом. Ключ
разработчика передавать не нужно. Обычные выпуски Golos сохраняют прежние ID и ключ.

## Исходники и сборка без ключа

- [Рецепт](metadata/io.github.kosatchev.golos.yml): публичный `v3.0.0`, SHA
  `6b21984c8076c9a73cccba964392f47118d5ff5a`, versionCode 958.
- JDK 21, Gradle 9.9.3, AGP 9.5.3, SDK 37.1, build-tools 36.0.0,
  NDK 28.2.13676358 и CMake 3.22.1. Native-библиотеки собираются из сохранённых
  исходников; release включает все четыре поддерживаемые ABI.
- Новые исходники поддерживают `-Pfdroid=true -PunsignedRelease=true`: только
  Parakeet release, отдельный ID и соответствующий статический ярлык записи.
  Режим без подписи не загружает параметры ключа из файла и окружения.
- Существующий тег 3.0.0 выпущен до этих флагов. Рецепт переопределяет публичный
  `app.applicationId`, исправляет статический ярлык, отключает дополнительную
  проверку подписи и метаданные зависимостей AGP. Назначения подписи удаляет
  F-Droid. После выбора нового тега с флагами удалите три совместимые правки
  `build.gradle.kts` и переопределение `app.applicationId` из рецепта.
- Правка settings отключает автоматическую загрузку JDK через Foojay.
  Одноразовая VM F-Droid явно устанавливает Debian OpenJDK 21. Команды `sudo`
  из рецепта нельзя запускать на общем рабочем хосте.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -Pfdroid=true -PunsignedRelease=true :app:assembleParakeetRelease
```

Неподписанный результат: `app/build/outputs/apk/parakeet/release/app-parakeet-release-unsigned.apk`.
Установленные инструменты и ограничения памяти описаны в
[инструкции сборки](../../docs/BUILDING_RU.md). Подготовка не обновляет общие инструменты.

## Зависимости, модель и изображения

Приложение распространяется по Apache-2.0 с атрибуцией Audio Recorder /
Dmytro Ponomarenko. [Реестр лицензий](../../licenses/manifest.json) сохраняет
Maven-координаты, лицензии, ссылки на исходники и хеши уведомлений. Области
сборки и тестов отделены от runtime. См. [уведомления](../../THIRD_PARTY_NOTICES.md).

CPU-движок и ARM64 Vulkan собираются из закреплённых исходников
`third_party/transcribe.cpp`, ggml, Vulkan и SPIR-V. Происхождение и локальные
изменения сохранены; готовые JNI-библиотеки из сканирования не исключаются.

Parakeet Ultra Q8_0 — встроенные данные модели, а не исполняемый файл. Prebuild
загружает публичную закреплённую ревизию и проверяет размер и SHA-256 до
сканирования исходников. Gradle использует проверенный файл. Во время работы
модель не скачивается; основной manifest не запрашивает доступ в Интернет.

| Вход | Происхождение |
| --- | --- |
| Модель | [handy-computer/parakeet-ultra-gguf](https://huggingface.co/handy-computer/parakeet-ultra-gguf/tree/a1539be1b849ea7463b88343e5277b373d0c4ea9) |
| Ревизия | `a1539be1b849ea7463b88343e5277b373d0c4ea9` |
| Файл | `parakeet-ultra-Q8_0.gguf`, 740363168 байт |
| SHA-256 | `007a59761e9258779f189df396b50d12b83bb5b79e66df4b955c230d2f2a0a59` |
| Лицензия | CC BY 4.0; полный текст и атрибуция включены в assets APK |
| Исходная модель | [Moondream Parakeet Ultra](https://huggingface.co/moondream/Parakeet-Ultra), на основе NVIDIA Parakeet TDT 0.6B v3 |
| Преобразование и движок | [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp), upstream `cfa237c2551a4b2d3a56ff8fe5461e3c67c51772` |

Для модели не нужны `scanignore` и `scandelete`. Соответствие модели и её
исходников действующим требованиям окончательно оценивают сопровождающие.

Карточки: `fastlane/metadata/android/{en-US,ru-RU}/`. Иконка — PNG-экспорт
`docs/images/golos.svg`; скриншоты — неизменённые утверждённые `player.png`,
`library.png`, `editor.png`. Они показывают английский UI и записи LibriVox;
атрибуция включена в оба описания.

## Перенос в fdroiddata и проверка

Создайте fork и локальную копию [fdroiddata](https://gitlab.com/fdroid/fdroiddata).
Команды предполагают соседний каталог `../fdroiddata`.

Закреплённый старый тег не содержит полного комплекта изображений, а его тексты
описывают взаимозаменяемые APK GitHub. Для этой ревизии скопируйте подготовленные
карточки EN/RU в fdroiddata:

```sh
cp tools/fdroid/metadata/io.github.kosatchev.golos.yml ../fdroiddata/metadata/
for locale in en-US ru-RU; do
    source_dir="fastlane/metadata/android/$locale"
    target_dir="../fdroiddata/metadata/io.github.kosatchev.golos/$locale"
    mkdir -p "$target_dir/images"
    cp "$source_dir/title.txt" "$source_dir/short_description.txt" "$source_dir/full_description.txt" "$target_dir/"
    cp -a "$source_dir/changelogs" "$target_dir/"
    cp "$source_dir/images/icon.png" "$target_dir/images/"
    cp -a "$source_dir/images/phoneScreenshots" "$target_dir/images/"
done
```

После выбора нового публичного тега с этими карточками используйте автоматическое
чтение Fastlane из исходников и удалите внешние копии локалей, чтобы они не
перекрывали новые тексты. Игнорируемые локальные изображения и старые карточки
upstream в заявку не включайте.

```sh
cd ../fdroiddata
fdroid lint --format io.github.kosatchev.golos
fdroid checkupdates --allow-dirty io.github.kosatchev.golos
fdroid build --server --test --scan-binary io.github.kosatchev.golos:958
```

Для `--server` нужна настроенная одноразовая VM F-Droid. Локальная Gradle-сборка
не проверяет установку Debian/toolchain в ней. Без сервера команда `fdroid
build --test --scan-binary ...` может проверить правильно настроенную локальную
копию. Раздел `sudo` предназначен для VM, а не для установки среды на рабочем хосте.

Подайте проверенный рецепт через merge request в fdroiddata по
[инструкции](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/)
и [правилам включения](https://f-droid.org/en/docs/Inclusion_Policy/).
Сопровождающие проверяют отдельную идентичность форка, лицензии, доступность
исходников и возможность сборки. Обычно требуется не менее шести месяцев
активной публичной разработки. Правила предусматривают исключения.
Даты Git сами по себе срок не доказывают.

Подготовка или push репозитория не подают приложение и не запускают официальную
сборку F-Droid. GitHub CI/Release сохраняют свой процесс сборки и подписи.
