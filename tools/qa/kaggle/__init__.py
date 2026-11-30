"""Portable Kaggle and Linux QA Lab for BorYanski: Living Companions."""

from .env_check import ComplianceError, EnvironmentReport, check_environment, check_terms_compliance
from .http_stubs import CloudStubSuite, StubRequestRecord, generate_synthetic_wav
from .lab_manager import QALab, QALabConfig
from .qa_metrics import ImageDiff, ImageStats, analyze_png, build_frame_strip_png, compare_pngs
from .scenarios import SCENARIO_CATALOG, ScenarioSpec, list_scenarios

__all__ = [
    "CloudStubSuite",
    "ComplianceError",
    "EnvironmentReport",
    "ImageDiff",
    "ImageStats",
    "QALab",
    "QALabConfig",
    "SCENARIO_CATALOG",
    "ScenarioSpec",
    "StubRequestRecord",
    "analyze_png",
    "build_frame_strip_png",
    "check_environment",
    "check_terms_compliance",
    "compare_pngs",
    "generate_synthetic_wav",
    "list_scenarios",
]
