"""P5/P6/P7 QA scenario catalog covering IDs, migration, commands, GUI, Cloud stubs, multiplayer, and scaling."""

from __future__ import annotations

from dataclasses import asdict, dataclass
from typing import Any


@dataclass(frozen=True)
class ScenarioSpec:
    id: str
    category: str
    title: str
    requires_original_jar: bool
    requires_client_window: bool
    requires_two_clients: bool
    requires_cloud_stubs: bool
    checks: tuple[str, ...]
    expected_artifacts: tuple[str, ...]

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


SCENARIO_CATALOG: dict[str, ScenarioSpec] = {
    "gradle_core": ScenarioSpec(
        id="gradle_core",
        category="automated",
        title="Gradle JUnit Core & Fabric + Integrated ID/Cloud Suites + Client Compile",
        requires_original_jar=False,
        requires_client_window=False,
        requires_two_clients=False,
        requires_cloud_stubs=False,
        checks=(
            ":companion-core:build",
            ":companion-fabric:build",
            ":companion-fabric:compileClientJava",
            ":companion-fabric:remapJar",
            ":tooling-smoke:test",
            ":tooling-smoke:runBoryaGameTest",
        ),
        expected_artifacts=("junit-xml", "gametest-report", "boryansk-jar-sha256"),
    ),
    "mod_ids": ScenarioSpec(
        id="mod_ids",
        category="ids",
        title="Permanent Mod IDs (ASCII, Cyrillic, Spaces, Ambiguous Names, Retired IDs)",
        requires_original_jar=True,
        requires_client_window=False,
        requires_two_clients=False,
        requires_cloud_stubs=False,
        checks=(
            "Summon Botya1, Murka2, Борянский хан3, duplicate names",
            "Rename keeps modId constant",
            "Remove retires modId and advances monotonic counter",
            "Zero raw UUID leaks in chat/logs/suggestions",
        ),
        expected_artifacts=("server-log", "companion-dat-backup", "command-transcript"),
    ),
    "save_migration": ScenarioSpec(
        id="save_migration",
        category="persistence",
        title="Deterministic World State Migration (v1 -> v2) and Crash-Reload Consistency",
        requires_original_jar=False,
        requires_client_window=False,
        requires_two_clients=False,
        requires_cloud_stubs=False,
        checks=(
            "Load v1 snapshot copy cleanly",
            "Verify deterministic v2 IDs + selection preserved",
            "Verify corrupted ledger fails closed",
        ),
        expected_artifacts=("migration-report.json",),
    ),
    "multi_borya_skills": ScenarioSpec(
        id="multi_borya_skills",
        category="gameplay",
        title="Multiple Companions, Independent XP/Points, Skills Purchase & Ownership Rights",
        requires_original_jar=True,
        requires_client_window=True,
        requires_two_clients=True,
        requires_cloud_stubs=False,
        checks=(
            "Create 2+ companions with identical name for Owner A + 1 for Owner B",
            "Buy combat/mining independently per modId",
            "Reject foreign owner info/select/buy/voice/bag",
            "Verify transfer + release + remove + Bag access",
        ),
        expected_artifacts=("skills-a.png", "skills-b.png", "foreign-denied.log"),
    ),
    "lives_revival": ScenarioSpec(
        id="lives_revival",
        category="gameplay",
        title="Nine Lives, Home Point, Automatic/Admin Revival & Final Archive",
        requires_original_jar=True,
        requires_client_window=True,
        requires_two_clients=False,
        requires_cloud_stubs=False,
        checks=(
            "/boryan lives sethome & lives policy",
            "Death decrements lives 9 -> 8 and preserves modId after revival",
            "Final life moves companion to ARCHIVED cleanly",
        ),
        expected_artifacts=("lives-before.png", "revived.png", "server-log"),
    ),
    "commands_matrix": ScenarioSpec(
        id="commands_matrix",
        category="commands",
        title="All /boryan Commands, Quoted Tab Completion & Base62 Confirmations",
        requires_original_jar=True,
        requires_client_window=False,
        requires_two_clients=False,
        requires_cloud_stubs=False,
        checks=(
            "summon, summon-unowned, list, select, info, grant, rename, locate, recall, stop, buy",
            "release, remove, transfer accept/decline/cancel use Base62 tokens (zero UUIDs)",
            "voice, chat-cloud, voice-cloud, talk with quoted Cyrillic modIds",
        ),
        expected_artifacts=("commands-audit.json",),
    ),
    "gui_matrix": ScenarioSpec(
        id="gui_matrix",
        category="gui",
        title="Real Client Screens (Title, M, K, G, R, F8, Profile, Inventory, HUD/J, Help) across RU/EN & Scales",
        requires_original_jar=False,
        requires_client_window=True,
        requires_two_clients=False,
        requires_cloud_stubs=True,
        checks=(
            "F8 BoryaApiScreen (STT/LLM/TTS, Limits/Spending, Voice Settings, Mic Test)",
            "M BoryaSkillsScreen (Simple/Advanced, Search, Filters, Catalog, Profile, HUD Settings)",
            "G Wheel + K Skills + R Original Wheel + E Inventory + HUD animation frames",
            "RU (ru_ru) and EN (en_us), GUI Scale 2 & 3, 1280x720 & 1920x1080, Help screen if implemented",
        ),
        expected_artifacts=("screenshots/", "frames/", "animation-strip.png", "gui-audit.json"),
    ),
    "cloud_voice_ptt": ScenarioSpec(
        id="cloud_voice_ptt",
        category="cloud_ai",
        title="Cloud STT/LLM/TTS, Push-to-Talk (V), Subtitles, Thinking & Offline Meow via Loopback Stubs",
        requires_original_jar=False,
        requires_client_window=True,
        requires_two_clients=False,
        requires_cloud_stubs=True,
        checks=(
            "F8 consent toggles (STT=1, LLM=2, TTS=4) and no implicit local fallback in CLOUD mode",
            "PTT hold V + synthetic WAV -> Review screen [modId] -> LLM reply -> TTS PCM + subtitle",
            "LLM offline / HTTP 503 triggers meow/particle without fake chat reply",
            "Atomic money & unit budget caps block excess calls cleanly",
        ),
        expected_artifacts=("stub-requests.json", "ptt-overlay.png", "ptt-review.png", "f8-limits.png"),
    ),
    "multiplayer_perf": ScenarioSpec(
        id="multiplayer_perf",
        category="performance",
        title="Dual Offline Client Loopback + Scaling Benchmark (1, 5, 10, 20, 50 Companions)",
        requires_original_jar=True,
        requires_client_window=True,
        requires_two_clients=True,
        requires_cloud_stubs=False,
        checks=(
            "Dedicated companion-offline-server on 127.0.0.1:25578 + 2 offline clients",
            "CPU %, RSS MB, /tick query TPS/MSPT, JVM GC & startup time",
            "Load scaling steps at 1, 5, 10, 20, 50 companions within memory bounds",
        ),
        expected_artifacts=("perf-scaling.json", "client1.png", "client2.png", "logs/"),
    ),
}

PRESETS: dict[str, tuple[str, ...]] = {
    "smoke": ("gradle_core", "gui_matrix"),
    "ids_migration": ("gradle_core", "mod_ids", "save_migration", "commands_matrix"),
    "cloud_stubs": ("gradle_core", "cloud_voice_ptt", "gui_matrix"),
    "gui_matrix": ("gui_matrix",),
    "multiplayer": ("multi_borya_skills", "multiplayer_perf"),
    "performance": ("multiplayer_perf",),
    "full_qa": tuple(SCENARIO_CATALOG.keys()),
}


def list_scenarios() -> list[dict[str, Any]]:
    return [spec.to_dict() for spec in SCENARIO_CATALOG.values()]


def resolve_scenarios(selection: str) -> list[ScenarioSpec]:
    key = selection.strip()
    if key in PRESETS:
        return [SCENARIO_CATALOG[name] for name in PRESETS[key]]
    selected: list[ScenarioSpec] = []
    for part in [p.strip() for p in key.split(",") if p.strip()]:
        if part not in SCENARIO_CATALOG:
            raise ValueError(f"Unknown scenario or preset: {part}")
        selected.append(SCENARIO_CATALOG[part])
    if not selected:
        raise ValueError("Empty scenario selection")
    return selected
