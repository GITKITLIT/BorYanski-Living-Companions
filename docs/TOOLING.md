# Инструменты разработки

| Инструмент | Версия/статус | Windows и Minecraft 1.21.1 |
|---|---|---|
| Minecraft / Fabric Loader | `1.21.1` / `0.20.1` | Java 21, Windows/Linux |
| Fabric API | `0.116.15+1.21.1`; SHA-256 `a61a10f730ab8aa45ff42486ee65699e6e51c28a0c168deb161e7d4029473aa3` | Загруженный JAR совпал по SHA-1 с Fabric Maven. `0.116.18` использован в первом smoke. |
| JDK | Azul Zulu `21.0.8+9`, javac/javap/jfr; системный JRE `21.0.13` | Windows/Linux с JDK 21; системной JRE недостаточно для компиляции. |
| Build/test | Gradle `8.12.1`, Loom `1.9.2`, Yarn `1.21.1+build.3`, JUnit `5.11.4` | Wrapper с SHA-256, проект `tooling-smoke` |
| Fabric GameTest | `fabric-gametest-api-v1` из закреплённого Fabric API | Платформенно независимая проверка реального игрового сервера |
| MCPFabric | npm `1.0.1`, мод `1.0.1+1.21.1`, Node `24.22.3` | Windows/Linux, Node >=22.16; два клиента и сервер по именам |
| Windows-MCP | `0.9.0`, Python 3.14+ | Требуется тестовая Windows 10/11; здесь Linux/Xvfb |
| Reverse engineering | Vineflower `1.11.1`, javap 21 и REA Skills | Анализ Java на Windows/Linux, доступ к REA MCP отсутствует |
| GUI | Screenshot, Xvfb `21.1.16`, XTest; ImageGen | Xvfb/XTest для Linux, Screenshot или Windows-MCP для Windows; изображения ImageGen только для дизайна |
| GitHub / Docs | GitHub, Context7, OpenAI Docs доступны как инструменты сессии | Смотрите фактические ограничения в `MCP_SETUP.md`. |
| По необходимости | FFmpeg доступен. WireMock, spark, Blockbench, PyAutoGUI не устанавливались | Добавлять под конкретный этап. Проверять версии MC 1.21.1 для игровых расширений. |

Среди установленных плагинов сессии также доступны Cloud Environment, OpenAI Developers, Context7, Plugin Management и REA Analysis Companion. Системные Skills и проектные Skills описаны в `../SKILLS.md`. Использование локального REA требует отдельного провайдера; текущие анализы Java воспроизводятся через Vineflower/javap.

- [Fabric 1.21.1](https://docs.fabricmc.net/1.21.1/develop/)
- [Yarn 1.21.1](https://maven.fabricmc.net/docs/yarn-1.21.1+build.3/)
- [Gradle Wrapper 8.12.1](https://docs.gradle.org/8.12.1/userguide/gradle_wrapper.html)
