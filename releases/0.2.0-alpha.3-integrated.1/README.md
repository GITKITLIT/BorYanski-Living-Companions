# Borya 0.2.0-alpha.3-integrated.1 (объединённая контрольная сборка ID + Cloud First)

[Скачать JAR](boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar) · [SHA-256](boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar.sha256)

Объединённая контрольная сборка в ветке `integration/night-id-cloud`, совмещающая:
- постоянные модовые ID (`feature/night-companion-id` @ `08b4da37077fc79b6ee7f6844e7f6e3bb16267e7`, `0.2.0-alpha.3-id.1`);
- Cloud First + диагностику + атомарные денежные лимиты (`origin/feature/night-cloud-api` @ `763fecaeff264ac5c0a6c6b85583c1425cdb9af4`, `0.2.0-alpha.3-cloud.5`).

## Что входит

1. **Единые модовые ID без UUID (`Botya1`, `Мурка2`, `Борянский хан3`)**: детерминированная миграция v1 → v2, единый счётчик мира, списание удалённых ID (`retired`), защита от невидимых Unicode/bidi-подмен, команды `/boryan` и автодополнение Brigadier с кавычками для кириллицы/пробелов, непрозрачные Base62-токены подтверждений.
2. **Cloud First + единая идентификация**: экран `F8` (`BoryaApiScreen`), «Голос Бори» (`Имя · Botya1`), PTT `V` (индикатор и окно предпросмотра с `modId`), субтитры и индикатор ожидания `<Имя · Botya1>`, диагностика без UUID, раздельные согласия STT/LLM/TTS, опциональный SSH Unix-сокет, счётчики «Лимиты → Расход» и денежные резервы `µ$/вызов` и `µ$/месяц`.

## Запуск и проверка

1. Используйте Minecraft Java 1.21.1, Java 21, Fabric Loader 0.20.1, Fabric API 0.116.15+1.21.1 и собственную локальную копию `mcfriend-1.0.0.jar` (оригинальный JAR и секреты в релиз не включены).
2. Установите одинаковый `boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar` на клиент и сервер.
3. Документация: [COMMANDS.md](../../COMMANDS.md) · [COMMAND_GUI_MATRIX.CLOUD.md](../../COMMAND_GUI_MATRIX.CLOUD.md) · [COMPANION_ID_CONTRACT.md](../../docs/COMPANION_ID_CONTRACT.md) · [HANDOFF.INTEGRATION.md](../../HANDOFF.INTEGRATION.md) · [INTEGRATION_REPORT.md](../../INTEGRATION_REPORT.md).

## Метаданные и проверки

- **Ветка**: `integration/night-id-cloud`
- **Снимок объединения**: merge `80ee045` (`08b4da3` + `763feca`), аудит и интеграционные тесты `5a12014`
- **Размер JAR**: `741501` байт
- **SHA-256**: `95fcd8ca0610fc99c69a0ad450400260a93350c22a7ac85fec264da5b2d00ee6`
- **Автотесты (`--rerun-tasks`)**: `:companion-core:test` **78 / 78**, `:companion-fabric:test` **50 passed / 52 total** (`2 skipped` на Windows для POSIX-прав `BoryaCloudAdminSocketTest`), `:tooling-smoke:test` **1 / 1**; `:companion-fabric:compileClientJava` и `:companion-fabric:remapJar` **PASS**.
- **Ограничение**: интерактивная приёмка в окне Minecraft 1.21.1 (экранный клик по `F8`/`M`/`K`/`G`, физический микрофон, платные внешние ключи API и LAN/SSH на целевом стенде) не выполнялась в headless-среде (`BLOCKED`) и вынесена в [NEXT_PROMPT.INTEGRATION.md](../../NEXT_PROMPT.INTEGRATION.md).
