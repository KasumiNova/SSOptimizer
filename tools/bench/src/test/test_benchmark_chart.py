"""对逐帧采样及跨阶段指标计算进行验证。"""

import json
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from render_benchmark_chart import battle_seconds_per_minute, frame_counts, read_results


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
            "starcore_only": 6,
            "starcore_full": 18,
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
