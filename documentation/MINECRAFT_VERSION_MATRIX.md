# Матрица версий Minecraft и загрузчиков

Фактическое состояние на 2026-12-26 (локальный релиз).

| Загрузчик | Версия MC | Java | Статус | Артефакт |
|---|---|---|---|---|
| Fabric | 26.3 | 25 | **Готово, VERIFIED** (сборка, Phase 2/6, Prism smoke, UI selftest) | `chatvoice-fabric-26.3-0.1.0.jar` (CPU/Vulkan runtime и IPC DLL встроены) |
| Fabric | 1.21.1 | 21 | **НЕ ЗАВЕРШЕНО** — Gradle-проект настраивается (Loom 1.10.5/Gradle 8.14.3, MC 1.21.1/Fabric API 0.116.19), но исходники 26.3 несовместимы (рендер/ввод/звук), порт остановлен; в репозитории не оставлен | — |
| Fabric | 1.20.1 | 17 | Не начато | — |
| Fabric | 1.16.5 | 8 | Не начато | — |
| NeoForge | 1.21.1 | 21 | Не начато | — |
| NeoForge | 1.20.1 | 17 | Не начато | — |
| Forge | 1.21.1 | 21 | Не начато | — |
| Forge | 1.20.1 | 17 | Не начато | — |
| Forge | 1.16.5 | 8 | Не начато | — |

## Что нужно для продолжения (проверено в этой сессии)
- Сеть доступна: Fabric meta/maven, Mojang piston-meta, Forge/NeoForge maven отвечают.
- JDK: в окружении сборки установлены 8, 17, 21 и 25; путь к нужному JDK задаётся через `JAVA_HOME`.
- Loom 1.10.5: для MC 1.21.1 рабочий стек — Gradle 8.14.3 + Loom 1.10.5 +
  `loom.officialMojangMappings()` + JDK 21 (Gradle-конфигурация и ремап 51 модулей Fabric API
  прошли; компиляция 26.3-исходников дала ~200 ошибок: `Identifier`→`ResourceLocation`,
  `GuiGraphicsExtractor`→`GuiGraphics`, ввод, sound/Mixin). Выбранный путь — общий Java 8
  `mod-core` + `adapter-spi` + единый UI-слой (`UiCanvas`), детали в `PORTING_PLAN.md`.
- Prism Launcher 9.4: локальное meta-зеркало `%APPDATA%\PrismLauncher\meta`
  содержит 26.3, 1.21.1, 1.20.1, 1.16.1, Forge 52.1.0 (1.21.1), 47.4.13 (1.20.1), NeoForge
  21.1.x (1.21.1); для 1.16.5/NeoForge 1.20.1 и др. метаданные нужно докачать в зеркало/из сети.
- Группы Prism `Fabric`/`Forge`/`NeoForge` оставлены в `instgroups.json` (пустые; по решению
  пользователя).
- **Тестовая площадка только `Fabulously Optimized 26.3`**: в его `mods` лежит актуальный
  `chatvoice-fabric-26.3-0.1.0.jar`; CPU/Vulkan runtime встроены в JAR, общие данные и
  модели — в `%LOCALAPPDATA%\ChatVoice\data` / выбранной `modelsDir`. Временный SO-инстанс
  `ChatVoice Simply Optimized Reloaded 26.3` удалён (вместе с записью в группе), ванильный
  `ChatVoice Fabric 26.3` также удалён ранее.
- Решение по портам зафиксировано в `PORTING_PLAN.md` (реализация не начата).
