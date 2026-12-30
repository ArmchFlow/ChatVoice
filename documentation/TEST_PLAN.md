# План тестирования

## Автоматические проверки

- `common-core/scripts/test_core.bat` (JDK 8): **67/67 PASS** — JSON, протокол, профили,
  голоса, ZIP/бандлы, ResumableDownload (Range/пауза/отмена/SHA-256, локальный HTTP-сервер),
  ModelManifest, ChatTextFilter, переносимое хранилище, универсальный парсер чата и
  `wav.long_trim_warning` (31/61 с — warning, не error).
- Локальный аудио-харнесс (`AudioTranscoderTest`, `AudioEdgeTest`, `AudioTrimTest`):
  **7/7 форматов** (WAV, AIFF, MP3, OGG Vorbis, FLAC, OGG Opus `.ogg`/`.opus`) → 24 кГц моно
  PCM16; **9/9 trim/edge-проверок** (31 с все 7 форматов → 30.0 с / 720000 кадров,
  `trimmed=true`, 20-с WAV без обрезки, unsupported M4A, повреждённый MP3). Vorbis
  декодируется напрямую через JOrbis.
- `tests/ui_tour/check_lang.py`: **435 ключей EN=RU, OK**.
- `tests/ui_tour/run_tour.ps1 -Mode selftest`: **17/0 PASS** — навигация, back, toggle,
  dropdown, фильтры min/max, stream gain + конструктор, legacy_voice_alias, runtime_manifest,
  runtime_bundle_resolution, portable_storage, install_totals, gpu_policy (6-ГБ минимум,
  4-ГБ запрет, гибрид), embedded_bootstrap, audio_libs (JLayer/MP3SPI/JOrbis/jFLAC/Concentus,
  WAV→24 кГц, обрезка 31-с WAV), diagnostics_export.
- `run_tour.ps1 -Mode options,title`: кнопок в Options нет; в Title ряд маленьких кнопок
  отцентрирован, кнопка ChatVoice открывает главную страницу. In-world `pausetest`
  (`runClient -PcvQuickPlay=<world>` + `-Dchatvoice.uiTour=pausetest`): кнопка в PauseScreen
  найдена, ряд из 5 кнопок отцентрирован, клик открыл `ChatVoiceScreen`,
  `isPauseScreen()==true`.
- `run_tour.ps1 -Mode installtest`: **PASS** — установка ASR и CUDA (восстановление старых ZIP
  и чистая загрузка с Hugging Face), проверка lock-запрета повторной установки.
- `UiTour` с симуляцией GPU (`CV_TEST_GPU_NAME`): **15/0 PASS** — RTX 50/AMD не получают
  CUDA, `auto`/явный `cuda` уходят на Vulkan, CPU-манифест и runtime согласованы.
- `UiTour deletetest`: **PASS** — удаление `ru-accent` при работающем Host (остановка,
  удаление файлов, перезапуск).
- `gradlew build --offline --no-daemon` для fabric-26.3: **OK**; в JAR встроены CPU/Vulkan
  runtime, VC++ DLL и статический `chatvoice-ipc.dll`; runtime-манифест содержит VC DLL во
  всех трёх пакетах.
- Warmup/латентность: Host запускается с `--warmup-wait-voice-ms 8000`, голос `serena`
  регистрируется до `WARMUP_COMPLETE`; warmup идёт buffered-ICL путём
  (`warmup path=buffered voice=serena refFrames=99`). На тесте Vulkan: warmup 485 мс, первый
  buffered-синтез 447 мс, далее 441/432 мс. `UiTour devicetest` PASS на CUDA.
- Host-набор `tests/test_host_phase2.py` обновлён под текущие встроенные голоса
  (`serena` 99 кадров, `vivian` 121, `aiden` 100); отчёты прогонов пишутся в локальную
  папку `tests/results/` (не входит в git).
- `tests/phase6/run_phase6_cycle.bat` (JDK 8): **17/17 PASS** — цикл Host + CustomVoiceStore +
  VoicePack + ProfileBundle (локальный отчёт `tests/results/phase6_cycle.json`).

## Early-EOS измерения (`tests/eos_diag/run.py`)

- Матрица: 15 фраз × голоса × сиды, buffered-синтез; ASR `faster-whisper medium` (ru, beam 3,
  numpy-подача без PyAV); классификация хвоста `ok/minor_cut/major_cut/empty`.
- Отчёты пишутся в `tests/results/eos_diag_*.json` (локально, не в git).
- Аудио: `<dataDir>/staging/eos_diag/<tag>/wav/`.

## Ручные проверки

- Слух: 9 встроенных голосов, тестовая фраза, громкость 0/50/100/200% и per-player.
- Мультиплеерный чат других игроков; свой чат (`speakSelf`).
- UI-клавиша `J`, все 11 экранов, мастер, Mod Menu, создание голоса из аудио, ASR-кнопка,
  экспорт/импорт ZIP, смена мира/устройства.
- Внутриигровой picker: переход по папкам, диски через «Вверх», выбор файла/папки, Esc;
  кнопка ChatVoice в Title/Pause и сохранение паузы.
- Конвертация MP3/OGG Vorbis/OGG Opus/FLAC/AIFF (включая mono Vorbis), подсказка ~20 с,
  предупреждение и обрезка >30 с, неподдерживаемые M4A/AAC/WMA; чат на реальных серверах
  с `chatvoice-chat-debug.log`; «Экспорт диагностики».
- GPU-политика: 4-ГБ GPU не предлагается; 6-ГБ GPU с free <4 ГиБ — auto→CPU, явный выбор с
  предупреждением; OOM-fallback на CPU.
- Первый запуск на холодном кэше: сравнить `queueWaitMs`, `acceptToPlaybackMs`,
  `PromptBuild`, `Prefill`, `CodecDecode` первых 3 фраз; warmup должен быть
  `voice=serena, buffered=1`.

## Не выполнено

- Тесты других версий Minecraft/лоадеров (портов пока нет); нагрузочные FPS/VRAM-тесты в
  Minecraft; запуск на чистой Windows без установленного VC++ runtime (DLL в комплекте,
  требуется финальный прогон на VM).
- Реальные тесты на большем числе GPU/CPU (RTX 3060 Laptop 6 ГБ, AMD 680M, Intel Arc/iGPU,
  разные CPU); RX 570 4 ГБ должна уходить в CPU.
- Официальная поддержка RTX 50 в CUDA (нужна сборка CUDA 12.8+ и тесты на железе; сейчас
  RTX 50 принудительно идёт через Vulkan).
