# NEXT_PROMPT.QA — Живой прогон Kaggle QA Lab и FULL-QA

> **GOAL**: Продолжай в ветке `integration/kaggle-qa-lab` (изучи `HANDOFF.QA.md`, `docs/KAGGLE_QA_LAB.md`, `docs/QA_SCENARIOS.md` и `BorYanski_QA_Lab.ipynb`).
>
> 1. Через подключённый браузер (`chrome://inspect/#remote-debugging`) открой авторизованный Kaggle, создай/обнови **один приватный** Notebook `BorYanski — Minecraft QA Lab` из `BorYanski_QA_Lab.ipynb`, настрой Collaborators (при наличии имён участников) без публикации и без раскрытия паролей/токенов.
> 2. Запусти пробный прогон на интегрированной сборке `0.2.0-alpha.3-integrated.1` (`integration/night-id-cloud` @ `dc591d94b39ca8a248a995cbba637550b4f11732`) в `companion-only` режиме (либо `full-with-original`, если пользователь явно разрешил приватно подключить `mcfriend-1.0.0.jar`).
> 3. Подтверди запуск настоящего графического клиента Minecraft 1.21.1 на `Xvfb` + Mesa, получи реальные нечёрные PNG скриншоты (`M`, `F8`, `J`/HUD, `V` PTT, RU/EN, Scale 2/3), видео/полосу кадров анимаций, логи и метрики `TPS`/`MSPT`/`RAM`/`CPU`.
> 4. Выполни FULL-QA по всем доступным пунктам [docs/QA_SCENARIOS.md](docs/QA_SCENARIOS.md), отметь недоступные пункты как `BLOCKED` с точной причиной, исправь выявленные независимые дефекты, обнови `HANDOFF.QA.md`, `README_FIRST.md` и отправь обновлённую ветку `integration/kaggle-qa-lab` на `origin`.
