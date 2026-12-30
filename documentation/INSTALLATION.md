# Установка

## Требования

- **ОС:** Windows 10/11 x64 (Linux/macOS/ARM64 пока не поддерживаются).
- **Minecraft:** 26.3, Fabric Loader ≥ 0.20.1, Fabric API `0.170.0+26.3`, Java 25.
- **RAM:** рекомендуется 16 ГБ и больше; 8 ГБ — на грани (CPU-режим потребляет около 6 ГБ).
- **Место на диске:** 6–8 ГБ свободно для модели, runtime, загрузок и временных файлов.
- **GPU:** для GPU-синтеза минимум **6 ГБ total VRAM**; карты 4 ГБ и меньше заблокированы для
  GPU (мод работает через CPU). Рекомендуется 8 ГБ+; `auto` на 6-ГБ карте требует ещё
  ≥4 ГиБ свободной VRAM. Поддерживаемые NVIDIA GTX 10xx–RTX 40xx могут использовать CUDA;
  RTX 50xx, AMD и Intel — Vulkan при наличии Vulkan 1.2 + 16-bit storage, иначе CPU.
- Visual C++ Redistributable устанавливать не нужно: нужные DLL уже в runtime-пакетах и JAR.

## Установка

1. Установите Fabric Loader для Minecraft 26.3 и Fabric API `0.170.0+26.3`.
2. Поместите `chatvoice-fabric-26.3-0.1.0.jar` в папку `mods/` вашего инстанса.
   CPU/Vulkan runtime, `chatvoice-ipc.dll` и VC++ runtime DLL распакуются автоматически при
   первом запуске в общую папку данных.
3. Запустите игру. При первом запуске откроется мастер ChatVoice:
   - папка данных (общая для всех инстансов/версий);
   - модель Qwen (скачать с Hugging Face, указать готовую папку или подключить существующие
     файлы in-place);
   - движок: CPU/Vulkan уже встроены, CUDA — опциональный пакет для NVIDIA;
   - проверка и тестовая фраза.
4. Клавиша `J` открывает главную страницу ChatVoice. Кнопка с пиксельной иконкой также
   находится в нижнем ряду маленьких кнопок главного меню и экрана паузы; в настройках
   Minecraft (Options) кнопки ChatVoice нет.

## Модели и данные

- Qwen Q8_0: `talker-q8_0.gguf` (~2.08 ГБ) и `tokenizer-q8_0.gguf` (~291 МБ), формат
  `qwen3-tts-1.7b-ru-stress`; модели **не входят в JAR**.
- Общий bootstrap-файл: `%LOCALAPPDATA%\ChatVoice\storage.json` (`dataDir`, опционально
  `modelsDir`). По умолчанию `dataDir=%LOCALAPPDATA%\ChatVoice\data`.
- В `dataDir`: `engine/runtime/{cpu,vulkan,cuda}`, `chatvoice-ipc.dll`, `models/`, `asr/`,
  `accent/ruaccent/`, `logs/`, `downloads/`, `staging/`, `exports/`, `voices/custom/`,
  `profiles/servers/`.
- Настройки инстанса: `config/chatvoice/settings.json` (без абсолютных путей).
- Артефакты опубликованы на Hugging Face: <https://huggingface.co/ArmchFlow/ChatVoice>
  (URL и SHA-256 прописаны в `model_manifest.json`, проверяются при загрузке).

## Опциональные пакеты

- **CUDA runtime** — для NVIDIA GTX 10xx–RTX 40xx с подходящим драйвером CUDA 12.4;
  для RTX 50xx недоступен (используйте Vulkan/CPU).
- **Whisper.cpp ASR** — подсказка транскрипта записи в Voice Studio (CPU); ручной ввод
  транскрипта доступен всегда.
- **RUAccent** (~491 МБ) — экспериментальное расставление русских ударений; включается
  в настройках после установки пакета.

## Первый запуск и проверка

- Host загружает модель, ждёт регистрации default-голоса и выполняет buffered-ICL warmup,
  чтобы первая фраза чата не платила отдельную стоимость графа/кодека.
- Первый запуск может занять больше времени из-за кэша шейдеров драйвера.
- Подробности по ошибкам и логам: `TROUBLESHOOTING.md`; исходники и архитектура — в
  корневом `README.md` и `documentation/`.
