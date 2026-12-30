"""Measures Host process peak working set (RSS) on one natural synthesis per backend."""
from __future__ import annotations

import argparse
import json
import os
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
sys.path.insert(0, str(HERE))
from host_client import HostClient  # noqa: E402

try:
    import psutil  # type: ignore
except Exception as exc:  # noqa: BLE001
    print(json.dumps({"ok": False, "error": f"psutil unavailable: {exc}"}))
    raise SystemExit(2)

LOCAL_DATA = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "ChatVoice" / "data"
MODEL_DIR = Path(os.environ.get(
    "CHATVOICE_MODEL_DIR", str(LOCAL_DATA / "models" / "qwen3-tts-1.7b-ru-stress")))
VOICES_ROOT = Path(os.environ.get(
    "CHATVOICE_VOICES_DIR", str(REPO / "resources" / "default-voices")))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--exe", required=True)
    ap.add_argument("--device", required=True)
    args = ap.parse_args()
    exe = Path(args.exe)
    log_path = HERE / "logs" / f"mem_{args.device}.log"
    c = HostClient(exe, MODEL_DIR / "talker-q8_0.gguf", MODEL_DIR / "tokenizer-q8_0.gguf",
                   device=args.device, log_path=log_path)
    result = {"device": args.device, "ok": False, "rssMB": {}, "audio": []}
    stop = threading.Event()
    peak = {"rss": 0}

    def sampler(pid: int) -> None:
        try:
            p = psutil.Process(pid)
        except Exception:
            return
        while not stop.is_set():
            try:
                rss = p.memory_info().rss
                if rss > peak["rss"]:
                    peak["rss"] = rss
                result["rssMB"]["current"] = round(rss / 1048576.0, 1)
            except Exception:
                return
            time.sleep(0.05)

    t = None
    try:
        t0 = time.time()
        c.start()
        ready_wait = c.wait_ready(300.0)
        result["readySec"] = round(time.time() - t0, 3)
        result["rssMB"]["afterReady"] = round(psutil.Process(c.proc.pid).memory_info().rss / 1048576.0, 1)
        c.register_voice_dir("serena", VOICES_ROOT / "serena", "Serena")
        stop.clear()
        t = threading.Thread(target=sampler, args=(c.proc.pid,), daemon=True)
        t.start()
        text = (HERE / "fixtures" / "natural_ru.txt").read_text(encoding="utf-8").strip()
        rid, t1 = c.next_id(), time.time()
        c.send_json({"v": 1, "type": "SYNTHESIZE", "id": rid, "text": text, "lang": "russian", "voice": "serena", "seed": 43})
        c.wait_any([lambda e: e.get("id") == rid and e.get("type") in ("SYNTHESIS_COMPLETED", "SYNTHESIS_FAILED")], timeout=180.0)
        c.wait_audio_done(rid, timeout=20.0)
        result["synthWallSec"] = round(time.time() - t1, 3)
        stop.set()
        if t is not None:
            t.join(timeout=2.0)
        result["rssMB"]["peak"] = round(peak["rss"] / 1048576.0, 1)
        result["ok"] = True
        rc = c.shutdown()
        result["exitCode"] = rc
    except Exception as exc:  # noqa: BLE001
        stop.set()
        result["error"] = repr(exc)
        result["logTail"] = c.read_log()[-1500:]
        c.shutdown()
    out = HERE / "results" / f"mem_{args.device}.json"
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(result, ensure_ascii=True))
    return 0 if result.get("ok") else 1


if __name__ == "__main__":
    raise SystemExit(main())
