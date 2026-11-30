# HANDOFF.ID — постоянные модовые ID Бори (`COMPANION-ID` / `ID-VERIFICATION`)

- **Репозиторий**: `https://github.com/GITKITLIT/BorYanski-Living-Companions`
- **Рабочая ветка**: `feature/night-companion-id`
- **Базовая ветка и точный SHA**: `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`
- **Версия проверочной сборки**: `0.2.0-alpha.3-id.1` (`gradle.properties`)
- **История коммитов ветки**:
  1. `eed05b0` — `Add permanent mod companion IDs, ledger v2, and v1 migration on B14`
  2. `3345ab9` — `Use permanent mod IDs and opaque confirmation tokens in commands`
  3. `0cd0142` — `Remove UUID displays from packets, HUD, chat, and GUI`
  4. `3802ebf` — `Add security, migration, command-tree, and scale regression tests`
  5. `3d963b5` — `Document companion ID contract, handoff, report, and README_FIRST entry`
  6. `b5b69db` — `Record verified clean rebuild JAR hash and size`
  7. `78bd285` — `Harden Unicode spoofing defense, token eviction isolation, and zero-UUID exceptions`
  8. `ce9a7fb` — `Add INTEGRATION.ID.md, update COMMANDS.md and contract, bump 0.2.0-alpha.3-id.1`
  9. Финальный коммит релиза — `releases/0.2.0-alpha.3-id.1/`, обновлённые `HANDOFF.ID.md`, `NEXT_PROMPT.ID.md`, `NIGHT_REPORT.ID.md`, `README_FIRST.md`.
- **Документы**: [docs/COMPANION_ID_CONTRACT.md](docs/COMPANION_ID_CONTRACT.md) · [INTEGRATION.ID.md](INTEGRATION.ID.md) · [COMMANDS.md](COMMANDS.md) · [NIGHT_REPORT.ID.md](NIGHT_REPORT.ID.md)
- **Проверочный релизный JAR**: [releases/0.2.0-alpha.3-id.1/boryansk-living-companions-0.2.0-alpha.3-id.1.jar](releases/0.2.0-alpha.3-id.1/boryansk-living-companions-0.2.0-alpha.3-id.1.jar)
  - Размер: `618147` байт
  - SHA-256: `1c9cd0f2af55c6b33c8219561f3c9ccbc8776f00147313bea72c2b66c44c0b0c` ([.sha256](releases/0.2.0-alpha.3-id.1/boryansk-living-companions-0.2.0-alpha.3-id.1.jar.sha256))
  - Состав (`jar tf`): содержит `META-INF/jars/companion-core-0.2.0-alpha.3-id.1.jar`, `dev/borya/fabric/BoryaCompanionIds.class`, `fabric.mod.json`; не содержит `net/donila/`, `tooling-smoke` или `mcfriend-1.0.0.jar`.

---

## Выполнение критериев (честная верификация)

**Итого подтверждено проверками кода, аудитом и 118 прогонами JUnit на сборке `0.2.0-alpha.3-id.1`: 19 из 20 критериев (95 %). Оставшийся 1 критерий (интерактивная приёмка в окне Minecraft 1.21.1 / LAN) не выполнялся в автоматической среде и честно отмечен как `BLOCKED / Не выполнено`.**

| # | Критерий | Статус | Подтверждение |
|---|---|---|---|
| 1 | Один монотонный сохраняемый счётчик на мир | Подтверждено | `CompanionIds`, `CompanionRegistry`, `BoryaWorldState` (`CompanionIdsTest`, `BoryaCommandsAndIdsTest`) |
| 2 | Уникальность, запрет повторного использования (`retired` + сбои + удаление + рестарт) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest`, `BoryaRemovalTest` |
| 3 | Кириллица, пробелы, цифры, эмодзи, NFD/NFC (`И\u0306` → `Й`) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 4 | Защита от коллизий склейки (`Botya1`+`2` vs `Botya`+`12`), регистр | Подтверждено | `CompanionIdsTest` |
| 5 | Защита от невидимых Unicode/bidi-символов (`\u200B`, `\uFEFF`, `\u202E`, `\u00AD`) | Подтверждено | `Companion.normalizeName`, `CompanionIds.collapse` (`CompanionIdsTest`) |
| 6 | Resolver `modId` → `UUID` (сырой UUID и хвосты не принимаются) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 7 | Неизменность ID при переименовании, смерти, возрождении, передаче, отпускании, смене мира, рестарте | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 8 | Детерминированная миграция v1 → v2 и отметка `markDirty()` без потери выбора/данных | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` (`BoryaWorldState.read`) |
| 9 | Отказ от повреждённого сохранения / реестра (fail-closed) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest`, `CompanionSnapshotCodecTest` |
| 10 | Поиск, фильтрация и `suggestModIds` без утечки чужих ID и без UUID | Подтверждено | `CompanionRegistryTest`, `BoryaSkillMenuTest`, `BoryaCommandsAndIdsTest` |
| 11 | Все команды на `modId` (включая кавычки, экранированные `\"`, кириллицу) без `UuidArgumentType` | Подтверждено | `BoryaCommandsAndIdsTest` (инспекция дерева Brigadier + парсинг) |
| 12 | Непрозрачные 16-символьные Base62 одноразовые токены с привязкой к игроку/сессии/операции/TTL и квотированным FIFO | Подтверждено | `BoryaCommandConfirmationTest` (5 тестов, защита от DoS-вытеснения других игроков) |
| 13 | Удаление UUID и `displayId.uuid` из пакетов, HUD, чата, PTT, профиля, колеса, списков и настроек | Подтверждено | `BoryaSkillMenuTest`, `BoryaHudTest`, `BoryaProfileMenuTest`, `BoryaVoiceTest`, `CommandTranslationsTest`, `compileClientJava` |
| 14 | Отсутствие UUID в статических/динамических строках, исключениях и `COMMANDS.md` | Подтверждено | Аудит `git grep`, `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 15 | Стресс-тест 5000 компаньонов и 400 потоков | Подтверждено | `CompanionIdsTest` |
| 16 | Чистая пересборка `0.2.0-alpha.3-id.1` (`--rerun-tasks`) | Подтверждено | `:companion-core` **73/73**, `:companion-fabric` **45/45** (**118/118**), `remapJar`, `tooling-smoke:compileJava` |
| 17 | Анализ совместимости параллельных веток и `INTEGRATION.ID.md` | Подтверждено | Инспекция `origin/feature/night-cloud-api` (`f6e2956`) и интерфейса B14; [INTEGRATION.ID.md](INTEGRATION.ID.md) |
| 18 | Обновление `COMMANDS.md` и контракта интеграции без UUID | Подтверждено | [COMMANDS.md](COMMANDS.md), [docs/COMPANION_ID_CONTRACT.md](docs/COMPANION_ID_CONTRACT.md) |
| 19 | Отдельный проверочный релиз `0.2.0-alpha.3-id.1` (JAR + SHA-256 без `mcfriend.jar` и секретов) | Подтверждено | [releases/0.2.0-alpha.3-id.1/README.md](releases/0.2.0-alpha.3-id.1/README.md) |
| 20 | Живая проверка P0 в окне клиента/LAN Minecraft 1.21.1 (`M`/`K`/`G`/профиль/HUD/PTT `V`/миграция реального мира/2 игрока) | **BLOCKED / Не выполнено** | Нет готового `.borya-lab/runtime`, MCPFabric и инструментов GUI-автоматизации в headless-среде (см. [NEXT_PROMPT.ID.md](NEXT_PROMPT.ID.md)) |

---

## Замечания по интеграции и состоянию

- Ветка `origin/feature/night-cloud-api` проверена до коммита `f6e2956`: пересечения по 12 файлам детально описаны в [INTEGRATION.ID.md](INTEGRATION.ID.md), при слиянии рекомендуется добавить `modId` в новый `CompanionVoiceSettingsPackets.Reply` и `BoryaApiVoiceSettingsScreen`.
- Ветка `feature/night-b04-ui-skills` на момент проверки отсутствует на удалённом репозитории `origin`; в `INTEGRATION.ID.md` зафиксированы контракт и перегрузки совместимости для безболезненного слияния.
- Неотслеживаемая папка `companion-fabric/logs/` генерируется JUnit-инициализацией `SharedConstants` и намеренно не добавлена в Git.
