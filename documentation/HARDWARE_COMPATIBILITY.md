# ChatVoice — совместимость оборудования

Статусы:

- **VERIFIED** — реально проверено на этом железе в текущей сборке.
- **THEORY / CONDITIONAL** — архитектурно и по требованиям должно работать, но не проверено.
- **CPU-ONLY** — GPU-ускорение для этой карты/драйвера не поддерживается или не проходит порог памяти; мод работает через CPU-пакет.
- **UNSUPPORTED** — платформа/устройство не поддерживается в v1.0.

## Тестовая машина (VERIFIED)

- CPU: AMD Ryzen 5 3600 (6 ядер / 12 потоков, AVX2/FMA/F16C), 32 ГБ RAM.
- GPU: NVIDIA GeForce RTX 3060 Ti 8 ГБ, compute capability 8.6, драйвер 610.88,
  CUDA 12.4, Vulkan 1.4.341.
- ОС: Windows 11 x64; Minecraft 26.3 Fabric, Java 25.
- Проверки текущей сборки (после раунда 2026-12-30): `CoreSelfTest` 67/67, аудио-харнесс
  7/7 форматов + 9/9 trim/edge, `UiTour selftest` 17/0, `devicetest` PASS (голоса
  регистрируются до warmup, warmup `buffered voice=serena`), `UiTour all` compact/wide.
  Прежние Host-прогоны: CUDA full 73/73, Vulkan full 73/73, CPU smoke 61/61, Phase 6 17/17.

Оговорка: нагрузочный тест FPS/VRAM при одновременно запущенном Minecraft не проводился;
8 ГБ GPU проверялись без параллельной игры.

## Второй тест (OOM на 4-ГБ GPU, исправляется в P0)

- ПК друга: Intel Core i3-9100F, 16 ГБ RAM, AMD Radeon RX 570 4 ГБ, Windows.
- Наблюдение до исправлений: Host стартовал с явным `requested=vulkan`, загружал модель
  ~2,2 ГБ + KV ~896 МБ и падал с `ErrorOutOfDeviceMemory`/`device memory allocation failed`;
  Minecraft видел закрытие пайпа (`host connection closed unexpectedly`), цепочка
  перезапусков не давала озвучки. Это ожидаемое поведение 4-ГБ карты при явном Vulkan.
- Что изменено: **GPU с total < 6 ГБ полностью заблокированы** — не выбираются в `auto`, не
  показываются в списке GPU и не запускаются даже явным селектором (Java `GpuPolicy`/Host
  `probe.cpp`). Для 6-ГБ+ GPU `auto` требует ещё ≥4 ГиБ свободно; если свободной памяти
  меньше, `auto` уходит в CPU, но явный выбор GPU остаётся с предупреждением («закройте
  лишние приложения»). При OOM движок один раз переключается на CPU на сессию с тостом,
  сохраняя последнюю ошибку в диагностике; «Экспорт диагностики» собирает ZIP для анализа.

## Требования v1.0

- **ОС:** Windows 10/11 x64. Linux, macOS, ARM64 Windows, 32-bit Windows, Windows 7/8/8.1 —
  **UNSUPPORTED**.
- **Visual C++ runtime больше не требуется устанавливать:** `msvcp140.dll`, `msvcp140_1.dll`,
  `vcruntime140.dll`, `vcruntime140_1.dll`, `vcomp140.dll` встроены в runtime-пакеты и
  bootstrap JAR; `chatvoice-ipc.dll` собран со статическим CRT. Требуется только системный
  `api-ms-win-crt-*` (входит в Windows 10/11).
- **CPU:** x86-64 с SSE2 (базовый вариант `ggml-cpu-x64`); варианты `sse42`, `sandybridge` (AVX),
  `haswell` (AVX2), `skylakex`/`cannonlake`/`cascadelake`/`icelake` (AVX-512), `alderlake` (AVX2+VNNI)
  выбираются автоматически. Рекомендуется 16 ГБ RAM (проверено на 32 ГБ); 8 ГБ — на грани
  (Host в CPU-режиме занимает до ~6 ГБ), 4 ГБ и меньше — практически не работает.
- **VRAM:** жёсткий минимум для любого GPU-синтеза (CUDA/Vulkan) — **6 ГБ total**
  (`kMinGpuTotalBytes` в `probe.cpp`, `GpuPolicy.MIN_TOTAL_VRAM_MB`). Карты 4 ГБ (RX 570 и
  подобные) и меньше полностью заблокированы, включая явный выбор. Для `auto` на 6-ГБ+
  картах дополнительно требуется **≥4 ГиБ свободной VRAM**; если free меньше — `auto`
  уходит в CPU, а явный выбор GPU разрешён с предупреждением. Модели нужно ~3,5 ГБ VRAM
  (Q8 talker 2,08 ГБ + tokenizer 0,29 ГБ + KV/буферы); на практике Minecraft+мод занимали
  5,2–5,6 ГБ VRAM, поэтому 8 ГБ — комфортный запас. По измерениям на RTX 3060 Ti 8 ГБ
  (Minecraft + мод) пиковая занятость достигала ~5,6 ГБ.
- **Место на диске:** ~3,77 ГБ загрузок (Qwen 2,37 ГБ + ASR 0,27 ГБ + runtime 0,64 ГБ +
  RUAccent 0,49 ГБ) плюс распакованные runtime/временные копии; рекомендуется 6–8 ГБ свободно.

## CUDA-пакет (опциональный, только NVIDIA)

Собран с `CMAKE_CUDA_ARCHITECTURES=61-real;75-virtual;80-virtual;86-real;89-real`
(CUDA Toolkit 12.4; драйвер NVIDIA с поддержкой CUDA 12.4 — Windows не старее ~551.61).

| Compute capability | Что внутри | Карты |
|---|---|---|
| 6.1 | `61-real` (SASS) | GeForce GTX 10xx (1050/1060/1070/1080/1080 Ti), GTX Titan Xp, Quadro P, Tesla P40 |
| 7.5 | PTX JIT | GeForce RTX 20xx, GTX 16xx, Quadro RTX/T, Titan RTX |
| 8.0 | PTX JIT | A100/A30 и другие Ampere datacenter 8.0 |
| 8.6 | `86-real` (SASS) | GeForce RTX 30xx, RTX A-серия, A10/A40 |
| 8.9 | `89-real` (SASS) | GeForce RTX 40xx, RTX 6000 Ada, L4/L40/L40S |
| 9.0 | только PTX JIT (через `80-virtual`) | H100/H200 — THEORY, не проверено |

**Не поддерживается CUDA-пакетом:**

- **RTX 50xx (Blackwell, CC 12.0)** — в сборке нет `sm_120`; мод **принудительно отправляет RTX 50
  на Vulkan**, установка/запуск CUDA для RTX 50 запрещены в UI и `ModelManager`.
- **Maxwell 5.x** (GTX 750/750 Ti, GTX 900-серия, Titan X Maxwell) — `50/52` не собраны.
- **Pascal 6.0** (Tesla P100 / Quadro GP100) — `60` не собран.
- **Volta 7.0** (Titan V, V100, Quadro GV100) — `70` не собран.
- **Kepler 3.x, Fermi 2.x и старше** — не поддерживаются CUDA 12.4/сборкой.
- Не-NVIDIA GPU (AMD/Intel) — CUDA недоступна, используется Vulkan/CPU.

Для RTX 50, AMD, Intel и старых NVIDIA `GpuPolicy` определяет GPU через Vulkan-probe:
`CUDA` скрывается/блокируется, в мастере показывается пояснение, `auto` выбирает Vulkan (или CPU).

## Vulkan-пакет (встроен в JAR)

Обязательные условия (проверяются в `ggml-vulkan`):

- Vulkan API **1.2+** (`vkEnumerateInstanceVersion` и `api_version >= VK_API_VERSION_1_2`);
- `storageBuffer16BitAccess` (16-bit storage; иначе устройство отклоняется);
- `vulkan-1.dll` от установленного драйвера GPU;
- total VRAM ≥ 6 ГБ (жёсткий минимум для любого GPU-синтеза);
- для `auto` — ≥ 4 ГиБ свободной VRAM.

Поэтому «почти все карты с 2016 года» — неверно. Ориентир:

- **NVIDIA:** Pascal / GTX 10xx (2016) и новее — теория (при наличии драйвера с Vulkan 1.2);
  Maxwell/Kepler/Fermi — не гарантируется, обычно CPU.
- **AMD:** Polaris (RX 400/500, 2016) и Vega (2017) и новее — теория с оговорками (legacy/current
  драйвер); GCN 1–3 и старше — обычно CPU-only.
- **Intel:** Windows-Vulkan появился со Skylake (2015–2016), но не все драйверы дают Vulkan 1.2 +
  16-bit storage; надёжнее говорить про Ice Lake/Tiger Lake/Arc и новее — и это тоже теория.
  Старые HD/UHD и любые iGPU с общей RAM — практически CPU.

## Матрица совместимости

### NVIDIA

| Серия / архитектура | CUDA | Vulkan | Итог |
|---|---|---|---|
| RTX 3060 Ti 8 ГБ (Ampere 8.6) | VERIFIED | VERIFIED | **100% проверено; 5,2–5,6 ГБ peak с Minecraft** |
| Остальные RTX 30 / Ampere 8.6 | `86-real` | теория | THEORY; 6 ГБ — минимум (риск нехватки free), 8 ГБ+ рекомендуется |
| RTX 40 / Ada 8.9 | `89-real` | теория | THEORY; 8 ГБ+ |
| RTX 20 / GTX 16 / Turing 7.5 | PTX 75 JIT | теория | THEORY; 6 ГБ+ (GTX 1650 4 ГБ, 1050 Ti 4 ГБ — заблокированы) |
| GTX 10 / Pascal 6.1 | `61-real` | теория | THEORY; только 6 ГБ+ (GTX 1060 6 ГБ и выше); 2–4 ГБ — CPU |
| P100 / GP100 (6.0) | нет | теория/не гарантируется | CPU-ONLY для CUDA |
| Volta 7.0 (Titan V/V100) | нет | теория/не гарантируется | CPU-ONLY для CUDA |
| Maxwell 5.x (GTX 750/900) | нет | только если драйвер даст Vulkan 1.2+16-bit | CPU-ONLY надёжно |
| Kepler 3.x / Fermi 2.x и старше | нет | нет | CPU-ONLY |
| RTX 50xx (Blackwell 12.0) | запрещено (нет `sm_120`) | теория (Vulkan) | **Vulkan-only**, CUDA заблокирована |
| A100/A30 (8.0), Hopper 9.0 | PTX 80 JIT | — | THEORY |
| RTX PRO 5000 Ada (8.9) | `89-real` | теория | THEORY (не путать с RTX 50) |

### Intel

| Серия | Вердикт |
|---|---|
| Arc Alchemist / Battlemage (dGPU, 6–16 ГБ) | THEORY (Vulkan); A310 4 ГБ — заблокирована (CPU) |
| Iris Xe / Arc iGPU (Tiger Lake, Alder/Raptor/Meteor/Lunar) | THEORY/CPU: общая RAM, низкая скорость |
| Skylake / Kaby / Coffee / Comet (HD/UHD 5xx/6xx) | CPU-ONLY на практике; Vulkan 1.2+16-bit не гарантируется |
| Broadwell / Haswell / Ivy / Sandy и старше | CPU-ONLY (нет Windows Vulkan 1.2) |

### AMD

| Серия | Вердикт |
|---|---|
| RX 9000 / 7000 / 6000 / 5000 (RDNA 1–4) | THEORY (Vulkan); 8 ГБ+ практично; 6 ГБ — минимум; 4 ГБ (6400/6500 XT/5500 XT) — заблокированы (CPU) |
| Polaris (RX 400/500), Vega (56/64, Radeon VII) | THEORY/legacy Vulkan; 8 ГБ (RX 580/570 8 ГБ) — теория; 4 ГБ (RX 570 4 ГБ) — **полный запрет GPU**, CPU; Vega iGPU — CPU |
| GCN 1–3 (HD 7000, R7/R9 200/300, Fury/Nano) | CPU-ONLY надёжно (legacy-драйверы, нет 16-bit storage/1.2) |
| Pre-GCN (HD 6000/5000 и старше) | CPU-ONLY |

### CPU / платформа

| Конфигурация | Вердикт |
|---|---|
| Ryzen 5 3600, 32 ГБ, Win11 x64 | **VERIFIED** (CPU/CUDA/Vulkan) |
| Любой x86-64 SSE2+, Win10/11 x64, 16 ГБ RAM | THEORY/CONDITIONAL (CPU-режим; проверить на своих CPU) |
| 8 ГБ RAM | На грани/OOM с Minecraft; не рекомендуется |
| 4 ГБ RAM и меньше | UNSUPPORTED практически |
| Windows 7/8/8.1, 32-bit, ARM64, Linux, macOS | UNSUPPORTED |
| Чистая Windows без VC++ Redistributable | Должно работать: DLL встроены в runtime/JAR |

## Поведение выбора backend

1. `RuntimeBootstrap` распаковывает CPU- и Vulkan-пакеты (с VC runtime DLL) и обновляет
   `chatvoice-ipc.dll` при изменении встроенной версии.
2. `resolvePaths()` в `auto`:
   - блокирует CUDA для RTX 50/неподдерживаемых/не-NVIDIA GPU (по `GpuPolicy`);
   - не выбирает CUDA/Vulkan bundle, если нет `nvcuda.dll` / `vulkan-1.dll`;
   - иначе порядок: `cuda → vulkan → cpu`.
3. Внутри Host `auto` выбирает GPU только при total ≥ 6 ГиБ и free ≥ 4 ГиБ, затем CPU;
   GPU с total < 6 ГиБ отфильтровываются для **всех** селекторов, включая явные
   `cuda`/`vulkan`/имя устройства. Для 6-ГБ+ GPU явный выбор обходит только free-порог
   (с предупреждением в Engine/мастере). Для `cuda` на RTX 50/без nvcuda политика
   принудительно переводит на Vulkan/CPU.
4. При ошибке Vulkan-инициализации Host переходит на CPU. При OOM на GPU `SpeechController`
   выставляет сессионный override `cpu`, показывает тост и перезапускает движок на CPU;
   повторного цикла нет, ручная смена устройства в UI сбрасывает override.

## Выбор видеокарты (гибридные ноутбуки)

- `GpuPolicy` через Vulkan-probe собирает список Vulkan GPU (`Vulkan0`, `Vulkan1`, ...): тип
  `GPU` (дискретная) / `IGPU` (встроенная), описание и свободная VRAM.
- `auto`: при использовании Vulkan-пакета Java выбирает дискретную GPU с total ≥ 6 ГБ и
  ≥ 4 ГиБ free; встройка используется только если дискретных GPU нет; если дискретная есть,
  но не проходит порог, `auto` уходит в CPU (а не в iGPU). Для CUDA-пакета NVIDIA
  используется `CUDA0`; GPU < 6 ГБ не попадают в список и отклоняются.
- Явный выбор: «Движок → Видеокарта для синтеза» (и шаг «Движок» мастера): «Авто (дискретная
  приоритетно)» или конкретная GPU (`description (VulkanN)`). Значение хранится в `settings.json`
  (`gpu`); если устройство исчезло или имеет < 6 ГБ, выбор сбрасывается в авто/CPU. Явный
  выбор 6-ГБ+ GPU обходит только free-порог 4 ГиБ (с предупреждением и OOM-fallback).
- Это выбор GPU **для синтеза ChatVoice**. Рендер самой Minecraft (OpenGL) мод не переключает:
  его задают Windows «Графические параметры» / панель NVIDIA/AMD/Intel для `javaw.exe` или
  настройки лаунчера.

## Что ещё не проверено

- Реальные тесты на ноутбучной RTX 3060 6 ГБ, AMD Radeon 680M, Intel Arc/iGPU, RX 570 4 ГБ
  после P0-исправлений и других CPU — планируются; до результатов эти строки остаются
  THEORY/CONDITIONAL.
- FPS/VRAM при одновременном Minecraft на 6–8 ГБ GPU.
- Официальная поддержка RTX 50 в CUDA (требует отдельной сборки с CUDA 12.8+ и тестов на железе).
