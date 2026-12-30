# Лицензии моделей и данных

## Qwen3-TTS (Alibaba / Qwen)

- `Qwen/Qwen3-TTS-12Hz-1.7B-Base` — Apache-2.0 (карточка модели Qwen).
- `Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice` — Apache-2.0 (карточка модели Qwen); используется
  только для генерации русских референсных WAV для 9 встроенных спикеров
  (`serena`, `vivian`, `uncle_fu`, `ryan`, `aiden`, `ono_anna`, `sohee`, `eric`, `dylan`).
  WAV в JAR не входят; в JAR лежат производные ICL-профили (`ref.spk`, `ref.rvq`, `ref.txt`,
  `voice.json`) по несколько КБ.
- Токенизаторы/кодек Qwen3-TTS — Apache-2.0 (в составе модели).

## RU-Stress-CF LoRA (`siriusfreak/qwen3-tts-12hz-1.7b-ru-stress-cf`)

- Лицензия адаптера и merged-модели: Apache-2.0 (карточка HF).
- Обучение: ~12 ч русского LibriSpeech (`istupakov/russian_librispeech`, CC-BY-4.0),
  синтетические фразы, озвученные ESpeech-TTS-1 RL-V2 (Apache-2.0). Тексты этих фраз и 24
  референс-клипа ESpeech взяты из `its5Q/biggest-ru-book` (лицензия не указана) через
  разметку Balalaika (Apache-2.0) — см. предупреждение в карточке модели для коммерческого
  использования.
- Детектор ударений meter2 в поставку ChatVoice не входит (исследовательский инструмент).

## Whisper (опциональный ASR)

- `whisper.cpp` — MIT.
- `ggml-small-q8_0.bin` — по данным манифеста MIT (ggerganov/whisper.cpp); загружается только
  по желанию пользователя, в JAR не входит.

## Прочее

- Fabric Loader / Fabric API — Apache-2.0; Minecraft — по EULA Mojang/Microsoft.
- NVIDIA CUDA redistributable DLL — NVIDIA CUDA EULA (локальный runtime-пакет CUDA).
- Полный перечень — `THIRD_PARTY_NOTICES.md`.
