# ChatVoice IPC Protocol v1

Транспорт: два Windows Named Pipes на одну сессию, создаёт Host (`chatvoice-tts-host --serve`).

- `control` — JSON-сообщения в обе стороны, кадр: `u32 LE length` (1..1048576) + UTF-8 JSON.
- `audio` — только Host → клиент, бинарные кадры Float32 PCM 24 кГц моно.

Имена каналов задаются клиентом (голые имена `[A-Za-z0-9._-]{1,200}`), Host добавляет `\\.\pipe\`.
Каждый канал создаётся с `PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE`,
`PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS`, одним экземпляром и
DACL только для SID текущего пользователя (SDDL `D:P(A;;GA;;;<SID>)`).

## Подключение и аутентификация

1. Клиент подключается сначала к control-каналу, затем к audio-каналу.
2. Клиент отправляет `HELLO` (первый кадр control):
   `{"v":1,"type":"HELLO","token":"<hex>","protocol":1,"client":"<name>"}`
   `--token` задаётся при запуске Host: 16..256 hex-символов, сравнение constant-time.
3. Host проверяет канал, версию и токен. При ошибке отправляет `ERROR` и завершается с кодом 3.
4. После успешного `HELLO` Host шлёт `HOST_READY`, затем запускает движок.

Таймаут ожидания клиента и `HELLO` — `--accept-timeout-ms` (по умолчанию 15000). При обрыве
control/audio канала Host завершает процесс (аварийный выход, код 0).

## Аудиокадр (audio pipe)

32-байтный заголовок, little-endian:

| Смещение | Размер | Поле |
|---|---|---|
| 0 | 4 | magic `CVA1` (байты `C`,`V`,`A`,`1`) |
| 4 | 1 | version = 1 |
| 5 | 1 | flags: bit0 = EOS |
| 6 | 1 | sampleFormat = 1 (F32LE) |
| 7 | 1 | channels = 1 |
| 8 | 8 | requestId (u64) |
| 16 | 4 | sequence (u32) |
| 20 | 4 | sampleRate = 24000 |
| 24 | 4 | nSamples |
| 28 | 4 | reserved = 0 |

Далее `nSamples * 4` байт Float32 PCM (только если `nSamples > 0`).
`sequence` для data-кадров одного запроса идёт подряд с 0; EOS-кадр (`flags=1`, `nSamples=0`) имеет
следующий номер. Порядок кадров одного запроса сохраняется.

## Сообщения клиента → Host

Все сообщения после `HELLO` содержат `"v":1` и ненулевой `"id"` (uint, уникальный в рамках сессии,
безопасно в JSON как integer до 2^53-1). Успешные запросы получают события с тем же `id`; ошибки
валидации/движка приходят как `ERROR` с тем же `id`, если он был корректно прочитан.

| type | Поля | Ответ/события |
|---|---|---|
| `SYNTHESIZE` | `text`, опц. `lang` (по умолчанию `--lang`, обычно `russian`), `voice` (по умолчанию default-голос), `seed` (по умолчанию 43), `buffer` (bool, принудительно буферизованный режим) | `SYNTHESIS_ACCEPTED` → `SYNTHESIS_STARTED` → `AUDIO_STREAM_STARTED` → аудио-кадры/EOS → `SYNTHESIS_COMPLETED`, либо `SYNTHESIS_FAILED` / `SYNTHESIS_CANCELLED` |
| `CANCEL_REQUEST` | `target` (id запроса SYNTHESIZE) | без ack; для активного — `SYNTHESIS_CANCELLED` после срабатывания отмены; для ожидающего в очереди — немедленно `SYNTHESIS_CANCELLED`; ошибка — `ERROR` (`REQUEST_NOT_FOUND`) |
| `VOICE_REGISTER` | `voiceId` (`[A-Za-z0-9_.-]{1,64}`), `spkBase64` (ровно 8192 байта float32[2048]), `rvqBase64` (11-бит LSB-first, [K=16,T]), `refText` (1..8192 UTF-8 байт, без NUL), опц. `displayName` (до 128), опц. `frames` (если задано — должно совпадать с распакованным T) | `VOICE_REGISTERED`; первый зарегистрированный голос становится default |
| `SET_VOICE` | `voice` (id или пустая строка — снять default) | `VOICE_SET_RESULT` |
| `VOICE_LIST` | — | `VOICE_LIST_RESULT` |
| `VOICE_UNREGISTER` | `voice` | `VOICE_UNREGISTERED` (если голос был default, default сбрасывается) |
| `EXTRACT_VOICE` | `voiceId`, `audioPath` (абсолютный локальный путь), `refText` (1..8192 байт) | `EXTRACT_VOICE_ACCEPTED` → `EXTRACT_VOICE_STARTED` → `EXTRACT_VOICE_COMPLETE` / `EXTRACT_VOICE_FAILED`; ошибка входных полей — `ERROR` |
| `VALIDATE_AUDIO` | `audioPath` (абсолютный путь) | `VALIDATE_AUDIO_ACCEPTED` → `AUDIO_VALIDATION_RESULT` |
| `GET_ENGINE_STATUS` | — | `ENGINE_STATUS_RESULT` |
| `GET_BACKEND_INFO` | — | `BACKEND_INFO_RESULT` |
| `PING` | опц. `id` | `PONG` (id эхом, если был) |
| `SHUTDOWN` | — | `SHUTDOWN_COMPLETE`; процесс завершается |

## События Host → клиент

Все содержат `"v":1,"type":"..."`.

**Lifecycle**
- `HOST_READY` `{hostVersion, protocol, buildBackend, device}`
- `ENGINE_INITIALIZING` `{}`
- `MODEL_LOADING` `{device}`
- `MODEL_READY` `{modelType:"base", codebooks:16, speakers:0, loadMs, device, languages:[...]}`
- `WARMUP_STARTED` `{seed, words}` → `WARMUP_COMPLETE` `{elapsedMs, audioSec, samples, seed}`
- `ENGINE_ERROR` `{phase:"init"|"warmup", code:"MODEL_LOAD_FAILED"|"WARMUP_FAILED", message, fatal:true}`
- `HEARTBEAT` `{state, ts}` каждые 2 с; `ts` — epoch ms
- `SHUTDOWN_COMPLETE` `{forced?:true}`

**Синтез**
- `SYNTHESIS_ACCEPTED` `{id, queuePosition, voiceId, seed, buffered, textChars, words}`
- `SYNTHESIS_STARTED` `{id, seed, voiceId, buffered, lang}`
- `AUDIO_STREAM_STARTED` `{id, sampleRate:24000, channels:1, format:"f32le", buffered}`
- `SYNTHESIS_COMPLETED` `{id, voiceId, buffered, samples, audioSec, synthMs, ttfaMs, seed, attempts, retried, earlyEosSuspected, textChars, words}`
- `WARMUP_COMPLETE` `{elapsedMs, audioSec, samples, seed, voice, buffered}`; warmup идёт buffered-путём
  с default-голосом, если он зарегистрирован до старта (serve-опция `--warmup-wait-voice-ms N`).
- `SYNTHESIS_CANCELLED` `{id, reason:"client_cancel"|"shutdown", voiceId}`
- `SYNTHESIS_FAILED` `{id, code, message, voiceId, retried, attempts}`
- Коды отказа: `INVALID_PARAMS`, `MODE_INVALID`, `GENERATE_FAILED`, `OUT_OF_MEMORY`, `CANCELLED`,
  `EMPTY_AUDIO`, `BACKPRESSURE`, `CONNECTION_LOST`, `AUDIO_FLUSH_TIMEOUT`, `UNKNOWN`; при submit:
  `ENGINE_NOT_READY`, `EMPTY_TEXT`, `TEXT_TOO_LONG`, `UNSUPPORTED_LANGUAGE`, `INVALID_SEED`,
  `NO_VOICE`, `VOICE_NOT_FOUND`, `DUPLICATE_REQUEST`, `INVALID_REQUEST`.

**Голоса и аудио**
- `VOICE_REGISTERED` `{id, voiceId, frames, numCodebooks, becameDefault}`
- `VOICE_SET_RESULT` `{id, defaultVoice|null}`
- `VOICE_LIST_RESULT` `{id, defaultVoice|null, voices:[{voiceId, displayName, frames, numCodebooks, refChars}]}`
- `VOICE_UNREGISTERED` `{id, voiceId, wasDefault}`
- `EXTRACT_VOICE_ACCEPTED` `{id, queuePosition, voiceId}`
- `EXTRACT_VOICE_STARTED` `{id, voiceId}`
- `EXTRACT_VOICE_COMPLETE` `{id, voiceId, refText, spkBase64, rvqBase64, frames, numCodebooks, durationSec, extractMs, elapsedMs, issues:[...], metrics:{...}}`
- `EXTRACT_VOICE_FAILED` `{id, voiceId, code, message, elapsedMs, issues:[...], metrics:{...}}`
- `VALIDATE_AUDIO_ACCEPTED` `{id, queuePosition}`
- `AUDIO_VALIDATION_RESULT` `{id, ok, code?, message?, elapsedMs, issues:[{code,severity:"error"|"warning",message}], metrics:{...}}`
- `metrics`: `durationSec`, `sourceDurationSec`, `sourceSampleRate`, `sourceChannels`, `sourceBits`,
  `sourceFormat`, `peak`, `rms`, `clippingRatio`, `silenceRatio`, `activeRatio`, `dcOffset`, `finite`.
- Ошибки извлечения: коды валидации (`TOO_SHORT`, `TOO_LONG`, `SILENT`, `TOO_QUIET`, `HEAVY_CLIPPING`,
  `MOSTLY_SILENCE`, `NO_SPEECH`, `EMPTY_AUDIO`, `INVALID_AUDIO`, `FILE_NOT_FOUND`, `INVALID_PATH`,
  `FILE_TOO_LARGE`, `UNSUPPORTED_AUDIO_FORMAT`, `INVALID_WAV`, `DECODE_FAILED`) плюс `UNEXPECTED_EMBEDDING`,
  `UNEXPECTED_RVQ`, `RVQ_PACK_FAILED`, `INVALID_PARAMS`, `MODE_INVALID`, `GENERATE_FAILED`,
  `OUT_OF_MEMORY`, `UNKNOWN`.

**Статус/бэкенд**
- `ENGINE_STATUS_RESULT` `{id, state, buildBackend, device, backendIsCpu, modelType, codebooks, speakers,
  languages, defaultVoice|null, queueSize, activeRequest, voices, completed, failed, cancelled, retried,
  uptimeMs, audio:{sampleRate, channels, format:"f32le"}}`
  (`state`: `STARTING|INITIALIZING|LOADING_MODEL|WARMING_UP|READY|ERROR|STOPPING|STOPPED`;
  счётчики `completed/failed/cancelled` включают и извлечение; `retried` — только синтез).
- `BACKEND_INFO_RESULT` `{id, hostVersion, buildBackend, requestedDevice, qwenAbi:6, qwenVersion,
  modelType, codebooks, speakers, state, backendIsCpu}`
- `ERROR` `{id?, code, message, fatal:false}`. Коды: `INVALID_JSON`, `PROTOCOL_UNSUPPORTED`,
  `INVALID_HELLO`, `AUTH_FAILED`, `INVALID_REQUEST`, `UNKNOWN_MESSAGE`, `ENGINE_NOT_READY`, ...
  `PING`/`HELLO`/`SHUTDOWN` обрабатываются до общей проверки `id`.

## Порядок, очередь и отмена

- В движке одна последовательная очередь задач: `SYNTHESIZE`, `EXTRACT_VOICE`, `VALIDATE_AUDIO`.
  FIFO; одновременно выполняется одна задача. `SYNTHESIS_ACCEPTED` отправляется до пробуждения
  worker-потока, поэтому порядок «accepted → started» гарантирован.
- `CANCEL_REQUEST` для **ожидающего** SYNTHESIZE удаляет задачу из очереди и сразу шлёт
  `SYNTHESIS_CANCELLED`, не затрагивая активный синтез.
- `CANCEL_REQUEST` для **активного** SYNTHESIZE выставляет флаг, `qt_tts_params.cancel` опрашивается
  Qwen на каждом шаге Talker (~83 мс); после возврата `qt_synthesize` шлётся `SYNTHESIS_CANCELLED`.
  Уже поставленные в очередь аудио-кадры этого запроса отбрасываются; EOS для отмены не отправляется.
- Очередь исходящего аудио ограничена (`--max-audio-queue-mb`, по умолчанию 8 МБ) и 4096 кадрами.
  В потоковом колбэке Qwen переполнение не блокирует поток, а прерывает синтез (`BACKPRESSURE`).
  В буферизованном режиме движок ждёт освобождения места до 5 с на кадр.
- Очередь control-событий ограничена 4096 сообщениями; переполнение не блокирует движок.
- Таймауты записи: control 3000 мс, audio 5000 мс; при ошибке канал помечается failed, главный
  поток завершает Host.
- Извлечение и валидация не отменяются (в C ABI нет cancel для `qt_extract_voice_ref`). Они всегда
  выполняются после ранее поставленных задач; клиент, открывающий Voice Studio, приостанавливает
  отправку новых SYNTHESIZE до завершения извлечения.

## Валидация аудио (WAV)

Поддерживается: RIFF/WAVE, PCM16/PCM24/Float32, моно или стерео, частота 8..192 кГц, файл до 200 МБ;
декодирование в Float32 24 кГц моно (ресемплинг upstream `audio-resample.h`). Host принимает только WAV
(MP3/FLAC/OGG конвертируются мод-клиентом в WAV до вызова Host); >30 с в WavValidator — предупреждение
`LONG`/`TOO_LONG` о будущей обрезке, а не ошибка; мод обрезает вход до 30 с до извлечения. Ошибки:
`TOO_SHORT` (<2 с), `SILENT`, `TOO_QUIET`, `HEAVY_CLIPPING` (>30% сэмплов у полной шкалы),
`MOSTLY_SILENCE` (>90% тихих 20-мс фреймов), `NO_SPEECH` (<3% активных фреймов). Предупреждения:
`SHORT`, `LONG`, `TOO_LONG`, `LOW_VOLUME`, `CLIPPING`, `EXCESSIVE_SILENCE`, `LITTLE_SPEECH`, `DC_OFFSET`.
Извлечение отклоняется при любой error-проблеме; предупреждения возвращаются в `issues`.

## Ограничения v1

- Один клиент на Host; повторный `HELLO` не поддерживается.
- `AUDIO_VALIDATION_RESULT`/`EXTRACT_VOICE`/`SYNTHESIZE` требуют состояния `READY`; до готовности
  движка возвращается `ERROR ENGINE_NOT_READY`.
- `GET_BACKEND_INFO` не выполняет повторный probe (для выбора backend клиент запускает `--probe`).
- После `SHUTDOWN_COMPLETE` Host закрывает каналы; при зависании `qt_init` движок может не успеть
  корректно освободиться за 3 с — тогда в `SHUTDOWN_COMPLETE` ставится `"forced":true`, процесс
  завершается ОС.
