# Архитектура ChatVoice

ChatVoice — клиентский мод для Minecraft (Fabric 26.3, Java 25), который озвучивает чат
локальной моделью Qwen3-TTS в отдельном нативном процессе. Серверный мод не требуется;
голос, текст чата и синтез не покидают компьютер пользователя.

## Поток данных

```text
Minecraft client (Fabric 26.3, Java 25)
  ChatInterceptor (Fabric API chat events)
    -> ServerChatParser (нормализация, ник/канал/сообщение)
    -> PlayerProfileService (голос/громкость/enabled для сервер+UUID)
    -> SpeechController (FIFO-очередь: 1 активный + до maxQueue ожидающих)
         -> HostClient (Java 8, JNI chatvoice-ipc.dll, overlapped I/O)
              | control Named Pipe (JSON, u32 length-prefixed)
              | audio Named Pipe (32-byte header + Float32 PCM)
              v
         chatvoice-tts-host.exe (C++17, отдельный процесс, один qwen context)
           qwentts.cpp (pinned upstream) + ggml + yyjson
           Qwen3-TTS-12Hz-1.7B-Base + RU-Stress-CF, Q8_0 GGUF
             -> PCM float32 24 kHz mono
    <- ChatVoiceAudioStream (float32 -> S16LE, gain 0..2, limiter)
         -> Minecraft SoundEngine (SoundSource.VOICE, synthetic stream id)
```

## Компоненты

| Компонент | Назначение |
|---|---|
| `common-core` (Java 8) | JSON, IPC-протокол, профили игроков/серверов, ModelManifest, ResumableDownload, VoicePack/ProfileBundle, ChatTextFilter, переносимое хранилище |
| `native/ipc-client` | JNI-мост `chatvoice-ipc.dll` (Windows Named Pipes, overlapped I/O) и Java-обёртки `HostClient`/`HostProcessManager` |
| `native/tts-host` | C++17 Host: engine-поток, сериализация init/warmup/synthesis/extract/validate, ограниченные очереди, early-EOS guard, AudioSender/ControlWriter, probe/выбор backend, RUAccent |
| `native/third_party/qwentts.cpp` | Закреплённый upstream `qwentts.cpp` и `ggml`; подключается через CMake hook без изменения upstream-файлов |
| `minecraft-adapters/fabric-26.3` | Fabric-адаптер: чат-хук, очередь, звуковой поток и Mixin, 11 экранов UI, дизайн-система, локализация RU/EN, Model Manager, Voice Studio |
| `resources` | Встроенные голоса (`default-voices`, 9 ICL-профилей), иконки, manifest и bootstrap-архивы runtime |
| `tests`, `tools` | Тесты, диагностика, подготовка голосов, сборка runtime-пакетов |

## IPC и безопасность

- Два Windows Named Pipe на сессию: `control` (JSON-сообщения с `u32 LE` длиной) и `audio`
  (заголовок `CVA1`: версия, flags/EOS, format, channels, requestId, sequence, sampleRate,
  nSamples, затем Float32 PCM).
- Имена pipe и случайный session token передаются Host при запуске; `HELLO` проверяет token
  constant-time сравнением. Pipe создаются с DACL только для текущего пользователя,
  `PIPE_REJECT_REMOTE_CLIENTS`, `FILE_FLAG_FIRST_PIPE_INSTANCE`, overlapped I/O.
- Heartbeat каждые 2 с; таймауты control/audio 5/15 с; очереди ограничены: audio 8 МБ и
  4096 кадров, control 4096 сообщений. Переполнение аудио приводит к `BACKPRESSURE`, а не к
  неограниченному росту памяти.
- Сетевых серверов и удалённого inference API нет. Единственная сетевая активность — HTTPS-
  загрузка моделей/пакетов из опубликованного Hugging Face репозитория по `model_manifest.json`.
- ZIP-пакеты голосов/профилей проверяются на path traversal и конфликты; импорт атомарный.

## Host и модель

- Модель: `Qwen3-TTS-12Hz-1.7B-Base` + RU-Stress-CF LoRA (β=0.35 merge), Q8_0 GGUF
  (`talker-q8_0.gguf` ~2.08 ГБ, `tokenizer-q8_0.gguf` ~291 МБ); 10 языков, 16 codebook-групп,
  выход 24 кГц mono. Модели не входят в JAR и скачиваются/подключаются пользователем.
- Один `qwen_context` живёт всё время работы Host; смена голоса заменяет ICL-профиль
  (`ref_spk_emb`, `ref_codes`, `ref_text`) без перезагрузки модели.
- Голоса: 9 встроенных ICL-профилей (официальные спикеры CustomVoice, референс с паддингом
  +0.5 с тишины), пользовательские голоса из Voice Studio и импортированные ZIP-пакеты.
- Синтез чата идёт buffered-путём (`buffer=true`) с early-EOS guard: короткие/длинные фразы
  проверяются по длительности, при подозрении на ранний EOS выполняются повторы с
  alternate seed; модель получает терминальную пунктуацию через `prepare_model_text`.
- Warmup запускается после регистрации default-голоса по `MODEL_READY`
  (`--warmup-wait-voice-ms 8000`) и выполняет buffered-ICL синтез тем же путём, что и чат.
- `EXTRACT_VOICE` и `VALIDATE_AUDIO`: извлечение голоса из 24 кГц моно WAV, проверка
  громкости/тишины/клиппинга/DC, опциональная транскрибация через whisper.cpp ASR (CPU).

## Backend-политика

- `auto`: CUDA только для поддерживаемых NVIDIA (GTX 10xx–RTX 40xx) при наличии bundle и
  `nvcuda.dll`; иначе Vulkan GPU с total VRAM ≥ 6 ГБ и free ≥ 4 ГиБ; иначе CPU.
- GPU с total VRAM < 6 ГБ заблокированы для GPU-синтеза (Java `GpuPolicy` + native
  `probe.cpp`). Явный выбор GPU 6 ГБ+ разрешён с предупреждением; при OOM — сессионный
  fallback на CPU.
- RTX 50xx, AMD и Intel идут через Vulkan (при наличии Vulkan 1.2 + 16-bit storage) или CPU.
- CPU/Vulkan runtime, `chatvoice-ipc.dll` и VC++ runtime DLL встроены в JAR и
  распаковываются `RuntimeBootstrap`; CUDA — отдельный опциональный пакет.

## Хранилище

- `%LOCALAPPDATA%\ChatVoice\storage.json` — общий bootstrap: `dataDir` (по умолчанию
  `%LOCALAPPDATA%\ChatVoice\data`) и опционально `modelsDir`.
- В `dataDir`: `engine/runtime/{cpu,vulkan,cuda}`, `chatvoice-ipc.dll`, `models/`, `asr/`,
  `accent/ruaccent/`, `logs/`, `downloads/`, `staging/`, `exports/`, `voices/custom/`,
  `profiles/servers/`.
- В инстансе Minecraft: `config/chatvoice/settings.json` — только переносимые настройки без
  абсолютных путей; `config/chatvoice/servers/` — профили игроков; `config/chatvoice/voices/`
  — пользовательские голоса. Qwen-файлы подключаются in-place по SHA-256 без копирования.

## Надёжность и жизненный цикл

- `SpeechController` запускает Host при входе в мир, отслеживает жизненный цикл, показывает
  toast-уведомления, ведёт ограниченную FIFO-очередь, поддерживает stop/cancel, обнаруживает
  закрытие Host и перезапускает/переключает устройство без краша клиента.
- Аудиопоток: worker читает `HostClient.framesFor(id)` (опрос 20 мс), конвертирует Float32
  24 кГц в S16LE, применяет gain 0–200% и limiter, затем отдаёт в Minecraft `SoundEngine`
  через синтетический звук `chatvoice:stream/<n>` и Mixin `SoundBufferLibrary.getStream`.
- Диагностика: host-log, `chatvoice-chat-debug.log` (ограниченный размер), кнопка «Экспорт
  диагностики» собирает локальный ZIP с probe/settings/логами без автоотправки.

## Документы

- `TTS_ENGINE_SPEC.md` — Host, C ABI, early-EOS, замеры.
- `IPC_PROTOCOL.md` — протокол и события.
- `JAVA_IPC_CLIENT.md` — JNI/Java IPC-клиент.
- `FABRIC_26_3.md` — адаптер, UI, сборка.
- `VOICE_STUDIO.md`, `BUILTIN_VOICES.md` — голоса и мастерская.
- `TECHNICAL_SPEC.md`, `FEATURES.md`, `HARDWARE_COMPATIBILITY.md`, `INSTALLATION.md`,
  `TROUBLESHOOTING.md`, `TEST_PLAN.md`, `RELEASE_PLAN.md`, `LICENSING.md`.
