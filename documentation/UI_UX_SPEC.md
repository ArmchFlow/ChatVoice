# UI/UX спецификация

Актуальное описание дизайн-системы, экранов и проверок: `UI_REDESIGN.md`.

Кратко:
- Тёмная тема (`UiTheme`), процедурные иконки (`UiIcons`), общая оболочка
  `BaseChatVoiceScreen`: topbar (лого/раздел/статус/закрыть), sidebar-навигация, скроллируемая
  контентная область с scissor, popup-overlay.
- 11 экранов: Overview (`ChatVoiceScreen`), Players, Voice Library, Voice Studio
  (`VoiceCreateScreen` + `StudioCreatePanel`), My Voices (`VoiceManagerScreen`), Models,
  Engine, Filters, Settings, Profiles (`ProfileBundleScreen`), Setup Wizard.
- Быстрый доступ на Overview: 8 плиток + слайдер громкости 0–200% на всю ширину под ними.
  Громкость также у игрока в Players.
- Выбор устройства в Engine/мастере: `Авто / CUDA / VULKAN / CPU` (CUDA скрыта для RTX 50 и
  неподдерживаемых GPU) и выбор «Видеокарта для синтеза»: `Авто (дискретная приоритетно)` или
  конкретная Vulkan GPU из probe; Model Manager показывает runtime-пакеты (`runtime-cpu/vulkan/cuda`),
  поля/кнопки смены папки данных и моделей.
- Компактный мастер (4 шага) без абсолютных путей/HDD: папка данных → модель (скачать /
  указать папку / проверить / ASR) → движок (CPU/Vulkan встроены, опц. CUDA, устройство /
  проверка железа) → проверка/тест; автооткрытие при `!wizardDone` или отсутствии модели.
  Мастер использует общую оболочку/сетку: тот же хедер с правым крестиком, шаги 1–4 —
  вертикальный степпер в левом сайдбаре (активная мятная подсветка, пройденные с галочкой,
  будущие приглушены), сверху заголовок и краткое описание, в карточке поле пути и кнопка
  «Обзор…» (путь сохраняется при переходе), внизу одна строка: тихая «Пропустить» слева,
  компактные «Назад»/«Далее» справа. Загрузки имеют прогресс, объём, «Пауза/Продолжить» и
  «Отменить»; у выбора устройства есть info-маркер с многострочной подсказкой, после
  установки CUDA проверка железа запускается автоматически. В «Мастерской» источник аудио
  выбирается кнопкой «Обзор…» (внутриигровой picker с фильтром WAV/AIFF/MP3/OGG/FLAC/Opus);
  все «Обзор…» открывают `PathPickerScreen` поверх Minecraft без Swing/AWT. В заголовке
  экрана «Движок» — GPU/диск/предупреждения VRAM, «Открыть папку данных» и «Экспорт
  диагностики».
- «Модели»: полный размер установки (Qwen + ASR + runtime + CUDA) и размер выбранного
  элемента; установленные ASR/CUDA показываются как заблокированные от повторной установки.
- Локализация: 435 ключей EN/RU, `tests/ui_tour/check_lang.py` — OK.
- Клавиша `J` — открыть ChatVoice; кнопка 20×20 с пиксельной иконкой добавляется в
  нижний ряд маленьких кнопок TitleScreen и PauseScreen (ряд центрируется), открывает
  главную страницу ChatVoice; в Options кнопки нет. Mod Menu entry — опционально
  (compileOnly, не в JAR); `isPauseScreen()` наследует ответ от parent-цепочки, поэтому
  открытие ChatVoice из паузы её сохраняет.
- Автотест UI: `UiTour selftest` 17/0 (навигация, back, toggle, dropdown, фильтры min/max,
  stream gain + конструктор, legacy_voice_alias, runtime_manifest, runtime_bundle_resolution,
  portable_storage, install_totals, gpu_policy, embedded_bootstrap, audio_libs,
  diagnostics_export); `installtest` PASS (ASR+CUDA install, recovery, lock); `deletetest`
  PASS; in-world `pausetest` PASS. Примеры скриншотов — `docs/screenshots/showcase/`; полные
  прогоны `UiTour all` сохраняются локально в `tests/results/ui-tour/` (не в git).
- Все элементы на экранах — реально работающие; декоративных заглушек нет.
