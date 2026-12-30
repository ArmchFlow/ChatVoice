# ChatVoice Java 8 IPC-клиент и JNI-мост (Этап 3)

## Компоненты

- `native/ipc-client/native/chatvoice_ipc.cpp` → `native/ipc-client/build/chatvoice-ipc.dll`
  - JNI-обёртка над Windows Named Pipes (overlapped I/O).
  - Скомпилирована против заголовков JDK 8 (`include/jni.h`), совместима с Java 8..25.
  - Методы `dev.chatvoice.ipc.NativePipe`: `nativeConnect`, `nativeReadExact`, `nativeWriteAll`,
    `nativeClose`.
  - Чтение — блокирующее до данных или закрытия канала (таймаут-отмена чтения запрещена: как
    показал опыт Phase 2, отмена успешно завершившегося overlapped-чтения теряет байты и ломает
    framing). Запись — с таймаутом 5000 мс. `nativeClose` вызывает `CancelIoEx(handle, NULL)` и
    `CloseHandle`, что пробуждает читателей с ошибкой закрытия.
- `common-core/src/main/java/dev/chatvoice/core/json/Json.java`
  - Минимальный JSON-кодек без внешних зависимостей (Java 8): объекты `LinkedHashMap`, массивы
    `ArrayList`, целые `Long`/дробные `Double`, корректные escape/UTF-8.
- `common-core/src/main/java/dev/chatvoice/core/protocol/Protocol.java` — константы протокола v1
  (версии, размеры, magic аудиокадра, имена событий).
- `native/ipc-client/java/src/main/java/dev/chatvoice/ipc/`:
  - `NativePipe` — загрузка DLL (`System.load(absPath)`) и JNI-методы.
  - `HostClient` — подключение control/audio, `HELLO`, потоки чтения control (JSON-события) и audio
    (бинарные кадры), фрейминг, `waitAny`/`waitEvent`, `registerVoice`, `beginSynthesize`,
    `synthesize` (синхронный helper), `cancel`, `extractVoice`, `request`, `shutdown`, `close`.
    Каждое событие/кадр получает `_recvNanos`/`receivedNanos`; аудиокадры группируются по requestId.
  - `HostProcessManager` — запуск `chatvoice-tts-host.exe --serve` (pipe-имена и 256-битный токен
    генерируются на сессию), лог stdout/stderr в файл, `stop` с `SHUTDOWN_COMPLETE` и ожиданием
    процесса, `killAndDetectCrash` (обнаружение обрыва читателями), `restartAfterCrash` с лимитом
    автоматических перезапусков (по умолчанию 1).
- `native/ipc-client/java/src/test/java/dev/chatvoice/ipc/test/IpcHarness.java` — тестовое
  приложение (не Minecraft), проверяет полный цикл.

## Сборка

- `native/ipc-client/scripts/build_ipc.bat` — VS2022 + CMake/Ninja → `build/chatvoice-ipc.dll`
  (33280 Б).
- `native/ipc-client/scripts/build_java.bat` — JDK 8 `javac -source 1.8 -target 1.8` (путь через `JAVA8_HOME`) →
  `java/build/classes` и `java/build/chatvoice-ipc-client.jar` (33145 Б); проверено `javap`:
  major version 52 (Java 8 bytecode).

## Прогон IpcHarness (2026-12-25)

Команда (одинаковая для JDK 8 и JDK 25; меняется только `java`):
```
java -cp native\ipc-client\java\build\classes dev.chatvoice.ipc.test.IpcHarness ^
  --exe native\tts-host\build\cuda\Release\chatvoice-tts-host.exe ^
  --ipc-dll native\ipc-client\build\chatvoice-ipc.dll ^
  --talker ...\qwen3-tts-1.7b-ru-stress\talker-q8_0.gguf ^
  --tokenizer ...\qwen3-tts-1.7b-ru-stress\tokenizer-q8_0.gguf ^
  --device cuda --voices-root ...\voices --fixtures-dir tests\fixtures ^
  --ref-wav <ref-wav> --log-dir tests\logs ^
  --out-file tests\results\phase3_java8_cuda.json
```

| Прогон | Java | Результат | Длительность | Файл |
|---|---|---|---|---|
| JDK 8, CUDA Host | 8 | **24/24 PASS** | 11.8 с | локальный отчёт `phase3_java8_cuda.json` |
| JDK 25 (25.0.5.1), CUDA Host | 25 | **24/24 PASS** | 12.5 с | локальный отчёт `phase3_java25_cuda.json` |

Проверено (оба JDK):
- `HOST_READY` + lifecycle события; `readyMs` 2.12 с (JDK8) / 2.14 с (JDK25); warmup 545/561 мс.
- Регистрация `serena` (127 кадров) и `serena-warm` (91); `VOICE_LIST` default=`serena`.
- Синтез `natural_ru` (`serena`, seed 43, streaming GPU): 5.84 с аудио, synth 1155/1235 мс,
  TTFA Host 167/175 мс, клиентский TTFA 168/176 мс; 12 data-кадров + 1 EOS, seq непрерывен,
  24 кГц моно F32; порядок событий `ACCEPTED, STARTED, AUDIO_STREAM_STARTED, COMPLETED`.
- Смена голоса `serena-warm`: 6.64 с, synth 1263/1274 мс, TTFA 117/125 мс; SHA-256 аудио отличается,
  `MODEL_READY` ровно 1 (модель не перезагружается).
- Ошибка `VOICE_NOT_FOUND` для неизвестного голоса.
- Отмена queued (0–1 мс) и активного запроса (23 мс), EOS для отменённого не приходит; следующий
  синтез после отмены успешен.
- `EXTRACT_VOICE` из `serena.wav`: 120 кадров, `spk` 8192 Б, `rvq` 2640 Б, extract 813/833 мс;
  регистрация `extracted1` и успешный синтез им; пустой транскрипт → `INVALID_TRANSCRIPT`.
- `GET_ENGINE_STATUS`: READY, queue/active 0, completed 5, cancelled 2.
- Имитация падения Host (`killAndDetectCrash`): клиент обнаружил закрытие канала
  (`control/audio reader: pipe closed by peer`); `restartAfterCrash` (generation 2) → ready →
  регистрация голоса → синтез успешен; повторный `restartAfterCrash` отклонён лимитом; `stop`
  вернул exit code 0.
- Логи Host: `tests/logs/phase3_java_host_cuda_gen{1,2}.log` (JDK8) и
  `tests/logs/jdk25/phase3_java_host_cuda_gen{1,2}.log` (JDK25).

## Ограничения и что будет изменено на Этапе 4

- `HostClient` хранит все события и аудиокадры в памяти (удобно для тестов/утилит). Для
  Minecraft-адаптера нужен потоковый потребитель: колбэк событий и ограниченная очередь
  аудиокадров без хранения истории; синхронные helper-методы нельзя вызывать из игрового потока.
- После перезапуска Host его реестр голосов пуст — адаптер должен повторно зарегистрировать
  встроенные/пользовательские профили (харнесс это делает).
- JNI DLL должна поставляться в runtime-пакете рядом с Host; `NativePipe.load(path)` вызывается
  один раз на JVM.
- Автоматические перезапуски ограничены одним; уведомления пользователю и выбор backend
  (probe → CUDA/Vulkan/CPU) реализуются в адаптере/менеджере моделей (Этапы 4/7).
