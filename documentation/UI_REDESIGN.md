# ChatVoice UI — дизайн-система и экраны

Единый тёмный интерфейс ChatVoice для Fabric 26.3. Простого/продвинутого режимов нет;
бизнес-логика и протокол Host не зависят от UI.

## Дизайн-система (`dev.chatvoice.fabric.ui.design`)

- `UiTheme` — палитра: фон `#11171B`, панель `#192329`, карточка `#222F35`, поверхность
  `#29383E`, границы `#394A50/#2C3B41/#4C6168`, текст `#F0F4F1`, вторичный `#A3B1B0`,
  акцент `#65D39A`, info `#69C5D0`, warning `#E3B56C`, error `#E16F72`.
- `UiIcons` — процедурные 8×8 пиксельные иконки (лого, разделы, play/stop, export/import,
  mic, trash, star, refresh, eye/eye_off и др.) без текстур.
- `UiDraw` — рамки/карточки/чипы/обёртка текста с scissor и многострочным «…».
- Виджеты: `UiButton` (PRIMARY/SECONDARY/DESTRUCTIVE/GHOST), `UiNavItem`, `UiToggle`,
  `UiSegmented<T>`, `UiDropdown<T>` (попап, клавиатура/скролл), `UiSlider` (0–200%),
  `UiTextBox`/`UiTextArea`, `UiListWidget<T>`, `UiTile`, `UiOverlay`.
- Статические компоненты: `UiCard`, `UiStatusPill`, `UiProgressBar`, `UiDivider`,
  `UiKeyValueRow`, `UiEmptyState`, `UiErrorPanel`, `UiSavedIndicator`, `UiConfirm`.
- `UiLayout` — панель max width 760, topbar 22, брейкпоинт 560 (compact sidebar 96, wide 132);
  `UiSection` — 11 разделов; `UiContext` — сервисы, `rootParent` и навигация.
- `BaseChatVoiceScreen` — затемнённый фон, панель, topbar (лого/название/раздел/статус
  движка/закрытие), sidebar с группами, скроллируемая область (`enableScissor`, колесо,
  PageUp/PageDown, скроллбар), popup-оверлеи, `isPauseScreen()` наследует ответ от parent.

## Экраны (11 + picker/preview)

| Экран | Раздел | Содержимое |
|---|---|---|
| `ChatVoiceScreen` | Обзор | баннер мастера, карточки Движок, Очередь (4 счётчика), Управление речью, Быстрый доступ (8 плиток + слайдер громкости 0–200%) |
| `PlayersScreen` | Игроки | список игроков, выбор голоса, вкл/Mute, громкость игрока 0–200%, тест, сброс |
| `VoiceLibraryScreen` | Голоса | builtin + custom голоса, default, тест, статистика/транскрипт |
| `VoiceCreateScreen` | Мастерская | источник записи, проверка/метрики, имя, многострочный транскрипт, ASR, создание и тест |
| `VoiceManagerScreen` | Мои голоса | custom-голоса, переименование, тест, default, удаление, ZIP экспорт/импорт |
| `ModelsScreen` | Модели | хранилище, 4 карточки моделей, путь/SHA/прогресс, установка/проверка |
| `FiltersScreen` | Фильтры | min/max длины, запрещённые слова (скрыты по умолчанию) |
| `EngineScreen` | Движок | статус, выбор устройства/GPU, тест/запуск, диагностика, «Открыть папку данных», экспорт диагностики |
| `SettingsScreen` | Настройки | язык, очередь, уведомления, поведение, RUAccent |
| `ProfileBundleScreen` | Профили | экспорт/импорт ZIP профиля и голосов, preview/конфликты |
| `SetupWizardScreen` | Мастер | шаги 1–4: хранилище → модель → движок → проверка/тест |

Кнопка 20×20 с пиксельной иконкой `assets/chatvoice/icon_button.png` добавляется в нижний
ряд маленьких кнопок `TitleScreen`/`PauseScreen` (ряд центрируется; в Options кнопки нет) и
открывает `ChatVoiceScreen`. Примеры скриншотов — `docs/screenshots/showcase/`.

## Локализация и клавиши

- RU/EN, `tests/ui_tour/check_lang.py` — **435 ключей EN=RU OK**.
- `J` — открыть ChatVoice; Mod Menu entry опционален (`compileOnly`, не в JAR).
- Внутриигровой `PathPickerScreen` без Swing/AWT используется во всех полях «Обзор…».

## Dev-инструменты

- `-Dchatvoice.uiPreview=true` — `UiPreviewScreen` по клавише J.
- `-Dchatvoice.uiTour=<ids|all|selftest|devicetest|deletetest|pausetest>` — автоматический
  обход экранов/сценариев; PNG сохраняются в `-Dchatvoice.uiTour.dir`.
- `selftest` — 17/0 PASS: навигация, back, toggle, dropdown, фильтры min/max, stream gain,
  legacy_voice_alias, runtime_manifest, runtime_bundle_resolution, portable_storage,
  install_totals, gpu_policy, embedded_bootstrap, audio_libs, diagnostics_export.
- `devicetest` — PASS (смена устройства/перезапуск Host); `pausetest` — PASS в мире;
  `deletetest` — PASS (удаление RUAccent при работающем Host).
- `run_tour.ps1 -Mode all` — compact/wide скриншоты всех экранов (локально, папка
  `tests/results/ui-tour/` не входит в git).
