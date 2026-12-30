"""Build the optional RUAccent native package for ChatVoice (one-off prep tool).

Collects pinned RUAccent ONNX models/dictionaries and the ONNX Runtime CPU DLL into
a compact ZIP that the mod downloads from Hugging Face into <dataDir>/accent/ruaccent.
The runtime Host reads the binary dictionaries directly; Python is not used at runtime.

Usage:
  python tools/voice-prep/build_accent_package.py \
      --ruaccent-source D:/QwenTTS-Assets/archives/ruaccent \
      --onnxruntime-dir <site-packages>/onnxruntime/capi \
      --onnxruntime-license <site-packages>/onnxruntime/LICENSE \
      --onnxruntime-notices <site-packages>/onnxruntime/ThirdPartyNotices.txt \
      --out <staging>/accent/chatvoice-accent-0.1.0.zip
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import struct
import zipfile
from pathlib import Path

DICT_MAGIC = b"CVDB"
RUCACCENT_MIT = """MIT License

Copyright (c) 2024-2026 Denis Petrov (RUAccent)

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
"""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(4 * 1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_dict_binary(src_gz: Path, dst: Path, multi: bool) -> dict:
    with gzip.open(src_gz, "rt", encoding="utf-8") as f:
        data = json.load(f)
    if not isinstance(data, dict):
        raise ValueError(f"{src_gz}: expected JSON object")
    keys = sorted(data.keys())
    records = bytearray()
    offsets = []
    for key in keys:
        offsets.append(len(records))
        kb = key.encode("utf-8")
        if len(kb) > 0xFFFF:
            raise ValueError("dictionary key too long")
        records += struct.pack("<H", len(kb)) + kb
        val = data[key]
        if multi:
            if not isinstance(val, list) or not val:
                raise ValueError(f"{src_gz}: {key!r} is not a non-empty list")
            records += struct.pack("<H", len(val))
            for item in val:
                vb = str(item).encode("utf-8")
                if len(vb) > 0xFFFF:
                    raise ValueError("dictionary value too long")
                records += struct.pack("<H", len(vb)) + vb
        else:
            if not isinstance(val, str):
                raise ValueError(f"{src_gz}: {key!r} is not a string")
            vb = val.encode("utf-8")
            if len(vb) > 0xFFFF:
                raise ValueError("dictionary value too long")
            records += struct.pack("<H", len(vb)) + vb
    # Header: magic[4], u8 version, u8 kind (0 single, 1 multi), u16 reserved,
    # u32 count, u32 index_offset, u32 records_offset, u32 reserved2
    header_size = 24
    index_offset = header_size
    records_offset = index_offset + 4 * len(offsets)
    header = DICT_MAGIC + struct.pack("<BBHIII I", 1, 1 if multi else 0, 0, len(offsets),
                                      index_offset, records_offset, 0)
    # Build absolute offsets in the index for simpler C++ seek.
    abs_offsets = [records_offset + off for off in offsets]
    blob = header + struct.pack(f"<{len(abs_offsets)}I", *abs_offsets) + bytes(records)
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(blob)
    return {"entries": len(offsets), "uncompressed_bytes": len(blob),
            "sha256": sha256_bytes(blob), "source": src_gz.name}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--ruaccent-source", required=True, type=Path)
    ap.add_argument("--onnxruntime-dir", required=True, type=Path)
    ap.add_argument("--onnxruntime-license", required=True, type=Path)
    ap.add_argument("--onnxruntime-notices", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--version", default="0.1.0")
    args = ap.parse_args()

    src: Path = args.ruaccent_source
    work = args.out.parent / (args.out.stem + ".build")
    import shutil
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True, exist_ok=True)

    def copy(rel_src: str, rel_dst: str) -> None:
        s = src / rel_src
        if not s.is_file():
            raise FileNotFoundError(s)
        d = work / rel_dst
        d.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(s, d)

    # ONNX Runtime CPU runtime (dynamic-loaded by Host; no link-time dependency).
    for name in ("onnxruntime.dll", "onnxruntime_providers_shared.dll"):
        s = args.onnxruntime_dir / name
        if not s.is_file():
            raise FileNotFoundError(s)
        shutil.copy2(s, work / name)

    # Model assets: only the components used by RUAccent.process_all_internal.
    nn = src / "nn"
    om = nn / "nn_omograph" / "turbo3.1"
    for f in ("model.onnx", "tokenizer.json", "config.json", "tokenizer_config.json"):
        copy(str((om / f).relative_to(src)), f"nn/omograph/{f}")
    for folder, out_name, files in (
        ("nn_stress_usage_predictor", "stress_usage",
         ("model.onnx", "vocab.txt", "config.json", "tokenizer_config.json")),
        ("nn_yo_homograph_resolver", "yo_homograph",
         ("model.onnx", "vocab.txt", "config.json", "tokenizer_config.json")),
        ("nn_accent", "accent",
         ("model.onnx", "vocab.txt", "config.json", "tokenizer_config.json")),
    ):
        for f in files:
            copy(f"nn/{folder}/{f}", f"nn/{out_name}/{f}")

    dicts = {}
    for name, out_name, multi in (
        ("accents.json.gz", "accents.bin", False),
        ("omographs.json.gz", "omographs.bin", True),
        ("yo_words.json.gz", "yo_words.bin", False),
        ("yo_homographs.json.gz", "yo_homographs.bin", False),
    ):
        dicts[out_name] = build_dict_binary(src / "dictionary" / name, work / "dict" / out_name, multi)

    (work / "LICENSES").mkdir(parents=True, exist_ok=True)
    (work / "LICENSES" / "RUAccent-MIT.txt").write_text(RUCACCENT_MIT, encoding="utf-8")
    shutil.copy2(args.onnxruntime_license, work / "LICENSES" / "ONNXRuntime-LICENSE.txt")
    shutil.copy2(args.onnxruntime_notices, work / "LICENSES" / "ONNXRuntime-ThirdPartyNotices.txt")

    import onnxruntime as ort
    manifest = {
        "schemaVersion": 1,
        "package": "chatvoice-accent",
        "version": args.version,
        "engine": "ruaccent",
        "onnxruntime": ort.__version__,
        "omographModel": "turbo3.1",
        "dictionaries": dicts,
        "files": [],
        "licenses": ["MIT (RUAccent)", "MIT (ONNX Runtime)"],
        "source": {
            "ruaccent_model": "huggingface.co/ruaccent/accentuator",
            "ruaccent_repo": "github.com/Den4ikAI/ruaccent",
            "onnxruntime": "https://github.com/microsoft/onnxruntime",
        },
    }
    all_files = sorted(p.relative_to(work).as_posix() for p in work.rglob("*") if p.is_file())
    for rel in all_files:
        if rel == "accent_manifest.json":
            continue
        p = work / rel
        manifest["files"].append({"path": rel, "bytes": p.stat().st_size, "sha256": sha256_file(p)})
    (work / "accent_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
                                              encoding="utf-8")

    args.out.parent.mkdir(parents=True, exist_ok=True)
    tmp = args.out.with_suffix(".zip.tmp")
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=True) as z:
        for p in sorted(work.rglob("*")):
            if p.is_file():
                z.write(p, p.relative_to(work).as_posix())
    tmp.replace(args.out)
    print(json.dumps({
        "out": str(args.out),
        "bytes": args.out.stat().st_size,
        "sha256": sha256_file(args.out),
        "files": len(all_files) + 1,
        "dicts": dicts,
    }, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
