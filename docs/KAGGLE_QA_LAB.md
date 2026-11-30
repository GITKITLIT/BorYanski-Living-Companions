# BorYanski — Minecraft QA Lab (Kaggle & Portable Linux Guide)

Единый переиспользуемый стенд для визуального, функционального, сетевого и нагрузочного тестирования **BorYanski: Living Companions** (`Minecraft Java 1.21.1`, `Fabric Loader 0.20.1`, `Fabric API 0.116.15+1.21.1`, `Java 21`).

---

## 1. Официальные правила Kaggle и ограничения среды (P0)

По правилам [Kaggle Terms of Use](https://www.kaggle.com/terms), [Acceptable Use Policy (`kaggle.com/aup`)](https://www.kaggle.com/aup) и [Kaggle Notebooks Documentation](https://www.kaggle.com/docs/notebooks):

1. **Назначение вычислений и приватность**:
   - Ресурсы Kaggle предоставляются для личного/внутреннего некоммерческого анализа, исследований и ML/AI-разработки (в рамках одной учётной записи без обхода квот и мультиаккаунтинга).
   - **Разрешено (при соблюдении границ)**: интерактивный **приватный** Notebook в рамках одного аккаунта на CPU (~4 vCPU, ~30 ГБ RAM, `/kaggle/working` 20 ГБ, сессия до 12 ч, idle-таймаут ~20 мин, исходящий интернет при подтверждённом номере телефона) для отладки AI-компаньона, локальных модульных/GameTest-проверок и кратковременных визуальных прогонов в изолированном контейнере без внешнего проксирования.
   - **Запрещено правилами платформы (жёстко заблокировано в `env_check.py`)**:
     - запуск публичного игрового сервера, постоянный хостинг, unattended CI/CD фермерство;
     - создание публичных VNC, SSH-туннелей, ngrok/cloudflare-прокси или обход сетевых запретов;
     - криптомайнинг, скрапинг, нарушение лицензий или публикация закрытых/сторонних бинарников (`mcfriend-1.0.0.jar`).
2. **Лицензирование и оригинальный JAR (`P2`)**:
   - `mcfriend-1.0.0.jar` (`SHA-256: b7fbebdf49763d0272e445049c8b7d3add13c35e3fb15f7c3b860263282d7f31`) не включается в Git и не загружается в облако без явного разрешения пользователя.
   - Сборка `companion-fabric` объявляет `"suggests": { "mcfriend": "*" }`, поэтому режим **`companion-only`** запускает Minecraft 1.21.1, экран `F8` ИИ/API, `M`, `J`/HUD, Push-to-Talk, команды `/boryan` и loopback-заглушки STT/LLM/TTS легально и воспроизводимо даже без закрытого оригинала. При наличии разрешения и явном указании `ORIGINAL_JAR_PATH` включается **`full-with-original`**.
3. **Аппаратное ускорение и рендеринг**:
   - Начинайте с **CPU** (`Xvfb` + Mesa software OpenGL `LIBGL_ALWAYS_SOFTWARE=1`, `llvmpipe`). GPU на Kaggle ограничен недельной квотой (~30 ч/нед) и не требуется для проверки GUI/HUD/пакетов/MSPT.
4. **Переносимость на отдельный Linux-сервер**:
   - Если для длительного CI, 24/7 стенда, тяжёлого 50-компаньонного профиля или работы в закрытом контуре с оригинальным JAR платформа Kaggle неподходяща, весь модуль `tools/qa/kaggle/` запускается на любом отдельном Linux x86_64 хосте (Ubuntu/Debian + `openjdk-21-jdk`, `xvfb`, `mesa-utils`, `libgl1-mesa-dri`, `libxtst6`, `x11-utils`, `xdotool`, `ffmpeg`, `pulseaudio-utils`) через CLI без каких-либо правок кода.

---

## 2. Канонический приватный Notebook в Kaggle и инструкция для команды (P1 / P8)

- **Название Notebook**: **`BorYanski — Minecraft QA Lab`** (**Private**, Quick Save Version #1 с сохранённым отчётом FULL-QA).
- **URL в Kaggle**: <https://www.kaggle.com/code/mrchops/boryanski-minecraft-qa-lab> (редактор: `/edit`, внутренний slug после создания: `notebookcf127e5cc2`).
- **Канонический шаблон в GitHub**: [BorYanski_QA_Lab.ipynb](../BorYanski_QA_Lab.ipynb) на ветке `integration/kaggle-qa-lab` (при каждом запуске Ячейка 1 сама подтягивает `origin/integration/kaggle-qa-lab` в `qa_harness`, а тестируемый мод — в изолированный `mod_under_test`).

1. Чтобы обновить шаблон или воссоздать Notebook с нуля: загрузите [BorYanski_QA_Lab.ipynb](../BorYanski_QA_Lab.ipynb) через **File → Import Notebook** в **один приватный** Notebook с точным названием **`BorYanski — Minecraft QA Lab`**.
2. Настройки Notebook (**Settings** справа):
   - **Sharing / Visibility**: обязательно **Private** (никогда не публикуйте публично и не встраивайте пароли/токены).
   - **Collaborators (P8)**: выдавайте доступ разработчикам и агентам исключительно через меню **Share → Collaborators** в Kaggle (read/edit только доверенным участникам).
   - **Accelerator**: **None (CPU)** (`4 vCPU`, `32098 MB RAM`, `19.5 GiB /kaggle/working`, рендеринг через `Xvfb` + Mesa `llvmpipe`). GPU на Kaggle ограничен недельной квотой и не требуется для GUI/HUD/пакетов/MSPT.
   - **Internet**: **On** (для клонирования ветки GitHub, Gradle и официального манифеста Mojang/Fabric; требует подтверждения телефона в аккаунте Kaggle).
3. Параметры запуска в первой кодовой ячейке (без привязки к одной версии):
   - `BRANCH`, `COMMIT_SHA` или `PREBUILT_JAR_PATH` (если `PREBUILT_JAR_PATH == ""` и `BUILD_FROM_SOURCE == False`, `detect_release_jar()` автоматически выбирает JAR по `borya_version` / `mod_version` в `gradle.properties`)
   - `ORIGINAL_JAR_PATH`, `AUTHORIZE_ORIGINAL_JAR` (держите `ORIGINAL_JAR_PATH = ""`, `False` для режима `companion-only`; закрытый `mcfriend-1.0.0.jar` в Git/публичные датасеты не загружать)
   - `SCENARIO` (`smoke`, `ids_migration`, `cloud_stubs`, `gui_matrix`, `multiplayer`, `performance`, `full_qa`)
   - `MINECRAFT_LANG` (`ru_ru`, `en_us`, `both`), `RESOLUTION` (`1280x720`, `1200x760`, `1920x1080`), `GUI_SCALE` (`2`, `3`)
   - `CLIENT_COUNT` (`0`, `1`, `2`), `CHECK_MODE`, `COMPARE_BASELINE_RUN_ID`, `ACCEPT_MINECRAFT_EULA = True`
4. **Рекомендация для агентов при запуске с нуля (`Persistence: No persistence`)**:
   - Для быстрого дымового + облачного/UI-прогона оставьте `SCENARIO = "cloud_stubs"`, `CLIENT_COUNT = 1`.
   - Для полного цикла с Gradle/GameTest и двумя одновременными клиентами задайте `SCENARIO = "full_qa"`, `CLIENT_COUNT = 2` (или вставьте временную ячейку `os.environ["BORYA_QA_SCENARIO"] = "full_qa"; os.environ["BORYA_QA_CLIENTS"] = "2"` перед Ячейкой 1 и удалите её после прогона).
   - Поскольку по умолчанию Persistence выключен, при визуальном сравнении `COMPARE_BASELINE_RUN_ID` указывайте `RUN_ID` из текущей сессии (или с включённой File Persistence).
   - Подтверждённый контрольный прогон FULL-QA в Kaggle: `20261130T120906Z-dc591d9-88da57` (**6 PASS / 0 FAIL / 5 BLOCKED** в `companion-only`; `avg_mspt=32.6`, `p95_mspt=61.4`, `tps=20.0`, 5 вызовов заглушек без утечек UUID/секретов). Подробности в [HANDOFF.QA.md](../HANDOFF.QA.md).

---

## 3. Журнал запусков и изоляция артефактов (P8)

Каждый запуск получает уникальный `RUN_ID` (`YYYYMMDDTHHMMSSZ-<short_sha>-<rand>`):
- Артефакты пишутся строго в `qa_runs/<RUN_ID>/` (`config.json`, `screenshots/`, `frames/`, `videos/`, `metrics/`, `logs/`, `report.md`, `report.json`).
- Общий журнал `qa_runs/run_journal.jsonl` дополняется построчно (append-only), не перезаписывая прогоны других разработчиков/агентов.
- Для сравнения двух версий мода задайте `COMPARE_BASELINE_RUN_ID` (или вызовите `compare_runs(...)` / `cli.py compare`) — формируется pixel-diff PNG и таблица `mean_abs_diff` / `changed_pixel_ratio`.

---

## 4. Запуск на отдельном Linux-сервере без Kaggle

```bash
git clone -b integration/kaggle-qa-lab https://github.com/GITKITLIT/BorYanski-Living-Companions.git
cd BorYanski-Living-Companions
python3 -m tools.qa.kaggle.cli env --check-network
python3 -m tools.qa.kaggle.cli scenarios
python3 -m tools.qa.kaggle.cli run \
  --branch integration/night-id-cloud \
  --sha dc591d94b39ca8a248a995cbba637550b4f11732 \
  --scenario smoke \
  --lang ru_ru \
  --resolution 1280x720 \
  --gui-scale 2 \
  --clients 1 \
  --mode companion-only \
  --accept-eula
```
