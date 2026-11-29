# Озвучка Бори в B13

Боря сначала отправляет владельцу или участнику разговора строку чата, затем озвучивает её. При недоступном синтезе ответ остаётся в чате. Локальная озвучка работает и с короткими запасными ответами, когда провайдер текстового ИИ выключен. Установите одну и ту же версию дополнения на сервер и клиенты.

## Настройки в игре

`/boryan voice <UUID>` показывает имя, постоянный UUID, речь, мяуканье и громкость. Нажмите подчёркнутое значение в чате или введите команду вручную.

| Команда владельца | Действие |
|---|---|
| `/boryan voice <UUID> speech on\|off` | Включает или выключает речь |
| `/boryan voice <UUID> meow on\|off` | Включает или выключает мяуканье |
| `/boryan voice <UUID> volume <0–100>` | Устанавливает громкость |

По умолчанию речь и мяуканье включены, громкость 75%. Состояние хранится в сохранении мира по постоянному UUID. Его можно узнать через `/boryan list`. Дополнительно звук учитывает общую громкость и громкость мирных существ в настройках Minecraft. Три коротких синтезированных мяуканья входят в JAR как ресурсы проекта. Вероятность при приветствии 1/5, пауза между мяуканьями одного Бори 15 секунд.

## Бесплатный Piper на Linux

Установите Piper на машине сервера. Для одиночной игры запустите его на той же машине, что и Minecraft. Загрузка Python-пакета и голосов выполняется один раз. Для дальнейшей работы достаточно loopback.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install 'piper-tts[http]==1.8.0'
mkdir -p voices
base=https://huggingface.co/rhasspy/piper-voices/resolve/7d1912925c997866f80a3948d2122926c87a6058
for voice in ru/ru_RU/dmitri/medium/ru_RU-dmitri-medium en/en_US/joe/medium/en_US-joe-medium; do
  curl -fsSL "$base/$voice.onnx" -o "voices/${voice##*/}.onnx"
  curl -fsSL "$base/$voice.onnx.json" -o "voices/${voice##*/}.onnx.json"
done
(
  cd voices
  sha256sum -c <<'SHA'
9ed9941bac7373f2ec1be36627e0e71a349a59ca5522d4363fd50701db05193a  ru_RU-dmitri-medium.onnx
abf4b998e34045cbd00eaf050de2de620f81ded6eb8b85a24b022a1c2b3f08d2  en_US-joe-medium.onnx
SHA
)
.venv/bin/python -m piper.http_server --host 127.0.0.1 --port 5000 \
  --data-dir "$PWD/voices" -m "$PWD/voices/en_US-joe-medium.onnx"
```

Обе модели однодикторные с частотой 22,05 кГц и размером около 60 МиБ каждая. Репозиторий фиксирует их ревизию, веса устанавливаются отдельно. Piper распространяется по GPL-3.0 и работает отдельным HTTP-процессом. Английский Joe использует датасет CC0 и базовый голос rdh (CC0). Русский Dmitri использует датасет CC0 и базовый голос Hi-Fi TTS, диктор 92 Cori Samuel, CC BY 4.0. При распространении этой версии модели сохраните атрибуцию Hi-Fi TTS и укажите дообучение Dmitri. [Исходный код Piper](https://github.com/OHF-Voice/piper1-gpl) · [HTTP API](https://github.com/OHF-Voice/piper1-gpl/blob/main/docs/API_HTTP.md) · [Dmitri](https://huggingface.co/rhasspy/piper-voices/blob/7d1912925c997866f80a3948d2122926c87a6058/ru/ru_RU/dmitri/medium/MODEL_CARD) · [Joe](https://huggingface.co/rhasspy/piper-voices/blob/7d1912925c997866f80a3948d2122926c87a6058/en/en_US/joe/medium/MODEL_CARD) · [Hi-Fi TTS](https://www.openslr.org/109/)

Параметры процесса Minecraft:

| Переменная | Значение по умолчанию |
|---|---|
| `BORYA_TTS_PIPER_ENDPOINT` | `http://127.0.0.1:5000/synthesize`. Допускается числовой loopback |
| `BORYA_TTS_PIPER_RU` | `ru_RU-dmitri-medium` |
| `BORYA_TTS_PIPER_EN` | `en_US-joe-medium` |
| `BORYA_VOICE_ENABLED` | `true`. При `false` остаётся чат |

Язык выбирается по входной реплике. Синтез использует один рабочий поток и до трёх заданий в очереди. Обработка меняет высоту тона и интонацию, отправляет моно PCM16 на 16 кГц и ограничивает клип восемью секундами. На клиенте один поток воспроизведения и одна ожидающая реплика. Личные реплики обходят аудиокеш. Ядро ограничивает кеш публичных клипов 32 записями и 4 МиБ.

## Опциональный ElevenLabs

Для бесплатной офлайн-озвучки достаточно Piper. ElevenLabs по состоянию на 29 ноября 2026 года указывает для бесплатного плана 10 000 кредитов в месяц. Стоимость в кредитах зависит от модели. Действуют условия некоммерческого использования и правила атрибуции сервиса. Облачная интеграция использует `eleven_multilingual_v2` и пробует Piper при HTTP-ошибке, тайм-ауте или исчерпании локального бюджета. В приёмке используется локальная HTTP-заглушка. [Тарифы](https://elevenlabs.io/pricing) · [Условия](https://elevenlabs.io/terms-of-use) · [Атрибуция](https://help.elevenlabs.io/hc/en-us/articles/13313564601361-Can-I-publish-the-content-I-generate-on-the-platform) · [API](https://elevenlabs.io/docs/api-reference/text-to-speech/convert)

Для включения администратор задаёт `BORYA_TTS_ELEVEN_ENABLED=true`, `BORYA_TTS_ELEVEN_API_KEY`, `BORYA_TTS_ELEVEN_VOICE` (ID голоса) и положительный `BORYA_TTS_ELEVEN_CHAR_LIMIT`. Ключ хранится только на сервере. Бюджет резервируется до запроса и сохраняется в `config/borya-tts-budget` по календарному месяцу UTC. Он учитывает символы, включая попытки с ошибкой, и ограничивает локальные запросы независимо от баланса ElevenLabs.

Игрок вводит `/boryan voice-cloud`, чтобы прочитать, какие данные отправляются. `/boryan voice-cloud on` разрешает отправку текста ответа Бори только до отключения игрока. `/boryan voice-cloud off` отзывает согласие и отменяет текущий звук. Настройки текстового ИИ управляются отдельно.
