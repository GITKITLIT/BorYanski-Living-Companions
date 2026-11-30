# INTEGRATION.ID — План слияния и интеграции постоянных модовых ID (`COMPANION-ID`)

**Ветка ID**: `feature/night-companion-id` (версия сборки `0.2.0-alpha.3-id.1`, база `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`)  
**Проверенные параллельные ветки на `origin`**:
- `origin/feature/night-cloud-api` — проинспектирована полностью до коммита `f6e2956` (`HANDOFF.CLOUD.md`, сборки `cloud.1` / `cloud.2` с `3e18c8a` и новее).
- `feature/night-b04-ui-skills` — **отсутствует на удалённом `origin`** (не опубликована в общий репозиторий; анализ ниже основан на общей базе B14 `30d1315`, контракте UI/навыков и наших точках интеграции).

---

## 1. Рекомендуемый порядок слияния

1. **Шаг 1 — Слить `feature/night-companion-id` первой** в интеграционную ветку (поверх `codex/b14-stt-ptt` @ `30d1315`).  
   Причина: ядро `CompanionIds`, версия снимка `v2`, `BoryaCompanionIds`, одноразовые токены `BoryaCommandConfirmation` и поля `modId` в пакетах задают базовый контракт данных для обоих остальных направлений и не зависят от новых экранов Cloud/UI.
2. **Шаг 2 — Влить `feature/night-cloud-api`** (или разрешить 11 точечных пересечений по матрице ниже).  
   Причина: `companion-core` (`CompanionRegistry`, `CompanionCard`, `CompanionSnapshotCodec`) в Cloud **не затрагивался** — конфликтов в хранении, счётчике и миграции нет вообще; все пересечения локализованы в голосовых/чат-классах `companion-fabric`.
3. **Шаг 3 — Влить `feature/night-b04-ui-skills`**.  
   После слияния подключить `modId` во все новые/перерисованные экраны (`K`, `M`, каталог, колесо, HUD, Help, экраны API) и прогнать сквозной аудит `UuidArgumentType` / `UUID` / `shortUuid` / `Companion*Packets`.

---

## 2. Матрица компонентов и потенциальных конфликтов

| Компонент / файл | Состояние на `feature/night-companion-id` | Состояние на `origin/feature/night-cloud-api` (`f6e2956`) | Риск для `feature/night-b04-ui-skills` | Как разрешать конфликт |
|---|---|---|---|---|
| `CompanionRegistry` | Версия `2`, `CompanionIds`, `resolve`, `modId`, `findByModId`, `suggestModIds`, `list` без UUID, миграция v1→v2, исключения без UUID | Не изменён относительно `30d1315` | Малый (возможен только при добавлении новых полей карточки/навыков) | Взять целиком версию ветки ID; не возвращать поиск по UUID в `list(...)` |
| `CompanionCard` | Добавлено поле `String modId` вторым компонентом record | Не изменён относительно `30d1315` | Средний (если UI-ветка расширяет `CompanionCard` полями состояния/навыков) | Сохранить `String modId` в `CompanionCard` и передавать его из `CompanionRegistry.Entry.card` |
| `CompanionSnapshotCodec` | Сериализация/десериализация `ids` (`CompanionIds.State`), обратная совместимость v1 (`ids == null` / поле отсутствует) | Не изменён относительно `30d1315` | Малый | Сохранить чтение/запись `ids` из ветки ID; новые поля добавлять с дефолтами для v1/v2 |
| `CompanionMenuPackets`, `CompanionHudPackets`, `CompanionProfilePackets` | В `Card` и `ProfileView` добавлено поле `modId` + перегрузки-заглушки совместимости (`modId = ""`) | Не изменены относительно `30d1315` | **Высокий** (экраны `M`/`K`/профиль/HUD читают `Card` и `ProfileView`) | **Всегда передавать `modId` на проводе**; серверные отправители заполняют через `BoryaCompanionIds.requireModId(...)` |
| `CompanionDialoguePackets` | `speakerLabel(String name, String modId)`, `caption(String name, String modId, String reply)`, `Thinking(..., modId, name)` + убран `HoverEvent` с UUID | Временно упрощён до `speakerLabel(String name)` и `caption(String name, reply)`; `Thinking` прежний | Малый | Взять `modId`-версию из ID; убрать временный заглушечный вариант без `modId` |
| `CompanionPttPackets` | `Target(UUID companion, String modId, String name)` + 2-аргументный fallback | Добавлены `AudioInput`, `TranscriptStatus`, `Transcript`, `CHUNK_BYTES`; `Target` прежний | Нет | Объединить: оставить `Target(companion, modId, name)` от ID + `AudioInput`/`Transcript` от Cloud |
| `CompanionVoiceSettingsPackets` (новый в Cloud) | Нет | `Reply(Optional<Values> settings, String name, boolean saved)` (показывает только `name`) | Нет | Расширить `Reply` полем `String modId` (`max CompanionIds.MAX_ID_LENGTH`), заполнять в `BoryaChat.voiceSettings` |
| `BoryaChat.java` | `suggest` предлагает `modId` и `name` через `BoryaCompanionIds.formatForCommand`; `talk` разрешает `BoryaCompanionIds.resolve` до поиска по имени | Новые каналы API/consent/STT/SSH, `finishModelReply`, `voiceSettings`, убрана UUID-подсказка в `suggest` | Малый | Взять сетевую/API логику Cloud + `talk()` и `suggest()` с `modId` из ID; заполнить `modId` в `voiceSettings()` |
| `BoryaVoice.java` | Передаёт `modId` в `Thinking` и fallback `caption` | `configure(...)`, `offline(...)`, `meow(...)`, `meowed` | Нет | Оставить новую логику Cloud (`configure`/`offline`/`meow`) + вставить `BoryaCompanionIds.requireModId` в `Thinking` и `caption` |
| `BoryaPtt.java`, `BoryaPttClient.java`, `BoryaPttReview.java` | `BoryaPtt.start` заполняет `modId`; на клиенте `displayTargetId(target)` и `[%1$s] %2$s` | Потоковый STT-захват (`AudioInput`/`Transcript`), временно выводят только `target.name()` | Средний (если UI менял визуал `BoryaPttReview`) | Оставить STT-поток Cloud + передавать `modId` в `new Target(...)` + вернуть `displayTargetId(target)` и `BoryaDisplayId` в оверлей/ревью |
| `BoryaVoicePlayback.java` | Передаёт `request.modId()` в `speakerLabel`, `caption`, metrics log | Пропуск пустых реплик при офлайн-мяу (`!turn.caption.reply().isBlank()`), фикс `speech && turn.stopAudio` | Нет | Объединить оба изменения: `stopAudio`/blank guard от Cloud + `request.modId()` от ID |
| `BoryaVoiceCommands.java` | `StringArgumentType.string()`, `suggestOwned`, `BoryaCompanionIds.resolve`, 5-аргументная строка с `modId` и clickable edit | Оставил `UuidArgumentType.uuid()` и временно скрыл 2-й аргумент | Средний (если UI/команды чистились в B04) | Взять версию ветки ID целиком (никакого `UuidArgumentType`) |
| `BoryaSkillMenu.java`, `BoryaHud.java`, `BoryaProfileMenu.java` | Передают `card.modId()` и `BoryaCompanionIds.requireModId(...)` в `Card`/`ProfileView` | Не изменены относительно `30d1315` | **Высокий** (логика дерева навыков `K`/`M`, быстрые действия, HUD) | Сохранить передачу `modId` при любом расширении `Details`/`View`/`Card` |
| `BoryaDisplayId.java`, `BoryaHudSettings.java`, `BoryaHudView.java`, `BoryaSkillsScreen.java`, `BoryaProfileScreen.java`, `BoryaWheelScreen.java` | Удалены `BoryaDisplayId.UUID` и `shortUuid`; дефолт `MOD_ID`; автооткат `displayId=UUID -> MOD_ID`; все экраны рисуют `modId` | Не изменены (в ветке Cloud ещё лежат старые `shortUuid`/`UUID` из B14!) | **Высокий** (`B04` перерабатывает `M`, `K`, HUD, Help) | Удалить `BoryaDisplayId.UUID` / `shortUuid` и после слияния B04 убедиться, что новые экраны рисуют только `modId` (`BoryaDisplayId.formatModId(...)` / `display.label(modId, id)`) |
| `BoryaCommands.java`, `BoryaRecall/Release/Remove/Transfer` | Все команды на `modId` + `BoryaCommandConfirmation` (16-символьные Base62 одноразовые токены) | Не изменены (`BoryaCommands` на `30d1315` ещё использует `UuidArgumentType`) | Средний (если перенос команд в GUI вызывает серверную логику) | Взять целиком версии ветки ID |
| `en_us.json`, `ru_ru.json` | Удалён `display_id.uuid`, добавлен `display_id.mod_id`, обновлены подсказки команд/поиска/`chat.boryansk.duplicate` | Добавлены ~75 ключей `screen.boryansk.api.*`; изменены 3 общих ключа (`duplicate`, `ptt.boryansk.target`, `voice.boryansk.settings`) | **Высокий** (много новых ключей GUI/Help/Skills) | Оставить ключи `mod_id` / `chat.boryansk.duplicate` / `ptt.boryansk.target = "[%1$s] %2$s"` / `voice.boryansk.settings` с `modId` от ID + все ключи `api.*` от Cloud + ключи B04; проверить `CommandTranslationsTest` |
| `gradle.properties`, `README_FIRST.md` | `borya_version=0.2.0-alpha.3-id.1` | `borya_version=0.2.0-alpha.3-cloud.2` | Да | Согласовать единый номер версии релиза и сохранить записи обеих веток в конце `README_FIRST.md` |

---

## 3. Инструкция по подключению `modId` к новым сервисам

### Для `feature/night-cloud-api` (поверх `f6e2956`)
1. В `CompanionVoiceSettingsPackets.Reply` добавьте `String modId` (лимит `CompanionIds.MAX_ID_LENGTH`), а в `BoryaChat.voiceSettings(...)` передавайте `BoryaCompanionIds.requireModId(state.registry(), id)`.
2. В `BoryaApiVoiceSettingsScreen.accept(...)` отображайте `packet.name() + " · " + packet.modId()` (и в `tooltip`/подсказке при совпадении имён).
3. В `BoryaPtt.start(...)` заполняйте `modId` при создании `Target`, в `BoryaPttClient` и `BoryaPttReview` используйте `BoryaPttClient.displayTargetId(target)` и формат `ptt.boryansk.target = "[%1$s] %2$s"`.
4. В `BoryaVoice` и `BoryaVoicePlayback` используйте `modId` из ветки ID (`Thinking` + `speakerLabel` + `caption`) поверх новой offline/meow логики Cloud.
5. Не логируйте и не передавайте во внешние LLM/STT/TTS промпты внутренний `Companion.id()`; внешним стабильным идентификатором служит `(world, modId)`.

### Для `feature/night-b04-ui-skills` (`K`, `M`, HUD, Help, перенос команд в GUI)
1. Для всех списков, карточек, тултипов и заголовков экранов используйте `card.modId()`, `view.modId()` и `BoryaDisplayId.formatModId(card.modId())` (или `hudSettings.current().displayId().label(card.modId(), card.id())`).
2. Не добавляйте переключатель или отображение UUID в настройках/отладке (`BoryaDisplayId.UUID` и `shortUuid` должны отсутствовать полностью).
3. Если GUI выполняет действия команд (`rename`, `recall`, `stop`, `release`, `remove`, `transfer`, `grant`, `lives`, `sethome`, `bag`), клиент по-прежнему идентифицирует объект по сетевому `UUID` в C2S-пакетах с серверной проверкой прав (`owned(...)` / `quickTarget(...)`), но **в тексте экранов, диалогах подтверждения и сообщениях об ошибках/успехе показывает исключительно `modId`**.
4. Для перенесённой в GUI операции подтверждения (`release`, `remove`, `transfer`) либо используйте существующие серверные проверки состояния/ревизии на выделенном C2S-пакете, либо опирайтесь на `BoryaCommandConfirmation` — ни один токен подтверждения не должен содержать UUID.
5. После слияния обязательно прогоните полный цикл аудита `git grep` на `UuidArgumentType`, `shortUuid`, `shortId`, `display_id.uuid`, `UUID` в `lang/*.json` и пользовательских строках, а также `./gradlew :companion-core:build :companion-fabric:build :companion-fabric:remapJar`.
