"""One-off preparation tool: re-merge the pinned RU-Stress-CF LoRA into the pinned
Qwen3-TTS-12Hz-1.7B-Base checkpoint with an explicit beta factor.

    W = base + beta * (alpha / r) * B @ A

The original Base checkpoint and adapter are never modified; output goes to a
separate directory selected by the caller. This script is not used at runtime.
Requires Python with torch + safetensors (prep-time only).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import time
from pathlib import Path

EXPECTED_BASE_SHA = "38fc7fc51c5e776e840414b6fd443962e9411b9654888fd7913e4da643cb857c"
EXPECTED_ADAPTER_SHA = "88a94c0fbe85800d309f94bb9c28d698bf9c86d9494617b6cf4dd996cc13648b"
EXPECTED_BASE_REVISION = "fd4b254389122332181a7c3db7f27e918eec64e3"
COPY_FILES = [
    "config.json",
    "generation_config.json",
    "preprocessor_config.json",
    "tokenizer_config.json",
    "vocab.json",
    "merges.txt",
]
SPEECH_SMALL = ["config.json", "configuration.json", "preprocessor_config.json"]


def sha256_file(path: Path, chunk: int = 16 * 1024 * 1024) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for b in iter(lambda: f.read(chunk), b""):
            h.update(b)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-dir", required=True, type=Path)
    ap.add_argument("--adapter-dir", required=True, type=Path)
    ap.add_argument("--out-dir", required=True, type=Path)
    ap.add_argument("--beta", type=float, default=0.35)
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--threads", type=int, default=0)
    args = ap.parse_args()

    if args.threads > 0:
        try:
            import torch

            torch.set_num_threads(args.threads)
        except Exception:  # noqa: BLE001
            pass

    import torch
    from safetensors import safe_open
    from safetensors.torch import load_file, save_file

    base_path = args.base_dir / "model.safetensors"
    adapter_path = args.adapter_dir / "adapter.safetensors"
    adapter_cfg_path = args.adapter_dir / "adapter.json"
    out_dir: Path = args.out_dir
    out_path = out_dir / "model.safetensors"

    base_sha_before = sha256_file(base_path)
    adapter_sha = sha256_file(adapter_path)
    if base_sha_before != EXPECTED_BASE_SHA:
        raise RuntimeError(f"base sha mismatch: {base_sha_before}")
    if adapter_sha != EXPECTED_ADAPTER_SHA:
        raise RuntimeError(f"adapter sha mismatch: {adapter_sha}")
    adapter_cfg = json.loads(adapter_cfg_path.read_text(encoding="utf-8"))
    if adapter_cfg.get("base_revision") != EXPECTED_BASE_REVISION:
        raise RuntimeError(f"adapter base_revision mismatch: {adapter_cfg.get('base_revision')}")
    if adapter_cfg.get("applied_to") != "talker.model":
        raise RuntimeError(f"unexpected applied_to: {adapter_cfg.get('applied_to')}")

    r = int(adapter_cfg["r"])
    alpha = float(adapter_cfg["alpha"])
    beta = float(args.beta)
    if not (0.0 < beta <= 2.0):
        raise RuntimeError(f"unexpected beta: {beta}")
    effective_scale = beta * (alpha / r)

    base_cfg = json.loads((args.base_dir / "config.json").read_text(encoding="utf-8"))
    n_layers = int(base_cfg["talker_config"]["num_hidden_layers"])
    with safe_open(str(base_path), framework="pt") as fb:
        base_keys = list(fb.keys())
    pat = re.compile(
        r"^layers\.(\d+)\.((?:self_attn\.(?:q|k|v|o)_proj)|(?:mlp\.(?:gate|up|down)_proj))\.lora_([AB])\.weight$"
    )
    pairs: dict[str, dict[str, tuple[tuple[int, ...], str]]] = {}
    with safe_open(str(adapter_path), framework="pt") as fa:
        for k in fa.keys():
            m = pat.match(k)
            if not m:
                raise RuntimeError(f"unexpected adapter tensor: {k}")
            layer, module, ab = int(m.group(1)), m.group(2), m.group(3)
            pairs.setdefault(f"layers.{layer}.{module}", {})[ab] = (
                tuple(fa.get_slice(k).get_shape()),
                str(fa.get_slice(k).get_dtype()),
            )
    layers = sorted({int(k.split(".")[1]) for k in pairs})
    if layers != list(range(n_layers)) or len(pairs) != n_layers * 7:
        raise RuntimeError(f"adapter module mismatch: layers={len(layers)} modules={len(pairs)}")
    with safe_open(str(base_path), framework="pt") as fb:
        for mod_key, ab in pairs.items():
            target = f"talker.model.{mod_key}.weight"
            if set(ab) != {"A", "B"} or target not in base_keys:
                raise RuntimeError(f"bad adapter/base pair: {mod_key}")
            wshape = tuple(fb.get_slice(target).get_shape())
            ashape, a_dtype = ab["A"]
            bshape, b_dtype = ab["B"]
            if ashape != (r, wshape[1]) or bshape != (wshape[0], r):
                raise RuntimeError(f"{mod_key}: adapter shapes A={ashape} B={bshape} vs {wshape}")
            if a_dtype != "BF16" or b_dtype != "BF16":
                print(f"[remerge] note: {mod_key} dtypes A={a_dtype} B={b_dtype}", flush=True)

    print(
        f"[remerge] base={base_path}\n[remerge] adapter={adapter_path}\n"
        f"[remerge] beta={beta} alpha/r={alpha / r} effective_scale={effective_scale} modules={len(pairs)}",
        flush=True,
    )
    out_dir.mkdir(parents=True, exist_ok=True)
    merge_ms = None
    if out_path.exists() and not args.force:
        print("[remerge] output exists; hashing existing file (use --force to rebuild)", flush=True)
        out_sha = sha256_file(out_path)
        applied = sorted(pairs)
    else:
        t0 = time.perf_counter()
        weights = load_file(str(base_path), device="cpu")
        adapters = load_file(str(adapter_path), device="cpu")
        applied = []
        for mod_key in sorted(pairs):
            target = f"talker.model.{mod_key}.weight"
            w = weights[target]
            a = adapters[f"{mod_key}.lora_A.weight"].float()
            b = adapters[f"{mod_key}.lora_B.weight"].float()
            delta = (b @ a) * effective_scale
            if tuple(delta.shape) != tuple(w.shape):
                raise RuntimeError(f"{target}: delta shape {tuple(delta.shape)} != {tuple(w.shape)}")
            weights[target] = (w.float() + delta).to(w.dtype)
            applied.append(target)
            del a, b, delta
        del adapters
        tmp = out_path.with_suffix(".safetensors.tmp")
        save_file(weights, str(tmp), metadata={"format": "pt"})
        del weights
        os.replace(tmp, out_path)
        merge_ms = (time.perf_counter() - t0) * 1000.0
        out_sha = sha256_file(out_path)
        print(f"[remerge] merged {len(applied)} tensors in {merge_ms:.1f} ms; sha256={out_sha}", flush=True)

    for name in COPY_FILES:
        src, dst = args.base_dir / name, out_dir / name
        if not dst.exists() or sha256_file(dst) != sha256_file(src):
            shutil.copy2(src, dst)
    spk_out = out_dir / "speech_tokenizer"
    spk_out.mkdir(parents=True, exist_ok=True)
    for name in SPEECH_SMALL:
        shutil.copy2(args.base_dir / "speech_tokenizer" / name, spk_out / name)
    spk_src = args.base_dir / "speech_tokenizer" / "model.safetensors"
    spk_dst = spk_out / "model.safetensors"
    if not spk_dst.exists():
        try:
            os.link(spk_src, spk_dst)
        except OSError:
            shutil.copy2(spk_src, spk_dst)

    base_sha_after = sha256_file(base_path)
    if base_sha_after != base_sha_before:
        raise RuntimeError("Base model.safetensors changed during merge")
    summary = {
        "ok": True,
        "base_model": str(base_path),
        "base_sha256": base_sha_before,
        "adapter": str(adapter_path),
        "adapter_sha256": adapter_sha,
        "adapter_config": {"r": r, "alpha": alpha, "applied_to": adapter_cfg["applied_to"],
                           "base_revision": adapter_cfg["base_revision"]},
        "beta": beta,
        "alpha_over_r": alpha / r,
        "effective_scale": effective_scale,
        "output_model": str(out_path),
        "output_size_bytes": out_path.stat().st_size,
        "output_sha256": out_sha,
        "applied_module_count": len(applied),
        "tensor_count_total": len(base_keys),
        "merge_ms": merge_ms,
    }
    (out_dir / "remerge_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n",
                                                  encoding="utf-8")
    print(f"[remerge] done sha={out_sha} size={out_path.stat().st_size}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
