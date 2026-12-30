# Лицензирование (сводка)

- ChatVoice — MIT (`LICENSE`).
- qwentts.cpp, ggml, yyjson, whisper.cpp — MIT (см. `THIRD_PARTY_NOTICES.md`).
- Qwen3-TTS Base/CustomVoice/Tokenizer — Apache-2.0; RU-Stress-CF LoRA/merged — Apache-2.0
  (ограничения на данные обучения — в карточке HF; см. `MODEL_LICENSES.md`).
- Встроенные голоса — производные ICL-профили из выходов CustomVoice (Apache-2.0);
  атрибуция — `VOICE_ATTRIBUTION.md`; WAV не распространяются.
- Minecraft/Fabric API/Fabric Loader — по своим лицензиям (Fabric — Apache-2.0, Minecraft —
  EULA Mojang/Microsoft); Mod Menu (compileOnly) — MIT, в JAR не входит.
- NVIDIA CUDA redistributables в локальном runtime-пакете CUDA — NVIDIA CUDA EULA.
- Microsoft Visual C++ Redistributable DLL (`msvcp140.dll`, `msvcp140_1.dll`, `vcruntime140.dll`,
  `vcruntime140_1.dll`, `vcomp140.dll`) встроены во все runtime-пакеты — Microsoft
  Visual C++ Redistributable / distributable code terms.
- Qwen/ASR/RUAccent модели и CUDA-архив не входят в JAR; публикация артефактов выполнена на
  Hugging Face `ArmchFlow/ChatVoice`.

- RUAccent (`ruaccent/accentuator`, HF turbo3.1 ONNX models/dictionaries) — MIT (optional accent package).
- ONNX Runtime 1.24.4 (CPU DLL from PyPI wheel) — MIT (optional accent package); notice/third-party texts are included in the package `LICENSES/`.
- Lightweight audio decoders in the mod JAR: JLayer 1.0.1.4, MP3SPI 1.9.5.4, JOrbis 0.0.17.4 (soundlibs), Tritonus Share 0.3.7.4, jFLAC codec 1.5.2 — LGPL (GNU Library GPL, see `THIRD_PARTY_NOTICES.md`); Concentus 1.0.2 — BSD-3-Clause (Opus/Xiph). FFmpeg is not bundled or used.
