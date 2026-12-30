# Changelog

## 0.1.0 — 2026-12-30

Первый публичный релиз ChatVoice для Minecraft 26.3 (Fabric, Windows x64).

### Возможности

- Локальная озвучка чата Minecraft без Python в рантайме: Qwen3-TTS-12Hz-1.7B-Base +
  RU-Stress-CF (Q8_0) в отдельном процессе `chatvoice-tts-host` (C++17/ggml), IPC через
  Windows Named Pipes и JNI-мост `chatvoice-ipc.dll`.
- **Voice Studio:** создание голоса из записи WAV/AIFF/MP3/OGG Vorbis/OGG Opus/FLAC
  (локальная конвертация в 24 кГц моно WAV лёгкими Java-декодерами, без FFmpeg), проверка
  качества, опциональный whisper.cpp ASR для транскрипта, тест, переименование, удаление,
  экспорт/импорт ZIP-пакетов голосов.
- 9 встроенных ICL-голосов (Serena, Vivian, Uncle Fu, Ryan, Aiden, Ono Anna, Sohee, Eric,
  Dylan), смена голоса без перезагрузки модели, выбор default-голоса.
- Профили игроков и серверов: голос, вкл/Mute, громкость 0–200% на игрока и глобально;
  отдельные профили для каждого сервера/мира; экспорт/импорт ZIP профиля.
- Универсальный парсер чата (vanilla/ранги/каналы/разделители/форматирование, fallback UUID),
  фильтры длины и запрещённых слов, озвучка своего чата (`speakSelf`), ограниченная очередь
  (1 активный + до 15–25 ожидающих), stop/cancel, `chatvoice-chat-debug.log`.
- 11 экранов UI в тёмной дизайн-системе (RU/EN), внутриигровой picker файлов/папок без
  Swing/AWT, мастер первого запуска, Model Manager с проверкой SHA-256 и ResumableDownload,
  экспорт локальной диагностики в ZIP.
- Кнопка ChatVoice в нижнем ряду маленьких кнопок TitleScreen/PauseScreen (ряд
  центрируется; в Options кнопки нет). Открывает главную страницу ChatVoice; переход из
  паузы сохраняет паузу. Клавиша `J`.
- Warmup после регистрации default-голоса идёт buffered-ICL путём, как реальный чат;
  добавлены latency-логи `queueWaitMs`/`acceptToPlaybackMs` и warmup-логи.
- Выбор backend: auto/CUDA/Vulkan/CPU. CPU/Vulkan runtime, IPC DLL и VC++ runtime DLL
  встроены в JAR; CUDA — опциональный пакет для NVIDIA GTX 10xx–RTX 40xx. RTX 50xx/AMD/Intel —
  Vulkan или CPU. GPU-синтез требует ≥ 6 ГБ total VRAM; `auto` на 6-ГБ GPU требует ещё
  ≥ 4 ГиБ свободной VRAM; при OOM — сессионный fallback на CPU.
- Early-EOS защита: терминальная пунктуация для модели, паддинг референса +0.5 с тишины,
  guard по длительности и повторы с alternate seed для buffered-синтеза.
- Опциональные пакеты: whisper.cpp ASR (транскрипт записей), CUDA runtime, RUAccent
  (экспериментальные русские ударения).

### Исправления и ограничения

- Аудио >30 с жёстко обрезается до 30.0 с с предупреждением; `WavValidator` >30/60 с — warning.
- VorbisSPI удалён (обрезал mono Vorbis); Ogg Vorbis декодируется напрямую через JOrbis.
- 4-ГБ GPU заблокированы для GPU-синтеза (Java + native probe).
- Поддержка: Windows 10/11 x64, Minecraft 26.3, Fabric Loader ≥0.20.1, Fabric API
  0.170.0+26.3, Java 25. Linux/macOS/ARM64, Forge/NeoForge и другие версии Minecraft пока
  не поддерживаются.
- Модели Qwen (~2.37 ГБ) не входят в JAR: скачиваются с Hugging Face
  <https://huggingface.co/ArmchFlow/ChatVoice>.
- M4A/AAC/WMA не поддерживаются (конвертируйте в WAV); CPU-режим медленнее реального времени;
  RUAccent экспериментален; нагрузочные FPS/VRAM-тесты в Minecraft ещё не завершены.

### Лицензии

Код ChatVoice — MIT. Модели и сторонние компоненты имеют собственные лицензии; см.
`LICENSE`, `THIRD_PARTY_NOTICES.md`, `MODEL_LICENSES.md`, `VOICE_ATTRIBUTION.md` и
`documentation/LICENSING.md`.
