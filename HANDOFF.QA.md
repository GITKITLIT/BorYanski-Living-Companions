# HANDOFF.QA — BorYanski: Minecraft QA Lab (Kaggle + Portable Linux)

- **Ветка**: `integration/kaggle-qa-lab`
- **Базовый снимок**: `integration/night-id-cloud` @ `dc591d94b39ca8a248a995cbba637550b4f11732` (`0.2.0-alpha.3-integrated.1`)
- **Канонический Notebook**: [BorYanski_QA_Lab.ipynb](BorYanski_QA_Lab.ipynb) (генерируется и валидируется через [generate_notebook.py](tools/qa/kaggle/generate_notebook.py))
- **Переносимый пакет QA**: [tools/qa/kaggle/](tools/qa/kaggle/__init__.py)
- **Документация**: [docs/KAGGLE_QA_LAB.md](docs/KAGGLE_QA_LAB.md) · [docs/QA_SCENARIOS.md](docs/QA_SCENARIOS.md) · [NEXT_PROMPT.QA.md](NEXT_PROMPT.QA.md)

---

## Состояние критериев P0–P10

| Этап | Статус | Детали и подтверждение |
|---|---|---|
| P0. Правила и аудит Kaggle | **Частично / В процессе** | Проверены Kaggle Terms of Use, `kaggle.com/aup` и Kaggle Notebooks docs (`4 vCPU`, `~30 GB RAM`, `20 GB /kaggle/working`, до 12 ч / 20 мин idle, CPU-first). Реализован [env_check.py](tools/qa/kaggle/env_check.py) с жёсткой блокировкой публичного VNC, туннелей, платных API и неавторизованной загрузки `mcfriend-1.0.0.jar`. Ожидается подключение Chrome (`chrome://inspect/#remote-debugging`) для проверки учётной записи Kaggle в браузере. |
| P1. Приватный Kaggle Notebook | **Шаблон готов / Ожидает загрузки** | Готов параметризованный [BorYanski_QA_Lab.ipynb](BorYanski_QA_Lab.ipynb) (`BRANCH`, `COMMIT_SHA`, `PREBUILT_JAR_PATH`, `ORIGINAL_JAR_PATH`, `SCENARIO`, `MINECRAFT_LANG`, `RESOLUTION`, `GUI_SCALE`, `CLIENT_COUNT`, `CHECK_MODE`, `COMPARE_BASELINE_RUN_ID`). Создание приватного Notebook `BorYanski — Minecraft QA Lab` в аккаунте Kaggle ожидает подключения Chrome DevTools. |
| P2. Воспроизводимое окружение | **Готово (код + unit-тесты)** | [lab_manager.py](tools/qa/kaggle/lab_manager.py) + `scripts/fetch-runtime.py` + `Xvfb`, Mesa `llvmpipe`, PulseAudio `module-null-sink`/`module-remap-source`, `ffmpeg`, [http_stubs.py](tools/qa/kaggle/http_stubs.py). Поддерживает `companion-only` (без закрытого оригинала) и `full-with-original` (при наличии разрешения и совпадении SHA-256). |
| P3–P4. Визуальный контур и API для агентов | **Готово (код + unit-тесты)** | Реализованы `build_mod`, `install_mod`, `start_display`, `start_virtual_audio`, `start_server`, `start_client`, `stop_lab`, `screenshot`, `show_screenshot`, `show_frame_strip`, `press_key`, `hold_key`, `move_mouse`, `click`, `type_text`, `run_command`, `record_video`, `extract_frames`, `collect_logs`, `restart_client`, `run_scenario`, `compare_runs`, `benchmark_scaling`. |
| P5–P7. Библиотека сценариев, GUI-дифф и масштаб | **Готово (код + unit-тесты)** | 9 групп сценариев (`20+` проверок P5) в [scenarios.py](tools/qa/kaggle/scenarios.py), чистый PNG-анализатор / лента кадров / pixel-diff в [qa_metrics.py](tools/qa/kaggle/qa_metrics.py), парсер `/tick query` и замеры `1, 5, 10, 20, 50` Борь. |
| P8–P9. Изоляция `RUN_ID` и GitHub | **Готово (локально)** | Каталог `qa_runs/<RUN_ID>/` + append-only `qa_runs/run_journal.jsonl`, документация, unit-тесты (`5/5 PASS`) и `:tooling-smoke:runBoryaGameTest` (`1/1 PASS`). |
| P10. Живой прогон `0.2.0-alpha.3-integrated.1` на Kaggle и FULL-QA | **BLOCKED (ожидает пользователя)** | Требуется включение `chrome://inspect/#remote-debugging` в Chrome (подключение к авторизованному Kaggle) и решение пользователя по использованию `mcfriend-1.0.0.jar` в приватном облачном окружении. |
