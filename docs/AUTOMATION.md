# Автоматизация

Запускайте из корня с Python 3.11+ и JDK 21. На Windows замените `python3` на `py -3` или `python`. Все изменяемые данные находятся в `.borya-lab`. Оригинальный JAR берётся из `original/` с проверкой SHA-256.

```text
python3 scripts/fetch-runtime.py --assets
python3 scripts/lab.py build
python3 scripts/lab.py junit
python3 scripts/lab.py gametest
python3 scripts/lab.py world
python3 scripts/lab.py start server --accept-eula
python3 scripts/lab.py start client1
python3 scripts/lab.py start client2
```

`--accept-eula` используйте с явным согласием на условия для этой тестовой установки. Запускайте `start` в отдельных терминалах. Два `start client*` создают локальные профили для одиночных сценариев и проверки bridge. Для подключения к серверу с `online-mode=true` используйте официальный лаунчер, два отдельных игровых профиля с законными сеансами и игровые папки, подготовленные `lab.py prepare client1/client2`. Поставьте JVM-параметр `-Duser.home=<путь к .borya-lab/discovery>` для обнаружения MCP, сохранив штатные аргументы запуска лаунчера. Не запускайте лаунчер и `lab.py start` над одним профилем одновременно.

| Операция | Команда |
|---|---|
| Проверить bridge | `python3 scripts/lab-mcp.py list_clients` |
| Создать двух тестовых Борь | `python3 scripts/lab.py fixtures --count 2` |
| Добавить тестовый уровень и очки | `python3 scripts/lab.py experience --count 3` |
| Проверить открытый экран навыков | `python3 scripts/lab.py skills --instance client1` |
| Записать состояние | `python3 scripts/lab.py save` |
| Сверить сохранение | `python3 scripts/lab.py verify-save` до/после проверенного рестарта; сравнить UUID и баланс |
| Снимок видимого окна игры | `python3 scripts/lab.py screenshot client1 test-environment/evidence/B01/case.png` |
| Логи | `python3 scripts/lab.py logs server` или `logs client1` |
| Нагрузка | `python3 scripts/lab.py load --count 24` в новом стенде, `tick query` до/после прогрева, профиль JFR для p95 |
| Проверенная сборка стенда | `python3 scripts/lab.py release` |
| Остановить запущенный через lab.py экземпляр | `python3 scripts/lab.py stop server` или `stop client1` / `stop client2` |

Для завершения клиента сначала сохраните и выйдите из мира. Для сервера менеджер отправляет `stop` в stdin и ждёт сброса состояния. Он работает только со своим дочерним процессом. Внешние лаунчеры закрывайте штатной командой или через их интерфейс.

Тестовые команды `fixtures`, `experience`, `load`, `save` посылаются только названному `BoryaLabServer`. Нагрузочный режим использует `NoAI` и проверяет нагрузку множества сущностей. Для нагрузки поведения нужен отдельный сценарий с активным ИИ.

Для X11 используйте `DISPLAY` и `BORYA_LAB_DISPLAY` выделенного Xvfb, его `XAUTHORITY`, затем `xwininfo -root -tree` и `scripts/lab-x11-input.py --window <id> --key k` или `--click <x> <y>`. Координаты берите из свежего игрового PNG. Для элементов, которые зависят от отрисованного наведения, сначала используйте `--move <x> <y>` и проверьте подсказку. Сценарий исходного экрана запускается в `Borya B01 Test` после открытия навыков на `K`.

Тестовые отчёты JUnit хранятся в `tooling-smoke/build/test-results/test/`, GameTest — в `.borya-lab/gametest/report.xml`. `release` создаёт только тестовый JAR в `.borya-lab/artifacts/`. Конфигурация пользовательского `remapJar` появится после утверждения исходного проекта.

Запуск E2E в мире `Borya B01 Test` с открытыми навыками. Обёртка выбирает discovery конкретного клиента, так как runner MCPFabric 1.0.1 не обрабатывает `MCPFABRIC_INSTANCE` самостоятельно.

```text
python3 scripts/lab.py e2e client2
```

Для первого запуска Wrapper за прокси используйте настройки Java/Gradle, соответствующие доверенному прокси вашей среды. Облачная проверка использовала доверенный CA стенда и прокси для сетевых репозиториев. Эти значения не записаны в репозиторий.
