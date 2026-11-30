# NIGHT_REPORT.ID — Отчёт по задачам `COMPANION-ID` и `ID-VERIFICATION`

**Дата**: 2026-11-30  
**Ветка**: `feature/night-companion-id`  
**Базовая ветка и SHA**: `codex/b14-stt-ptt` (`30d131508ff1cc4ba969105fcb5715edd5851125`)  
**Проверочная версия релиза**: `0.2.0-alpha.3-id.1`  

---

## 1. Итоги приёмки (`ID-VERIFICATION`)

### P0 — Живая игровая проверка Minecraft 1.21.1
- **Статус**: **BLOCKED (не выполнялась в headless-среде)**.
- **Фактические причины**: в рабочей копии отсутствуют установленный `.borya-lab/runtime/`, MCPFabric (`node_modules/mcpfabric-mcp-server`) и инструменты автоматизации окон Windows/X11; установка дополнительных программ, принятие Mojang EULA без явного действия пользователя, обход авторизации и вмешательство в пользовательские лаунчеры/сохранения запрещены. Сценарий полной ручной/стендовой приёмки вынесен в [NEXT_PROMPT.ID.md](NEXT_PROMPT.ID.md).

### P1 — Ревью, безопасность и устойчивость
Проведён построчный аудит `CompanionIds`, `Companion`, `CompanionRegistry`, `CompanionSkillRegistry`, `CompanionSnapshotCodec`, `BoryaWorldState`, `BoryaCompanionIds`, `BoryaCommandConfirmation`, всех команд (`BoryaCommands`, `Recall`, `Release`, `Remove`, `Transfer`, `Voice`, `Chat`), сетевых пакетов и клиентских экранов:
1. **Защита от невидимых Unicode/bidi-подмен**: `CompanionIds.collapse` и `Companion.normalizeName` теперь блокируют при создании/переименовании и очищают при разрешении невидимые форматные и bidi-символы (`\u200B`, `\u200C`, `\uFEFF`, `\u202E`, `\u00AD`, `\u2060`–`\u206F` и др.), сохраняя `\u200D` ZWJ и `\uFE0F` для составных эмодзи. Повреждённые снимки с такими символами отвергаются при `CompanionIds.restore`.
2. **Устойчивость токенов подтверждения**: `BoryaCommandConfirmation` переведён на `LinkedHashMap` с квотой `MAX_PENDING_PER_ACTOR = 64` и поштучным FIFO-вытеснением вместо глобального `pending.clear()`, чтобы флуд одного игрока не сбрасывал валидные токены других игроков.
3. **Разэкранирование префикса в автодополнении**: `BoryaCompanionIds.suggestionPrefix` корректно разэкранирует `\"` и `\\` для имён с кавычками (`"Кот \"Плут\"1"`).
4. **Нулевая утечка UUID в динамических сообщениях и исключениях**: убрана конкатенация внутренних `UUID` из `IllegalArgumentException` в `CompanionRegistry` и `CompanionSkillRegistry` и из метрики отмены в `BoryaVoicePlayback`. Динамический аудит и grep подтвердили 0 утечек UUID в чате, подсказках, пакетах, `COMMANDS.md`, `en_us.json` и `ru_ru.json`.

### P2 — Подготовка интеграции с параллельными ветками
- Загружена и проинспектирована ветка `origin/feature/night-cloud-api` (до `f6e2956` с `0.2.0-alpha.3-cloud.1`/`cloud.2`): выявлены **0 конфликтов** в `companion-core` и **12 пересечений** в `companion-fabric` / документации, включая необходимость добавить `modId` в новые `CompanionVoiceSettingsPackets.Reply` и `BoryaApiVoiceSettingsScreen`.
- Подтверждено отсутствие `feature/night-b04-ui-skills` на удалённом `origin`; подготовлен детальный план совместимости по общим файлам B14.
- Всё сведено в [INTEGRATION.ID.md](INTEGRATION.ID.md).

### P3 — Документация и проверочный релиз `0.2.0-alpha.3-id.1`
- Полностью обновлён [COMMANDS.md](COMMANDS.md): удалены устаревшие инструкции с `<UUID>`, добавлены примеры постоянных модовых ID (`Botya1`, `Мурка2`, `"Борянский хан3"`) и одноразовых токенов подтверждения.
- Обновлены [docs/COMPANION_ID_CONTRACT.md](docs/COMPANION_ID_CONTRACT.md), [HANDOFF.ID.md](HANDOFF.ID.md), [NEXT_PROMPT.ID.md](NEXT_PROMPT.ID.md), [README_FIRST.md](README_FIRST.md).
- Собрана отдельная проверочная версия `0.2.0-alpha.3-id.1` в [releases/0.2.0-alpha.3-id.1/](releases/0.2.0-alpha.3-id.1/README.md) (оригинальный `mcfriend.jar` и приватные данные не включены).

---

## 2. Проверенные результаты сборки и тестов (`--rerun-tasks`)

| Проверка | Команда / источник | Результат |
|---|---|---|
| Тесты ядра (`:companion-core:test`) | `./gradlew :companion-core:build --rerun-tasks` | **73 / 73 passed**, 0 skipped, 0 failed (`CompanionIdsTest` 26, `CompanionRegistryTest` 13, `CompanionWorldRulesTest` 7, `CompanionSkillRegistryTest` 6, `CompanionSnapshotCodecTest` 5, `AiServicesTest` 5, `DialogueTimingTest` 3, `ChatAddressTest` 2, `ElevenLabsTtsProviderTest` 2, `SpeechServiceTest` 2, `VoskSttProviderTest` 2) |
| Тесты Fabric (`:companion-fabric:test`) | `./gradlew :companion-fabric:build --rerun-tasks` | **45 / 45 passed**, 0 skipped, 0 failed (`BoryaSkillMenuTest` 19, `BoryaCommandsAndIdsTest` 6, `BoryaCommandConfirmationTest` 5, `BoryaHudTest` 3, `BoryaVoiceTest` 3, `BoryaLegacySkillsTest` 2, `BoryaProfileMenuTest` 2, `BoryaRemovalTest` 2, `BoryaRevivalPlanTest` 2, `CommandTranslationsTest` 1) |
| Клиент и `tooling-smoke` | `:companion-fabric:compileClientJava`, `:tooling-smoke:compileJava` | **PASS** |
| Релизный JAR `0.2.0-alpha.3-id.1` | `:companion-fabric:remapJar` | **PASS**, `618147` Б, SHA-256 `1c9cd0f2af55c6b33c8219561f3c9ccbc8776f00147313bea72c2b66c44c0b0c` |
| Проверка содержимого JAR | `jar tf` | Содержит `META-INF/jars/companion-core-0.2.0-alpha.3-id.1.jar`, `BoryaCompanionIds.class`, `fabric.mod.json`; исключены `net/donila/`, `tooling-smoke`, `mcfriend` |
| Аудит утечек UUID | `git grep` + динамические тесты | **0 совпадений** `UuidArgumentType`, `shortUuid`, `shortId`, `display_id.uuid`, `BoryaDisplayId.UUID`, `uuid`/`UUID` в `lang/*.json`, `<UUID>` в `COMMANDS.md` |
| Живой клиент/сервер Minecraft (P0) | — | **BLOCKED** (см. раздел P0 выше и [NEXT_PROMPT.ID.md](NEXT_PROMPT.ID.md)) |
