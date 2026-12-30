"""Local release packaging: runtime zips, manifest runtime entries, SHA256SUMS.

One-off local release tool (not runtime). Usage:
  python tools/release/build_runtime_packages.py --stage --install
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HOST_BUILD = ROOT / "native" / "tts-host" / "build"
MANIFEST = ROOT / "minecraft-adapters" / "fabric-26.3" / "src" / "main" / "resources" / "assets" / "chatvoice" / "model_manifest.json"
BOOTSTRAP = ROOT / "minecraft-adapters" / "fabric-26.3" / "src" / "main" / "resources" / "assets" / "chatvoice" / "bootstrap"
CUDA_BIN = Path(os.environ.get("CUDA_PATH", "")) / "bin"
LOCAL_DATA = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "ChatVoice" / "data"
RELEASE_ROOT = Path(os.environ.get("CHATVOICE_RELEASE_ROOT", str(LOCAL_DATA / "releases" / "0.1.0")))
RUNTIME_ROOT = Path(os.environ.get("CHATVOICE_RUNTIME_DIR", str(LOCAL_DATA / "engine" / "runtime")))
CUDA_REDIST = ["cudart64_12.dll", "cublas64_12.dll", "cublasLt64_12.dll"]
VC_CRT_DLLS = ["msvcp140.dll", "msvcp140_1.dll", "vcruntime140.dll", "vcruntime140_1.dll"]
VC_OPENMP_DLLS = ["vcomp140.dll"]
VC_RUNTIME_DLLS = VC_CRT_DLLS + VC_OPENMP_DLLS
_VC_RUNTIME_CACHE: dict[str, Path] | None = None


def vc_runtime_files() -> dict[str, Path]:
    """Locate the MSVC x64 redistributable DLLs that are bundled with the runtime."""
    global _VC_RUNTIME_CACHE
    if _VC_RUNTIME_CACHE is not None:
        return _VC_RUNTIME_CACHE
    roots: list[Path] = []
    vswhere = Path(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")) / "Microsoft Visual Studio/Installer/vswhere.exe"
    if vswhere.is_file():
        try:
            out = subprocess.check_output(
                [str(vswhere), "-latest", "-products", "*", "-property", "installationPath"],
                text=True, stderr=subprocess.DEVNULL, timeout=10,
            )
            roots.extend(Path(line.strip()) for line in out.splitlines() if line.strip())
        except Exception:
            pass
    roots.extend([
        Path(r"C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools"),
        Path(r"C:\Program Files\Microsoft Visual Studio\2022\BuildTools"),
        Path(r"C:\Program Files (x86)\Microsoft Visual Studio\2022\Community"),
        Path(r"C:\Program Files\Microsoft Visual Studio\2022\Community"),
    ])
    for root in roots:
        redist = root / "VC" / "Redist" / "MSVC"
        if not redist.is_dir():
            continue
        for ver in sorted((p for p in redist.iterdir() if p.is_dir()), key=lambda p: p.name, reverse=True):
            x64 = ver / "x64"
            if not x64.is_dir():
                continue
            mapping: dict[str, Path] = {}
            for d in sorted(x64.glob("Microsoft.VC*.CRT")):
                for name in VC_CRT_DLLS:
                    f = d / name
                    if f.is_file():
                        mapping[name] = f
            for d in sorted(x64.glob("Microsoft.VC*.OpenMP")):
                for name in VC_OPENMP_DLLS:
                    f = d / name
                    if f.is_file():
                        mapping[name] = f
            if all(name in mapping for name in VC_RUNTIME_DLLS):
                _VC_RUNTIME_CACHE = mapping
                return mapping
    env_dir = os.environ.get("VC_REDIST_DIR", "").strip()
    if env_dir:
        base = Path(env_dir)
        mapping = {}
        for name in VC_RUNTIME_DLLS:
            direct = base / name
            if direct.is_file():
                mapping[name] = direct
            else:
                found = next((p for p in base.rglob(name) if p.is_file()), None)
                if found is not None:
                    mapping[name] = found
        if all(name in mapping for name in VC_RUNTIME_DLLS):
            _VC_RUNTIME_CACHE = mapping
            return mapping
    raise SystemExit(
        "MSVC x64 redistributable DLLs not found (need " + ", ".join(VC_RUNTIME_DLLS) +
        "); install VS Build Tools or set VC_REDIST_DIR"
    )


def collect_files(backend: str) -> list[tuple[str, Path]]:
    rel = HOST_BUILD / f"release_{backend}" / "Release"
    if not rel.is_dir():
        raise SystemExit(f"missing release build: {rel}")
    out: list[tuple[str, Path]] = [("chatvoice-tts-host.exe", rel / "chatvoice-tts-host.exe")]
    for p in sorted(rel.glob("*.dll")):
        if backend == "cuda" and p.name in ("ggml-vulkan.dll",):
            continue
        if backend == "vulkan" and p.name in ("ggml-cuda.dll",):
            continue
        out.append((p.name, p))
    if backend == "cuda":
        for name in CUDA_REDIST:
            out.append((name, CUDA_BIN / name))
    vc = vc_runtime_files()
    for name in VC_RUNTIME_DLLS:
        out.append((name, vc[name]))
    return out


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(4 * 1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_zip(backend: str, files: list[tuple[str, Path]]) -> Path:
    out_dir = RELEASE_ROOT / "runtime"
    out_dir.mkdir(parents=True, exist_ok=True)
    zpath = out_dir / f"chatvoice-runtime-{backend}-0.1.0.zip"
    tmp = zpath.with_suffix(".zip.tmp")
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=True) as z:
        for name, src in files:
            if not src.is_file():
                raise SystemExit(f"missing runtime file: {src}")
            z.write(src, arcname=name)
    tmp.replace(zpath)
    return zpath


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage", action="store_true", help="create runtime zips and update manifest")
    ap.add_argument("--install", action="store_true", help="copy release runtime files into shared dataDir")
    ap.add_argument("--backends", default="cpu,vulkan,cuda")
    args = ap.parse_args()
    backends = [b.strip() for b in args.backends.split(",") if b.strip()]
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    if args.stage:
        for backend in backends:
            files = collect_files(backend)
            zpath = build_zip(backend, files)
            entry_id = f"runtime-{backend}"
            existing = next((it for it in manifest["items"] if it.get("id") == entry_id), {})
            if backend in ("cpu", "vulkan"):
                BOOTSTRAP.mkdir(parents=True, exist_ok=True)
                shutil.copy2(zpath, BOOTSTRAP / f"runtime-{backend}.zip")
            entry = {
                "id": entry_id,
                "kind": "runtime-package",
                "path": f"engine/runtime/{backend}",
                "size": zpath.stat().st_size,
                "sha256": sha256(zpath),
                "url": existing.get("url", ""),
                "license": "MIT / NVIDIA CUDA EULA" if backend == "cuda" else "MIT",
                "archivePrefix": "",
                "files": [name for name, _ in files],
            }
            items = [it for it in manifest["items"] if it.get("id") != entry["id"]]
            items.append(entry)
            manifest["items"] = items
            print(f"{backend}: zip={zpath} bytes={zpath.stat().st_size} files={len(files)} sha={entry['sha256']}")
        MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if args.install:
        for backend in backends:
            files = collect_files(backend)
            dst_dir = RUNTIME_ROOT / backend
            dst_dir.mkdir(parents=True, exist_ok=True)
            for name, src in files:
                shutil.copy2(src, dst_dir / name)
            if backend == "cuda":
                entry = next((it for it in manifest["items"] if it.get("id") == "runtime-cuda"), None)
                if entry is not None:
                    (dst_dir / ".package-sha256").write_text(entry["sha256"] + "\n", encoding="utf-8")
            print(f"installed runtime/{backend}: {len(files)} files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
