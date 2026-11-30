# Сборки

- [0.2.0-alpha.3-integrated.1 · объединённая контрольная сборка модовых ID + Cloud First](0.2.0-alpha.3-integrated.1/README.md)
- [0.2.0-alpha.3-cloud.5 · Cloud First + денежные лимиты](0.2.0-alpha.3-cloud.5/README.md)
- [0.2.0-alpha.3-id.1 · проверочная сборка постоянных модовых ID](0.2.0-alpha.3-id.1/README.md)
- [0.2.0-alpha.3-b14-ptt · локальный голосовой ввод](0.2.0-alpha.3-b14-ptt/README.md)
- [0.2.0-alpha.3 · серверный чат](0.2.0-alpha.3/README.md)
- [0.2.0-alpha.2](0.2.0-alpha.2/README.md) — контрольная игровая сборка для Minecraft 1.21.1 с личными Борями и настройкой видимого ID.

Команда `python3 scripts/lab.py release` собирает отдельный проверочный мод в `.borya-lab/artifacts/`. Пользовательское дополнение собирается через `./gradlew :companion-fabric:build`. Оригинальный JAR хранится локально в `original/`.
