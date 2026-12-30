# ChatVoice Native TTS Host — спецификация движка (Phase 2)

## Компоненты

- `native/third_party/qwentts.cpp` — upstream `qwentts.cpp` (MIT), коммит
  `f7e9ad57e01b2fb6a3f55785d683e09a19cc0153`, с `ggml` (MIT) `9b044a1dabb929ba14444fab3fdff5ddebe067ee`.
  Исходники распакованы из `git archive`, без `.git`, build-артефактов и без старого `console/`.
- `native/tts-host` — C++17 Host, CMake, MSVC; линкуется с `qwen-core`, `ggml`, `yyjson`.
  Подключение через `cmake/chatvoice_hook.cmake` (`CMAKE_PROJECT_INCLUDE`), upstream-файлы не изменяются.
- Модель: `Qwen3-TTS-12Hz-1.7B-Base + RU-Stress-CF`, merged, Q8_0:
  - `talker-q8_0.gguf` 2 079 448 256 Б, SHA-256 `bbc740a124a0d71d58e9804c17ab5184fdde9b9464faf888c05657a2ed730466`
  - `tokenizer-q8_0.gguf` 291 150 624 Б, SHA-256 `1883beeed99348fc35e23dd225e9082f93f6f8c109330a33d935baa8acdbfd94`
  - GGUF-метаданные: `qwen3-tts.model_type=base`, 10 языков (`chinese, english, german, italian,
    portuguese, spanish, japanese, korean, french, russian`), 16 кодовых книг, тензоры `spk_enc.*`
    (ECAPA speaker encoder, dim 2048, ленивая загрузка).
  - Модель не входит в JAR и не копируется: Host получает пути `--talker/--tokenizer`.

## Используемый C ABI (qwen.h, ABI v6)

`qt_init_default_params`, `qt_init`, `qt_free`, `qt_synthesize`, `qt_audio_free`,
`qt_extract_voice_ref`, `qt_voice_ref_free`, `qt_num_codebooks`, `qt_model_type`,
`qt_n_languages`, `qt_language_name`, `qt_n_speakers`, `qt_log_set`, `qt_last_error`, `qt_version`.

Параметры `qt_init`: `talker_path`, `codec_path`, `device` (`NULL` для auto), `use_fa=true`,
`clamp_fp16=false`, `max_batch=1`, `codec_chunk_sec` по умолчанию (24.0). Смена голоса меняет только
`ref_spk_emb/ref_codes/ref_text`, модель не перезагружается.

## Потоки и владение

- Engine-поток — единственный владелец `qt_context`; последовательно выполняет init, warmup, задачи
  `SYNTHESIZE`, `EXTRACT_VOICE`, `VALIDATE_AUDIO`. Это осознанная сериализация: C ABI сам сериализует
  вызовы на одном worker, а извлечение на том же контексте не должно вклиниваться в активный синтез.
- Колбэк `on_chunk` Qwen выполняется на внутреннем compute-потоке библиотеки и **только копирует**
  сэмплы в ограниченную очередь `AudioSender` (`try_push_chunk`, без блокировки). При переполнении
  возвращает `false` → `qt_synthesize` отменяется, запрос завершается `SYNTHESIS_FAILED BACKPRESSURE`.
- Колбэк `cancel` читает atomic-флаги `stop_`/`job.cancel`/`audio_fail`; Qwen опрашивает его на каждом
  шаге Talker (~83 мс).
- `AudioSender` пишет аудио-кадры в отдельном потоке с overlapped I/O и таймаутом 5 с; управляющие
  события — отдельный `ControlWriter` с таймаутом 3 с.
- Владение памятью: `qt_audio_free` вызывается на каждом пути; `qt_voice_ref_free` — после упаковки
  латентов и на всех ошибках; буферы из `on_chunk` не используются после возврата из колбэка.

## Warmup

Короткий `qt_synthesize` в **buffered-режиме без `on_chunk`** — тем же путём, которым мод
клиент (`SpeechController`) отправляет чат (`buffer=true`). Если в `VoiceRegistry` уже есть
default-голос (в клиенте встроенные/custom голоса регистрируются по событию `MODEL_READY`
до старта warmup; Host запускается с `--warmup-wait-voice-ms 8000`), warmup использует его
ICL-параметры (`ref_spk_emb + ref_codes + ref_text`), иначе (standalone-тесты без флага)
работает без голоса. Текст `--warmup-text` (по умолчанию «Привет! Как дела?»),
`lang="russian"`, `seed=43`, аудио отбрасывается. Итог:
`WARMUP_COMPLETE {elapsedMs, audioSec, samples, seed, voice, buffered}`. Ошибка warmup →
`ENGINE_ERROR phase="warmup"`; модель остаётся загруженной до shutdown.
Лог содержит `warmup voice ready: <id>`, `warmup path=buffered voice=<id> refFrames=N` и
`warmup complete ... voice=<id>, buffered=1`.

## Синтез и early-EOS guard

- `text` нормализуется: Unicode Zs/U+2028/U+2029 → пробел, U+200B удаляется, CR/LF/TAB → пробел,
  серии пробелов схлопываются; порядок слов/пунктуация/комбинированные знаки ударения сохраняются.
- **Терминальная пунктуация для модели** (`prepare_model_text`, `protocol.cpp`): нормализованный
  текст без завершающего `. ! ? … 。 ！ ？` (закрывающие кавычки/скобки пропускаются; хвостовые
  `, ; : - – —` заменяются) получает точку перед закрывающими кавычками/скобками. Это
  `SynthJob::model_text` — он передаётся в `qt_tts_params.text`, тогда как исходный `job->text`
  остаётся для слов/статистики/логов (в логе при добавлении: `terminalPunctuation=added`).
  Причина: реплики чата без финальной пунктуации теряли последний слог/слово (ранний EOS);
  в контрольном прогоне 15 фраз × 4 голоса × 5 сидов на многословных фразах обрывность
  ASR-хвоста упала с 5,5% до 0,9% (`tests/results/` (локально, не в git)).
- `lang`: имя языка из таблицы модели или `auto` (передаётся в Qwen как есть; проверяется по таблице).
- `seed`: по умолчанию 43; отрицательные отклоняются. Повторные попытки: primary → alternate
  `43 ↔ 1` → далее `2, 3, 5, 7, 11, …` (без повтора primary).
- **Политика early-EOS** (`early_eos.cpp`): guard (право на retry) включён для любого непустого
  текста (`words >= 1`).
  - Длинные сообщения (`words >= 30`) автоматически **буферизуются** (как и раньше) и считаются
    по речевой модели: `expectedSec = words / 2.8 + 0.25`, `thresholdSec = 0.90 * expectedSec`,
    `maxAttempts = 2`. Для 62-словного тестового промпта: expected 22.39 с, порог 20.15 с.
  - Короткие сообщения (`words < 30`) по умолчанию (без `buffer=true`, GPU) остаются потоковыми
    и не бракуются по длительности. При `buffer=true` они буферизуются и проверяются по
    символьной модели: `expectedSec = 0.35 + chars * 0.06` (chars — число непробельных
    кодпоинтов), `thresholdSec = 0.85 * expectedSec`, `maxAttempts = 4`. Это срабатывает на
    обрывах коротких реплик (например, «Амогус» с клоном голоса: seed 43 → 0.16 с, seed 1 →
    0.24 с, seed 2 → 0.88 с — возвращается полный результат) и на средних обрывах
    (33-словный текст с обрезкой после 7 слов: 10.4 с при expected 11.68 с, `ratio 0.89`);
    пороги откалиброваны по контрольному прогону (на полных `tail=ok` результатах 0.85/0.90
    дают ~2% ложных retry, которые не портят результат — выбирается самый длинный).
  - Пять внешних источников по раннему EOS и мерам: sglang-omni #5076/#5097 (обрезка последнего
    слога при референсе без хвостовой тишины; +0.5 с тишины в референс и финальная пунктуация:
    14/60 → 2/60), faster-qwen3-tts README (ICL phoneme artifact, +0.5 с тишины к референсу),
    QwenLM/Qwen3-TTS #161 (якорь ` ^.` помогает, но на нашей модели озвучивается — отклонён),
    qwentts.cpp #51 (early EOS не зависит от квантизации; пробел/кавычки/пробел перед точкой),
    LimiNode early-EOS research (RU-Stress-CF: ранний EOS после 2 кадров «Ладно.», вероятность
    EOS 0.997 против 0.0065 у Base; β=0.35 LoRA убирает обрывы, но нужно проверять ударения).
- В буферизованном режиме (`on_chunk=NULL`) цикл идёт до первого «неподозрительного» результата
  или до `maxAttempts`; из всех успешных попыток выбирается самый длинный. Ошибка поздней
  попытки при уже полученном результате не срывает запрос (возвращается лучший из полученных).
  Если все попытки короткие/пустые, возвращается самый длинный непустой результат с
  `earlyEosSuspected=true` (не ошибка); если непустых нет — `EMPTY_AUDIO`.
- Для коротких GPU-запросов без `buffer=true` — потоковый режим (`on_chunk`), без
  early-EOS guard; пустой поток повторяется один раз с alternate seed и затем `EMPTY_AUDIO`.
- Клиент ChatVoice (Fabric) всегда передаёт `buffer=true`, поэтому все реплики чата получают
  буферизованный синтез и early-EOS retry; задержка первой фразы — время синтеза (обычно
  0.2–0.8 с для коротких сообщений) вместо 1.1 с предбуфера.
- `SYNTHESIS_COMPLETED` отправляется только после записи EOS-кадра в audio pipe (`wait_drained`);
  статистика: `samples`, `audioSec`, `synthMs` (сумма времени `qt_synthesize`), `ttfaMs`
  (до первого чанка/готовности буфера), `seed` (фактически использованный), `attempts`, `retried`.

## Голоса

`VOICE_REGISTER` принимает base64 `.spk` (float32[2048], проверка конечности) и `.rvq`
(`[K=16,T]` row-major, 11 бит LSB-first, проверка длины/паддинга/T ≤ 4096), точный `refText` и id.
Профиль хранится как `shared_ptr<const VoiceProfile>`; задача синтеза держит копию указателя, поэтому
перерегистрация/смена default во время очереди безопасны. Первый голос становится default.
`SET_VOICE ""` сбрасывает default. `qt_extract_voice_ref` возвращает `spk`/`rvq` в том же формате.

## Извлечение и валидация

`EXTRACT_VOICE` → декодирование WAV в 24 кГц моно Float32 (`audio-io.h`/`audio-resample.h` upstream,
RIFF-заголовок проверяется отдельно), валидация, `qt_extract_voice_ref`, упаковка латентов обратно в
`base64`. Ошибки декодирования/валидации → `EXTRACT_VOICE_FAILED` с кодами и `issues`; извлечение не
выполняется при любой error-проблеме. `VALIDATE_AUDIO` выполняет только декодирование/анализ.
Порог активного 20-мс фрейма: RMS ≥ 0.006; «тихий»: RMS < 0.0015. Клиппинг: |x| ≥ 0.999.
Перед `qt_extract_voice_ref` Host копирует PCM и добавляет **0.5 с тишины** (12000 нулевых сэмплов,
+6 кадров RVQ): ICL-модель перенимает резкий обрыв референса и обрезает конец фразы (sglang-omni
#5076/#5097, faster-qwen3-tts). Валидация, метрики и `durationSec` события считаются по исходному
аудио; лог: `refTailSilenceMs=500`. Перед вызовом `qt_extract_voice_ref` эталон нормализуется: удаляется DC, active RMS приводится к -20 dBFS, пик ограничивается -1 dBFS (усиление до +30 dB); параметры возвращаются в `EXTRACT_VOICE_COMPLETE` (`referenceGainDb/referencePeak/referenceActiveRms`). Для клонов при пустом/подозрительно коротком ICL-результате синтез повторяется без ICL-кодов (только speaker embedding), а слишком тихий результат безопасно поднимается до -24 dBFS active RMS (пик <= -1 dBFS, обычные голоса не меняются). С 2026-12-26 дефолтные встроенные профили
(`resources/default-voices/<speaker>`, 9 шт., бывшие `fixed_*` без префикса) извлечены с этим
паддингом; исходные профили без паддинга перенесены в `resources/legacy-voices/` (в JAR не
входят, в UI не регистрируются). `tools/voice-prep/prepare_builtin_voices.py` получил
`--id-prefix/--display-suffix/--provenance-note` и обходит падение PyAV при импорте faster-whisper
(тишина-заглушка `av` + подача PCM в numpy).

## Сборка

- `cmake/chatvoice_hook.cmake` добавляет subdir Host в дерево upstream после `project()`;
  `cmake_language(DEFER)` линкует `qwen-core ggml yyjson Threads::Threads advapi32 shell32 ole32`.
- Скрипты: `scripts/build_cpu.bat` (VCVARS от Visual Studio), `scripts/build_vulkan.bat` (VCVARS + `VULKAN_SDK`),
  `scripts/build_cuda.bat` (VCVARS + CUDA `NVCC`/`CUDA_PATH`,
  `CUDA_ARCH` по умолчанию `86-real`).
- Release-сборки: CPU ALL_VARIANTS + BACKEND_DL, Vulkan, CUDA multi-arch/PTX
  (`61-real;75-virtual;80-virtual;86-real;89-real`); VC++ runtime DLL встроены во все runtime-пакеты,
  `chatvoice-ipc.dll` собран со статическим CRT.
- CUDA-пакет: только NVIDIA GTX 10xx–RTX 40xx; RTX 50xx, Maxwell, Volta, P100 и старее — Vulkan/CPU.
  GPU-синтез требует total ≥ 6 ГиБ VRAM (4-ГБ карты заблокированы для всех селекторов);
  `auto` на 6-ГБ+ дополнительно требует ≥ 4 ГиБ свободной VRAM и не выбирает GPU bundle без
  `vulkan-1.dll`/`nvcuda.dll`. RTX 50/не-NVIDIA/старые NVIDIA определяются `GpuPolicy` через
  Vulkan-probe; CUDA для них скрыта/заблокирована.

## Фактические результаты Phase 2 (2026-12-25)

Все три dev-сборки собраны и прогнаны на тестовой машине (Ryzen 5 3600, RTX 3060 Ti 8 ГБ,
драйвер 610.88). Сборки: `build/cpu`, `build/cuda` (`86-real`), `build/vulkan`; скрипты в `scripts/`.
Короткое имя алиаса (`cuda`/`vulkan`/`cpu`/`auto`) разрешается в конкретное ggml-устройство
(`CUDA0` / `Vulkan0` / `CPU`) до `qt_init`: `qt_init` принимает только конкретные имена.

### Автотесты

| Прогон | Результат | Длительность | Файл |
|---|---|---|---|
| CPU, `--profile smoke` | **61/61 PASS** | 158.6 с | локальный отчёт |
| CUDA, `--profile full` | **74/74 PASS** | 34.5 с | локальный отчёт |
| Vulkan, `--profile full` | **73/73 PASS** | 30.3 с (прогретый pipeline cache) | локальный отчёт |

(В Vulkan-прогоне на 1 проверку меньше: seed 42 на этом backend не дал early EOS, retry не
потребовался; на CUDA seed 42 дал early EOS и успешный retry.)

Проверено тестами: probe; lifecycle и порядок событий (`HOST_READY → ENGINE_INITIALIZING →
MODEL_LOADING → MODEL_READY → WARMUP_STARTED → WARMUP_COMPLETE`); регистрация/валидация голосов;
`VOICE_LIST`/`SET_VOICE`/`VOICE_UNREGISTER`; потоковый GPU-синтез и буферизованный CPU/длинный;
смена голосов без перезагрузки (`MODEL_READY` ровно 1); mixed ru-en одним запросом (lang
`russian` и `auto`); валидация WAV (clean, 16 кГц stereo resample, too short, silent, clipped,
quiet, 8-bit unsupported, invalid, missing, реальный `serena.wav` 9.6 с — ok, issues: 0);
`EXTRACT_VOICE` (120 кадров на момент замера до паддинга; с 2026-12-26 — 126 кадров, +6,
8192 Б spk, 2772 Б rvq, issues: 0) + регистрация и синтез новым голосом; ошибки извлечения; отмена активного и ожидающего запроса; восстановление после отмены;
ошибки входных запросов; duplicate id; FIFO из 3 сообщений; ранний EOS (seed 43/42); сериализация
извлечения после активного синтеза; counters; чистый shutdown; аварийное отключение клиента.

### Замеры (реальные, из JSON-отчётов)

| Метрика | CUDA0 | Vulkan0 | CPU (dev AVX2) |
|---|---|---|---|
| Probe: selected / free VRAM | CUDA0 / 7140 МБ | Vulkan0 / 7437 МБ | CPU / ~10.6 ГБ RAM |
| Готовность после старта (тёплый кэш) | 2.07 с | 2.18 с | 5.87 с (smoke) |
| Warmup (`elapsedMs`) | ~696 мс | ~23.8 с холодный¹ | 3.16–3.37 с |
| `natural_ru` (13 слов, serena, seed 43) | 5.84 с аудио; synth 1170 мс; TTFA 170 мс; wall 1.18 с; buffered=false | 6.24 с аудио; synth 1419 мс; TTFA 203 мс; wall 1.43 с; buffered=false | 6.64 с аудио; synth 21278 мс; TTFA 21278 мс (полный буфер); wall 21.3 с |
| Смена голоса `serena-warm` | 6.64 с; synth 1289 мс; TTFA 119 мс | 6.08 с; synth 1337 мс; TTFA 171 мс | 6.24 с; synth 18216 мс |
| mixed ru-en (23 слова) `russian` / `auto` | 8.8/9.44 с; synth 1610/1810 мс; TTFA 36/32 мс | 8.56/9.04 с; synth 1599/1538 мс; TTFA 48/49 мс | 8.08/9.84 с; synth 23598/26292 мс |
| Длинный текст (62 слова), seed 43 | 25.36 с; 1 попытка; synth 4759 мс | 25.2 с; 1 попытка; synth 4131 мс | не запускалось (smoke) |
| Длинный текст, seed 42 | early EOS → 2 попытки (seed 43), 25.36 с, `retried=true`, `earlyEosSuspected=false`; synth 7158 мс | 23.92 с с первой попытки, retry не потребовался | не запускалось |
| Отмена активного запроса (latency от CANCEL до события) | 24.4 мс | 38.7 мс | 2127.5 мс (ожидание первого poll после prefill) |
| Отмена запроса в очереди | 0.2 мс | 0.2 мс | 0.2 мс |
| Извлечение голоса из `serena.wav` (9.6 с, 120 кадров) | 824 мс | 841 мс | 1608 мс |
| Пик RSS процесса Host (psutil, natural synth) | 3046 МБ (после ready 3027) | 2621 МБ (после ready 2602) | 5970 МБ (после ready 5366) |
| Чистый shutdown | 0.63 с, exit 0 | 0.62 с, exit 0 | 0.72 с, exit 0 |
| Аварийный разрыв связи клиента → выход Host | 0.51 с, exit 0 | 0.51 с, exit 0 | не в smoke |

¹ Холодный первый запуск Vulkan: готовность 25.9 с, warmup 23.8 с, первая ICL-реплика ещё
~18.4 с (компиляция shader pipeline-кэша); повторный запуск — 2.18 с готовность и ~1.4 с реплика.
Это свойство Vulkan-драйвера/кэша, а не загрузки модели.

Наблюдения:
- После исправления разрешения имён устройств (`cuda`→`CUDA0`, `vulkan`→`Vulkan0`) и передачи
  `buildBackend` из `main.cpp` в `run_serve` все проверки проходят.
- В тестовом Python-клиенте (`tests/host_client.py`) чтение сделано overlapped и блокирующим до
  данных/закрытия канала: отмена read по таймауту теряла байты и рассинхронизировала framing.
  Это ограничение тестового харнесса, не Host. Java JNI-клиент должен читать так же (без
  отмены успешно завершившихся overlapped-чтений).
- CPU-режим: синтез в 2.5–3.2× медленнее реального времени; используется полный буфер; отмена
  может ждать до завершения prefill (замер 2.1 с).
- RSS CUDA/Vulkan/CPU совпадает с ожидаемым порядком величин upstream-замеров (Phase 6:
  CUDA ~2.96 ГБ, Vulkan ~2.61 ГБ, CPU ~5.9–6.2 ГБ).
- В простое Host шлёт `HEARTBEAT` каждые 2 с; очереди ограничены (аудио 8 МБ, control 4096).

## Early-EOS доработка (2026-12-26)

Диагностика и контроль качества: `tests/eos_diag/run.py` (синтез матрицы через Host в
buffered-режиме, WAV в `<dataDir>/staging/eos_diag/`, ASR faster-whisper medium на
numpy без PyAV, классификация хвоста `ok / minor_cut / major_cut / empty`), просмотр —
`tests/eos_diag/show_results.py`; отчёты — `tests/results/eos_diag_*.json`.

| Прогон | Матрица | Всего | Многословные обрывы (`minor+major`) | Все обрывы + empty | retry / earlyFlag |
|---|---|---|---|---|---|
| `baseline` (старый Host) | 15 фраз × 4 голоса (serena,aiden,eric,fonzik6) × 8 сидов | 480 | 15/352 = 4,3% (3+12) | 21+34+5 = 12,5% | 19 / 5 |
| `anchor_confirm` base (старый Host) | 15 фраз × 4 голоса × 5 сидов | 300 | 12/220 = 5,5% | 13+21+6 = 13,3% | 13 / 3 |
| `anchor_confirm` period | тот же вход, финальная точка для модели | 300 | 2/220 = 0,9% | 11+8+1 = 6,7% | 6 / 0 |
| `anchor_confirm` ellipsis | «…» для модели | 300 | 1/220 = 0,5% | 13+8+2 = 7,7% | 8 / 0 |
| `anchor_confirm` quote | «…» вокруг текста | 300 | 5/220 = 2,3% | 7+9+4 = 6,7% | 8 / 0 |
| `after_old` (новый Host: anchor+guard) | как `baseline` | 480 | 2/352 = 0,6% (2+0) | 16+11+1 = 5,8% | 10 / 0 |
| `after_fixed` (новый Host) | 15 фраз × 9 профилей с паддингом (тогда `fixed_*`, ныне дефолтные) × 5 сидов | 675 | 4/495 = 0,8% (0+4) | 17+33+5 = 8,1% | 34 / 0 |

- `fonzik6` (кастомный голос): `baseline` 21,7% → `after_old` 5,0%; single-word «Ок»/«Амогус»
  с ним показывают остаточные ранние EOS. Для 3 общих голосов на 5 сидах (`serena,aiden,eric`):
  старые профили `after_old` multi 1/165, профили с паддингом `after_fixed` multi 0/165,
  empty 1 → 0.
- Вариант «` ^.`» (обсуждение QwenLM/Qwen3-TTS #161) проверен в `smoke`: на нашей модели
  якорь озвучивается («Бро!», «ХЕРТА!», «БРИ-БРИ»), поэтому отклонён; `quote`/`ellipsis`
  портили отдельные длинные фразы, поэтому в Host включена только финальная точка.
- `quote` лучше всего подходил односложным («тест» 15/20 vs base 8/20), но искажал длинный
  текст («нашей страны»/«приказа» вместо «нашего приключения») и не выбран.
- Остаточные явления: односложные реплики («Ок», «тест», «Амогус») — ASR-метрика для них
  шумная (разные варианты слова/языка/пусто), нужна проверка на слух; многословные обрывы
  ≤0,8% в выборке (2 из 4 — ошибки распознавания англ. «lets play minecraft» и имен), 1
  реальный обрыв — длинный текст на `ono_anna` (12,08 с, пропали последние слова при
  ожидаемых 11,68 с — выше порога длительности). При сохранении жалоб следующий шаг —
  Этап 4: пере-мёрж RU-Stress-CF LoRA с β≈0,35 и проверка ударений/произношения.
- Проверки: Phase 2 CUDA full **74/74 PASS** (`extract` 126 кадров, `rvqBytes` 2772);
  `test_core.bat` **52/52**; `gradlew build --offline --no-daemon` OK (после промоута 9
  паддинг-профилей в дефолтные JAR снова содержит 9 встроенных голосов); Prism FO 26.3
  smoke: `ChatVoice initialized ...`, `Sound engine started`.

## Этап 4 — β=0.35 re-merge RU-Stress-CF LoRA (2026-12-27)

- Причина: в целевой 36-словной реплике из лога (id=26/27) модель останавливалась до
  последнего предложения; старый порог `0.90 * (words/2.8 + 0.25)` пропускал 11.84 с
  (пропущено 9 слов) как «полный» результат.
- `tools/voice-prep/remerge_lora_beta.py`: `W = base + beta * (alpha/r) * B @ A`,
  `beta=0.35` (effective scale 0.7), 196 модулей; base/adapter SHA не изменились. Merged BF16
  SHA-256 `67e10bd4773d7e27ee49629e28d414a176b9ba43901bc55cce13aac12b00548b` → F32 →
  Q8_0 `talker-q8_0.gguf` SHA-256 `bbc740a124a0d71d58e9804c17ab5184fdde9b9464faf888c05657a2ed730466`.
- Stress (meter2, serena, 7 кейсов × plain/manual): β=0.35 manual actual-follow 112/112,
  β=1 111/112; gold accuracy 97.32% у обоих.
- EOS-диагностика (`tests/eos_diag/run.py`, release Host): длинная матрица 2 текста × 4 голоса
  (serena,aiden,eric,клон) × 6 сидов: β=0.35 — 48/48 ok, 0 обрывов, 4 retry; β=1 — 47/48
  (1 major_cut). Смешанная матрица 15 фраз × 3 голоса × 3 сида (β=0.35): 0 empty.
- Guard (`early_eos.cpp`): `kWordsPerSec` 2.8→2.5; порог длинных 0.90, попыток 2.
  В `tests/eos_diag` добавлена целевая фраза (36 слов) и транслитерация латинского последнего
  слова (`Host`/`JAR`) для ASR-классификатора. Сегментная нарезка не реализована — план Б.

## Автоударения RUAccent (опциональный пакет, 2026-12-27)

- Пакет `ru-accent` (HF `ArmchFlow/ChatVoice/accent/chatvoice-accent-0.1.0.zip`, 490 961 015 Б,
  SHA-256 `ae8745a3830d85f350629523e53c7a3be8f7a4028ce6852c6dbac8b45b6d029b`) кладётся в
  `<dataDir>/accent/ruaccent`; `ModelManager` качает его как optional-пакет с pause/cancel/delete.
  Внутри: RUAccent turbo3.1 omograph (342.7 МБ), stress_usage (111.1 МБ), yo_homograph (13.7 МБ),
  accent (0.8 МБ), compact-словари (`CVDB`, ~170 МБ `dict/accents.bin` и др.), ONNX Runtime CPU
  1.24.4 DLL, лицензии; `koziev`/rule_engine не входят (в `process_all` не используются).
- `Host --accent-dir`: после warmup лениво инициализирует `AccentEngine` (ONNX Runtime
  грузится `LoadLibraryExW` из каталога пакета, линковка с ONNX отсутствует; 2 CPU intra-op
  потока); при отсутствии пакета — plain fallback и одна строка лога. Для `lang` `russian`/`auto`
  и текста с кириллицей перед синтезом (в `model_text`, уже после `prepare_model_text`)
  расставляются U+0301 (ручные метки, URL, @/#-ники и латиница не меняются); поле `model_text`
  уходит в `qt_synthesize`; `SYNTHESIS_STARTED` содержит `accented`, лог — `accent: marked id=...`.
- Исключения для качества речи: формы «звучит», «звучат», «звучишь», «звучим», «звучите»,
  «звучал», «звучала», «звучало», «звучали», «звучать» не получают U+0301 автоматически
  (`skip_auto_stress_word` в `accent_engine.cpp`): после первого теста «звучи́т» в тестовой
  фразе звучало как «звучиют», тогда как plain-модель произносит слово нормально. Тумблер
  «Улучшение ударений(экспериментально)» находится в «Настройках» и активен только при
  установленном пакете; удаление `ru-accent` при работающем Host останавливает Host, удаляет
  пакет и перезапускает движок.
- Нативный порт: RoBERTa byte-level BPE (с added tokens / `<w>`), WordPiece BERT/DistilBERT,
  CharTokenizer, sentence/word tokenizer, omograph classifier, yo resolver, stress-usage
  predictor, accent fallback, case restoration. Parity с Python RUAccent — 7/7 корпусных
  кейсов; заглавные омографы разрешаются по контексту (`Замок висит на двери.` → `Замо́к`).
- Замеры: ready Host 2.92 с с пакетом vs 2.03 с без; разметка длинной реплики 140 мс первая,
  2 мс повтор; stress meter2 на β=0.35: plain gold 108/111 (97.3%) vs 106/112 (94.6%) без
  пакета, омографы 11/13 vs 9/13, manual-follow 100%; целевая 36-словная фраза с accent on —
  17.36–18.64 с, 6/6 сидов, `attempts=1`, обрывов нет.

## Ограничения, оставшиеся на следующие этапы

- GPU: RTX 50xx/Blackwell (нет `sm_120` в CUDA 12.4) — только Vulkan; Maxwell/Volta/P100 —
  не входят в CUDA-пакет (Vulkan/CPU). Расширение архитектур не планируется; при необходимости
  RTX 50 в CUDA потребуется отдельная сборка с CUDA 12.8+ и тесты на железе.
- CPU-режим работает на baseline `x64` (SSE2) и вариантах до AVX-512; медленнее реального
  времени (RTF > 1), полный буфер.
- Валидация WAV — только PCM16/PCM24/F32 mono/stereo, 8–192 кГц, до 200 МБ; MP3/FLAC/OGG —
  Phase 6 после проверки декодеров.
- Валидация «есть ли речь» — эвристика по 20-мс RMS (без ASR); реальная речь проверена на
  `serena.wav` (ok, activeRatio 0.742).
- `EXTRACT_VOICE`/`VALIDATE_AUDIO` не отменяются (нет cancel в C ABI для extraction).
- In-game проверка звука Minecraft и JNI-клиент — Этапы 3–4.
