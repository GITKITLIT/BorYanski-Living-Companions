# Промпт для следующего шага (`feature/night-companion-id` / `0.2.0-alpha.3-id.1`)

Ты продолжаешь живую игровую приёмку (P0) и интеграцию системы постоянных модовых ID в проекте **BorYanski: Living Companions** (Minecraft Java 1.21.1, Fabric Loader 0.20.1, Fabric API 0.116.15+1.21.1, Java 21).

- Репозиторий: `https://github.com/GITKITLIT/BorYanski-Living-Companions`
- Ветка ID: `feature/night-companion-id` (проверочный релиз `0.2.0-alpha.3-id.1`, база `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`)
- Готовность по проверенным автоматическим критериям: **19 из 20 (95 %)**. Код, P1-защита безопасности, 118 JUnit-тестов, аудит отсутствия UUID, обновление `COMMANDS.md`, анализ конфликтов `INTEGRATION.ID.md` и артефакт [boryansk-living-companions-0.2.0-alpha.3-id.1.jar](releases/0.2.0-alpha.3-id.1/boryansk-living-companions-0.2.0-alpha.3-id.1.jar) (SHA-256 `1c9cd0f2af55c6b33c8219561f3c9ccbc8776f00147313bea72c2b66c44c0b0c`) готовы.

## Что прочитать перед стартом
1. `AGENTS.md` и последние записи `README_FIRST.md`.
2. `HANDOFF.ID.md` и `NIGHT_REPORT.ID.md`.
3. `INTEGRATION.ID.md` и `docs/COMPANION_ID_CONTRACT.md` (порядок слияния и конфликты с `feature/night-cloud-api` и `feature/night-b04-ui-skills`).

## Следующие задачи (P0 и слияние)
1. **Живой прогон P0 на изолированном стенде Minecraft 1.21.1** (JAR `0.2.0-alpha.3-id.1` + собственная копия `original/mcfriend-1.0.0.jar`, отдельные тестовые миры `.borya-lab/`):
   - Создание одноимённых Борь (`Botya`, `Мурка`, `Борянский хан`, `Botya`) → проверить `Botya1`, `Мурка2`, `Борянский хан3`, `Botya4`.
   - Все команды `/boryan` и автодополнение `Tab` по `modId` (включая пробелы/кириллицу), проверка 0 UUID в чате, подсказках, ошибках, `release`/`remove`/`transfer`/`legacy` кликах.
   - Экраны `M`, `K`, `G`, профиль, каталог, HUD, настройки «Идентификаторы» (только `Модовый ID` / `Декоративное прозвище` / `Скрыт`), PTT `V` и субтитры.
   - Переименование, гибель, возрождение, удаление + создание нового Бори (списанный ID не повторяется), передача между двумя игроками на выделенном/офлайн сервере, рестарт мира и миграция копии старого мира версии 1.
2. **Интеграция веток по `INTEGRATION.ID.md`**:
   - На интеграционной ветке соединить `feature/night-companion-id`, `feature/night-cloud-api` и `feature/night-b04-ui-skills` (подключив `modId` к `CompanionVoiceSettingsPackets.Reply`, `BoryaApiVoiceSettingsScreen` и новым экранам `K`/`M`/Help).
   - После слияния прогнать `./gradlew :companion-core:build :companion-fabric:build :companion-fabric:remapJar` и задокументировать результаты в `PLAYTEST.md`, `PROGRESS.md` и `README_FIRST.md`.
