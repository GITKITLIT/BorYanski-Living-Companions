"""Generator for canonical BorYanski_QA_Lab.ipynb (nbformat 4.5, reusable across versions & agents)."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any


def _md(source: str) -> dict[str, Any]:
    return {"cell_type": "markdown", "metadata": {}, "source": [line + "\n" for line in source.strip("\n").splitlines()]}


def _code(source: str) -> dict[str, Any]:
    return {
        "cell_type": "code",
        "execution_count": None,
        "metadata": {},
        "outputs": [],
        "source": [line + "\n" for line in source.strip("\n").splitlines()],
    }


def build_notebook() -> dict[str, Any]:
    cells = [
        _md(
            """# BorYanski — Minecraft QA Lab (Unified Cloud & Portable QA Harness)

Canonical **private** QA Notebook for **BorYanski: Living Companions** (`Minecraft Java 1.21.1`, `Fabric Loader 0.20.1`, `Java 21`).

## Platform Compliance & Rules (P0 / P2 / P8 / P9)
- **Private Notebook only**: Do NOT publish publicly or share Kaggle tokens/credentials; grant collaborator access strictly via Kaggle Sharing.
- **Terms & Safety**: Intended strictly for personal/team QA analysis within single-account Kaggle CPU/disk/idle quotas. Never launch public VNC, public servers, external tunnels, or proxies.
- **Minecraft Auth & EULA**: Set `ACCEPT_MINECRAFT_EULA = True` explicitly after approving Minecraft EULA for isolated loopback test servers (`127.0.0.1`). For `online-mode=true`, use authorized sessions; multi-client tests here run strictly on isolated `127.0.0.1` offline test servers.
- **Closed Original Binary**: Keep `ORIGINAL_JAR_PATH = ""` (`companion-only` mode) unless you hold explicit authorization to mount/use your private `mcfriend-1.0.0.jar` (`SHA-256 b7fbebdf49763d0272e445049c8b7d3add13c35e3fb15f7c3b860263282d7f31`). Never publish `mcfriend-1.0.0.jar` to public datasets or GitHub.
- **Cloud AI Safety**: External paid STT/LLM/TTS APIs are never called without explicit user consent; all Cloud First checks use `127.0.0.1` loopback HTTP stubs and synthetic 16 kHz PCM WAV audio."""
        ),
        _md("## 1. Run Configuration & Isolated RUN_ID Parameters\nSelect branch, exact SHA (or prebuilt JAR), scenario, Minecraft language, resolution, GUI Scale, client count, check mode, and optional baseline `RUN_ID` for visual version diffing."),
        _code(
            """import os, sys, json
from pathlib import Path

# === Selectable Parameters (change per QA run; do not hardcode a single mod version) ===
REPO_URL = os.environ.get("BORYA_QA_REPO_URL", "https://github.com/GITKITLIT/BorYanski-Living-Companions.git")
BRANCH = os.environ.get("BORYA_QA_BRANCH", "integration/night-id-cloud")
COMMIT_SHA = os.environ.get("BORYA_QA_SHA", "")  # optional exact SHA; empty uses branch HEAD
PREBUILT_JAR_PATH = os.environ.get("BORYA_QA_JAR", "")  # optional path to prebuilt JAR instead of compiling

# Optional authorized original mcfriend-1.0.0.jar (only if explicitly permitted for private cloud session)
ORIGINAL_JAR_PATH = os.environ.get("BORYA_ORIGINAL_JAR", "")
AUTHORIZE_ORIGINAL_JAR = False

SCENARIO = os.environ.get("BORYA_QA_SCENARIO", "smoke")  # smoke | ids_migration | cloud_stubs | gui_matrix | multiplayer | performance | full_qa
MINECRAFT_LANG = os.environ.get("BORYA_QA_LANG", "ru_ru")  # ru_ru | en_us | both
RESOLUTION = os.environ.get("BORYA_QA_RES", "1280x720")    # 1280x720 | 1200x760 | 1920x1080
GUI_SCALE = int(os.environ.get("BORYA_QA_GUI_SCALE", "2")) # 2 | 3
CLIENT_COUNT = int(os.environ.get("BORYA_QA_CLIENTS", "1"))# 0 (headless/gradle) | 1 | 2
CHECK_MODE = os.environ.get("BORYA_QA_MODE", "companion-only")  # companion-only | integrated-singleplayer | dedicated-offline | full-with-original | compare-versions
COMPARE_BASELINE_RUN_ID = os.environ.get("BORYA_QA_BASELINE_RUN", "")

ACCEPT_MINECRAFT_EULA = False  # Set True explicitly when consenting to Minecraft EULA for isolated test server
ALLOW_INTERNET = True
INSTALL_SYSTEM_PACKAGES = True
FETCH_MC_RUNTIME = True

# Locate or clone repository root cleanly
WORK_ROOT = Path("/kaggle/working/borya_qa") if Path("/kaggle/working").is_dir() else Path.cwd() / ".borya-lab" / "qa-portable"
WORK_ROOT.mkdir(parents=True, exist_ok=True)
REPO_DIR = Path.cwd() if (Path.cwd() / "tools" / "qa" / "kaggle").is_dir() else (WORK_ROOT / "BorYanski-Living-Companions")

if not REPO_DIR.is_dir():
    import subprocess
    subprocess.run(["git", "clone", "--branch", BRANCH, REPO_URL, str(REPO_DIR)], check=True)
    if COMMIT_SHA:
        subprocess.run(["git", "checkout", COMMIT_SHA], cwd=REPO_DIR, check=True)

if str(REPO_DIR) not in sys.path:
    sys.path.insert(0, str(REPO_DIR))

from tools.qa.kaggle import QALab, QALabConfig, StubBehavior, list_scenarios

cfg = QALabConfig(
    repo_url=REPO_URL,
    branch=BRANCH,
    commit_sha=COMMIT_SHA,
    prebuilt_jar=PREBUILT_JAR_PATH,
    original_jar=ORIGINAL_JAR_PATH,
    original_jar_authorized=AUTHORIZE_ORIGINAL_JAR,
    scenario=SCENARIO,
    language=MINECRAFT_LANG,
    resolution=RESOLUTION,
    gui_scale=GUI_SCALE,
    client_count=CLIENT_COUNT,
    check_mode=CHECK_MODE,
    accept_minecraft_eula=ACCEPT_MINECRAFT_EULA,
    allow_internet=ALLOW_INTERNET,
    compare_baseline_run_id=COMPARE_BASELINE_RUN_ID,
    workspace_dir=str(WORK_ROOT),
)
lab = QALab(cfg, repo_root=REPO_DIR)
print("Initialized isolated QA run:", lab.run_id)
print("Run folder:", lab.run_dir)"""
        ),
        _md("## 2. Environment Capability & Compliance Preflight (P0 / P2)\nChecks Java 21, CPU/RAM/Disk, Xvfb, Mesa Software OpenGL, ffmpeg, PulseAudio virtual audio, X11 tools, and Kaggle rules."),
        _code(
            """env_report = lab.setup_environment(install_system_packages=INSTALL_SYSTEM_PACKAGES)
print(json.dumps(env_report, indent=2, ensure_ascii=False))"""
        ),
        _md("## 3. Mod Build or Prebuilt JAR Verification & Runtime Preparation (P2)\nBuilds `:companion-core`, `:companion-fabric:remapJar`, and `:tooling-smoke` via Gradle Wrapper (or verifies supplied JAR), prepares Minecraft 1.21.1 + Fabric Loader 0.20.1 + Fabric API + MCPFabric from official endpoints, starts Xvfb + PulseAudio virtual mic/sink + loopback HTTP stubs."),
        _code(
            """build_info = lab.build_mod(REPO_DIR)
print("Build artifact:", json.dumps(build_info, indent=2))

if FETCH_MC_RUNTIME and ALLOW_INTERNET:
    runtime_dir = lab.prepare_runtime(fetch_assets=True, install_mcp_server=True)
    print("Minecraft runtime prepared at:", runtime_dir)

if os.name == "posix":
    lab.start_display()
    audio_info = lab.start_virtual_audio()
    print("Virtual display:", cfg.display, "| Audio:", audio_info)

stubs = lab.start_stubs(StubBehavior(
    stt_transcript="Привет, Борянский хан3!",
    llm_reply_ru="Я рядом! Команда принята по постоянному ID.",
    llm_reply_en="Right here! Addressed via permanent mod ID.",
))
print("Loopback HTTP stubs:", stubs.endpoints())"""
        ),
        _md("## 4. Install Profiles & Launch Isolated Server / Client(s) (P2 / P3 / P7)\nStarts isolated `127.0.0.1` server (`online-mode=false` for local multi-client loopback QA when `ACCEPT_MINECRAFT_EULA=True`) and launches Minecraft 1.21.1 graphical client(s) inside `Xvfb` + Mesa `llvmpipe`."),
        _code(
            """server_proc = None
client_procs = []
if CLIENT_COUNT >= 2 and not ACCEPT_MINECRAFT_EULA:
    print("BLOCKED: Dedicated offline server requires ACCEPT_MINECRAFT_EULA = True.")
else:
    if CHECK_MODE == "dedicated-offline" or CLIENT_COUNT >= 2:
        srv_dir = lab.install_mod("qa-offline-server", is_server=True, server_port=25578, mcp_port=25605, stub_suite=stubs)
        server_proc = lab.start_server(srv_dir)
        ready_sec = lab.wait_for_server_ready(srv_dir, timeout_sec=120)
        print(f"Dedicated offline loopback server ready in {ready_sec}s")

    for idx in range(1, CLIENT_COUNT + 1):
        cli_dir = lab.install_mod(
            f"qa-client-{idx}",
            is_server=False,
            mcp_port=25601 + idx,
            stub_suite=stubs,
        )
        join = "127.0.0.1:25578" if server_proc is not None else None
        cli_proc = lab.start_client(cli_dir, username=f"BoryaQA{idx}", join_server=join)
        client_procs.append((cli_dir, cli_proc))
        if idx == 1 and os.name == "posix":
            wid = lab.wait_for_window(timeout_sec=120)
            print(f"Minecraft 1.21.1 client window active: {hex(wid)}")
            shot, stats = lab.screenshot("01_title_or_world", instance=f"qa-client-{idx}")
            lab.show_screenshot(shot, f"Initial Minecraft 1.21.1 Frame ({stats.width}x{stats.height})")"""
        ),
        _md("## 5. Interactive Controls, Keystrokes, Video & Frame Sequence Helpers (P3 / P4)\nUse these reusable helpers inside any cell to open GUIs (`M`, `K`, `G`, `R`, `F8`, `J`), hold `V` for PTT, run commands, capture real screenshots inline, record short videos, and inspect animation frame strips."),
        _code(
            """# Reusable automation helpers exposed on `lab`:
# - lab.screenshot(name, instance="qa-client-1") -> (Path, ImageStats)
# - lab.show_screenshot(path, title)
# - lab.show_frame_strip(frame_paths, out_path, title)
# - lab.press_key("m") / lab.hold_key("v", duration_ms=1500)
# - lab.move_mouse(x, y) / lab.click(x, y, button=1) / lab.type_text("...")
# - lab.run_command('/boryan list', server_profile="qa-offline-server")
# - lab.record_video("hud_anim", duration_sec=5, fps=12)
# - lab.extract_frames(video_path, prefix="hud_anim", fps=6, make_strip=True)
# - lab.restart_client(cli_dir, username="BoryaQA1")
# - lab.collect_logs()
#
# Example interactive GUI capture snippet (when client window is running):
# lab.press_key("F8")
# f8_path, _ = lab.screenshot("02_f8_api_screen")
# lab.show_screenshot(f8_path, "F8 AI & API Settings Screen")
# vid = lab.record_video("f8_interaction", duration_sec=4)
# frames = lab.extract_frames(vid, prefix="f8_interaction", fps=4)
# if frames["strip"]:
#     lab.show_screenshot(Path(frames["strip"]), "Animation Frame Strip")
print("Available scenario IDs:", [s["id"] for s in list_scenarios()])"""
        ),
        _md("## 6. Automated Scenario Execution, Scaling & Version Comparison (P5 / P6 / P7)\nExecutes selected QA scenarios, optionally runs `1, 5, 10, 20, 50` companion scaling when authorized original entity mod is present, and compares screenshots against `COMPARE_BASELINE_RUN_ID`."),
        _code(
            """results = lab.run_scenario(SCENARIO)
if "multiplayer_perf" in [r.id for r in results] and server_proc is not None and ORIGINAL_JAR_PATH:
    scaling = lab.benchmark_scaling("qa-offline-server", steps=(1, 5, 10, 20, 50))
    print("Scaling metrics:", json.dumps(scaling, indent=2, ensure_ascii=False))

if COMPARE_BASELINE_RUN_ID:
    diff_summary = lab.compare_runs(COMPARE_BASELINE_RUN_ID)
    print("Visual version comparison:", json.dumps(diff_summary, indent=2))

logs_summary = lab.collect_logs()
print("Stub requests recorded:", len(stubs.snapshot_records()))
print("No raw UUID leaked to LLM/STT stubs:", not any(r.raw_uuid_leaked for r in stubs.snapshot_records()))"""
        ),
        _md("## 7. Finalize Isolated QA Report, Run Journal & Clean Shutdown (P8 / P10)\nSaves `report.json`, `report.md`, appends cleanly to `qa_runs/run_journal.jsonl` without overwriting other agents' runs, and stops server/client/Xvfb/stubs safely."),
        _code(
            """report = lab.finalize_report()
print((lab.run_dir / "report.md").read_text(encoding="utf-8"))
lab.stop_lab()
print("QA Lab cleanly stopped. Run journal:", lab.journal_path)"""
        ),
    ]

    return {
        "nbformat": 4,
        "nbformat_minor": 5,
        "metadata": {
            "kernelspec": {"display_name": "Python 3", "language": "python", "name": "python3"},
            "language_info": {"name": "python", "version": "3.11"},
        },
        "cells": cells,
    }


def write_notebook(out_path: Path | None = None) -> Path:
    repo_root = Path(__file__).resolve().parents[3]
    target = Path(out_path or (repo_root / "BorYanski_QA_Lab.ipynb"))
    target.write_text(json.dumps(build_notebook(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return target


if __name__ == "__main__":
    print(write_notebook())
