"""One-time preparation of built-in CustomVoice speaker profiles (Phase 5).

Not a runtime component. Generates Russian reference recordings with the official
Qwen3-TTS-1.7B-CustomVoice model, validates audio, extracts ICL profiles via the
native Host (qt_extract_voice_ref on the shared Base+RU-Stress Q8 model), then
validates multilingual synthesis (all 10 model languages) with ASR metrics.

Usage (from repo root, Python 3.13 with torch/faster_qwen3_tts/faster_whisper):
  python tools/voice-prep/prepare_builtin_voices.py \
    --customvoice <Qwen3-TTS-1.7B-CustomVoice> \
    --host-exe native/tts-host/build/cuda/Release/chatvoice-tts-host.exe \
    --ipc-dll native/ipc-client/build/chatvoice-ipc.dll \
    --talker <modelsDir>/qwen3-tts-1.7b-ru-stress/talker-q8_0.gguf \
    --tokenizer <modelsDir>/qwen3-tts-1.7b-ru-stress/tokenizer-q8_0.gguf \
    --whisper <faster-whisper-medium>
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import struct
import sys
import time
import unicodedata
import wave
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "tests"))
from host_client import HostClient, audio_stats  # noqa: E402

SPEAKERS = [
    ("serena", "Serena", False),
    ("vivian", "Vivian", False),
    ("uncle_fu", "Uncle Fu", False),
    ("ryan", "Ryan", False),
    ("aiden", "Aiden", False),
    ("ono_anna", "Ono Anna", False),
    ("sohee", "Sohee", False),
    ("eric", "Eric", True),
    ("dylan", "Dylan", True),
]

REF_TEXT = (
    "Привет! Я очень рада тебя слышать. Сегодня хорошая погода, "
    "и мы можем спокойно поговорить о наших планах на вечер."
)

LANG_TESTS = [
    ("russian", "ru", "Привет! Сегодня отличный день для прогулки по лесу."),
    ("english", "en", "Hello everyone! Let's build a small house near the river today."),
    ("auto", None, "Привет guys! Давай quickly построим базу и пойдём в survival server."),
    ("german", "de", "Hallo zusammen! Das Wetter ist heute wirklich schön."),
    ("french", "fr", "Bonjour à tous! Aujourd'hui, nous allons construire une maison."),
    ("spanish", "es", "¡Hola a todos! Hoy vamos a explorar una cueva nueva."),
    ("italian", "it", "Ciao a tutti! Oggi costruiamo un piccolo villaggio."),
    ("portuguese", "pt", "Olá pessoal! Hoje vamos jogar juntos no servidor."),
    ("japanese", "ja", "こんにちは！今日は一緒に建築をしましょう。"),
    ("korean", "ko", "안녕하세요! 오늘은 함께 집을 지어요."),
    ("chinese", "zh", "大家好！我们今天一起建造一座小房子。"),
]


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def normalize_text(text: str) -> str:
    t = unicodedata.normalize("NFKC", text).lower()
    t = "".join(ch if (ch.isalnum() or ch.isspace()) else " " for ch in t)
    return re.sub(r"\s+", " ", t).strip()


def levenshtein(a: list[str], b: list[str]) -> int:
    if len(a) < len(b):
        a, b = b, a
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (0 if x == y else 1)))
        prev = cur
    return prev[-1]


def wer(ref: str, hyp: str) -> float:
    r = normalize_text(ref).split()
    h = normalize_text(hyp).split()
    if not r:
        return 0.0 if not h else 1.0
    return levenshtein(r, h) / len(r)


def float32_to_wav(path: Path, data: bytes, sample_rate: int = 24000) -> None:
    n = len(data) // 4
    floats = struct.unpack("<%df" % n, data[: n * 4])
    pcm = bytearray(n * 2)
    for i, f in enumerate(floats):
        if f != f or f in (float("inf"), float("-inf")):
            f = 0.0
        v = max(-1.0, min(1.0, f))
        s = max(-32768, min(32767, int(round(v * 32767.0))))
        pcm[i * 2] = s & 0xFF
        pcm[i * 2 + 1] = (s >> 8) & 0xFF
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sample_rate)
        w.writeframes(bytes(pcm))


def generate_reference(customvoice_path: str, speaker: str, out_wav: Path) -> dict:
    import numpy as np
    import soundfile as sf
    import torch
    from faster_qwen3_tts import FasterQwen3TTS

    model = FasterQwen3TTS.from_pretrained(
        customvoice_path, device="cuda", dtype=torch.bfloat16, attn_implementation="sdpa"
    )
    chunks = []
    sr = 24000
    t0 = time.time()
    for chunk, chunk_sr, _timing in model.generate_custom_voice_streaming(
        text=REF_TEXT, speaker=speaker, language="Russian", chunk_size=48
    ):
        if isinstance(chunk, torch.Tensor):
            a = chunk.detach().cpu().float().numpy().reshape(-1)
        else:
            a = np.asarray(chunk, dtype=np.float32).reshape(-1)
        chunks.append(a)
        sr = int(chunk_sr)
    audio = np.concatenate(chunks) if chunks else np.zeros(0, dtype=np.float32)
    out_wav.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(out_wav), audio, sr)
    del model
    torch.cuda.empty_cache()
    return {"sampleRate": sr, "samples": int(len(audio)), "durationSec": round(len(audio) / float(sr), 3),
            "generationSec": round(time.time() - t0, 2)}


def validate_wav(client: HostClient, wav: Path) -> dict:
    req_id = client.next_id()
    client.send_json({"v": 1, "type": "VALIDATE_AUDIO", "id": req_id, "audioPath": str(wav)})
    ev = client.wait_any(
        [lambda e: e.get("id") == req_id and e.get("type") in ("AUDIO_VALIDATION_RESULT", "ERROR")],
        timeout=60000.0,
    )
    return ev or {"type": "ERROR", "code": "TIMEOUT", "message": "validate timeout"}


def extract_profile(client: HostClient, speaker: str, wav: Path, ref_text: str) -> dict:
    req_id = client.next_id()
    client.send_json({"v": 1, "type": "EXTRACT_VOICE", "id": req_id, "voiceId": speaker,
                      "audioPath": str(wav), "refText": ref_text})
    ev = client.wait_any(
        [lambda e: e.get("id") == req_id and e.get("type") in
         ("EXTRACT_VOICE_COMPLETE", "EXTRACT_VOICE_FAILED", "ERROR")],
        timeout=180000.0,
    )
    return ev or {"type": "ERROR", "code": "TIMEOUT", "message": "extract timeout"}


def transcribe(asr, wav: Path, lang_code) -> str:
    # Feed PCM directly: PyAV (faster_whisper's file decoder) crashes with an
    # access violation in this environment, so the caller stubs the av module.
    import numpy as np

    with wave.open(str(wav), "rb") as w:
        n = w.getnframes()
        rate = w.getframerate()
        ch = w.getnchannels()
        sw = w.getsampwidth()
        raw = w.readframes(n)
    if sw == 2:
        a = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    else:
        raise ValueError(f"unsupported sample width {sw}")
    if ch > 1:
        a = a.reshape(-1, ch).mean(axis=1)
    if rate != 16000 and len(a) > 1:
        m = max(1, int(round(len(a) * 16000.0 / rate)))
        a = np.interp(np.linspace(0, len(a) - 1, m), np.arange(len(a)), a).astype(np.float32)
    segments, _info = asr.transcribe(a, language=lang_code, beam_size=1, vad_filter=False,
                                     condition_on_previous_text=False)
    return " ".join(seg.text.strip() for seg in segments).strip()


def main() -> int:
    # Torch on this dev machine bundles cuDNN 9 while the driver-level cuDNN
    # lookup fails with ERROR_MOD_NOT_FOUND for cudnnGetLibConfig; cuDNN 9.1
    # fail-fasts on conv. Model inference works with cuDNN disabled (native
    # CUDA kernels), only slightly slower. This only affects prep scripts.
    import torch

    torch.backends.cudnn.enabled = False
    ap = argparse.ArgumentParser()
    ap.add_argument("--customvoice", required=True)
    ap.add_argument("--host-exe", required=True)
    ap.add_argument("--ipc-dll", required=True)
    ap.add_argument("--talker", required=True)
    ap.add_argument("--tokenizer", required=True)
    ap.add_argument("--whisper", required=True)
    ap.add_argument("--staging", default=os.path.join(
        os.environ.get("LOCALAPPDATA", str(Path.home())), "ChatVoice", "data", "staging", "voices"))
    ap.add_argument("--out-root", default=str(REPO / "resources" / "default-voices"))
    ap.add_argument("--report", default=str(REPO / "tests" / "results" / "phase5_voices.json"))
    ap.add_argument("--device", default="cuda")
    ap.add_argument("--skip-generation", action="store_true")
    ap.add_argument("--id-prefix", default="",
                    help="Prefix for generated voice ids (e.g. fixed_); originals are not overwritten.")
    ap.add_argument("--display-suffix", default="",
                    help="Suffix appended to the generated display name (e.g. ' (fixed)').")
    ap.add_argument("--provenance-note", default="",
                    help="Optional suffix appended to voice.json provenance.")
    args = ap.parse_args()

    staging = Path(args.staging)
    ref_dir = staging / "ref"
    synth_dir = staging / "validation"
    out_root = Path(args.out_root)
    report_path = Path(args.report)
    ref_dir.mkdir(parents=True, exist_ok=True)
    synth_dir.mkdir(parents=True, exist_ok=True)
    report_path.parent.mkdir(parents=True, exist_ok=True)

    report = {"phase": 5, "started": time.strftime("%Y-%m-%dT%H:%M:%S"), "refText": REF_TEXT,
              "customvoice": args.customvoice, "speakers": {}, "ok": False}
    try:
        import importlib.machinery
        import types

        if "av" not in sys.modules:
            _av = types.ModuleType("av")
            _av.__spec__ = importlib.machinery.ModuleSpec("av", None)
            sys.modules["av"] = _av
        from faster_whisper import WhisperModel

        asr = WhisperModel(args.whisper, device="cuda", compute_type="float16")
    except Exception as exc:  # noqa: BLE001
        asr = None
        report["asrError"] = repr(exc)

    client = HostClient(args.host_exe, args.talker, args.tokenizer, device=args.device,
                        log_path=str(Path(args.staging) / "host_voice_prep.log"))
    rc = None
    try:
        client.start()
        client.wait_ready(300.0)
        log_path = client.log_path
        report["hostLog"] = str(log_path)
        for idx, (speaker, display, dialect) in enumerate(SPEAKERS):
            voice_id = f"{args.id_prefix}{speaker}"
            display_name = f"{display}{args.display_suffix}"
            print(f"[{idx + 1}/{len(SPEAKERS)}] {voice_id} ({speaker}): preparing reference...", flush=True)
            wav = ref_dir / f"{speaker}.wav"
            gen = None
            if args.skip_generation and wav.is_file() and wav.stat().st_size > 10000:
                gen = {"reused": str(wav)}
            else:
                try:
                    gen = generate_reference(args.customvoice, speaker, wav)
                except Exception as exc:  # noqa: BLE001
                    report["speakers"][voice_id] = {"ok": False, "error": f"generation: {exc!r}"}
                    print("  generation failed:", repr(exc), flush=True)
                    continue
            valid = validate_wav(client, wav)
            if valid.get("type") != "AUDIO_VALIDATION_RESULT" or not valid.get("ok"):
                report["speakers"][voice_id] = {"ok": False, "generation": gen, "validation": valid}
                print("  validation failed:", valid.get("code"), valid.get("issues"), flush=True)
                continue
            print(f"  validation ok: {valid.get('metrics', {}).get('durationSec')} s", flush=True)
            ext = extract_profile(client, voice_id, wav, REF_TEXT)
            if ext.get("type") != "EXTRACT_VOICE_COMPLETE":
                report["speakers"][voice_id] = {"ok": False, "generation": gen, "extract": ext}
                print("  extraction failed:", ext.get("code"), ext.get("message"), flush=True)
                continue
            spk = base64.b64decode(ext["spkBase64"])
            rvq = base64.b64decode(ext["rvqBase64"])
            frames = int(ext["frames"])
            out_dir = out_root / voice_id
            out_dir.mkdir(parents=True, exist_ok=True)
            (out_dir / "ref.spk").write_bytes(spk)
            (out_dir / "ref.rvq").write_bytes(rvq)
            (out_dir / "ref.txt").write_text(REF_TEXT, encoding="utf-8", newline="")
            reg = client.register_voice(voice_id, spk, rvq, REF_TEXT, display_name, frames)
            if reg.get("type") != "VOICE_REGISTERED":
                report["speakers"][voice_id] = {"ok": False, "register": reg}
                print("  register failed:", reg, flush=True)
                continue
            print(f"  extracted: {frames} frames, extract {ext.get('extractMs')} ms; validating 11 languages...",
                  flush=True)
            lang_results = {}
            for lang_name, lang_code, text in LANG_TESTS:
                try:
                    res = client.synthesize(text, voice=voice_id, lang=lang_name, seed=43, timeout=180000.0)
                    term = res.get("terminal") or {}
                    frames_a = res.get("frames") or []
                    stats = audio_stats(frames_a) if frames_a else {"eos_frames": 0, "total_samples": 0}
                    ok_synth = term.get("type") == "SYNTHESIS_COMPLETED" and stats.get("eos_frames") == 1 \
                        and stats.get("total_samples", 0) > 0
                    hyp = ""
                    w = None
                    if asr is not None and ok_synth:
                        wav_out = synth_dir / f"{voice_id}_{lang_name}.wav"
                        data = b"".join(f["data"] for f in frames_a if not f["eos"])
                        float32_to_wav(wav_out, data)
                        try:
                            hyp = transcribe(asr, wav_out, lang_code)
                            w = round(wer(text, hyp), 4)
                        except Exception as exc:  # noqa: BLE001
                            lang_results[lang_name] = {"ok": ok_synth, "asrError": repr(exc),
                                                       "audioSec": round(stats.get("total_samples", 0) / 24000.0, 2)}
                            continue
                    entry = {
                        "ok": bool(ok_synth and (w is None or w <= 0.5)),
                        "synthOk": bool(ok_synth),
                        "audioSec": round(stats.get("total_samples", 0) / 24000.0, 2),
                        "synthMs": term.get("synthMs"),
                        "ttfaMs": term.get("ttfaMs"),
                    }
                    if w is not None:
                        entry["wer"] = w
                        entry["ref"] = text
                        entry["asr"] = hyp
                    lang_results[lang_name] = entry
                except Exception as exc:  # noqa: BLE001
                    lang_results[lang_name] = {"ok": False, "error": repr(exc)}
                status = "ok" if lang_results[lang_name].get("ok") else "FAIL"
                print(f"    {lang_name:10s} {status} wer={lang_results[lang_name].get('wer')} "
                      f"audio={lang_results[lang_name].get('audioSec')}s", flush=True)
            primary_ok = all(lang_results.get(k, {}).get("ok", False) for k in ("russian", "english", "auto"))
            supported = [k for k, v in lang_results.items() if v.get("ok")]
            meta = {
                "id": voice_id,
                "display_name": display_name,
                "source_model": "Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice",
                "source_speaker": speaker,
                "dialect": dialect,
                "license": "Apache-2.0",
                "mode": "icl",
                "language": "ru",
                "ref_text": REF_TEXT,
                "t_frames": frames,
                "supported_languages": supported,
                "tested_languages": [x[0] for x in LANG_TESTS],
                "files": {
                    "spk": {"path": "ref.spk", "bytes": len(spk), "sha256": sha256_bytes(spk)},
                    "rvq": {"path": "ref.rvq", "bytes": len(rvq), "sha256": sha256_bytes(rvq)},
                    "txt": {"path": "ref.txt", "bytes": len(REF_TEXT.encode("utf-8")),
                            "sha256": sha256_bytes(REF_TEXT.encode("utf-8"))},
                },
                "format": {"spk": "raw little-endian float32[2048]",
                           "rvq": "flat codes packed at 11 bits LSB-first, [K=16, T] row-major"},
                "provenance": (
                    "Reference audio generated from the official Qwen3-TTS-1.7B-CustomVoice speaker "
                    f"'{speaker}' with a Russian prompt; profile extracted with qt_extract_voice_ref on the "
                    "Base+RU-Stress Q8_0 model via chatvoice-tts-host." + args.provenance_note
                ),
            }
            (out_dir / "voice.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n",
                                                encoding="utf-8")
            report["speakers"][voice_id] = {
                "ok": bool(primary_ok),
                "displayName": display_name,
                "dialect": dialect,
                "generation": gen,
                "validation": {"metrics": valid.get("metrics"), "issues": valid.get("issues")},
                "extractMs": ext.get("extractMs"),
                "frames": frames,
                "spkBytes": len(spk),
                "rvqBytes": len(rvq),
                "languages": lang_results,
                "supportedLanguages": supported,
                "profileDir": str(out_dir),
            }
            report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        report["ok"] = all(v.get("ok") for v in report["speakers"].values()) and len(report["speakers"]) == len(SPEAKERS)
    except Exception as exc:  # noqa: BLE001
        import traceback
        report["error"] = traceback.format_exc()
        print("FATAL:", exc, flush=True)
    finally:
        try:
            rc = client.shutdown()
        except Exception:
            pass
        report["finished"] = time.strftime("%Y-%m-%dT%H:%M:%S")
        report["hostExitCode"] = rc
        report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("PHASE5_VOICES_OK=%s report=%s" % (str(report.get("ok")).lower(), report_path), flush=True)
    return 0 if report.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
