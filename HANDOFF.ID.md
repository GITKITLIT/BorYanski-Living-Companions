# HANDOFF.ID — постоянные модовые ID Бори (`COMPANION-ID`)

- **Репозиторий**: `https://github.com/GITKITLIT/BorYanski-Living-Companions`
- **Рабочая ветка**: `feature/night-companion-id`
- **Базовая ветка и точный SHA**: `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`
- **Коммиты реализации**:
  1. `eed05b0` — `Add permanent mod companion IDs, ledger v2, and v1 migration on B14`
  2. `3345ab9` — `Use permanent mod IDs and opaque confirmation tokens in commands`
  3. `0cd0142` — `Remove UUID displays from packets, HUD, chat, and GUI`
  4. `3802ebf` — `Add security, migration, command-tree, and scale regression tests`
  5. Следующий коммит — документация, handoff и отчёт (этот срез).
- **Контракт интеграции**: [docs/COMPANION_ID_CONTRACT.md](docs/COMPANION_ID_CONTRACT.md)
- **Собранный JAR для проверки**: `companion-fabric/build/libs/boryansk-living-companions-0.2.0-alpha.3-b14-ptt.jar`
  - Размер: `617533` байт
  - SHA-256: `E0527A4B8A55364C702D78D9CADC85CE5B9636EC9D13E13802B21772C98F0F14`
  - Проверен состав (`jar tf`): содержит `META-INF/jars/companion-core-0.2.0-alpha.3-b14-ptt.jar`, `dev/borya/fabric/BoryaCompanionIds.class`, `fabric.mod.json`; не содержит `net/donila/`, `tooling-smoke` или `mcfriend`.

---

## Выполнение критериев (честная верификация)

**Итого подтверждено автоматическими проверками и тестами на текущей сборке: 17 из 18 критериев (94 %), оставшийся 1 критерий (живой прогон в окне Minecraft / LAN с GUI) не запускался и отмечен как `not run / BLOCKED` для автоматического шага.**

| # | Критерий | Статус | Подтверждение |
|---|---|---|---|
| 1 | Один монотонный сохраняемый счётчик на мир | Подтверждено | `CompanionIds`, `CompanionRegistry`, `BoryaWorldState` (`CompanionIdsTest`, `BoryaCommandsAndIdsTest`) |
| 2 | Уникальность, отсутствие повторного использования (удаление, сбой, рестарт) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest`, `BoryaRemovalTest` |
| 3 | Кириллица, пробелы, цифры, эмодзи, NFD/NFC Unicode | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` (включая `И\u0306` → `Й`) |
| 4 | Защита от коллизий склейки (`Botya1`+`2` vs `Botya`+`12`), регистр | Подтверждено | `CompanionIdsTest` |
| 5 | Resolver `modId` → `UUID` (сырой UUID и хвосты не принимаются) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 6 | Неизменность ID при переименовании, смерти, возрождении, передаче, отпускании, смене мира, рестарте | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 7 | Детерминированная миграция v1 → v2 и отметка сохранения `markDirty()` | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` (`BoryaWorldState.read`) |
| 8 | Отказ загрузки повреждённого реестра ID (fail-closed) | Подтверждено | `CompanionIdsTest`, `BoryaCommandsAndIdsTest` |
| 9 | Поиск в списках по `modId` и имени без UUID | Подтверждено | `CompanionRegistryTest`, `BoryaSkillMenuTest` |
| 10 | Источник автодополнения `suggestModIds` и кавычки для пробелов/кириллицы | Подтверждено | `BoryaCommandsAndIdsTest`, `CompanionIdsTest` |
| 11 | Декоративные прозвища и имена не являются ключами | Подтверждено | `CompanionIdsTest`, `BoryaDisplayId` |
| 12 | Все команды переведены с `UuidArgumentType` на `modId` (`BoryaCommands`, `Recall`, `Release`, `Remove`, `Transfer`, `Voice`, `Chat`) | Подтверждено | `BoryaCommandsAndIdsTest` (инспекция живого `CommandDispatcher` + парсинг) |
| 13 | Отказ от UUID-токенов подтверждения и видимых `offerId` | Подтверждено | `BoryaCommandConfirmationTest` (16-символьные Base62 одноразовые токены, сессия/актор/TTL) |
| 14 | Удалены все отображения UUID (полные и 8-символьные) из пакетов, HUD, чата, PTT, профиля, колеса, списков и настроек | Подтверждено | Аудит `git grep`, `compileClientJava`, `BoryaSkillMenuTest`, `BoryaHudTest`, `BoryaProfileMenuTest`, `BoryaVoiceTest`, `CommandTranslationsTest` |
| 15 | Стресс-тест 5000 компаньонов и многопоточного создания | Подтверждено | `CompanionIdsTest` (`400` потоков + `5000` записей) |
| 16 | Сборка `:companion-core:build`, `:companion-fabric:build`, `:companion-fabric:remapJar`, `:tooling-smoke:compileJava` | Подтверждено | Все задачи завершились с кодом `0` (`72` теста ядра + `43` теста Fabric = `115` / `115`) |
| 17 | Контракт интеграции и документация для параллельных веток | Подтверждено | `docs/COMPANION_ID_CONTRACT.md`, `NIGHT_REPORT.ID.md`, `README_FIRST.md` |
| 18 | Живая проверка в клиенте/LAN Minecraft 1.21.1 (рендер GUI, миграция живого сохранения мира, 2 игрока) | **Не выполнено** | Требует интерактивного запуска клиента Minecraft (см. [NEXT_PROMPT.ID.md](NEXT_PROMPT.ID.md)) |

---

## Изменённые файлы по слоям

- **Ядро (`companion-core`)**:
  - `CompanionIds.java`, `CompanionCard.java`, `CompanionRegistry.java`, `CompanionSnapshotCodec.java`, `CompanionIdsTest.java`, `CompanionRegistryTest.java`
- **Сервер Fabric (`companion-fabric/src/main`)**:
  - `BoryaCompanionIds.java`, `BoryaWorldState.java`, `BoryaCommandConfirmation.java`, `BoryaCommands.java`, `BoryaRecallCommand.java`, `BoryaReleaseCommand.java`, `BoryaRemoveCommand.java`, `BoryaTransferCommands.java`, `BoryaVoiceCommands.java`, `BoryaChat.java`, `BoryaHud.java`, `BoryaProfileMenu.java`, `BoryaPtt.java`, `BoryaSkillMenu.java`, `BoryaVoice.java`
  - Пакеты: `CompanionMenuPackets.java`, `CompanionHudPackets.java`, `CompanionProfilePackets.java`, `CompanionPttPackets.java`, `CompanionDialoguePackets.java`
  - Локализация: `en_us.json`, `ru_ru.json`
- **Клиент Fabric (`companion-fabric/src/client`)**:
  - `BoryaDisplayId.java`, `BoryaHudSettings.java`, `BoryaHudView.java`, `BoryaSkillsScreen.java`, `BoryaProfileScreen.java`, `BoryaWheelScreen.java`, `BoryaPttClient.java`, `BoryaPttReview.java`, `BoryaVoicePlayback.java`
- **Тесты Fabric (`companion-fabric/src/test`)**:
  - `BoryaCommandConfirmationTest.java`, `BoryaCommandsAndIdsTest.java`, `BoryaSkillMenuTest.java`, `BoryaProfileMenuTest.java`, `BoryaHudTest.java`, `BoryaVoiceTest.java`
- **Документация**:
  - `docs/COMPANION_ID_CONTRACT.md`, `HANDOFF.ID.md`, `NEXT_PROMPT.ID.md`, `NIGHT_REPORT.ID.md`, запись в конце `README_FIRST.md`.

---

## Замечания и ограничения

1. В рабочей копии есть неотслеживаемая служебная папка `companion-fabric/logs/`, возникающая при инициализации `SharedConstants.createGameVersion()` в тестах. Она не добавлена в Git.
2. Повторная проверка визуальных экранов (`K`, `M`, `V`, профиль, колесо, HUD, уведомления, 2 игрока на локальном сервере) остаётся для ручного плейтеста с установленным модом/JAR.
3. При слиянии с `feature/night-b04-ui-skills` и `feature/night-cloud-api` придерживайтесь контракта из `docs/COMPANION_ID_CONTRACT.md`. В конструкторах пакетов `Card`, `ProfileView`, `Target`, `Thinking` сохранены перегрузки-заглушки (передающие `""` в `modId`), чтобы не ломать сборку при слиянии.
