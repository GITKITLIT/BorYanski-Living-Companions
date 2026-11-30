# Библиотека сценариев QA (`BorYanski_QA_Lab`)

Справочник всех воспроизводимых сценариев в [tools/qa/kaggle/scenarios.py](../tools/qa/kaggle/scenarios.py). Сценарии используют только официальные артефакты Minecraft/Fabric, локальные loopback-заглушки `127.0.0.1` и синтетический PCM16 16 kHz WAV (без внешних платных API).

## Пресеты запуска

- `smoke`: `gradle_core`, `gui_matrix`
- `ids_migration`: `gradle_core`, `mod_ids`, `save_migration`, `commands_matrix`
- `cloud_stubs`: `gradle_core`, `cloud_voice_ptt`, `gui_matrix`
- `gui_matrix`: `gui_matrix`
- `multiplayer`: `multi_borya_skills`, `multiplayer_perf`
- `performance`: `multiplayer_perf`
- `full_qa`: полный прогон всех 9 групп (20+ критериев P5 + матрица GUI P6 + масштабирование P7)

## Покрытие матрицы P5 / P6 / P7

| ID сценария | Покрываемые проверки | Требует оригинал `mcfriend.jar` | Примечание при `companion-only` |
|---|---|---|---|
| `gradle_core` | `:companion-core:build`, `:companion-fabric:build`, `compileClientJava`, `remapJar`, `tooling-smoke:test` / `GameTest` | Нет | Проходит целиком в любой среде с JDK 21 |
| `save_migration` | Детерминированная миграция `v1 -> v2`, сохранение выбора/голоса, отказ повреждённого NBT | Нет | Покрывается JUnit + копией тестового мира |
| `cloud_voice_ptt` | Cloud STT (`Groq`/`Vosk`), LLM (`OpenAI`/`Groq`), TTS (`ElevenLabs`/`Piper`), `V` PTT, `[modId]`, субтитры, индикатор `…`, офлайн-мяуканье, лимиты `F8`, аудит утечек UUID | Нет | Работает через loopback HTTP-заглушки и синтетический WAV |
| `gui_matrix` | Настоящие PNG экранов `M`, `K`, `G`, `R`, `F8`, Профиль, Инвентарь, HUD (`J`), настройки API/голоса/микрофона, `Help` (если реализован), `ru_ru` + `en_us`, Scale `2`/`3`, `1280x720` + `1920x1080`, strip-кадры анимаций, сравнение версий | Частично (`K`/`R`/сущность требуют оригинала) | Экраны дополнения (`F8`, `M`, `J`, `V`) проверяются без оригинала |
| `mod_ids` | Создание одноимённых Борь (`Botya1`, `Murka2`, `Борянский хан3`), `rename`, `remove` (`retired`), отсутствие UUID | Да (для живой сущности `mcfriend:borya`) | Серверная модель проверена в `gradle_core`; игровой спаун отмечается `BLOCKED`, если нет оригинала |
| `commands_matrix` | Все команды `/boryan`, автодополнение в кавычках, одноразовые Base62-токены | Да (для команд над живой сущностью) | Синтаксис Brigadier проверяется в `gradle_core` |
| `multi_borya_skills` | Несколько Борь, раздельные навыки, 2 клиента (`BoryaQA1` / `BoryaQA2`), отказ чужого владельца, передача, инвентарь/сумка | Да | Без оригинала отмечается `BLOCKED` |
| `lives_revival` | 9 жизней, `sethome`, автоматическое/административное возрождение, архив с сохранением `modId` | Да | Модель жизней и план проверены в `gradle_core` |
| `multiplayer_perf` | Выделенный `127.0.0.1:25578` (`online-mode=false`), 2 клиента, замеры CPU/RAM/TPS/MSPT/GC/времени загрузки, нагрузка `1, 5, 10, 20, 50` Борь | Да | Без оригинала серверный тик без сущностей отмечается `BLOCKED` |
