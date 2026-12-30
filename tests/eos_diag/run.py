"""Early-EOS / tail-truncation measurement harness for ChatVoice.

Synthesizes a matrix of phrases x voices x seeds through the native Host
(buffered mode, same as the mod), saves PCM16 WAVs, then transcribes them
with faster-whisper and classifies the tail of each utterance:
  ok        - final word/syllable present (allow tiny ASR spelling noise)
  minor_cut - ending shortened (final syllable/letters missing)
  major_cut - final word (or more) missing
  empty     - synthesis failed / no audio

Usage (from repo root, Python 3.13 with numpy + faster_whisper):
  python tests/eos_diag/run.py --tag baseline
  python tests/eos_diag/run.py --tag anchors --variants base,period,caret
  python tests/eos_diag/run.py --tag after --voices serena,aiden,fonzik6
Options: --texts, --voices, --seeds, --variants, --skip-synth, --no-asr,
         --host, --device, --asr-model, --asr-device, --asr-compute, --limit.
"""
from __future__ import annotations

import argparse
import json
import re
import struct
import sys
import time
import types
import unicodedata
import wave
from pathlib import Path

# PyAV (imported unconditionally by faster_whisper.audio) crashes with an
# access violation on this machine. We feed faster-whisper numpy PCM directly,
# so a stub module is enough to keep its import graph off the native library.
import importlib.machinery  # noqa: E402

if "av" not in sys.modules:
    _av = types.ModuleType("av")
    _av.__spec__ = importlib.machinery.ModuleSpec("av", None)
    sys.modules["av"] = _av

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests"))
from host_client import HostClient  # noqa: E402

import os  # noqa: E402

LOCAL_DATA = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "ChatVoice" / "data"
MODEL_DIR = Path(os.environ.get(
    "CHATVOICE_MODEL_DIR", str(LOCAL_DATA / "models" / "qwen3-tts-1.7b-ru-stress")))
DEFAULT_HOST = ROOT / "native/tts-host/build/release_cuda/Release/chatvoice-tts-host.exe"
TALKER = MODEL_DIR / "talker-q8_0.gguf"
TOKENIZER = MODEL_DIR / "tokenizer-q8_0.gguf"
DEFAULT_OUT = Path(os.environ.get("CHATVOICE_EOS_OUT", str(LOCAL_DATA / "staging" / "eos_diag")))
DEFAULT_ASR = Path(os.environ.get(
    "CHATVOICE_ASR_MODEL", str(LOCAL_DATA / "asr" / "faster-whisper-medium")))
FONZIK6_DIR = Path(os.environ.get(
    "CHATVOICE_FONZIK6_DIR", str(LOCAL_DATA / "voices" / "custom" / "custom_b027cb02337a")))

TEXTS = [
    "Амогус",
    "Ок",
    "Да",
    "тест",
    "Привет ребята бомжи",
    "я видел как он играет",
    "В майнкрафте посидеть",
    "lets play minecraft",
    "Го в шахту за алмазами",
    "Кто-нибудь видел мой дом?",
    "Куда ты пошёл без меня",
    "Спасибо большое за помощь, друг!",
    "завтра будем строить большой замок на горе",
    "Я нашёл деревню рядом с рекой, там много жителей и сундуков с лутом.",
    "Привет всем! Сегодня мы с вами будем строить огромный замок на вершине горы, "
    "а потом отправимся в шахту за алмазами и золотом, чтобы сделать самые лучшие "
    "инструменты и броню для нашего приключения.",
    "Старый клон исправлен fallback’ом и бустом, но исходный WAV для него был удалён "
    "(keepSource=false) — для максимального качества клона лучше пересоздать его из того же "
    "референса. Полностью перезапусти Minecraft, чтобы подхватились новый JAR и Host.",
]
DEFAULT_VOICES = ["serena", "aiden", "eric", "fonzik6"]
DEFAULT_SEEDS = [43, 1, 2, 3, 7, 42, 100, 2026]

TERMINAL_PUNCT = ".!?…)]»\"'"


def voice_dir(voice_id: str) -> Path:
    if voice_id == "fonzik6":
        return FONZIK6_DIR
    cand = ROOT / "resources" / "default-voices" / voice_id
    if cand.is_dir():
        return cand
    raise FileNotFoundError(f"voice profile directory not found for {voice_id!r}: {cand}")


def transform_text(text: str, variant: str) -> str:
    if variant == "base":
        return text
    if variant == "period":
        return text if text.rstrip().endswith(tuple(TERMINAL_PUNCT)) else text + "."
    if variant == "caret":
        t = text if text.rstrip().endswith(tuple(TERMINAL_PUNCT)) else text + "."
        return t + " ^."
    if variant == "caret_raw":
        return text + " ^."
    if variant == "dot_sp":
        t = text.rstrip()
        if t.endswith("."):
            return t[:-1] + " ."
        if t.endswith(tuple(TERMINAL_PUNCT)):
            return t
        return t + " ."
    if variant == "ellipsis":
        return text + "..."
    if variant == "quote":
        return "«" + text + "»"
    if variant == "dq":
        return '"' + text + '"'
    if variant == "dot_space":
        t = text if text.rstrip().endswith(tuple(TERMINAL_PUNCT)) else text + "."
        return t + " "
    if variant == "space":
        return text + " "
    raise ValueError(f"unknown variant {variant!r}")


def save_pcm16(path: Path, floats) -> None:
    import numpy as np

    pcm = np.round(np.clip(floats, -1.0, 1.0) * 32767.0).astype("<i2")
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(24000)
        w.writeframes(pcm.tobytes())


def synth_all(args) -> list[dict]:
    out_dir = Path(args.out_dir) / args.tag
    wav_dir = out_dir / "wav"
    wav_dir.mkdir(parents=True, exist_ok=True)
    texts = TEXTS[: args.limit] if args.limit else TEXTS
    if args.min_words:
        texts = [t for t in texts if len(normalize_words(t)) >= args.min_words]
    if args.max_words:
        texts = [t for t in texts if len(normalize_words(t)) <= args.max_words]
    variants = [v.strip() for v in args.variants.split(",") if v.strip()]
    voices = [v.strip() for v in args.voices.split(",") if v.strip()]
    seeds = [int(s) for s in args.seeds.split(",") if s.strip()]

    host = HostClient(args.host, TALKER, TOKENIZER, device=args.device, lang="russian",
                      log_path=str(out_dir / "host.log"))
    rows: list[dict] = []
    started = time.time()
    try:
        host.start()
        host.wait_ready(300.0)
        for vid in voices:
            d = voice_dir(vid)
            reg = host.register_voice(vid, (d / "ref.spk").read_bytes(), (d / "ref.rvq").read_bytes(),
                                      (d / "ref.txt").read_text(encoding="utf-8"), vid, None)
            if reg.get("type") != "VOICE_REGISTERED":
                raise RuntimeError(f"register {vid} failed: {reg}")
            print(f"registered {vid}: frames={reg.get('frames')}", flush=True)

        total = len(variants) * len(texts) * len(voices) * len(seeds)
        done = 0
        for variant in variants:
            for text in texts:
                model_text = transform_text(text, variant)
                for vid in voices:
                    for seed in seeds:
                        done += 1
                        name = f"{variant}_{vid}_{seed}_{len(rows):04d}.wav"
                        try:
                            res = host.synthesize(model_text, voice=vid, lang="russian", seed=seed,
                                                  buffer=True, timeout=280.0)
                            term = res.get("terminal") or {}
                            frames = res.get("frames") or []
                            data = b"".join(f["data"] for f in frames if not f.get("eos"))
                            n_samples = len(data) // 4
                            floats = struct.unpack("<%df" % n_samples, data) if n_samples else ()
                            audio_sec = n_samples / 24000.0
                            if n_samples > 0:
                                save_pcm16(wav_dir / name, floats)
                            rows.append({
                                "variant": variant, "text": text, "model_text": model_text,
                                "voice": vid, "seed": seed,
                                "terminal": term.get("type"), "code": term.get("code"),
                                "audioSec": round(audio_sec, 4), "samples": n_samples,
                                "attempts": term.get("attempts"), "retried": term.get("retried"),
                                "earlyEosSuspected": term.get("earlyEosSuspected"),
                                "seedUsed": term.get("seed"), "synthMs": term.get("synthMs"),
                                "synthBuffered": term.get("buffered"),
                                "wav": str(wav_dir / name) if n_samples > 0 else None,
                            })
                        except Exception as exc:  # noqa: BLE001
                            rows.append({
                                "variant": variant, "text": text, "model_text": model_text,
                                "voice": vid, "seed": seed, "terminal": "EXCEPTION",
                                "error": repr(exc), "audioSec": 0.0, "samples": 0, "wav": None,
                            })
                        if done % 25 == 0 or done == total:
                            print(f"synth {done}/{total} ({time.time() - started:.0f}s) "
                                  f"last={vid}/{seed} {rows[-1]['audioSec']}s "
                                  f"attempts={rows[-1].get('attempts')}", flush=True)
            (out_dir / "synth.json").write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n",
                                                encoding="utf-8")
    finally:
        try:
            host.shutdown()
        except Exception as exc:  # noqa: BLE001
            print("shutdown:", exc, flush=True)
    (out_dir / "synth.json").write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n",
                                        encoding="utf-8")
    return rows


def normalize_words(text: str) -> list[str]:
    t = text.lower().replace("ё", "е")
    t = "".join(ch if (ch.isalnum() or ch.isspace()) else " " for ch in t)
    return t.split()


def norm_letters(text: str) -> str:
    t = text.lower().replace("ё", "е")
    return "".join(ch for ch in t if ch.isalnum())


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


def common_suffix(a: str, b: str) -> int:
    n = 0
    while n < len(a) and n < len(b) and a[-1 - n] == b[-1 - n]:
        n += 1
    return n


def common_prefix(a: str, b: str) -> int:
    n = 0
    while n < len(a) and n < len(b) and a[n] == b[n]:
        n += 1
    return n


def word_edit_dist(a: str, b: str) -> int:
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (0 if x == y else 1)))
        prev = cur
    return prev[-1]


_LATIN_CYR = {
    "a": "а", "b": "б", "c": "к", "d": "д", "e": "е", "f": "ф", "g": "г", "h": "х",
    "i": "и", "j": "дж", "k": "к", "l": "л", "m": "м", "n": "н", "o": "о", "p": "п",
    "q": "к", "r": "р", "s": "с", "t": "т", "u": "у", "v": "в", "w": "в", "x": "кс",
    "y": "и", "z": "з",
}


def _latin_to_cyrillic(word: str) -> str:
    if not word.isascii():
        return word
    return "".join(_LATIN_CYR.get(ch, ch) for ch in word)


def word_ok(ref_word: str, hyp_word: str) -> bool:
    """Final word present, tolerating ASR spelling noise (not a cut ending)."""
    if ref_word == hyp_word:
        return True
    d = word_edit_dist(ref_word, hyp_word)
    n = len(ref_word)
    if n >= 5 and d <= 1:
        return True
    if n >= 8 and d <= 2:
        return True
    # Mixed Russian chat often ends with a Latin word that Russian ASR writes in
    # Cyrillic transliteration ("Host" -> "хост"/"хвост", "JAR" -> "джар").
    if ref_word.isascii() and any("а" <= ch <= "я" for ch in hyp_word):
        tr = _latin_to_cyrillic(ref_word)
        if tr == hyp_word:
            return True
        td = word_edit_dist(tr, hyp_word)
        if len(tr) >= 4 and td <= 1:
            return True
        if len(tr) >= 7 and td <= 2:
            return True
    return False


def classify_tail(ref_text: str, hyp: str) -> dict:
    rw = normalize_words(ref_text)
    hw = normalize_words(hyp)
    last_ref = rw[-1] if rw else ""
    lw = len(last_ref)
    single_word = len(rw) == 1
    if not hw:
        return {"tail": "empty", "hyp": hyp, "lastWordLen": lw, "lastWordOk": False,
                "singleWord": single_word, "wer": 1.0}
    last_hyp = hw[-1]
    ok = word_ok(last_ref, last_hyp)
    if ok:
        status = "ok"
    else:
        # Did the hypothesis stop at an earlier reference word (whole final word(s) missing)?
        stopped_earlier = any(word_ok(w, last_hyp) for w in rw[:-1])
        # A partial form of the final word: prefix of the reference word (cut syllable)
        prefix_len = common_prefix(last_ref, last_hyp)
        suffix_len = common_suffix(last_ref, last_hyp)
        partial = (prefix_len >= max(2, int(0.4 * lw))) or (suffix_len >= max(3, int(0.5 * lw)))
        if stopped_earlier and not partial:
            status = "major_cut"
        elif partial:
            status = "minor_cut"
        else:
            status = "major_cut"
    wer = levenshtein(rw, hw) / max(1, len(rw))
    return {"tail": status, "hyp": hyp, "lastWordLen": lw, "lastWordOk": last_hyp == last_ref,
            "singleWord": single_word, "wer": round(wer, 3)}


def load_wav_16k(path: str):
    import numpy as np

    with wave.open(str(path), "rb") as w:
        n = w.getnframes()
        rate = w.getframerate()
        ch = w.getnchannels()
        sw = w.getsampwidth()
        raw = w.readframes(n)
    if sw == 2:
        a = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    elif sw == 1:
        a = (np.frombuffer(raw, dtype=np.uint8).astype(np.float32) - 128.0) / 128.0
    else:
        raise ValueError(f"unsupported sample width {sw}")
    if ch > 1:
        a = a.reshape(-1, ch).mean(axis=1)
    if rate != 16000 and len(a) > 1:
        m = max(1, int(round(len(a) * 16000.0 / rate)))
        a = np.interp(np.linspace(0, len(a) - 1, m), np.arange(len(a)), a).astype(np.float32)
    return a


def asr_all(args, rows: list[dict]) -> list[dict]:
    from faster_whisper import WhisperModel

    model = WhisperModel(str(args.asr_model), device=args.asr_device, compute_type=args.asr_compute)
    for i, r in enumerate(rows):
        if not r.get("wav"):
            r.update(classify_tail(r["model_text"], ""))
            continue
        try:
            audio = load_wav_16k(r["wav"])
            segments, _info = model.transcribe(audio, language="ru", beam_size=max(1, args.asr_beam),
                                               vad_filter=False, condition_on_previous_text=False)
            hyp = " ".join(seg.text.strip() for seg in segments).strip()
        except Exception as exc:  # noqa: BLE001
            r.update({"tail": "asr_error", "asrError": repr(exc), "hyp": ""})
            continue
        r.update(classify_tail(r["model_text"], hyp))
        if (i + 1) % 50 == 0 or i + 1 == len(rows):
            print(f"asr {i + 1}/{len(rows)}", flush=True)
    return rows


def summarize(rows: list[dict], variants: list[str]) -> dict:
    def bucket(key: str):
        out: dict = {}
        for r in rows:
            k = str(r.get(key))
            b = out.setdefault(k, {"n": 0, "ok": 0, "minor_cut": 0, "major_cut": 0, "empty": 0,
                                   "retried": 0, "earlyFlag": 0})
            b["n"] += 1
            t = r.get("tail", "empty")
            if t in ("minor_cut", "major_cut", "ok"):
                b[t] += 1
            else:
                b["empty"] += 1
            if r.get("retried"):
                b["retried"] += 1
            if r.get("earlyEosSuspected"):
                b["earlyFlag"] += 1
        for b in out.values():
            b["cutRate"] = round((b["minor_cut"] + b["major_cut"]) / max(1, b["n"]), 3)
        return out

    overall = bucket("variant").get(variants[0], {}) if len(variants) == 1 else {}
    summary = {"n": len(rows), "byVariant": bucket("variant"), "byVoice": bucket("voice"),
               "bySeed": bucket("seed"), "byText": bucket("text"),
               "byClass": bucket("wordClass")}
    if overall:
        summary["overall"] = overall
    return summary


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", required=True)
    ap.add_argument("--out-dir", default=str(DEFAULT_OUT))
    ap.add_argument("--results-dir", default=str(ROOT / "tests" / "results"))
    ap.add_argument("--host", default=str(DEFAULT_HOST))
    ap.add_argument("--device", default="cuda")
    ap.add_argument("--voices", default=",".join(DEFAULT_VOICES))
    ap.add_argument("--seeds", default=",".join(str(s) for s in DEFAULT_SEEDS))
    ap.add_argument("--variants", default="base")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--min-words", type=int, default=0)
    ap.add_argument("--max-words", type=int, default=0)
    ap.add_argument("--skip-synth", action="store_true")
    ap.add_argument("--no-asr", action="store_true")
    ap.add_argument("--asr-model", default=str(DEFAULT_ASR))
    ap.add_argument("--asr-device", default="cuda")
    ap.add_argument("--asr-compute", default="float16")
    ap.add_argument("--asr-beam", type=int, default=3)
    args = ap.parse_args()

    out_dir = Path(args.out_dir) / args.tag
    out_dir.mkdir(parents=True, exist_ok=True)
    rows_path = out_dir / "rows.json"
    synth_path = out_dir / "synth.json"
    if args.skip_synth:
        src = rows_path if args.no_asr and rows_path.is_file() else synth_path
        rows = json.loads(src.read_text(encoding="utf-8"))
        print(f"loaded {len(rows)} rows from {src}", flush=True)
    else:
        rows = synth_all(args)
    if not args.no_asr:
        rows = asr_all(args, rows)
    for r in rows:
        if "tail" in r:
            r["wordClass"] = "single" if r.get("singleWord") else "multi"
    rows_path.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    variants = [v.strip() for v in args.variants.split(",") if v.strip()]
    summary = summarize(rows, variants)
    results_dir = Path(args.results_dir)
    results_dir.mkdir(parents=True, exist_ok=True)
    res_path = results_dir / f"eos_diag_{args.tag}.json"
    res_path.write_text(json.dumps({"tag": args.tag, "variants": variants, "summary": summary,
                                    "rows": rows}, ensure_ascii=False, indent=2) + "\n",
                        encoding="utf-8")
    print("SUMMARY", json.dumps(summary["byVariant"], ensure_ascii=False))
    print("BY_VOICE", json.dumps(summary["byVoice"], ensure_ascii=False))
    print("RESULTS", res_path, flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
