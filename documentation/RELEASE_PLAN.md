# План и состояние релиза 0.1.0

## Артефакты

- **GitHub Release:** `chatvoice-fabric-26.3-0.1.0.jar` — клиентский мод для Minecraft 26.3;
  внутрь встроены CPU/Vulkan runtime, `chatvoice-ipc.dll` и VC++ runtime DLL
  (`msvcp140*.dll`, `vcruntime140*.dll`, `vcomp140.dll`), поэтому JAR работает без ручной
  установки runtime.
- **Hugging Face:** <https://huggingface.co/ArmchFlow/ChatVoice> — Qwen talker/tokenizer,
  whisper-модель и ASR-архив, runtime-пакеты CPU/Vulkan/CUDA, опциональный RUAccent и
  сопутствующие лицензии/README. URL-ы `resolve/main/...` и SHA-256 прописаны в
  `assets/chatvoice/model_manifest.json`.
- **Runtime-пакеты:**
  - `chatvoice-runtime-cpu-0.1.0.zip` — Host + `ggml.dll`, `ggml-base.dll` и 9 вариантов
    `ggml-cpu-*.dll` (`GGML_BACKEND_DL`, `GGML_CPU_ALL_VARIANTS`, `GGML_NATIVE=OFF`) + VC++ DLL;
  - `chatvoice-runtime-vulkan-0.1.0.zip` — Host + `ggml*.dll` + VC++ DLL;
  - `chatvoice-runtime-cuda-0.1.0.zip` — Host + `ggml*.dll` + CUDA redistributables
    (`cudart64_12.dll`, `cublas64_12.dll`, `cublasLt64_12.dll`) + VC++ DLL; архитектуры
    `61-real;75-virtual;80-virtual;86-real;89-real` (NVIDIA GTX 10xx–RTX 40xx; RTX 50xx,
    Maxwell/Volta/P100 и старее — Vulkan/CPU).
- CUDA-пакет опционален и скачивается через менеджер моделей/мастер; CPU и Vulkan уже в JAR.

## Сборка runtime и упаковка

- `tools/release/build_runtime_packages.py --stage --install` собирает zip-архивы, обновляет
  `model_manifest.json` (`kind=runtime-package`, относительные пути), раскладывает файлы в
  `<dataDir>\engine\runtime\{cpu,vulkan,cuda}` и добавляет VC++ DLL через `vswhere`/`VC_REDIST_DIR`.
- Host: `native/tts-host/scripts/build_release_{cpu,cuda,vulkan}.bat`; upstream `qwentts.cpp` и
  `ggml` закреплены и не изменяются (подключение через CMake hook).
- Fabric-адаптер: `minecraft-adapters\fabric-26.3\gradlew.bat build --offline --no-daemon`
  (JDK 25; общий код собирается с `--release 8`).

## Установка runtime

CPU/Vulkan runtime и `chatvoice-ipc.dll` распаковываются `RuntimeBootstrap` при первом запуске
в `<dataDir>\engine\runtime\{cpu,vulkan}`. CUDA при необходимости кладётся в
`<dataDir>\engine\runtime\cuda\`. Общие пути — в `%LOCALAPPDATA%\ChatVoice\storage.json`;
настройки инстанса `config/chatvoice/settings.json` содержат только переносимые параметры
(`device`: `auto`/`cuda`/`vulkan`/`cpu`).

## Публикация

- GitHub: исходники, подробный двуязычный README, документация, GitHub Release 0.1.0 с JAR.
- Hugging Face: тяжёлые модели и runtime-пакеты.
- Тексты для сторонних каталогов (Modrinth/CurseForge) в публичный репозиторий не входят.

## Известные ограничения / дальнейшие шаги

- Порты Fabric 1.21.1/1.20.1/1.16.5, NeoForge/Forge не завершены; поддержка — только
  Windows x64 + Fabric 26.3.
- RTX 50 идёт через Vulkan (CUDA-пакет без `sm_120`); AMD/Intel Vulkan остаётся
  CONDITIONAL до широких тестов; GPU < 6 ГБ принудительно CPU.
- Нагрузочные FPS/VRAM-тесты в Minecraft и проверка на большем числе GPU/CPU — впереди.
- Официальная поддержка RTX 50 в CUDA потребует отдельной сборки CUDA 12.8+ и тестов на железе.
