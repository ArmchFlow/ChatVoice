**Русский** | [English](README_EN.md)

<p align="center"><img src="icon.png" width="128" height="128" alt="ChatVoice icon"></p>

# ChatVoice

**Локальная озвучка чата Minecraft голосами, которые выбираете вы.** ChatVoice — клиентский
мод для Fabric 26.3, который читает сообщения чата вслух через Qwen3-TTS на вашем компьютере:
создавайте собственные голоса из коротких записей, назначайте разные голоса и громкость
игрокам и не отправляйте чат или записи в облако.

`Minecraft 26.3` · `Fabric` · `Windows x64` · `Java 25` · `MIT (код)`

## Возможности

- **Голос каждому игроку.** Назначайте голос, Mute и громкость 0–200% отдельно каждому
  игроку; профили хранятся по UUID и отдельно для каждого сервера или мира.
- **Voice Studio.** Создавайте свои голоса из WAV, AIFF, MP3, OGG Vorbis/Opus и FLAC
  (конвертация локальная, без FFmpeg), проверяйте запись, при желании получайте транскрипт
  через whisper.cpp ASR, тестируйте, переименовывайте и экспортируйте голос в ZIP.
- **9 встроенных голосов.** Serena, Vivian, Uncle Fu, Ryan, Aiden, Ono Anna, Sohee, Eric и
  Dylan — готовые ICL-профили, которые можно сразу использовать или заменить своими.
- **Один загруженный модель-контекст.** Смена голоса не перезагружает модель: Host заменяет
  референс голоса (speaker embedding + RVQ-коды + текст) и продолжает работу.
- **Локально и приватно.** Синтез идёт в отдельном процессе `chatvoice-tts-host` (C++17/ggml)
  без Python в рантайме; Minecraft общается с ним через Windows Named Pipes. Нет облачного
  TTS API, подписок и локального веб-сервера.
- **Умный чат.** Универсальный парсер серверных форматов (ранги, каналы, префиксы,
  разделители, fallback по UUID), фильтры длины и запрещённых слов, озвучка своего чата,
  ограниченная FIFO-очередь, stop/cancel и отдельный `chatvoice-chat-debug.log`.
- **Надёжная озвучка.** Buffered-синтез с early-EOS guard (проверка длительности и повторы
  с alternate seed), паддинг референса +0.5 с тишины, терминальная пунктуация для модели и
  warmup после регистрации голоса.
- **Полноценный интерфейс.** 11 экранов в тёмной дизайн-системе, RU/EN локализация,
  внутриигровой picker файлов/папок без Swing/AWT, мастер первого запуска, менеджер моделей
  с SHA-256 и возобновляемой загрузкой, экспорт диагностики в локальный ZIP.
- **Аудио без лишних зависимостей.** WAV/AIFF — Java Sound, MP3 — JLayer/MP3SPI, OGG Vorbis —
  JOrbis, FLAC — jFLAC, OGG Opus — Concentus. FFmpeg не используется.
- **Гибкий backend.** CPU, CUDA и Vulkan; CPU/Vulkan runtime, IPC DLL и VC++ runtime DLL уже
  в JAR. CUDA optional для NVIDIA GTX 10xx–RTX 40xx; RTX 50xx, AMD и Intel идут через
  Vulkan/CPU. GPU-синтез требует минимум 6 ГБ VRAM, 4-ГБ карты полностью уходят в CPU.

## Скриншоты

| Обзор | Игроки |
|---|---|
| ![Обзор ChatVoice](docs/screenshots/showcase/overview.png) | ![Игроки](docs/screenshots/showcase/players.png) |

| Голоса | Voice Studio |
|---|---|
| ![Библиотека голосов](docs/screenshots/showcase/voices.png) | ![Voice Studio](docs/screenshots/showcase/studio.png) |

| Движок | Мастер настройки |
|---|---|
| ![Движок](docs/screenshots/showcase/engine.png) | ![Мастер настройки](docs/screenshots/showcase/setup-wizard.png) |

## Быстрый старт

1. Установите **Minecraft 26.3**, **Fabric Loader ≥ 0.20.1**, **Fabric API 0.170.0+26.3** и
   **Java 25**.
2. Скачайте `chatvoice-fabric-26.3-0.1.0.jar` из
   [GitHub Releases](https://github.com/ArmchFlow/ChatVoice/releases/latest) и положите в
   папку `mods/`.
3. Запустите игру. Мастер первого запуска поможет выбрать папку данных, скачать или
   подключить модель Qwen и настроить движок.
4. Нажмите `J`, чтобы открыть ChatVoice. Кнопка с пиксельной иконкой также находится в
   нижнем ряду маленьких кнопок главного меню и экрана паузы; в Options её нет.

Модели и дополнительные пакеты опубликованы на
[Hugging Face](https://huggingface.co/ArmchFlow/ChatVoice). Модель Qwen (~2.37 ГБ, Q8_0) в
JAR не входит; URL и SHA-256 прописаны в `model_manifest.json`. Подробнее —
[`documentation/INSTALLATION.md`](documentation/INSTALLATION.md).

### Требования

| Компонент | Требование |
|---|---|
| ОС | Windows 10/11 x64 (Linux/macOS/ARM64 пока не поддерживаются) |
| Minecraft | 26.3, Fabric Loader ≥ 0.20.1, Fabric API 0.170.0+26.3 |
| Java | 25 |
| RAM | 16 ГБ рекомендуется; 8 ГБ — на грани (CPU-режим ~6 ГБ) |
| GPU | для GPU-синтеза ≥ 6 ГБ total VRAM; 8 ГБ+ рекомендуется; 4 ГБ — CPU-only |
| Диск | 6–8 ГБ свободно под модель, runtime, загрузки и temp |
| Backend | CPU, Vulkan 1.2+ (16-bit storage), CUDA 12.4 для NVIDIA GTX 10xx–RTX 40xx |

Visual C++ Redistributable устанавливать не нужно — нужные DLL уже в runtime-пакетах и JAR.
На 6-ГБ GPU режим `auto` требует ещё ≥ 4 ГиБ свободной VRAM; явный выбор GPU 6 ГБ+ разрешён
с предупреждением; при OOM выполняется сессионный fallback на CPU.

## Как это работает

```mermaid
flowchart LR
    MC[Minecraft client<br/>Fabric 26.3, Java 25] --> CI[ChatInterceptor]
    CI --> P[ServerChatParser +<br/>PlayerProfileService]
    P --> SC[SpeechController<br/>bounded FIFO queue]
    SC --> HC[HostClient<br/>Java 8 + JNI]
    HC <-->|control + audio<br/>Windows Named Pipes| H[chatvoice-tts-host.exe<br/>C++17, отдельный процесс]
    H --> Q[qwentts.cpp + ggml<br/>Qwen3-TTS 1.7B + RU-Stress Q8_0]
    Q -->|Float32 PCM 24 kHz mono| HC
    HC --> AS[ChatVoiceAudioStream<br/>S16LE + gain 0..200% + limiter]
    AS --> SE[Minecraft SoundEngine<br/>SoundSource.VOICE]
```

### Компоненты

- **`common-core` (Java 8, без Minecraft):** JSON, IPC-протокол, профили серверов/игроков,
  `ModelManifest`, `ResumableDownload` (Range, пауза, SHA-256), ZIP-пакеты голосов/профилей,
  `ChatTextFilter`, переносимое хранилище.
- **`native/ipc-client`:** `chatvoice-ipc.dll` (JNI, overlapped I/O) и Java-обёртки
  `HostClient`/`HostProcessManager`.
- **`native/tts-host`:** C++17 Host. Один `qwen_context` живёт всё время работы; engine-поток
  сериализует init, warmup, `SYNTHESIZE`, `EXTRACT_VOICE` и `VALIDATE_AUDIO`; очереди
  ограничены, аудио и control идут по отдельным pipe.
- **`native/third_party/qwentts.cpp`:** закреплённый upstream `qwentts.cpp` (MIT) + `ggml`
  (MIT); upstream-файлы не изменяются, подключение через CMake hook.
- **`minecraft-adapters/fabric-26.3`:** клиентский адаптер, чат-хук, очередь, звуковой поток и
  Mixin `SoundBufferLibrary`, 11 экранов UI, локализация, менеджер моделей, мастер и
  диагностика.
- **`docs/screenshots`, `resources`:** примеры UI, встроенные голоса, иконки, manifest и
  bootstrap-архивы runtime.

### Синтез и голоса

- Модель: **Qwen3-TTS-12Hz-1.7B-Base + RU-Stress-CF** (β=0.35 merge), Q8_0 GGUF:
  `talker-q8_0.gguf` (~2.08 ГБ) и `tokenizer-q8_0.gguf` (~291 МБ), 24 кГц mono, 10 языков.
- Голос — ICL-профиль: `ref.spk` (speaker embedding), `ref.rvq` (RVQ-коды референса) и
  `ref.text`. 9 встроенных профилей созданы из официальных спикеров Qwen3-TTS CustomVoice
  (Apache-2.0) с паддингом референса +0.5 с тишины; пользовательские голоса создаются через
  `EXTRACT_VOICE`.
- Смена голоса не перезагружает модель. Все фразы чата синтезируются buffered-путём
  (`buffer=true`): early-EOS guard проверяет длительность, при подозрении на ранний EOS
  повторяет синтез с alternate seed; `prepare_model_text` добавляет терминальную пунктуацию.
- Warmup запускается после регистрации default-голоса по `MODEL_READY`
  (`--warmup-wait-voice-ms 8000`) и идёт тем же buffered-ICL путём, что и чат.

### Чат и звук

- `ChatInterceptor` слушает `ClientReceiveMessageEvents.CHAT` и `GAME`/overlay, нормализует
  форматирование и парсит ник/канал/сообщение (`ServerChatParser`). Свой чат можно озвучивать
  через `speakSelf`; сообщения короче/длиннее лимитов и запрещённые слова отфильтровываются.
- `SpeechController` держит FIFO-очередь (1 активный + до 25 ожидающих, по умолчанию 10),
  поддерживает stop/cancel, переключение устройства и OOM-fallback.
- `HostClient` принимает Float32 PCM 24 кГц mono. `ChatVoiceAudioStream` переводит его в
  S16LE, применяет gain 0–200% и limiter. `ChatVoiceSoundInstance` отдаёт звук в
  `SoundEngine` как `SoundSource.VOICE`; Mixin подставляет поток через
  `ChatVoiceStreamRegistry` без реального `.ogg`-файла.
- При нулевой громкости Minecraft звук не запускается, а фраза корректно отбрасывается.

### IPC и безопасность

- Control pipe: JSON-сообщения с `u32 LE` длиной; audio pipe: 32-байтный заголовок `CVA1`
  (requestId, sequence, sampleRate, nSamples, EOS) + Float32 PCM.
- Pipe создаются с DACL только для текущего пользователя, `PIPE_REJECT_REMOTE_CLIENTS`,
  `FILE_FLAG_FIRST_PIPE_INSTANCE`, overlapped I/O. `HELLO` проверяет случайный session token
  constant-time сравнением.
- Heartbeat каждые 2 с; таймауты 5/15 с; audio-очередь ограничена 8 МБ / 4096 кадров,
  control — 4096 сообщениями. Переполнение возвращает `BACKPRESSURE`, а не растит память.
- Сетевых серверов и удалённых inference API нет. Единственная сеть — HTTPS-загрузка
  моделей/пакетов с Hugging Face по `model_manifest.json`.

### Хранилище

- `%LOCALAPPDATA%\ChatVoice\storage.json` — общий bootstrap (`dataDir`, опционально
  `modelsDir`), общий для всех инстансов и версий Minecraft.
- По умолчанию `dataDir=%LOCALAPPDATA%\ChatVoice\data`: `engine/runtime/{cpu,vulkan,cuda}`,
  `chatvoice-ipc.dll`, `models/`, `asr/`, `accent/ruaccent/`, `logs/`, `downloads/`,
  `staging/`, `exports/`, `voices/custom/`, `profiles/servers/`.
- В инстансе: `config/chatvoice/settings.json` (только переносимые настройки без абсолютных
  путей), `config/chatvoice/servers/` (профили), `config/chatvoice/voices/` (кастомные голоса).
- Готовые Qwen-файлы подключаются in-place по SHA-256 без копирования.

### GPU-политика

- `auto`: CUDA для поддерживаемых NVIDIA (GTX 10xx–RTX 40xx) при наличии `nvcuda.dll` и
  runtime; иначе Vulkan GPU с total ≥ 6 ГБ и free ≥ 4 ГиБ; иначе CPU.
- GPU total < 6 ГБ заблокированы для GPU-синтеза в Java и native probe. RTX 50xx, AMD и
  Intel используют Vulkan (если драйвер даёт Vulkan 1.2 + 16-bit storage) или CPU.
- GPU-выбор и предупреждения показываются в «Движке» и мастере; падение по памяти
  переключает сессию на CPU с уведомлением.

## Voice Studio и голоса

1. Откройте **Мастерскую**, выберите аудиофайл (WAV/AIFF/MP3/OGG Vorbis/Opus/FLAC).
2. Файл локально конвертируется в 24 кГц моно PCM16 WAV; длительность >30 с жёстко
   обрезается до 30 с с предупреждением (рекомендуется ~10–30 с чистого голоса).
3. Проверьте качество: тишина, клиппинг, громкость, DC, активная речь. При установленном
   whisper.cpp ASR можно получить транскрипт; ручной ввод всегда доступен.
4. Host извлекает `ref.spk`/`ref.rvq`; голос сохраняется, регистрируется в работающем Host
   без перезапуска и сразу доступен в «Голосах», «Игроках» и как default.
5. Экспорт/импорт голоса — ZIP-пакет; экспорт/импорт серверного профиля — отдельный ZIP с
   проверкой конфликтов и защитой от path traversal.

Встроенные голоса и их атрибуция: [`documentation/BUILTIN_VOICES.md`](documentation/BUILTIN_VOICES.md),
[`VOICE_ATTRIBUTION.md`](VOICE_ATTRIBUTION.md).

## Сборка из исходников

Требования: Windows 10/11 x64, JDK 25 (Fabric Gradle), JDK 8 (common-core/IPC), MSVC Build
Tools, CMake/Ninja; для CUDA/Vulkan — CUDA Toolkit 12.4 и Vulkan SDK. Пути к инструментам не
зашиты: задайте `JAVA_HOME`/`JAVA8_HOME`, `VCVARS`, `CUDA_PATH`/`NVCC`, `VULKAN_SDK`.

```bat
:: common-core + IPC tests (JDK 8)
common-core\scripts\test_core.bat

:: Host
native\tts-host\scripts\build_cuda.bat
native\tts-host\scripts\build_release_cpu.bat
native\tts-host\scripts\build_release_cuda.bat
native\tts-host\scripts\build_release_vulkan.bat

:: Runtime-архивы и манифест
python tools\release\build_runtime_packages.py --stage --install

:: Fabric 26.3 (JDK 25)
set JAVA_HOME=<путь к JDK 25>
cd minecraft-adapters\fabric-26.3
gradlew.bat build --no-daemon
```

Зависимости Gradle кэшируются; при наличии локального кэша можно добавить `--offline`.
Готовый JAR появляется в `minecraft-adapters/fabric-26.3/build/libs/`. Модели в репозиторий
не входят.

## Тестирование

Актуальные локальные проверки:

- `CoreSelfTest` — **67/67 PASS** (протокол, профили, ZIP, загрузчик, парсер чата,
  переносимое хранилище, WAV-валидатор).
- `tests/ui_tour/check_lang.py` — **435 ключей EN=RU, OK**.
- Аудио-харнесс — **7/7 форматов** и **9/9 trim/edge-проверок** (WAV/AIFF/MP3/OGG
  Vorbis/FLAC/OGG Opus, обрезка >30 с).
- `UiTour selftest` — **17/0 PASS**; `devicetest` — PASS (смена backend); in-world
  `pausetest` — PASS (кнопка в PauseScreen, переход в ChatVoice, `isPauseScreen()==true`);
  `installtest`/`deletetest` — PASS.
- `gradlew build --no-daemon` — **BUILD SUCCESSFUL**.
- Исторические Host-отчёты (`CPU smoke`, `CUDA full`, `Vulkan full`, Phase 6, early-EOS)
  сохраняются локально в `tests/results/` (папка не входит в git); актуальный тест-скрипт
  `test_host_phase2.py` обновлён под текущие встроенные голоса (`serena` 99 кадров,
  `vivian` 121, `aiden` 100).

Подробный чек-лист и ручные сценарии: [`documentation/TEST_PLAN.md`](documentation/TEST_PLAN.md).
Тесты — это проверки проекта на тестовом железе, а не гарантия для любой GPU/сборки сервера.

## Ограничения и планы

- Только **Windows 10/11 x64 + Minecraft 26.3 Fabric**; Linux/macOS/ARM64, Forge/NeoForge и
  другие версии Minecraft пока не поддерживаются.
- GPU-синтез — минимум 6 ГБ total VRAM; 8 ГБ+ рекомендуется. AMD/Intel Vulkan и RTX 50 CUDA
  требуют отдельных тестов на железе; CPU-режим существенно медленнее реального времени.
- M4A/AAC/WMA не поддерживаются — конвертируйте в WAV. FFmpeg не встраивается.
- RUAccent (автоударения) — экспериментальный опциональный пакет (~491 МБ).
- Нагрузочные FPS/VRAM-тесты в Minecraft, тесты на большем числе GPU/CPU и порты на другие
  версии/лоадеры ещё впереди.

## Документация

- [`documentation/ARCHITECTURE.md`](documentation/ARCHITECTURE.md) — архитектура и поток данных
- [`documentation/FEATURES.md`](documentation/FEATURES.md) — подробный список возможностей
- [`documentation/INSTALLATION.md`](documentation/INSTALLATION.md) — установка и требования
- [`documentation/TROUBLESHOOTING.md`](documentation/TROUBLESHOOTING.md) — диагностика проблем
- [`documentation/TECHNICAL_SPEC.md`](documentation/TECHNICAL_SPEC.md) — техническая
  спецификация
- [`documentation/TTS_ENGINE_SPEC.md`](documentation/TTS_ENGINE_SPEC.md) — Host, модель,
  early-EOS и замеры
- [`documentation/IPC_PROTOCOL.md`](documentation/IPC_PROTOCOL.md) — IPC-протокол и события
- [`documentation/JAVA_IPC_CLIENT.md`](documentation/JAVA_IPC_CLIENT.md) — Java/JNI IPC-клиент
- [`documentation/FABRIC_26_3.md`](documentation/FABRIC_26_3.md) — Fabric-адаптер, UI, сборка
- [`documentation/VOICE_STUDIO.md`](documentation/VOICE_STUDIO.md),
  [`documentation/BUILTIN_VOICES.md`](documentation/BUILTIN_VOICES.md) — голоса и мастерская
- [`documentation/HARDWARE_COMPATIBILITY.md`](documentation/HARDWARE_COMPATIBILITY.md) —
  совместимость железа и backend-политика
- [`documentation/TEST_PLAN.md`](documentation/TEST_PLAN.md) — тесты и ручные проверки
- [`documentation/RELEASE_PLAN.md`](documentation/RELEASE_PLAN.md) — релизные артефакты
- [`documentation/UX_MODEL_MANAGER.md`](documentation/UX_MODEL_MANAGER.md),
  [`documentation/VOICE_STUDIO_SPEC.md`](documentation/VOICE_STUDIO_SPEC.md),
  [`documentation/UI_REDESIGN.md`](documentation/UI_REDESIGN.md),
  [`documentation/UI_UX_SPEC.md`](documentation/UI_UX_SPEC.md) — UI и UX-спецификации
- [`documentation/MINECRAFT_VERSION_MATRIX.md`](documentation/MINECRAFT_VERSION_MATRIX.md),
  [`documentation/PORTING_PLAN.md`](documentation/PORTING_PLAN.md) — планы портирования
- [`CHANGELOG.md`](CHANGELOG.md) — изменения версии

## Лицензии и благодарности

- Код ChatVoice — **MIT** ([`LICENSE`](LICENSE)).
- Сторонние компоненты (qwentts.cpp, ggml, whisper.cpp, JLayer/MP3SPI/JOrbis/Tritonus/jFLAC,
  Concentus, CUDA/VC++ runtime и др.) — см.
  [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
- Модели и голоса Qwen3-TTS — Apache-2.0; RU-Stress-CF LoRA — Apache-2.0; см.
  [`MODEL_LICENSES.md`](MODEL_LICENSES.md), [`VOICE_ATTRIBUTION.md`](VOICE_ATTRIBUTION.md) и
  [`documentation/LICENSING.md`](documentation/LICENSING.md). Модели не входят в репозиторий
  и скачиваются отдельно.
- **Права на голос:** создавайте и распространяйте голосовые профили только из записей, на
  которые у вас есть разрешение. Не используйте голос для обмана или выдачи себя за других.
