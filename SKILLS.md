# Skills проекта

Codex обнаруживает `.agents/skills/*/SKILL.md` из корня. Автоподбор включён. Для явного запуска используйте `$borya-visual-testing` или другое имя из таблицы.

| Skill | Когда применять |
|---|---|
| `borya-fabric-development` | Java, Loom, Yarn, mixin, события, C2S/S2C |
| `borya-ui-ux` | Сценарии, HUD, селектор Бори, фокус и состояние экрана |
| `borya-visual-testing` | Любое видимое изменение, реальные PNG и журнал UI |
| `borya-multiplayer-testing` | Права, независимые клиенты, LAN, отдельный сервер и рестарт |
| `borya-roadmap-manager` | Выбор среза, критерии готовности, блокеры, handoff |
| `borya-game-design` | Игровое поведение, автономия, отношения и баланс |
| `borya-ai-engineering` | LLM, намерения, офлайн, резервирование и ограничение ресурсов |
| `borya-persistence` | UUID, сохранения, идемпотентные миграции, целостность |
| `borya-performance` | Профили тиков, масштабирование, JFR/spark |
| `borya-security` | Права, серверная валидация, секреты, изоляция стенда |
| `borya-voice-engineering` | PTT/STT/TTS, задержки, аудиоформаты и ошибки |
| `borya-release-manager` | Версии, remapJar, содержимое, SHA-256 и проверка релиза |
| `borya-localization` | RU/EN, ключи, параметры и фактическая раскладка |
| `borya-texture-design` | Оригинальные текстуры, модели, UV и проверки в игре |

В облачной среде уже были Skill Creator, Skill Installer, ImageGen, Review Agent и OpenAI Docs. Screenshot установлен из `openai/skills` на коммите `49f948faa9258a0c61caceaf225e179651397431`. Сборка и CI используют минимальный набор. Отдельные GitHub Skills стоит добавлять при появлении проверяемого workflow или PR. ImageGen подходит для концепций и оригинальных ассетов. Доказательства UI берутся из игры.

Проверка новых Skills через `quick_validate.py` из Skill Creator. Для визуального Skill дополнительно выполнен независимый сценарный прогон ограничений выделенного сервера и кастомных элементов GUI.

- [Официальный каталог Codex Skills](https://github.com/openai/skills)
