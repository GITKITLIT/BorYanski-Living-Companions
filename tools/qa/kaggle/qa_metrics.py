"""Pure-Python screenshot verification, animation frame strips, image diffing, and resource telemetry."""

from __future__ import annotations

import os
import re
import struct
import subprocess
import time
import zlib
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

PNG_SIG = b"\x89PNG\r\n\x1a\n"


@dataclass(frozen=True)
class ImageStats:
    path: str
    width: int
    height: int
    bit_depth: int
    color_type: int
    non_black_ratio: float
    mean_luma: float
    std_luma: float
    is_usable_frame: bool

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


@dataclass(frozen=True)
class ImageDiff:
    baseline_path: str
    candidate_path: str
    width: int
    height: int
    mean_abs_diff: float
    changed_pixel_ratio: float
    diff_png_path: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def decode_png_rgb(path: Path) -> tuple[int, int, int, int, bytes]:
    """Decode an 8-bit PNG (RGB/RGBA/Grayscale) purely with stdlib zlib + struct."""
    data = Path(path).read_bytes()
    if not data.startswith(PNG_SIG) or len(data) < 33:
        raise ValueError(f"Not a valid PNG file: {path}")

    pos = 8
    width = height = bit_depth = color_type = 0
    idat = bytearray()
    palette: list[tuple[int, int, int]] = []

    while pos + 8 <= len(data):
        length = struct.unpack(">I", data[pos : pos + 4])[0]
        ctype = data[pos + 4 : pos + 8]
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, comp, filt, interlace = struct.unpack(">IIBBBBB", chunk)
            if comp != 0 or filt != 0 or interlace != 0 or bit_depth != 8:
                raise ValueError(f"Unsupported PNG encoding ({bit_depth}-bit interlace={interlace}): {path}")
        elif ctype == b"PLTE":
            palette = [(chunk[i], chunk[i + 1], chunk[i + 2]) for i in range(0, len(chunk) - 2, 3)]
        elif ctype == b"IDAT":
            idat.extend(chunk)
        elif ctype == b"IEND":
            break

    if width <= 0 or height <= 0:
        raise ValueError(f"Empty PNG dimensions in {path}")
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(color_type)
    if channels is None:
        raise ValueError(f"Unsupported PNG color type {color_type} in {path}")

    raw = zlib.decompress(bytes(idat))
    stride = width * channels
    prev = bytearray(stride)
    rgb = bytearray(width * height * 3)
    src = 0
    dst = 0

    for _y in range(height):
        ftype = raw[src]
        src += 1
        row = bytearray(raw[src : src + stride])
        src += stride
        if ftype == 1:
            for i in range(channels, stride):
                row[i] = (row[i] + row[i - channels]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                a = row[i - channels] if i >= channels else 0
                row[i] = (row[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = row[i - channels] if i >= channels else 0
                b = prev[i]
                c = prev[i - channels] if i >= channels else 0
                row[i] = (row[i] + _paeth(a, b, c)) & 0xFF
        elif ftype != 0:
            raise ValueError(f"Unknown PNG scanline filter {ftype}")

        if color_type == 2:
            rgb[dst : dst + width * 3] = row
            dst += width * 3
        elif color_type == 6:
            for x in range(0, stride, 4):
                rgb[dst : dst + 3] = row[x : x + 3]
                dst += 3
        elif color_type == 0:
            for x in range(stride):
                v = row[x]
                rgb[dst] = v
                rgb[dst + 1] = v
                rgb[dst + 2] = v
                dst += 3
        elif color_type == 4:
            for x in range(0, stride, 2):
                v = row[x]
                rgb[dst] = v
                rgb[dst + 1] = v
                rgb[dst + 2] = v
                dst += 3
        elif color_type == 3:
            for x in range(stride):
                r, g, b = palette[row[x]] if row[x] < len(palette) else (0, 0, 0)
                rgb[dst] = r
                rgb[dst + 1] = g
                rgb[dst + 2] = b
                dst += 3
        prev = row

    return width, height, bit_depth, color_type, bytes(rgb)


def encode_png_rgb(width: int, height: int, rgb: bytes) -> bytes:
    """Encode an 8-bit RGB byte buffer into a PNG purely with stdlib zlib + struct."""
    if len(rgb) != width * height * 3:
        raise ValueError("RGB buffer length does not match width * height * 3")

    def chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    raw = bytearray()
    stride = width * 3
    for y in range(height):
        raw.append(0)
        start = y * stride
        raw.extend(rgb[start : start + stride])

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"".join([PNG_SIG, chunk(b"IHDR", ihdr), chunk(b"IDAT", zlib.compress(bytes(raw), level=6)), chunk(b"IEND", b"")])


def analyze_png(path: Path) -> ImageStats:
    """Inspect decoded screenshot for black/solid blank screens."""
    width, height, bit_depth, color_type, rgb = decode_png_rgb(path)
    total = width * height
    # Sample step keeps analysis fast even on 1920x1080 frames.
    step = max(1, total // 16384)
    lumas: list[float] = []
    non_black = 0
    for px in range(0, total, step):
        off = px * 3
        r, g, b = rgb[off], rgb[off + 1], rgb[off + 2]
        luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
        lumas.append(luma)
        if r > 6 or g > 6 or b > 6:
            non_black += 1
    n = len(lumas)
    mean_l = sum(lumas) / n
    var_l = sum((v - mean_l) ** 2 for v in lumas) / n
    std_l = var_l ** 0.5
    non_black_ratio = non_black / n
    usable = width >= 320 and height >= 240 and non_black_ratio > 0.05 and std_l > 2.0
    return ImageStats(
        path=str(path),
        width=width,
        height=height,
        bit_depth=bit_depth,
        color_type=color_type,
        non_black_ratio=round(non_black_ratio, 4),
        mean_luma=round(mean_l, 2),
        std_luma=round(std_l, 2),
        is_usable_frame=usable,
    )


def _resize_nn(width: int, height: int, rgb: bytes, new_w: int, new_h: int) -> bytes:
    out = bytearray(new_w * new_h * 3)
    for y in range(new_h):
        sy = (y * height) // new_h
        for x in range(new_w):
            sx = (x * width) // new_w
            so = (sy * width + sx) * 3
            do = (y * new_w + x) * 3
            out[do : do + 3] = rgb[so : so + 3]
    return bytes(out)


def build_frame_strip_png(frames: list[Path], out_path: Path, *, thumb_width: int = 320, gap: int = 6) -> Path:
    """Stitch sequential frames into a single horizontal PNG contact sheet for animation verification."""
    if not frames:
        raise ValueError("Need at least one frame to build a strip")
    decoded = [decode_png_rgb(Path(f)) for f in frames]
    w0, h0, _, _, _ = decoded[0]
    thumb_h = max(48, int(round(h0 * (thumb_width / w0))))
    thumbs = [_resize_nn(w, h, rgb, thumb_width, thumb_h) for w, h, _, _, rgb in decoded]
    total_w = len(thumbs) * thumb_width + max(0, len(thumbs) - 1) * gap
    canvas = bytearray([28, 25, 24] * (total_w * thumb_h))
    for idx, t in enumerate(thumbs):
        x_off = idx * (thumb_width + gap)
        for y in range(thumb_h):
            s_row = y * thumb_width * 3
            d_row = (y * total_w + x_off) * 3
            canvas[d_row : d_row + thumb_width * 3] = t[s_row : s_row + thumb_width * 3]
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(encode_png_rgb(total_w, thumb_h, bytes(canvas)))
    return out_path


def compare_pngs(baseline: Path, candidate: Path, *, diff_out: Path | None = None, threshold: int = 12) -> ImageDiff:
    """Compare two PNG frames (resizing candidate if dimensions differ) and optionally write an amplified diff PNG."""
    bw, bh, _, _, brgb = decode_png_rgb(baseline)
    cw, ch, _, _, crgb = decode_png_rgb(candidate)
    if (cw, ch) != (bw, bh):
        crgb = _resize_nn(cw, ch, crgb, bw, bh)

    total = bw * bh
    total_abs = 0
    changed = 0
    diff_buf = bytearray(total * 3) if diff_out is not None else None
    for i in range(0, total * 3, 3):
        dr = abs(brgb[i] - crgb[i])
        dg = abs(brgb[i + 1] - crgb[i + 1])
        db = abs(brgb[i + 2] - crgb[i + 2])
        delta = dr + dg + db
        total_abs += delta
        is_changed = max(dr, dg, db) > threshold
        if is_changed:
            changed += 1
        if diff_buf is not None:
            if is_changed:
                diff_buf[i] = 255
                diff_buf[i + 1] = max(0, 180 - dr)
                diff_buf[i + 2] = 64
            else:
                diff_buf[i] = brgb[i] // 3
                diff_buf[i + 1] = brgb[i + 1] // 3
                diff_buf[i + 2] = brgb[i + 2] // 3

    saved_diff: str | None = None
    if diff_out is not None and diff_buf is not None:
        diff_out.parent.mkdir(parents=True, exist_ok=True)
        diff_out.write_bytes(encode_png_rgb(bw, bh, bytes(diff_buf)))
        saved_diff = str(diff_out)

    return ImageDiff(
        baseline_path=str(baseline),
        candidate_path=str(candidate),
        width=bw,
        height=bh,
        mean_abs_diff=round(total_abs / (total * 3), 3),
        changed_pixel_ratio=round(changed / total, 4),
        diff_png_path=saved_diff,
    )


def sample_process_stats(pids: dict[str, int]) -> dict[str, Any]:
    """Read CPU % / RSS MB from /proc on Linux (or tasklist fallback on Windows) without external packages."""
    stats: dict[str, Any] = {"timestamp": time.time(), "processes": {}}
    for name, pid in pids.items():
        if not pid or pid <= 0:
            continue
        status_path = Path(f"/proc/{pid}/status")
        stat_path = Path(f"/proc/{pid}/stat")
        if status_path.is_file() and stat_path.is_file():
            rss_kb = 0
            for line in status_path.read_text(errors="ignore").splitlines():
                if line.startswith("VmRSS:"):
                    rss_kb = int(line.split()[1])
                    break
            parts = stat_path.read_text(errors="ignore").split()
            ticks = int(parts[13]) + int(parts[14]) if len(parts) > 15 else 0
            stats["processes"][name] = {"pid": pid, "rss_mb": round(rss_kb / 1024, 1), "cpu_ticks": ticks}
        elif os.name == "nt":
            try:
                out = subprocess.check_output(
                    ["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"], text=True, timeout=5
                ).strip()
                stats["processes"][name] = {"pid": pid, "raw": out[:120]}
            except Exception:
                pass
    return stats


def parse_tick_query_output(lines: list[str]) -> dict[str, float]:
    """Extract MSPT / TPS metrics from vanilla `/tick query` server log lines."""
    joined = "\n".join(lines)
    mspt_match = re.search(r"(?:Average time per tick|tick time).*?:\s*([0-9]+(?:\.[0-9]+)?)\s*ms", joined, re.I)
    p95_match = re.search(r"(?:P95|95th percentile).*?:\s*([0-9]+(?:\.[0-9]+)?)\s*ms", joined, re.I)
    target_tps = re.search(r"Target tick rate:\s*([0-9]+(?:\.[0-9]+)?)", joined, re.I)
    result: dict[str, float] = {}
    if mspt_match:
        mspt = float(mspt_match.group(1))
        result["avg_mspt"] = mspt
        result["estimated_tps"] = round(min(20.0, 1000.0 / max(mspt, 0.001)), 2)
    if p95_match:
        result["p95_mspt"] = float(p95_match.group(1))
    if target_tps:
        result["target_tps"] = float(target_tps.group(1))
    return result
