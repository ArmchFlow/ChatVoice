"""Phase 2 smoke test: start host, load shared Q8 model, register serena, synthesize one phrase."""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass
from host_client import HostClient, audio_stats  # noqa: E402

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
LOCAL_DATA = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "ChatVoice" / "data"
DEFAULT_EXE = REPO / "native" / "tts-host" / "build" / "cpu" / "Release" / "chatvoice-tts-host.exe"
MODEL_DIR = Path(os.environ.get(
    "CHATVOICE_MODEL_DIR", str(LOCAL_DATA / "models" / "qwen3-tts-1.7b-ru-stress")))
VOICES_ROOT = Path(os.environ.get(
    "CHATVOICE_VOICES_DIR", str(REPO / "resources" / "default-voices")))
VOICE_DIR = VOICES_ROOT / "serena"
TALKER = MODEL_DIR / "talker-q8_0.gguf"
TOKENIZER = MODEL_DIR / "tokenizer-q8_0.gguf"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--exe", default=str(DEFAULT_EXE))
    ap.add_argument("--device", default="cpu")
    ap.add_argument("--lang", default="russian")
    ap.add_argument("--timeout", type=float, default=240.0)
    ap.add_argument("--text", default="Привет! Как дела? Сегодня хорошая погода.")
    args = ap.parse_args()

    log_path = Path(__file__).resolve().parent / "logs" / f"smoke_{args.device}.log"
    client = HostClient(args.exe, TALKER, TOKENIZER, device=args.device, lang=args.lang, log_path=log_path)
    rc = None
    try:
        t0 = time.time()
        client.start()
        print(f"HOST_READY in {time.time() - t0:.2f}s", flush=True)
        warm = client.wait_ready(args.timeout)
        print(f"WARMUP_COMPLETE after {time.time() - t0:.2f}s: {json.dumps(warm, ensure_ascii=False)}", flush=True)

        reg = client.register_voice_dir("serena", VOICE_DIR, "Serena")
        print("VOICE_REGISTERED:", json.dumps(reg, ensure_ascii=False), flush=True)
        if reg.get("type") != "VOICE_REGISTERED":
            print(client.read_log()[-4000:], flush=True)
            return 1

        st = client.request({"type": "GET_ENGINE_STATUS"}, "ENGINE_STATUS_RESULT")
        print("STATUS:", json.dumps({k: st.get(k) for k in ("state", "modelType", "codebooks", "device", "backendIsCpu", "defaultVoice", "languages")}, ensure_ascii=False), flush=True)

        t1 = time.time()
        res = client.synthesize(args.text, voice="serena", lang=args.lang, seed=43, timeout=args.timeout)
        term = res["terminal"]
        print(f"TERMINAL after {time.time() - t1:.2f}s:", json.dumps(term, ensure_ascii=False), flush=True)
        stats = audio_stats(res["frames"])
        print("AUDIO:", json.dumps(stats, ensure_ascii=False), flush=True)
        print("EVENTS:", json.dumps([e.get("type") for e in res["events"]], ensure_ascii=False), flush=True)
        if term is None or term.get("type") != "SYNTHESIS_COMPLETED":
            print("--- log tail ---\n" + client.read_log()[-6000:], flush=True)
            return 1
        ok = (
            stats["eos_frames"] == 1
            and stats["sequence_contiguous"]
            and stats["sample_rates"] == [24000]
            and stats["channels"] == [1]
            and stats["formats"] == [1]
            and stats["total_samples"] > 0
        )
        print("SMOKE_OK=" + ("1" if ok else "0"), flush=True)
        return 0 if ok else 1
    except Exception as exc:  # noqa: BLE001
        print("ERROR:", repr(exc), flush=True)
        print("--- log tail ---\n" + client.read_log()[-6000:], flush=True)
        return 1
    finally:
        rc = client.shutdown()
        print("HOST_EXIT_CODE:", rc, flush=True)


if __name__ == "__main__":
    raise SystemExit(main())
