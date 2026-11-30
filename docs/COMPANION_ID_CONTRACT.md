# Контракт постоянных модовых ID Бори (`COMPANION-ID`)

Ветка: `feature/night-companion-id` (проверочная версия `0.2.0-alpha.3-id.1`, база: `codex/b14-stt-ptt` @ `30d131508ff1cc4ba969105fcb5715edd5851125`).  
Ядро: `companion-core/.../CompanionIds.java`, интеграция в `CompanionRegistry.java`, `CompanionSnapshotCodec.java`, `CompanionCard.java`.  
Fabric/сервер: `companion-fabric/.../BoryaCompanionIds.java`, `BoryaCommandConfirmation.java`, пакеты и клиентский слой отображения.  
План слияния и разбор конфликтов с параллельными ветками: [INTEGRATION.ID.md](../INTEGRATION.ID.md).

---

## 1. Главный инвариант

- **Единственный пользовательский идентификатор компаньона в мире** — постоянный модовый ID: `<полное исходное имя><глобальный порядковый номер создания>` (`Botya1`, `Мурка2`, `Борянский хан3`, `Botya4`).
- **Внутренний UUID** (`Companion.id()`, `CompanionCard.companionId()`, UUID-ссылки в сетевых пакетах) используется **только** внутри серверной логики, сохранений, связки с сущностью и протокола пакетов.
- **Запрещено** показывать любые UUID (полные или 8/4-символьные хвосты) в:
  - GUI (`K` навыки, `M` каталог/управление, профиль, колесо действий),
  - HUD и уведомлениях HUD,
  - чате, субтитрах диалога и индикаторах `Thinking` / PTT,
  - командах, ошибках и подсказках автодополнения (`tab-completion`),
  - токенах подтверждения (`release`, `remove`, `legacy import`, `transfer accept/decline`),
  - настройках отображения (`BoryaDisplayId.UUID` удалён).
- Прозвища (`BoryaDisplayId.ALIAS`) и текущее отображаемое имя (после переименования) являются **декоративными** и **не служат ключами разрешения**.

---

## 2. API ядра (`companion-core`)

Все публичные методы `CompanionRegistry` и `CompanionIds` потокобезопасны.

| Задача | Метод / поле | Поведение |
|---|---|---|
| Получить модовый ID | `registry.modId(UUID)` → `Optional<String>` | Всегда возвращает `modId` для зарегистрированного Бори |
| Получить `modId` из карточки | `CompanionCard.modId()` | Присутствует на каждой карточке списка/выбора |
| Разрешить пользовательский ввод | `registry.resolve(String)` → `Optional<UUID>` | Учитывает Unicode NFC, регистр, схлопывание пробелов; **сырой UUID и хвосты UUID отвергаются** |
| Найти компаньона по ID | `registry.findByModId(String)` → `Optional<Companion>` | Удобная обёртка над `resolve` + `find` |
| Подсказки для автодополнения | `registry.suggestModIds(UUID viewer, Filter, String prefix, int limit)` | Ищет по префиксу/нормализованному `modId`, не раскрывает UUID |
| Поиск в каталоге / GUI | `registry.list(UUID viewer, Query, int offset, int limit)` | Фильтрует по `name` и `modId` (UUID больше не участвует в поиске) |
| Снимок и версия | `Snapshot.ids()` (`CompanionIds.State`), `SNAPSHOT_VERSION = 2` | Хранит `lastIssued`, карту `ids`, список `retired` |
| Флаг миграции v1 → v2 | `registry.idsMigrated()` → `boolean` | Истинно после однократного апгрейда старого мира; сбрасывается при повторной загрузке v2 |

### Гарантии генерации и защиты от коллизий
- Единый монотонный 64-битный счётчик на мир (`lastIssued`). Повторное использование номеров или ID невозможно (включая удаление, отказ при создании или перезапуск).
- Защита от коллизии склейки (`Botya1` + `2` vs `Botya` + `12`): если собранный ID совпадает по нормализованному ключу с активным или списанным (`retired`) ID, счётчик продвигается до свободного номера (`Botya1` → `Botya13` и т.п.).
- Переименование, гибель, возрождение, передача другому владельцу, отпускание на волю, смена измерения, усыновлённые дети и рестарт сервера **не меняют** `modId`.
- Защита от подмены невидимыми Unicode-символами: `Companion.normalizeName` отвергает управляющие и невидимые/bidi-символы (`\u200B`, `\uFEFF`, `\u202E`, `\u00AD` и др., сохраняя `\u200D` ZWJ и `\uFE0F` для эмодзи); `CompanionIds.collapse` очищает их при нормализации `resolve`.
- Повреждённые реестры v2 (отстающий счётчик, пропуски в `ids`, дубликаты, управляющие или невидимые символы, ведущие нули, пробел перед суффиксом, пересечение с `retired`, `base > 64`) отвергаются с `IllegalArgumentException` без раскрытия внутренних UUID в сообщении.

---

## 3. Серверный контракт команд и токенов (`companion-fabric`)

### Единый адаптер `BoryaCompanionIds`
- `displayId(registry, companionId)` / `requireModId(registry, companionId)` — безопасное получение модового ID без fallback на UUID.
- `resolve(registry, rawInput)` и `unwrapInput(raw)` — единый разбор как закавыченного (`"Борянский хан3"`), так и незакавыченного аргумента (`Botya1`, trailing `greedyString()`).
- `formatForCommand(modId)` — автоматически заключает в двойные кавычки ID с пробелами, кириллицей или спецсимволами (`"Борянский хан3"`, `"Кот \"Плут\"4"`), оставляя простой ASCII без кавычек (`Botya1`).
- `suggestOwned`, `suggestVisible`, `suggestAll`, `suggestCandidates` — подсказки Brigadier через `formatForCommand`.
- `playerName(server, uuid)` — имя игрока из менеджера / `UserCache` или нейтральное `"offline"` / `"unknown"` (никогда не UUID).

### Безопасные токены подтверждения (`BoryaCommandConfirmation`)
- Операции: `RELEASE`, `REMOVE`, `LEGACY_IMPORT`, `TRANSFER_ACCEPT`, `TRANSFER_DECLINE`.
- Формат токена: 16 символов Base62 (`[0-9A-Za-z]`, криптостойкий `SecureRandom`), непарсибелен как UUID и не содержит срезов UUID.
- Привязка токена к:
  1. актору (`UUID` игрока или внутренний `CONSOLE_ACTOR`),
  2. конкретной активной сетевой сессии (`player.networkHandler`),
  3. типу операции (`Operation`),
  4. целевому компаньону (`companionId`),
  5. ожидаемому состоянию (снимку навыков / контрольной сумме legacy-импорта / `offerId`),
  6. времени жизни (`ttlTicks = 600` по умолчанию, защита от отката тиков и истечения `>= expiresAt`).
- Проверка токена выполняется в постоянном времени (`MessageDigest.isEqual`); токен одноразовый. Для `TRANSFER_ACCEPT` / `TRANSFER_DECLINE` использование одной кнопки инвалидирует парную кнопку этого предложения. При превышении квоты игрока (`64`) или глобального лимита (`1024`) применяется квотированное FIFO-вытеснение без сброса токенов других игроков.

---

## 4. Контракт для GUI/HUD и сетевых пакетов

### Сетевые DTO (`dev.borya.fabric.network.*`)
Все экранные/чат-пакеты передают `modId` рядом с внутренним `UUID`:

| Пакет / запись | Новое поле / изменение |
|---|---|
| `CompanionMenuPackets.Card` | `(UUID id, String modId, String name, String symbol)` + удобный 3-аргументный конструктор fallback |
| `CompanionHudPackets.Card` | `(UUID id, String modId, String name, Status status, int lives, boolean stopped, int healthPercent)` |
| `CompanionProfilePackets.ProfileView` | `(UUID target, String modId, String name, CompanionProfile profile, Optional<EntityReference> portrait)` |
| `CompanionPttPackets.Target` | `(UUID companion, String modId, String name)` |
| `CompanionDialoguePackets.Thinking` | `(UUID turn, UUID companion, String modId, String name)` |
| `CompanionDialoguePackets.speakerLabel` | Принимает `(String name, String modId)` вместо `(String, UUID)`, убран UUID и `HoverEvent` с UUID |

### Клиентский слой (`BoryaDisplayId`, `BoryaHudSettings`)
- Значения `BoryaDisplayId`: `MOD_ID` (по умолчанию), `ALIAS` (декоративное прозвище без UUID), `HIDDEN`.
- Режим `UUID` и метод `shortUuid(UUID)` **удалены полностью**.
- Конфиги от старых версий с `displayId=UUID` автоматически откатываются на `BoryaDisplayId.MOD_ID` при загрузке (`BoryaHudSettings.read`).
- Для простых встраиваний в новые экраны используйте `BoryaDisplayId.formatModId(card.modId())` или `settings.current().displayId().label(card.modId(), card.id())`.

---

## 5. Контракт для параллельных веток (`feature/night-b04-ui-skills`, `feature/night-cloud-api`)

1. **GUI-ветка (`feature/night-b04-ui-skills`)**:
   - Не добавляйте отображение `companion.id()` ни в экраны `K`/`M`, ни в tooltips/HUD/логи игрока.
   - Используйте `card.modId()`, `view.modId()`, `BoryaDisplayId.formatModId(...)` и `BoryaCompanionIds.resolve(...)` для любой адресации из кнопок/полей ввода.
   - Локализационные ключи для опции ID: `screen.boryansk.hud.display_id.mod_id`, `screen.boryansk.hud.display_id.alias`, `screen.boryansk.hud.display_id.hidden` (`display_id.uuid` удалён).
2. **Cloud-ветка (`feature/night-cloud-api`)**:
   - Для внешней/облачной адресации компаньонов и логов используйте `(worldKey/context, modId)` вместо внутреннего `UUID` там, где идентификатор может попасть к пользователю или во внешний промпт/UI.
   - В ветке `origin/feature/night-cloud-api` (`f6e2956`) в `CompanionVoiceSettingsPackets.Reply` и `BoryaApiVoiceSettingsScreen` добавьте `modId`, а в `BoryaPtt`/`BoryaVoice`/`BoryaVoicePlayback`/`BoryaChat` объедините изменения по инструкции в [INTEGRATION.ID.md](../INTEGRATION.ID.md).
