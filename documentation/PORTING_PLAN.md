# План портирования на старые версии и другие загрузчики (решение зафиксировано)

Дата фиксации решения: 2026-12-26. Реализация **не начата** (сначала завершается 26.3).

## Цель

Один и тот же функционал ChatVoice (чат → очередь → Host → голоса/профили/громкость/UI)
на:
- **Fabric:** 1.21.1 (Java 21), 1.20.1 (Java 17), 1.16.5 (Java 8 runtime); 26.3 уже готов.
- **NeoForge:** 1.21.1, 1.20.1 (legacy-форк `net.neoforged:forge:1.20.1-47.1.x`).
- **Forge:** 1.21.1 (`52.1.x`), 1.20.1 (`47.4.x`), 1.16.5 (`36.2.x`).

## Выбранная архитектура (не форк и не копипаста)

```text
common-core/             # есть, Java 8: JSON, протокол, профили, ZIP, манифест, фильтр
native/ipc-client        # есть, Java 8 JNI + IPC
native/tts-host          # есть, один Host для всех версий/лоадеров
mod-core/                # НОВЫЙ, Java 8, без Minecraft:
  ChatVoiceConfig (модель/пути/миграции), PlayerProfileService (без списка онлайн),
  очередь SpeechController + окно Host + отмена, gain/лимитер (PcmGainProcessor),
  ModelManager/HardwareProbe/ModelManifest-логика, Builtin/CustomVoiceLibrary,
  VoiceStudioService/AsrService, NoticeSink/PlaybackSink/PlatformEnv интерфейсы
adapter-spi/             # НОВЫЙ, Java 8: контракт платформы (чат, клиентский тред, UUID/имя,
                         #   звуковой поток, тосты, клавиша, открытие экрана)
minecraft-adapters/
  fabric-26.3            # существующий; переводится на mod-core, полный UI 11 экранов
  fabric-1.21.1 / 1.20.1 / 1.16.5
  neoforge-1.21.1 / neoforge-1.20.1
  forge-1.21.1 / 1.20.1 / 1.16.5
```

- `mod-core` + `adapter-spi` компилируются `--release 8` и встраиваются в каждый JAR;
  в адаптере остаётся только версионная обвязка: события чата лоадера, key mapping, тосты,
  UUID/имя игрока, `AudioStream`/`SoundInstance` + минимальный Mixin под имена версии,
  UI-хост.
- Громкость 0–200% и конвертация float32→S16 с лимитером — в `mod-core` (один код),
  адаптер только оборачивает поток в `AudioStream`.
- Один Host, один IPC, один манифест/голоса/локализация (387 ключей) и общее переносимое
  хранилище (`%LOCALAPPDATA%\ChatVoice\storage.json`) для всех адаптеров.

## UI: единый портируемый слой (цель — полный паритет 11 экранов)

- Механическое копирование 42 UI-файлов (7 576 строк) под каждую версию отклонено.
- Выбранный путь: вынести из текущего UI **семантическое ядро** — `UiCanvas` (fill/text/
  wrap/scissor), `UiInput` (mouse move/click/scroll, key, char), собственные виджеты/
  раскладка/экраны/состояние — и оставить в каждой версии тонкий `ScreenHost`, который
  переводит рендер (`GuiGraphicsExtractor` 26.3, `GuiGraphics` 1.20.1/1.21.1, `MatrixStack`
  1.16.5) и ввод в `UiCanvas`/`UiInput`.
- После стабилизации 3 Fabric-портов 26.3 также переводится на этот UI-слой, чтобы была
  одна кодовая база экранов для всех версий и лоадеров.
- До готовности UI-слоя на конкретной старой версии допускается временный родной экран
  настроек на штатных виджетах этой версии (не в финальном релизе).

## Известные различия, которые закрываются адаптерами

- 1.21.1 (проверено): Loom 1.10.5 + Gradle 8.14.3 + JDK 21 + `loom.officialMojangMappings()`
  + Fabric API 0.116.19+1.21.1; 26.3-исходники не компилируются из-за `Identifier`→
  `ResourceLocation`, `GuiGraphicsExtractor`→`GuiGraphics`, новых input-событий, sound/Mixin.
- 1.20.1: близко к 1.21.1 (JDK 17, Fabric API 0.92.x+1.20.1).
- 1.16.5: Java 8, старый рендер `MatrixStack`, старые sound-классы, старая Fabric API 0.42.x.
- NeoForge/Forge: свои события/точки входа/`mods.toml`/миксины; логика `mod-core` и UI не
  дублируются.
- Голоса/манифест/рантайм Host (CPU all-variants, Vulkan, CUDA multi-arch) уже готовы и
  переиспользуются всеми адаптерами.

## Среда и тестовые площадки

- Сеть доступна; проверены метаданные: Fabric API 0.116.19+1.21.1, FO mrpack 6.5.0 (1.21.1),
  5.4.1 (1.20.1), 1.12.3 (1.16.5); NeoForge 21.1.268; `net.neoforged:forge` 1.20.1-47.1.x;
  Forge 1.21.1-52.1.22, 1.20.1-47.4.32, 1.16.5-36.2.x.
- JDK в окружении сборки: 8, 17, 21, 25.
- Fabric-версии тестируются в Fabulously Optimized-инстансах соответствующих версий с
  добавленным ChatVoice; 26.3 — существующий `Fabulously Optimized 26.3`.
- Для Forge/NeoForge FO не существует (FO — Fabric-only): создаются отдельные минимальные
  инстансы лоадеров. Уточнение по пожеланию «sodium, fabric api, modmenu»: Fabric API и
  ModMenu не работают на Forge/NeoForge; в минимальные Forge/NeoForge сборки идут ChatVoice +
  Sodium-совместимый оптимизатор (Sodium для NeoForge, Embeddium/Rubidium для legacy Forge),
  а Fabric API/ModMenu остаются в Fabric-сборках (FO/минимальный Fabric). Запуск Fabric-мода
  на Forge/NeoForge через Sinytra Connector — отдельная альтернатива, не основной путь.

## Порядок реализации (после публичного релиза 26.3)

1. `mod-core` + `adapter-spi`; перевод 26.3 без регрессий (актуальные наборы тестов, UI и smoke).
2. Fabric 1.21.1 (Loom 1.10.5/Gradle 8.14.3/JDK 21): звук+чат+Host+голоса+громкость+экран;
   сборка, smoke, чек-лист.
3. Fabric 1.20.1 (JDK 17) и Fabric 1.16.5 (Java 8) по тому же адаптерному контракту.
4. Единый UI-слой (`UiCanvas`/`UiInput`) и перевод на него 26.3 + портов; полный паритет
   11 экранов.
5. NeoForge 1.21.1 → 1.20.1; Forge 1.21.1 → 1.20.1 → 1.16.5; минимальные инстансы, smoke.
6. Каждый шаг: сборка, тесты, smoke, отчёт в `MINECRAFT_VERSION_MATRIX.md`;
   без заявлений о готовности без реального прогона.
