"""对逐帧采样及跨阶段指标计算进行验证。"""

import json
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from bench_common import build_gc_flags
from render_benchmark_chart import (
    battle_seconds_per_minute,
    effective_combat_perf,
    frame_counts,
    java_override_notes,
    read_results,
)


class ChartDataTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def frames(self, name, times):
        path = self.root / name / "warm" / "frametimes.csv"
        path.parent.mkdir(parents=True, exist_ok=True)
        rows = "".join(f"{i},{dt}\n" for i, dt in enumerate(times, 1))
        path.write_text("frame,dt_ms\n" + rows, encoding="utf-8")
        return path

    def test_centered_windows_count_each_boundary_frame_once(self):
        path = self.frames("sso", [1000, 500, 500, 1000, 250, 250, 250, 250])
        self.assertEqual(frame_counts(path, 8, 4, 3), [4, 4, 4, 4, 6, 7, 7, 7, 7])
        self.assertEqual(frame_counts(path, 8, 4, 1), [1, 1, 2, 2, 1, 1, 3, 4, 4])

    def test_invalid_or_incomplete_trace(self):
        for times in ([500], [500, 0], [500, "nan"], [500, "?"], [500, 1500]):
            with self.subTest(times=times), self.assertRaises(ValueError):
                frame_counts(self.frames("fr", times), 2, 1, 1)

    def test_progress_uses_elapsed_seconds_before_percentage_rounding(self):
        for sim, wall, pct, expected in [
            (142.23, 270.13, 52.7, 31.59),
            (267.45, 270.01, 99.1, 59.43),
            (269.81, 270.02, 99.9, 59.95),
        ]:
            with self.subTest(pct=pct):
                value = battle_seconds_per_minute({"simSeconds": sim, "wallSeconds": wall, "simSpeedPct": pct})
                self.assertAlmostEqual(value, expected, places=2)

    def test_invalid_or_conflicting_sectorbench_times(self):
        for sim, wall, pct in [(1, 0, 100), (-1, 2, 50), (1, 2, 70), (1, float("nan"), 90)]:
            with self.subTest(wall=wall, pct=pct), self.assertRaises(ValueError):
                battle_seconds_per_minute({"simSeconds": sim, "wallSeconds": wall, "simSpeedPct": pct})

    def warm_run(self):
        return {
            "exitCode": 0,
            "summary": {
                "mission": "sb_modded_std",
                "warmupSec": 1,
                "measuredSec": 2,
                "frames": 4,
                "avgFps": 2,
                "p1LowFps": 2,
                "p01LowFps": 2,
                "medianFps": 2,
                "avgFrameMs": 500,
                "p95FrameMs": 500,
                "p99FrameMs": 500,
            },
            "combatSys": {"avgCores": 1.25, "peakVramMb": 1536},
            "startup": {"wallSec": 3},
            "sectorBench": {
                "overallFrames": {
                    "simSpeedPct": 85,
                    "stdevFrameMs": 0,
                    "wallSeconds": 1.01,
                    "avgFps": 1,
                }
            },
        }

    def test_dual_validates_raw_measurements_and_tracks_vram_source(self):
        report = {"environment": {"mission": "sb_modded_std"}, "results": {}}
        for key in ("vanilla", "sso_bc"):
            warm = self.warm_run()
            report["results"][key] = {"warm": warm}
            warm["combatSys"]["vramSource"] = "sectorbench"
            sb = warm["sectorBench"]
            sb["reportId"] = key
            sb["overallFrames"].update(simSeconds=0.85, wallSeconds=1.0)
            raw = dict(
                sb,
                missionId="sb_modded_std",
                validity={"warnings": []},
                steppedLoad=False,
                config={"standardBattleSize": 800},
                environment={"vram": {"totalMb": 6144}},
            )
            source = self.frames(key, [500] * 4).parent / "sectorbench-report.json"
            source.write_text(json.dumps(raw), encoding="utf-8")
        data = read_results(self.root, report, dual=True)
        self.assertEqual((data["size"], data["videoMemory"]), (800, 6144))
        self.assertEqual([row["perMinute"] for row in data["rows"]], [51, 51])
        self.assertTrue(all(row["vramSnapshot"] for row in data["rows"]))
        for change in (
            {"validity": {"pausedDuringSample": True}},
            {"steppedLoad": True},
            {"reportId": "another_run"},
            {"overallFrames": {}},
            {"config": {"standardBattleSize": 400}},
        ):
            with self.subTest(change=change), self.assertRaises(ValueError):
                source.write_text(json.dumps({**raw, **change}), encoding="utf-8")
                read_results(self.root, report, dual=True)

    def test_first_wait_counts_only_blocking_steps(self):
        prep = {"vramOptimizerBakeSec": 10, "hypernovaManifestSec": 2, "starcoreJarConvertSec": 1}
        report = {"environment": {"mission": "sb_modded_std", "prepMetrics": prep}, "results": {}}
        expected = {
            "vanilla": 5,
            "fr": 5,
            "fr_vopt": 15,
            "fr_vopt_hn": 17,
            "ct_fr_vopt_hn": 17,
            "starcore_only": 6,
            "starcore_full": 18,
            "starcore_full_zink": 18,
            "sso_bc": 5,
        }
        warm = self.warm_run()
        cold = {"exitCode": 0, "events": {"TITLE_READY": {}}, "startup": {"wallSec": 5}}
        for key in expected:
            report["results"][key] = {"cold": cold, "warm": warm}
            self.frames(key, [500] * 4)
        report["results"]["sso_bc"]["bake"] = {"bakeWallSec": 33}
        report["results"]["sso"] = {"warm": warm}
        self.frames("sso", [500] * 4)
        data = read_results(self.root, report)
        rows = {row["key"]: row for row in data["rows"]}
        self.assertEqual({k: r["first"] for k, r in rows.items() if "first" in r}, expected)
        self.assertEqual(data["seconds"], 2)
        self.assertEqual(rows["sso"]["internalSeconds"], 1)
        self.assertEqual(rows["sso"]["avg"], 2)
        self.assertEqual(rows["sso"]["speed"], 85)
        self.assertEqual(rows["sso"]["vram"], 1.5)

    def test_effective_combat_perf_uses_unrounded_speed_ratio(self):
        self.assertAlmostEqual(
            effective_combat_perf(40.0, {"simSeconds": 264.42, "wallSeconds": 270.0, "simSpeedPct": 97.9}),
            40.0 * (264.42 / 270.0),
            places=6,
        )
        self.assertAlmostEqual(effective_combat_perf(30.0, {"simSpeedPct": 50.0}), 15.0, places=6)
        with self.assertRaises(ValueError):
            effective_combat_perf(-1.0, {"simSpeedPct": 100.0})

    def test_mismatched_adapter_is_identified_without_changing_platform_capacity(self):
        results = {}
        for key, total in (("vanilla", 4096), ("fr", 6144), ("sso_bc", 4096)):
            warm = self.warm_run()
            results[key] = {"warm": warm}
            sb = warm["sectorBench"]
            sb["reportId"] = key
            sb["overallFrames"].update(simSeconds=0.85, wallSeconds=1.0)
            raw = dict(
                sb,
                missionId="sb_modded_std",
                validity={},
                steppedLoad=False,
                config={"standardBattleSize": 1000},
                environment={"vram": {"totalMb": total}},
            )
            source = self.frames(key, [500] * 4).parent / "sectorbench-report.json"
            source.write_text(json.dumps(raw), encoding="utf-8")
        report = {"environment": {"mission": "sb_modded_std"}, "results": results}
        mismatch = "expected=intel actual=zink Vulkan 1.4(Example GPU (Example Driver))"
        results["fr"]["warm"]["gpuMismatch"] = mismatch
        data = read_results(self.root, report, dual=True)
        self.assertEqual(data["videoMemory"], 4096)
        other = next(row for row in data["rows"] if row["key"] == "fr")
        self.assertEqual((other["actualGpu"], other["avg"]), ("Example GPU", 2))
        self.assertNotIn("vram", other)
        results["sso_bc"]["warm"]["gpuMismatch"] = mismatch
        with self.assertRaisesRegex(ValueError, "sso_bc"):
            read_results(self.root, report, dual=True)

    def test_marked_fail_target_preserved_in_single_and_dual(self):
        warm = self.warm_run()
        warm["sectorBench"]["reportId"] = "sso_bc"
        warm["sectorBench"]["overallFrames"].update(simSeconds=0.85, wallSeconds=1.0)
        raw = dict(
            warm["sectorBench"],
            missionId="sb_modded_std",
            validity={"warnings": []},
            steppedLoad=False,
            config={"standardBattleSize": 1000},
            environment={"vram": {"totalMb": 6144}},
        )
        source = self.frames("sso_bc", [500] * 4).parent / "sectorbench-report.json"
        source.write_text(json.dumps(raw), encoding="utf-8")
        report = {
            "environment": {"mission": "sb_modded_std"},
            "results": {
                "vanilla": {
                    "status": "FAIL",
                    "markedFail": True,
                    "failPhase": "warm",
                    "failReason": "6 GiB 显存不足触发驱动崩溃",
                },
                "sso_bc": {"warm": warm},
            },
        }
        for dual in (False, True):
            with self.subTest(dual=dual):
                data = read_results(self.root, report, dual=dual)
                by_key = {row["key"]: row for row in data["rows"]}
                self.assertTrue(by_key["vanilla"]["failed"])
                self.assertTrue(by_key["vanilla"]["markedFail"])
                self.assertEqual(by_key["vanilla"]["failReason"], "6 GiB 显存不足触发驱动崩溃")
                self.assertEqual(by_key["sso_bc"]["avg"], 2)

    def test_java_override_notes_and_generational_zgc_flags(self):
        self.assertEqual(build_gc_flags("zgc", 21), ["-XX:+UseZGC", "-XX:+ZGenerational"])
        self.assertEqual(build_gc_flags("zgc", 22), ["-XX:+UseZGC", "-XX:+ZGenerational"])
        self.assertEqual(build_gc_flags("zgc", 25), ["-XX:+UseZGC"])
        self.assertEqual(build_gc_flags("shenandoah", 21), ["-XX:+UseShenandoahGC"])

        ct_j21_report = {
            "environment": {
                "jre": 'openjdk version "25.0.5.1" 2026-11-17 LTS',
                "javaOverrides": {"ct_fr_vopt_hn": 'openjdk version "21.0.9" 2025-10-21 LTS'},
            },
            "results": {"ct_fr_vopt_hn": {}, "sso_bc": {}},
        }
        notes_j21 = java_override_notes(ct_j21_report)
        self.assertEqual(len(notes_j21), 1)
        self.assertIn("Java 21.0.9", notes_j21[0])
        self.assertIn("分代 ZGC", notes_j21[0])

        ct_j25_report = {
            "environment": {
                "jre": 'openjdk version "25.0.5.1" 2026-11-17 LTS',
                "javaOverrides": {},
            },
            "results": {"ct_fr_vopt_hn": {}, "sso_bc": {}},
        }
        notes_j25 = java_override_notes(ct_j25_report)
        self.assertEqual(len(notes_j25), 1)
        self.assertIn("Java 25", notes_j25[0])
        self.assertIn("核心多核 AI 未启用", notes_j25[0])
