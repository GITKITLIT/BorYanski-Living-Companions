"""Automated unit & contract tests for the portable Kaggle / Linux QA Lab harness."""

from __future__ import annotations

import json
import tempfile
import unittest
import urllib.request
from pathlib import Path

from tools.qa.kaggle import (
    CloudStubSuite,
    ComplianceError,
    QALab,
    QALabConfig,
    ScenarioResult,
    StubBehavior,
    analyze_png,
    build_frame_strip_png,
    check_environment,
    check_terms_compliance,
    compare_pngs,
    detect_release_jar,
    generate_synthetic_wav,
    list_scenarios,
)
from tools.qa.kaggle.generate_notebook import build_notebook
from tools.qa.kaggle.qa_metrics import encode_png_rgb, parse_tick_query_output


class KaggleQALabTests(unittest.TestCase):
    def test_compliance_guardrails_reject_unsafe_modes_and_untrusted_original_jar(self) -> None:
        with self.assertRaises(ComplianceError):
            check_terms_compliance(private_notebook=False)
        with self.assertRaises(ComplianceError):
            check_terms_compliance(public_vnc_or_tunnel=True)
        with self.assertRaises(ComplianceError):
            check_terms_compliance(loopback_only=False)
        with self.assertRaises(ComplianceError):
            check_terms_compliance(external_paid_apis=True)
        with self.assertRaises(ComplianceError):
            check_terms_compliance(bypass_minecraft_auth=True)

        with tempfile.TemporaryDirectory() as tmp:
            fake_orig = Path(tmp) / "mcfriend-1.0.0.jar"
            fake_orig.write_bytes(b"not-a-valid-mod")
            with self.assertRaises(ComplianceError):
                check_terms_compliance(original_jar_path=fake_orig, original_jar_authorized=False)
            with self.assertRaises(ComplianceError):
                check_terms_compliance(original_jar_path=fake_orig, original_jar_authorized=True)

        notes = check_terms_compliance()
        self.assertTrue(len(notes) >= 2)

    def test_loopback_http_stubs_and_synthetic_wav_work_end_to_end(self) -> None:
        wav = generate_synthetic_wav(duration_sec=0.5, sample_rate=16_000)
        self.assertTrue(wav.startswith(b"RIFF"))
        self.assertEqual(44 + 16_000, len(wav))

        with CloudStubSuite(known_secrets=["top-secret-token"]) as stubs:
            ep = stubs.endpoints()
            self.assertTrue(ep["llm_cloud"].startswith("http://127.0.0.1:"))

            # Groq STT stub
            req_stt = urllib.request.Request(ep["stt_cloud"], data=wav, method="POST")
            with urllib.request.urlopen(req_stt, timeout=3) as resp:
                self.assertEqual(200, resp.status)
                data = json.loads(resp.read().decode("utf-8"))
                self.assertIn("Борянский хан3", data["text"])

            # OpenAI/Groq LLM stub + leak detection
            body_ok = json.dumps({"messages": [{"role": "user", "content": "Botya1, привет"}]}).encode("utf-8")
            req_llm = urllib.request.Request(
                ep["llm_cloud"], data=body_ok, method="POST", headers={"Content-Type": "application/json"}
            )
            with urllib.request.urlopen(req_llm, timeout=3) as resp:
                llm_json = json.loads(resp.read().decode("utf-8"))
                self.assertEqual(27, llm_json["usage"]["prompt_tokens"])

            # Verify raw UUID leak is flagged on audit record
            body_uuid = b'{"messages":[{"role":"user","content":"11111111-2222-3333-4444-555555555555"}]}'
            req_bad = urllib.request.Request(ep["llm_cloud"], data=body_uuid, method="POST")
            urllib.request.urlopen(req_bad, timeout=3).read()

            # ElevenLabs TTS returns raw pcm_16000 and array catalog when xi-api-key header set
            req_tts = urllib.request.Request(f"{ep['tts_cloud']}/v1/text-to-speech/voice_borya_ru", data=b"{}", method="POST")
            with urllib.request.urlopen(req_tts, timeout=3) as resp:
                pcm = resp.read()
                self.assertEqual(0, len(pcm) % 2)
                self.assertGreater(len(pcm), 1000)

            req_models = urllib.request.Request(
                f"{ep['tts_cloud']}/v1/models", method="GET", headers={"xi-api-key": "top-secret-token"}
            )
            with urllib.request.urlopen(req_models, timeout=3) as resp:
                models = json.loads(resp.read().decode("utf-8"))
                self.assertIsInstance(models, list)
                self.assertIn("model_id", models[0])

            # Forced HTTP 429 fault injection
            stubs.behavior.force_status["/v1/chat/completions"] = 429
            with self.assertRaises(urllib.error.HTTPError) as err:
                urllib.request.urlopen(urllib.request.Request(ep["llm_cloud"], data=body_ok, method="POST"), timeout=3)
            self.assertEqual(429, err.exception.code)
            err.exception.close()

            recs = stubs.snapshot_records()
            self.assertFalse(recs[1].raw_uuid_leaked)
            self.assertTrue(recs[2].raw_uuid_leaked)

    def test_pure_python_png_analyzer_frame_strip_and_diff(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            w, h = 360, 260
            black = bytes(w * h * 3)
            black_p = root / "black.png"
            black_p.write_bytes(encode_png_rgb(w, h, black))
            self.assertFalse(analyze_png(black_p).is_usable_frame)

            grad_a = bytearray(w * h * 3)
            grad_b = bytearray(w * h * 3)
            for y in range(h):
                for x in range(w):
                    i = (y * w + x) * 3
                    grad_a[i] = (x * 2) & 0xFF
                    grad_a[i + 1] = (y * 2) & 0xFF
                    grad_a[i + 2] = 90
                    grad_b[i] = grad_a[i]
                    grad_b[i + 1] = grad_a[i + 1]
                    grad_b[i + 2] = 220 if (100 < x < 200 and 80 < y < 160) else 90

            p_a = root / "frame_a.png"
            p_b = root / "frame_b.png"
            p_a.write_bytes(encode_png_rgb(w, h, bytes(grad_a)))
            p_b.write_bytes(encode_png_rgb(w, h, bytes(grad_b)))

            stats = analyze_png(p_a)
            self.assertTrue(stats.is_usable_frame)
            self.assertEqual((w, h), (stats.width, stats.height))

            strip = build_frame_strip_png([p_a, p_b], root / "strip.png", thumb_width=180)
            strip_stats = analyze_png(strip)
            self.assertGreater(strip_stats.width, 320)

            diff = compare_pngs(p_a, p_b, diff_out=root / "diff.png")
            self.assertGreater(diff.changed_pixel_ratio, 0.05)
            self.assertTrue(Path(diff.diff_png_path).is_file())

    def test_tick_parser_and_run_id_isolation_and_install_mod(self) -> None:
        tick = parse_tick_query_output(
            [
                "[12:00:00] [Server thread/INFO]: Target tick rate: 20.0 per second.",
                "[12:00:00] [Server thread/INFO]: Average time per tick: 14.5 ms",
                "[12:00:00] [Server thread/INFO]: P95: 22.1 ms",
            ]
        )
        self.assertEqual(14.5, tick["avg_mspt"])
        self.assertEqual(20.0, tick["estimated_tps"])
        self.assertEqual(22.1, tick["p95_mspt"])

        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp) / "qa-work"
            fake_jar = Path(tmp) / "boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar"
            fake_jar.write_bytes(b"PK\x03\x04dummy-jar")

            cfg1 = QALabConfig(
                prebuilt_jar=str(fake_jar),
                scenario="save_migration",
                language="ru_ru",
                gui_scale=2,
                workspace_dir=str(work),
            )
            cfg2 = QALabConfig(
                prebuilt_jar=str(fake_jar),
                scenario="save_migration",
                language="en_us",
                gui_scale=3,
                workspace_dir=str(work),
            )
            lab1 = QALab(cfg1)
            lab2 = QALab(cfg2)
            self.assertNotEqual(lab1.run_id, lab2.run_id)
            with CloudStubSuite() as stubs:
                prof = lab1.install_mod("qa-client-1", fake_jar, stub_suite=stubs)
                self.assertTrue((prof / "mods" / fake_jar.name).is_file())
                self.assertTrue((prof / "config" / "borya-cloud" / "connections.json").is_file())
                self.assertIn("lang:ru_ru", (prof / "options.txt").read_text(encoding="utf-8"))
                self.assertFalse((prof / "mods" / "mcfriend-1.0.0.jar").exists())

            lab1.run_scenario()
            lab2.run_scenario()
            rep1 = lab1.finalize_report()
            rep2 = lab2.finalize_report()
            self.assertEqual(lab1.run_id, rep1["run_id"])
            self.assertEqual(lab2.run_id, rep2["run_id"])
            journal_lines = (work / "qa_runs" / "run_journal.jsonl").read_text(encoding="utf-8").splitlines()
            self.assertEqual(2, len(journal_lines))

    def test_notebook_and_scenario_catalog_cover_all_required_controls(self) -> None:
        nb = build_notebook()
        self.assertEqual(4, nb["nbformat"])
        joined = "\n".join("".join(c["source"]) for c in nb["cells"])
        for param in (
            "BRANCH",
            "COMMIT_SHA",
            "PREBUILT_JAR_PATH",
            "SCENARIO",
            "MINECRAFT_LANG",
            "RESOLUTION",
            "GUI_SCALE",
            "CLIENT_COUNT",
            "CHECK_MODE",
            "COMPARE_BASELINE_RUN_ID",
        ):
            self.assertIn(param, joined)
        for fn in (
            "build_mod",
            "install_mod",
            "start_server",
            "start_client",
            "stop_lab",
            "screenshot",
            "show_screenshot",
            "show_frame_strip",
            "press_key",
            "hold_key",
            "move_mouse",
            "click",
            "type_text",
            "run_command",
            "record_video",
            "collect_logs",
            "restart_client",
            "run_scenario",
        ):
            self.assertIn(fn, joined)

        ids = {s["id"] for s in list_scenarios()}
        self.assertGreaterEqual(len(ids), 9)
        self.assertIn("cloud_voice_ptt", ids)
        self.assertIn("gui_matrix", ids)
        self.assertIn("multiplayer_perf", ids)
        self.assertIsNotNone(ScenarioResult)
        self.assertIsNotNone(StubBehavior)
        with tempfile.TemporaryDirectory() as tmp:
            troot = Path(tmp)
            (troot / "gradle.properties").write_text("borya_version=0.2.0-alpha.3-integrated.1\n", encoding="utf-8")
            old_dir = troot / "releases" / "0.2.0-alpha.3"
            new_dir = troot / "releases" / "0.2.0-alpha.3-integrated.1"
            old_dir.mkdir(parents=True)
            new_dir.mkdir(parents=True)
            old_jar = old_dir / "boryansk-living-companions-0.2.0-alpha.3.jar"
            new_jar = new_dir / "boryansk-living-companions-0.2.0-alpha.3-integrated.1.jar"
            new_jar.write_bytes(b"new")
            old_jar.write_bytes(b"old")
            self.assertEqual(new_jar, detect_release_jar(troot))
        env = check_environment()
        self.assertGreaterEqual(env.cpu_count, 1)


if __name__ == "__main__":
    unittest.main()
