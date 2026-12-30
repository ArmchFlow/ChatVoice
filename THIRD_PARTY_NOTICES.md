# Third-party notices / Сторонние компоненты

ChatVoice (MIT, `LICENSE`) использует следующие сторонние компоненты и данные. Модели в JAR
не входят; URL и SHA-256 фиксируются в манифесте и документации только по факту.

| Компонент | Версия/ревизия | Лицензия | Где |
|---|---|---|---|
| qwentts.cpp | `f7e9ad57e01b2fb6a3f55785d683e09a19cc0153` | MIT | `native/third_party/qwentts.cpp` |
| ggml | `9b044a1dabb929ba14444fab3fdff5ddebe067ee` | MIT | `native/third_party/qwentts.cpp/ggml` |
| yyjson | vendor в qwentts.cpp | MIT | `native/third_party/qwentts.cpp/vendor/yyjson` |
| Qwen3-TTS-12Hz-1.7B-Base | ревизия `fd4b254389122332181a7c3db7f27e918eec64e3` | Apache-2.0 | модель пользователя (не в JAR) |
| Qwen3-TTS-12Hz-1.7B-CustomVoice | ревизия `0c0e3051f131929182e2c023b9537f8b1c68adfe` | Apache-2.0 | источник референсов встроенных голосов (WAV не в JAR) |
| RU-Stress-CF LoRA (`siriusfreak/qwen3-tts-12hz-1.7b-ru-stress-cf`) | ревизия `c16b3af3db3095120efc1ebb73f6522442bcb3b1` | Apache-2.0 | слит в модель (не в JAR) |
| whisper.cpp | v1.9.0 (`whisper-bin-x64.zip`) | MIT | опциональный ASR (`<dataDir>\asr\whisper`) |
| Whisper small Q8_0 (`ggml-small-q8_0.bin`) | ggerganov/whisper.cpp | MIT (по карточке/манифесту) | опциональный ASR |
| Fabric Loader / Fabric API / Fabric Loom | по `fabric-26.3/gradle.properties` | Apache-2.0 | compile/runtime зависимости (не в JAR) |
| Mod Menu | 21.0.3 (compileOnly) | MIT | не входит в JAR |
| NVIDIA CUDA runtime DLL (cudart/cublas/cublasLt 12.4) | CUDA Toolkit 12.4 | NVIDIA CUDA EULA | локальный runtime-пакет CUDA |
| Microsoft Visual C++ Redistributable runtime DLL (`msvcp140.dll`, `msvcp140_1.dll`, `vcruntime140.dll`, `vcruntime140_1.dll`, `vcomp140.dll`) | VS 2022 Build Tools 14.44 x64 | Microsoft Visual C++ Redistributable / distributable code terms | встроены во все runtime-пакеты (`<dataDir>\engine\runtime\{cpu,vulkan,cuda}`) |
| RUAccent (`ruaccent/accentuator`: turbo3.1 ONNX + dictionaries) | v1 / HF turbo3.1 | MIT | optional accent package (`<dataDir>\accent\ruaccent`) |
| ONNX Runtime CPU 1.24.4 | v1.24.4 | MIT | optional accent package (`onnxruntime.dll`); headers in `native/tts-host/third_party/onnxruntime` |
| JLayer | 1.0.1.4 (`com.googlecode.soundlibs:jlayer`) | LGPL-2.0-or-later | MP3 decode; `libs/jlayer-1.0.1.4.jar`, shaded into mod JAR |
| MP3SPI | 1.9.5.4 (`com.googlecode.soundlibs:mp3spi`) | LGPL-2.0-or-later | Java Sound MP3 SPI; `libs/mp3spi-1.9.5.4.jar`, shaded |
| JOrbis | 0.0.17.4 (`com.googlecode.soundlibs:jorbis`) | LGPL-2.0-or-later | Ogg/Vorbis decode + Ogg page parsing; `libs/soundlibs-jorbis-0.0.17.4.jar`, shaded |
| Tritonus Share | 0.3.7.4 (`com.googlecode.soundlibs:tritonus-share`) | LGPL-2.0-or-later | shared Java Sound support; `libs/tritonus-share-0.3.7.4.jar`, shaded |
| jFLAC codec | 1.5.2 (`org.jflac:jflac-codec`) | LGPL-2.1 (GNU Library GPL) | FLAC decode/SPI; `libs/jflac-codec-1.5.2.jar`, shaded |
| Concentus | 1.0.2 (`io.github.jaredmdobson:concentus`) | BSD-3-Clause (Opus/Xiph copyright) | Ogg Opus decoder; `libs/concentus-1.0.2.jar`, shaded |

Лицензии моделей и данные обучения — см. `MODEL_LICENSES.md`. Атрибуция голосов — см.
`VOICE_ATTRIBUTION.md`. Тестовые инструменты (Python, PyTorch, faster-qwen3-tts,
faster-whisper, PyAV, numpy, psutil) в поставку не входят. FFmpeg не встраивается и не
требуется: конвертация выполняется лёгкими Java-декодерами (WAV/AIFF — Java Sound,
MP3 — JLayer/MP3SPI, OGG Vorbis — JOrbis, FLAC — jFLAC, OGG Opus — Concentus).
Тексты LGPL/BSD лицензий и исходники библиотек доступны в Maven Central по координатам
в таблице; библиотеки распространяются без изменений.
