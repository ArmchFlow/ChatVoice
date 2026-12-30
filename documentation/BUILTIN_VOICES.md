# Встроенные голоса (Этап 5)

## Источник и лицензия

- Спикеры: официальные голоса `Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice` (ревизия
  `0c0e3051f131929182e2c023b9537f8b1c68adfe`, лицензия Apache-2.0):
  `serena`, `vivian`, `uncle_fu`, `ryan`, `aiden`, `ono_anna`, `sohee`, `eric` (sichuan),
  `dylan` (beijing).
- Референсные WAV-записи сгенерированы нами через CustomVoice русским промптом
  (не копии чужих аудиофайлов).
- ICL-профили извлечены production-путём Host (`EXTRACT_VOICE` →
  `qt_extract_voice_ref`) на общей модели `Qwen3-TTS-12Hz-1.7B-Base + RU-Stress-CF` Q8_0.
- WAV-файлы в JAR не входят и в git не коммитятся; в артефакт попадают только профили
  килобайтного размера.

## Текущие дефолтные профили (с 2026-12-26)

Дефолтные встроенные голоса — профили, у которых референс извлечён Host'ом с **+0.5 с
тишины в хвосте** (`refTailSilenceMs=500` в `EXTRACT_VOICE`, +6 кадров RVQ). Причина:
ICL-модель перенимала резкий обрыв референса и обрезала конец фразы (см. sglang-omni
#5076/#5097, faster-qwen3-tts; `TTS_ENGINE_SPEC.md`). Это те же 9 профилей, что раньше
назывались `fixed_*`; префикс и суффикс `(fixed)` убраны, id — базовые (`serena`, `aiden`, …).
Исходные профили без паддинга сохранены в `resources/legacy-voices/` (в JAR не входят,
в UI не регистрируются, только история/сравнение).

Текст референса одинаков для всех голосов (206 байт UTF-8 в `ref.txt`), формат:
`ref.spk` — raw LE float32[2048] (8192 Б), `ref.rvq` — коды 11-bit LSB [K=16, T],
`voice.json` — метаданные и SHA-256 файлов.

## Методика подготовки

Скрипт (не рантайм, Python 3.13): `tools/voice-prep/prepare_builtin_voices.py`.
Использованы CUDA-сборка Host, `faster-qwen3-tts` (только для генерации референсов) и
`faster-whisper medium` (только для ASR-оценки). Полный отчёт текущих профилей:
`tests/results/` (локально, не в git; профили готовились как `fixed_*`, затем promoted в
дефолтные). Отчёт исходных профилей без паддинга — там же.

Для каждого спикера:

1. Генерация русского референса CustomVoice (24 кГц моно PCM16), валидация `VALIDATE_AUDIO`
   (длительность, пик, RMS, clipping, silence, DC, finite).
2. Извлечение ICL-профиля тем же Host, что работает в продукте (с +0.5 с тишины в хвосте
   референса).
3. Регистрация голоса на Host и синтез 11 тестовых фраз: 10 языков модели
   (russian, english, german, french, spanish, italian, portuguese, japanese, korean, chinese)
   + режим `auto` на смешанной ru-en фразе. Seed 43, стриминг.
4. ASR-транскрибация синтеза и расчёт WER (после нормализации текста). Критерий прохождения:
   синтез завершён с EOS и непустым аудио, WER ≤ 0.5.

## Результаты валидации текущих дефолтных профилей (прогон 2026-12-26)

Все 9 голосов прошли проверку 11/11 языков (99 ячеек), WER ≤ 0.5 во всех ячейках;
ru/en — 0.0 у всех.

| Голос | Спикер CustomVoice | Диалект | Кадров ICL (было → стало) | `ref.rvq`, Б | Извлечение, мс | WER ru / en / auto | Худший WER |
|---|---|---|---|---|---|---|---|
| Serena (`serena`) | serena | нет | 93 → 99 | 2178 | 686.5 | 0.0 / 0.0 / 0.2727 | 0.5 (chinese) |
| Vivian (`vivian`) | vivian | нет | 115 → 121 | 2662 | 756.1 | 0.0 / 0.0 / 0.2727 | 0.2727 (auto) |
| Uncle Fu (`uncle_fu`) | uncle_fu | нет | 96 → 102 | 2244 | 623.7 | 0.0 / 0.0 / 0.2727 | 0.5 (chinese) |
| Ryan (`ryan`) | ryan | нет | 104 → 110 | 2420 | 678.0 | 0.0 / 0.0 / 0.2727 | 0.2727 (auto) |
| Aiden (`aiden`) | aiden | нет | 94 → 100 | 2200 | 636.5 | 0.0 / 0.0 / 0.2727 | 0.5 (chinese) |
| Ono Anna (`ono_anna`) | ono_anna | нет | 142 → 148 | 3256 | 918.6 | 0.0 / 0.0 / 0.2727 | 0.5 (chinese/japanese) |
| Sohee (`sohee`) | sohee | нет | 110 → 116 | 2552 | 716.0 | 0.0 / 0.0 / 0.2727 | 0.2727 (auto) |
| Eric (`eric`) | eric | да (sichuan) | 98 → 104 | 2288 | 636.5 | 0.0 / 0.0 / 0.2727 | 0.2727 (auto) |
| Dylan (`dylan`) | dylan | да (beijing) | 100 → 106 | 2332 | 650.0 | 0.0 / 0.0 / 0.1818 | 0.5 (chinese) |

Оговорка о метрике: WER считается по пробельным токенам; для китайского/японского без
сегментации это грубая оценка (строка без пробелов — один «токен»), поэтому 0.5 для zh/ja
нельзя читать как «половина слов неверна». `auto` на смешанной ru-en фразе слабее явного
`russian`; для рабочего режима рекомендуется явный `russian` (в настройках мода по умолчанию
`auto`, язык можно выбрать в UI).

## Артефакты в репозитории

- `resources/default-voices/<id>/{ref.spk,ref.rvq,ref.txt,voice.json}` — текущие дефолтные
  профили (9 шт., с паддингом референса).
- `resources/legacy-voices/<id>/...` + `README.md` — устаревшие исходные профили без
  паддинга (9 шт., в JAR не входят).
- `minecraft-adapters/fabric-26.3/src/main/resources/assets/chatvoice/voices/<id>/...` —
  копии текущих дефолтных профилей, упакованные в JAR мода (9 шт.).
- локальные отчёты `phase5_fixed_voices.json` (метрики WAV, WER, ASR, supported_languages,
  SHA-256) и `phase5_voices.json` (исторический) — `tests/results/` не входит в git.
- `tools/voice-prep/prepare_builtin_voices.py` — воспроизводимый скрипт подготовки.

## Перегенерация

```
python tools/voice-prep/prepare_builtin_voices.py ^
  --customvoice <Qwen3-TTS-1.7B-CustomVoice> ^
  --host-exe native/tts-host/build/cuda/Release/chatvoice-tts-host.exe ^
  --ipc-dll native/ipc-client/build/chatvoice-ipc.dll ^
  --talker "<modelsDir>/qwen3-tts-1.7b-ru-stress/talker-q8_0.gguf" ^
  --tokenizer "<modelsDir>/qwen3-tts-1.7b-ru-stress/tokenizer-q8_0.gguf" ^
  --whisper <faster-whisper-medium>
```

`--skip-generation` переиспользует уже сгенерированные WAV из staging
(`<dataDir>/staging/voices/ref/`). Для CUDA-окружения подготовки в скрипте
отключён cuDNN (`torch.backends.cudnn.enabled = False`): локальный torch/драйвер давали
`cudnnGetLibConfig` ERROR 127; на инференс Host это не влияет. `--id-prefix`/`--display-suffix`
позволяют подготовить альтернативные профили, не перезаписывая дефолтные.

Для новых пользовательских голосов паддинг референса выполняется автоматически в
`EXTRACT_VOICE` (`process_extract`); существующие custom-голоса без исходного WAV нужно
пересоздать, чтобы получить паддинг.
