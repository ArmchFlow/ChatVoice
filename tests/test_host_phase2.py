"""Phase 2 native host test suite (no Minecraft, no GPU required except perf timing).

Profiles:
  smoke: fast subset for CPU backend (model load + basic synthesis/validation/extraction/cancel).
  full : complete Phase 2 acceptance run (CUDA/Vulkan recommended; long prompts are slow on CPU).

Results are written to tests/results/phase2_<device>_<profile>.json with real
measured values. Exit code 0 only if all checks pass.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import math
import os
import struct
import subprocess
import sys
import tempfile
import time
import wave
from pathlib import Path
from typing import Any

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
sys.path.insert(0, str(HERE))
from host_client import HostClient, audio_stats  # noqa: E402

DEFAULT_EXE = REPO / "native" / "tts-host" / "build" / "cuda" / "Release" / "chatvoice-tts-host.exe"
LOCAL_DATA = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "ChatVoice" / "data"
DEFAULT_MODEL_DIR = Path(os.environ.get(
    "CHATVOICE_MODEL_DIR", str(LOCAL_DATA / "models" / "qwen3-tts-1.7b-ru-stress")))
DEFAULT_VOICES_ROOT = Path(os.environ.get(
    "CHATVOICE_VOICES_DIR", str(REPO / "resources" / "default-voices")))
DEFAULT_REF_WAV = Path(os.environ.get("CHATVOICE_REF_WAV", str(HERE / "fixtures" / "ref.wav")))
FIXTURES = HERE / "fixtures"


def write_wav(path: Path, seconds: float, sr: int = 24000, amp: float = 0.2, freq: float = 440.0,
              channels: int = 1) -> None:
    n = int(seconds * sr)
    data = bytearray()
    for i in range(n):
        v = amp * math.sin(2.0 * math.pi * freq * i / sr)
        if v > 1.0:
            v = 1.0
        elif v < -1.0:
            v = -1.0
        s = int(round(v * 32767.0 if v >= 0 else v * 32768.0))
        s = max(-32768, min(32767, s))
        sample = struct.pack("<h", s)
        for _ in range(channels):
            data += sample
    with wave.open(str(path), "wb") as w:
        w.setnchannels(channels)
        w.setsampwidth(2)
        w.setframerate(sr)
        w.writeframes(bytes(data))


def write_wav_8bit(path: Path, seconds: float, sr: int = 24000) -> None:
    n = int(seconds * sr)
    data = bytearray(128 + int(40 * math.sin(2 * math.pi * 440 * i / sr)) for i in range(n))
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(1)
        w.setframerate(sr)
        w.writeframes(bytes(data))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--exe", default=str(DEFAULT_EXE))
    ap.add_argument("--device", default="cuda")
    ap.add_argument("--profile", choices=("smoke", "full"), default="full")
    ap.add_argument("--talker", default=str(DEFAULT_MODEL_DIR / "talker-q8_0.gguf"))
    ap.add_argument("--tokenizer", default=str(DEFAULT_MODEL_DIR / "tokenizer-q8_0.gguf"))
    ap.add_argument("--voices-root", default=str(DEFAULT_VOICES_ROOT))
    ap.add_argument("--ref-wav", default=str(DEFAULT_REF_WAV))
    ap.add_argument("--timeout-scale", type=float, default=1.0)
    args = ap.parse_args()

    exe = Path(args.exe)
    voices_root = Path(args.voices_root)
    fixtures = {name: (FIXTURES / name).read_text(encoding="utf-8").strip()
                for name in ("natural_ru.txt", "mixed_ru_en_plain.txt", "long_conversational_plain.txt")}
    scale = max(0.25, args.timeout_scale)
    full = args.profile == "full"

    result: dict[str, Any] = {
        "phase": 2,
        "profile": args.profile,
        "device": args.device,
        "exe": str(exe),
        "started": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "checks": [],
        "measurements": {},
        "failures": [],
    }
    checks: list[dict[str, Any]] = result["checks"]
    measurements: dict[str, Any] = result["measurements"]
    failures: list[str] = result["failures"]

    def rec(name: str, ok: bool, detail: Any = None) -> bool:
        ok = bool(ok)
        entry = {"name": name, "ok": ok}
        if detail is not None:
            entry["detail"] = detail
        checks.append(entry)
        if not ok:
            failures.append(name)
        tail = "" if detail is None else " :: " + json.dumps(detail, ensure_ascii=True, default=str)[:500]
        print(("PASS " if ok else "FAIL ") + name + tail, flush=True)
        return ok

    tmpdir = Path(tempfile.mkdtemp(prefix="chatvoice_phase2_"))
    log_path = HERE / "logs" / f"phase2_{args.device}_{args.profile}.log"
    log_path.parent.mkdir(parents=True, exist_ok=True)
    client: HostClient | None = None

    def synth_result(client_: HostClient, req_id: int, t_submit: float, timeout: float,
                     wait_audio: bool = True) -> dict[str, Any]:
        accepted = client_.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") == "SYNTHESIS_ACCEPTED",
                lambda e: e.get("id") == req_id and e.get("type") == "ERROR",
            ],
            timeout=10.0,
        )
        if accepted is None:
            return {"id": req_id, "accepted": None, "terminal": None, "events": client_.events_for(req_id), "frames": []}
        if accepted.get("type") == "ERROR":
            return {"id": req_id, "accepted": accepted, "terminal": None, "events": client_.events_for(req_id), "frames": []}
        terminal = client_.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") in
                ("SYNTHESIS_COMPLETED", "SYNTHESIS_FAILED", "SYNTHESIS_CANCELLED", "ERROR"),
            ],
            timeout=timeout,
        )
        if wait_audio and terminal is not None and terminal.get("type") == "SYNTHESIS_COMPLETED":
            client_.wait_audio_done(req_id, timeout=10.0)
        return {
            "id": req_id,
            "accepted": accepted,
            "terminal": terminal,
            "events": client_.events_for(req_id),
            "frames": client_.frames_for(req_id),
            "wall_sec": time.time() - t_submit,
        }

    def begin_synth(client_: HostClient, text: str, voice: str | None = None, lang: str = "russian",
                    seed: int | None = None, buffer: bool | None = None) -> tuple[int, float]:
        req_id = client_.next_id()
        obj: dict[str, Any] = {"v": 1, "type": "SYNTHESIZE", "id": req_id, "text": text, "lang": lang}
        if voice is not None:
            obj["voice"] = voice
        if seed is not None:
            obj["seed"] = seed
        if buffer is not None:
            obj["buffer"] = buffer
        t0 = time.time()
        client_.send_json(obj)
        return req_id, t0

    def summarize_synth(client_: HostClient, name: str, req_id: int, t0: float, res: dict[str, Any],
                        timeout: float, expect_completed: bool = True) -> dict[str, Any]:
        term = res.get("terminal")
        frames = res.get("frames", [])
        stats = audio_stats(frames) if frames else {
            "data_frames": 0, "eos_frames": 0, "sequence_contiguous": True, "total_samples": 0,
            "audio_sec": 0.0, "sample_rates": [], "channels": [], "formats": [], "peak": 0.0, "sha256": "",
        }
        data_frames = [f for f in frames if not f["eos"]]
        first_recv = min((f.get("_recv", 0) for f in data_frames), default=None)
        elapsed = time.time() - t0
        info = {
            "id": req_id,
            "terminal": term,
            "accepted": res.get("accepted"),
            "eventTypes": [e.get("type") for e in res.get("events", [])],
            "wallSec": round(elapsed, 3),
            "stats": {k: v for k, v in stats.items() if k != "sha256"},
            "sha256": stats.get("sha256", ""),
            "clientTtfaMs": round((first_recv - t0) * 1000.0, 1) if first_recv else None,
        }
        measurements[name] = info
        if not expect_completed:
            return info
        ok_term = term is not None and term.get("type") == "SYNTHESIS_COMPLETED"
        ok_audio = (
            stats["eos_frames"] == 1
            and stats["sequence_contiguous"]
            and stats["total_samples"] > 0
            and stats["sample_rates"] == [24000]
            and stats["channels"] == [1]
            and stats["formats"] == [1]
        )
        rec(name + ".completed", ok_term, {"terminal": term, "wallSec": info["wallSec"]})
        rec(name + ".audio_valid", ok_term and ok_audio, info["stats"])
        return info

    def validate_audio(client_: HostClient, path: Path, timeout: float = 40.0) -> dict[str, Any]:
        return client_.request({"type": "VALIDATE_AUDIO", "audioPath": str(path)}, "AUDIO_VALIDATION_RESULT",
                               timeout=timeout * scale)

    def extract_voice(client_: HostClient, voice_id: str, path: Path, ref_text: str,
                      timeout: float = 180.0) -> dict[str, Any]:
        req_id = client_.next_id()
        t0 = time.time()
        client_.send_json({"v": 1, "type": "EXTRACT_VOICE", "id": req_id, "voiceId": voice_id,
                           "audioPath": str(path), "refText": ref_text})
        ev = client_.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") in ("EXTRACT_VOICE_COMPLETE", "EXTRACT_VOICE_FAILED", "ERROR"),
            ],
            timeout=timeout * scale,
        )
        return {"id": req_id, "event": ev, "wallSec": time.time() - t0, "events": client_.events_for(req_id)}

    try:
        # ---------------- 1. Probe CLI ----------------
        try:
            p = subprocess.run([str(exe), "--probe", "--device", args.device], cwd=str(exe.parent),
                               capture_output=True, text=True, timeout=90, encoding="utf-8", errors="replace")
            probe = json.loads(p.stdout.strip().splitlines()[-1]) if p.stdout.strip() else None
        except Exception as exc:  # noqa: BLE001
            probe = None
            rec("probe.parse", False, repr(exc))
        if probe is not None:
            fam_ok = True
            sel = probe.get("selected") or ""
            if args.device == "cuda":
                fam_ok = sel.startswith("CUDA")
            elif args.device == "vulkan":
                fam_ok = sel.startswith("Vulkan")
            elif args.device == "cpu":
                fam_ok = sel == "CPU"
            measurements["probe"] = {"selected": sel, "devices": probe.get("devices")}
            rec("probe.ok", probe.get("ok") is True and fam_ok and p.returncode == 0,
                {"selected": sel, "exit": p.returncode, "devices": [d.get("name") for d in probe.get("devices", [])]})

        # ---------------- 2. Start host + model load/warmup ----------------
        client = HostClient(exe, args.talker, args.tokenizer, device=args.device, log_path=log_path)
        t_start = time.time()
        client.start()
        ready = client.wait_ready(timeout=300.0 * scale)
        startup = time.time() - t_start
        ev_types_start = [e.get("type") for e in client.events]
        measurements["startup"] = {"readySec": round(startup, 3), "warmup": ready, "eventTypes": ev_types_start}
        rec("startup.ready", ready.get("type") == "WARMUP_COMPLETE",
            {"readySec": round(startup, 3), "warmup": ready})
        rec("startup.lifecycle_events",
            all(t in ev_types_start for t in ("HOST_READY", "ENGINE_INITIALIZING", "MODEL_LOADING", "MODEL_READY",
                                               "WARMUP_STARTED", "WARMUP_COMPLETE")),
            ev_types_start)

        # ---------------- 3. Voice registration ----------------
        serena_dir = voices_root / "serena"
        serena_spk = (serena_dir / "ref.spk").read_bytes()
        serena_rvq = (serena_dir / "ref.rvq").read_bytes()
        serena_txt = (serena_dir / "ref.txt").read_text(encoding="utf-8")

        reg_serena = client.register_voice_dir("serena", serena_dir, "Serena")
        rec("voice.register_serena", reg_serena.get("type") == "VOICE_REGISTERED" and reg_serena.get("frames") == 99
            and reg_serena.get("numCodebooks") == 16 and reg_serena.get("becameDefault") is True, reg_serena)

        reg_voices: dict[str, Any] = {"serena": reg_serena}
        for vid, expected_frames in (("vivian", 121), ("aiden", 100)):
            d = voices_root / vid
            if d.exists():
                r = client.register_voice_dir(vid, d, vid)
                reg_voices[vid] = r
                rec(f"voice.register_{vid}", r.get("type") == "VOICE_REGISTERED" and r.get("frames") == expected_frames, r)
            else:
                rec(f"voice.register_{vid}", False, "voice directory missing")

        # invalid voice payloads
        invalid_cases = [
            ("invalid_voice_id", client.register_voice("bad id!", serena_spk, serena_rvq, serena_txt), "INVALID_VOICE_ID"),
            ("invalid_spk", client.register_voice("badspk", b"123", serena_rvq, serena_txt), "INVALID_SPK"),
            ("invalid_rvq", client.register_voice("badrvq", serena_spk, b"abc", serena_txt), "INVALID_RVQ"),
            ("empty_transcript", client.register_voice("emptytr", serena_spk, serena_rvq, ""), "INVALID_TRANSCRIPT"),
        ]
        for name, ev, code in invalid_cases:
            rec("voice." + name, ev.get("type") == "ERROR" and ev.get("code") == code, ev)

        vlist = client.request({"type": "VOICE_LIST"}, "VOICE_LIST_RESULT")
        rec("voice.list", vlist.get("defaultVoice") == "serena" and len(vlist.get("voices", [])) >= 3,
            {"defaultVoice": vlist.get("defaultVoice"), "voices": [v.get("voiceId") for v in vlist.get("voices", [])]})
        vset = client.request({"type": "SET_VOICE", "voice": "serena"}, "VOICE_SET_RESULT")
        rec("voice.set_default", vset.get("defaultVoice") == "serena", vset)

        # temp voice unregister
        rereg = client.register_voice("tempvoice", serena_spk, serena_rvq, serena_txt, "Temp")
        unreg = client.request({"type": "VOICE_UNREGISTER", "voice": "tempvoice"}, "VOICE_UNREGISTERED")
        rec("voice.unregister_temp", rereg.get("type") == "VOICE_REGISTERED" and unreg.get("wasDefault") is False, unreg)

        status = client.request({"type": "GET_ENGINE_STATUS"}, "ENGINE_STATUS_RESULT")
        rec("status.ready", status.get("state") == "READY" and status.get("modelType") == "base"
            and status.get("codebooks") == 16 and status.get("backendIsCpu") == (args.device == "cpu"), status)
        binfo = client.request({"type": "GET_BACKEND_INFO"}, "BACKEND_INFO_RESULT")
        rec("backend.info", binfo.get("qwenAbi") == 6 and binfo.get("buildBackend") == args.device, binfo)
        pong = client.request({"type": "PING"}, "PONG")
        rec("ping", pong.get("type") == "PONG", pong)

        # ---------------- 4. Short Russian synthesis (serena) ----------------
        rid_s, ts = begin_synth(client, fixtures["natural_ru.txt"], "serena", "russian", seed=43)
        res_s = synth_result(client, rid_s, ts, timeout=180.0 * scale)
        info_s = summarize_synth(client, "synth.natural.serena", rid_s, ts, res_s, 180.0)
        rec("synth.natural.serena.events_order",
            info_s["eventTypes"][:1] == ["SYNTHESIS_ACCEPTED"] and "SYNTHESIS_STARTED" in info_s["eventTypes"]
            and "AUDIO_STREAM_STARTED" in info_s["eventTypes"] and info_s["eventTypes"][-1] == "SYNTHESIS_COMPLETED",
            info_s["eventTypes"])
        term_s = res_s.get("terminal") or {}
        expect_buffered = (args.device == "cpu")
        rec("synth.natural.serena.mode", term_s.get("buffered") == expect_buffered,
            {"buffered": term_s.get("buffered"), "expected": expect_buffered})
        sha_serena = info_s["sha256"]
        rec("synth.natural.serena.metrics",
            (term_s.get("synthMs") or 0) > 0 and (term_s.get("audioSec") or 0) > 0.5,
            {k: term_s.get(k) for k in ("synthMs", "ttfaMs", "audioSec", "samples", "seed", "attempts", "buffered")})

        # ---------------- 5. Voice switch without reload (vivian) ----------------
        rid_w, tw = begin_synth(client, fixtures["natural_ru.txt"], "vivian", "russian", seed=43)
        res_w = synth_result(client, rid_w, tw, timeout=180.0 * scale)
        info_w = summarize_synth(client, "synth.natural.vivian", rid_w, tw, res_w, 180.0)
        term_w = res_w.get("terminal") or {}
        rec("voice.switch.no_reload",
            term_w.get("voiceId") == "vivian" and info_w["sha256"] != sha_serena
            and sum(1 for e in client.events if e.get("type") == "MODEL_READY") == 1,
            {"voiceId": term_w.get("voiceId"), "modelsLoaded": sum(1 for e in client.events if e.get("type") == "MODEL_READY")})
        rec("voice.switch.audio_differs", info_w["sha256"] != sha_serena and info_w["stats"]["total_samples"] > 0,
            {"serena": sha_serena[:16], "vivian": info_w["sha256"][:16]})

        # default voice via SET_VOICE and synthesis without explicit voice
        client.request({"type": "SET_VOICE", "voice": "vivian"}, "VOICE_SET_RESULT")
        rid_d, td = begin_synth(client, fixtures["natural_ru.txt"], None, "russian", seed=43)
        res_d = synth_result(client, rid_d, td, timeout=180.0 * scale)
        info_d = summarize_synth(client, "synth.natural.default_voice", rid_d, td, res_d, 180.0)
        rec("voice.default_used", (res_d.get("accepted") or {}).get("voiceId") == "vivian",
            {"acceptedVoice": (res_d.get("accepted") or {}).get("voiceId")})
        client.request({"type": "SET_VOICE", "voice": "serena"}, "VOICE_SET_RESULT")

        # ---------------- 6. Mixed ru-en single request ----------------
        rid_m, tm = begin_synth(client, fixtures["mixed_ru_en_plain.txt"], "serena", "russian", seed=43)
        res_m = synth_result(client, rid_m, tm, timeout=180.0 * scale)
        info_m = summarize_synth(client, "synth.mixed_ru_en.russian", rid_m, tm, res_m, 180.0)
        rec("synth.mixed.single_request",
            len([e for e in res_m["events"] if e.get("type") == "SYNTHESIS_ACCEPTED"]) == 1
            and (res_m.get("terminal") or {}).get("words") == 23,
            {"events": info_m["eventTypes"], "words": (res_m.get("terminal") or {}).get("words")})
        rid_ma, tma = begin_synth(client, fixtures["mixed_ru_en_plain.txt"], "serena", "auto", seed=43)
        res_ma = synth_result(client, rid_ma, tma, timeout=180.0 * scale)
        summarize_synth(client, "synth.mixed_ru_en.auto", rid_ma, tma, res_ma, 180.0)

        # ---------------- 7. Audio validation (VALIDATE_AUDIO) ----------------
        wav_ok = tmpdir / "clean_5s.wav"
        write_wav(wav_ok, 5.0, amp=0.2)
        val_ok = validate_audio(client, wav_ok)
        rec("audio_validate.clean_ok", val_ok.get("ok") is True and val_ok.get("type") == "AUDIO_VALIDATION_RESULT"
            and abs((val_ok.get("metrics") or {}).get("durationSec", 0) - 5.0) < 0.05,
            {"ok": val_ok.get("ok"), "code": val_ok.get("code"), "issues": [i.get("code") for i in val_ok.get("issues", [])],
             "metrics": {k: (val_ok.get("metrics") or {}).get(k) for k in ("durationSec", "rms", "peak", "activeRatio")}})

        wav_16k_stereo = tmpdir / "clean_16k_stereo.wav"
        write_wav(wav_16k_stereo, 5.0, sr=16000, amp=0.2, channels=2)
        val_st = validate_audio(client, wav_16k_stereo)
        m_st = val_st.get("metrics") or {}
        rec("audio_validate.resample_stereo",
            val_st.get("ok") is True and abs(m_st.get("durationSec", 0) - 5.0) < 0.05
            and m_st.get("sourceSampleRate") == 16000 and m_st.get("sourceChannels") == 2,
            {"ok": val_st.get("ok"), "code": val_st.get("code"),
             "metrics": {k: m_st.get(k) for k in ("durationSec", "sourceDurationSec", "sourceSampleRate", "sourceChannels", "sourceBits")}})

        wav_short = tmpdir / "short_1s.wav"
        write_wav(wav_short, 1.0, amp=0.2)
        val_short = validate_audio(client, wav_short)
        rec("audio_validate.too_short", val_short.get("ok") is False and val_short.get("code") == "TOO_SHORT",
            {"code": val_short.get("code"), "issues": [i.get("code") for i in val_short.get("issues", [])]})

        wav_silent = tmpdir / "silent_5s.wav"
        write_wav(wav_silent, 5.0, amp=0.0)
        val_silent = validate_audio(client, wav_silent)
        silent_codes = [i.get("code") for i in val_silent.get("issues", [])]
        rec("audio_validate.silent", val_silent.get("ok") is False and "SILENT" in silent_codes,
            {"code": val_silent.get("code"), "issues": silent_codes})

        wav_clipped = tmpdir / "clipped_5s.wav"
        write_wav(wav_clipped, 5.0, amp=2.0)
        val_clip = validate_audio(client, wav_clipped)
        clip_codes = [i.get("code") for i in val_clip.get("issues", [])]
        rec("audio_validate.clipped", val_clip.get("ok") is False and "HEAVY_CLIPPING" in clip_codes,
            {"code": val_clip.get("code"), "issues": clip_codes,
             "clipRatio": (val_clip.get("metrics") or {}).get("clippingRatio")})

        wav_quiet = tmpdir / "quiet_5s.wav"
        write_wav(wav_quiet, 5.0, amp=0.001)
        val_quiet = validate_audio(client, wav_quiet)
        quiet_codes = [i.get("code") for i in val_quiet.get("issues", [])]
        rec("audio_validate.too_quiet", val_quiet.get("ok") is False and "TOO_QUIET" in quiet_codes,
            {"code": val_quiet.get("code"), "issues": quiet_codes})

        wav_8 = tmpdir / "pcm8_5s.wav"
        write_wav_8bit(wav_8, 5.0)
        val_8 = validate_audio(client, wav_8)
        rec("audio_validate.unsupported_8bit",
            val_8.get("ok") is False and val_8.get("code") == "UNSUPPORTED_AUDIO_FORMAT",
            {"code": val_8.get("code"), "message": val_8.get("message")})

        bad_file = tmpdir / "not_audio.wav"
        bad_file.write_text("not a wav", encoding="utf-8")
        val_bad = validate_audio(client, bad_file)
        rec("audio_validate.invalid_file",
            val_bad.get("ok") is False and val_bad.get("code") == "UNSUPPORTED_AUDIO_FORMAT",
            {"code": val_bad.get("code")})

        missing_file = tmpdir / "missing.wav"
        val_missing = validate_audio(client, missing_file)
        rec("audio_validate.missing_file",
            (val_missing.get("type") == "AUDIO_VALIDATION_RESULT" and val_missing.get("ok") is False
             and val_missing.get("code") == "FILE_NOT_FOUND") or
            (val_missing.get("type") == "ERROR" and val_missing.get("code") in ("INVALID_PATH", "FILE_NOT_FOUND")),
            {"type": val_missing.get("type"), "code": val_missing.get("code")})

        ref_wav = Path(args.ref_wav)
        ref_wav_is_speech = ref_wav.exists()
        if not ref_wav_is_speech:
            ref_wav = wav_ok
        val_ref = validate_audio(client, ref_wav)
        measurements["ref_wav_validation"] = {
            "path": str(ref_wav), "ok": val_ref.get("ok"), "code": val_ref.get("code"),
            "issues": [i.get("code") for i in val_ref.get("issues", [])],
            "metrics": val_ref.get("metrics"),
        }
        rec("audio_validate.reference_wav", val_ref.get("type") == "AUDIO_VALIDATION_RESULT" and val_ref.get("ok") is True,
            {"ok": val_ref.get("ok"), "code": val_ref.get("code"),
             "issues": [i.get("code") for i in val_ref.get("issues", [])],
             "durationSec": (val_ref.get("metrics") or {}).get("durationSec"),
             "source": "speech" if ref_wav_is_speech else "synthetic"})

        # ---------------- 8. Voice extraction on the same engine context ----------------
        ref_text = serena_txt if ref_wav_is_speech else "Привет. Это тестовая запись голоса для проверки извлечения."
        if ref_wav_is_speech:
            meta = Path(ref_wav).with_suffix(".json")
            if meta.exists():
                try:
                    ref_text = json.loads(meta.read_text(encoding="utf-8")).get("text", ref_text)
                except Exception:
                    pass
        ext = extract_voice(client, "extracted1", ref_wav, ref_text)
        ev = ext.get("event") or {}
        rec("extract.completed", ev.get("type") == "EXTRACT_VOICE_COMPLETE", {
            "type": ev.get("type"), "code": ev.get("code"), "wallSec": round(ext["wallSec"], 3),
            "frames": ev.get("frames"), "extractMs": ev.get("extractMs"),
        })
        if ev.get("type") == "EXTRACT_VOICE_COMPLETE":
            spk = base64.b64decode(ev.get("spkBase64", ""))
            rvq = base64.b64decode(ev.get("rvqBase64", ""))
            measurements["extract"] = {
                "frames": ev.get("frames"), "numCodebooks": ev.get("numCodebooks"),
                "spkBytes": len(spk), "rvqBytes": len(rvq),
                "extractMs": ev.get("extractMs"), "elapsedMs": ev.get("elapsedMs"),
                "issues": [i.get("code") for i in ev.get("issues", [])],
            }
            rec("extract.payload_sizes",
                len(spk) == 8192 and ev.get("numCodebooks") == 16
                and len(rvq) == (16 * int(ev.get("frames", 0)) * 11 + 7) // 8 and ev.get("frames", 0) > 0,
                measurements["extract"])
            reg_ex = client.register_voice("extracted1", spk, rvq, ref_text, "Extracted", frames=int(ev.get("frames", 0)))
            rec("extract.register", reg_ex.get("type") == "VOICE_REGISTERED", reg_ex)
            rid_e, te = begin_synth(client, fixtures["natural_ru.txt"], "extracted1", "russian", seed=43)
            res_e = synth_result(client, rid_e, te, timeout=180.0 * scale)
            summarize_synth(client, "synth.natural.extracted1", rid_e, te, res_e, 180.0)
        else:
            rec("extract.pipeline", False, {"event": ev, "events": ext.get("events")})

        # invalid extraction requests
        ext_bad_text = extract_voice(client, "badext", ref_wav, "")
        rec("extract.empty_transcript_rejected",
            (ext_bad_text.get("event") or {}).get("type") == "ERROR"
            and (ext_bad_text.get("event") or {}).get("code") == "INVALID_TRANSCRIPT",
            ext_bad_text.get("event"))
        ext_missing = extract_voice(client, "badext2", tmpdir / "missing.wav", ref_text, timeout=60.0)
        rec("extract.missing_file_failed",
            (ext_missing.get("event") or {}).get("type") == "EXTRACT_VOICE_FAILED"
            and (ext_missing.get("event") or {}).get("code") in ("FILE_NOT_FOUND", "INVALID_PATH"),
            ext_missing.get("event"))
        ext_short = extract_voice(client, "badext3", wav_short, "Короткая запись.", timeout=60.0)
        rec("extract.short_audio_failed",
            (ext_short.get("event") or {}).get("type") == "EXTRACT_VOICE_FAILED"
            and (ext_short.get("event") or {}).get("code") == "TOO_SHORT",
            ext_short.get("event"))

        # ---------------- 9. Cancellation (active + queued) ----------------
        rid_a, t_a = begin_synth(client, fixtures["natural_ru.txt"], "serena", "russian", seed=43)
        started_a = client.wait_event(lambda e: e.get("id") == rid_a and e.get("type") == "SYNTHESIS_STARTED", timeout=20.0)
        rid_q, t_q = begin_synth(client, fixtures["natural_ru.txt"], "vivian", "russian", seed=43)
        accepted_q = client.wait_event(lambda e: e.get("id") == rid_q and e.get("type") == "SYNTHESIS_ACCEPTED", timeout=10.0)
        t_cancel_q = time.time()
        cid_q = client.next_id()
        client.send_json({"v": 1, "type": "CANCEL_REQUEST", "id": cid_q, "target": rid_q})
        ev_cq = client.wait_event(lambda e: e.get("id") == rid_q and e.get("type") == "SYNTHESIS_CANCELLED", timeout=5.0)
        cancel_q_ms = (time.time() - t_cancel_q) * 1000.0
        rec("cancel.queued", started_a is not None and accepted_q is not None and ev_cq is not None,
            {"startedActive": started_a is not None, "acceptedQueued": accepted_q is not None,
             "cancelled": ev_cq is not None, "latencyMs": round(cancel_q_ms, 1),
             "queuedAccepted": accepted_q})
        t_cancel_a = time.time()
        cid_a = client.next_id()
        client.send_json({"v": 1, "type": "CANCEL_REQUEST", "id": cid_a, "target": rid_a})
        ev_ca = client.wait_event(lambda e: e.get("id") == rid_a and
                                  e.get("type") in ("SYNTHESIS_CANCELLED", "SYNTHESIS_COMPLETED", "SYNTHESIS_FAILED"),
                                  timeout=8.0)
        cancel_a_ms = (time.time() - t_cancel_a) * 1000.0
        frames_a = client.frames_for(rid_a)
        eos_a = sum(1 for f in frames_a if f["eos"])
        rec("cancel.active", ev_ca is not None and ev_ca.get("type") == "SYNTHESIS_CANCELLED" and eos_a == 0,
            {"event": ev_ca, "latencyMs": round(cancel_a_ms, 1), "partialFrames": len(frames_a), "eos": eos_a})
        measurements["cancel"] = {"queuedLatencyMs": round(cancel_q_ms, 1), "activeLatencyMs": round(cancel_a_ms, 1)}
        # unknown cancel -> ERROR
        cid_unknown = client.next_id()
        client.send_json({"v": 1, "type": "CANCEL_REQUEST", "id": cid_unknown, "target": 999999999})
        ev_unknown = client.wait_event(lambda e: e.get("id") == cid_unknown and e.get("type") == "ERROR", timeout=5.0)
        rec("cancel.unknown_rejected", ev_unknown is not None and ev_unknown.get("code") == "REQUEST_NOT_FOUND", ev_unknown)

        # post-cancel recovery
        rid_r, tr = begin_synth(client, fixtures["natural_ru.txt"], "serena", "russian", seed=43)
        res_r = synth_result(client, rid_r, tr, timeout=180.0 * scale)
        summarize_synth(client, "synth.after_cancel", rid_r, tr, res_r, 180.0)

        # ---------------- 10. Request validation errors ----------------
        r_bad_voice = synth_result(client, *begin_synth(client, fixtures["natural_ru.txt"], "no_such_voice", "russian"),
                                   timeout=10.0, wait_audio=False)
        rec("request.unknown_voice", (r_bad_voice.get("accepted") or {}).get("code") == "VOICE_NOT_FOUND",
            r_bad_voice.get("accepted"))
        r_empty = synth_result(client, *begin_synth(client, "", "serena", "russian"), timeout=10.0, wait_audio=False)
        rec("request.empty_text", (r_empty.get("accepted") or {}).get("code") == "EMPTY_TEXT", r_empty.get("accepted"))
        r_lang = synth_result(client, *begin_synth(client, "Hello", "serena", "klingon"), timeout=10.0, wait_audio=False)
        rec("request.unsupported_lang", (r_lang.get("accepted") or {}).get("code") == "UNSUPPORTED_LANGUAGE",
            r_lang.get("accepted"))
        r_seed = synth_result(client, *begin_synth(client, "Hello", "serena", "english", seed=-1), timeout=10.0,
                              wait_audio=False)
        rec("request.negative_seed", (r_seed.get("accepted") or {}).get("code") == "INVALID_SEED",
            r_seed.get("accepted"))

        if full:
            # ---------------- 11. Duplicate request id while active ----------------
            rid_dup, t_dup = begin_synth(client, fixtures["long_conversational_plain.txt"], "serena", "russian", seed=43)
            # send the same id again while the first is queued/active
            client.send_json({"v": 1, "type": "SYNTHESIZE", "id": rid_dup, "text": "дубль", "lang": "russian"})
            dup_err = client.wait_event(
                lambda e: e.get("type") == "ERROR" and e.get("id") == rid_dup and e.get("code") == "DUPLICATE_REQUEST",
                timeout=10.0,
            )
            rec("request.duplicate_id_rejected", dup_err is not None, dup_err)
            # cancel the long request to save time
            cid_dup = client.next_id()
            client.send_json({"v": 1, "type": "CANCEL_REQUEST", "id": cid_dup, "target": rid_dup})
            client.wait_event(lambda e: e.get("id") == rid_dup and e.get("type") == "SYNTHESIS_CANCELLED", timeout=8.0)
            client.wait_audio_done(rid_dup, timeout=0.1)

            # ---------------- 12. FIFO queue and repeated messages ----------------
            qids = []
            for vid in ("serena", "vivian", "aiden"):
                qid, tq = begin_synth(client, fixtures["natural_ru.txt"], vid, "russian", seed=43)
                qids.append((qid, tq, vid))
            q_results = []
            for qid, tq, vid in qids:
                r = synth_result(client, qid, tq, timeout=180.0 * scale)
                q_results.append((qid, vid, r))
            all_ok = True
            detailed = []
            for qid, vid, r in q_results:
                term = r.get("terminal") or {}
                stats = audio_stats(r["frames"]) if r["frames"] else {"eos_frames": 0, "sequence_contiguous": False}
                ok = term.get("type") == "SYNTHESIS_COMPLETED" and stats.get("eos_frames") == 1 and stats.get("sequence_contiguous")
                all_ok = all_ok and ok
                detailed.append({"id": qid, "voice": vid, "terminal": term.get("type"), "voiceId": term.get("voiceId"),
                                 "queuePos": (r.get("accepted") or {}).get("queuePosition"), "ok": ok})
            rec("queue.fifo_repeated", all_ok, detailed)
            comp_idx = []
            for qid, _, _ in qids:
                ev = next((e for e in client.events if e.get("id") == qid and e.get("type") == "SYNTHESIS_COMPLETED"), None)
                comp_idx.append(client.events.index(ev) if ev is not None else -1)
            rec("queue.fifo_order", all(i >= 0 for i in comp_idx) and comp_idx == sorted(comp_idx),
                {"completionEventIndices": comp_idx})
            measurements["queue_fifo"] = detailed

            # ---------------- 13. Long text: default seed 43 and early-EOS retry probe (seed 42) ----------------
            long_text = fixtures["long_conversational_plain.txt"]
            rid_l43, t43 = begin_synth(client, long_text, "serena", "russian", seed=43)
            res_l43 = synth_result(client, rid_l43, t43, timeout=300.0 * scale)
            info_l43 = summarize_synth(client, "synth.long.seed43", rid_l43, t43, res_l43, 300.0)
            term_l43 = res_l43.get("terminal") or {}
            rec("early_eos.seed43_full_length",
                term_l43.get("attempts") == 1 and (term_l43.get("audioSec") or 0) > 15.0 and term_l43.get("buffered") is True,
                {k: term_l43.get(k) for k in ("attempts", "retried", "audioSec", "samples", "seed", "synthMs", "ttfaMs")})

            rid_l42, t42 = begin_synth(client, long_text, "serena", "russian", seed=42)
            res_l42 = synth_result(client, rid_l42, t42, timeout=360.0 * scale)
            info_l42 = summarize_synth(client, "synth.long.seed42", rid_l42, t42, res_l42, 360.0)
            term_l42 = res_l42.get("terminal") or {}
            rec("early_eos.seed42_recovers",
                term_l42.get("type") == "SYNTHESIS_COMPLETED" and (term_l42.get("audioSec") or 0) > 14.5,
                {k: term_l42.get(k) for k in ("attempts", "retried", "earlyEosSuspected", "audioSec", "samples",
                                              "seed", "synthMs", "words")})
            if term_l42.get("attempts") == 2:
                rec("early_eos.retry_alternate_seed", term_l42.get("seed") in (1, 43) and term_l42.get("retried") is True,
                    {"seedUsed": term_l42.get("seed"), "retried": term_l42.get("retried")})
            measurements["long_tests"] = {
                "seed43": {k: info_l43.get("terminal") and info_l43["terminal"].get(k)
                           for k in ("attempts", "retried", "earlyEosSuspected", "audioSec", "samples", "seed", "synthMs", "ttfaMs")},
                "seed42": {k: info_l42.get("terminal") and info_l42["terminal"].get(k)
                           for k in ("attempts", "retried", "earlyEosSuspected", "audioSec", "samples", "seed", "synthMs", "ttfaMs")},
            }

            # ---------------- 14. Extraction serialized behind active synthesis on same context ----------------
            rid_sx, t_sx = begin_synth(client, fixtures["natural_ru.txt"], "serena", "russian", seed=43)
            ext_sx = extract_voice(client, "extracted_while_busy", ref_wav, ref_text, timeout=180.0)
            res_sx = synth_result(client, rid_sx, t_sx, timeout=180.0 * scale)
            ev_sx = ext_sx.get("event") or {}
            idx_comp = next((i for i, e in enumerate(client.events)
                             if e.get("id") == rid_sx and e.get("type") == "SYNTHESIS_COMPLETED"), -1)
            idx_ext_start = next((i for i, e in enumerate(client.events)
                                  if e.get("id") == ext_sx["id"] and e.get("type") == "EXTRACT_VOICE_STARTED"), -1)
            idx_ext_complete = next((i for i, e in enumerate(client.events)
                                     if e.get("id") == ext_sx["id"] and e.get("type") == "EXTRACT_VOICE_COMPLETE"), -1)
            rec("studio.serialized_after_synthesis",
                (res_sx.get("terminal") or {}).get("type") == "SYNTHESIS_COMPLETED"
                and ev_sx.get("type") == "EXTRACT_VOICE_COMPLETE"
                and idx_comp >= 0 and idx_ext_start > idx_comp and idx_ext_complete > idx_ext_start,
                {"synthCompletedIdx": idx_comp, "extractStartedIdx": idx_ext_start, "extractCompleteIdx": idx_ext_complete,
                 "synthOk": (res_sx.get("terminal") or {}).get("type"), "extract": ev_sx.get("type"),
                 "extractWallSec": round(ext_sx["wallSec"], 3)})

            # ---------------- 15. Final status counters ----------------
            st2 = client.request({"type": "GET_ENGINE_STATUS"}, "ENGINE_STATUS_RESULT")
            rec("status.final", st2.get("state") == "READY" and st2.get("queueSize") == 0 and st2.get("activeRequest") == 0
                and st2.get("completed", 0) >= 8 and st2.get("cancelled", 0) >= 2,
                {k: st2.get(k) for k in ("state", "queueSize", "activeRequest", "completed", "failed", "cancelled", "retried")})
            measurements["final_status"] = st2

        # ---------------- 16. Orderly shutdown ----------------
        before_shutdown = len(client.events)
        t_sh = time.time()
        rc = client.shutdown(timeout=8.0)
        sh_elapsed = time.time() - t_sh
        sh_ev = next((e for e in client.events[before_shutdown:] if e.get("type") == "SHUTDOWN_COMPLETE"), None)
        rec("shutdown.clean", rc == 0 and sh_ev is not None and sh_elapsed < 6.0,
            {"exitCode": rc, "elapsedSec": round(sh_elapsed, 3), "shutdownEvent": sh_ev is not None})
        measurements["shutdown"] = {"exitCode": rc, "elapsedSec": round(sh_elapsed, 3)}
        client = None

        # ---------------- 17. Abrupt client disconnect (full) ----------------
        if full:
            c2 = HostClient(exe, args.talker, args.tokenizer, device=args.device,
                            log_path=HERE / "logs" / f"phase2_{args.device}_{args.profile}_abrupt.log")
            c2.start()
            c2.wait_ready(timeout=300.0 * scale)
            rc2, elapsed2 = c2.disconnect_abrupt(wait_timeout=8.0)
            rec("disconnect.abrupt_host_exits", rc2 == 0 and elapsed2 < 6.0,
                {"exitCode": rc2, "elapsedSec": round(elapsed2, 3)})
            tail = c2.read_log()[-1000:]
            measurements["abrupt_disconnect"] = {"exitCode": rc2, "elapsedSec": round(elapsed2, 3), "logTail": tail}

    except Exception as exc:  # noqa: BLE001
        import traceback
        tb = traceback.format_exc()
        failures.append("exception: " + repr(exc))
        checks.append({"name": "exception", "ok": False, "detail": tb[-1500:]})
        print("EXCEPTION:", tb, flush=True)
        print("--- host log tail ---\n" + (client.read_log()[-5000:] if client else ""), flush=True)
    finally:
        if client is not None:
            try:
                client.shutdown(timeout=5.0)
            except Exception:
                pass
        try:
            for p in tmpdir.glob("*"):
                p.unlink()
            tmpdir.rmdir()
        except Exception:
            pass

    result["finished"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    result["ok"] = len(failures) == 0
    result["summary"] = {"total": len(checks), "passed": sum(1 for c in checks if c["ok"]), "failed": len(failures)}
    res_dir = HERE / "results"
    res_dir.mkdir(parents=True, exist_ok=True)
    out_path = res_dir / f"phase2_{args.device}_{args.profile}.json"
    out_path.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print("PHASE2_RESULT ok=%s passed=%d/%d results=%s" % (
        str(result["ok"]).lower(), result["summary"]["passed"], result["summary"]["total"], out_path), flush=True)
    if failures:
        print("FAILED_CHECKS:", json.dumps(failures, ensure_ascii=True), flush=True)
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
