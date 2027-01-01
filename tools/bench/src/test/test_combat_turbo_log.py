import sys
import unittest
from pathlib import Path

BENCH_DIR = Path(__file__).resolve().parents[2]
if str(BENCH_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_DIR))

import run_benchmark as rb


class CombatTurboLogParserTest(unittest.TestCase):
    def test_java21_normal_log_with_disabled_and_skipped_structural_is_not_probe_skipped(self) -> None:
        log = "\n".join([
            "2027-01-01T17:09:21.518Z [combat-turbo] INFO Wave 4 Dual-Lane scheduler requested; worker execution requires runtime admission and active guards",
            "2027-01-01T17:09:21.526Z [combat-turbo] INFO CflhNameVerifierProbe: strict=false java=21 vendor=Arch Linux",
            "2027-01-01T17:09:21.548Z [combat-turbo] INFO method-timing Entry[state=DISABLED, reason=disabled by configuration, target=, durationNanos=0]",
            "2027-01-01T17:09:29.398Z [combat-turbo] WARNING tesselator-bounds-cache Entry[state=SKIPPED_STRUCTURAL, reason=tesselator-bounds-cache: incoming transformation drift com/fs/starfarer/util/Tesselator, target=com/fs/starfarer/util/Tesselator, durationNanos=2843785]",
            "2027-01-01T17:09:31.456Z [combat-turbo] Patch summary: applied=53 disabled=2 skipped_structural=1 failed_verify=0 required_ok=17/17",
            "2027-01-01T17:09:31.472Z [combat-turbo] INFO Combat Turbo startup hull self-test (15 ms): green=1588 yellow=3614 red=0",
            "2027-01-01T17:09:32.878Z [combat-turbo] Wave 4 Dual-Lane scheduler: requested=true certified=true workers=6 required_ok=17/17",
        ])
        diag = rb.inspect_combat_turbo_log(log)
        self.assertFalse(diag["probeStrict"])
        self.assertEqual(diag["appliedPatches"], 53)
        self.assertEqual(diag["disabledPatches"], 2)
        self.assertEqual(diag["skippedStructural"], 1)
        self.assertEqual(diag["failedVerify"], 0)
        self.assertEqual(diag["requiredOk"], "17/17")
        self.assertEqual(diag["hullGreen"], 1588)
        self.assertEqual(diag["hullYellow"], 3614)
        self.assertEqual(diag["hullRed"], 0)
        self.assertTrue(diag["wave4Requested"])
        self.assertTrue(diag["wave4Certified"])
        self.assertEqual(diag["wave4Workers"], 6)

    def test_java25_strict_probe_detected(self) -> None:
        log = "\n".join([
            "2027-01-01T17:09:21.526Z [combat-turbo] INFO CflhNameVerifierProbe: strict=true java=25 vendor=Eclipse Adoptium",
            "2027-01-01T17:09:31.456Z [combat-turbo] Patch summary: applied=34 disabled=2 skipped_structural=19 failed_verify=0 required_ok=9/17",
            "2027-01-01T17:09:32.878Z [combat-turbo] Wave 4 Dual-Lane scheduler: requested=true certified=false required_ok=9/17",
        ])
        diag = rb.inspect_combat_turbo_log(log)
        self.assertTrue(diag["probeStrict"])
        self.assertFalse(diag["wave4Certified"])
        self.assertNotIn("wave4Workers", diag)
        self.assertEqual(diag["skippedStructural"], 19)

    def test_appended_multi_run_log_uses_latest_launch(self) -> None:
        log = "\n".join([
            "2027-01-01T17:00:00Z [combat-turbo] INFO CflhNameVerifierProbe: strict=true java=25 vendor=Eclipse Adoptium",
            "2027-01-01T17:00:10Z [combat-turbo] Wave 4 Dual-Lane scheduler: requested=true certified=false required_ok=9/17",
            "2027-01-01T17:09:21Z [combat-turbo] INFO CflhNameVerifierProbe: strict=false java=21 vendor=Arch Linux",
            "2027-01-01T17:09:31Z [combat-turbo] Patch summary: applied=53 disabled=2 skipped_structural=1 failed_verify=0 required_ok=17/17",
        ])
        diag = rb.inspect_combat_turbo_log(log)
        self.assertFalse(diag["probeStrict"])
        self.assertEqual(diag["appliedPatches"], 53)
        self.assertNotIn("wave4Certified", diag)


if __name__ == "__main__":
    unittest.main()
