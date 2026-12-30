# Fabric 26.3 adapter

Клиентский адаптер ChatVoice для Minecraft 26.3 (Java 25, Fabric Loader ≥ 0.20.1, Fabric API
0.170.0+26.3). Серверный мод не нужен.

## Сборка

```bat
set JAVA_HOME=<путь к JDK 25>
cd minecraft-adapters\fabric-26.3
gradlew.bat build --offline --no-daemon
```

- Loom `1.19-SNAPSHOT` (Gradle 9.8.2), Java 25, Fabric API `0.170.0+26.3`.
- `compileSharedJava8` собирает `common-core` и `native/ipc-client/java` с `--release 8` и
  встраивает классы в корень JAR; классы адаптера — Java 25.
- Готовый JAR: `build/libs/chatvoice-fabric-26.3-0.1.0.jar`.
- В JAR встроены CPU/Vulkan runtime, `chatvoice-ipc.dll` и VC++ runtime DLL; модели и
  опциональный CUDA-пакет скачиваются отдельно.

## Запуск и точки входа

- `ChatVoiceModClient` регистрирует `ChatInterceptor`, события входа/выхода из мира,
  жизненного цикла клиента, клавишу `J`, тик-обработчик кнопок меню и `ScreenEvents.AFTER_INIT`.
- Кнопка ChatVoice 20×20 добавляется в нижний ряд маленьких кнопок `TitleScreen` и
  `PauseScreen`; ряд центрируется, позиция проверяется на коллизии и края. Кнопка открывает
  главную страницу ChatVoice (`ChatVoiceScreen`). В `OptionsScreen` кнопки нет.
- `BaseChatVoiceScreen` и `PathPickerScreen` делегируют `isPauseScreen()` родителю, поэтому
  переход `Pause → ChatVoice` сохраняет паузу; в `TitleScreen` пауза не ставится.
- `ChatVoiceConfig` хранит `config/chatvoice/settings.json` только с переносимыми настройками;
  производные пути берутся из общего `ChatVoiceStorage`:
  - bootstrap: `%LOCALAPPDATA%\ChatVoice\storage.json` (`dataDir`, опционально `modelsDir`);
  - по умолчанию: `dataDir=%LOCALAPPDATA%\ChatVoice\data`, `modelsDir=<dataDir>\models`;
  - runtime: `<dataDir>/engine/runtime/<cpu|vulkan|cuda>/chatvoice-tts-host.exe`;
  - IPC: `<dataDir>/chatvoice-ipc.dll`;
  - модели Qwen: `qwen3-tts-1.7b-ru-stress/talker-q8_0.gguf` + `tokenizer-q8_0.gguf`
    (подключаются in-place по SHA-256).

## Чат, профили и очередь

- `ChatInterceptor` слушает `ClientReceiveMessageEvents.CHAT` и `GAME`/overlay, нормализует
  форматирование, вызывает `ServerChatParser` (ранги/каналы/разделители, known names/self/кэш,
  fallback UUID), проверяет `ChatTextFilter` и передаёт сообщение в SpeechController.
- `PlayerProfileService` загружает профиль сервера на `JOIN` и сопоставляет игрока по UUID:
  голос, `enabled`, громкость 0–200%, последний nickname. Профили сохраняются асинхронно в
  `config/chatvoice/servers/<sha256(serverKey)[0..40]>.json`; при выходе — flush.
- `SpeechController` запускает Host при входе в мир, ведёт FIFO-очередь (1 активный + до
  `maxQueue` ожидающих, по умолчанию 10, настраивается 5–25), поддерживает stop/cancel,
  переключение устройства, OOM-fallback на CPU и уведомления через `SystemToast`.
- `BuiltinVoiceLibrary` регистрирует 9 встроенных ICL-голосов по `MODEL_READY` (до warmup);
  custom-голоса добавляет `CustomVoiceLibrary`.

## Звук

- Синтез чата идёт buffered-путём (`buffer=true`), поэтому early-EOS retry и кодек работают
  до старта воспроизведения; для прямых IPC-клиентов streaming-режим остаётся доступен.
- `HostClient` принимает Float32 PCM 24 кГц mono; `ChatVoiceAudioStream` конвертирует в S16LE,
  применяет gain 0–200% и limiter.
- `ChatVoiceSoundInstance` — непозиционный относительный звук `SoundSource.VOICE`; Mixin
  `SoundBufferLibraryMixin` отдаёт поток через `ChatVoiceStreamRegistry`; `Sound` override
  возвращает синтетический id `chatvoice:stream/<n>` без `FileToIdConverter`.
- `ChatVoicePlaybackManager` стартует/останавливает звук на client thread и отслеживает
  завершение; при master volume 0 звук не запускается и фраза корректно отбрасывается.

## UI

- 11 экранов в тёмной дизайн-системе: Обзор, Игроки, Голоса, Мастерская, Мои голоса, Модели,
  Фильтры, Движок, Настройки, Профили, Мастер настройки; плюс `UiPreviewScreen` и
  `PathPickerScreen` без Swing/AWT.
- `OptionsChatVoiceButton` переименована в `ChatVoiceMenuButton`; `ChatVoiceMenuButtons`
  ставит кнопку на следующем тике после `AFTER_INIT`, центрирует ряд маленьких кнопок и
  проверяет коллизии/края.
- Локализация RU/EN — 435 ключей (`check_lang.py`), Mod Menu entry опционален (`compileOnly`,
  не в JAR), клавиша `J` открывает ChatVoice.
- Внутриигровой `PathPickerScreen` заменяет Swing/AWT: файлы/папки, фильтры расширений,
  диски через «Вверх», двойной клик, поле пути, Esc; «Экспорт диагностики» собирает локальный
  ZIP без отправки.

## Dev-инструменты

- `-Dchatvoice.uiTour=<ids|all|selftest|devicetest|deletetest|pausetest>` — `UiTour`:
  открывает экраны/сценарии, сохраняет PNG в `-Dchatvoice.uiTour.dir` и завершает игру.
- `-Dchatvoice.testOnJoin=true` — тестовая фраза после готовности движка (in-game smoke).
- `-Dchatvoice.uiPreview=true` — витрина компонентов дизайн-системы по клавише J.
