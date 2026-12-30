# Этап 7: полноценный UX, Model Manager и мастер настройки

Реализовано в `minecraft-adapters/fabric-26.3` (Fabric 26.3, Java 25) без изменения
протокола Host; общие части — `common-core` (Java 8).

## Экраны и навигация

- **Overview (`ChatVoiceScreen`)** — главный экран (клавиша `J` или Mod Menu):
  статус движка/очереди, быстрые действия (речь, свой чат, тест, стоп), сетка разделов
  (Players, Voices, Studio, My voices, Models, Filters, Engine, Settings), нижний ряд
  (Profiles, Setup, Done). Все экраны возвращают родителя через `parent` и не ставят игру
  на паузу (`isPauseScreen() == false`), чтобы тестовые фразы были слышны.
- **Settings (`SettingsScreen`)**: переключение речи, озвучки своего чата, уведомлений;
  выбор языка синтеза по кругу (11 вариантов модели); громкость 25/50/75/100 %; лимит
  очереди 5/10/15/25. Сохранение сразу в `config/chatvoice/settings.json`.
- **Filters (`FiltersScreen`)**: мин./макс. длина сообщения (1–12 / 100–2000 символов),
  список запрещённых слов (подстроки без учёта регистра; добавление через поле ввода,
  навигация `<`/`>`/клик, удаление, до 100 слов по 64 символа). Логика вынесена в
  `common-core` `ChatTextFilter`; `ChatInterceptor` применяет её до синтеза.
- **Engine (`EngineScreen`)**: состояние движка/очереди, устройство (`auto`/`cuda`/`vulkan`/`cpu`;
  `cuda` скрыта для RTX 50/AMD/Intel/старых NVIDIA по `GpuPolicy`), пути host/IPC/логов, запуск
  движка при `stopped`/`error`, тест голоса, переключение речи. Смена устройства применяется
  при следующем запуске движка (перезаход в мир/перезапуск игры).
- **Models (`ModelsScreen`)**: Model Manager (ниже).
- **SetupWizard (`SetupWizardScreen`, переписан 2026-12-26)**: 4 компактных шага без
  абсолютных путей и технического перегруза; открывается автоматически на титульном экране
  при `needsWizard()` (`!wizardDone` или отсутствие модели, с учётом явного «Пропустить»);
  ESC/крестик не выставляют `wizardDone`.
  - Шаг 1 «Папка данных»: общая папка хранения (`storage.json` bootstrap) с полем и
    «Применить»; по умолчанию `%LOCALAPPDATA%\ChatVoice\data`.
  - Шаг 2 «Модель»: статус, папка модели, «Скачать» (talker+tokenizer), «Указать папку»
    (in-place SHA-256), «Проверить снова», опционально ASR.
  - Шаг 3 «Движок»: встроенные CPU/Vulkan готовы, VC++ runtime DLL уже в пакетах; CUDA —
    опционально только для NVIDIA GTX 10xx–RTX 40xx. RTX 50/AMD/Intel/старые NVIDIA получают
    Vulkan или CPU, установка CUDA скрыта/заблокирована, показывается пояснение. Устройство
    (`auto`/`cuda`/`vulkan`/`cpu` с учётом политики), `Проверить железо`, статус probe/backend.
  - Шаг 4 «Проверка»: статус движка/модели, `Запустить движок и тест`; `Готово` доступно
    при установленной модели; `Пропустить` — явное завершение без модели.
- **Mod Menu (опционально)**: `compat/ModMenuCompat` реализует `ModMenuApi` и открывает
  Overview с parent-экраном. Зависимость `com.terraformersmc:modmenu:21.0.3` подключена как
  `compileOnly` через `https://maven.terraformersmc.com/releases/` и в JAR не входит;
  `fabric.mod.json` содержит `entrypoints.modmenu` и `suggests.modmenu`. Собственная
  клавиша `J` работает и без Mod Menu.

## Model Manager

- Встроенный манифест `assets/chatvoice/model_manifest.json` (`common-core`
  `ModelManifest`, schemaVersion 1, строгая валидация id/kind/path/https-URL/license/файлов):
  - `qwen-talker` (2 079 448 256 Б, SHA-256 `bbc740a1…d730466`, Apache-2.0) и
    `qwen-tokenizer` (291 150 624 Б, SHA-256 `1883beee…acdbfd94`, Apache-2.0) — URL на
    Hugging Face `ArmchFlow/ChatVoice`; работает и адопция существующих локальных файлов;
  - `whisper-model` (`ggml-small-q8_0.bin`, 264 464 607 Б, SHA-256 `49c8fb02…7f779f`, MIT,
    HTTPS Hugging Face);
  - `whisper-binary` (`whisper-bin-x64.zip` v1.9.0, 5 410 599 Б, SHA-256 `00c4304b…cd26ef`,
    MIT, HTTPS GitHub Releases, `archivePrefix="Release/"`, allowlist файлов).
  - `ru-accent` (`accent-package`, `accent/ruaccent`, 490 961 015 Б, SHA-256 `ae8745a3…45b6d029b`,
    MIT RUAccent / MIT ONNX Runtime, HTTPS Hugging Face `accent/chatvoice-accent-0.1.0.zip`,
    allowlist 26 вложенных файлов: `onnxruntime.dll`, `dict/*.bin`, `nn/**`, лицензии):
    опциональное улучшение ударений (экспериментально); распаковка поддерживает подкаталоги и
    marker `.package-sha256`; карточка в «Моделях» с прогрессом/паузой/отменой/удалением.
    Удаление `ru-accent` при работающем движке сначала останавливает Host (maintenance latch),
    затем удаляет файлы и пустые каталоги и перезапускает движок; ошибка показывается в UI и
    пишется в лог `ChatVoice delete failed for ...`.
- `ModelManager` (daemon-поток `ChatVoice-Models`):
  - фоновая верификация: размер + потоковый SHA-256 с прогрессом (для `asr-package` —
    наличие всех файлов); состояния `unknown/verifying/verified/missing/adopted/downloading/
    paused/error/installed`;
  - `Adopt in-place`/`configureModelsFolder`: проверяет размер и SHA-256 файлов Qwen и
    сохраняет `modelsDir` в `%LOCALAPPDATA%\ChatVoice\storage.json` без копирования; пути
    в `settings.json` не записываются (вычисляются при загрузке); для `kind=model` удаление
    запрещено (`deleteManaged` возвращает отказ, UI-кнопка неактивна);
  - загрузка: `common-core` `ResumableDownload` — ручные редиректы с сохранением `Range`,
    докачка с `.part`, fallback на 200 (перезапись), pause/cancel, проверка размера и SHA-256,
    атомарная установка; последовательные `installModels`/`installAsr`/`installCudaRuntime`
    с прогрессом/паузой/отменой; после установки пути переразрешаются (`refreshDerivedPaths`);
  - `asr-package`: после скачивания ZIP проверяется SHA-256, файлы из allowlist извлекаются
    в `<dataDir>/asr/whisper/` (защита от path traversal), архив удаляется;
  - встроенные CPU/Vulkan runtime (`<dataDir>/engine/runtime/{cpu,vulkan}`), `chatvoice-ipc.dll`
    (статический CRT) и VC++ runtime DLL (`msvcp140*.dll`, `vcruntime140*.dll`, `vcomp140.dll`)
    распаковываются из JAR при первом запуске; `RuntimeBootstrap` обновляет IPC DLL и runtime
    при изменении встроенной версии. CUDA — опциональный пакет только для NVIDIA
    GTX 10xx–RTX 40xx; `auto` не выбирает GPU bundle без `vulkan-1.dll`/`nvcuda.dll` и уходит
    в CPU; GPU < 6 ГБ total VRAM заблокированы полностью, `auto` на 6-ГБ+ требует ещё ≥4 ГиБ
    free, явный выбор 6-ГБ+ GPU — с предупреждением. На RTX 50 CUDA заблокирована в UI и `ModelManager`
    (`cudaDownloadConfigured()==false`, `installCudaRuntime()`/`startDownload("runtime-cuda")`
    отклоняются), `auto`/явный `cuda` переводятся на Vulkan. Удаление доступно для собственных
    загрузок ASR/CUDA под общим хранилищем; подтверждение вторым нажатием; частичная загрузка
    отменяется с `.part`.
- `common-core` тесты (`test_core.bat`, JDK 8): **67/67 PASS**, включая manifest
  parse/validation, `ResumableDownload` на локальном HTTP-сервере с Range (fresh,
  complete-part без сети, resume_range 206, fallback 200, pause+resume, cancel, SHA-256
  mismatch), 5 проверок `ChatVoiceStorage` (layout/bootstrap, Qwen-раскладка, persist, scan
  корней, SHA-256), универсальный парсер чата и long-WAV warning.

## Проверки и ограничения

- `common-core/scripts/test_core.bat`: 67/67 PASS.
- Fabric: `gradlew build --offline --no-daemon` (JDK 25) — OK; JAR **20 242 161 Б** SHA-256
  `eae97d7d5c956906daa3a4a71e265f609ba0e9319561925de018edea2045ff22` (CPU/Vulkan runtime
  после warmup/6-ГБ правок, VC++ runtime DLL, статический IPC DLL, манифест, лёгкие
  аудио-декодеры без VorbisSPI и ассеты внутри; Mod Menu не встроен).
- Языковые ключи: 435 EN / 435 RU, все используемые в коде ключи присутствуют, плейсхолдеры
  сверены скриптом.
- Запуск через Prism (FO 26.3): ранее проверенный JAR `a20e8c…` успешно инициализировался
  (`ChatVoice initialized ... hostFound=true, modelFound=true, wizardDone=false`, мастер
  открылся); JAR `eae97d7d…` скопирован в инстанс, но повторный Prism-прогон ещё
  не выполнялся (проверено в dev `runClient`: selftest 17/0, devicetest PASS).
- Host/латентность: `warmup_voice_test` (Vulkan) — warmup buffered `voice=serena` 485 мс,
  первый синтез 447 мс, далее 441/432 мс; прежние Host-бенчмарки CUDA/Vulkan full 73/73,
  CPU smoke 61/61 (для повторного полного прогона нужно обновить устаревшие фикстуры
  `test_host_phase2.py`: ожидается 127 кадров serena вместо текущих 99).
- Не проверено вручную (требуется пользователь): клики по экранам Overview/Settings/Filters/
  Engine/Models/SetupWizard, скачивание/докачка ASR через UI, реальное `Adopt` нажатием,
  запись в Mod Menu (Mods → ChatVoice → Config), `Probe hardware` в мастере.
- URL для Qwen, ASR и runtime-пакетов указывают на Hugging Face `ArmchFlow/ChatVoice`;
  скачивание через UI и адопция локальной модели работают, прямые ссылки проверены без
  авторизации (Range 206).
- Известная проблема вне рамок этапа: пользователь сообщает о редких обрывах окончаний фраз
  даже после включения буферизованного раннего-EOS guard (см. `TTS_ENGINE_SPEC.md`).
  На 2026-12-26 добавлены финальная пунктуация для модели, +0.5 с тишины в референс при
  извлечении, уточнённые пороги guard, а 9 padded-профилей стали дефолтными встроенными
  голосами (исходные — в `resources/legacy-voices/`); остаточные обрывы многословных фраз в
  замерах ≤0.8%, односложные требуют проверки на слух (`TTS_ENGINE_SPEC.md`, раздел
  «Early-EOS доработка»).
