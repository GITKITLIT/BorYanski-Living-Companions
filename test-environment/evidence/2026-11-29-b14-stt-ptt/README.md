# B14 · локальный голосовой ввод

Базовый снимок B13 Timing — `a2a2b9e781cd9d380faf3b9c0ad82cdebea473b8`. Исходники контрольной сборки B14 — `e8521a330f6e7792ff1a0f3edd241b78b9909b9c`. [Прогон GitHub Actions](https://github.com/GITKITLIT/BorYanski-Living-Companions/actions/runs/46308575984)

## Сборка и JUnit

GitHub Actions собрал Fabric JAR на `ubuntu-24.04`, Java Temurin 21.0.13+2, Gradle 8.12.1. Прошли 47 тестов ядра и 32 теста Fabric. Задание проверило наличие `fabric.mod.json` и исключение оригинального JAR и `tooling-smoke` из артефакта. Дубликаты имени Бори проверяет тест ревизии выбора `A → B → A`. SHA-256 JAR — `115ace6173f26fe4ab1eca01682df122c47bb34a978084e56a11fc0d13ebe821`. [Журнал сборки](https://github.com/GITKITLIT/BorYanski-Living-Companions/actions/runs/46308575984/job/141489501282) · [JAR](../../../releases/0.2.0-alpha.3-b14-ptt/README.md)

## Распознавание WAV без интернета

На Linux `ubuntu-24.04` Piper 1.8.0 с моделью Dmitri синтезировал «Привет. Доброе утро. Как дела?». FFmpeg преобразовал WAV в моно PCM16 16 кГц. Модели установили заранее. Для синтеза и распознавания оставили один интерфейс `lo` в отдельном сетевом пространстве. Vosk 0.3.45 с `vosk-model-small-ru-0.22` дважды вернул «привет доброе утро как дела». Полный локальный HTTP-вызов занял 0,581747 с в предыдущем прогоне и 0,348981 с в контрольном. Замер охватывает подачу готового клипа и получение текста. [Предыдущий прогон WAV](https://github.com/GITKITLIT/BorYanski-Living-Companions/actions/runs/46308282533/job/141488572492) · [Контрольный прогон WAV](https://github.com/GITKITLIT/BorYanski-Living-Companions/actions/runs/46308575984/job/141489501514)

## Открытая игровая приёмка

По уточнению пользователя эти проверки выполняет его команда. В матрицу входят микрофон внутри Minecraft, конфликт `V`, отмена при смене адресата, приватность на двух клиентах, Piper, мяуканье, субтитры и отзывчивость клиента B14. Доказательства B13 на Linux VM приложены к исходному снимку. [Сценарии B14](../../../docs/AUTOMATION.md#b14-голосовой-ввод) · [Доказательства B13](../2026-11-29-b13-dialogue-timing/README.md)
