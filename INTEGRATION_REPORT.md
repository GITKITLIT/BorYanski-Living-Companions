# INTEGRATION_REPORT — Отчёт по интеграции ID + Cloud (`NIGHT-INTEGRATION`)

**Дата**: 2026-11-30  
**Репозиторий**: `https://github.com/GITKITLIT/BorYanski-Living-Companions`  
**Интеграционная ветка**: `integration/night-id-cloud`  
**Целевая контрольная версия**: `0.2.0-alpha.3-integrated.1`

---

## P0 — Слияние и фиксация снимков

| Ветка / коммит | Полный SHA | Примечание |
|---|---|---|
| `feature/night-companion-id` | `08b4da37077fc79b6ee7f6844e7f6e3bb16267e7` | Финальная база постоянных модовых ID (`0.2.0-alpha.3-id.1`) |
| `origin/feature/night-cloud-api` | `763fecaeff264ac5c0a6c6b85583c1425cdb9af4` | Актуальный HEAD Cloud First (`0.2.0-alpha.3-cloud.5`, включающий предварительное слияние `08b4da3` в `6fd5e41` и Cloud 4/5 в `4013403..763feca`) |
| Merge-коммит | `80ee045` | `git merge --no-ff origin/feature/night-cloud-api` поверх `08b4da3` — **0 текстовых конфликтов** (стратегия `ort`) |
| Коммит аудита и тестов | `5a12014` | Исправление `BoryaVoicePlayback`, валидация `CompanionVoiceSettingsPackets`, новый `BoryaIntegratedIdCloudTest` |
| `feature/night-b04-ui-skills` | *отсутствует на `origin`* | Повторно проверено через `git ls-remote --heads origin` до слияния и после `5a12014` — ветка UI ещё не опубликована |

Исходные ветки `main`, `feature/night-companion-id`, `feature/night-cloud-api` и несуществующая `feature/night-b04-ui-skills` не изменялись.

---

## P1 — Аудит единой идентификации (`modId`) и устойчивости

Проведена построчная проверка интеграции `modId` во всех новых облачных/голосовых контурах:
1. **Голосовые настройки (`CompanionVoiceSettingsPackets`, `BoryaChat.voiceSettings`, `BoryaApiVoiceSettingsScreen`)**: `Reply` (`voice_settings_reply_v2`) несёт `modId` (лимит `CompanionIds.MAX_ID_LENGTH`), экран отображает `CompanionDialoguePackets.speakerLabel(name, modId)` (`Имя · Botya1`). В коммите `5a12014` добавлена явная compact-валидация (`Objects.requireNonNull` и проверка длины `name <= 64`, `modId <= MAX_ID_LENGTH`) в `Values`, `Request` и `Reply`.
2. **Push-to-Talk и транскрипция (`BoryaPtt`, `CompanionPttPackets`, `BoryaPttClient`, `BoryaPttReview`)**: сервер передаёт `Target(companion, modId, name)` (`ptt_state_v2`), оверлей записи/распознавания показывает `displayTargetId(target)` (`Борянский хан3`), окно проверки реплики — `[%1$s] %2$s` с `modId`.
3. **Субтитры, индикатор ожидания и диагностика (`CompanionDialoguePackets`, `BoryaVoice`, `BoryaVoicePlayback`)**: `Thinking` (`dialogue_thinking_v2`), `speakerLabel`, `caption` и метрики используют `modId`. При аудите обнаружено и исправлено одно остаточное место в `BoryaVoicePlayback#reset()` (строка 243): лог отмены диалога при `-Dborya.voice.metrics=true` переведён с `companion={}` на `modId={}` (`turn.request.modId()`).
4. **Чат, команды и токены (`BoryaChat`, `BoryaCommands`, `BoryaVoiceCommands`, `BoryaCommandConfirmation`)**: `mentionScore` отдаёт приоритет `modId`, `talk` не падает обратно на одноимённых при явно указанном чужом `modId`, все команды принимают `modId`, подтверждения используют одноразовые Base62-токены без UUID.
5. **Нулевая утечка UUID (`git grep`)**: `UuidArgumentType`, `shortUuid`, `shortId`, `display_id.uuid`, `BoryaDisplayId.UUID` отсутствуют в боевом коде; в `en_us.json` и `ru_ru.json` (по 521 ключу, 100% симметрия) `0` вхождений `uuid`/`UUID`.

---

## P2 — Сборка и тестовая приёмка (`--rerun-tasks`)

| Проверка | Команда | Фактический результат |
|---|---|---|
| Ядро (`:companion-core:test`) | `./gradlew :companion-core:build :companion-fabric:build :companion-fabric:remapJar :tooling-smoke:compileJava :tooling-smoke:test --rerun-tasks --console=plain` | **78 / 78 passed**, 0 skipped, 0 failed |
| Интеграция Fabric (`:companion-fabric:test`) | (та же команда) | **50 passed / 52 total**, **2 skipped** (предпосылки `PosixFileAttributeView` на Windows в `BoryaCloudAdminSocketTest`), 0 failed, 0 errors; включает 4 новых сквозных теста `BoryaIntegratedIdCloudTest` |
| Тест-фикстура (`:tooling-smoke:test`) | (та же команда) | **1 / 1 passed**, `compileJava` **PASS** |
| Клиентская компиляция | `:companion-fabric:compileClientJava` | **PASS** |
| Артефакт `0.2.0-alpha.3-integrated.1` | `:companion-fabric:remapJar` | **PASS**, `741501` байт, SHA-256 `95fcd8ca0610fc99c69a0ad450400260a93350c22a7ac85fec264da5b2d00ee6` |
| Проверка содержимого JAR | Python `zipfile` + `fabric.mod.json` | Версия `0.2.0-alpha.3-integrated.1`, включает `companion-core-0.2.0-alpha.3-integrated.1.jar`, `BoryaCompanionIds.class`, `BoryaApiScreen.class`; запрещённых вложений (`net/donila/`, `tooling-smoke`, `mcfriend`) — `0` |
| Интерактивная игра / внешний биллинг / физический микрофон | — | **BLOCKED** в headless-среде Windows без установленного `.borya-lab/runtime/`, MCPFabric, платных ключей и GUI-автоматизации |

Примечание о Windows: в одном из промежуточных прогонов два несвязанных теста (`BoryaLegacySkillsTest` и `CharacterBudgetReservationTest`) получили транзиентный `DirectoryNotEmptyException` на очистке JUnit `@TempDir` (блокировка каталога в `AppData\Local\Temp`), при финальной чистой пересборке `--rerun-tasks` оба класса прошли без ошибок.

---

## P3 — Контракт GUI для `feature/night-b04-ui-skills` (`K`, `M`, HUD, Help, `F8`)

Ветка Артура остаётся на его стороне; на текущей интеграционной ветке зафиксированы и проверены конкретные точки подключения (см. [INTEGRATION.ID.md](INTEGRATION.ID.md)):
1. **`F8` и центр настройки ИИ/API**: `BoryaApiScreen.open(Screen parent)` открывает экран из любой кнопки `M` / Help / настроек и возвращает игрока на `parent`. Клавиша `F8` (`key.boryansk.api`) работает напрямую через `BoryaClient`.
2. **Подмена `K` и центр `M`**: `BoryaClient` заменяет `net.donila.friend.client.skills.SkillsScreen` на `BoryaSkillsScreen(hudSettings, centerSettings, hud::interactedWith)` при наличии `CompanionMenuPackets.Request.ID`. Новым UI необходимо сохранять вызов `onInteraction` для режима HUD `Visibility.INTERACTION`.
3. **Идентификаторы и запрет UUID**: `BoryaHudSettings.DEFAULT` задаёт `BoryaDisplayId.MOD_ID`; все экраны и HUD используют `card.modId()` и `BoryaDisplayId` (`MOD_ID`/`ALIAS`/`HIDDEN`) без возврата `UUID` и без `shortUuid`.
4. **Серверные команды и подтверждения из GUI**: клиент адресует C2S-пакет по сетевому `UUID` с серверной проверкой владельца (`owned(...)` / `quickTarget(...)`), отображая пользователю только `modId` и при необходимости используя `BoryaCommandConfirmation`.

---

## P4 — Релиз и документация

- Подготовлена папка релиза [releases/0.2.0-alpha.3-integrated.1/](releases/0.2.0-alpha.3-integrated.1/README.md) (JAR, `.sha256`, README).
- Обновлены [gradle.properties](gradle.properties), [COMMANDS.md](COMMANDS.md), [INTEGRATION.ID.md](INTEGRATION.ID.md), [CHANGELOG.md](CHANGELOG.md), [releases/README.md](releases/README.md), [HANDOFF.INTEGRATION.md](HANDOFF.INTEGRATION.md), [NEXT_PROMPT.INTEGRATION.md](NEXT_PROMPT.INTEGRATION.md) и конец [README_FIRST.md](README_FIRST.md).
