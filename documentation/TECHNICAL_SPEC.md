# Техническая спецификация (сводка)

- Платформа v1.0: Windows 10/11 x64, только клиент; сетевых сервисов нет.
- Minecraft: Fabric 26.3 (Java 25, Fabric Loader 0.20.1, Fabric API 0.170.0+26.3).
  Целевая матрица других версий/лоадеров — `MINECRAFT_VERSION_MATRIX.md` (не завершена).
- Host: C++17 (MSVC), CMake 3.20+, линкуется с upstream qwentts.cpp
  (`f7e9ad57e01b2fb6a3f55785d683e09a19cc0153`), ggml (`9b044a1dabb929ba14444fab3fdff5ddebe067ee`),
  yyjson. C ABI qwen.h v6.
- Улучшение ударений (экспериментально, опционально): RUAccent native-пакет (ONNX Runtime CPU + turbo3.1 модели) в `<dataDir>/accent/ruaccent`; Host расставляет U+0301 перед синтезом для русского/авто текста (кроме форм «звучать»), без пакета — обычный текст. Тумблер — в «Настройках»; удаление пакета при работающем Host останавливает и перезапускает движок. Подробности: `TTS_ENGINE_SPEC.md`.
- Модель: Qwen3-TTS-12Hz-1.7B-Base (rev `fd4b254389122332181a7c3db7f27e918eec64e3`) + RU-Stress-CF
  (`siriusfreak/qwen3-tts-12hz-1.7b-ru-stress-cf`, rev `c16b3af3db3095120efc1ebb73f6522442bcb3b1`)
  merged Q8_0 (β=0.35 LoRA re-merge, этап 4): `talker-q8_0.gguf` 2 079 448 256 Б SHA-256 `bbc740a124a0d71d58e9804c17ab5184fdde9b9464faf888c05657a2ed730466`,
  `tokenizer-q8_0.gguf` 291 150 624 Б SHA-256 `1883beeed99348fc35e23dd225e9082f93f6f8c109330a33d935baa8acdbfd94`.
- Аудио: 24 кГц моно float32 в IPC; S16LE в Minecraft; громкость 0–200% (цифровой gain 0..2,
  жёсткий лимитер ±1.0, `SoundSource.VOICE` + мастер-громкость движка).
- IPC: два Named Pipe на сессию (control JSON uint32-length, audio 32-byte header + float32[]),
  session token, ACL текущего пользователя, `PIPE_REJECT_REMOTE_CLIENTS`, heartbeat 2 с,
  таймауты 5/15 с, очередь аудио 8 МБ, control 4096 событий.
- Синтез: буферизованный или потоковый (`on_chunk`), early-EOS guard (порог 0.85 короткие /
  0.90 длинные; до 4/2 попыток; alternate seeds), `prepare_model_text` (финальная точка),
  `EXTRACT_VOICE` с +0.5 с тишины в референсе.
- Голоса: 9 встроенных ICL-профилей (CustomVoice спикеры, паддинг референса) + custom-голоса
  пользователя (WAV/ASR → `qt_extract_voice_ref` → `CustomVoiceStore`); экспорт/импорт ZIP.
- Конфиг инстанса: `config/chatvoice/settings.json` (UTF-8, атомарная запись) — только
  переносимые параметры без абсолютных путей. Общее хранилище: bootstrap
  `%LOCALAPPDATA%\ChatVoice\storage.json` (`dataDir`, опционально `modelsDir`); по умолчанию
  `dataDir=%LOCALAPPDATA%\ChatVoice\data` (`engine/runtime/{cpu,vulkan}`, `chatvoice-ipc.dll`,
  `models/`, `asr/`, `logs/`, `downloads/`, `staging/`, `exports/`, `voices/custom/`,
  `profiles/servers/`), `modelsDir=<dataDir>/models`. Qwen подключается in-place по SHA-256.
- Runtime-пакеты: CPU (all variants + `GGML_BACKEND_DL`), Vulkan и VC++ runtime DLL
  (`msvcp140.dll`, `msvcp140_1.dll`, `vcruntime140.dll`, `vcruntime140_1.dll`, `vcomp140.dll`)
  встроены в JAR и распаковываются при первом запуске; `chatvoice-ipc.dll` собран со
  статическим CRT. CUDA multi-arch (61-real;75-virtual;80-virtual;86-real;89-real) —
  опциональный пакет только для NVIDIA GTX 10xx–RTX 40xx; RTX 50xx, Maxwell/Volta/P100 и
  старее, а также AMD/Intel получают Vulkan или CPU (CUDA скрыта/заблокирована `GpuPolicy`).
  GPU-синтез требует total ≥ 6 ГиБ VRAM (меньше — полный запрет GPU); `auto` на 6-ГБ+ использует
  GPU только при ≥ 4 ГиБ свободной VRAM и переходит в CPU при отсутствии `vulkan-1.dll`/`nvcuda.dll`.
  Манифест `model_manifest.json` (`kind=runtime-package`,
  относительные пути); URL-ы скачивания указывают на Hugging Face
  (`https://huggingface.co/ArmchFlow/ChatVoice/resolve/main/...`).

Детали: `TTS_ENGINE_SPEC.md`, `FABRIC_26_3.md`, `VOICE_STUDIO.md`, `IPC_PROTOCOL.md`.
