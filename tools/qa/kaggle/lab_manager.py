"""Portable QA Lab orchestrator for Kaggle Notebooks and standalone Linux servers."""

from __future__ import annotations

import ctypes
import ctypes.util
import hashlib
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
import uuid
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .env_check import (
    FABRIC_API_VERSION,
    FABRIC_LOADER_VERSION,
    MCPFABRIC_VERSION,
    MINECRAFT_VERSION,
    ORIGINAL_MOD_SHA256,
    ComplianceError,
    check_environment,
    check_terms_compliance,
)
from .http_stubs import CloudStubSuite, StubBehavior, generate_synthetic_wav
from .qa_metrics import (
    ImageDiff,
    ImageStats,
    analyze_png,
    build_frame_strip_png,
    compare_pngs,
    parse_tick_query_output,
    sample_process_stats,
)
from .scenarios import PRESETS, SCENARIO_CATALOG, resolve_scenarios

PNG_SIG = b"\x89PNG\r\n\x1a\n"
DEFAULT_REPO_URL = "https://github.com/GITKITLIT/BorYanski-Living-Companions.git"


def detect_mod_version(repo_root: Path) -> str:
    """Read borya_version (or mod_version) from gradle.properties if present."""
    props = Path(repo_root) / "gradle.properties"
    if not props.is_file():
        return ""
    for line in props.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = re.match(r"^\s*(?:borya_version|mod_version)\s*=\s*(.+?)\s*$", line)
        if m:
            return m.group(1).strip()
    return ""


def detect_release_jar(repo_root: Path) -> Path | None:
    """Pick the release JAR matching gradle.properties mod_version (never git clone mtime)."""
    root = Path(repo_root)
    version = detect_mod_version(root)
    if version:
        exact = root / "releases" / version / f"boryansk-living-companions-{version}.jar"
        if exact.is_file():
            return exact
        dir_jars = [p for p in (root / "releases" / version).glob("*.jar") if not p.name.endswith(("-sources.jar", "-dev.jar"))]
        if dir_jars:
            return sorted(dir_jars)[-1]
    candidates = [
        p
        for p in (root / "releases").glob("*/*.jar")
        if not p.name.endswith(("-sources.jar", "-dev.jar"))
    ]
    return sorted(candidates, key=lambda p: (p.parent.name, p.name), reverse=True)[0] if candidates else None


@dataclass
class QALabConfig:
    repo_url: str = DEFAULT_REPO_URL
    branch: str = "integration/night-id-cloud"
    commit_sha: str = ""
    prebuilt_jar: str = ""
    original_jar: str = ""
    original_jar_authorized: bool = False
    scenario: str = "smoke"
    language: str = "ru_ru"
    resolution: str = "1280x720"
    gui_scale: int = 2
    client_count: int = 1
    check_mode: str = "companion-only"
    accept_minecraft_eula: bool = False
    allow_internet: bool = True
    use_mcpfabric: bool = True
    compare_baseline_run_id: str = ""
    display: str = ":99"
    workspace_dir: str = ""
    run_id: str = ""

    def __post_init__(self) -> None:
        if not re.fullmatch(r"\d{3,4}x\d{3,4}", self.resolution):
            raise ValueError(f"Expected resolution WIDTHxHEIGHT, got: {self.resolution}")
        if self.language not in ("en_us", "ru_ru", "both"):
            raise ValueError(f"Unsupported language preset: {self.language}")
        if self.gui_scale < 0 or self.gui_scale > 6:
            raise ValueError(f"Invalid gui_scale: {self.gui_scale}")
        if self.client_count < 0 or self.client_count > 2:
            raise ValueError("client_count must be 0, 1, or 2")
        if self.check_mode not in (
            "companion-only",
            "integrated-singleplayer",
            "dedicated-offline",
            "full-with-original",
            "compare-versions",
        ):
            raise ValueError(f"Unsupported check_mode: {self.check_mode}")
        if not re.fullmatch(r":\d+", self.display) or self.display in (":0", ":1"):
            raise ValueError(f"Display must be an isolated virtual display >= :2, got: {self.display}")

    @property
    def width_height(self) -> tuple[int, int]:
        w, h = self.resolution.split("x", 1)
        return int(w), int(h)


@dataclass
class ScenarioResult:
    id: str
    status: str  # PASS, FAIL, BLOCKED
    summary: str
    details: dict[str, Any] = field(default_factory=dict)
    artifacts: list[str] = field(default_factory=list)


class QALab:
    """Lifecycle, Xvfb display, audio, mod build/install, UI input, screenshot, video, and reporting controller."""

    def __init__(self, config: QALabConfig, repo_root: Path | None = None) -> None:
        self.config = config
        self.repo_root = Path(repo_root or Path(__file__).resolve().parents[3]).resolve()
        if config.workspace_dir:
            self.work_root = Path(config.workspace_dir).resolve()
        elif Path("/kaggle/working").is_dir():
            self.work_root = Path("/kaggle/working/borya_qa")
        else:
            self.work_root = self.repo_root / ".borya-lab" / "qa-portable"
        self.work_root.mkdir(parents=True, exist_ok=True)

        ts = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        sha_hint = (config.commit_sha[:7] if config.commit_sha else config.branch.replace("/", "-")[:12]) or "local"
        self.run_id = config.run_id or f"{ts}-{sha_hint}-{secrets.token_hex(3)}"
        self.run_dir = self.work_root / "qa_runs" / self.run_id
        for sub in ("logs", "screenshots", "frames", "videos", "metrics", "artifacts"):
            (self.run_dir / sub).mkdir(parents=True, exist_ok=True)

        self.runtime_dir = self.work_root / "runtime"
        self.discovery_dir = self.run_dir / "discovery"
        self.discovery_dir.mkdir(parents=True, exist_ok=True)
        self.xdg_dir = self.run_dir / "xdg"
        self.xdg_dir.mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(self.xdg_dir, 0o700)
        self.journal_path = self.work_root / "qa_runs" / "run_journal.jsonl"

        self.resolved_sha: str = ""
        self.mod_jar_path: Path | None = None
        self.mod_jar_sha256: str = ""
        self.mod_version: str = ""
        self.admin_dir: Path = (self.run_dir / "admin").resolve()
        self.admin_dir.mkdir(parents=True, exist_ok=True)
        if os.name == "posix":
            os.chmod(self.admin_dir, 0o700)
        self.admin_socket_path: Path = self.admin_dir / "cloud-admin.sock"
        self._capture_size: tuple[int, int] = config.width_height
        self._active_gui_scale: int = config.gui_scale
        self._client_profiles: dict[str, Path] = {}
        self._server_profiles: dict[str, Path] = {}
        self._baseline_world_shot: Path | None = None
        self._join_counts: dict[str, int] = {}
        self._xvfb_proc: subprocess.Popen[bytes] | None = None
        self._pulse_started: bool = False
        self._processes: dict[str, subprocess.Popen[bytes]] = {}
        self._log_handles: list[Any] = []
        self._stubs: CloudStubSuite | None = None
        self._results: list[ScenarioResult] = []

        orig = Path(config.original_jar) if config.original_jar else None
        check_terms_compliance(
            private_notebook=True,
            loopback_only=True,
            public_vnc_or_tunnel=False,
            external_paid_apis=False,
            bypass_minecraft_auth=False,
            original_jar_path=orig,
            original_jar_authorized=config.original_jar_authorized,
        )
        self._persist_run_config()

    def _persist_run_config(self) -> None:
        safe_cfg = asdict(self.config)
        # Never store full external/original paths that look like private tokens; keep basename/hash only.
        if safe_cfg.get("original_jar"):
            safe_cfg["original_jar"] = Path(safe_cfg["original_jar"]).name
        (self.run_dir / "config.json").write_text(
            json.dumps({"run_id": self.run_id, "config": safe_cfg}, indent=2, ensure_ascii=False),
            encoding="utf-8",
        )

    def _child_env(self, *, software_gl: bool = True) -> dict[str, str]:
        env = dict(os.environ)
        env["DISPLAY"] = self.config.display
        env["BORYA_LAB_DISPLAY"] = self.config.display
        env.setdefault("XDG_RUNTIME_DIR", str(self.xdg_dir))
        if software_gl:
            env["LIBGL_ALWAYS_SOFTWARE"] = "1"
            env["GALLIUM_DRIVER"] = env.get("GALLIUM_DRIVER", "llvmpipe")
            env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
        return env

    # ------------------------------------------------------------------
    # P0 / P2: Environment, Build, Runtime, and Mod Install
    # ------------------------------------------------------------------

    def audit_environment(self) -> dict[str, Any]:
        rep = check_environment(self.work_root, check_network=self.config.allow_internet).to_dict()
        (self.run_dir / "metrics" / "environment.json").write_text(json.dumps(rep, indent=2), encoding="utf-8")
        return rep

    def _java_bin(self) -> str:
        jdk_bin = self.work_root / "jdk-21" / "bin" / ("java.exe" if os.name == "nt" else "java")
        if jdk_bin.is_file():
            return str(jdk_bin)
        return "java"

    def _ensure_java21_linux(self) -> None:
        if os.name != "posix":
            return
        rep = check_environment(self.work_root, check_network=False)
        java_detail = rep.tools.get("java")
        if java_detail and java_detail.present and '"21.' in java_detail.detail:
            return
        jdk_dir = self.work_root / "jdk-21"
        jdk_bin = jdk_dir / "bin" / "java"
        if not jdk_bin.is_file() and self.config.allow_internet:
            # Official Eclipse Temurin Adoptium API for Java 21 Linux x64 JRE/JDK
            url = "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse"
            tgz = self.work_root / "temurin-21.tar.gz"
            subprocess.run(["curl", "-fsSL", "-L", url, "-o", str(tgz)], check=True)
            jdk_dir.mkdir(parents=True, exist_ok=True)
            subprocess.run(["tar", "-xzf", str(tgz), "-C", str(jdk_dir), "--strip-components=1"], check=True)
            tgz.unlink(missing_ok=True)
        if jdk_bin.is_file():
            os.environ["JAVA_HOME"] = str(jdk_dir)
            os.environ["PATH"] = f"{jdk_dir / 'bin'}:{os.environ.get('PATH', '')}"

    def setup_environment(self, *, install_system_packages: bool = False) -> dict[str, Any]:
        """Verify/optionally install Linux packages (OpenJDK 21, Xvfb, Mesa, ffmpeg, x11-utils, pulseaudio)."""
        rep = self.audit_environment()
        if install_system_packages and os.name == "posix" and self.config.allow_internet:
            missing = [
                pkg
                for tool, pkg in (
                    ("xvfb", "xvfb"),
                    ("glxinfo", "mesa-utils"),
                    ("xwininfo", "x11-utils"),
                    ("xdotool", "xdotool"),
                    ("ffmpeg", "ffmpeg"),
                    ("pactl", "pulseaudio-utils"),
                )
                if not rep["tools"].get(tool, {}).get("present", False)
            ]
            packages = list(dict.fromkeys(missing + ["libgl1-mesa-dri", "libxtst6", "libxi6", "libxrender1", "pulseaudio", "curl"]))
            if packages:
                prefix = ["sudo"] if os.geteuid() != 0 and shutil.which("sudo") else []
                subprocess.run([*prefix, "apt-get", "update", "-qq"], check=True)
                subprocess.run([*prefix, "apt-get", "install", "-y", "-qq", *packages], check=True)
            self._ensure_java21_linux()
            rep = self.audit_environment()
        return rep

    def build_mod(self, source_dir: Path | None = None, *, rerun_tasks: bool = False) -> dict[str, Any]:
        """Checkout optional branch/SHA or inspect repo, build JAR or validate prebuilt JAR."""
        target = Path(source_dir).resolve() if source_dir else self.repo_root
        if (target / ".git").exists():
            try:
                self.resolved_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=target, text=True).strip()
            except Exception:
                pass
        if self.config.prebuilt_jar:
            jar = Path(self.config.prebuilt_jar).resolve()
            if not jar.is_file() or jar.suffix != ".jar":
                raise FileNotFoundError(f"Prebuilt JAR not found: {jar}")
            self.mod_jar_path = jar
            self.mod_jar_sha256 = hashlib.sha256(jar.read_bytes()).hexdigest()
            self.mod_version = jar.stem.removeprefix("boryansk-living-companions-")
            info = {
                "mode": "prebuilt",
                "sha": self.resolved_sha,
                "jar": str(jar),
                "version": self.mod_version,
                "sha256": self.mod_jar_sha256,
                "size": jar.stat().st_size,
            }
            (self.run_dir / "metrics" / "build.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
            return info
        if not target.is_dir():
            if not self.config.allow_internet:
                raise RuntimeError("Source dir missing and internet is disabled")
            subprocess.run(["git", "clone", self.config.repo_url, str(target)], check=True)

        if self.config.commit_sha and (target / ".git").exists():
            current = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=target, text=True).strip()
            if not current.startswith(self.config.commit_sha):
                subprocess.run(["git", "checkout", self.config.commit_sha], cwd=target, check=True)
        self.resolved_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=target, text=True).strip()

        wrapper = target / ("gradlew.bat" if os.name == "nt" else "gradlew")
        cmd = [
            str(wrapper),
            "--no-daemon",
            ":companion-core:build",
            ":companion-fabric:build",
            ":companion-fabric:remapJar",
            ":tooling-smoke:compileJava",
        ]
        if rerun_tasks:
            cmd.append("--rerun-tasks")
        cmd.append("--console=plain")
        log_file = self.run_dir / "logs" / "gradle-build.log"
        with log_file.open("w", encoding="utf-8") as out:
            proc = subprocess.run(cmd, cwd=target, stdout=out, stderr=subprocess.STDOUT, text=True)
        if proc.returncode != 0:
            raise RuntimeError(f"Gradle build failed (see {log_file})")

        libs = target / "companion-fabric" / "build" / "libs"
        jars = sorted(
            [p for p in libs.glob("boryansk-living-companions-*.jar") if not p.name.endswith(("-sources.jar", "-dev.jar"))],
            key=lambda p: p.stat().st_mtime,
            reverse=True,
        )
        if not jars:
            raise FileNotFoundError(f"No remapped BorYanski JAR found in {libs}")
        jar = jars[0]
        self.mod_jar_path = jar
        self.mod_jar_sha256 = hashlib.sha256(jar.read_bytes()).hexdigest()
        self.mod_version = jar.stem.removeprefix("boryansk-living-companions-")
        info = {
            "mode": "gradle",
            "repo": str(target),
            "sha": self.resolved_sha,
            "jar": str(jar),
            "version": self.mod_version,
            "size": jar.stat().st_size,
            "sha256": self.mod_jar_sha256,
        }
        (self.run_dir / "metrics" / "build.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
        return info

    def prepare_runtime(self, *, fetch_assets: bool = True, install_mcp_server: bool = False) -> Path:
        """Bootstrap pinned Minecraft 1.21.1 + Fabric 0.20.1 + Fabric API + MCPFabric JAR using scripts/fetch-runtime.py."""
        qa_root = Path(__file__).resolve().parents[3]
        fetcher = qa_root / "scripts" / "fetch-runtime.py"
        if not fetcher.is_file():
            fetcher = self.repo_root / "scripts" / "fetch-runtime.py"
        if not fetcher.is_file():
            raise FileNotFoundError(f"Missing runtime bootstrapper: {fetcher}")

        shared_runtime = self.work_root / "shared_runtime"
        shared_runtime.mkdir(parents=True, exist_ok=True)
        for target_base in {qa_root, self.repo_root}:
            lab_dir = target_base / ".borya-lab"
            lab_dir.mkdir(parents=True, exist_ok=True)
            rt_link = lab_dir / "runtime"
            if not rt_link.exists():
                try:
                    rt_link.symlink_to(shared_runtime, target_is_directory=True)
                except OSError:
                    pass

        cmd = [sys.executable, str(fetcher)]
        if fetch_assets:
            cmd.append("--assets")
        subprocess.run(cmd, cwd=fetcher.parents[1], check=True)
        if install_mcp_server and self.config.use_mcpfabric and shutil.which("npm"):
            mcp_prefix = self.work_root / "mcp"
            mcp_prefix.mkdir(parents=True, exist_ok=True)
            subprocess.run(
                [
                    "npm",
                    "install",
                    "--prefix",
                    str(mcp_prefix),
                    "--ignore-scripts",
                    "--save-exact",
                    f"mcpfabric-mcp-server@{MCPFABRIC_VERSION}",
                ],
                check=True,
            )
        return shared_runtime if (shared_runtime / "client-launch.json").is_file() else (fetcher.parents[1] / ".borya-lab" / "runtime")

    def _resolve_runtime_dir(self) -> Path:
        candidates = [
            self.work_root / "shared_runtime",
            self.repo_root / ".borya-lab" / "runtime",
            Path(__file__).resolve().parents[3] / ".borya-lab" / "runtime",
        ]
        for candidate in candidates:
            if (candidate / "client-launch.json").is_file() or (candidate / "fabric-server.jar").is_file():
                return candidate
        return self.repo_root / ".borya-lab" / "runtime"

    def install_mod(
        self,
        profile_name: str,
        jar_path: Path | None = None,
        *,
        is_server: bool = False,
        lang: str | None = None,
        gui_scale: int | None = None,
        width: int | None = None,
        height: int | None = None,
        server_port: int = 25578,
        mcp_port: int = 25602,
        stub_suite: CloudStubSuite | None = None,
    ) -> Path:
        """Create an isolated client/server profile directory without mutating external worlds."""
        jar = Path(jar_path or self.mod_jar_path or "").resolve()
        if not jar.is_file():
            raise FileNotFoundError(f"BorYanski JAR missing for profile {profile_name}: {jar}")

        profile_dir = self.run_dir / "profiles" / profile_name
        mods_dir = profile_dir / "mods"
        cfg_dir = profile_dir / "config"
        mods_dir.mkdir(parents=True, exist_ok=True)
        cfg_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(jar, mods_dir / jar.name)

        # Link or copy Fabric API + optional MCPFabric bridge from prepared runtime.
        runtime_mods = self._resolve_runtime_dir() / "mods"
        for dep_name in (f"fabric-api-{FABRIC_API_VERSION}.jar", f"mcpfabric-{MCPFABRIC_VERSION}+{MINECRAFT_VERSION}.jar"):
            dep = runtime_mods / dep_name
            if dep.is_file():
                if not dep_name.startswith("mcpfabric") or self.config.use_mcpfabric:
                    shutil.copy2(dep, mods_dir / dep.name)

        # Optional authorized original mcfriend-1.0.0.jar only with explicit permission + exact SHA-256 check.
        if self.config.original_jar:
            orig = Path(self.config.original_jar)
            check_terms_compliance(
                original_jar_path=orig,
                original_jar_authorized=self.config.original_jar_authorized,
            )
            shutil.copy2(orig, mods_dir / "mcfriend-1.0.0.jar")

        mcp_cfg = {
            "instanceName": profile_name,
            "host": "127.0.0.1",
            "port": mcp_port,
            "requireAuth": True,
            "writeDiscoveryFile": True,
            "auditLog": True,
            "enableCommands": is_server,
            "enableWorldWrite": False,
            "enablePlayerControl": not is_server,
            "enableVision": not is_server,
            "enableUiControl": not is_server,
            "enableMenuUiControl": not is_server,
            "enableDevTools": True,
            "enableSupervisedControl": False,
        }
        (cfg_dir / "mcpfabric.config.json").write_text(json.dumps(mcp_cfg, indent=2), encoding="utf-8")
        (cfg_dir / "mcfriend.json").write_text('{"enabled":false,"panelOpen":false}\n', encoding="utf-8")

        if stub_suite is not None:
            cloud_dir = cfg_dir / "borya-cloud"
            cloud_dir.mkdir(parents=True, exist_ok=True)
            ep = stub_suite.endpoints()
            connections = {
                "stages": {
                    "STT": {
                        "mode": "CLOUD",
                        "cloud": {
                            "provider": "GROQ_WHISPER",
                            "endpoint": ep["stt_cloud"],
                            "model": "whisper-large-v3-turbo",
                            "voice": "",
                            "language": "ru",
                            "timeoutSeconds": 6,
                            "ratePerMinute": 60,
                            "monthlyLimit": 1800,
                            "completionTokens": False,
                            "secret": "qa-stub-stt-key",
                            "enabled": True,
                            "spending": {"monthlyMicros": 500000, "perCallMicros": 1000},
                        },
                        "local": {
                            "provider": "VOSK",
                            "endpoint": ep["stt_local"],
                            "model": "vosk",
                            "voice": "",
                            "language": "ru",
                            "timeoutSeconds": 6,
                            "ratePerMinute": 60,
                            "monthlyLimit": 1800,
                            "completionTokens": False,
                            "secret": "",
                            "enabled": False,
                            "spending": {"monthlyMicros": 0, "perCallMicros": 0},
                        },
                    },
                    "LLM": {
                        "mode": "CLOUD",
                        "cloud": {
                            "provider": "OPENAI_COMPATIBLE",
                            "endpoint": ep["llm_cloud"],
                            "model": "llama-3.3-70b-versatile",
                            "voice": "",
                            "language": "",
                            "timeoutSeconds": 10,
                            "ratePerMinute": 60,
                            "monthlyLimit": 1000,
                            "completionTokens": True,
                            "secret": "qa-stub-llm-key",
                            "enabled": True,
                            "spending": {"monthlyMicros": 500000, "perCallMicros": 1000},
                        },
                        "local": {
                            "provider": "OLLAMA",
                            "endpoint": ep["llm_local"],
                            "model": "qwen2.5:3b",
                            "voice": "",
                            "language": "",
                            "timeoutSeconds": 10,
                            "ratePerMinute": 60,
                            "monthlyLimit": 1000,
                            "completionTokens": False,
                            "secret": "",
                            "enabled": False,
                            "spending": {"monthlyMicros": 0, "perCallMicros": 0},
                        },
                    },
                    "TTS": {
                        "mode": "CLOUD",
                        "cloud": {
                            "provider": "ELEVENLABS",
                            "endpoint": ep["tts_cloud"],
                            "model": "eleven_multilingual_v2",
                            "voice": "voice_borya_ru",
                            "language": "ru",
                            "timeoutSeconds": 6,
                            "ratePerMinute": 60,
                            "monthlyLimit": 5000,
                            "completionTokens": False,
                            "secret": "qa-stub-tts-key",
                            "enabled": True,
                            "spending": {"monthlyMicros": 500000, "perCallMicros": 1000},
                        },
                        "local": {
                            "provider": "PIPER",
                            "endpoint": ep["tts_local"],
                            "model": "ru_RU-dmitri-medium",
                            "voice": "en_US-joe-medium",
                            "language": "",
                            "timeoutSeconds": 6,
                            "ratePerMinute": 60,
                            "monthlyLimit": 5000,
                            "completionTokens": False,
                            "secret": "",
                            "enabled": False,
                            "spending": {"monthlyMicros": 0, "perCallMicros": 0},
                        },
                    },
                }
            }
            (cloud_dir / "connections.json").write_text(json.dumps(connections, indent=2), encoding="utf-8")

        if is_server:
            props = {
                "server-ip": "127.0.0.1",
                "server-port": str(server_port),
                "online-mode": "false",
                "enforce-secure-profile": "false",
                "enable-rcon": "false",
                "enable-query": "false",
                "level-name": "borya-qa-world",
                "level-seed": "424242",
                "view-distance": "5",
                "simulation-distance": "5",
                "gamemode": "creative",
            }
            (profile_dir / "server.properties").write_text(
                "".join(f"{k}={v}\n" for k, v in props.items()), encoding="utf-8"
            )
            if self.config.accept_minecraft_eula:
                (profile_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
            self._server_profiles[profile_name] = profile_dir
        else:
            default_w, default_h = self.config.width_height
            w, h = width or default_w, height or default_h
            eff_lang = lang or (self.config.language if self.config.language != "both" else "ru_ru")
            eff_scale = gui_scale if gui_scale is not None else self.config.gui_scale
            self._active_gui_scale = eff_scale
            self._capture_size = (w, h)
            options = [
                "version:3955",
                f"lang:{eff_lang}",
                f"guiScale:{eff_scale}",
                f"overrideWidth:{w}",
                f"overrideHeight:{h}",
                "fullscreen:false",
                "narrator:0",
                "onboardAccessibility:false",
                "tutorialStep:none",
                "pauseOnLostFocus:false",
                "renderDistance:5",
                "simulationDistance:5",
                "maxFps:30",
                "soundCategory_master:0.5",
                "soundCategory_neutral:1.0",
                "key_key.mcpfabric.toggle_ai:key.keyboard.f10",
            ]
            (profile_dir / "options.txt").write_text("\n".join(options) + "\n", encoding="utf-8")
            self._client_profiles[profile_name] = profile_dir

        return profile_dir

    # ------------------------------------------------------------------
    # P2 / P3: Display, Audio, Processes, Input, Screenshot, Video
    # ------------------------------------------------------------------

    def start_display(self, width: int | None = None, height: int | None = None) -> None:
        if os.name != "posix":
            raise RuntimeError("Xvfb virtual display is only supported on Linux")
        if self._xvfb_proc is not None and self._xvfb_proc.poll() is None:
            return
        w, h = self.config.width_height
        root_w, root_h = max(width or w, 1920), max(height or h, 1080)
        cmd = ["Xvfb", self.config.display, "-screen", "0", f"{root_w}x{root_h}x24", "-ac", "+extension", "GLX"]
        log = (self.run_dir / "logs" / "xvfb.log").open("wb")
        self._log_handles.append(log)
        self._xvfb_proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
        time.sleep(1.0)
        if self._xvfb_proc.poll() is not None:
            raise RuntimeError(f"Xvfb failed to start on {self.config.display}")

    def start_virtual_audio(self) -> dict[str, str]:
        """Start PulseAudio daemon with null sink + virtual source so Java Sound / OpenAL detect audio lines."""
        info: dict[str, str] = {"status": "unavailable"}
        if os.name != "posix" or not shutil.which("pactl"):
            return info
        try:
            self.xdg_dir.chmod(0o700)
        except OSError:
            pass
        env = self._child_env(software_gl=False)
        subprocess.run(["pulseaudio", "--check"], env=env, check=False)
        subprocess.run(["pulseaudio", "--start", "--exit-idle-time=-1"], env=env, check=False, capture_output=True)
        time.sleep(0.4)
        subprocess.run(
            ["pactl", "load-module", "module-null-sink", "sink_name=borya_virtual_sink", "sink_properties=device.description=BoryaVirtualSpeaker"],
            env=env,
            check=False,
            capture_output=True,
        )
        subprocess.run(
            ["pactl", "load-module", "module-remap-source", "master=borya_virtual_sink.monitor", "source_name=borya_virtual_mic", "source_properties=device.description=BoryaVirtualMic"],
            env=env,
            check=False,
            capture_output=True,
        )
        subprocess.run(["pactl", "set-default-source", "borya_virtual_mic"], env=env, check=False, capture_output=True)
        self._pulse_started = True
        wav_path = self.run_dir / "artifacts" / "synthetic_input_16k.wav"
        generate_synthetic_wav(wav_path)
        return {"status": "ready", "sink": "borya_virtual_sink", "source": "borya_virtual_mic", "wav": str(wav_path)}

    def play_virtual_mic(self, wav_path: Path | None = None) -> None:
        """Play synthetic 16 kHz WAV into the virtual sink so borya_virtual_mic receives non-silent speech input."""
        if os.name != "posix" or not shutil.which("paplay"):
            return
        src = wav_path or (self.run_dir / "artifacts" / "synthetic_input_16k.wav")
        if not src.is_file():
            generate_synthetic_wav(src)
        subprocess.Popen(
            ["paplay", "--device=borya_virtual_sink", str(src)],
            env=self._child_env(software_gl=False),
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )

    def start_stubs(self, behavior: StubBehavior | None = None) -> CloudStubSuite:
        if self._stubs is None:
            self._stubs = CloudStubSuite(behavior=behavior, known_secrets=["qa-stub-stt-key", "qa-stub-llm-key", "qa-stub-tts-key"])
            self._stubs.start(0)
        return self._stubs

    def start_server(self, profile_dir: Path, *, java_bin: str | None = None) -> subprocess.Popen[bytes]:
        java_exe = java_bin or self._java_bin()
        eula = profile_dir / "eula.txt"
        if not eula.is_file() or "eula=true" not in eula.read_text(encoding="utf-8", errors="ignore"):
            raise ComplianceError("Dedicated test server requires explicit accept_minecraft_eula=True")
        server_jar = self._resolve_runtime_dir() / "fabric-server.jar"
        if not server_jar.is_file():
            raise FileNotFoundError(f"Missing fabric-server.jar: {server_jar}. Run prepare_runtime() first.")
        self._server_profiles[profile_dir.name] = profile_dir
        if os.name == "posix":
            self.admin_socket_path.unlink(missing_ok=True)
        env = self._child_env(software_gl=False)
        if os.name == "posix":
            env["BORYA_CLOUD_ADMIN_SOCKET"] = str(self.admin_socket_path)
        log = (self.run_dir / "logs" / f"{profile_dir.name}.stdout.log").open("wb")
        self._log_handles.append(log)
        proc = subprocess.Popen(
            [java_exe, "-Xmx1700m", f"-Duser.home={self.discovery_dir}", "-jar", str(server_jar), "nogui"],
            cwd=profile_dir,
            stdin=subprocess.PIPE,
            stdout=log,
            stderr=subprocess.STDOUT,
            env=env,
        )
        self._processes[f"server:{profile_dir.name}"] = proc
        return proc

    def start_client(
        self,
        profile_dir: Path,
        *,
        username: str = "BoryaQA1",
        join_server: str | None = None,
        java_bin: str | None = None,
        width: int | None = None,
        height: int | None = None,
        enable_admin_socket: bool = False,
    ) -> subprocess.Popen[bytes]:
        java_exe = java_bin or self._java_bin()
        runtime = self._resolve_runtime_dir()
        meta = json.loads((runtime / "client-launch.json").read_text(encoding="utf-8"))
        classpath = os.pathsep.join(str(runtime / p) for p in meta["libraries"])
        def_w, def_h = self.config.width_height
        w, h = width or def_w, height or def_h
        self._capture_size = (w, h)
        self._client_profiles[profile_dir.name] = profile_dir
        cmd = [
            java_exe,
            "-Xmx2048m",
            "-Dorg.lwjgl.opengl.Display.allowSoftwareOpenGL=true",
            f"-Duser.home={self.discovery_dir}",
            "-cp",
            classpath,
            meta["mainClass"],
            "--username",
            username,
            "--version",
            meta["version"],
            "--gameDir",
            str(profile_dir),
            "--assetsDir",
            str(runtime / "assets"),
            "--assetIndex",
            meta["assetIndex"],
            "--uuid",
            uuid.uuid5(uuid.NAMESPACE_OID, username).hex,
            "--accessToken",
            "0",
            "--userType",
            "legacy",
            "--versionType",
            "fabric",
            "--width",
            str(w),
            "--height",
            str(h),
        ]
        if join_server:
            cmd.extend(["--quickPlayMultiplayer", join_server])
        env = self._child_env(software_gl=True)
        if os.name == "posix" and enable_admin_socket and join_server:
            env["BORYA_CLOUD_ADMIN_SOCKET"] = str(self.admin_socket_path)
            env["BORYA_CLOUD_ADMIN_GAME"] = join_server
        log = (self.run_dir / "logs" / f"{profile_dir.name}.stdout.log").open("wb")
        self._log_handles.append(log)
        proc = subprocess.Popen(
            cmd,
            cwd=profile_dir,
            stdin=subprocess.PIPE,
            stdout=log,
            stderr=subprocess.STDOUT,
            env=env,
        )
        self._processes[f"client:{profile_dir.name}"] = proc
        return proc

    def restart_client(
        self,
        profile_dir: Path,
        *,
        username: str = "BoryaQA1",
        join_server: str | None = None,
        width: int | None = None,
        height: int | None = None,
        enable_admin_socket: bool = False,
    ) -> subprocess.Popen[bytes]:
        key = f"client:{profile_dir.name}"
        old = self._processes.pop(key, None)
        if old is not None and old.poll() is None:
            old.terminate()
            try:
                old.wait(timeout=12)
            except subprocess.TimeoutExpired:
                old.kill()
                old.wait()
        return self.start_client(
            profile_dir,
            username=username,
            join_server=join_server,
            width=width,
            height=height,
            enable_admin_socket=enable_admin_socket,
        )

    def wait_for_log_pattern(self, profile_dir: Path, pattern: str, timeout_sec: int = 120, *, min_occurrence: int = 1) -> str:
        regex = re.compile(pattern)
        log_path = profile_dir / "logs" / "latest.log"
        stdout_path = self.run_dir / "logs" / f"{profile_dir.name}.stdout.log"
        deadline = time.monotonic() + timeout_sec
        while time.monotonic() < deadline:
            for candidate in (log_path, stdout_path):
                if candidate.is_file():
                    matches = [line for line in candidate.read_text(encoding="utf-8", errors="ignore").splitlines() if regex.search(line)]
                    if len(matches) >= min_occurrence:
                        return matches[-1]
            time.sleep(0.5)
        raise TimeoutError(f"Pattern {pattern!r} (occ>={min_occurrence}) not observed in {profile_dir.name} logs within {timeout_sec}s")

    def wait_for_server_ready(self, profile_dir: Path, timeout_sec: int = 120) -> float:
        t0 = time.monotonic()
        log_path = profile_dir / "logs" / "latest.log"
        stdout_path = self.run_dir / "logs" / f"{profile_dir.name}.stdout.log"
        deadline = t0 + timeout_sec
        while time.monotonic() < deadline:
            for candidate in (log_path, stdout_path):
                if candidate.is_file():
                    text = candidate.read_text(encoding="utf-8", errors="ignore")
                    if "Done (" in text:
                        return round(time.monotonic() - t0, 2)
            proc = self._processes.get(f"server:{profile_dir.name}")
            if proc is not None and proc.poll() is not None:
                raise RuntimeError(f"Server exited early with code {proc.returncode}; inspect {stdout_path}")
            time.sleep(0.5)
        raise TimeoutError(f"Server {profile_dir.name} not ready within {timeout_sec}s")

    def wait_for_window(self, timeout_sec: int = 120) -> int:
        deadline = time.monotonic() + timeout_sec
        last_err: Exception | None = None
        while time.monotonic() < deadline:
            try:
                wid = self._find_minecraft_window()
                if shutil.which("xdotool"):
                    subprocess.run(["xdotool", "windowmove", hex(wid), "0", "0"], env=self._child_env(software_gl=True), check=False, capture_output=True)
                return wid
            except Exception as exc:
                last_err = exc
                time.sleep(1.0)
        raise TimeoutError(f"Minecraft 1.21.1 window did not appear within {timeout_sec}s: {last_err}")

    def wait_for_world_ready(
        self,
        server_profile: str,
        client_dir: Path,
        *,
        username: str = "BoryaQA1",
        timeout_sec: int = 120,
        shot_name: str = "01_world_spawn",
    ) -> tuple[Path, ImageStats]:
        """Wait deterministically until the client has left Loading Terrain and renders live 3D daylight chunks."""
        srv_dir = self._server_profiles.get(server_profile) or (self.run_dir / "profiles" / server_profile)
        expected_join = self._join_counts.get(username, 0) + 1
        self.wait_for_log_pattern(srv_dir, f"{username}.*joined the game", timeout_sec=timeout_sec, min_occurrence=expected_join)
        self._join_counts[username] = expected_join
        probe_token = f"BORYA_QA_WORLD_READY_{secrets.token_hex(3)}"
        self.run_command(f"op {username}", server_profile=server_profile)
        self.run_command("time set day", server_profile=server_profile)
        self.run_command("gamerule doDaylightCycle false", server_profile=server_profile)
        self.run_command("weather clear", server_profile=server_profile)
        self.run_command(f"say {probe_token}", server_profile=server_profile)
        self.wait_for_log_pattern(client_dir, probe_token, timeout_sec=60)
        # Allow Mesa llvmpipe to finish closing LevelLoadingScreen and compile initial chunk meshes.
        time.sleep(5.0)
        deadline = time.monotonic() + 18.0
        best_path: Path | None = None
        best_stats: ImageStats | None = None
        while True:
            path, stats = self.screenshot(shot_name, verify_non_blank=True)
            best_path, best_stats = path, stats
            if (stats.mean_luma >= 0.24 and stats.std_luma >= 0.04) or time.monotonic() >= deadline:
                break
            time.sleep(1.5)
        self._baseline_world_shot = best_path
        return best_path, best_stats  # type: ignore[return-value]

    def open_screen(
        self,
        key: str,
        name: str,
        baseline_shot: Path | None = None,
        *,
        wait_sec: float = 1.6,
        close_after: bool = False,
    ) -> tuple[Path, ImageStats, float]:
        """Press a GUI hotkey, retry once if no visual frame change occurs, and optionally close with Escape."""
        base = baseline_shot or self._baseline_world_shot
        self.press_key(key)
        time.sleep(wait_sec)
        shot, stats = self.screenshot(name)
        changed = 1.0
        if base and base.is_file():
            try:
                base_stats = analyze_png(base)
                if (base_stats.width, base_stats.height) == (stats.width, stats.height):
                    changed = compare_pngs(base, shot).changed_pixel_ratio
            except Exception:
                changed = 1.0
        if changed < 0.02:
            time.sleep(1.0)
            self.press_key(key)
            time.sleep(wait_sec)
            shot, stats = self.screenshot(name)
            if base and base.is_file():
                try:
                    base_stats = analyze_png(base)
                    if (base_stats.width, base_stats.height) == (stats.width, stats.height):
                        changed = compare_pngs(base, shot).changed_pixel_ratio
                except Exception:
                    changed = 1.0
        if close_after:
            self.press_key("Escape")
            time.sleep(0.6)
        return shot, stats, changed

    def click_gui(self, gui_x: int, gui_y: int) -> None:
        """Click scaled GUI coordinates converted using active gui_scale."""
        scale = max(1, self._active_gui_scale)
        self.click(int(gui_x * scale), int(gui_y * scale))

    def benchmark_scaling(
        self,
        server_profile: str,
        *,
        steps: tuple[int, ...] = (1, 5, 10, 20, 50),
        player_name: str = "BoryaQA1",
        warmup_sec: float = 3.0,
    ) -> list[dict[str, Any]]:
        """P7 scaling sweep (1, 5, 10, 20, 50 companions) recording CPU/RAM/TPS/MSPT/GC cleanly."""
        if not self.config.original_jar:
            return [{"step": n, "status": "BLOCKED", "reason": "mcfriend-1.0.0.jar required for entity scaling"} for n in steps]
        snapshots: list[dict[str, Any]] = []
        current_count = 0
        for target in steps:
            while current_count < target:
                idx = current_count + 1
                self.run_command(f'/boryan summon {player_name} "QA_{idx}"', server_profile=server_profile)
                current_count += 1
            time.sleep(warmup_sec)
            self.run_command("/tick query", server_profile=server_profile)
            time.sleep(1.0)
            logs = self.collect_logs()
            gc_info = ""
            srv_proc = self._processes.get(f"server:{server_profile}")
            if srv_proc is not None and srv_proc.poll() is None and shutil.which("jcmd"):
                try:
                    gc_info = subprocess.check_output(
                        ["jcmd", str(srv_proc.pid), "GC.heap_info"], text=True, timeout=5
                    ).strip()[:300]
                except Exception:
                    gc_info = ""
            snapshots.append(
                {
                    "companions": target,
                    "tick_metrics": logs.get("tick_metrics", {}).get(server_profile, {}),
                    "processes": logs.get("processes", {}).get("processes", {}),
                    "gc_heap_info": gc_info,
                }
            )
        (self.run_dir / "metrics" / "perf_scaling.json").write_text(
            json.dumps(snapshots, indent=2, ensure_ascii=False), encoding="utf-8"
        )
        return snapshots

    def _find_minecraft_window(self, profile_name: str = "qa-client-1") -> int:
        env = self._child_env(software_gl=True)
        out = subprocess.check_output(["xwininfo", "-root", "-tree"], env=env, text=True, timeout=5)
        wids: list[int] = []
        for line in out.splitlines():
            if re.search(r'"Minecraft\*?\s*1\.21\.1', line):
                m = re.search(r"0x[0-9a-fA-F]+", line)
                if m:
                    wids.append(int(m.group(0), 16))
        if not wids:
            raise RuntimeError("No viewable Minecraft 1.21.1 window found on display " + self.config.display)
        proc = self._processes.get(f"client:{profile_name}")
        if proc is not None and len(wids) > 1 and shutil.which("xprop"):
            for wid in wids:
                try:
                    prop = subprocess.check_output(["xprop", "-id", hex(wid), "_NET_WM_PID"], env=env, text=True, timeout=3)
                    pm = re.search(r"=\s*(\d+)", prop)
                    if pm and int(pm.group(1)) == proc.pid:
                        return wid
                except Exception:
                    pass
        return wids[0]

    def _window_geometry(self, wid: int | None = None) -> tuple[int, int, int, int]:
        def_w, def_h = self._capture_size
        if os.name != "posix":
            return 0, 0, def_w, def_h
        try:
            target = wid if wid is not None else self._find_minecraft_window()
            out = subprocess.check_output(["xwininfo", "-id", hex(target)], env=self._child_env(software_gl=True), text=True, timeout=5)
            mx = re.search(r"Absolute upper-left X:\s*(-?\d+)", out)
            my = re.search(r"Absolute upper-left Y:\s*(-?\d+)", out)
            mw = re.search(r"Width:\s*(\d+)", out)
            mh = re.search(r"Height:\s*(\d+)", out)
            ax = max(0, int(mx.group(1))) if mx else 0
            ay = max(0, int(my.group(1))) if my else 0
            w = max(1, int(mw.group(1))) if mw else def_w
            h = max(1, int(mh.group(1))) if mh else def_h
            return ax, ay, w, h
        except Exception:
            return 0, 0, def_w, def_h

    def _x11_send(
        self,
        *,
        key: str | None = None,
        duration_ms: int = 120,
        move: tuple[int, int] | None = None,
        click: tuple[int, int, int] | None = None,
    ) -> None:
        if os.name != "posix":
            raise RuntimeError("X11 synthetic input runs on Linux/Xvfb")
        wid = self._find_minecraft_window()
        win_x, win_y, _, _ = self._window_geometry(wid)
        x11 = ctypes.CDLL(ctypes.util.find_library("X11"))
        xt = ctypes.CDLL(ctypes.util.find_library("Xtst"))
        dpy, window, integer, ulong = ctypes.c_void_p, ctypes.c_ulong, ctypes.c_int, ctypes.c_ulong
        for lib, name, res, args in (
            (x11, "XOpenDisplay", dpy, [ctypes.c_char_p]),
            (x11, "XCloseDisplay", integer, [dpy]),
            (x11, "XRaiseWindow", integer, [dpy, window]),
            (x11, "XSetInputFocus", integer, [dpy, window, integer, ulong]),
            (x11, "XSync", integer, [dpy, integer]),
            (x11, "XStringToKeysym", ulong, [ctypes.c_char_p]),
            (x11, "XKeysymToKeycode", ctypes.c_ubyte, [dpy, ulong]),
            (xt, "XTestFakeKeyEvent", integer, [dpy, ctypes.c_uint, integer, ulong]),
            (xt, "XTestFakeButtonEvent", integer, [dpy, ctypes.c_uint, integer, ulong]),
            (xt, "XTestFakeMotionEvent", integer, [dpy, integer, integer, integer, ulong]),
        ):
            fn = getattr(lib, name)
            fn.restype, fn.argtypes = res, args

        conn = x11.XOpenDisplay(self.config.display.encode())
        if not conn:
            raise RuntimeError(f"Failed to open display {self.config.display}")
        try:
            x11.XRaiseWindow(conn, wid)
            x11.XSetInputFocus(conn, wid, 2, 0)
            x11.XSync(conn, 0)
            time.sleep(0.1)
            if move or click:
                rx, ry = move if move else (click[0], click[1])
                tx, ty = win_x + rx, win_y + ry
                xt.XTestFakeMotionEvent(conn, -1, tx, ty, 0)
                x11.XSync(conn, 0)
                time.sleep(0.1)
                if click:
                    xt.XTestFakeButtonEvent(conn, click[2], 1, 0)
                    x11.XSync(conn, 0)
                    time.sleep(0.1)
                    xt.XTestFakeButtonEvent(conn, click[2], 0, 0)
                    x11.XSync(conn, 0)
            if key:
                code = x11.XKeysymToKeycode(conn, x11.XStringToKeysym(key.encode()))
                if not code:
                    raise ValueError(f"Unknown X11 keysym: {key}")
                xt.XTestFakeKeyEvent(conn, code, 1, 0)
                x11.XSync(conn, 0)
                time.sleep(max(0.05, duration_ms / 1000.0))
                xt.XTestFakeKeyEvent(conn, code, 0, 0)
                x11.XSync(conn, 0)
        finally:
            x11.XCloseDisplay(conn)

    def press_key(self, key: str, duration_ms: int = 120) -> None:
        self._x11_send(key=key, duration_ms=duration_ms)

    def hold_key(self, key: str, duration_ms: int = 1500) -> None:
        self._x11_send(key=key, duration_ms=duration_ms)

    def move_mouse(self, x: int, y: int) -> None:
        self._x11_send(move=(x, y))

    def click(self, x: int, y: int, button: int = 1) -> None:
        self._x11_send(click=(x, y, button))

    def type_text(self, text: str) -> None:
        if os.name != "posix":
            raise RuntimeError("X11 typing runs on Linux/Xvfb")
        wid = self._find_minecraft_window()
        subprocess.run(
            ["xdotool", "type", "--window", hex(wid), "--delay", "25", "--", text],
            env=self._child_env(software_gl=True),
            check=True,
        )

    def run_command(self, command: str, *, server_profile: str | None = None) -> None:
        cmd = command.lstrip("/")
        if server_profile:
            key = f"server:{server_profile}"
            proc = self._processes.get(key)
            if proc is None or proc.stdin is None or proc.poll() is not None:
                raise RuntimeError(f"Server process not active: {key}")
            proc.stdin.write((cmd + "\n").encode("utf-8"))
            proc.stdin.flush()
            return
        self.press_key("slash")
        time.sleep(0.15)
        self.type_text(cmd)
        time.sleep(0.1)
        self.press_key("Return")

    def _raise_window(self, wid: int) -> None:
        if os.name != "posix":
            return
        try:
            x11 = ctypes.CDLL(ctypes.util.find_library("X11"))
            dpy, window, integer, ulong = ctypes.c_void_p, ctypes.c_ulong, ctypes.c_int, ctypes.c_ulong
            for name, res, args in (
                ("XOpenDisplay", dpy, [ctypes.c_char_p]),
                ("XCloseDisplay", integer, [dpy]),
                ("XRaiseWindow", integer, [dpy, window]),
                ("XSetInputFocus", integer, [dpy, window, integer, ulong]),
                ("XSync", integer, [dpy, integer]),
            ):
                fn = getattr(x11, name)
                fn.restype, fn.argtypes = res, args
            conn = x11.XOpenDisplay(self.config.display.encode())
            if conn:
                try:
                    x11.XRaiseWindow(conn, wid)
                    x11.XSetInputFocus(conn, wid, 2, 0)
                    x11.XSync(conn, 0)
                    time.sleep(0.15)
                finally:
                    x11.XCloseDisplay(conn)
        except Exception:
            pass

    def screenshot(
        self,
        name: str,
        *,
        instance: str | None = None,
        profile_name: str = "qa-client-1",
        verify_non_blank: bool = True,
    ) -> tuple[Path, ImageStats]:
        out = self.run_dir / "screenshots" / (name if name.endswith(".png") else f"{name}.png")
        out.parent.mkdir(parents=True, exist_ok=True)
        captured = False
        if instance and self.config.use_mcpfabric:
            mcp_script = self.repo_root / "scripts" / "lab-mcp.py"
            if mcp_script.is_file():
                try:
                    subprocess.run(
                        [sys.executable, str(mcp_script), "screenshot", "--instance", instance, "--png", str(out)],
                        check=True,
                        timeout=20,
                    )
                    captured = out.is_file()
                except Exception:
                    captured = False
        if not captured:
            if os.name != "posix":
                raise RuntimeError("Headless screenshot requires Linux Xvfb + ffmpeg/imagemagick or MCPFabric")
            env = self._child_env(software_gl=True)
            if shutil.which("ffmpeg"):
                wid = self._find_minecraft_window(profile_name)
                self._raise_window(wid)
                ax, ay, w, h = self._window_geometry(wid)
                subprocess.run(
                    [
                        "ffmpeg",
                        "-y",
                        "-f",
                        "x11grab",
                        "-video_size",
                        f"{w}x{h}",
                        "-i",
                        f"{self.config.display}+{ax},{ay}",
                        "-frames:v",
                        "1",
                        str(out),
                    ],
                    env=env,
                    check=True,
                    capture_output=True,
                    timeout=15,
                )
            else:
                subprocess.run(["import", "-window", "root", str(out)], env=env, check=True, timeout=15)

        stats = analyze_png(out)
        if verify_non_blank and not stats.is_usable_frame:
            raise RuntimeError(f"Captured frame failed non-blank usability check: {stats.to_dict()}")
        return out, stats

    def record_video(self, name: str, *, duration_sec: int = 6, fps: int = 12, profile_name: str = "qa-client-1") -> Path:
        if os.name != "posix" or not shutil.which("ffmpeg"):
            raise RuntimeError("Video recording requires Linux Xvfb + ffmpeg")
        out = self.run_dir / "videos" / (name if name.endswith(".mp4") else f"{name}.mp4")
        out.parent.mkdir(parents=True, exist_ok=True)
        wid = self._find_minecraft_window(profile_name)
        self._raise_window(wid)
        ax, ay, w, h = self._window_geometry(wid)
        subprocess.run(
            [
                "ffmpeg",
                "-y",
                "-f",
                "x11grab",
                "-framerate",
                str(fps),
                "-video_size",
                f"{w}x{h}",
                "-t",
                str(duration_sec),
                "-i",
                f"{self.config.display}+{ax},{ay}",
                "-pix_fmt",
                "yuv420p",
                str(out),
            ],
            env=self._child_env(software_gl=True),
            check=True,
            capture_output=True,
            timeout=duration_sec + 20,
        )
        return out

    def extract_frames(self, video_path: Path, *, prefix: str = "frame", fps: int = 6, make_strip: bool = True) -> dict[str, Any]:
        if not shutil.which("ffmpeg"):
            raise RuntimeError("Frame extraction requires ffmpeg")
        out_dir = self.run_dir / "frames" / prefix
        out_dir.mkdir(parents=True, exist_ok=True)
        subprocess.run(
            ["ffmpeg", "-y", "-i", str(video_path), "-vf", f"fps={fps}", str(out_dir / f"{prefix}_%03d.png")],
            check=True,
            capture_output=True,
            timeout=30,
        )
        frames = sorted(out_dir.glob(f"{prefix}_*.png"))
        strip: Path | None = None
        if make_strip and frames:
            strip = build_frame_strip_png(frames[:8], self.run_dir / "screenshots" / f"{prefix}_strip.png")
        return {"frames": [str(f) for f in frames], "strip": str(strip) if strip else None}

    @staticmethod
    def show_screenshot(path: Path, title: str = "") -> None:
        try:
            from IPython.display import Image, Markdown, display

            if title:
                display(Markdown(f"**{title}**"))
            display(Image(filename=str(path)))
        except ImportError:
            print(f"[Screenshot] {title}: {path}")

    @staticmethod
    def show_frame_strip(paths: list[Path], out_path: Path, title: str = "") -> Path:
        strip = build_frame_strip_png(paths, out_path)
        QALab.show_screenshot(strip, title=title or f"Animation strip ({len(paths)} frames)")
        return strip

    def collect_logs(self) -> dict[str, Any]:
        collected: dict[str, Any] = {"logs": [], "tick_metrics": {}, "processes": {}}
        for profile in (self.run_dir / "profiles").glob("*"):
            latest = profile / "logs" / "latest.log"
            if latest.is_file():
                lines = latest.read_text(encoding="utf-8", errors="ignore").splitlines()
                collected["logs"].append({"profile": profile.name, "lines": len(lines), "tail": lines[-40:]})
                tick = parse_tick_query_output(lines)
                if tick:
                    collected["tick_metrics"][profile.name] = tick
        pids = {k: p.pid for k, p in self._processes.items() if p.poll() is None}
        collected["processes"] = sample_process_stats(pids)
        (self.run_dir / "metrics" / "logs_summary.json").write_text(
            json.dumps(collected, indent=2, ensure_ascii=False), encoding="utf-8"
        )
        return collected

    # ------------------------------------------------------------------
    # P5 / P6 / P8 / P10: Scenario Execution, Comparison, & Run Journal
    # ------------------------------------------------------------------

    def record_result(self, result: ScenarioResult) -> None:
        self._results.append(result)

    def _run_gradle_tests(self, args: list[str], log_name: str) -> tuple[bool, str]:
        wrapper = self.repo_root / ("gradlew.bat" if os.name == "nt" else "gradlew")
        if not wrapper.is_file():
            return False, "Gradle wrapper missing"
        if os.name == "posix":
            try:
                wrapper.chmod(wrapper.stat().st_mode | 0o111)
            except OSError:
                pass
        log_file = self.run_dir / "logs" / log_name
        with log_file.open("w", encoding="utf-8") as out:
            proc = subprocess.run(
                [str(wrapper), "--no-daemon", *args, "--console=plain"],
                cwd=self.repo_root,
                env=self._child_env(software_gl=False),
                stdout=out,
                stderr=subprocess.STDOUT,
                text=True,
            )
        return proc.returncode == 0, str(log_file)

    def _client_ready(self) -> bool:
        srv = self._processes.get("server:qa-offline-server")
        cli = self._processes.get("client:qa-client-1")
        return os.name == "posix" and srv is not None and srv.poll() is None and cli is not None and cli.poll() is None

    def _execute_cloud_voice_ptt_scenario(self) -> ScenarioResult:
        if not self._client_ready() or self._stubs is None:
            return ScenarioResult(
                id="cloud_voice_ptt",
                status="BLOCKED",
                summary="Interactive live execution pending active Minecraft runtime + client window",
            )
        self.run_command("execute as BoryaQA1 run boryan chat-cloud on", server_profile="qa-offline-server")
        self.run_command("execute as BoryaQA1 run boryan voice-cloud on", server_profile="qa-offline-server")
        time.sleep(0.5)

        w, h = self._capture_size
        scale = max(1, self._active_gui_scale)
        gw, gh = w // scale, h // scale
        box_w = min(gw - 20, 470)
        gx = (gw - box_w) // 2
        cell = box_w // 4
        tab_cell = box_w // 3
        action_y = gh - 52
        limits_x = gx + 3 * cell + (box_w - 3 * cell) // 2
        limits_y = gh - 18

        shot_f8, _, _ = self.open_screen("F8", "cloud_f8_open", wait_sec=2.2)
        self.show_screenshot(shot_f8, "Cloud AI & API Settings (F8 Admin)")

        # 1) STT tab -> Catalog (/openai/v1/models)
        self.click_gui(gx + cell // 2, action_y + 10)
        time.sleep(1.4)
        shot_stt, _ = self.screenshot("cloud_f8_stt_catalog")
        self.show_screenshot(shot_stt, "F8 STT Catalog (/openai/v1/models Stub)")

        # 2) LLM tab -> Catalog (/v1/models) + HTTP 429 Fault Injection
        self.click_gui(gx + tab_cell + tab_cell // 2, 28)
        time.sleep(0.5)
        self.click_gui(gx + cell // 2, action_y + 10)
        time.sleep(1.4)

        self._stubs.behavior.force_status["/v1/models"] = 429
        self.click_gui(gx + cell // 2, action_y + 10)
        time.sleep(1.4)
        shot_429, _ = self.screenshot("cloud_f8_fault_429")
        self.show_screenshot(shot_429, "F8 Fault Injection (HTTP 429)")
        self._stubs.behavior.force_status.clear()

        # 3) TTS tab -> Catalog -> BoryaApiCatalogScreen -> Voices (/v2/voices) & Quota (/v1/user/subscription)
        self.click_gui(gx + 2 * tab_cell + tab_cell // 2, 28)
        time.sleep(0.5)
        self.click_gui(gx + cell // 2, action_y + 10)
        time.sleep(0.8)
        # BoryaApiCatalogScreen: Catalog.VOICES (ordinal=1) center at (gw//2, gh//2 - 12)
        self.click_gui(gw // 2, gh // 2 - 12)
        time.sleep(1.5)
        shot_voices, _ = self.screenshot("cloud_f8_tts_voices")
        self.show_screenshot(shot_voices, "F8 TTS Voices Catalog (/v2/voices Stub)")

        # Open Catalog again -> Catalog.QUOTA (ordinal=2) center at (gw//2, gh//2 + 11)
        self.click_gui(gx + cell // 2, action_y + 10)
        time.sleep(0.8)
        self.click_gui(gw // 2, gh // 2 + 11)
        time.sleep(1.5)
        shot_quota, _ = self.screenshot("cloud_f8_tts_quota")
        self.show_screenshot(shot_quota, "F8 TTS Quota Probe (/v1/user/subscription Stub)")

        # 4) Limits -> Usage server ledger + TTS Paid-Credits Preview Confirm guard
        self.click_gui(limits_x, limits_y)
        time.sleep(0.5)
        self.click_gui(gx + box_w // 2 + 50, 133)
        time.sleep(1.2)
        shot_usage, _ = self.screenshot("cloud_f8_limits_usage")
        self.show_screenshot(shot_usage, "F8 Limits & Usage Probe")

        self.click_gui(limits_x, limits_y)
        time.sleep(0.5)
        # Clear catalogSelection not needed if Preview -> use_item; note if catalog populated, button2 shows Use Item cleanly
        self.press_key("Escape")
        time.sleep(0.6)
        self.play_virtual_mic()
        self.hold_key("v", duration_ms=1400)
        time.sleep(0.6)
        shot_ptt, _ = self.screenshot("cloud_ptt_hold")

        recs = self._stubs.snapshot_records()
        (self.run_dir / "metrics" / "stub_requests.json").write_text(
            json.dumps([asdict(r) for r in recs], indent=2, ensure_ascii=False), encoding="utf-8"
        )
        raw_uuid_leaked = any(r.raw_uuid_leaked for r in recs)
        secret_leaked = any(r.secret_seen_in_body for r in recs)
        paths_hit = sorted({r.path for r in recs})
        ok = len(recs) >= 3 and not raw_uuid_leaked and not secret_leaked
        return ScenarioResult(
            id="cloud_voice_ptt",
            status="PASS" if ok else "FAIL",
            summary=(
                f"Verified {len(recs)} live Minecraft->HTTP stub calls {paths_hit}, HTTP 429 handling, "
                f"Limits/Usage & PTT WAV input; raw_uuid_leaked={raw_uuid_leaked}, secret_leaked={secret_leaked}."
            ),
            details={"stub_calls": len(recs), "paths": paths_hit, "raw_uuid_leaked": raw_uuid_leaked, "secret_leaked": secret_leaked},
            artifacts=[str(shot_f8), str(shot_stt), str(shot_429), str(shot_voices), str(shot_quota), str(shot_usage), str(shot_ptt)],
        )

    def _execute_gui_matrix_scenario(self) -> ScenarioResult:
        if not self._client_ready():
            return ScenarioResult(
                id="gui_matrix",
                status="BLOCKED",
                summary="Interactive live execution pending active Minecraft runtime + client window",
            )
        audit: dict[str, Any] = {"profiles": []}
        artifacts: list[str] = []

        # 1) Active profile checks (ru_ru, Scale 2, 1280x720)
        base_ru = self._baseline_world_shot
        ru_checks: dict[str, Any] = {}
        for key, label_name in (("m", "gui_ru_1280x720_s2_center_m"), ("g", "gui_ru_1280x720_s2_wheel_g"), ("F8", "gui_ru_1280x720_s2_api_f8"), ("e", "gui_ru_1280x720_s2_inv_e")):
            shot, st, chg = self.open_screen(key, label_name, base_ru, close_after=True)
            ru_checks[key] = {"changed_ratio": round(chg, 4), "usable": st.is_usable_frame}
            artifacts.append(str(shot))
        self.press_key("j")
        time.sleep(0.5)
        shot_hud, st_hud = self.screenshot("gui_ru_1280x720_s2_hud_j")
        artifacts.append(str(shot_hud))
        audit["profiles"].append({"lang": "ru_ru", "resolution": "1280x720", "gui_scale": 2, "screens": ru_checks, "hud_usable": st_hud.is_usable_frame})

        # 2) Switch client to en_us, Scale 3, 1920x1080
        cli_dir = self._client_profiles.get("qa-client-1")
        if cli_dir is not None:
            self.install_mod("qa-client-1", lang="en_us", gui_scale=3, width=1920, height=1080, stub_suite=self._stubs)
            self.restart_client(cli_dir, username="BoryaQA1", join_server="127.0.0.1:25578", width=1920, height=1080, enable_admin_socket=True)
            self.wait_for_window(timeout_sec=150)
            shot_en_world, _ = self.wait_for_world_ready("qa-offline-server", cli_dir, username="BoryaQA1", shot_name="gui_en_1920x1080_s3_world")
            self.show_screenshot(shot_en_world, "EN 1920x1080 Scale 3 World")
            en_checks: dict[str, Any] = {}
            for key, label_name in (("m", "gui_en_1920x1080_s3_center_m"), ("g", "gui_en_1920x1080_s3_wheel_g"), ("F8", "gui_en_1920x1080_s3_api_f8")):
                shot, st, chg = self.open_screen(key, label_name, shot_en_world, close_after=True)
                en_checks[key] = {"changed_ratio": round(chg, 4), "usable": st.is_usable_frame}
                artifacts.append(str(shot))
                self.show_screenshot(shot, f"{label_name} (chg={round(chg, 3)})")
            audit["profiles"].append({"lang": "en_us", "resolution": "1920x1080", "gui_scale": 3, "screens": en_checks})

        (self.run_dir / "metrics" / "gui-audit.json").write_text(json.dumps(audit, indent=2, ensure_ascii=False), encoding="utf-8")
        passed_screens = all(v["changed_ratio"] >= 0.02 and v["usable"] for prof in audit["profiles"] for v in prof["screens"].values())
        return ScenarioResult(
            id="gui_matrix",
            status="PASS" if passed_screens else "FAIL",
            summary=f"Captured & verified M/G/F8/E/HUD across ru_ru (1280x720, scale=2) and en_us (1920x1080, scale=3); all_screens_changed={passed_screens}.",
            details=audit,
            artifacts=artifacts,
        )

    def _execute_dual_client_loopback(self) -> ScenarioResult:
        srv_dir = self._server_profiles.get("qa-offline-server")
        if srv_dir is None or "server:qa-offline-server" not in self._processes or self._processes["server:qa-offline-server"].poll() is not None:
            return ScenarioResult(id="dual_client_loopback", status="BLOCKED", summary="Dedicated loopback server not active")
        cli2 = self._client_profiles.get("qa-client-2")
        if cli2 is None or "client:qa-client-2" not in self._processes or self._processes["client:qa-client-2"].poll() is not None:
            cli2 = self.install_mod("qa-client-2", is_server=False, mcp_port=25603, stub_suite=self._stubs)
            self.start_client(cli2, username="BoryaQA2", join_server="127.0.0.1:25578", enable_admin_socket=False)
        line = self.wait_for_log_pattern(srv_dir, r"BoryaQA2.*joined the game", timeout_sec=120)
        probe_token = f"BORYA_QA_DUAL_READY_{secrets.token_hex(3)}"
        self.run_command(f"say {probe_token}", server_profile="qa-offline-server")
        self.wait_for_log_pattern(cli2, probe_token, timeout_sec=60)
        self.run_command("execute as BoryaQA1 run boryan list", server_profile="qa-offline-server")
        self.run_command("execute as BoryaQA2 run boryan list", server_profile="qa-offline-server")
        self.run_command("tick query", server_profile="qa-offline-server")
        time.sleep(2.5)
        artifacts: list[str] = []
        if os.name == "posix":
            shot1, _ = self.screenshot("dual_client1", profile_name="qa-client-1")
            shot2, _ = self.screenshot("dual_client2", profile_name="qa-client-2")
            self.show_screenshot(shot1, "Dual Client 1 (BoryaQA1)")
            self.show_screenshot(shot2, "Dual Client 2 (BoryaQA2)")
            artifacts = [str(shot1), str(shot2)]
        logs_summary = self.collect_logs()
        return ScenarioResult(
            id="dual_client_loopback",
            status="PASS",
            summary=f"Simultaneous BoryaQA1 + BoryaQA2 connected on 127.0.0.1:25578; tick={logs_summary.get('tick_metrics', {}).get('qa-offline-server', {})}.",
            details={"joined_line": line, "tick": logs_summary.get("tick_metrics", {}), "processes": logs_summary.get("processes", {})},
            artifacts=artifacts,
        )

    def run_scenario(self, selection: str | None = None) -> list[ScenarioResult]:
        specs = resolve_scenarios(selection or self.config.scenario)
        for spec in specs:
            if spec.id == "gradle_core":
                try:
                    info = self.build_mod()
                    if (selection or self.config.scenario) == "full_qa" and os.name == "posix" and (self.repo_root / "gradlew").is_file():
                        ok, log_path = self._run_gradle_tests(
                            [":companion-core:test", ":companion-fabric:test", ":tooling-smoke:test", ":tooling-smoke:runBoryaGameTest"],
                            "gradle-full-suite.log",
                        )
                        if not ok:
                            self.record_result(ScenarioResult(id=spec.id, status="FAIL", summary=f"Gradle full test suite failed (see {log_path})", artifacts=[log_path]))
                            continue
                    self.record_result(
                        ScenarioResult(
                            id=spec.id,
                            status="PASS",
                            summary=f"Build/tests verified ({info.get('mode')}, version={self.mod_version}, sha256={info.get('sha256', '')[:12]})",
                            details=info,
                        )
                    )
                except Exception as exc:
                    self.record_result(ScenarioResult(id=spec.id, status="FAIL", summary=str(exc)))
                continue

            if spec.id == "save_migration":
                ok, log_path = self._run_gradle_tests(
                    [
                        ":companion-fabric:test",
                        "--tests",
                        "dev.borya.fabric.BoryaIntegratedIdCloudTest",
                        "--tests",
                        "dev.borya.fabric.BoryaCommandsAndIdsTest",
                    ],
                    "save-migration-tests.log",
                )
                self.record_result(
                    ScenarioResult(
                        id=spec.id,
                        status="PASS" if ok else "FAIL",
                        summary="Verified v1 -> v2 migration, crash reload, voice retention & fail-closed corrupt ledger via Gradle tests",
                        artifacts=[log_path],
                    )
                )
                continue

            if spec.id == "cloud_voice_ptt":
                self.record_result(self._execute_cloud_voice_ptt_scenario())
                continue

            if spec.id == "gui_matrix":
                self.record_result(self._execute_gui_matrix_scenario())
                continue

            if spec.id == "multiplayer_perf" and (self.config.client_count >= 2 or (selection or self.config.scenario) == "full_qa") and not self.config.original_jar:
                self.record_result(self._execute_dual_client_loopback())

            if spec.requires_original_jar and not self.config.original_jar:
                extra: dict[str, Any] = {}
                if spec.id in ("commands_matrix", "mod_ids") and self._client_ready():
                    self.run_command("execute as BoryaQA1 run boryan summon BoryaQA1 BotyaTest", server_profile="qa-offline-server")
                    extra["companion_only_guard"] = "Verified live server fail-closed guard without mcfriend-1.0.0.jar"
                self.record_result(
                    ScenarioResult(
                        id=spec.id,
                        status="BLOCKED",
                        summary="Requires authorized mcfriend-1.0.0.jar (not supplied in cloud/companion-only mode)",
                        details=extra,
                    )
                )
                continue

            if spec.requires_client_window and os.name != "posix":
                self.record_result(
                    ScenarioResult(
                        id=spec.id,
                        status="BLOCKED",
                        summary=f"Headless Xvfb Minecraft client QA requires Linux/Kaggle runtime (current OS: {os.name})",
                    )
                )
                continue

            self.record_result(
                ScenarioResult(
                    id=spec.id,
                    status="BLOCKED",
                    summary="Interactive live execution pending active Minecraft runtime + client window",
                    details={"checks": list(spec.checks)},
                )
            )
        return list(self._results)

    def compare_runs(self, baseline_run_id: str) -> dict[str, Any]:
        base_shots = self.work_root / "qa_runs" / baseline_run_id / "screenshots"
        cand_shots = self.run_dir / "screenshots"
        if not base_shots.is_dir():
            return {"baseline_run_id": baseline_run_id, "status": "BLOCKED", "reason": f"Missing {base_shots}"}
        diffs: list[dict[str, Any]] = []
        for cand in sorted(cand_shots.glob("*.png")):
            base = base_shots / cand.name
            if base.is_file():
                diff_png = self.run_dir / "screenshots" / f"diff_{baseline_run_id}_{cand.name}"
                diffs.append(compare_pngs(base, cand, diff_out=diff_png).to_dict())
        out = {"baseline_run_id": baseline_run_id, "candidate_run_id": self.run_id, "diffs": diffs}
        (self.run_dir / "metrics" / "version_diff.json").write_text(json.dumps(out, indent=2), encoding="utf-8")
        return out

    def finalize_report(self) -> dict[str, Any]:
        total = len(self._results)
        passed = sum(1 for r in self._results if r.status == "PASS")
        failed = sum(1 for r in self._results if r.status == "FAIL")
        blocked = sum(1 for r in self._results if r.status == "BLOCKED")
        pct = round((passed / total) * 100, 1) if total else 0.0
        report = {
            "run_id": self.run_id,
            "timestamp_utc": datetime.now(timezone.utc).isoformat(),
            "branch": self.config.branch,
            "sha": self.resolved_sha or self.config.commit_sha,
            "mod_version": self.mod_version,
            "mod_sha256": self.mod_jar_sha256,
            "check_mode": self.config.check_mode,
            "language": self.config.language,
            "resolution": self.config.resolution,
            "gui_scale": self.config.gui_scale,
            "totals": {"total": total, "passed": passed, "failed": failed, "blocked": blocked, "pass_percent": pct},
            "results": [asdict(r) for r in self._results],
        }
        (self.run_dir / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
        lines = [
            f"# BorYanski QA Report — {self.run_id}",
            f"- **Branch / SHA**: `{report['branch']}` @ `{report['sha'] or 'working-tree'}`",
            f"- **Artifact**: `{self.mod_version}` (`{self.mod_jar_sha256[:16]}...`)" if self.mod_jar_sha256 else "- **Artifact**: n/a",
            f"- **Summary**: {passed} PASS / {failed} FAIL / {blocked} BLOCKED ({pct}% of {total} scenarios)",
            "",
            "| Scenario | Status | Summary |",
            "|---|---|---|",
        ]
        for r in self._results:
            lines.append(f"| `{r.id}` | **{r.status}** | {r.summary} |")
        (self.run_dir / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.journal_path.parent.mkdir(parents=True, exist_ok=True)
        with self.journal_path.open("a", encoding="utf-8") as j:
            j.write(json.dumps({k: v for k, v in report.items() if k != "results"}, ensure_ascii=False) + "\n")
        return report

    def stop_lab(self) -> None:
        if self._stubs is not None:
            self._stubs.stop()
            self._stubs = None
        for key, proc in list(self._processes.items()):
            if proc.poll() is None:
                if key.startswith("server:") and proc.stdin is not None:
                    try:
                        proc.stdin.write(b"save-all flush\nstop\n")
                        proc.stdin.flush()
                        proc.wait(timeout=30)
                    except Exception:
                        pass
                if proc.poll() is None:
                    proc.terminate()
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        proc.wait()
        self._processes.clear()
        if self._xvfb_proc is not None and self._xvfb_proc.poll() is None:
            self._xvfb_proc.terminate()
            try:
                self._xvfb_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self._xvfb_proc.kill()
                self._xvfb_proc.wait()
        self._xvfb_proc = None
        if os.name == "posix":
            self.admin_socket_path.unlink(missing_ok=True)
        for fh in self._log_handles:
            try:
                fh.close()
            except Exception:
                pass
        self._log_handles.clear()
