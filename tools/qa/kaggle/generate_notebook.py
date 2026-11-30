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
- **Minecraft Auth & EULA**: Set `ACCEPT_MINECRAFT_EULA = True` explicitly after approving Minecraft EULA for isolated loopback test servers (`127.0.0.1`). Multi-client / dedicated checks run strictly on `127.0.0.1` (`online-mode=false` for local test profiles).
- **Closed Original Binary**: Keep `ORIGINAL_JAR_PATH = ""` (`companion-only` mode) unless you hold explicit authorization to mount/use your private `mcfriend-1.0.0.jar` (`SHA-256 b7fbebdf49763d0272e445049c8b7d3add13c35e3fb15f7c3b860263282d7f31`). Never publish `mcfriend-1.0.0.jar` to public datasets or GitHub.
- **Cloud AI Safety**: External paid STT/LLM/TTS APIs are never called without explicit user consent; all Cloud First checks use `127.0.0.1` loopback HTTP stubs and synthetic 16 kHz PCM WAV audio."""
        ),
        _md("## 1. Run Configuration & Isolated RUN_ID Parameters\nSelect branch, exact SHA (or prebuilt JAR), scenario, Minecraft language, resolution, GUI Scale, client count, check mode, and optional baseline `RUN_ID` for visual version diffing."),
        _code(
            """import os, sys, json, subprocess, time
from pathlib import Path

# === Selectable Parameters (change per QA run; do not hardcode a single mod version) ===
REPO_URL = os.environ.get("BORYA_QA_REPO_URL", "https://github.com/GITKITLIT/BorYanski-Living-Companions.git")
QA_TOOLS_BRANCH = os.environ.get("BORYA_QA_TOOLS_BRANCH", "integration/kaggle-qa-lab")
BRANCH = os.environ.get("BORYA_QA_BRANCH", "integration/night-id-cloud")
COMMIT_SHA = os.environ.get("BORYA_QA_SHA", "dc591d94b39ca8a248a995cbba637550b4f11732")
PREBUILT_JAR_PATH = os.environ.get("BORYA_QA_JAR", "")  # optional explicit JAR path; if empty uses release/build

# Optional authorized original mcfriend-1.0.0.jar (only if explicitly permitted for private cloud session)
ORIGINAL_JAR_PATH = os.environ.get("BORYA_ORIGINAL_JAR", "")
AUTHORIZE_ORIGINAL_JAR = False

SCENARIO = os.environ.get("BORYA_QA_SCENARIO", "cloud_stubs")  # smoke | ids_migration | cloud_stubs | gui_matrix | multiplayer | performance | full_qa
MINECRAFT_LANG = os.environ.get("BORYA_QA_LANG", "ru_ru")      # ru_ru | en_us | both
RESOLUTION = os.environ.get("BORYA_QA_RES", "1280x720")        # 1280x720 | 1200x760 | 1920x1080
GUI_SCALE = int(os.environ.get("BORYA_QA_GUI_SCALE", "2"))     # 2 | 3
CLIENT_COUNT = int(os.environ.get("BORYA_QA_CLIENTS", "1"))    # 0 (headless/gradle) | 1 | 2
CHECK_MODE = os.environ.get("BORYA_QA_MODE", "companion-only") # companion-only | integrated-singleplayer | dedicated-offline | full-with-original | compare-versions
COMPARE_BASELINE_RUN_ID = os.environ.get("BORYA_QA_BASELINE_RUN", "")

ACCEPT_MINECRAFT_EULA = True   # Explicit test-server EULA consent for isolated 127.0.0.1 loopback server
ALLOW_INTERNET = True
INSTALL_SYSTEM_PACKAGES = True
FETCH_MC_RUNTIME = True
BUILD_FROM_SOURCE = False      # Set True to compile via Gradle inside container; False uses release JAR if present in branch

WORK_ROOT = Path("/kaggle/working/borya_qa") if Path("/kaggle/working").is_dir() else (Path.cwd() / ".borya-lab" / "qa-portable")
WORK_ROOT.mkdir(parents=True, exist_ok=True)

# 1) Keep canonical QA harness checkout from QA_TOOLS_BRANCH (works even when testing older mod branches)
QA_DIR = Path.cwd() if (Path.cwd() / "tools" / "qa" / "kaggle").is_dir() else (WORK_ROOT / "qa_harness")
if not QA_DIR.is_dir():
    subprocess.run(["git", "clone", "--depth", "1", "--branch", QA_TOOLS_BRANCH, REPO_URL, str(QA_DIR)], check=True)
else:
    subprocess.run(["git", "fetch", "origin", QA_TOOLS_BRANCH], cwd=QA_DIR, check=False)
    subprocess.run(["git", "reset", "--hard", f"origin/{QA_TOOLS_BRANCH}"], cwd=QA_DIR, check=False)

# 2) Checkout mod branch & optional exact SHA into isolated mod_under_test directory
MOD_REPO_DIR = Path.cwd() if (BRANCH == QA_TOOLS_BRANCH and (Path.cwd() / "companion-fabric").is_dir()) else (WORK_ROOT / "mod_under_test")
if not MOD_REPO_DIR.is_dir():
    subprocess.run(["git", "clone", "--branch", BRANCH, REPO_URL, str(MOD_REPO_DIR)], check=True)
else:
    subprocess.run(["git", "fetch", "--all", "--prune"], cwd=MOD_REPO_DIR, check=False)
    subprocess.run(["git", "checkout", BRANCH], cwd=MOD_REPO_DIR, check=True)
    subprocess.run(["git", "reset", "--hard", f"origin/{BRANCH}"], cwd=MOD_REPO_DIR, check=False)
if COMMIT_SHA:
    subprocess.run(["git", "checkout", COMMIT_SHA], cwd=MOD_REPO_DIR, check=True)

if str(QA_DIR) not in sys.path:
    sys.path.insert(0, str(QA_DIR))
for _mod_name in list(sys.modules):
    if _mod_name == "tools.qa.kaggle" or _mod_name.startswith("tools.qa.kaggle."):
        del sys.modules[_mod_name]

from tools.qa.kaggle import QALab, QALabConfig, ScenarioResult, StubBehavior, detect_release_jar, list_scenarios

# Auto-pick matching release JAR in checked-out branch via gradle.properties mod_version (never git clone mtime)
if not PREBUILT_JAR_PATH and not BUILD_FROM_SOURCE:
    picked_jar = detect_release_jar(MOD_REPO_DIR)
    if picked_jar is not None:
        PREBUILT_JAR_PATH = str(picked_jar)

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
lab = QALab(cfg, repo_root=MOD_REPO_DIR)
print("Initialized isolated QA run:", lab.run_id)
print("Mod checkout SHA:", subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=MOD_REPO_DIR, text=True).strip())
print("Prebuilt/Target JAR:", PREBUILT_JAR_PATH or "(will build via Gradle)")"""
        ),
        _md("## 2. Environment Capability & Compliance Preflight (P0 / P2)\nChecks/installs Java 21 (Adoptium Temurin fallback if apt lacks OpenJDK 21), Xvfb, Mesa Software OpenGL, ffmpeg, PulseAudio virtual audio, X11 tools, and validates Kaggle Terms compliance."),
        _code(
            """env_report = lab.setup_environment(install_system_packages=INSTALL_SYSTEM_PACKAGES)
print(json.dumps(env_report, indent=2, ensure_ascii=False))"""
        ),
        _md("## 3. Mod Build or Prebuilt JAR Verification & Runtime Preparation (P2)\nVerifies or builds the BorYanski JAR, downloads pinned Minecraft 1.21.1 + Fabric Loader 0.20.1 + Fabric API + MCPFabric from official endpoints (`shared_runtime`), starts `Xvfb` + Mesa `llvmpipe` + PulseAudio virtual mic/sink + `127.0.0.1` HTTP stubs."),
        _code(
            """build_info = lab.build_mod(MOD_REPO_DIR)
print("Build / JAR info:", json.dumps(build_info, indent=2))

if FETCH_MC_RUNTIME and ALLOW_INTERNET:
    runtime_dir = lab.prepare_runtime(fetch_assets=True, install_mcp_server=False)
    print("Minecraft runtime ready:", runtime_dir)

if os.name == "posix":
    lab.start_display()
    audio_info = lab.start_virtual_audio()
    print("Virtual display:", cfg.display, "| Audio:", audio_info)

stubs = lab.start_stubs(StubBehavior(
    stt_transcript="Привет, Борянский хан3!",
    llm_reply_ru="Я рядом! Проверка Kaggle QA Lab прошла успешно.",
    llm_reply_en="Right here! Kaggle QA Lab check passed.",
))
print("Loopback HTTP stubs:", stubs.endpoints())"""
        ),
        _md("## 4. Launch Isolated Test Server + Graphical Client(s) & Capture Real Screenshots (P3 / P4 / P10)\nStarts `qa-offline-server` (`127.0.0.1:25578`), launches real Minecraft 1.21.1 graphical client inside `Xvfb`, joins world cleanly via `--quickPlayMultiplayer`, tests `/boryan` commands, opens GUIs (`M`, `F8`, `J` HUD, `V` PTT, `E` Inventory), records animation frames, and displays real PNGs inline."),
        _code(
            """server_proc = None
client_procs = []
if CLIENT_COUNT >= 1 and ACCEPT_MINECRAFT_EULA:
    srv_dir = lab.install_mod("qa-offline-server", is_server=True, server_port=25578, mcp_port=25605, stub_suite=stubs)
    server_proc = lab.start_server(srv_dir)
    ready_sec = lab.wait_for_server_ready(srv_dir, timeout_sec=150)
    print(f"Dedicated loopback test server ready in {ready_sec}s")

    for idx in range(1, CLIENT_COUNT + 1):
        uname = f"BoryaQA{idx}"
        cli_dir = lab.install_mod(f"qa-client-{idx}", is_server=False, mcp_port=25601 + idx, stub_suite=stubs)
        cli_proc = lab.start_client(cli_dir, username=uname, join_server="127.0.0.1:25578", enable_admin_socket=(idx == 1))
        client_procs.append((cli_dir, cli_proc))
        if idx == 1 and os.name == "posix":
            wid = lab.wait_for_window(timeout_sec=150)
            print(f"Minecraft 1.21.1 window visible: {hex(wid)}")
            shot_world, st_world = lab.wait_for_world_ready("qa-offline-server", cli_dir, username=uname, shot_name="01_world_spawn")
            lab.run_command(f"execute as {uname} run boryan list", server_profile="qa-offline-server")
            lab.run_command(f"execute as {uname} run boryan chat-cloud on", server_profile="qa-offline-server")
            lab.run_command(f"execute as {uname} run boryan voice-cloud on", server_profile="qa-offline-server")
            lab.run_command("tick query", server_profile="qa-offline-server")
            lab.show_screenshot(shot_world, f"01 World Spawn ({st_world.width}x{st_world.height}, non-black={st_world.non_black_ratio})")

            # Open M (Control Center / Skills)
            shot_m, _, chg_m = lab.open_screen("m", "02_center_m", shot_world, wait_sec=1.6, close_after=True)
            lab.show_screenshot(shot_m, f"02 Companion Center (M) (chg={round(chg_m, 3)})")

            # Open F8 (AI & API Settings with BORYA_CLOUD_ADMIN_SOCKET)
            shot_f8, _, chg_f8 = lab.open_screen("F8", "03_api_f8", shot_world, wait_sec=2.2, close_after=True)
            lab.show_screenshot(shot_f8, f"03 Cloud AI & API Settings (F8) (chg={round(chg_f8, 3)})")

            # Open G (Action Wheel)
            shot_g, _, chg_g = lab.open_screen("g", "04_wheel_g", shot_world, wait_sec=1.6, close_after=True)
            lab.show_screenshot(shot_g, f"04 Action Wheel (G) (chg={round(chg_g, 3)})")

            # Toggle HUD (J) and hold PTT (V) while feeding synthetic WAV into virtual mic
            lab.press_key("j")
            time.sleep(0.5)
            lab.play_virtual_mic()
            lab.hold_key("v", duration_ms=1400)
            time.sleep(0.8)
            shot_ptt, _ = lab.screenshot("05_hud_and_ptt")
            lab.show_screenshot(shot_ptt, "05 HUD (J) & Push-to-Talk (V)")

            # Record short animation clip & show frame strip
            vid = lab.record_video("gui_sequence", duration_sec=4, fps=8)
            frames = lab.extract_frames(vid, prefix="gui_sequence", fps=3, make_strip=True)
            if frames.get("frames"):
                frame_paths = [Path(f) for f in frames["frames"][:8]]
                lab.show_frame_strip(frame_paths, lab.run_dir / "screenshots" / "06_anim_strip.png", "06 Animation Frame Strip")
            probe_ok = st_world.is_usable_frame and chg_m >= 0.02 and chg_f8 >= 0.02 and chg_g >= 0.02
            lab.record_result(ScenarioResult(
                id="live_gui_probe",
                status="PASS" if probe_ok else "FAIL",
                summary=f"Minecraft 1.21.1 launched in Xvfb ({cfg.resolution}, scale={cfg.gui_scale}); screens M={round(chg_m,3)}, F8={round(chg_f8,3)}, G={round(chg_g,3)}.",
                artifacts=[str(shot_world), str(shot_m), str(shot_f8), str(shot_g), str(shot_ptt)],
            ))
elif CLIENT_COUNT >= 1:
    print("BLOCKED: Set ACCEPT_MINECRAFT_EULA = True to launch qa-offline-server and join world cleanly.")"""
        ),
        _md("## 5. Reusable Interactive Agent Controls & Scenario Matrix (P4 / P5 / P6 / P7)\nReusable API reference (`build_mod`, `install_mod`, `start_server`, `start_client`, `stop_lab`, `screenshot`, `show_screenshot`, `show_frame_strip`, `press_key`, `hold_key`, `move_mouse`, `click`, `type_text`, `run_command`, `record_video`, `collect_logs`, `restart_client`, `run_scenario`, `compare_runs`), scenario execution, `1, 5, 10, 20, 50` scaling, and visual version diffing."),
        _code(
            """results = lab.run_scenario(SCENARIO)
if "multiplayer_perf" in [r.id for r in results] and server_proc is not None and ORIGINAL_JAR_PATH:
    scaling = lab.benchmark_scaling("qa-offline-server", steps=(1, 5, 10, 20, 50))
    print("Scaling metrics:", json.dumps(scaling, indent=2, ensure_ascii=False))

if COMPARE_BASELINE_RUN_ID:
    diff_summary = lab.compare_runs(COMPARE_BASELINE_RUN_ID)
    print("Visual version diff:", json.dumps(diff_summary, indent=2))

logs_summary = lab.collect_logs()
print("Tick / resource summary:", json.dumps(logs_summary.get("tick_metrics", {}), indent=2))
print("Process RSS/CPU:", json.dumps(logs_summary.get("processes", {}), indent=2))
print("HTTP stub calls:", len(stubs.snapshot_records()), "| Raw UUID leaked:", any(r.raw_uuid_leaked for r in stubs.snapshot_records()))
print("Available scenario IDs:", [s["id"] for s in list_scenarios()])"""
        ),
        _md("## 6. Finalize Isolated QA Report, Run Journal & Clean Shutdown (P8 / P10)\nSaves `report.json`, `report.md`, appends to `qa_runs/run_journal.jsonl` without overwriting other agents' runs, and cleanly stops all processes."),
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
