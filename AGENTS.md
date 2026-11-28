# Borya: Living Companions

Работай по `ROADMAP.md`. Выбирай один незаблокированный срез, веди доказательства в `PROGRESS.md` и обновляй `HANDOFF.md`. Перед изменениями сверяй `ARCHITECTURE.md` и ограничения исходного JAR. `tooling-smoke` — отдельный тестовый мод.

Подключай Skills из `.agents/skills/` по `SKILLS.md`. Любое изменение GUI, HUD, текстуры, модели, уведомления или диалога проходит `borya-visual-testing`. B02 проходит `borya-fabric-development`, `borya-multiplayer-testing`, `borya-persistence` и проверку прав. `borya-roadmap-manager` используется при смене этапа.

Применяй JDK 21, Wrapper, Loom и mappings из `gradle.properties`. Проверяй сигнатуры для Minecraft 1.21.1. `docs/AUTOMATION.md` описывает запуск и сбор доказательств. Записывай точную версию клиента, артефакт, режим сервера, локаль и GUI Scale.

Игровые изменения авторизует сервер. Храни оригинальный JAR локально в `original/`, тестовые миры в `.borya-lab/`. MCPFabric работает на loopback с авторизацией. Windows-MCP и резервный ввод действуют только в тестовом окне. Подключение к выделенному серверу требует официальных игровых сессий. Платные сервисы и публикация артефактов требуют разрешения пользователя.
