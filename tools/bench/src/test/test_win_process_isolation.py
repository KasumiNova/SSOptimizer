from __future__ import annotations

import ctypes
import os
import sys
import tempfile
import time
import unittest
from pathlib import Path

BENCH_DIR = Path(__file__).resolve().parents[2]
if str(BENCH_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_DIR))

import bench_common as bc  # noqa: E402


class BenchProcessAndFlagsTest(unittest.TestCase):
    def test_write_sso_jvm_args_has_compact_headers_without_duplicates(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp) / "work"
            out = Path(tmp) / "out"
            args_file = bc.write_sso_jvm_args(work, out, "sb_vanilla_std", "1280x720", 30, 300)
            lines = [ln.strip() for ln in args_file.read_text(encoding="utf-8").splitlines() if ln.strip()]
            self.assertIn("-XX:+UseCompactObjectHeaders", lines)
            self.assertNotIn("-XX:+UnlockDiagnosticVMOptions", lines)
            self.assertNotIn("--enable-preview", lines)

    @unittest.skipUnless(bc.IS_WINDOWS, "Windows-only Win32 desktop & Job Object test")
    def test_isolated_desktop_runs_off_input_desktop_and_cleans_up(self) -> None:
        probe = (
            "import ctypes, os; "
            "u32 = ctypes.WinDLL('user32', use_last_error=True); "
            "k32 = ctypes.WinDLL('kernel32', use_last_error=True); "
            "hd = u32.GetThreadDesktop(k32.GetCurrentThreadId()); "
            "buf = ctypes.create_unicode_buffer(256); "
            "need = ctypes.c_uint(); "
            "u32.GetUserObjectInformationW(hd, 2, buf, ctypes.sizeof(buf), ctypes.byref(need)); "
            "print('DESK=' + buf.value); "
            "print('ENV=' + os.environ.get('SSO_ISO_TEST_MARK', ''))"
        )
        with tempfile.TemporaryDirectory() as tmp:
            log_path = Path(tmp) / "probe.log"
            env = dict(os.environ)
            env["SSO_ISO_TEST_MARK"] = "ok-marker"
            with open(log_path, "wb") as fh:
                proc = bc.spawn_process_group([sys.executable, "-c", probe], tmp, env, fh, isolated_desktop=True)
                try:
                    rc = proc.wait(timeout=15)
                    self.assertEqual(rc, 0)
                    self.assertIsNotNone(proc.desktop_name)
                    self.assertTrue(proc.desktop_name.startswith("SSBench_"))
                finally:
                    bc.close_process_resources(proc)
            text = log_path.read_text(encoding="utf-8", errors="replace")
            self.assertIn(f"DESK={proc.desktop_name}", text)
            self.assertIn("ENV=ok-marker", text)

    @unittest.skipUnless(bc.IS_WINDOWS, "Windows-only Win32 Job Object tree termination test")
    def test_job_object_kills_grandchild_even_after_parent_exits(self) -> None:
        spawner = (
            "import subprocess, sys; "
            "c = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)']); "
            "print(f'CHILD_PID={c.pid}', flush=True)"
        )
        k32 = ctypes.WinDLL("kernel32", use_last_error=True)
        PROCESS_SYNCHRONIZE = 0x00100000
        with tempfile.TemporaryDirectory() as tmp:
            log_path = Path(tmp) / "tree.log"
            with open(log_path, "wb") as fh:
                proc = bc.spawn_process_group([sys.executable, "-c", spawner], tmp, dict(os.environ), fh, isolated_desktop=False)
                try:
                    rc = proc.wait(timeout=15)
                    self.assertEqual(rc, 0)
                    child_pid = None
                    for _ in range(40):
                        txt = log_path.read_text(encoding="utf-8", errors="replace")
                        for line in txt.splitlines():
                            if line.startswith("CHILD_PID="):
                                child_pid = int(line.split("=", 1)[1].strip())
                                break
                        if child_pid is not None:
                            break
                        time.sleep(0.05)
                    self.assertIsNotNone(child_pid)
                    self.assertGreaterEqual(proc.active_job_processes(), 1)
                    bc.terminate_process_tree(proc, force=True)
                    self.assertEqual(proc.active_job_processes(), 0)
                    h = k32.OpenProcess(PROCESS_SYNCHRONIZE, False, child_pid)
                    if h:
                        try:
                            self.assertEqual(k32.WaitForSingleObject(h, 2000), 0)
                        finally:
                            k32.CloseHandle(h)
                finally:
                    bc.close_process_resources(proc)

    def test_patch_bench_settings_disables_idle_when_not_visible(self) -> None:
        import run_benchmark as rb
        with tempfile.TemporaryDirectory() as tmp:
            cfg_dir = Path(tmp) / "data" / "config"
            cfg_dir.mkdir(parents=True)
            settings = cfg_dir / "settings.json"
            settings.write_text('{"vsync":true, "fps":60, "idleWhileWindowNotVisible":true}\n', encoding="utf-8")
            rb._patch_bench_settings_json(Path(tmp))
            txt = settings.read_text(encoding="utf-8")
            self.assertIn('"vsync":false', txt)
            self.assertIn('"fps":1000', txt)
            self.assertIn('"idleWhileWindowNotVisible":false', txt)

    def test_explicit_sso_staged_not_overridden_by_auto_zip(self) -> None:
        import run_benchmark as rb
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bench_dir = root / "bench"
            staged = root / "staged"
            staged.mkdir(parents=True)
            (staged / "agent.jar").write_bytes(b"STAGED_AGENT")
            pkg_dir = root / "packages"
            pkg_dir.mkdir(parents=True)
            import zipfile
            plat = "windows" if bc.IS_WINDOWS else "linux"
            zip_path = pkg_dir / f"SSOptimizer-Standalone-0.9.8-{plat}-x64-obf.zip"
            with zipfile.ZipFile(zip_path, "w") as zf:
                zf.writestr("ssoptimizer/agent.jar", b"ZIP_AGENT")
            rb.install_sso_runtime(bench_dir, [pkg_dir], sso_zip=None, sso_staged=staged, sso_mods_staged=None, source_game=None)
            self.assertEqual((bench_dir / "ssoptimizer" / "agent.jar").read_bytes(), b"STAGED_AGENT")


if __name__ == "__main__":
    unittest.main()
