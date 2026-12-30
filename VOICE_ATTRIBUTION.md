# Атрибуция встроенных голосов

Девять встроенных голосов ChatVoice — ICL-профили (`ref.spk` float32[2048], `ref.rvq`
11-bit [K=16,T], `ref.txt`, `voice.json`), извлечённые через `chatvoice-tts-host`
(`qt_extract_voice_ref`) из русских референсных записей, сгенерированных моделью
`Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice` (Apache-2.0, ревизия
`0c0e3051f131929182e2c023b9537f8b1c68adfe`) для официальных спикеров:

| ID | Отображаемое имя | Спикер CustomVoice | Диалект |
|---|---|---|---|
| `serena` | Serena | serena | — |
| `vivian` | Vivian | vivian | — |
| `uncle_fu` | Uncle Fu | uncle_fu | — |
| `ryan` | Ryan | ryan | — |
| `aiden` | Aiden | aiden | — |
| `ono_anna` | Ono Anna | ono_anna | — |
| `sohee` | Sohee | sohee | — |
| `eric` | Eric (Sichuan) | eric | sichuan |
| `dylan` | Dylan (Beijing) | dylan | beijing |

- Референсный текст одинаков: «Привет! Я очень рада тебя слышать. Сегодня хорошая погода, и мы
  можем спокойно поговорить о наших планах на вечер.» (206 байт UTF-8).
- Текущие дефолтные профили извлечены с +0.5 с тишины в хвосте референса (early-EOS мера);
  исходные профили без паддинга — `resources/legacy-voices/`.
- WAV-референсы не распространяются и не входят в JAR/git (временные файлы в staging).
- Профили не являются голосами реальных людей; права на модель CustomVoice — Apache-2.0
  (Qwen). Подробности и метрики — `documentation/BUILTIN_VOICES.md`.
