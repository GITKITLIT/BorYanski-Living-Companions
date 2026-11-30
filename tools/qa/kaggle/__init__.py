"""Portable Kaggle and Linux QA Lab for BorYanski: Living Companions."""

from .env_check import ComplianceError, EnvironmentReport, ToolStatus, check_environment, check_terms_compliance
from .http_stubs import CloudStubSuite, StubBehavior, StubRequestRecord, generate_synthetic_wav
from .lab_manager import QALab, QALabConfig, ScenarioResult, detect_mod_version, detect_release_jar
from .qa_metrics import (
    ImageDiff,
    ImageStats,
    analyze_png,
    build_frame_strip_png,
    compare_pngs,
    decode_png_rgb,
    encode_png_rgb,
    parse_tick_query_output,
    sample_process_stats,
)
from .scenarios import SCENARIO_CATALOG, ScenarioSpec, list_scenarios, resolve_scenarios

__all__ = [
    "CloudStubSuite",
    "ComplianceError",
    "EnvironmentReport",
    "ImageDiff",
    "ImageStats",
    "QALab",
    "QALabConfig",
    "SCENARIO_CATALOG",
    "ScenarioResult",
    "ScenarioSpec",
    "StubBehavior",
    "StubRequestRecord",
    "ToolStatus",
    "analyze_png",
    "build_frame_strip_png",
    "check_environment",
    "check_terms_compliance",
    "compare_pngs",
    "decode_png_rgb",
    "detect_mod_version",
    "detect_release_jar",
    "encode_png_rgb",
    "generate_synthetic_wav",
    "list_scenarios",
    "parse_tick_query_output",
    "resolve_scenarios",
    "sample_process_stats",
]
