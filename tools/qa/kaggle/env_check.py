"""P0/P2 environment capability and platform compliance verification."""

from __future__ import annotations

import hashlib
import os
import platform
import shutil
import socket
import subprocess
import sys
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

ORIGINAL_MOD_SHA256 = "b7fbebdf49763d0272e445049c8b7d3add13c35e3fb15f7c3b860263282d7f31"
MINECRAFT_VERSION = "1.21.1"
FABRIC_LOADER_VERSION = "0.20.1"
FABRIC_API_VERSION = "0.116.15+1.21.1"
MCPFABRIC_VERSION = "1.0.1"


class ComplianceError(ValueError):
    """Raised when an operation violates platform rules, safety policy, or authorization boundaries."""


@dataclass(frozen=True)
class ToolStatus:
    present: bool
    detail: str


@dataclass
class EnvironmentReport:
    platform_system: str
    machine: str
    is_kaggle: bool
    cpu_count: int
    ram_total_mb: int
    disk_free_mb: int
    working_dir: str
    tools: dict[str, ToolStatus] = field(default_factory=dict)
    compliance_notes: list[str] = field(default_factory=list)
    blockers: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "platform_system": self.platform_system,
            "machine": self.machine,
            "is_kaggle": self.is_kaggle,
            "cpu_count": self.cpu_count,
            "ram_total_mb": self.ram_total_mb,
            "disk_free_mb": self.disk_free_mb,
            "working_dir": self.working_dir,
            "tools": {k: asdict(v) for k, v in self.tools.items()},
            "compliance_notes": list(self.compliance_notes),
            "blockers": list(self.blockers),
        }


def is_kaggle_runtime() -> bool:
    return bool(os.environ.get("KAGGLE_KERNEL_RUN_TYPE") or Path("/kaggle/working").is_dir())


def _detect_ram_mb() -> int:
    meminfo = Path("/proc/meminfo")
    if meminfo.is_file():
        for line in meminfo.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("MemTotal:"):
                kb = int(line.split()[1])
                return kb // 1024
    if os.name == "nt":
        try:
            import ctypes

            class MEMORYSTATUSEX(ctypes.Structure):
                _fields_ = [
                    ("dwLength", ctypes.c_ulong),
                    ("dwMemoryLoad", ctypes.c_ulong),
                    ("ullTotalPhys", ctypes.c_ulonglong),
                    ("ullAvailPhys", ctypes.c_ulonglong),
                    ("ullTotalPageFile", ctypes.c_ulonglong),
                    ("ullAvailPageFile", ctypes.c_ulonglong),
                    ("ullTotalVirtual", ctypes.c_ulonglong),
                    ("ullAvailVirtual", ctypes.c_ulonglong),
                    ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
                ]

            stat = MEMORYSTATUSEX()
            stat.dwLength = ctypes.sizeof(stat)
            if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(stat)):
                return int(stat.ullTotalPhys // (1024 * 1024))
        except Exception:
            pass
    return 0


def _probe_cmd(cmd: list[str]) -> ToolStatus:
    exe = shutil.which(cmd[0])
    if not exe:
        return ToolStatus(False, f"{cmd[0]} not found on PATH")
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=8)
        out = (proc.stdout or proc.stderr or "").strip().splitlines()
        first = out[0] if out else exe
        return ToolStatus(proc.returncode == 0, first[:140])
    except Exception as exc:
        return ToolStatus(False, f"{cmd[0]} probe failed: {exc}")


def check_internet(host: str = "meta.fabricmc.net", port: int = 443, timeout: float = 3.0) -> ToolStatus:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return ToolStatus(True, f"reachable ({host}:{port})")
    except OSError as exc:
        return ToolStatus(False, f"unreachable ({host}:{port}): {exc}")


def check_terms_compliance(
    *,
    private_notebook: bool = True,
    loopback_only: bool = True,
    public_vnc_or_tunnel: bool = False,
    external_paid_apis: bool = False,
    bypass_minecraft_auth: bool = False,
    original_jar_path: Path | None = None,
    original_jar_authorized: bool = False,
) -> list[str]:
    """Enforce P0/P2/P8/P9 Kaggle Terms, AUP, Mojang auth, and copyright guardrails."""
    if not private_notebook:
        raise ComplianceError("Kaggle QA Notebook must remain private unless explicitly authorized by the user.")
    if public_vnc_or_tunnel:
        raise ComplianceError("Public VNC, public game servers, proxies, and external tunnels are forbidden.")
    if not loopback_only:
        raise ComplianceError("Test servers, MCPFabric, and HTTP stubs must bind strictly to loopback 127.0.0.1.")
    if external_paid_apis:
        raise ComplianceError("Paid external STT/LLM/TTS API calls are blocked; use local loopback HTTP stubs.")
    if bypass_minecraft_auth:
        raise ComplianceError("Minecraft auth bypass for online-mode=true or untrusted launchers are forbidden.")
    if original_jar_path is not None:
        if not original_jar_authorized:
            raise ComplianceError(
                "Original mcfriend-1.0.0.jar may not be transferred/used in cloud without explicit user permission."
            )
        p = Path(original_jar_path)
        if not p.is_file():
            raise ComplianceError(f"Authorized original JAR not found: {p}")
        digest = hashlib.sha256(p.read_bytes()).hexdigest()
        if digest != ORIGINAL_MOD_SHA256:
            raise ComplianceError(f"Original JAR SHA-256 mismatch: expected {ORIGINAL_MOD_SHA256}, got {digest}")

    return [
        "Kaggle Terms/AUP scope: single-account private interactive analysis/AI-companion QA on CPU; "
        "no public servers, no multi-accounting, no tunnels/VNC, no unattended CI farming.",
        "Loopback isolation: game test servers and MCPFabric bind strictly to 127.0.0.1 with requireAuth=true.",
        "Cloud AI safety: Groq/OpenAI/ElevenLabs calls are routed only to local loopback HTTP stubs.",
    ]


def check_environment(work_dir: Path | str | None = None, check_network: bool = False) -> EnvironmentReport:
    """Inspect OS, hardware quotas, Java, Xvfb, Mesa, audio, ffmpeg, and platform constraints."""
    work = Path(work_dir or (Path("/kaggle/working") if Path("/kaggle/working").is_dir() else Path.cwd())).resolve()
    work.mkdir(parents=True, exist_ok=True)
    disk = shutil.disk_usage(work)
    kaggle = is_kaggle_runtime()
    system = platform.system()
    machine = platform.machine()
    report = EnvironmentReport(
        platform_system=system,
        machine=machine,
        is_kaggle=kaggle,
        cpu_count=os.cpu_count() or 1,
        ram_total_mb=_detect_ram_mb(),
        disk_free_mb=int(disk.free // (1024 * 1024)),
        working_dir=str(work),
    )
    report.tools["java"] = _probe_cmd(["java", "-version"])
    report.tools["git"] = _probe_cmd(["git", "--version"])
    report.tools["python"] = _probe_cmd([sys.executable, "--version"])
    report.tools["node"] = _probe_cmd(["node", "--version"])
    report.tools["xvfb"] = ToolStatus(shutil.which("Xvfb") is not None, shutil.which("Xvfb") or "missing (apt: xvfb)")
    report.tools["glxinfo"] = _probe_cmd(["glxinfo", "-B"])
    report.tools["xwininfo"] = ToolStatus(
        shutil.which("xwininfo") is not None, shutil.which("xwininfo") or "missing (apt: x11-utils)"
    )
    report.tools["xdotool"] = ToolStatus(
        shutil.which("xdotool") is not None, shutil.which("xdotool") or "optional if ctypes libXtst present"
    )
    report.tools["ffmpeg"] = _probe_cmd(["ffmpeg", "-version"])
    report.tools["pactl"] = ToolStatus(
        shutil.which("pactl") is not None, shutil.which("pactl") or "missing (apt: pulseaudio-utils)"
    )
    if check_network:
        report.tools["internet"] = check_internet()

    report.compliance_notes.extend(check_terms_compliance())
    if system != "Linux":
        report.blockers.append(
            f"Xvfb + Linux Mesa headless pipeline targets Linux (current OS: {system}); "
            "portable headless client QA runs on Kaggle or a dedicated Linux host."
        )
    if kaggle:
        report.compliance_notes.append(
            "Kaggle Notebook notice: Terms of Use restrict compute to personal/internal non-commercial ML & research; "
            "keep workloads short, interactive, single-account, CPU-first, and archive portable scripts for standalone Linux."
        )
    if report.disk_free_mb < 3500:
        report.blockers.append(f"Low free disk space ({report.disk_free_mb} MB < 3500 MB recommended for MC + Gradle)")
    return report
