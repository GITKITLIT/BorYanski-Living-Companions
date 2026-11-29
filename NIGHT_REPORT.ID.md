# NIGHT_REPORT.ID — Отчёт по задаче `COMPANION-ID`

**Дата**: 2026-11-30  
**Ветка**: `feature/night-companion-id`  
**Базовая ветка и SHA**: `codex/b14-stt-ptt` (`30d131508ff1cc4ba969105fcb5715edd5851125`)  

---

## 1. Резюме выполненной работы

Система постоянных пользовательских модовых ID для **BorYanski: Living Companions** доведена от ядра до полного покрытия команд, подтверждений, сетевых пакетов, клиентских экранов `K`/`M`/профиля/колеса/HUD/PTT/чата и локализации (`ru_ru`, `en_us`) строго на базе B14 (без смешения с отстающим `main`, без изменений чужих веток).

---

## 2. Реализованная архитектура

### Ядро (`companion-core`)
- **`CompanionIds`**:
  - Формат: `<полное исходное имя><глобальный счётчик>` (`Botya1`, `Мурка2`, `Борянский хан3`).
  - Нормализация и сопоставление `resolve(...)`: Unicode NFC, регистронезависимость (`Locale.ROOT`), схлопывание пробелов, отбраковка сырых UUID и коротких хвостов.
  - Защита от коллизии склейки: проверка конфликта ключа против активных и списанных (`retired`) ID с монотонным пропуском до свободного номера.
  - Жёсткая валидация снимка `restore(...)`: отклонение отстающего `lastIssued`, дубликатов, пустых/отсутствующих ID, управляющих символов, ведущих нулей, пробела перед номером, пересечений с `retired`, `base > 64`.
- **`CompanionRegistry`, `CompanionCard`, `CompanionSnapshotCodec`**:
  - `SNAPSHOT_VERSION = 2` (сохранена совместимость чтения v1 с `ids = null` или отсутствующим полем).
  - Однократная детерминированная миграция v1 → v2 в порядке UUID с флагом `idsMigrated()`.
  - Сохранена архитектура B14 (`Map<UUID, Selection>` с `Selection.revision`), корректно перенесены тесты `CompanionRegistryTest` и `CompanionIdsTest`.
  - Поиск в `list(...)` фильтрует записи до построения `CompanionCard` по `name` и `modId`, не индексируя UUID.

### Команды, права и безопасность подтверждений (`companion-fabric`)
- **`BoryaCompanionIds`**:
  - Централизованный резолвер/форматтер (`formatForCommand`, `unwrapInput`, `resolve`, `displayId`, `requireModId`, `playerName`, `suggestOwned`, `suggestVisible`, `suggestAll`, `suggestCandidates`).
- **`BoryaCommandConfirmation`**:
  - Замена UUID-токенов подтверждения и видимых `offerId` на криптостойкие одноразовые 16-символьные Base62-токены (`SecureRandom`), с константным сравнением (`MessageDigest.isEqual`) и привязкой к `(actor, networkHandler session, Operation, companionId, expectedPayload, TTL)`.
  - При смене сессии (перезаходе) или истечении TTL (600 тиков по умолчанию) токен отзывается. При использовании accept/decline в передаче парный токен инвалидируется.
- **Командный слой**:
  - `BoryaCommands`, `BoryaRecallCommand`, `BoryaReleaseCommand`, `BoryaRemoveCommand`, `BoryaTransferCommands`, `BoryaVoiceCommands`, `BoryaChat`: удалены все `UuidArgumentType`, добавлена поддержка закавыченных и незакавыченных ID с пробелами и кириллицей, исправлен вывод владельца через `playerName` без показа player UUID.

### Сеть, GUI, HUD, чат и локализация
- Пакеты `CompanionMenuPackets.Card`, `CompanionHudPackets.Card`, `CompanionProfilePackets.ProfileView`, `CompanionPttPackets.Target`, `CompanionDialoguePackets.Thinking` дополнены полем `modId`.
- `CompanionDialoguePackets.speakerLabel` и `caption` полностью избавлены от 8-символьного хвоста UUID и `HoverEvent` с полным UUID — отображается `modId` (`Имя · Боря1`).
- **`BoryaDisplayId`**: удалены режим `UUID` и метод `shortUuid(UUID)`; по умолчанию включён `MOD_ID` (`BoryaHudSettings.DEFAULT`), старые клиентские конфиги `displayId=UUID` безопасно переходят на `MOD_ID`.
- Экраны и виджеты `BoryaHudView`, `BoryaSkillsScreen`, `BoryaProfileScreen`, `BoryaWheelScreen`, `BoryaPttClient`, `BoryaPttReview`, `BoryaVoicePlayback` переведены на `modId` и лишены логики отрисовки/урезания UUID.
- `en_us.json` и `ru_ru.json`: удалены `screen.boryansk.hud.display_id.uuid` и любые упоминания UUID в подсказках, чате и ошибках.

---

## 3. Проверенные результаты и аудит

| Проверка | Команда / инструмент | Результат |
|---|---|---|
| Тесты ядра (`:companion-core:test`) | `./gradlew :companion-core:build` | **72 / 72 passed**, 0 skipped, 0 failed |
| Тесты Fabric (`:companion-fabric:test`) | `./gradlew :companion-fabric:build` | **43 / 43 passed**, 0 skipped, 0 failed |
| Компиляция клиента Fabric | `./gradlew :companion-fabric:compileClientJava` | **PASS** (включая `BoryaDisplayId`, экраны `K`/`M`/профиля/колеса, PTT/голос) |
| Компиляция `tooling-smoke` | `./gradlew :tooling-smoke:compileJava` | **PASS** |
| Релизный JAR | `./gradlew :companion-fabric:remapJar` | **PASS**, `boryansk-living-companions-0.2.0-alpha.3-b14-ptt.jar` (`617533` Б), SHA-256 `E0527A4B8A55364C702D78D9CADC85CE5B9636EC9D13E13802B21772C98F0F14` |
| Проверка содержимого JAR | `jar tf` | Присутствуют `companion-core-0.2.0-alpha.3-b14-ptt.jar`, `BoryaCompanionIds.class`, `fabric.mod.json`; отсутствуют `net/donila/`, `tooling-smoke`, `mcfriend` |
| Аудит утечек UUID | `git grep` по `src/main`, `src/client`, `lang/*.json` | **0 совпадений** `UuidArgumentType`, `shortUuid`, `shortId`, `display_id.uuid`, `BoryaDisplayId.UUID`, слова `UUID` в локализациях; все `.toString()`/`.substring()` строго внутренние |
| Интерактивный клиент / мультиплеер Minecraft | — | **BLOCKED / не запускался** в автоматической headless-сессии; передано в `NEXT_PROMPT.ID.md` |

---

## 4. Детальная разбивка тестовых наборов

- `CompanionIdsTest`: 25 тестов (генерация, кириллица/пробелы/эмодзи, NFD/NFC `И\u0306`↔`Й`, коллизии склейки, 400 потоков параллельного создания, сбой при создании без пропуска счётчика, неизменность при переименовании/смерти/возрождении/передаче/отпускании/рестарте, усыновлённые дети, миграция v1→v2, отклонение повреждённых снимков, масштаб 5000 компаньонов, отсутствие UUID-срезов).
- `CompanionRegistryTest`, `CompanionSnapshotCodecTest`, и др. в ядре: 47 тестов.
- `BoryaCommandConfirmationTest`: 4 теста (формат Base62 CSPRNG не-UUID токена, привязка к игроку/сессии/операции/компаньону, откат тиков и истечение TTL, взаимная изоляция accept/decline и консоли).
- `BoryaCommandsAndIdsTest`: 5 тестов (инспекция зарегистрированного `CommandDispatcher` `/boryan` на 0 `UuidArgumentType` и 0 параметров `uuid`, парсинг `"Борянский хан3"` и `Botya1`, подсказки Brigadier, миграция/аварийный рестарт `BoryaWorldState` NBT, списание ID при удалении, `playerName` без UUID).
- `BoryaSkillMenuTest` (19), `BoryaProfileMenuTest` (2), `BoryaHudTest` (3), `BoryaVoiceTest` (3), `BoryaRemovalTest` (2), `BoryaRevivalPlanTest` (2), `BoryaLegacySkillsTest` (2), `CommandTranslationsTest` (1).
