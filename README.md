# Borya: Living Companions

Впервые в проекте? Начните с [README_FIRST.md](README_FIRST.md).

Разработка мода-компаньона для Minecraft 1.21.1 на Fabric. `companion-fabric` подключает к оригинальному Боре серверный реестр, команды `/boryan` и экран личных навыков на переназначаемой клавише `M`. Подготовка сборки и игровые проверки описаны в [ROADMAP.md](ROADMAP.md) и [PROGRESS.md](PROGRESS.md).

- [Серверный чат с Борей в 0.2.0-alpha.3](releases/0.2.0-alpha.3/README.md)
- [Играбельная контрольная сборка 0.2.0-alpha.2 и установка](releases/0.2.0-alpha.2/README.md)
- [Инструменты](docs/TOOLING.md) и [настройка MCP](docs/MCP_SETUP.md)
- [Тестовая среда](docs/TEST_ENVIRONMENT.md), [команды стенда](docs/AUTOMATION.md) и [Kaggle / Linux QA Lab](docs/KAGGLE_QA_LAB.md) ([Notebook](BorYanski_QA_Lab.ipynb), [сценарии](docs/QA_SCENARIOS.md))
- [Визуальные проверки](docs/UI_TESTING.md) и [прогресс](PROGRESS.md)
- [Команды `/boryan`](COMMANDS.md)
- [История изменений и состояние рабочего снимка](CHANGELOG.md)
- [Skills](SKILLS.md) и [следующий шаг](HANDOFF.md)

Положите предоставленный `mcfriend-1.0.0.jar` в `original/` для воспроизведения проверок. Он исключён из Git. `tooling-smoke` содержит самостоятельный проверочный мод и JUnit/GameTest.
