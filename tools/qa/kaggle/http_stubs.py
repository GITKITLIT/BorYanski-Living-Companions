"""Loopback-only HTTP stubs and synthetic audio generators for Cloud First & Offline QA."""

from __future__ import annotations

import json
import math
import re
import socket
import struct
import threading
import time
import wave
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

UUID_RE = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")


def generate_synthetic_wav(
    out_path: Path | None = None,
    *,
    duration_sec: float = 1.5,
    sample_rate: int = 16_000,
    freq_hz: float = 440.0,
    amplitude: float = 0.25,
) -> bytes:
    """Create valid 16-bit mono PCM WAV bytes (default 16 kHz) without physical hardware."""
    total_frames = max(1, int(round(duration_sec * sample_rate)))
    samples = bytearray()
    scale = int(32767 * max(0.01, min(0.95, amplitude)))
    for i in range(total_frames):
        # Smooth envelope so voice-onset / silence trimming observes clean speech-like energy.
        t = i / sample_rate
        env = min(1.0, i / (0.05 * sample_rate), (total_frames - i) / (0.05 * sample_rate))
        val = int(scale * env * math.sin(2.0 * math.pi * freq_hz * t))
        samples.extend(struct.pack("<h", max(-32768, min(32767, val))))

    if out_path is not None:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        with wave.open(str(out_path), "wb") as wav:
            wav.setnchannels(1)
            wav.setsampwidth(2)
            wav.setframerate(sample_rate)
            wav.writeframes(bytes(samples))
        return out_path.read_bytes()

    import io

    buf = io.BytesIO()
    with wave.open(buf, "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(sample_rate)
        wav.writeframes(bytes(samples))
    return buf.getvalue()


@dataclass
class StubRequestRecord:
    method: str
    path: str
    body_bytes: int
    status: int
    raw_uuid_leaked: bool
    secret_seen_in_body: bool
    summary: str


@dataclass
class StubBehavior:
    stt_transcript: str = "Привет, Борянский хан3!"
    llm_reply_ru: str = "Я рядом и готов к проверке."
    llm_reply_en: str = "I am here and ready for QA."
    prompt_tokens: int = 27
    completion_tokens: int = 13
    delay_ms: int = 0
    force_status: dict[str, int] = field(default_factory=dict)
    tts_models: list[str] = field(default_factory=lambda: ["eleven_multilingual_v2", "eleven_flash_v2_5"])
    llm_models: list[str] = field(default_factory=lambda: ["llama-3.3-70b-versatile", "gpt-4o-mini"])
    voices: list[tuple[str, str]] = field(default_factory=lambda: [("voice_borya_ru", "Borya RU"), ("voice_borya_en", "Borya EN")])
    quota_count: int = 120
    quota_limit: int = 10_000


class CloudStubSuite:
    """Strictly 127.0.0.1 HTTP stubs for Groq STT, Vosk STT, OpenAI-compatible LLM, ElevenLabs TTS, and Piper TTS."""

    def __init__(self, behavior: StubBehavior | None = None, known_secrets: list[str] | None = None) -> None:
        self.behavior = behavior or StubBehavior()
        self.known_secrets = [s for s in (known_secrets or []) if s]
        self.records: list[StubRequestRecord] = []
        self._lock = threading.Lock()
        self._server: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None
        self._tts_wav = generate_synthetic_wav(duration_sec=0.8, sample_rate=16_000, freq_hz=523.25)
        self._tts_pcm16 = self._tts_wav[44:]

    @property
    def port(self) -> int:
        if self._server is None:
            raise RuntimeError("Stub server is not running")
        return int(self._server.server_address[1])

    @property
    def base_url(self) -> str:
        return f"http://127.0.0.1:{self.port}"

    def endpoints(self) -> dict[str, str]:
        return {
            "stt_cloud": f"{self.base_url}/openai/v1/audio/transcriptions",
            "stt_local": f"{self.base_url}/transcribe",
            "llm_cloud": f"{self.base_url}/v1/chat/completions",
            "llm_local": f"{self.base_url}/v1/chat/completions",
            "tts_cloud": f"{self.base_url}",
            "tts_local": f"{self.base_url}/synthesize",
        }

    def start(self, port: int = 0) -> int:
        if self._server is not None:
            return self.port
        suite = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: Any) -> None:  # noqa: A003
                return

            def _send(self, code: int, content_type: str, payload: bytes) -> None:
                self.send_response(code)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(payload)))
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(payload)

            def _record(self, method: str, path: str, body: bytes, status: int, summary: str) -> None:
                text = body.decode("utf-8", errors="ignore")
                uuid_leak = bool(UUID_RE.search(text))
                secret_leak = any(sec in text for sec in suite.known_secrets)
                with suite._lock:
                    suite.records.append(
                        StubRequestRecord(
                            method=method,
                            path=path,
                            body_bytes=len(body),
                            status=status,
                            raw_uuid_leaked=uuid_leak,
                            secret_seen_in_body=secret_leak,
                            summary=summary,
                        )
                    )

            def do_GET(self) -> None:  # noqa: N802
                path = urlparse(self.path).path
                if suite.behavior.delay_ms > 0:
                    time.sleep(suite.behavior.delay_ms / 1000.0)
                forced = suite.behavior.force_status.get(path)
                if forced:
                    self._record("GET", path, b"", forced, f"forced HTTP {forced}")
                    self._send(forced, "application/json", json.dumps({"error": f"forced {forced}"}).encode("utf-8"))
                    return
                if path in ("/v1/models", "/openai/v1/models"):
                    if self.headers.get("xi-api-key"):
                        payload = json.dumps([{"model_id": m} for m in suite.behavior.tts_models]).encode("utf-8")
                    else:
                        payload = json.dumps({"data": [{"id": m} for m in suite.behavior.llm_models]}).encode("utf-8")
                    self._record("GET", path, b"", 200, "catalog models")
                    self._send(200, "application/json", payload)
                elif path == "/v2/voices":
                    payload = json.dumps(
                        {"voices": [{"voice_id": vid, "name": vname} for vid, vname in suite.behavior.voices]}
                    ).encode("utf-8")
                    self._record("GET", path, b"", 200, "elevenlabs voices")
                    self._send(200, "application/json", payload)
                elif path == "/v1/user/subscription":
                    payload = json.dumps(
                        {"character_count": suite.behavior.quota_count, "character_limit": suite.behavior.quota_limit}
                    ).encode("utf-8")
                    self._record("GET", path, b"", 200, "elevenlabs quota")
                    self._send(200, "application/json", payload)
                else:
                    self._record("GET", path, b"", 404, "not found")
                    self._send(404, "application/json", b'{"error":"not_found"}')

            def do_POST(self) -> None:  # noqa: N802
                path = urlparse(self.path).path
                length = int(self.headers.get("Content-Length", "0") or 0)
                body = self.rfile.read(min(max(length, 0), 4 * 1024 * 1024))
                if suite.behavior.delay_ms > 0:
                    time.sleep(suite.behavior.delay_ms / 1000.0)

                stage_key = (
                    "stt"
                    if path in ("/openai/v1/audio/transcriptions", "/transcribe")
                    else "llm"
                    if path.endswith("/chat/completions")
                    else "tts"
                    if path.startswith("/v1/text-to-speech/") or path == "/synthesize"
                    else path
                )
                forced = suite.behavior.force_status.get(path) or suite.behavior.force_status.get(stage_key)
                if forced:
                    self._record("POST", path, body, forced, f"forced HTTP {forced}")
                    self._send(forced, "application/json", json.dumps({"error": f"forced {forced}"}).encode("utf-8"))
                    return

                if path == "/openai/v1/audio/transcriptions":
                    payload = json.dumps({"text": suite.behavior.stt_transcript}, ensure_ascii=False).encode("utf-8")
                    self._record("POST", path, body, 200, f"groq stt -> {suite.behavior.stt_transcript[:40]}")
                    self._send(200, "application/json; charset=utf-8", payload)
                elif path == "/transcribe":
                    payload = suite.behavior.stt_transcript.encode("utf-8")
                    self._record("POST", path, body, 200, f"vosk stt -> {suite.behavior.stt_transcript[:40]}")
                    self._send(200, "text/plain; charset=utf-8", payload)
                elif path.endswith("/chat/completions"):
                    decoded = body.decode("utf-8", errors="ignore")
                    is_probe = "яблоко" in decoded.lower()
                    reply = "яблоко" if is_probe else suite.behavior.llm_reply_ru
                    payload = json.dumps(
                        {
                            "choices": [{"message": {"role": "assistant", "content": reply}}],
                            "usage": {
                                "prompt_tokens": suite.behavior.prompt_tokens,
                                "completion_tokens": suite.behavior.completion_tokens,
                            },
                        },
                        ensure_ascii=False,
                    ).encode("utf-8")
                    self._record("POST", path, body, 200, f"llm reply probe={is_probe}")
                    self._send(200, "application/json; charset=utf-8", payload)
                elif path.startswith("/v1/text-to-speech/"):
                    self._record("POST", path, body, 200, "elevenlabs pcm_16000")
                    self._send(200, "application/octet-stream", suite._tts_pcm16)
                elif path == "/synthesize":
                    self._record("POST", path, body, 200, "piper wav")
                    self._send(200, "audio/wav", suite._tts_wav)
                else:
                    self._record("POST", path, body, 404, "unknown post path")
                    self._send(404, "application/json", b'{"error":"not_found"}')

        # Strictly loopback 127.0.0.1 only.
        self._server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        self._server.daemon_threads = True
        self._thread = threading.Thread(target=self._server.serve_forever, name="borya-qa-stubs", daemon=True)
        self._thread.start()
        return self.port

    def snapshot_records(self) -> list[StubRequestRecord]:
        with self._lock:
            return list(self.records)

    def clear_records(self) -> None:
        with self._lock:
            self.records.clear()

    def stop(self) -> None:
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None
        if self._thread is not None:
            self._thread.join(timeout=2)
            self._thread = None

    def __enter__(self) -> "CloudStubSuite":
        self.start()
        return self

    def __exit__(self, *_args: Any) -> None:
        self.stop()
