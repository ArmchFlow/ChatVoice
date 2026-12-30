[Русский](README.md) | **English**

<p align="center"><img src="icon.png" width="128" height="128" alt="ChatVoice icon"></p>

# ChatVoice

**Give every player a voice of their own.** ChatVoice is a client-side Fabric mod for Minecraft
26.3 that reads chat aloud with a local Qwen3-TTS model. Create custom voices from short
recordings, assign different voices and volumes to players, and keep chat text and recordings
on your PC.

`Minecraft 26.3` · `Fabric` · `Windows x64` · `Java 25` · `MIT (code)`

## Features

- **A different voice for every player.** Assign a voice, mute/unmute and set volume 0–200%
  per player. Profiles are stored by UUID and separately for every server or single-player
  world.
- **Voice Studio.** Build custom voices from WAV, AIFF, MP3, OGG Vorbis/Opus and FLAC (local
  conversion, no FFmpeg), validate the recording, optionally transcribe it with whisper.cpp
  ASR, preview, rename, delete, and export/import voices as ZIP packs.
- **Nine built-in voices.** Serena, Vivian, Uncle Fu, Ryan, Aiden, Ono Anna, Sohee, Eric and
  Dylan are ready-to-use ICL profiles that you can keep or replace with your own.
- **One loaded model context.** Changing voice does not reload the model: the Host swaps the
  voice reference (speaker embedding + RVQ codes + text) and keeps running.
- **Local and private.** Synthesis runs in a separate `chatvoice-tts-host` process (C++17/ggml)
  with no Python at runtime; Minecraft talks to it over Windows Named Pipes. No cloud TTS API,
  no subscription, no local web server.
- **Smart chat handling.** Universal server-format parser (ranks, channels, prefixes,
  separators, UUID fallback), length and blocked-word filters, optional self-chat playback,
  bounded FIFO queue, stop/cancel and a dedicated `chatvoice-chat-debug.log`.
- **Reliable speech.** Buffered synthesis with an early-EOS guard (duration checks and
  alternate-seed retries), +0.5 s silence padding for references, terminal punctuation for the
  model and a voice-aware warmup.
- **Complete interface.** 11 screens in a dark design system, RU/EN localization, an in-game
  file/folder picker without Swing/AWT, first-run wizard, model manager with SHA-256 and
  resumable downloads, and local diagnostics ZIP export.
- **Audio without heavy dependencies.** WAV/AIFF via Java Sound, MP3 via JLayer/MP3SPI, OGG
  Vorbis via JOrbis, FLAC via jFLAC, OGG Opus via Concentus. FFmpeg is not bundled.
- **Flexible backend.** CPU, CUDA and Vulkan; CPU/Vulkan runtimes, the IPC DLL and VC++ runtime
  DLLs are embedded in the JAR. CUDA is optional for NVIDIA GTX 10xx–RTX 40xx; RTX 50xx, AMD and
  Intel use Vulkan/CPU. GPU synthesis needs at least 6 GB total VRAM; 4 GB cards use CPU only.

## Screenshots

| Overview | Players |
|---|---|
| ![ChatVoice overview](docs/screenshots/showcase/overview.png) | ![Players](docs/screenshots/showcase/players.png) |

| Voices | Voice Studio |
|---|---|
| ![Voice library](docs/screenshots/showcase/voices.png) | ![Voice Studio](docs/screenshots/showcase/studio.png) |

| Engine | Setup wizard |
|---|---|
| ![Engine](docs/screenshots/showcase/engine.png) | ![Setup wizard](docs/screenshots/showcase/setup-wizard.png) |

## Quick start

1. Install **Minecraft 26.3**, **Fabric Loader ≥ 0.20.1**, **Fabric API 0.170.0+26.3** and
   **Java 25**.
2. Download `chatvoice-fabric-26.3-0.1.0.jar` from
   [GitHub Releases](https://github.com/ArmchFlow/ChatVoice/releases/latest) and place it in
   `mods/`.
3. Launch the game. The first-run wizard helps choose the data folder, download or adopt the
   Qwen model and configure the engine.
4. Press `J` to open ChatVoice. A small pixel-icon button is also added to the bottom row of
   small buttons on the title screen and pause menu; there is no ChatVoice button in Options.

Models and optional packages are published on
[Hugging Face](https://huggingface.co/ArmchFlow/ChatVoice). The Qwen model (~2.37 GB, Q8_0) is
not bundled in the JAR; URLs and SHA-256 hashes live in `model_manifest.json`. See
[`documentation/INSTALLATION.md`](documentation/INSTALLATION.md).

### Requirements

| Component | Requirement |
|---|---|
| OS | Windows 10/11 x64 (Linux/macOS/ARM64 are not supported yet) |
| Minecraft | 26.3, Fabric Loader ≥ 0.20.1, Fabric API 0.170.0+26.3 |
| Java | 25 |
| RAM | 16 GB recommended; 8 GB is borderline (CPU mode uses ~6 GB) |
| GPU | ≥ 6 GB total VRAM for GPU synthesis; 8 GB+ recommended; 4 GB cards are CPU-only |
| Disk | 6–8 GB free for model, runtimes, downloads and temp files |
| Backend | CPU, Vulkan 1.2+ (16-bit storage), CUDA 12.4 for NVIDIA GTX 10xx–RTX 40xx |

Visual C++ Redistributable is not required: the DLLs are bundled in the runtime packages and
JAR. On 6 GB GPUs, `auto` also requires at least 4 GiB free VRAM; an explicit 6 GB+ GPU choice
is allowed with a warning; on OOM the session falls back to CPU.

## How it works

```mermaid
flowchart LR
    MC[Minecraft client<br/>Fabric 26.3, Java 25] --> CI[ChatInterceptor]
    CI --> P[ServerChatParser +<br/>PlayerProfileService]
    P --> SC[SpeechController<br/>bounded FIFO queue]
    SC --> HC[HostClient<br/>Java 8 + JNI]
    HC <-->|control + audio<br/>Windows Named Pipes| H[chatvoice-tts-host.exe<br/>C++17, separate process]
    H --> Q[qwentts.cpp + ggml<br/>Qwen3-TTS 1.7B + RU-Stress Q8_0]
    Q -->|Float32 PCM 24 kHz mono| HC
    HC --> AS[ChatVoiceAudioStream<br/>S16LE + gain 0..200% + limiter]
    AS --> SE[Minecraft SoundEngine<br/>SoundSource.VOICE]
```

### Components

- **`common-core` (Java 8, no Minecraft):** JSON, IPC protocol, server/player profiles,
  `ModelManifest`, `ResumableDownload` (Range, pause, SHA-256), voice/profile ZIP bundles,
  `ChatTextFilter`, portable storage.
- **`native/ipc-client`:** `chatvoice-ipc.dll` (JNI, overlapped I/O) plus
  `HostClient`/`HostProcessManager`.
- **`native/tts-host`:** C++17 host. One `qwen_context` lives for the whole process; the engine
  thread serializes init, warmup, `SYNTHESIZE`, `EXTRACT_VOICE` and `VALIDATE_AUDIO`; queues are
  bounded and audio/control use separate pipes.
- **`native/third_party/qwentts.cpp`:** pinned upstream `qwentts.cpp` (MIT) + `ggml` (MIT);
  upstream files are not modified and are wired in through a CMake hook.
- **`minecraft-adapters/fabric-26.3`:** client adapter, chat hook, queue, audio stream and
  `SoundBufferLibrary` Mixin, 11 UI screens, localization, model manager, wizard and diagnostics.
- **`docs/screenshots`, `resources`:** UI samples, built-in voices, icons, manifest and
  bootstrap runtime archives.

### Speech and voices

- Model: **Qwen3-TTS-12Hz-1.7B-Base + RU-Stress-CF** (β=0.35 merge), Q8_0 GGUF:
  `talker-q8_0.gguf` (~2.08 GB) and `tokenizer-q8_0.gguf` (~291 MB), 24 kHz mono, 10 languages.
- A voice is an ICL profile: `ref.spk` (speaker embedding), `ref.rvq` (reference RVQ codes) and
  `ref.text`. The 9 built-in profiles use official Qwen3-TTS CustomVoice speakers (Apache-2.0)
  with +0.5 s silence padding; custom voices are built through `EXTRACT_VOICE`.
- Changing voice does not reload the model. Chat phrases use buffered synthesis
  (`buffer=true`): the early-EOS guard checks duration and retries with alternate seeds when
  early EOS is suspected; `prepare_model_text` adds terminal punctuation.
- Warmup runs after the default voice is registered on `MODEL_READY`
  (`--warmup-wait-voice-ms 8000`) and uses the same buffered-ICL path as chat.

### Chat and sound

- `ChatInterceptor` listens to `ClientReceiveMessageEvents.CHAT` and `GAME`/overlay, normalizes
  formatting and parses nick/channel/message (`ServerChatParser`). Own chat can be spoken with
  `speakSelf`; length limits and blocked words are filtered.
- `SpeechController` keeps a bounded FIFO queue (1 active + up to 25 waiting, default 10),
  supports stop/cancel, device switching and OOM fallback.
- `HostClient` receives Float32 PCM 24 kHz mono. `ChatVoiceAudioStream` converts it to S16LE
  and applies gain 0–200% plus a limiter. `ChatVoiceSoundInstance` plays it through Minecraft's
  `SoundEngine` as `SoundSource.VOICE`; a Mixin serves the stream through
  `ChatVoiceStreamRegistry` without a real `.ogg` file.
- When Minecraft's master volume is zero, playback is not started and the phrase is dropped
  cleanly.

### IPC and security

- Control pipe: JSON messages with `u32 LE` length; audio pipe: 32-byte `CVA1` header
  (requestId, sequence, sampleRate, nSamples, EOS) + Float32 PCM.
- Pipes are created with a DACL for the current user, `PIPE_REJECT_REMOTE_CLIENTS`,
  `FILE_FLAG_FIRST_PIPE_INSTANCE` and overlapped I/O. `HELLO` validates a random session token
  with constant-time comparison.
- Heartbeat every 2 s; 5/15 s timeouts; audio queue capped at 8 MB / 4096 frames and control
  queue at 4096 messages. Overflow returns `BACKPRESSURE` instead of growing memory.
- No local web server or remote inference API. The only network activity is HTTPS download of
  models/packages from Hugging Face according to `model_manifest.json`.

### Storage

- `%LOCALAPPDATA%\ChatVoice\storage.json` — shared bootstrap (`dataDir`, optional `modelsDir`)
  for all Minecraft instances and versions.
- Default `dataDir=%LOCALAPPDATA%\ChatVoice\data`: `engine/runtime/{cpu,vulkan,cuda}`,
  `chatvoice-ipc.dll`, `models/`, `asr/`, `accent/ruaccent/`, `logs/`, `downloads/`, `staging/`,
  `exports/`, `voices/custom/`, `profiles/servers/`.
- Per instance: `config/chatvoice/settings.json` (portable settings, no absolute paths),
  `config/chatvoice/servers/` (profiles), `config/chatvoice/voices/` (custom voices).
- Qwen files can be adopted in-place by SHA-256 without copying.

### GPU policy

- `auto`: CUDA for supported NVIDIA (GTX 10xx–RTX 40xx) when `nvcuda.dll` and the runtime are
  available; otherwise a Vulkan GPU with total ≥ 6 GB and free ≥ 4 GiB; otherwise CPU.
- GPUs with total VRAM < 6 GB are blocked from GPU synthesis in both Java and the native probe.
  RTX 50xx, AMD and Intel use Vulkan (when Vulkan 1.2 + 16-bit storage is available) or CPU.
- Device selection and warnings are shown in Engine and the wizard; an OOM failure switches the
  session to CPU with a notification.

## Voice Studio and voices

1. Open **Voice Studio** and choose an audio file (WAV/AIFF/MP3/OGG Vorbis/Opus/FLAC).
2. The file is locally converted to 24 kHz mono PCM16 WAV; files longer than 30 s are hard-trimmed
   to 30 s with a warning (10–30 s of clean voice is recommended).
3. Validate quality: silence, clipping, loudness, DC offset and active speech. If whisper.cpp
   ASR is installed it can suggest a transcript; manual input is always available.
4. The Host extracts `ref.spk`/`ref.rvq`; the voice is saved and registered in the running Host
   without a restart, immediately available in Voices, Players and as the default.
5. Export/import a single voice as a ZIP pack, or export/import a server profile ZIP with
   conflict preview and path-traversal protection.

Built-in voice attribution: [`documentation/BUILTIN_VOICES.md`](documentation/BUILTIN_VOICES.md),
[`VOICE_ATTRIBUTION.md`](VOICE_ATTRIBUTION.md).

## Build from source

Requirements: Windows 10/11 x64, JDK 25 (Fabric Gradle), JDK 8 (common-core/IPC), MSVC Build
Tools, CMake/Ninja; CUDA Toolkit 12.4 and Vulkan SDK for GPU builds. Paths are not hardcoded:
set `JAVA_HOME`/`JAVA8_HOME`, `VCVARS`, `CUDA_PATH`/`NVCC`, `VULKAN_SDK`.

```bat
:: common-core + IPC tests (JDK 8)
common-core\scripts\test_core.bat

:: Host
native\tts-host\scripts\build_cuda.bat
native\tts-host\scripts\build_release_cpu.bat
native\tts-host\scripts\build_release_cuda.bat
native\tts-host\scripts\build_release_vulkan.bat

:: Runtime archives and manifest
python tools\release\build_runtime_packages.py --stage --install

:: Fabric 26.3 (JDK 25)
set JAVA_HOME=<path to JDK 25>
cd minecraft-adapters\fabric-26.3
gradlew.bat build --no-daemon
```

Gradle dependencies are cached; `--offline` can be added when the cache is available. The JAR
is written to `minecraft-adapters/fabric-26.3/build/libs/`. Models are not in the repository.

## Testing

Current local checks:

- `CoreSelfTest` — **67/67 PASS** (protocol, profiles, ZIP, downloader, chat parser, portable
  storage, WAV validator).
- `tests/ui_tour/check_lang.py` — **435 EN=RU keys, OK**.
- Audio harness — **7/7 formats** and **9/9 trim/edge checks** (WAV/AIFF/MP3/OGG Vorbis/FLAC/OGG
  Opus, >30 s trimming).
- `UiTour selftest` — **17/0 PASS**; `devicetest` — PASS (backend switch); in-world `pausetest`
  — PASS (PauseScreen button, opens ChatVoice, `isPauseScreen()==true`); `installtest` and
  `deletetest` — PASS.
- `gradlew build --no-daemon` — **BUILD SUCCESSFUL**.
- Historical Host reports (CPU smoke, CUDA full, Vulkan full, Phase 6, early-EOS) are kept
  locally under `tests/results/` (gitignored); `test_host_phase2.py` was updated for the current
  built-in voice sizes (`serena` 99 frames, `vivian` 121, `aiden` 100).

Full checklist and manual scenarios: [`documentation/TEST_PLAN.md`](documentation/TEST_PLAN.md).
These are project checks on test hardware, not a guarantee for every GPU or server setup.

## Limitations and roadmap

- **Windows 10/11 x64 + Minecraft 26.3 Fabric only**; Linux/macOS/ARM64, Forge/NeoForge and
  other Minecraft versions are not supported yet.
- GPU synthesis needs at least 6 GB total VRAM; 8 GB+ recommended. AMD/Intel Vulkan and RTX 50
  CUDA need wider hardware testing; CPU mode is much slower than real time.
- M4A/AAC/WMA are not supported — convert to WAV. FFmpeg is not bundled.
- RUAccent (automatic Russian stress marks) is an experimental optional package (~491 MB).
- In-game FPS/VRAM load tests, broader GPU/CPU testing and ports to other versions/loaders are
  still ahead.

## Documentation

- [`documentation/ARCHITECTURE.md`](documentation/ARCHITECTURE.md) — architecture and data flow
- [`documentation/FEATURES.md`](documentation/FEATURES.md) — detailed feature list
- [`documentation/INSTALLATION.md`](documentation/INSTALLATION.md) — installation and requirements
- [`documentation/TROUBLESHOOTING.md`](documentation/TROUBLESHOOTING.md) — troubleshooting
- [`documentation/TECHNICAL_SPEC.md`](documentation/TECHNICAL_SPEC.md) — technical specification
- [`documentation/TTS_ENGINE_SPEC.md`](documentation/TTS_ENGINE_SPEC.md) — host, model,
  early-EOS and measurements
- [`documentation/IPC_PROTOCOL.md`](documentation/IPC_PROTOCOL.md) — IPC protocol and events
- [`documentation/JAVA_IPC_CLIENT.md`](documentation/JAVA_IPC_CLIENT.md) — Java/JNI IPC client
- [`documentation/FABRIC_26_3.md`](documentation/FABRIC_26_3.md) — Fabric adapter, UI, build
- [`documentation/VOICE_STUDIO.md`](documentation/VOICE_STUDIO.md),
  [`documentation/BUILTIN_VOICES.md`](documentation/BUILTIN_VOICES.md) — voices and studio
- [`documentation/HARDWARE_COMPATIBILITY.md`](documentation/HARDWARE_COMPATIBILITY.md) — hardware
  compatibility and backend policy
- [`documentation/TEST_PLAN.md`](documentation/TEST_PLAN.md) — tests and manual checks
- [`documentation/RELEASE_PLAN.md`](documentation/RELEASE_PLAN.md) — release artifacts
- [`documentation/UX_MODEL_MANAGER.md`](documentation/UX_MODEL_MANAGER.md),
  [`documentation/VOICE_STUDIO_SPEC.md`](documentation/VOICE_STUDIO_SPEC.md),
  [`documentation/UI_REDESIGN.md`](documentation/UI_REDESIGN.md),
  [`documentation/UI_UX_SPEC.md`](documentation/UI_UX_SPEC.md) — UI/UX specifications
- [`documentation/MINECRAFT_VERSION_MATRIX.md`](documentation/MINECRAFT_VERSION_MATRIX.md),
  [`documentation/PORTING_PLAN.md`](documentation/PORTING_PLAN.md) — porting roadmap
- [`CHANGELOG.md`](CHANGELOG.md) — release notes

## Licenses and credits

- ChatVoice code — **MIT** ([`LICENSE`](LICENSE)).
- Third-party components (qwentts.cpp, ggml, whisper.cpp, JLayer/MP3SPI/JOrbis/Tritonus/jFLAC,
  Concentus, CUDA/VC++ runtimes, etc.) — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
- Qwen3-TTS models and voices — Apache-2.0; RU-Stress-CF LoRA — Apache-2.0; see
  [`MODEL_LICENSES.md`](MODEL_LICENSES.md), [`VOICE_ATTRIBUTION.md`](VOICE_ATTRIBUTION.md) and
  [`documentation/LICENSING.md`](documentation/LICENSING.md). Models are not stored in the
  repository and are downloaded separately.
- **Voice rights:** create and share voice profiles only from recordings you have the right and
  permission to use. Do not use a voice to impersonate or deceive others.
