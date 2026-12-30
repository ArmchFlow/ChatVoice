# Voice Studio и экспорт/импорт профилей (Этап 6)

## Компоненты

- `common-core` (Java 8):
  - `dev.chatvoice.core.voice.CustomVoiceMeta` / `CustomVoiceProfile` — метаданные и полный
    ICL-профиль (`ref.spk`, `ref.rvq`, `ref.txt`).
  - `dev.chatvoice.core.voice.CustomVoiceStore` — fast-каталог пользовательских голосов
    `config/chatvoice/voices/custom/<voiceId>/{voice.json,ref.spk,ref.rvq,ref.txt}`.
    Проверяет id (`[A-Za-z0-9_.-]{1,64}`, запрещены `.`/`..`, зарезервированные имена Windows
    вроде `CON`/`NUL`), размер `.spk` = 8192 Б, соответствие `rvq.length` формуле
    `ceil(frames * numCodebooks * 11 / 8)` (для 16 кодовых книг = `frames * 22`), SHA-256
    файлов, длину транскрипта (1..8192 UTF-8 байт, без NUL), имя голоса (1..128 символов).
    Запись атомарная (`.tmp` + `ATOMIC_MOVE` с fallback), `deleteTree`, `loadAll` пропускает
    повреждённые каталоги.
  - `dev.chatvoice.core.voice.VoicePack` — ZIP-пакет одного голоса:
    `manifest.json` + `voice/{voice.json,ref.spk,ref.rvq,ref.txt}`. Лимиты: ≤16 записей,
    ≤2 МБ на запись, ≤4 МБ всего; строгий allow-list имён; проверка `format`/`formatVersion`
    (1), сверка `voiceId` манифеста с метаданными, запрет id встроенных голосов (через
    `reservedIds`), пропуск/перезапись при конфликте.
  - `dev.chatvoice.core.profile.ProfileBundle` — ZIP-бандл серверного профиля:
    `manifest.json` + `profile.json` (`ServerProfile`, schemaVersion 1) + опционально
    `voices/<id>/{...}`. Лимиты: ≤404 записей, ≤2 МБ на запись, ≤24 МБ всего, ≤100 голосов;
    allow-list имён; проверка целостности списка голосов; `ImportOptions`
    (`replaceExistingProfile`, `overwriteExistingVoices`) и `ImportResult`; голоса встроенных
    id в бандле отклоняются до записи; `ProfileStore` сохраняет профиль атомарно.
  - `dev.chatvoice.core.util.ZipUtil` — потоковое чтение с лимитами и запись через временный
    файл; распаковка по именам записей никогда не выполняется (данные переносятся только в
    каталоги голосов с проверенными id и фиксированными именами файлов).
- Fabric-адаптер:
  - `config.ChatVoiceConfig`: `dataDir()`/`storage()` — общее переносимое хранилище
    (`%LOCALAPPDATA%\ChatVoice\storage.json`), `customVoicesDir()`
    (`<dataDir>/voices/custom`), `voiceStagingDir()` (`<dataDir>/staging/voice-studio`),
    `exportsDir()` (`<dataDir>/exports`); автопоиск опционального ASR из
    `<dataDir>/asr/whisper` и `<modelsDir>/whisper`, `asrLanguage` (по умолчанию `ru`);
    системные overrides `chatvoice.asrExe`, `chatvoice.asrModel`, `chatvoice.asrLanguage`.
    При смене папки данных сервисы голосов/профилей перепривязываются к новым общим путям.
  - `voice.CustomVoiceLibrary`: каталог встроенных + пользовательских голосов в памяти,
    `allVoices()`, `isKnownVoice()`, `save/rename/delete`, регистрация всех custom-профилей
    на Host при старте движка (ошибка одного голоса не срывает остальные).
  - `studio.AsrService`: опциональный запуск локального `whisper-cli`:
    `whisper-cli -t <threads> -m <model> -f <wav> -l <lang> -otxt -of <prefix>`; читает
    `<prefix>.txt`, убирает временные метки и служебные метки `[...]`, склеивает строки,
    нормализует пунктуацию. Бинарник и модель не входят в JAR; устанавливаются из мастера
    (шаг «Модель») или «Моделей» в `<dataDir>\asr\whisper\` и `<modelsDir>\whisper\`
    (см. раздел ниже). При отсутствии файлов кнопка ASR неактивна, доступен ручной ввод.
  - `studio.VoiceStudioService` — единственный фоновый поток `ChatVoice-VoiceStudio`
    (daemon); UI читает volatile-снимки и не блокируется. Операции:
    - `validateSource(path)`: локальная проверка входного аудио. WAV копируется в
      `<dataDir>/staging/voice-studio/inbox/` и валидируется `WavValidator`; если WAV длиннее
      30 с, выполняется жёсткая обрезка до 30 с через `AudioTranscoder` (24 кГц моно PCM16).
      AIFF/MP3/OGG Vorbis/OGG Opus/FLAC на фоновом потоке конвертируются `AudioTranscoder`
      в 24 кГц моно PCM16 WAV там же (фаза `CONVERTING`), затем валидируются; всё, что
      длиннее 30 с, обрезается до 30.0 с, а в UI показывается предупреждение «Файл длиннее
      30 с — обрезано до 30 с.». Лимит входа 64 МБ; сбой конвертации —
      `CONVERSION_FAILED`/`UNSUPPORTED_FORMAT`, файл удаляется. Движок для валидации не
      требуется, Minecraft-поток не блокируется.
    - `transcribeStaged()`: ASR только при наличии бинарника и модели; результат попадает
      в подсказку транскрипта (редактируется вручную).
    - `createVoice(name, transcript, rights, keepSource)`: требует валидный WAV, имя
      1..128, транскрипт 1..8192 UTF-8 байт и подтверждение прав; при необходимости движок
      поднимается автоматически (`SpeechController.ensureEngineReady`, статус
      `chatvoice.studio.starting_engine`); Host перед `qt_extract_voice_ref` нормализует
      референс (DC, active RMS −20 dBFS, пик −1 dBFS) и возвращает `referenceGainDb`;
      `EXTRACT_VOICE` через Host
      (тот же последовательный движок), декодирование `spk/rvq`, сохранение в fast-каталог,
      немедленная регистрация `VOICE_REGISTER` на работающем Host (голос доступен без
      перезапуска), удаление staging-WAV (или перенос в `staging/voice-studio/kept/<id>.wav`
      при выборе «сохранить исходник»).
    - `renameVoice(id, name)` — меняет только отображаемое имя в сторе/каталоге (id неизменен;
      Host использует id, при следующем старте движка зарегистрирует новое имя).
    - `deleteVoice(id)`: удаление из стора и каталога, `VOICE_UNREGISTER` на Host (если
      движок готов), сброс `defaultVoice` на `serena` при совпадении, очистка ссылок на
      удалённый голос в активном серверном профиле; ссылки в других серверных профилях
      безопасно разрешаются в `SpeechController.resolveVoice` (неизвестный id → default →
      `serena`).
    - `exportBundle/previewBundle/importBundle` и `exportPack/previewPack/importPack`:
      асинхронные операции с понятными статусами/ошибками; после импорта голоса
      регистрируются на Host, активный профиль перечитывается при совпадении серверного
      ключа (`PlayerProfileService.reloadActive()`), серверные профили импортируются через
      `ProfileStore`/`ProfileBundle.apply`.
  - UI (EN/RU ключи, без декоративных заглушек):
    - `VoiceCreateScreen` ("Мастерская"): путь к аудио (или имя файла в inbox, кнопка
      «Обзор…» с внутриигровым picker и фильтром WAV/AIFF/MP3/OGG/FLAC/Opus), «Проверить
      аудио» (локально, без движка; при необходимости с конвертацией/обрезкой до 30 с),
      метрики/проблемы (Host сообщения), янтарное предупреждение об обрезке, имя, транскрипт
      + опциональная ASR-кнопка, тумблеры прав и хранения исходника, «Создать голос»,
      «Проверить созданный голос», сброс.
    - `VoiceManagerScreen` («Мои голоса»): выбор custom-голоса, инфо (id/кадры/длительность/
      извлечение/транскрипт), тест, переименование, удаление с подтверждением, назначение
      серверным default, экспорт/импорт ZIP-пакета голоса с тумблером перезаписи.
    - `ProfileBundleScreen` («Профили»): путь к ZIP, экспорт только настроек / с голосами,
      предпросмотр (сервер, игроки, голоса, конфликты), импорт с тумблерами «заменять
      профиль» и «перезаписывать голоса».
    - `ChatVoiceScreen`: кнопки Players / Voices / Voice Studio / My voices / Profiles / Done.
    - `VoiceLibraryScreen` теперь показывает и встроенные, и пользовательские голоса;
      `PlayersScreen` предлагает все голоса (default + 9 встроенных с паддингом референса,
      см. `BUILTIN_VOICES.md` + custom).
    - Все экраны возвращают `isPauseScreen() == false`, чтобы предпрослушивание звука не
      ставило одиночную игру на паузу.

## Хранилище и политика

- Профили голосов (общие): `<dataDir>/voices/custom/<id>/` (килобайты).
- Временные исходники: `<dataDir>/staging/voice-studio/inbox/` (очищается при старте
  сервиса); сохранённые по явному выбору WAV: `staging/voice-studio/kept/<id>.wav`;
  логи/выход ASR: `staging/voice-studio/asr/`.
- Экспорт по умолчанию: `<dataDir>/exports/` (`chatvoice-profile-settings.zip`,
  `chatvoice-profile-with-voices.zip`, `chatvoice-voice-<id>.zip`). Относительные пути в UI
  разрешаются от `exports`, расширение `.zip` дописывается при отсутствии.
- Серверные профили игроков: `<dataDir>/profiles/servers/` (общие для всех инстансов).
- Форматы входа: WAV/AIFF/MP3/OGG Vorbis/OGG Opus/FLAC. WAV поддерживает PCM16/24/float32,
  mono/stereo, 8–192 кГц (8-битный WAV отклоняется валидатором); не-WAV декодируется
  лёгкими Java-библиотеками (JLayer/MP3SPI, JOrbis для Ogg Vorbis, jFLAC, Concentus + Ogg-
  демуксер, без FFmpeg) в 24 кГц моно PCM16. Vorbis декодируется напрямую через JOrbis
  (обход бага VorbisSPI с обрезанием mono-файлов). M4A/AAC/WMA не поддерживаются —
  сконвертируйте вручную; UI и picker показывают только поддерживаемые расширения.
  Рекомендуется ~20 с (10–30 с) чистого голоса; файлы >30 с жёстко обрезаются до 30.0 с
  (720000 кадров) с предупреждением.
- Голоса встроенных id (`serena`, `vivian`, `uncle_fu`, `ryan`, `aiden`, `ono_anna`, `sohee`,
  `eric`, `dylan`) зарезервированы: импорт/создание такого id отклоняется.

## Проверки

- `common-core/scripts/test_core.bat` (JDK 8): **39/39 PASS** — прежние 20 + 19 новых проверок
  хранилища голосов, VoicePack, ProfileBundle (roundtrip, reserved ids, конфликты skip/replace,
  settings-only, future format version, path traversal ZIP).
- `tests/phase6/run_phase6_cycle.bat` (JDK 8, реальный Host CUDA) — **17/17 PASS**,
  локальный отчёт `tests/results/phase6_cycle.json` (не в git):
  - Host ready за 2036 мс; референс 2.96 с WAV (synthesize serena: 2.96 с аудио, synthMs 578,
    TTFA 119 мс);
  - `VALIDATE_AUDIO` ok: 2.96 с, 24000 Гц, PCM16, peak 0.411, RMS 0.062, clipping 0,
    silence 0.324;
  - `EXTRACT_VOICE` → 37 кадров ICL, `spk` 8192 Б, `rvq` 814 Б, extractMs 308.8 (wall 311 мс);
  - сохранение/чтение `CustomVoiceStore`, `VOICE_REGISTER` и синтез кастомным голосом
    (`SYNTHESIS_COMPLETED`, 1.6 с аудио, synthMs 308, TTFA 62 мс);
  - VoicePack: reserved-builtin отклонён, импорт с пропуском конфликта, импортированный голос
    зарегистрирован и синтезирует;
  - ProfileBundle: свежий импорт, skip-конфликты (профиль и голос сохранены),
    replace-конфликты (профиль и голос перезаписаны), settings-only, path traversal ZIP
    отклонены.
- Fabric-адаптер: `gradlew build --offline --no-daemon` (JDK 25) — OK,
  `chatvoice-fabric-26.3-0.1.0.jar` 322 394 Б.
- In-game smoke (`runClient`, `CVTest`, `-PcvTestOnJoin=true`, окно уводилось за пределы экрана):
  движок готов, тестовая фраза `playback started` → `playback finished` (без регрессии
  относительно Этапа 5). Лог: `tests/logs` (не коммитится).
- Языковые файлы EN/RU проверены скриптом: JSON валиден, все используемые в UI ключи
  присутствуют, число плейсхолдеров совпадает.

## Исправление шума при клонировании (2026-12-25)

Наблюдение пользователя: клонированный голос `fonzik` узнаваем, но с постоянным
неприятным шумом; исходный `Fonzik.wav` чистый (48 кГц, 16 бит, стерео с идентичными
каналами, peak 0.596, RMS -27.3 дБ, шумовой пол в паузах -67 дБ; 25.87 с).

Диагностика (Host + один и тот же профиль `ref.spk`/`ref.rvq`, разные `refText`; синтез
фразы «Привет! Так звучит мой голос в ChatVoice.», ru, seed 43):

| Вариант `refText` | Длит., с | RMS, дБ | p10 кадров, дБ | 3–8 кГц доля | spectral flatness |
|---|---|---|---|---|---|
| пользовательский текст (без пробелов после точек) | 4.32 | -25.5 | -52.0 | 0.160 | 0.060 |
| тот же текст, но с пробелами после `.` | 2.72 | -31.9 | -75.3 | 0.051 | 0.017 |
| проверенный текст из старого профиля | 2.40 | -33.1 | -62.9 | 0.039 | 0.015 |
| встроенный `serena` (эталон) | 2.96 | -24.2 | -98.3 | 0.020 | 0.025 |

Причина: в ICL-режиме текст референса токенизируется и подаётся вместе с кодеками
референса; пропущенные пробелы после точек (`хвои.Перекликались`, `ветки.Чуть`,
`ручей.В`) склеивают предложения в один токен-«слово» и ломают соответствие
текст/аудио, из-за чего модель генерирует широкополосный шум. Лексические отличия
(«журчал»/«шуршал» и т.п.) на шум влияют слабее, чем пунктуация.

Исправление:
- `CustomVoiceStore.normalizeTranscript()` (common-core): схлопывает пробелы/переводы
  строк, убирает пробелы перед знаками препинания, ставит пробел после `.,!?;:…` перед
  словом (не трогая десятичные `3.14`); применяется при создании голоса,
  при показе подсказки ASR, при сохранении в `ref.txt`/`voice.json` и при регистрации
  любого custom-голоса на Host (в т.ч. старых/импортированных).
- Существующий голос `custom_a950cba70b17` в Prism-инстансе отремонтирован: `ref.txt` и
  `voice.json.refText` заменены на проверенный текст из старого профиля (436 символов),
  `ref.spk`/`ref.rvq` не менялись. Core-тест: `voice.transcript_normalize`.

## Установленный whisper.cpp (локально, 2026-12-25)

- Репозиторий: `ggml-org/whisper.cpp` (ex-`ggerganov/whisper.cpp`), релиз **v1.9.0**,
  Windows CPU-сборка `whisper-bin-x64.zip` (SHA-256
  `00c4304b6be363a224a4b69829df49009f74131df8c3ce6a5878b89a11cd26ef`, 5 410 599 Б).
  Последний релиз v1.9.6 не содержит Windows-бинарников (только исходники).
- Устанавливается в `<dataDir>/asr/whisper/`: `whisper-cli.exe`, `whisper.dll`,
  `ggml.dll`, `ggml-base.dll`, `ggml-cpu.dll`, `SDL2.dll`.
- Модель: `ggml-small-q8_0.bin` (264 464 607 Б, SHA-256
  `49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f`, совпадает с
  Hugging Face LFS OID) из `huggingface.co/ggerganov/whisper.cpp` (зеркало:
  `ArmchFlow/ChatVoice/whisper/ggml-small-q8_0.bin`); кладётся в
  `<modelsDir>/whisper/ggml-small-q8_0.bin`.
- Проверка CLI теми же аргументами, что использует `AsrService`:
  - 3.0 с TTS-WAV → 3.64 с всего (encode 2.84 с), текст `Привет! Так звучит мой голос в chat voice.`;
  - 25.9 с `Fonzik.wav` с `-t 6` → 7.23 с всего (encode ~3 с, decode 4.18 с), текст
    распознан, метки времени в `<prefix>.txt` снимаются `AsrService.cleanTranscript`.
- Пути ASR не хранятся в `settings.json`: `asrExe`/`asrModel` выводятся из общего
  хранилища (`<dataDir>/asr/whisper/whisper-cli.exe`, `<modelsDir>/whisper/ggml-small-q8_0.bin`);
  `asrLanguage` — переносимая настройка (`ru` по умолчанию).
- Лицензии/атрибуция whisper.cpp и модели — в Этапе 10 (`MODEL_LICENSES.md` и т.д.).

## Опция «Озвучивать свой чат» (2026-12-25)

- `ChatVoiceConfig.speakSelf` (по умолчанию `false`, системное свойство
  `chatvoice.speakSelf`), кнопка-переключатель в главном экране `ChatVoiceScreen`
  («Озвучивать свой чат: ВКЛ/ВЫКЛ» / «Hear own chat»).
- `ChatInterceptor` пропускает собственные сообщения только при `speakSelf=false`; при
  включении используется обычный UUID-профиль игрока (голос/громкость/мьют). В тестовом
  Prism-инстансе включено (`speakSelf: true`).

## Ограничения и что не проверено

- Бинарник whisper.cpp и модель не входят в JAR и не скачиваются автоматически (это
  задача Model Manager Этапа 7); без файлов кнопка ASR неактивна, ручной транскрипт
  работает. Скорость на GPU-сборке whisper (cuBLAS) не проверялась — используется CPU-сборка.
- Визуальная/интерактивная проверка экранов после этих правок (кнопка ASR с реальным WAV,
  переключатель своего чата, тест отремонтированного голоса) требует прогона пользователем;
  автоматически проверены core-тест (40/40), Host-диагностика шума, сборка JAR (324 002 Б)
  и загрузка обновлённого мода в Prism-инстансе (init без ошибок настроек).
- В `run/options.txt` для автотестов должны быть ненулевые `soundCategory_master` и
  `soundCategory_voice` (иначе SoundEngine возвращает `NOT_STARTED` — мод корректно
  сообщает об ошибке и не зависает).
