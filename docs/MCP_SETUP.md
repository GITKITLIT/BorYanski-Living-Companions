# MCP

## MCPFabric 1.0.1

В стенде Minecraft 1.21.1 нужны Java 21, Fabric Loader `>=0.19.5`, Fabric API и `mcpfabric-1.0.1+1.21.1.jar`. Версия оригинала требует Loader `>=0.15.11`. Стенд закреплён на Loader `0.20.1` и Fabric API `0.116.15+1.21.1`. Версия Loader `0.19.3` из манифеста сборки оригинала ниже минимума MCPFabric.

`lab.py prepare` записывает отдельную конфигурацию для каждого экземпляра. Bridge слушает `127.0.0.1`, `requireAuth=true`, аудит включён. Java использует `-Duser.home` в `.borya-lab/discovery`. Discovery-файлы содержат токены и игнорируются Git. Порт интернета или туннель не нужен.

```powershell
npm install --prefix .borya-lab/mcp --ignore-scripts --save-exact mcpfabric-mcp-server@1.0.1
python scripts/lab-mcp.py list_clients
python scripts/lab-mcp.py get_status --instance BoryaTest1
```

Пакет уже установлен в облаке. Путь к его `dist/index.js` можно задать в `BORYA_MCP_ENTRY` для переиспользования. Для регистрации в Codex укажите тот же `MCPFABRIC_DISCOVERY`, `MCPFABRIC_DATA_DIR` внутри стенда и `MCPFABRIC_MULTI_CLIENT=1`; в PowerShell используйте абсолютные пути. Оставьте `MCPFABRIC_TOKEN` незаданной в режиме multi-client. В каждом запросе явно выбирайте `BoryaTest1`, `BoryaTest2` или `BoryaLabServer` после проверки `list_clients`. Основные порты 25599, 25600 и 25601. Сервер хранит свой порт, клиент может выбрать следующий свободный.

`enableUiControl` и `enableMenuUiControl` активируются только в тестовых клиентах. `get_ui` и `click_widget` работают с зарегистрированными компонентами. У исходного экрана навыков `get_ui` возвращает пустой список. Снимок всё равно показывает экран. Для действий используйте ввод в тестовом окне. Dev-only адаптер нужен лишь для устойчивого автоматизированного сценария, когда уже есть исходники. Он должен хранить UUID и тестовое состояние в отдельном модуле, отключаться вне dev-профиля и отсутствовать в пользовательском JAR.

Оригинал и MCPFabric назначают `K` по умолчанию (`key.mcfriend.skills`, `key.mcpfabric.toggle_ai`, код GLFW 75). Лабораторный профиль оставляет `K` для навыков и назначает выключатель MCPFabric на `F10`. В существующем изолированном профиле измените назначение в Settings → Controls → Key Binds. При записи `options.txt` укажите `version:3955` и проверьте итог из игры. В smoke оба действия проверены отдельно.

- [MCPFabric, официальный README](https://github.com/denfry/mcpfabric)
- [MCPFabric E2E](https://github.com/denfry/mcpfabric/blob/main/docs/TESTING.md)
- [Сборка для 1.21.1](https://modrinth.com/mod/mcpfabric/version/To57LBgN)

## Windows-MCP 0.9.0

Текущий релиз PyPI требует Windows 10/11 и Python `>=3.14`. На Linux используется отдельный Xvfb с авторизацией X11 и `lab-x11-input.py`; Windows-MCP здесь не запускается. На тестовой Windows зарегистрируйте stdio и ограничьте инструменты нужным набором.

```powershell
codex mcp add windows-mcp --env ANONYMIZED_TELEMETRY=false -- uvx windows-mcp@0.9.0 serve --tools Screenshot,Snapshot,Click,Shortcut,ControlStatus
```

Перед действием проверьте окно и снимок. У Minecraft кастомный OpenGL интерфейс, поэтому кнопки могут отсутствовать в дереве Windows Automation. Используйте координаты фактического кадра с учётом DPI и GUI Scale. При проверке на Windows заново сверяйте доступные названия инструментов.

- [README Windows-MCP](https://github.com/CursorTouch/Windows-MCP)
- [PyPI 0.9.0](https://pypi.org/project/windows-mcp/0.9.0/)

## Документация, GitHub и REA

| Сервис | Проверка и назначение |
|---|---|
| Context7 | Подключён в чате и CLI; поиск Fabric API 1.21.1 отработал. Для точной сигнатуры сверяйте Yarn/Fabric Maven. [Документация](https://context7.com/docs/clients/codex) |
| OpenAI Docs MCP | Подключён и проверен чтением документации. Применяйте для B07–B08 и B13–B14. [Документация](https://developers.openai.com/learn/docs-mcp) |
| GitHub | Коннектор читает репозитории. В доступном коннекторе нет создания репозитория. Официальный MCP отклонил `initialize` с имеющимся подключением (`401`), GitHub REST и GraphQL отказали в создании (`403`, `CreateRepository`). Для отдельного CLI сервера нужен разрешённый `GITHUB_PAT_TOKEN`; передавайте его настройками окружения. [GitHub Codex setup](https://github.com/github/github-mcp-server/blob/main/docs/installation-guides/install-codex.md) |
| Reverse Engineering Anything | Skills доступны. Отдельного REA MCP в сессии нет. Для разрешённого Java JAR используются уже доступные Vineflower и javap; установка REA рантайма не нужна для этого этапа. [Документация REA](https://github.com/morluto/rea) |
