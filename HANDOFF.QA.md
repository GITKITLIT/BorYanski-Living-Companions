# HANDOFF.QA — BorYanski: Minecraft QA Lab (Kaggle + Portable Linux)

- **Ветка**: `integration/kaggle-qa-lab`
- **Тестируемая сборка**: `integration/night-id-cloud` @ `dc591d94b39ca8a248a995cbba637550b4f11732` (`0.2.0-alpha.3-integrated.1`, SHA-256 `95fcd8ca0610fc99c69a0ad450400260a93350c22a7ac85fec264da5b2d00ee6`)
- **Приватный Kaggle Notebook**: `BorYanski — Minecraft QA Lab` (<https://www.kaggle.com/code/mrchops/boryanski-minecraft-qa-lab>, **Private**, Quick Save Version #1)
- **Канонический Notebook в Git**: [BorYanski_QA_Lab.ipynb](BorYanski_QA_Lab.ipynb) (генерируется через [generate_notebook.py](tools/qa/kaggle/generate_notebook.py))
- **Переносимый пакет QA**: [tools/qa/kaggle/](tools/qa/kaggle/__init__.py)
- **Документация**: [docs/KAGGLE_QA_LAB.md](docs/KAGGLE_QA_LAB.md) · [docs/QA_SCENARIOS.md](docs/QA_SCENARIOS.md) · [NEXT_PROMPT.QA.md](NEXT_PROMPT.QA.md)

---

## Состояние критериев P0–P10

| Этап | Статус | Детали и подтверждение |
|---|---|---|
| P0. Правила и аудит Kaggle | **DONE** | Проверены Kaggle Terms of Use, `kaggle.com/aup` и Kaggle Notebooks docs (`4 vCPU`, `32098 MB RAM`, `19.5 GiB /kaggle/working`, до 12 ч, CPU-first). [env_check.py](tools/qa/kaggle/env_check.py) жёстко блокирует публичный VNC, внешние туннели, платные API, обход авторизации и неавторизованную загрузку `mcfriend-1.0.0.jar`. |
| P1. Приватный Kaggle Notebook | **DONE** | В аккаунте Kaggle (`mrchops`) импортирован и сохранён приватный Notebook `BorYanski — Minecraft QA Lab` (Version #1, Visibility: **Private**, Collaborators доступны только через Share, без токенов/секретов). |
| P2. Воспроизводимое окружение | **DONE** | В живом контейнере Kaggle (`OpenJDK 21.0.12.1`, Ubuntu/Noble, `Xvfb`, Mesa `llvmpipe`, `PulseAudio`, `xdotool`, `x11-utils`, `ffmpeg`) автоматически скачаны официальные `Minecraft 1.21.1`, `Fabric Loader 0.20.1`, `Fabric API 0.116.15+1.21.1`, `MCPFabric 1.0.1` и выбран пребилд JAR `0.2.0-alpha.3-integrated.1` через `detect_release_jar()`. |
| P3–P4. Визуальный контур и API для агентов | **DONE** | Проверены в живом Xvfb: окно Minecraft (`0x200007`), загрузка 3D-мира с ясным дневным спавном, открытие `M` (`chg=0.854`), `F8` (`chg=0.938`), `G` (`chg=0.956`), `J`/HUD + `V` PTT, запись видео и strip-полоса 8 кадров, а также 2 одновременных клиента (`BoryaQA1` + `BoryaQA2`). |
| P5–P7. Библиотека сценариев и прогон `cloud_stubs` | **DONE** | Пробный прогон `20261130T085002Z-dc591d9-5116dd` (`cloud_stubs`): **4 PASS / 0 FAIL / 0 BLOCKED (100%)** — `live_gui_probe`, `gradle_core`, `cloud_voice_ptt` (5 HTTP-заглушек + HTTP 429), `gui_matrix` (`ru_ru` `1280x720` S2 + `en_us` `1920x1080` S3, без чёрных полей). |
| P8–P9. Изоляция `RUN_ID` и документация | **DONE** | Каталоги `qa_runs/<RUN_ID>/`, append-only `qa_runs/run_journal.jsonl`, переносимая CLI-инструкция и документация в [docs/KAGGLE_QA_LAB.md](docs/KAGGLE_QA_LAB.md), [docs/QA_SCENARIOS.md](docs/QA_SCENARIOS.md), [PROGRESS.md](PROGRESS.md) и [docs/UI_TESTING.md](docs/UI_TESTING.md). Локальные юнит-тесты `test_kaggle_qa_lab.py` **5/5 OK**. |
| P10. Живой FULL-QA на `0.2.0-alpha.3-integrated.1` | **PASS (`companion-only`) / 5 BLOCKED (`mcfriend`)** | Прогон `20261130T120906Z-dc591d9-88da57` (`full_qa`, `CLIENT_COUNT=2`, сохранён в Version #1): **6 PASS / 0 FAIL / 5 BLOCKED**: `live_gui_probe` PASS, `gradle_core` PASS (включая полный JUnit и `:tooling-smoke:runBoryaGameTest`), `save_migration` PASS, `gui_matrix` PASS (`ru_ru` `1280x720` S2 + `en_us` `1920x1080` S3), `cloud_voice_ptt` PASS (5 HTTP-вызовов `/openai/v1/models`, `/v1/models`, `/v2/voices`, `/v1/user/subscription` + HTTP 429, `raw_uuid_leaked=False`, `secret_leaked=False`), `dual_client_loopback` PASS (`BoryaQA1` + `BoryaQA2` на `127.0.0.1:25578`, `avg_mspt=32.6`, `p95_mspt=61.4`, `tps=20.0`, сервер RSS `1081.3 MB`, клиенты `1320.1 MB` / `1343.6 MB`). Пять сценариев (`mod_ids`, `multi_borya_skills`, `lives_revival`, `commands_matrix`, `multiplayer_perf`) закономерно **BLOCKED** без закрытого `mcfriend-1.0.0.jar`; `compare_runs` для старого `20261130T085002Z` вернул `BLOCKED` из-за сброса диска после таймаута прошлой Draft-сессии (`Persistence: No persistence`). |

---

## Что остаётся открытым / BLOCKED

1. **Сценарии с живой сущностью `mcfriend:borya`** (`mod_ids`, `multi_borya_skills`, `lives_revival`, `commands_matrix`, масштабирование `1/5/10/20/50` в `multiplayer_perf`): требуют локального или явно разрешённого приватного `original/mcfriend-1.0.0.jar`. Запускайте на выделенном Linux-стенде через `python3 -m tools.qa.kaggle.cli run --original-jar original/mcfriend-1.0.0.jar --authorize-original-jar --scenario full_qa --clients 2 --accept-eula`.
2. **Визуальный pixel-diff между двумя прогонами в одной сессии (`compare_runs`)**: в `20261130T120906Z` базовый `20261130T085002Z` уже отсутствовал на `/kaggle/working` из-за режима `No persistence`; для diff передавайте `COMPARE_BASELINE_RUN_ID` от сохранённого в той же сессии/Persistence прогона.
3. **Платное облако (Groq/ElevenLabs) и физическое аудио**: требуют явного разрешения пользователя и физического/локального микрофона.
