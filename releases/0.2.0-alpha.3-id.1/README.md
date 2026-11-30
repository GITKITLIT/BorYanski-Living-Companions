# Borya 0.2.0-alpha.3-id.1 (проверочная сборка модовых ID)

[Скачать JAR](boryansk-living-companions-0.2.0-alpha.3-id.1.jar) · [SHA-256](boryansk-living-companions-0.2.0-alpha.3-id.1.jar.sha256)

Отдельная проверочная сборка ветки `feature/night-companion-id` поверх `codex/b14-stt-ptt` (`30d131508ff1cc4ba969105fcb5715edd5851125`) для приёмки постоянных модовых ID (`Botya1`, `Мурка2`, `Борянский хан3`), не пересекающаяся с версией `0.2.0-alpha.3-b14-ptt`.

1. Используйте Minecraft Java 1.21.1, Java 21, Fabric Loader 0.20.1, Fabric API 0.116.15+1.21.1 и собственную локальную копию `mcfriend-1.0.0.jar` (в публикуемые файлы оригинал и секреты не включены).
2. Установите одинаковый JAR `0.2.0-alpha.3-id.1` на клиент и сервер.
3. При загрузке старого мира версии `1` сохранение автоматически перейдёт на версию `2` с детерминированным назначением постоянных модовых ID и единым глобальным счётчиком мира.
4. Документация команд: [COMMANDS.md](../../COMMANDS.md) · Контракт: [COMPANION_ID_CONTRACT.md](../../docs/COMPANION_ID_CONTRACT.md) · Интеграция веток: [INTEGRATION.ID.md](../../INTEGRATION.ID.md) · Отчёт: [NIGHT_REPORT.ID.md](../../NIGHT_REPORT.ID.md).

- **Исходный коммит сборки**: `ce9a7fb` (ветка `feature/night-companion-id`)
- **Размер JAR**: `618147` байт
- **SHA-256**: `1c9cd0f2af55c6b33c8219561f3c9ccbc8776f00147313bea72c2b66c44c0b0c`
- **Автоматические тесты (`--rerun-tasks`)**: `:companion-core:test` **73 / 73**, `:companion-fabric:test` **45 / 45** (`118 / 118`), `:companion-fabric:compileClientJava` **PASS**, `:tooling-smoke:compileJava` **PASS**.
- **Ограничение**: живой интерактивный игровой прогон в окне клиента Minecraft 1.21.1 / LAN не выполнялся в headless-среде (`BLOCKED` в автоматическом шаге) и подлежит финальной ручной приёмке по [NEXT_PROMPT.ID.md](../../NEXT_PROMPT.ID.md).
