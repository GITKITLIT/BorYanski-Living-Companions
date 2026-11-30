# HANDOFF.INTEGRATION — Контрольная сборка 0.2.0-alpha.3-integrated.1

- **Репозиторий**: `https://github.com/GITKITLIT/BorYanski-Living-Companions`
- **Интеграционная ветка**: `integration/night-id-cloud`
- **Объединённые снимки**:
  - `feature/night-companion-id` @ `08b4da37077fc79b6ee7f6844e7f6e3bb16267e7` (`0.2.0-alpha.3-id.1`)
  - `origin/feature/night-cloud-api` @ `763fecaeff264ac5c0a6c6b85583c1425cdb9af4` (`0.2.0-alpha.3-cloud.5`)
  - `feature/night-b04-ui-skills`: **не опубликована на `origin`** (проверено повторно перед P3 после `5a12014`)
- **Ключевые коммиты ветки**:
  1. `80ee045` — `Merge feature/night-cloud-api (763feca) into integration/night-id-cloud` (0 конфликтов)
  2. `5a12014` — `Harden modId diagnostics, voice packet checks, and add integrated ID+Cloud tests`
  3. Финальный коммит релиза `0.2.0-alpha.3-integrated.1` (версия `gradle.properties`, документация и артефакт в `releases/0.2.0-alpha.3-integrated.1/`)
- **Документы**: [INTEGRATION_REPORT.md](INTEGRATION_REPORT.md) · [INTEGRATION.ID.md](INTEGRATION.ID.md) · [COMMANDS.md](COMMANDS.md) · [COMMAND_GUI_MATRIX.CLOUD.md](COMMAND_GUI_MATRIX.CLOUD.md) · [docs/COMPANION_ID_CONTRACT.md](docs/COMPANION_ID_CONTRACT.md)
- **Артефакт релиза**: [releases/0.2.0-alpha.3-integrated.1/boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar](releases/0.2.0-alpha.3-integrated.1/boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar)
  - Размер: `741501` байт
  - SHA-256: `95fcd8ca0610fc99c69a0ad450400260a93350c22a7ac85fec264da5b2d00ee6` ([.sha256](releases/0.2.0-alpha.3-integrated.1/boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar.sha256))
  - Внутри JAR: `META-INF/jars/companion-core-0.2.0-alpha.3-integrated.1.jar`, `dev/borya/fabric/BoryaCompanionIds.class`, `dev/borya/fabric/client/BoryaApiScreen.class`, `fabric.mod.json` (`version = 0.2.0-alpha.3-integrated.1`); без `net/donila/`, `tooling-smoke`, `mcfriend-1.0.0.jar` и секретов.

---

## Матрица выполнения (честная верификация)

**Итого подтверждено проверками кода, аудитом и чистым прогоном Gradle `--rerun-tasks`: 10 из 12 пунктов (83 % полностью подтверждено автоматически; оставшиеся 2 пункта требуют живого окна Minecraft 1.21.1 / физического аудио / реальных платных API и отмечены как `BLOCKED`).**

| # | Критерий | Статус | Подтверждение |
|---|---|---|---|
| 1 | Фиксация SHA и чистое слияние ID + Cloud First без изменения исходных веток | Выполнено | `80ee045` (`08b4da3` + `763feca`, 0 конфликтов), `main`/исходные ветки не тронуты |
| 2 | Единый `modId` в «Голос Бори» (`VoiceSettings`) | Выполнено | `CompanionVoiceSettingsPackets.Reply` (compact bounds `5a12014`), `BoryaChat.voiceSettings`, `BoryaApiVoiceSettingsScreen`, `BoryaIntegratedIdCloudTest` |
| 3 | Единый `modId` в PTT (`V`), транскрипции и предпросмотре | Выполнено | `CompanionPttPackets.Target`, `BoryaPtt.start`, `BoryaPttClient.displayTargetId`, `BoryaPttReview`, `BoryaVoiceTest`, `BoryaIntegratedIdCloudTest` |
| 4 | Единый `modId` в субтитрах, индикаторе ожидания и диагностике | Выполнено | `CompanionDialoguePackets.Thinking`/`speakerLabel`/`caption`, `BoryaVoice`, `BoryaVoicePlayback#reset()` (`5a12014`: `modId={}` вместо `companion={}`) |
| 5 | Нулевые утечки UUID в командах, токенах, пакетах, `COMMANDS.md` и `lang/*.json` | Выполнено | `git grep` + `BoryaCommandsAndIdsTest` + `BoryaIntegratedIdCloudTest` (`521/521` ключа `en_us`/`ru_ru`, 0 `uuid`/`UUID` в переводах) |
| 6 | Cloud First политика: нет неявного локального отката, раздельные согласия и маскировка секретов | Выполнено | `BoryaCloudConfig`, `CompanionCloudConsent`, `BoryaCloudAdminSocket.Result.settings`, `BoryaIntegratedIdCloudTest` |
| 7 | Атомарный денежный резерв и измеренные метрики провайдеров (loopback HTTP-заглушки) | Выполнено | `CharacterBudgetReservationTest`, `BoryaProviderMetricsTest`, `BoryaIntegratedIdCloudTest` (`OpenAiCompatibleProvider` + `GroqSttProvider` + `AiRouter` + `LIMIT`) |
| 8 | Чистая сборка `--rerun-tasks` и прохождение модульных/интеграционных тестов | Выполнено | `:companion-core:test` **78/78**, `:companion-fabric:test` **50 passed / 52 total** (`2 skipped` на Windows POSIX в `BoryaCloudAdminSocketTest`), `:tooling-smoke:test` **1/1**, `compileClientJava` и `remapJar` **PASS** |
| 9 | Контракт подключения для будущего GUI (`K`, `M`, HUD, Help, `F8`) без переделки интерфейса Артура | Выполнено | Проверка отсутствия `feature/night-b04-ui-skills` на `origin`, аудит `BoryaApiScreen.open`, `BoryaClient`, `BoryaSkillsScreen`, `BoryaHudView`, `BoryaDisplayId` в [INTEGRATION.ID.md](INTEGRATION.ID.md) |
| 10 | Публикуемый контрольный релиз `0.2.0-alpha.3-integrated.1`, документация и SHA-256 | Выполнено | `releases/0.2.0-alpha.3-integrated.1/`, `CHANGELOG.md`, `COMMANDS.md`, `INTEGRATION_REPORT.md`, `README_FIRST.md` |
| 11 | Живая игровая приёмка в окне Minecraft 1.21.1 + выделенный сервер + 2 клиента + SSH Unix-сокет на объединённом JAR | **BLOCKED** | Headless Windows-среда без установленного `.borya-lab/runtime/`, MCPFabric и GUI-автоматизации (подробный чеклист в [NEXT_PROMPT.INTEGRATION.md](NEXT_PROMPT.INTEGRATION.md)) |
| 12 | Живая проверка платных внешних API (Groq / ElevenLabs) и физического микрофона/динамиков | **BLOCKED** | Платные запросы и внешние ключи запрещены без явного разрешения; отсутствует физический аудио-прогон |

---

## Замечания по рабочей копии

- Неотслеживаемый каталог `companion-fabric/logs/` создаётся при запуске JUnit (`SharedConstants`) и намеренно не добавлен в Git.
- Правки не затрагивают `original/`, `main` или исходные тематические ветки.
