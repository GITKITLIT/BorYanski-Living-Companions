# Промпт для следующего шага (`feature/night-companion-id`)

Ты продолжаешь приёмку и интеграцию системы постоянных модовых ID в проекте **BorYanski: Living Companions** (Minecraft Java 1.21.1, Fabric, Java 21).

- Репозиторий: `https://github.com/GITKITLIT/BorYanski-Living-Companions`
- Ветка: `feature/night-companion-id` (от `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`)
- Оценка готовности по проверенным JUnit-критериям: **17 из 18 (94 %)**; код, команды, одноразовые токены, пакеты и UI-слой отображения реализованы и собраны, остаётся живой игровой плейтест и последующее слияние с `feature/night-b04-ui-skills` и `feature/night-cloud-api`.

## Обязательно прочитай перед действием
1. `AGENTS.md` и хвост `README_FIRST.md`.
2. `docs/COMPANION_ID_CONTRACT.md` — контракт модовых ID.
3. `HANDOFF.ID.md` и `NIGHT_REPORT.ID.md`.

## Что нужно сделать дальше (по порядку)
1. **Живая визуальная проверка в Minecraft 1.21.1 (`borya-visual-testing`, `borya-multiplayer-testing`)** с JAR `companion-fabric/build/libs/boryansk-living-companions-0.2.0-alpha.3-b14-ptt.jar` (или через `./gradlew :companion-fabric:runClient`):
   - Зарегистрируй/призови нескольких Борь (`Botya`, `Мурка`, `Борянский хан`, `Botya`) и проверь выдачу `Botya1`, `Мурка2`, `Борянский хан3`, `Botya4`.
   - Проверь команды `/boryan select "Борянский хан3"`, `/boryan info`, `/boryan rename`, `/boryan bag`, `/boryan recall`, `/boryan release` (по одноразовому кликабельному токену), `/boryan remove` и `/boryan talk "Борянский хан3" привет`.
   - Открой экраны `K` (навыки/список), `M` (настройки HUD -> Идентификаторы: должны быть только `Модовый ID`, `Декоративное прозвище`, `Скрыт` — без `UUID`), профиль Бори, колесо действий и голосовой PTT (`V`): убедись, что нигде не отображается UUID (включая hover/tooltips/чат).
   - Проверь миграцию реального сохранения мира версии 1 (`version=1` / без `ids`) → перезапуск → сохранность ID и счётчика.
   - Проверь передачу компаньона между двумя игроками (`transfer send / inbox / accept / decline`) на выделенном/офлайн сервере (`.borya-lab/`).
2. **Интеграция с параллельными ветками**:
   - Проверь отсутствие UUID в UI-изменениях ветки `feature/night-b04-ui-skills` и интеграцию `modId` в `feature/night-cloud-api` по `docs/COMPANION_ID_CONTRACT.md`.
   - После всех изменений прогони `./gradlew :companion-core:build :companion-fabric:build :companion-fabric:remapJar`, допиши доказательства в `PLAYTEST.md` / `PROGRESS.md` / `README_FIRST.md`.
