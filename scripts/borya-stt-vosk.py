#!/usr/bin/env python3
"""Serve a locally installed Vosk model for Borya's client microphone input."""

import argparse
import json
import socket
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from time import monotonic

from vosk import KaldiRecognizer, Model, SetLogLevel


RATE = 16_000
LIMIT = RATE * 2 * 8
MAX_TEXT = 512


def recognize(model, pcm):
    recognizer = KaldiRecognizer(model, RATE)
    segments = []
    for start in range(0, len(pcm), 4000):
        if recognizer.AcceptWaveform(bytes(pcm[start:start + 4000])):
            segments.append(json.loads(recognizer.Result())["text"])
    segments.append(json.loads(recognizer.FinalResult())["text"])
    return " ".join(filter(None, segments))[:MAX_TEXT].encode("utf-8")


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(2)
        super().setup()

    def log_message(self, *_args):
        pass

    def do_POST(self):
        if self.path != "/transcribe":
            self.respond(404)
            return
        if self.headers.get("Transfer-Encoding") or self.headers.get("Content-Type") != "application/octet-stream":
            self.respond(415)
            return
        lengths = self.headers.get_all("Content-Length", [])
        if len(lengths) != 1 or not lengths[0].isascii() or not lengths[0].isdigit() or len(lengths[0]) > 6:
            self.respond(400)
            return
        length = int(lengths[0])
        if length <= 0 or length > LIMIT or length % 2:
            self.respond(400)
            return
        pcm = bytearray(length)
        try:
            offset = 0
            deadline = monotonic() + 2
            with memoryview(pcm) as buffer:
                while offset < length:
                    remaining = deadline - monotonic()
                    if remaining <= 0:
                        self.respond(408)
                        return
                    self.connection.settimeout(remaining)
                    read = self.rfile.readinto1(buffer[offset:])
                    if read == 0:
                        self.respond(400)
                        return
                    offset += read
            self.connection.settimeout(2)
            self.respond(200, recognize(self.server.model, pcm))
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            self.close_connection = True
        finally:
            pcm[:] = bytes(length)

    def respond(self, status, body=b""):
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--port", default=5001, type=int)
    options = parser.parse_args()
    if not options.model.is_dir():
        parser.error("--model must be an existing, unpacked Vosk model directory")
    if not 1 <= options.port <= 65535:
        parser.error("--port must be between 1 and 65535")
    SetLogLevel(-1)
    model = Model(model_path=str(options.model.resolve()))
    with HTTPServer(("127.0.0.1", options.port), Handler) as server:
        server.model = model
        print(f"Borya STT is listening on 127.0.0.1:{options.port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
