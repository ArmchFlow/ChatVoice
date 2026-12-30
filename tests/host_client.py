"""Test harness for the ChatVoice native TTS host (Phase 2/3 tests only).

This is a local Windows named-pipe client implemented with ctypes for the
test process. It is not part of the mod runtime; the production Java client
uses chatvoice-ipc.dll (JNI).
"""
from __future__ import annotations

import base64
import ctypes
import ctypes.wintypes as wt
import hashlib
import json
import os
import secrets
import struct
import subprocess
import threading
import time
from pathlib import Path
from typing import Any, Callable

GENERIC_READ = 0x80000000
GENERIC_WRITE = 0x40000000
OPEN_EXISTING = 3
FILE_FLAG_OVERLAPPED = 0x40000000
INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value
ERROR_IO_PENDING = 997
WAIT_TIMEOUT = 258
AUDIO_MAGIC = b"CVA1"


class OVERLAPPED(ctypes.Structure):
    _fields_ = [
        ("Internal", ctypes.c_void_p),
        ("InternalHigh", ctypes.c_void_p),
        ("Offset", wt.DWORD),
        ("OffsetHigh", wt.DWORD),
        ("hEvent", wt.HANDLE),
    ]


kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
kernel32.CreateFileW.argtypes = [
    wt.LPCWSTR, wt.DWORD, wt.DWORD, ctypes.c_void_p, wt.DWORD, wt.DWORD, wt.HANDLE,
]
kernel32.CreateFileW.restype = wt.HANDLE
kernel32.ReadFile.argtypes = [wt.HANDLE, ctypes.c_void_p, wt.DWORD, ctypes.POINTER(wt.DWORD), ctypes.POINTER(OVERLAPPED)]
kernel32.ReadFile.restype = wt.BOOL
kernel32.WriteFile.argtypes = [wt.HANDLE, ctypes.c_void_p, wt.DWORD, ctypes.POINTER(wt.DWORD), ctypes.POINTER(OVERLAPPED)]
kernel32.WriteFile.restype = wt.BOOL
kernel32.CloseHandle.argtypes = [wt.HANDLE]
kernel32.CloseHandle.restype = wt.BOOL
kernel32.CreateEventW.argtypes = [ctypes.c_void_p, wt.BOOL, wt.BOOL, wt.LPCWSTR]
kernel32.CreateEventW.restype = wt.HANDLE
kernel32.WaitForSingleObject.argtypes = [wt.HANDLE, wt.DWORD]
kernel32.WaitForSingleObject.restype = wt.DWORD
kernel32.CancelIoEx.argtypes = [wt.HANDLE, ctypes.POINTER(OVERLAPPED)]
kernel32.CancelIoEx.restype = wt.BOOL
kernel32.GetOverlappedResult.argtypes = [wt.HANDLE, ctypes.POINTER(OVERLAPPED), ctypes.POINTER(wt.DWORD), wt.BOOL]
kernel32.GetOverlappedResult.restype = wt.BOOL


class PipeClosed(Exception):
    pass


class PipeTimeout(Exception):
    pass


def _overlapped_io(handle: int, buf_ptr: ctypes.c_void_p, size: int, is_write: bool,
                   timeout_ms: int = 0xFFFFFFFF) -> int:
    """One overlapped ReadFile/WriteFile on a FILE_FLAG_OVERLAPPED handle."""
    event = kernel32.CreateEventW(None, True, False, None)
    if not event:
        raise PipeClosed(f"CreateEventW failed: win32 {ctypes.get_last_error()}")
    ov = OVERLAPPED()
    ov.hEvent = event
    fn = kernel32.WriteFile if is_write else kernel32.ReadFile
    ok = fn(handle, buf_ptr, size, None, ctypes.byref(ov))
    if not ok:
        err = ctypes.get_last_error()
        if err != ERROR_IO_PENDING:
            kernel32.CloseHandle(event)
            raise PipeClosed(f"{'WriteFile' if is_write else 'ReadFile'} failed: win32 {err}")
        wait = kernel32.WaitForSingleObject(event, timeout_ms)
        if wait == WAIT_TIMEOUT:
            kernel32.CancelIoEx(handle, ctypes.byref(ov))
            kernel32.WaitForSingleObject(event, 5000)
            kernel32.CloseHandle(event)
            raise PipeTimeout("overlapped pipe operation timed out")
        if wait != 0:
            err = ctypes.get_last_error()
            kernel32.CloseHandle(event)
            raise PipeClosed(f"WaitForSingleObject failed: win32 {err}")
    transferred = wt.DWORD(0)
    if not kernel32.GetOverlappedResult(handle, ctypes.byref(ov), ctypes.byref(transferred), False):
        err = ctypes.get_last_error()
        kernel32.CloseHandle(event)
        raise PipeClosed(f"GetOverlappedResult failed: win32 {err}")
    kernel32.CloseHandle(event)
    return int(transferred.value)


class PipeHandle:
    def __init__(self, handle: int):
        self.handle = handle
        self.write_lock = threading.Lock()

    def read_exact(self, n: int) -> bytes:
        buf = bytearray(n)
        arr = (ctypes.c_char * n).from_buffer(buf)
        got = 0
        while got < n:
            # Reader threads block until data or pipe closure. The host sends
            # heartbeats every 2 s on control; audio can stay idle while a long
            # synthesis runs. Never cancel a read on a timeout here: bytes that
            # completed concurrently would be lost and desynchronise framing.
            ptr = ctypes.cast(ctypes.byref(arr, got), ctypes.c_void_p)
            got_now = _overlapped_io(self.handle, ptr, n - got, False, 0xFFFFFFFF)
            if got_now == 0:
                raise PipeClosed("pipe closed by peer")
            got += got_now
        return bytes(buf)

    def write_all(self, data: bytes) -> None:
        with self.write_lock:
            total = len(data)
            done = 0
            while done < total:
                piece = data[done:done + 65536]
                arr = (ctypes.c_char * len(piece)).from_buffer_copy(piece)
                try:
                    ptr = ctypes.cast(arr, ctypes.c_void_p)
                    written = _overlapped_io(self.handle, ptr, len(piece), True, 5000)
                except PipeTimeout as exc:
                    raise PipeClosed(str(exc)) from exc
                if written == 0:
                    raise PipeClosed("WriteFile wrote zero bytes")
                done += written

    def close(self) -> None:
        if self.handle is not None and self.handle != INVALID_HANDLE_VALUE:
            kernel32.CloseHandle(self.handle)
            self.handle = None


def connect_pipe(name: str, deadline: float) -> PipeHandle:
    path = "\\\\.\\pipe\\" + name
    last_err = None
    while time.time() < deadline:
        h = kernel32.CreateFileW(path, GENERIC_READ | GENERIC_WRITE, 0, None, OPEN_EXISTING, FILE_FLAG_OVERLAPPED, None)
        if h is not None and h != INVALID_HANDLE_VALUE:
            return PipeHandle(h)
        last_err = ctypes.get_last_error()
        time.sleep(0.05)
    raise TimeoutError(f"could not connect to pipe {name} (last win32 error {last_err})")


class HostClient:
    def __init__(
        self,
        exe: str | Path,
        talker: str | Path,
        tokenizer: str | Path,
        device: str = "cpu",
        lang: str = "russian",
        extra_args: list[str] | None = None,
        log_path: str | Path | None = None,
    ):
        self.exe = Path(exe)
        self.talker = Path(talker)
        self.tokenizer = Path(tokenizer)
        self.device = device
        self.lang = lang
        self.extra_args = extra_args or []
        self.log_path = Path(log_path) if log_path else self.exe.parent / f"host_test_{os.getpid()}_{secrets.token_hex(3)}.log"
        self.token = secrets.token_hex(32)
        self.pipe_ctl = f"chatvoice-test-{os.getpid()}-{secrets.token_hex(4)}-ctl"
        self.pipe_audio = f"chatvoice-test-{os.getpid()}-{secrets.token_hex(4)}-audio"
        self.proc: subprocess.Popen | None = None
        self._log_file = None
        self.ctl: PipeHandle | None = None
        self.audio: PipeHandle | None = None
        self._lock = threading.Lock()
        self._cv = threading.Condition(self._lock)
        self.events: list[dict[str, Any]] = []
        self.audio_frames: dict[int, list[dict[str, Any]]] = {}
        self.audio_errors: list[str] = []
        self._closed = False
        self._id = 0
        self.connected = False
        self._threads: list[Any] = []

    # -- lifecycle ---------------------------------------------------------
    def start(self, connect_timeout: float = 20.0) -> None:
        self.log_path.parent.mkdir(parents=True, exist_ok=True)
        self._log_file = open(self.log_path, "wb")
        args = [
            str(self.exe),
            "--serve",
            "--pipe-ctl",
            self.pipe_ctl,
            "--pipe-audio",
            self.pipe_audio,
            "--token",
            self.token,
            "--talker",
            str(self.talker),
            "--tokenizer",
            str(self.tokenizer),
            "--device",
            self.device,
            "--lang",
            self.lang,
        ] + self.extra_args
        self.proc = subprocess.Popen(
            args,
            cwd=str(self.exe.parent),
            stdout=self._log_file,
            stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        deadline = time.time() + connect_timeout
        self.ctl = connect_pipe(self.pipe_ctl, deadline)
        self.audio = connect_pipe(self.pipe_audio, deadline)
        # Send HELLO before starting the blocking reader threads: a synchronous
        # ctypes pipe handle is kept on a single operation per direction until
        # the handshake completes. Events sent right after HELLO fit in the
        # 256 KiB pipe buffer until the readers start.
        self.send_json({"v": 1, "type": "HELLO", "token": self.token, "protocol": 1, "client": "python-test-harness"})
        self._threads = [
            threading.Thread(target=self._control_loop, name="cv-ctl-reader", daemon=True),
            threading.Thread(target=self._audio_loop, name="cv-audio-reader", daemon=True),
        ]
        for t in self._threads:
            t.start()
        ev = self.wait_event(lambda e: e.get("type") == "HOST_READY", timeout=10.0)
        if ev is None:
            raise RuntimeError("HOST_READY not received; log:\n" + self.read_log())
        self.connected = True

    def read_log(self) -> str:
        try:
            return self.log_path.read_text(encoding="utf-8", errors="replace")
        except Exception:
            return ""

    def send_json(self, obj: dict[str, Any]) -> None:
        if self.ctl is None:
            raise RuntimeError("control pipe is not connected")
        payload = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.ctl.write_all(struct.pack("<I", len(payload)) + payload)

    def next_id(self) -> int:
        self._id += 1
        return self._id

    # -- reader threads ----------------------------------------------------
    def _control_loop(self) -> None:
        assert self.ctl is not None
        try:
            while True:
                length_bytes = self.ctl.read_exact(4)
                (length,) = struct.unpack("<I", length_bytes)
                if length == 0 or length > 1024 * 1024:
                    with self._cv:
                        self.audio_errors.append(f"invalid control length {length}")
                        self._cv.notify_all()
                    return
                payload = self.ctl.read_exact(length)
                try:
                    event = json.loads(payload.decode("utf-8"))
                except Exception as exc:  # noqa: BLE001
                    event = {"type": "__INVALID_JSON__", "error": str(exc), "raw": payload[:200].decode("utf-8", "replace")}
                with self._cv:
                    if isinstance(event, dict):
                        event.setdefault("_recv", time.time())
                    self.events.append(event)
                    self._cv.notify_all()
        except Exception as exc:  # noqa: BLE001
            with self._cv:
                self.audio_errors.append(f"control reader ended: {exc}")
                self._cv.notify_all()

    def _audio_loop(self) -> None:
        assert self.audio is not None
        try:
            while True:
                header = self.audio.read_exact(32)
                if header[0:4] != AUDIO_MAGIC:
                    with self._cv:
                        self.audio_errors.append(f"bad audio magic {header[0:4]!r}")
                        self._cv.notify_all()
                    return
                version, flags, fmt, channels = header[4], header[5], header[6], header[7]
                request_id = struct.unpack("<Q", header[8:16])[0]
                seq = struct.unpack("<I", header[16:20])[0]
                sample_rate = struct.unpack("<I", header[20:24])[0]
                n_samples = struct.unpack("<I", header[24:28])[0]
                reserved = struct.unpack("<I", header[28:32])[0]
                payload = self.audio.read_exact(n_samples * 4) if n_samples else b""
                frame = {
                    "version": version,
                    "flags": flags,
                    "format": fmt,
                    "channels": channels,
                    "requestId": request_id,
                    "seq": seq,
                    "sampleRate": sample_rate,
                    "nSamples": n_samples,
                    "reserved": reserved,
                    "data": payload,
                    "eos": bool(flags & 1),
                    "_recv": time.time(),
                }
                with self._cv:
                    self.audio_frames.setdefault(request_id, []).append(frame)
                    self._cv.notify_all()
        except Exception as exc:  # noqa: BLE001
            with self._cv:
                self.audio_errors.append(f"audio reader ended: {exc}")
                self._cv.notify_all()

    # -- event waiting -----------------------------------------------------
    def wait_event(
        self, predicate: Callable[[dict[str, Any]], bool], timeout: float = 30.0, start: int = 0
    ) -> dict[str, Any] | None:
        deadline = time.time() + timeout
        with self._cv:
            while True:
                for ev in self.events[start:]:
                    if predicate(ev):
                        return ev
                remaining = deadline - time.time()
                if remaining <= 0:
                    return None
                self._cv.wait(timeout=min(remaining, 0.25))

    def wait_any(self, predicates: list[Callable[[dict[str, Any]], bool]], timeout: float = 30.0) -> dict[str, Any] | None:
        deadline = time.time() + timeout
        with self._cv:
            while True:
                for ev in self.events:
                    for pred in predicates:
                        if pred(ev):
                            return ev
                remaining = deadline - time.time()
                if remaining <= 0:
                    return None
                self._cv.wait(timeout=min(remaining, 0.25))

    def wait_audio_done(self, request_id: int, timeout: float = 30.0) -> bool:
        deadline = time.time() + timeout
        with self._cv:
            while True:
                frames = self.audio_frames.get(request_id, [])
                if any(f["eos"] for f in frames):
                    return True
                remaining = deadline - time.time()
                if remaining <= 0:
                    return False
                self._cv.wait(timeout=min(remaining, 0.25))

    def events_for(self, request_id: int) -> list[dict[str, Any]]:
        with self._cv:
            return [e for e in self.events if e.get("id") == request_id]

    def frames_for(self, request_id: int) -> list[dict[str, Any]]:
        with self._cv:
            return list(self.audio_frames.get(request_id, []))

    # -- protocol helpers --------------------------------------------------
    def wait_ready(self, timeout: float = 300.0) -> dict[str, Any]:
        deadline = time.time() + timeout
        while time.time() < deadline:
            ev = self.wait_any(
                [
                    lambda e: e.get("type") == "WARMUP_COMPLETE",
                    lambda e: e.get("type") == "ENGINE_ERROR",
                ],
                timeout=max(0.1, deadline - time.time()),
            )
            if ev is not None:
                if ev["type"] == "ENGINE_ERROR":
                    raise RuntimeError(f"engine error: {ev}\nlog:\n{self.read_log()}")
                return ev
            if self.proc is not None and self.proc.poll() is not None:
                raise RuntimeError(f"host exited early code={self.proc.returncode}\nlog:\n{self.read_log()}")
        raise TimeoutError("engine did not become ready; log:\n" + self.read_log())

    def register_voice(
        self,
        voice_id: str,
        spk_bytes: bytes,
        rvq_bytes: bytes,
        ref_text: str,
        display_name: str = "",
        frames: int | None = None,
        timeout: float = 10.0,
    ) -> dict[str, Any]:
        req_id = self.next_id()
        obj: dict[str, Any] = {
            "v": 1,
            "type": "VOICE_REGISTER",
            "id": req_id,
            "voiceId": voice_id,
            "spkBase64": base64.b64encode(spk_bytes).decode("ascii"),
            "rvqBase64": base64.b64encode(rvq_bytes).decode("ascii"),
            "refText": ref_text,
            "displayName": display_name or voice_id,
        }
        if frames is not None:
            obj["frames"] = frames
        self.send_json(obj)
        ev = self.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") == "VOICE_REGISTERED",
                lambda e: e.get("id") == req_id and e.get("type") == "ERROR",
            ],
            timeout=timeout,
        )
        if ev is None:
            raise TimeoutError(f"no reply to VOICE_REGISTER id={req_id}")
        return ev

    def register_voice_dir(self, voice_id: str, voice_dir: str | Path, display_name: str = "") -> dict[str, Any]:
        d = Path(voice_dir)
        return self.register_voice(
            voice_id,
            (d / "ref.spk").read_bytes(),
            (d / "ref.rvq").read_bytes(),
            (d / "ref.txt").read_text(encoding="utf-8"),
            display_name or voice_id,
            frames=None,
        )

    def synthesize(
        self,
        text: str,
        voice: str | None = None,
        lang: str | None = None,
        seed: int | None = None,
        buffer: bool | None = None,
        timeout: float = 120.0,
        wait_audio: bool = True,
    ) -> dict[str, Any]:
        req_id = self.next_id()
        obj: dict[str, Any] = {"v": 1, "type": "SYNTHESIZE", "id": req_id, "text": text, "lang": lang or self.lang}
        if voice is not None:
            obj["voice"] = voice
        if seed is not None:
            obj["seed"] = seed
        if buffer is not None:
            obj["buffer"] = buffer
        self.send_json(obj)
        accepted = self.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") == "SYNTHESIS_ACCEPTED",
                lambda e: e.get("id") == req_id and e.get("type") == "ERROR",
            ],
            timeout=10.0,
        )
        if accepted is None:
            raise TimeoutError(f"no SYNTHESIS_ACCEPTED for id={req_id}")
        if accepted.get("type") == "ERROR":
            return {"id": req_id, "accepted": accepted, "terminal": None, "events": self.events_for(req_id), "frames": []}
        terminal = self.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") in ("SYNTHESIS_COMPLETED", "SYNTHESIS_FAILED", "SYNTHESIS_CANCELLED"),
            ],
            timeout=timeout,
        )
        if terminal is None:
            raise TimeoutError(f"no terminal synthesis event for id={req_id}; log:\n{self.read_log()}")
        if wait_audio and terminal.get("type") == "SYNTHESIS_COMPLETED":
            if not self.wait_audio_done(req_id, timeout=10.0):
                raise TimeoutError(f"EOS frame not received for id={req_id}")
        return {
            "id": req_id,
            "accepted": accepted,
            "terminal": terminal,
            "events": self.events_for(req_id),
            "frames": self.frames_for(req_id),
        }

    def request(self, obj: dict[str, Any], reply_type: str, timeout: float = 10.0) -> dict[str, Any]:
        req_id = self.next_id()
        obj = dict(obj)
        obj.setdefault("v", 1)
        obj["id"] = req_id
        self.send_json(obj)
        ev = self.wait_any(
            [
                lambda e: e.get("id") == req_id and e.get("type") == reply_type,
                lambda e: e.get("id") == req_id and e.get("type") == "ERROR",
            ],
            timeout=timeout,
        )
        if ev is None:
            raise TimeoutError(f"no reply ({reply_type}) for request id={req_id}")
        return ev

    # -- shutdown ----------------------------------------------------------
    def shutdown(self, timeout: float = 8.0) -> int | None:
        if self.proc is None:
            return None
        try:
            if self.ctl is not None and self.proc.poll() is None:
                self.send_json({"v": 1, "type": "SHUTDOWN"})
                try:
                    self.wait_event(lambda e: e.get("type") == "SHUTDOWN_COMPLETE", timeout=3.0)
                except Exception:
                    pass
            try:
                rc = self.proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                rc = self.proc.wait(timeout=3.0)
        except Exception:
            try:
                self.proc.kill()
                rc = self.proc.wait(timeout=3.0)
            except Exception:
                rc = None
        self.close_pipes()
        if self._log_file is not None:
            try:
                self._log_file.close()
            except Exception:
                pass
            self._log_file = None
        return rc

    def close_pipes(self) -> None:
        for p in (self.ctl, self.audio):
            if p is not None:
                try:
                    p.close()
                except Exception:
                    pass
        self.ctl = None
        self.audio = None
        for t in self._threads:
            try:
                t.join(timeout=2.0)
            except Exception:
                pass
        self._threads = []

    def kill(self) -> int | None:
        if self.proc is None:
            return None
        try:
            self.proc.kill()
        except Exception:
            pass
        try:
            rc = self.proc.wait(timeout=5.0)
        except Exception:
            rc = None
        self.close_pipes()
        return rc

    def disconnect_abrupt(self, wait_timeout: float = 8.0) -> tuple[int | None, float]:
        """Close the client pipes without SHUTDOWN and wait for the host to exit."""
        t0 = time.time()
        for p in (self.ctl, self.audio):
            if p is not None:
                try:
                    p.close()
                except Exception:
                    pass
        self.ctl = None
        self.audio = None
        rc = None
        if self.proc is not None:
            try:
                rc = self.proc.wait(timeout=wait_timeout)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                try:
                    rc = self.proc.wait(timeout=3.0)
                except Exception:
                    rc = None
        elapsed = time.time() - t0
        for t in self._threads:
            try:
                t.join(timeout=1.0)
            except Exception:
                pass
        self._threads = []
        if self._log_file is not None:
            try:
                self._log_file.close()
            except Exception:
                pass
            self._log_file = None
        return rc, elapsed

    def __enter__(self) -> "HostClient":
        self.start()
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.shutdown()


def audio_stats(frames: list[dict[str, Any]]) -> dict[str, Any]:
    """Validates frame ordering and summarizes samples without keeping them."""
    seqs = [f["seq"] for f in frames if not f["eos"]]
    eos = [f for f in frames if f["eos"]]
    data_frames = [f for f in frames if not f["eos"]]
    total = sum(f["nSamples"] for f in data_frames)
    h = hashlib.sha256()
    peak = 0.0
    for f in data_frames:
        h.update(f["data"])
        n = f["nSamples"]
        if n:
            vals = struct.unpack(f"<{n}f", f["data"])
            for v in vals:
                av = abs(v)
                if av > peak:
                    peak = av
    contiguous = seqs == list(range(len(seqs)))
    sample_rates = sorted({f["sampleRate"] for f in frames})
    channels = sorted({f["channels"] for f in frames})
    formats = sorted({f["format"] for f in frames})
    return {
        "data_frames": len(data_frames),
        "eos_frames": len(eos),
        "sequence_contiguous": contiguous,
        "sequences": seqs[:10],
        "total_samples": total,
        "audio_sec": total / 24000.0,
        "sample_rates": sample_rates,
        "channels": channels,
        "formats": formats,
        "peak": peak,
        "sha256": h.hexdigest(),
    }
