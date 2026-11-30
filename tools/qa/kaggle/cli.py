"""Portable CLI entrypoint for running BorYanski QA Lab on Kaggle or any standalone Linux server."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from .lab_manager import DEFAULT_REPO_URL, QALab, QALabConfig
from .scenarios import list_scenarios


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="BorYanski portable Kaggle / Linux QA Lab CLI")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("scenarios", help="List available QA scenarios and presets")

    env_p = sub.add_parser("env", help="Check P0/P2 environment capabilities and compliance")
    env_p.add_argument("--work-dir", default="")
    env_p.add_argument("--check-network", action="store_true")

    run_p = sub.add_parser("run", help="Run QA scenario preset or comma-separated scenario IDs")
    run_p.add_argument("--branch", default="integration/night-id-cloud")
    run_p.add_argument("--sha", default="")
    run_p.add_argument("--repo-url", default=DEFAULT_REPO_URL)
    run_p.add_argument("--prebuilt-jar", default="")
    run_p.add_argument("--original-jar", default="")
    run_p.add_argument("--authorize-original-jar", action="store_true")
    run_p.add_argument("--scenario", default="smoke")
    run_p.add_argument("--lang", choices=("ru_ru", "en_us", "both"), default="ru_ru")
    run_p.add_argument("--resolution", default="1280x720")
    run_p.add_argument("--gui-scale", type=int, default=2)
    run_p.add_argument("--clients", type=int, choices=(0, 1, 2), default=1)
    run_p.add_argument(
        "--mode",
        choices=("companion-only", "integrated-singleplayer", "dedicated-offline", "full-with-original", "compare-versions"),
        default="companion-only",
    )
    run_p.add_argument("--accept-eula", action="store_true")
    run_p.add_argument("--no-internet", action="store_true")
    run_p.add_argument("--compare-run", default="")
    run_p.add_argument("--work-dir", default="")

    cmp_p = sub.add_parser("compare", help="Compare screenshots between two RUN_ID folders")
    cmp_p.add_argument("--baseline-run", required=True)
    cmp_p.add_argument("--candidate-run", required=True)
    cmp_p.add_argument("--work-dir", default="")

    args = parser.parse_args(argv)
    if args.cmd == "scenarios":
        print(json.dumps(list_scenarios(), indent=2, ensure_ascii=False))
        return 0
    if args.cmd == "env":
        from .env_check import check_environment

        print(json.dumps(check_environment(args.work_dir or None, check_network=args.check_network).to_dict(), indent=2))
        return 0
    if args.cmd == "compare":
        cfg = QALabConfig(workspace_dir=args.work_dir, run_id=args.candidate_run)
        lab = QALab(cfg)
        print(json.dumps(lab.compare_runs(args.baseline_run), indent=2, ensure_ascii=False))
        return 0
    if args.cmd == "run":
        cfg = QALabConfig(
            repo_url=args.repo_url,
            branch=args.branch,
            commit_sha=args.sha,
            prebuilt_jar=args.prebuilt_jar,
            original_jar=args.original_jar,
            original_jar_authorized=args.authorize_original_jar,
            scenario=args.scenario,
            language=args.lang,
            resolution=args.resolution,
            gui_scale=args.gui_scale,
            client_count=args.clients,
            check_mode=args.mode,
            accept_minecraft_eula=args.accept_eula,
            allow_internet=not args.no_internet,
            compare_baseline_run_id=args.compare_run,
            workspace_dir=args.work_dir,
        )
        lab = QALab(cfg)
        try:
            lab.audit_environment()
            lab.run_scenario()
            if cfg.compare_baseline_run_id:
                lab.compare_runs(cfg.compare_baseline_run_id)
            report = lab.finalize_report()
            print(json.dumps(report, indent=2, ensure_ascii=False))
            return 1 if report["totals"]["failed"] > 0 else 0
        finally:
            lab.stop_lab()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
