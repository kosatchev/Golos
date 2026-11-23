[English](RELEASING.md)

# Публикация на GitHub

Workflow [Release](../.github/workflows/release.yml) получает исходники
по тегу или [каталогу](../scripts/release-history.json), выполняет unit-тесты
и Lint до восстановления ключа, затем собирает и проверяет подписанные APK.
Опубликованные релизы не перезаписываются.

Нужны секреты Actions `GOLOS_RELEASE_KEYSTORE_BASE64`,
`GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS`,
`GOLOS_RELEASE_KEY_PASSWORD`. Используется существующий PKCS12 Golos;
отпечаток сертификата закреплён в workflow и контроллере.
Временные файлы подписи удаляются после сборки.
Локальная подпись настраивается init-скриптом: см. [сборку](BUILDING_RU.md).

Запуск: **Actions → Release → Run workflow** с полным тегом или отправка тега.
Комплект содержит APK, mappings, отчёты подписи и Lint, исходники,
build provenance и SHA256SUMS. Артефакты хранятся 30 дней,
отчёты — 14 дней. Alpha/beta/RC — предварительные выпуски.

В этой промежуточной версии сохраняется исторический baseline старых
замечаний Lint; он публикуется вместе с отчётами. Новые ошибки не скрываются.
