#!/usr/bin/env python3
"""
SSOptimizer 基准测试工具链公共模块：
跨平台版本探测、JVM 参数生成、进程组管理、进程树 CPU/RSS/VRAM 采样、宿主环境与电源检查、Markdown 报告格式化。
"""

from __future__ import annotations

import ctypes
import json
import os
import platform
import re
import shutil
import signal
import subprocess
import sys
import time
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any, Callable

IS_WINDOWS = sys.platform == "win32"

def _detect_repo_root(start_dir: Path) -> Path:
    for cand in (start_dir, *start_dir.parents):
        if (cand / "settings.gradle.kts").is_file() or (cand / "build.gradle.kts").is_file():
            return cand
    return start_dir


BENCH_TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = _detect_repo_root(BENCH_TOOLS_DIR)
DEFAULT_DEV_DIR = REPO_ROOT / ".dev"

DEFAULT_HEAP_MIN = "8g"
DEFAULT_HEAP_MAX = "8g"

ENV_BENCH_DIR = "SSO_BENCH_DIR"
ENV_SOURCE_GAME = "SSO_BENCH_SOURCE_GAME"
ENV_FR_BENCH = "SSO_BENCH_FR_DIR"
ENV_JAVA_BIN = "SSO_BENCH_JAVA"
ENV_PACKAGES_DIR = "SSO_BENCH_PACKAGES_DIR"

CLK_TCK: int = os.sysconf(os.sysconf_names["SC_CLK_TCK"]) if not IS_WINDOWS else 100

GC_FLAG_MAP = {
    "zgc": "-XX:+UseZGC",
    "shenandoah": "-XX:+UseShenandoahGC",
    "g1": "-XX:+UseG1GC",
}


def build_gc_flags(gc_name: str, java_major: int | None = None) -> list[str]:
    if gc_name == "zgc" and java_major in (21, 22):
        # Java 21/22 默认 ZGC 为非分代模式，需显式开启分代 ZGC 以与 Java 25 及 Combat Turbo 官方推荐对齐。
        return ["-XX:+UseZGC", "-XX:+ZGenerational"]
    return [GC_FLAG_MAP[gc_name]]


def resolve_java_override_path(explicit: Path) -> Path:
    exe_name = "java.exe" if IS_WINDOWS else "java"
    if explicit.is_dir():
        nested = explicit / "bin" / exe_name
        if nested.is_file():
            return nested
    return explicit

DEFAULT_COMPILER_DIRECTIVES = [
    {
        "match": [
            "com/fs/starfarer/combat/entities/Ship.advance",
            "com/fs/starfarer/combat/entities/Ship.render",
            "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
            "com/fs/starfarer/campaign/ai/TacticalModule.advance",
            "org/dark/shaders/light/LightShader.*",
            "org/dark/shaders/util/ShaderLib.renderForeground",
            "org/dark/graphics/plugins/ShipDestructionEffects.advance",
        ],
        "c2": {"Inline": ["-*.*"]},
    }
]

DRM_SIZE_RE = re.compile(r"^\s*([0-9]+)\s*([KMG]?i?B)?\s*$", re.I)

_NVIDIA_SMI_CHECKED = False
_NVIDIA_SMI_BIN: str | None = None
_NVIDIA_CACHE_MONO: float | None = None
_NVIDIA_CACHE_HAS_APPS = False
_NVIDIA_CACHE_PID_VRAM: dict[int, float] = {}
_NVIDIA_CACHE_SYS_VRAM: float | None = None
NVIDIA_CACHE_TTL_SEC = 2.0


def _win_no_window_flags() -> int:
    if IS_WINDOWS:
        return int(getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000))
    return 0


def detect_sso_version() -> str:
    gradle_file = REPO_ROOT / "build.gradle.kts"
    if gradle_file.is_file():
        m = re.search(r'^\s*version\s*=\s*"([^"]+)"', gradle_file.read_text(encoding="utf-8"), re.M)
        if m:
            return m.group(1)
    for candidate in (BENCH_TOOLS_DIR / "VERSION", REPO_ROOT / "VERSION"):
        if candidate.is_file():
            ver = candidate.read_text(encoding="utf-8", errors="ignore").strip()
            if ver:
                return ver
    return "0.6.0"


def env_path(var_name: str) -> Path | None:
    value = os.environ.get(var_name, "").strip()
    return Path(value) if value else None


def resolve_java_bin(explicit: Path | None, source_game: Path | None, bench_dir: Path) -> Path:
    exe_name = "java.exe" if IS_WINDOWS else "java"
    if explicit is not None:
        if explicit.is_dir():
            nested = explicit / "bin" / exe_name
            if nested.is_file():
                return nested
        return explicit

    candidates: list[Path] = [
        bench_dir / "ssoptimizer" / "runtime" / "bin" / exe_name,
    ]
    if source_game is not None:
        candidates.append(source_game / "ssoptimizer" / "runtime" / "bin" / exe_name)
        candidates.append(source_game / "zulu25_linux" / "bin" / "java")
    candidates.append(bench_dir / "zulu25_linux" / "bin" / "java")

    java_home = os.environ.get("JAVA_HOME", "").strip()
    if java_home:
        candidates.append(Path(java_home) / "bin" / exe_name)

    which_java = shutil.which("java")
    if which_java:
        candidates.append(Path(which_java))

    for candidate in candidates:
        if candidate.is_file():
            return candidate

    raise SystemExit(
        f"未找到可用 Java 25 可执行文件，请通过 --java-bin 或环境变量 {ENV_JAVA_BIN} / JAVA_HOME 指定"
    )


def probe_java_major_version(java_bin: Path) -> tuple[int | None, str]:
    try:
        proc = subprocess.run(
            [str(java_bin), "-version"],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=15,
            creationflags=_win_no_window_flags(),
        )
        output = proc.stdout.strip()
    except (OSError, subprocess.SubprocessError) as exc:
        return None, str(exc)

    first_line = (output.splitlines() or ["unknown"])[0].strip()
    m = re.search(r'version\s+"(\d+)(?:\.(\d+))?', output)
    if m:
        first_num = int(m.group(1))
        if first_num == 1 and m.group(2):
            return int(m.group(2)), first_line
        return first_num, first_line

    m_alt = re.search(r"\b(\d+)\.\d+", first_line)
    if m_alt:
        return int(m_alt.group(1)), first_line
    return None, first_line


if IS_WINDOWS:
    import ctypes.wintypes as _wintypes
    import msvcrt as _msvcrt

    _k32 = ctypes.WinDLL("kernel32", use_last_error=True)
    _u32 = ctypes.WinDLL("user32", use_last_error=True)

    def _win_fn(lib: Any, name: str, restype: Any, *argtypes: Any) -> Any:
        fn = getattr(lib, name)
        fn.restype = restype
        fn.argtypes = argtypes
        return fn

    _H = ctypes.c_void_p
    _P = ctypes.c_void_p
    _D = _wintypes.DWORD

    _DESKTOP_ACCESS_ISOLATED = 0x0001 | 0x0002 | 0x0004 | 0x0040 | 0x0080  # READOBJECTS | CREATEWINDOW | CREATEMENU | ENUMERATE | WRITEOBJECTS
    _JOB_OBJECT_ACCOUNTING_INFO = 1
    _JOB_OBJECT_EXTENDED_LIMIT_INFO = 9
    _JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000
    _DUPLICATE_SAME_ACCESS = 2
    _PROC_THREAD_ATTRIBUTE_JOB_LIST = 0x0002000D
    _PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002
    _STARTF_USESTDHANDLES = 0x00000100
    _CREATE_UNICODE_ENVIRONMENT = 0x00000400
    _EXTENDED_STARTUPINFO_PRESENT = 0x00080000
    _CREATE_NO_WINDOW = 0x08000000
    _CREATE_NEW_PROCESS_GROUP = 0x00000200
    _WAIT_OBJECT_0 = 0
    _WAIT_TIMEOUT = 258
    _INFINITE = 0xFFFFFFFF

    class _STARTUPINFOW(ctypes.Structure):
        _fields_ = [
            ("cb", _D), ("lpReserved", _wintypes.LPWSTR), ("lpDesktop", _wintypes.LPWSTR),
            ("lpTitle", _wintypes.LPWSTR), ("dwX", _D), ("dwY", _D), ("dwXSize", _D),
            ("dwYSize", _D), ("dwXCountChars", _D), ("dwYCountChars", _D),
            ("dwFillAttribute", _D), ("dwFlags", _D), ("wShowWindow", _wintypes.WORD),
            ("cbReserved2", _wintypes.WORD), ("lpReserved2", _P),
            ("hStdInput", _H), ("hStdOutput", _H), ("hStdError", _H),
        ]

    class _STARTUPINFOEXW(ctypes.Structure):
        _fields_ = [("StartupInfo", _STARTUPINFOW), ("lpAttributeList", _P)]

    class _PROCESS_INFORMATION(ctypes.Structure):
        _fields_ = [("hProcess", _H), ("hThread", _H), ("dwProcessId", _D), ("dwThreadId", _D)]

    class _JOB_EXTENDED_LIMITS(ctypes.Structure):
        _fields_ = [
            ("PerProcessUserTimeLimit", ctypes.c_int64), ("PerJobUserTimeLimit", ctypes.c_int64),
            ("LimitFlags", _D), ("MinimumWorkingSetSize", ctypes.c_size_t),
            ("MaximumWorkingSetSize", ctypes.c_size_t), ("ActiveProcessLimit", _D),
            ("Affinity", ctypes.c_size_t), ("PriorityClass", _D), ("SchedulingClass", _D),
            ("IoInfo", ctypes.c_uint64 * 6), ("ProcessMemoryLimit", ctypes.c_size_t),
            ("JobMemoryLimit", ctypes.c_size_t), ("PeakProcessMemoryUsed", ctypes.c_size_t),
            ("PeakJobMemoryUsed", ctypes.c_size_t),
        ]

    class _JOB_ACCOUNTING(ctypes.Structure):
        _fields_ = [
            ("Times", ctypes.c_int64 * 4), ("PageFaults", _D),
            ("TotalProcesses", _D), ("ActiveProcesses", _D), ("TotalTerminatedProcesses", _D),
        ]

    _CreateDesktopW = _win_fn(_u32, "CreateDesktopW", _H, _wintypes.LPCWSTR, _P, _P, _D, _D, _P)
    _CloseDesktop = _win_fn(_u32, "CloseDesktop", _wintypes.BOOL, _H)
    _CreateJobObjectW = _win_fn(_k32, "CreateJobObjectW", _H, _P, _wintypes.LPCWSTR)
    _SetInformationJobObject = _win_fn(_k32, "SetInformationJobObject", _wintypes.BOOL, _H, ctypes.c_int, _P, _D)
    _QueryInformationJobObject = _win_fn(_k32, "QueryInformationJobObject", _wintypes.BOOL, _H, ctypes.c_int, _P, _D, _P)
    _TerminateJobObject = _win_fn(_k32, "TerminateJobObject", _wintypes.BOOL, _H, _wintypes.UINT)
    _InitAttrList = _win_fn(_k32, "InitializeProcThreadAttributeList", _wintypes.BOOL, _P, _D, _D, ctypes.POINTER(ctypes.c_size_t))
    _UpdateAttrList = _win_fn(_k32, "UpdateProcThreadAttribute", _wintypes.BOOL, _P, _D, ctypes.c_size_t, _P, ctypes.c_size_t, _P, _P)
    _DeleteAttrList = _win_fn(_k32, "DeleteProcThreadAttributeList", None, _P)
    _CreateProcessW = _win_fn(_k32, "CreateProcessW", _wintypes.BOOL, _wintypes.LPCWSTR, _wintypes.LPWSTR, _P, _P, _wintypes.BOOL, _D, _P, _wintypes.LPCWSTR, ctypes.POINTER(_STARTUPINFOEXW), ctypes.POINTER(_PROCESS_INFORMATION))
    _WaitForSingleObject = _win_fn(_k32, "WaitForSingleObject", _D, _H, _D)
    _GetExitCodeProcess = _win_fn(_k32, "GetExitCodeProcess", _wintypes.BOOL, _H, ctypes.POINTER(_D))
    _GetCurrentProcess = _win_fn(_k32, "GetCurrentProcess", _H)
    _DuplicateHandle = _win_fn(_k32, "DuplicateHandle", _wintypes.BOOL, _H, _H, _H, ctypes.POINTER(_H), _D, _wintypes.BOOL, _D)
    _CloseHandle = _win_fn(_k32, "CloseHandle", _wintypes.BOOL, _H)

    def _win_check(val: Any) -> Any:
        if not val:
            raise ctypes.WinError(ctypes.get_last_error())
        return val

    def _win_env_block(env: dict[str, str]) -> Any:
        items = sorted(env.items(), key=lambda kv: kv[0].upper())
        payload = "\0".join(f"{k}={v}" for k, v in items) + "\0"
        return ctypes.create_unicode_buffer(payload)

    class _WinManagedProcess:
        """Windows 进程句柄包装：绑定 Kill-on-Close Job Object，并可选隔离到独立隐藏桌面。"""

        def __init__(
            self,
            args: list[str],
            pid: int,
            h_process: Any,
            h_job: Any,
            h_desktop: Any = None,
            desktop_name: str | None = None,
        ) -> None:
            self.args = list(args)
            self.pid = int(pid)
            self.returncode: int | None = None
            self.desktop_name = desktop_name
            self._h_process = h_process
            self._h_job = h_job
            self._h_desktop = h_desktop

        def _read_exit_code(self) -> int:
            code = _D()
            if _GetExitCodeProcess(self._h_process, ctypes.byref(code)):
                self.returncode = int(code.value)
            elif self.returncode is None:
                self.returncode = -1
            return self.returncode

        def poll(self) -> int | None:
            if self.returncode is not None:
                return self.returncode
            if not self._h_process:
                return self.returncode
            if _WaitForSingleObject(self._h_process, 0) == _WAIT_OBJECT_0:
                return self._read_exit_code()
            return None

        def wait(self, timeout: float | None = None) -> int:
            if self.returncode is not None:
                return self.returncode
            if not self._h_process:
                return -1
            ms = _INFINITE if timeout is None else max(0, int(timeout * 1000))
            wait_res = _WaitForSingleObject(self._h_process, ms)
            if wait_res == _WAIT_TIMEOUT:
                raise subprocess.TimeoutExpired(self.args, timeout)
            if wait_res != _WAIT_OBJECT_0:
                raise ctypes.WinError(ctypes.get_last_error())
            return self._read_exit_code()

        def active_job_processes(self) -> int | None:
            if not self._h_job:
                return 0
            acct = _JOB_ACCOUNTING()
            if not _QueryInformationJobObject(
                self._h_job, _JOB_OBJECT_ACCOUNTING_INFO, ctypes.byref(acct), ctypes.sizeof(acct), None
            ):
                err = ctypes.get_last_error()
                print(f"[warn] QueryInformationJobObject 失败 (pid={self.pid}, err={err})", file=sys.stderr)
                return None
            return int(acct.ActiveProcesses)

        def terminate_job(self, wait_timeout: float = 5.0) -> None:
            if not self._h_job:
                return
            if not _TerminateJobObject(self._h_job, 1):
                err = ctypes.get_last_error()
                print(f"[warn] TerminateJobObject 失败 (pid={self.pid}, err={err})", file=sys.stderr)
            else:
                deadline = time.monotonic() + max(0.2, wait_timeout)
                while time.monotonic() < deadline:
                    active = self.active_job_processes()
                    if active is None or active <= 0:
                        break
                    time.sleep(0.025)
            self.poll()

        def kill(self) -> None:
            self.terminate_job()

        def close_resources(self) -> None:
            if self._h_job:
                try:
                    active = self.active_job_processes()
                    if active is None or active > 0:
                        self.terminate_job()
                finally:
                    _CloseHandle(self._h_job)
                    self._h_job = None
            if self._h_process:
                self.poll()
                _CloseHandle(self._h_process)
                self._h_process = None
            if self._h_desktop:
                _CloseDesktop(self._h_desktop)
                self._h_desktop = None

    def _spawn_windows_managed(
        cmd: list[str],
        cwd: Path | str,
        env: dict[str, str],
        stdout_fh: Any,
        isolated_desktop: bool,
    ) -> _WinManagedProcess:
        h_desktop = None
        desktop_name: str | None = None
        h_job = None
        dup_out = _H()
        dup_in = _H()
        devnull_fh = None
        attr_buf = None
        attr_initialized = False
        pi = _PROCESS_INFORMATION()
        try:
            if isolated_desktop:
                desktop_name = f"SSBench_{uuid.uuid4().hex[:16]}"
                h_desktop = _win_check(_CreateDesktopW(desktop_name, None, None, 0, _DESKTOP_ACCESS_ISOLATED, None))

            h_job = _win_check(_CreateJobObjectW(None, None))
            limits = _JOB_EXTENDED_LIMITS()
            limits.LimitFlags = _JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
            _win_check(
                _SetInformationJobObject(
                    h_job, _JOB_OBJECT_EXTENDED_LIMIT_INFO, ctypes.byref(limits), ctypes.sizeof(limits)
                )
            )

            devnull_fh = open(os.devnull, "rb")
            cur_proc = _GetCurrentProcess()
            raw_out = _msvcrt.get_osfhandle(stdout_fh.fileno())
            raw_in = _msvcrt.get_osfhandle(devnull_fh.fileno())
            _win_check(
                _DuplicateHandle(cur_proc, _H(raw_out), cur_proc, ctypes.byref(dup_out), 0, True, _DUPLICATE_SAME_ACCESS)
            )
            _win_check(
                _DuplicateHandle(cur_proc, _H(raw_in), cur_proc, ctypes.byref(dup_in), 0, True, _DUPLICATE_SAME_ACCESS)
            )

            attr_size = ctypes.c_size_t()
            _InitAttrList(None, 2, 0, ctypes.byref(attr_size))
            _win_check(attr_size.value)
            attr_buf = ctypes.create_string_buffer(attr_size.value)
            _win_check(_InitAttrList(attr_buf, 2, 0, ctypes.byref(attr_size)))
            attr_initialized = True

            job_arr = (_H * 1)(_H(h_job))
            handle_arr = (_H * 2)(dup_in, dup_out)
            _win_check(
                _UpdateAttrList(attr_buf, 0, _PROC_THREAD_ATTRIBUTE_JOB_LIST, job_arr, ctypes.sizeof(job_arr), None, None)
            )
            _win_check(
                _UpdateAttrList(
                    attr_buf, 0, _PROC_THREAD_ATTRIBUTE_HANDLE_LIST, handle_arr, ctypes.sizeof(handle_arr), None, None
                )
            )

            si = _STARTUPINFOEXW()
            si.StartupInfo.cb = ctypes.sizeof(si)
            si.StartupInfo.dwFlags = _STARTF_USESTDHANDLES
            si.StartupInfo.hStdInput = dup_in
            si.StartupInfo.hStdOutput = dup_out
            si.StartupInfo.hStdError = dup_out
            if desktop_name is not None:
                si.StartupInfo.lpDesktop = desktop_name
            si.lpAttributeList = ctypes.cast(attr_buf, _P)

            cmdline = ctypes.create_unicode_buffer(subprocess.list2cmdline(cmd))
            env_buf = _win_env_block(env)
            creation_flags = (
                _CREATE_UNICODE_ENVIRONMENT
                | _EXTENDED_STARTUPINFO_PRESENT
                | _CREATE_NO_WINDOW
                | _CREATE_NEW_PROCESS_GROUP
            )
            _win_check(
                _CreateProcessW(
                    None,
                    cmdline,
                    None,
                    None,
                    True,
                    creation_flags,
                    env_buf,
                    str(cwd),
                    ctypes.byref(si),
                    ctypes.byref(pi),
                )
            )
            _CloseHandle(pi.hThread)
            pi.hThread = None
            proc = _WinManagedProcess(cmd, pi.dwProcessId, pi.hProcess, h_job, h_desktop, desktop_name)
            h_job = None
            h_desktop = None
            pi.hProcess = None
            return proc
        finally:
            if attr_initialized and attr_buf is not None:
                _DeleteAttrList(attr_buf)
            if dup_out.value:
                _CloseHandle(dup_out)
            if dup_in.value:
                _CloseHandle(dup_in)
            if devnull_fh is not None:
                devnull_fh.close()
            if pi.hThread:
                _CloseHandle(pi.hThread)
            if pi.hProcess:
                _CloseHandle(pi.hProcess)
            if h_job:
                _TerminateJobObject(h_job, 1)
                _CloseHandle(h_job)
            if h_desktop:
                _CloseDesktop(h_desktop)


def spawn_process_group(
    cmd: list[str],
    cwd: Path | str,
    env: dict[str, str],
    stdout_fh: Any,
    *,
    isolated_desktop: bool = False,
) -> Any:
    if IS_WINDOWS:
        return _spawn_windows_managed(cmd, cwd, env, stdout_fh, isolated_desktop=isolated_desktop)
    return subprocess.Popen(
        cmd,
        cwd=str(cwd),
        env=env,
        stdout=stdout_fh,
        stderr=subprocess.STDOUT,
        start_new_session=True,
    )


def close_process_resources(proc: Any) -> None:
    closer = getattr(proc, "close_resources", None)
    if callable(closer):
        closer()


def terminate_process_tree(proc: Any, force: bool = False) -> None:
    if IS_WINDOWS:
        if force and hasattr(proc, "terminate_job"):
            proc.terminate_job()
            return
        cmd = ["taskkill", "/PID", str(proc.pid), "/T"]
        if force:
            cmd.append("/F")
        try:
            subprocess.run(
                cmd,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=10,
                creationflags=_win_no_window_flags(),
                check=False,
            )
        except (OSError, subprocess.SubprocessError) as exc:
            print(f"[warn] taskkill 结束进程树失败 (pid={proc.pid}, force={force}): {exc}", file=sys.stderr)
        if force and proc.poll() is None:
            try:
                proc.kill()
            except OSError as exc:
                print(f"[warn] 强制终止进程失败 (pid={proc.pid}): {exc}", file=sys.stderr)
        return

    sig = signal.SIGKILL if force else signal.SIGTERM
    try:
        os.killpg(proc.pid, sig)
    except OSError:
        if proc.poll() is None:
            try:
                if force:
                    proc.kill()
                else:
                    proc.terminate()
            except OSError as exc:
                print(f"[warn] 终止进程失败 (pid={proc.pid}, force={force}): {exc}", file=sys.stderr)


def patch_bench_settings_json(core_dir: Path, battle_size: int | None = None) -> None:
    settings_path = core_dir / "data" / "config" / "settings.json"
    if not settings_path.is_file():
        return
    settings_text = settings_path.read_text(encoding="utf-8")
    updated = re.sub(r'"vsync"\s*:\s*(true|false)', '"vsync":false', settings_text, count=1)
    updated = re.sub(r'"fps"\s*:\s*\d+', '"fps":1000', updated, count=1)
    # 禁止非活动窗口休眠，确保隐藏独立桌面或失去焦点时不卡在主界面。
    updated = re.sub(r'"idleWhileWindowNotVisible"\s*:\s*(true|false)', '"idleWhileWindowNotVisible":false', updated, count=1)
    if battle_size is not None and battle_size > 0:
        updated = re.sub(r'"minBattleSize"\s*:\s*\d+', f'"minBattleSize":{battle_size}', updated, count=1)
        updated = re.sub(r'"defaultBattleSize"\s*:\s*\d+', f'"defaultBattleSize":{battle_size}', updated, count=1)
    if updated != settings_text:
        settings_path.write_text(updated, encoding="utf-8")


def write_sso_jvm_args(
    work_dir: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    *,
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
    gc_flags: tuple[str, ...] = ("-XX:+UseZGC", "-XX:+ExplicitGCInvokesConcurrent"),
    extra_jvm_flags: tuple[str, ...] = (),
    startup_only: bool = False,
    exit_when_done: bool = True,
    reset_directives: bool = False,
) -> Path:
    work_dir.mkdir(parents=True, exist_ok=True)
    directives_path = work_dir / "compiler-directives.json"
    if reset_directives:
        if directives_path.exists():
            directives_path.unlink()
    elif not directives_path.exists():
        directives_path.write_text(json.dumps(DEFAULT_COMPILER_DIRECTIVES, indent=2) + "\n", encoding="utf-8")

    explicit_coh = any(
        "UseCompactObjectHeaders" in flag
        for flag in (*gc_flags, *extra_jvm_flags)
    )
    lines = [
        f"-Xms{heap_min}",
        f"-Xmx{heap_max}",
        "-Xss4096k",
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:+PrintCommandLineFlags",
        "-XX:+TieredCompilation",
        "-XX:+AlwaysPreTouch",
        *([] if explicit_coh else ["-XX:+UseCompactObjectHeaders"]),
        "-XX:+ParallelRefProcEnabled",
        *gc_flags,
        "-XX:ReservedCodeCacheSize=512m",
        "-XX:LiveNodeCountInliningCutoff=12000",
        "-XX:CompilerDirectivesFile=${compilerDirectives}",
        "-Djdk.xml.maxElementDepth=10000",
        "-Djava.util.Arrays.useLegacyMergeSort=true",
        "-Dssoptimizer.launcher.autostart=true",
        f"-Dssoptimizer.launcher.autostart.res={resolution}",
        "-Dssoptimizer.launcher.autostart.fullscreen=false",
        "-Dssoptimizer.launcher.autostart.sound=false",
        "-Dssoptimizer.bench.enabled=true",
        f"-Dssoptimizer.bench.mission={mission}",
        f"-Dssoptimizer.bench.warmupSec={warmup_sec}",
        f"-Dssoptimizer.bench.durationSec={duration_sec}",
        "-Dssoptimizer.bench.screenshotIntervalSec=0",
        "-Dssoptimizer.bench.profiler.enabled=false",
        f"-Dssoptimizer.bench.outputDir={run_out_dir}",
        f"-Dssoptimizer.bench.exit={'true' if exit_when_done else 'false'}",
        f"-Dssoptimizer.bench.startupOnly={'true' if startup_only else 'false'}",
        *extra_jvm_flags,
        "--",
    ]
    jvm_args_path = work_dir / "jvm.args"
    jvm_args_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return jvm_args_path


def parse_drm_size_to_mb(raw: str) -> float:
    m = DRM_SIZE_RE.match(raw.strip())
    if not m:
        return 0.0
    val = float(m.group(1))
    unit = (m.group(2) or "B").lower()
    if unit in ("kib", "kb"):
        return val / 1024.0
    if unit in ("mib", "mb"):
        return val
    if unit in ("gib", "gb"):
        return val * 1024.0
    return val / (1024.0 * 1024.0)


def detect_primary_vram_sysfs() -> Path | None:
    if IS_WINDOWS:
        return None
    drm_root = Path("/sys/class/drm")
    if not drm_root.is_dir():
        return None
    best_path: Path | None = None
    best_total = 0
    for total_path in sorted(drm_root.glob("card*/device/mem_info_vram_total")):
        try:
            total_bytes = int(total_path.read_text(encoding="utf-8").strip())
        except (OSError, ValueError):
            continue
        if total_bytes > best_total:
            used_path = total_path.with_name("mem_info_vram_used")
            if used_path.exists():
                best_total = total_bytes
                best_path = used_path
    return best_path


PRIMARY_VRAM_USED_SYSFS = detect_primary_vram_sysfs()


def _find_nvidia_smi() -> str | None:
    global _NVIDIA_SMI_CHECKED, _NVIDIA_SMI_BIN
    if not _NVIDIA_SMI_CHECKED:
        _NVIDIA_SMI_CHECKED = True
        _NVIDIA_SMI_BIN = shutil.which("nvidia-smi")
        if _NVIDIA_SMI_BIN is None and IS_WINDOWS:
            fallback = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "nvidia-smi.exe"
            if fallback.is_file():
                _NVIDIA_SMI_BIN = str(fallback)
    return _NVIDIA_SMI_BIN


_NVIDIA_WARNED_APPS = False
_NVIDIA_WARNED_GPU = False
_WIN_GPU_WARNED = False


def query_nvidia_smi_vram_cached(
    force: bool = False,
    *,
    include_apps: bool = False,
    min_interval_sec: float = NVIDIA_CACHE_TTL_SEC,
) -> tuple[dict[int, float], float | None]:
    global _NVIDIA_CACHE_MONO, _NVIDIA_CACHE_HAS_APPS, _NVIDIA_CACHE_PID_VRAM, _NVIDIA_CACHE_SYS_VRAM
    global _NVIDIA_WARNED_APPS, _NVIDIA_WARNED_GPU
    smi = _find_nvidia_smi()
    if smi is None:
        return {}, None

    now = time.monotonic()
    if (
        not force
        and _NVIDIA_CACHE_MONO is not None
        and (now - _NVIDIA_CACHE_MONO) < min_interval_sec
        and (not include_apps or _NVIDIA_CACHE_HAS_APPS)
    ):
        return _NVIDIA_CACHE_PID_VRAM, _NVIDIA_CACHE_SYS_VRAM

    pid_map: dict[int, float] = {}
    sys_vram: float | None = None
    flags = _win_no_window_flags()

    if include_apps:
        try:
            proc_apps = subprocess.run(
                [smi, "--query-compute-apps=pid,used_gpu_memory", "--format=csv,noheader,nounits"],
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=3,
                creationflags=flags,
                check=False,
            )
            if proc_apps.returncode == 0:
                for line in proc_apps.stdout.splitlines():
                    parts = [p.strip() for p in line.split(",")]
                    if len(parts) < 2:
                        continue
                    try:
                        pid = int(parts[0])
                        mem_mb = float(parts[1])
                    except ValueError:
                        continue
                    if mem_mb > 0:
                        pid_map[pid] = pid_map.get(pid, 0.0) + mem_mb
        except (OSError, subprocess.SubprocessError) as exc:
            if not _NVIDIA_WARNED_APPS:
                _NVIDIA_WARNED_APPS = True
                print(f"[warn] nvidia-smi 查询进程显存失败，将改用系统显存或 SectorBench 报告补全: {exc}", file=sys.stderr)

    try:
        proc_gpu = subprocess.run(
            [smi, "--query-gpu=memory.used", "--format=csv,noheader,nounits"],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=3,
            creationflags=flags,
            check=False,
        )
        if proc_gpu.returncode == 0:
            vals: list[float] = []
            for line in proc_gpu.stdout.splitlines():
                try:
                    vals.append(float(line.strip()))
                except ValueError:
                    continue
            if vals:
                sys_vram = max(vals)
    except (OSError, subprocess.SubprocessError) as exc:
        if not _NVIDIA_WARNED_GPU:
            _NVIDIA_WARNED_GPU = True
            print(f"[warn] nvidia-smi 查询总显存失败: {exc}", file=sys.stderr)

    _NVIDIA_CACHE_MONO = now
    _NVIDIA_CACHE_HAS_APPS = include_apps
    _NVIDIA_CACHE_PID_VRAM = pid_map
    _NVIDIA_CACHE_SYS_VRAM = sys_vram
    return pid_map, sys_vram


def read_system_vram_mb() -> float | None:
    if not IS_WINDOWS and PRIMARY_VRAM_USED_SYSFS is not None:
        try:
            return int(PRIMARY_VRAM_USED_SYSFS.read_text(encoding="utf-8").strip()) / (1024.0 * 1024.0)
        except (OSError, ValueError):
            pass
    _, sys_vram = query_nvidia_smi_vram_cached(force=True)
    return sys_vram


def read_sysfs_vram_mb() -> float | None:
    return read_system_vram_mb()


if IS_WINDOWS:
    from ctypes import wintypes

    _TH32CS_SNAPPROCESS = 0x00000002
    _PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    _INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value

    class _PROCESSENTRY32W(ctypes.Structure):
        _fields_ = [
            ("dwSize", wintypes.DWORD),
            ("cntUsage", wintypes.DWORD),
            ("th32ProcessID", wintypes.DWORD),
            ("th32DefaultHeapID", ctypes.c_size_t),
            ("th32ModuleID", wintypes.DWORD),
            ("cntThreads", wintypes.DWORD),
            ("th32ParentProcessID", wintypes.DWORD),
            ("pcPriClassBase", ctypes.c_long),
            ("dwFlags", wintypes.DWORD),
            ("szExeFile", ctypes.c_wchar * 260),
        ]

    class _PROCESS_MEMORY_COUNTERS(ctypes.Structure):
        _fields_ = [
            ("cb", wintypes.DWORD),
            ("PageFaultCount", wintypes.DWORD),
            ("PeakWorkingSetSize", ctypes.c_size_t),
            ("WorkingSetSize", ctypes.c_size_t),
            ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
            ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
            ("PagefileUsage", ctypes.c_size_t),
            ("PeakPagefileUsage", ctypes.c_size_t),
        ]

    class _MEMORYSTATUSEX(ctypes.Structure):
        _fields_ = [
            ("dwLength", wintypes.DWORD),
            ("dwMemoryLoad", wintypes.DWORD),
            ("ullTotalPhys", ctypes.c_uint64),
            ("ullAvailPhys", ctypes.c_uint64),
            ("ullTotalPageFile", ctypes.c_uint64),
            ("ullAvailPageFile", ctypes.c_uint64),
            ("ullTotalVirtual", ctypes.c_uint64),
            ("ullAvailVirtual", ctypes.c_uint64),
            ("ullAvailExtendedVirtual", ctypes.c_uint64),
        ]

    class _SYSTEM_POWER_STATUS(ctypes.Structure):
        _fields_ = [
            ("ACLineStatus", ctypes.c_ubyte),
            ("BatteryFlag", ctypes.c_ubyte),
            ("BatteryLifePercent", ctypes.c_ubyte),
            ("SystemStatusFlag", ctypes.c_ubyte),
            ("BatteryLifeTime", wintypes.DWORD),
            ("BatteryFullLifeTime", wintypes.DWORD),
        ]

    _kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    _psapi = ctypes.WinDLL("psapi", use_last_error=True)

    _kernel32.CreateToolhelp32Snapshot.argtypes = [wintypes.DWORD, wintypes.DWORD]
    _kernel32.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    _kernel32.Process32FirstW.argtypes = [wintypes.HANDLE, ctypes.POINTER(_PROCESSENTRY32W)]
    _kernel32.Process32FirstW.restype = wintypes.BOOL
    _kernel32.Process32NextW.argtypes = [wintypes.HANDLE, ctypes.POINTER(_PROCESSENTRY32W)]
    _kernel32.Process32NextW.restype = wintypes.BOOL
    _kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    _kernel32.CloseHandle.restype = wintypes.BOOL
    _kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    _kernel32.OpenProcess.restype = wintypes.HANDLE
    _kernel32.GetProcessTimes.argtypes = [
        wintypes.HANDLE,
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
    ]
    _kernel32.GetProcessTimes.restype = wintypes.BOOL
    _kernel32.GlobalMemoryStatusEx.argtypes = [ctypes.POINTER(_MEMORYSTATUSEX)]
    _kernel32.GlobalMemoryStatusEx.restype = wintypes.BOOL
    _kernel32.GetSystemPowerStatus.argtypes = [ctypes.POINTER(_SYSTEM_POWER_STATUS)]
    _kernel32.GetSystemPowerStatus.restype = wintypes.BOOL

    _psapi.GetProcessMemoryInfo.argtypes = [
        wintypes.HANDLE,
        ctypes.POINTER(_PROCESS_MEMORY_COUNTERS),
        wintypes.DWORD,
    ]
    _psapi.GetProcessMemoryInfo.restype = wintypes.BOOL

    def _win_snapshot_processes() -> list[tuple[int, int, str]]:
        handle = _kernel32.CreateToolhelp32Snapshot(_TH32CS_SNAPPROCESS, 0)
        if not handle or handle == _INVALID_HANDLE_VALUE:
            return []
        entries: list[tuple[int, int, str]] = []
        try:
            pe = _PROCESSENTRY32W()
            pe.dwSize = ctypes.sizeof(_PROCESSENTRY32W)
            ok = _kernel32.Process32FirstW(handle, ctypes.byref(pe))
            while ok:
                entries.append((int(pe.th32ProcessID), int(pe.th32ParentProcessID), str(pe.szExeFile)))
                ok = _kernel32.Process32NextW(handle, ctypes.byref(pe))
        finally:
            _kernel32.CloseHandle(handle)
        return entries

    def _filetime_to_sec(ft: wintypes.FILETIME) -> float:
        return ((int(ft.dwHighDateTime) << 32) | int(ft.dwLowDateTime)) * 1e-7

    def _win_read_pid_cpu_rss(pid: int) -> tuple[float, float] | None:
        handle = _kernel32.OpenProcess(_PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
        if not handle:
            return None
        try:
            ct = wintypes.FILETIME()
            et = wintypes.FILETIME()
            kt = wintypes.FILETIME()
            ut = wintypes.FILETIME()
            if not _kernel32.GetProcessTimes(handle, ctypes.byref(ct), ctypes.byref(et), ctypes.byref(kt), ctypes.byref(ut)):
                return None
            cpu_s = _filetime_to_sec(kt) + _filetime_to_sec(ut)

            pmc = _PROCESS_MEMORY_COUNTERS()
            pmc.cb = ctypes.sizeof(_PROCESS_MEMORY_COUNTERS)
            rss_mb = 0.0
            if _psapi.GetProcessMemoryInfo(handle, ctypes.byref(pmc), pmc.cb):
                rss_mb = pmc.WorkingSetSize / (1024.0 * 1024.0)
            return cpu_s, rss_mb
        finally:
            _kernel32.CloseHandle(handle)


def list_descendant_pids(root_pid: int) -> list[int]:
    if IS_WINDOWS:
        procs = _win_snapshot_processes()
        children_map: dict[int, list[int]] = {}
        alive_pids: set[int] = set()
        for pid, ppid, _name in procs:
            alive_pids.add(pid)
            children_map.setdefault(ppid, []).append(pid)

        result: list[int] = []
        stack = [root_pid]
        seen: set[int] = set()
        while stack:
            p = stack.pop()
            if p in seen:
                continue
            seen.add(p)
            if p in alive_pids:
                result.append(p)
                stack.extend(children_map.get(p, []))
        return result

    children_map = {}
    for entry in os.listdir("/proc"):
        if not entry.isdigit():
            continue
        pid = int(entry)
        try:
            stat_text = Path(f"/proc/{pid}/stat").read_text(encoding="utf-8")
            rparen = stat_text.rfind(")")
            if rparen < 0:
                continue
            ppid = int(stat_text[rparen + 2 :].split()[1])
            children_map.setdefault(ppid, []).append(pid)
        except OSError:
            continue

    result = []
    stack = [root_pid]
    seen = set()
    while stack:
        p = stack.pop()
        if p in seen:
            continue
        seen.add(p)
        if os.path.exists(f"/proc/{p}/stat"):
            result.append(p)
            stack.extend(children_map.get(p, []))
    return result


def read_pid_drm_memory(pid: int) -> tuple[float, float]:
    if IS_WINDOWS:
        return 0.0, 0.0
    fdinfo_dir = f"/proc/{pid}/fdinfo"
    try:
        entries = os.listdir(fdinfo_dir)
    except OSError:
        return 0.0, 0.0

    clients_vram: dict[str, float] = {}
    clients_gtt: dict[str, float] = {}
    for fd_name in entries:
        try:
            text = Path(f"{fdinfo_dir}/{fd_name}").read_text(encoding="utf-8")
        except OSError:
            continue
        if "drm-driver:" not in text:
            continue
        client_id = fd_name
        vram_res = vram_mem = gtt_res = gtt_mem = None
        is_amdgpu = False
        for line in text.splitlines():
            if line.startswith("drm-driver:"):
                is_amdgpu = "amdgpu" in line
            elif line.startswith("drm-client-id:"):
                client_id = line.split(":", 1)[1].strip()
            elif line.startswith("drm-resident-vram:"):
                vram_res = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-memory-vram:"):
                vram_mem = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-resident-gtt:"):
                gtt_res = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-memory-gtt:"):
                gtt_mem = parse_drm_size_to_mb(line.split(":", 1)[1])
        if not is_amdgpu:
            continue
        vram = vram_res if vram_res is not None else (vram_mem or 0.0)
        gtt = gtt_res if gtt_res is not None else (gtt_mem or 0.0)
        if vram > clients_vram.get(client_id, 0.0):
            clients_vram[client_id] = vram
        if gtt > clients_gtt.get(client_id, 0.0):
            clients_gtt[client_id] = gtt

    return sum(clients_vram.values()), sum(clients_gtt.values())


def read_pid_metrics(pid: int) -> tuple[float, float, float, float] | None:
    if IS_WINDOWS:
        res = _win_read_pid_cpu_rss(pid)
        if res is None:
            return None
        cpu_s, rss_mb = res
        return cpu_s, rss_mb, 0.0, 0.0

    try:
        stat_text = Path(f"/proc/{pid}/stat").read_text(encoding="utf-8")
        rparen = stat_text.rfind(")")
        if rparen < 0:
            return None
        fields = stat_text[rparen + 2 :].split()
        cpu_s = (int(fields[11]) + int(fields[12])) / CLK_TCK

        rss_kb = 0
        for line in Path(f"/proc/{pid}/status").read_text(encoding="utf-8").splitlines():
            if line.startswith("VmRSS:"):
                rss_kb = int(line.split()[1])
                break
        vram_mb, gtt_mb = read_pid_drm_memory(pid)
        return cpu_s, rss_kb / 1024.0, vram_mb, gtt_mb
    except (OSError, IndexError, ValueError):
        return None


def sample_tree(
    root_pid: int,
    per_pid_max_cpu: dict[int, float],
    query_vram: bool = True,
) -> tuple[float, float, float, float, dict[int, tuple[float, float, float, float]]]:
    pids = list_descendant_pids(root_pid)
    snapshot: dict[int, tuple[float, float, float, float]] = {}
    total_rss = total_vram = total_gtt = 0.0

    nv_pid_vram: dict[int, float] = {}
    if query_vram and (IS_WINDOWS or PRIMARY_VRAM_USED_SYSFS is None):
        # Windows 上 OpenGL 游戏进程不会出现在 --query-compute-apps 结果中，仅刷新总显存缓存。
        nv_pid_vram, _ = query_nvidia_smi_vram_cached(include_apps=not IS_WINDOWS)

    for pid in pids:
        m = read_pid_metrics(pid)
        if m is None:
            continue
        cpu_s, rss_mb, vram_mb, gtt_mb = m
        if vram_mb <= 0.0 and pid in nv_pid_vram:
            vram_mb = nv_pid_vram[pid]
        snapshot[pid] = (cpu_s, rss_mb, vram_mb, gtt_mb)
        if cpu_s > per_pid_max_cpu.get(pid, 0.0):
            per_pid_max_cpu[pid] = cpu_s
        total_rss += rss_mb
        total_vram += vram_mb
        total_gtt += gtt_mb

    return sum(per_pid_max_cpu.values()), total_rss, total_vram, total_gtt, snapshot


def slice_sys_metrics(
    samples: list[dict[str, Any]],
    start_ms: int,
    end_ms: int,
    game_pid: int | None,
) -> dict[str, float]:
    if not samples or end_ms <= start_ms:
        return {
            "wallSec": 0.0, "cpuSec": 0.0, "avgCores": 0.0,
            "avgRssMb": 0.0, "peakRssMb": 0.0,
            "avgVramMb": 0.0, "peakVramMb": 0.0,
            "avgGttMb": 0.0, "peakGttMb": 0.0,
        }

    def interp_cpu(target_ms: int) -> float:
        if target_ms <= samples[0]["wallMs"]:
            return samples[0]["treeCpuSec"]
        if target_ms >= samples[-1]["wallMs"]:
            return samples[-1]["treeCpuSec"]
        for i in range(1, len(samples)):
            if samples[i]["wallMs"] >= target_ms:
                a, b = samples[i - 1], samples[i]
                span = max(1, b["wallMs"] - a["wallMs"])
                return a["treeCpuSec"] + (b["treeCpuSec"] - a["treeCpuSec"]) * ((target_ms - a["wallMs"]) / span)
        return samples[-1]["treeCpuSec"]

    cpu_sec = max(0.0, interp_cpu(end_ms) - interp_cpu(start_ms))
    wall_sec = (end_ms - start_ms) / 1000.0

    rss_vals: list[float] = []
    vram_vals: list[float] = []
    gtt_vals: list[float] = []
    for s in samples:
        if start_ms <= s["wallMs"] <= end_ms:
            if game_pid is not None and game_pid in s["perPidRss"]:
                rss_vals.append(s["perPidRss"][game_pid])
                vram_vals.append(s.get("perPidVram", {}).get(game_pid, s.get("treeVramMb", 0.0)))
                gtt_vals.append(s.get("perPidGtt", {}).get(game_pid, s.get("treeGttMb", 0.0)))
            else:
                rss_vals.append(s["treeRssMb"])
                vram_vals.append(s.get("treeVramMb", 0.0))
                gtt_vals.append(s.get("treeGttMb", 0.0))
    if not rss_vals:
        rss_vals = [samples[-1]["treeRssMb"]]
        vram_vals = [samples[-1].get("treeVramMb", 0.0)]
        gtt_vals = [samples[-1].get("treeGttMb", 0.0)]

    return {
        "wallSec": round(wall_sec, 3),
        "cpuSec": round(cpu_sec, 3),
        "avgCores": round(cpu_sec / wall_sec, 3) if wall_sec > 0 else 0.0,
        "avgRssMb": round(sum(rss_vals) / len(rss_vals), 1),
        "peakRssMb": round(max(rss_vals), 1),
        "avgVramMb": round(sum(vram_vals) / len(vram_vals), 1),
        "peakVramMb": round(max(vram_vals), 1),
        "avgGttMb": round(sum(gtt_vals) / len(gtt_vals), 1),
        "peakGttMb": round(max(gtt_vals), 1),
    }


def detect_host_interference() -> list[str]:
    warnings: list[str] = []
    ide_tokens = ("antigravity", "vscode", "code", "cursor")

    if IS_WINDOWS:
        procs = _win_snapshot_processes()
        parent_map = {pid: (ppid, name) for pid, ppid, name in procs}
        cur = os.getpid()
        visited: set[int] = set()
        found_ide: list[str] = []
        while cur and cur not in visited and cur in parent_map:
            visited.add(cur)
            ppid, name = parent_map[cur]
            lower_name = name.lower()
            if any(tok in lower_name for tok in ("antigravity", "code.exe", "cursor.exe", "idea64.exe")):
                if name not in found_ide:
                    found_ide.append(name)
            cur = ppid
        if found_ide:
            warnings.append(
                f"当前运行在 IDE 或编辑器子进程中（{', '.join(found_ide)}），建议改用独立的 Windows 终端或 PowerShell 窗口运行，避免后台索引与界面渲染抢占 CPU/GPU。"
            )

        pwr = _SYSTEM_POWER_STATUS()
        if _kernel32.GetSystemPowerStatus(ctypes.byref(pwr)):
            if pwr.ACLineStatus == 0:
                pct = f"{pwr.BatteryLifePercent}%" if pwr.BatteryLifePercent <= 100 else "未知"
                warnings.append(
                    f"检测到笔记本当前未接通交流电源（电池电量 {pct}），电池供电会触发功耗限制并明显拉低帧率，请接通电源适配器后再跑分。"
                )
        return warnings

    cgroup_path = Path("/proc/self/cgroup")
    if cgroup_path.is_file():
        try:
            cgroup_text = cgroup_path.read_text(encoding="utf-8", errors="ignore").lower()
            matched = [tok for tok in ide_tokens if tok in cgroup_text]
            if matched:
                warnings.append(
                    f"检测到当前进程处于编辑器 cgroup 中（匹配关键字: {', '.join(matched)}），建议在独立系统终端运行以减少性能波动。"
                )
        except OSError:
            pass

    if any(k.startswith("ANTIGRAVITY_") for k in os.environ):
        warnings.append("检测到环境变量包含 ANTIGRAVITY_*，当前可能处于 Antigravity 会话内，建议改用独立系统终端运行基准测试。")

    return warnings


def parse_events(events_path: Path) -> dict[str, dict[str, Any]]:
    events: dict[str, dict[str, Any]] = {}
    if not events_path.exists():
        return events
    for line in events_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
            events[obj["event"]] = obj
        except json.JSONDecodeError:
            continue
    return events


def parse_graphicslib_stats(log_text: str) -> list[dict[str, Any]]:
    entries: list[dict[str, Any]] = []
    block_re = re.compile(
        r"基准测试统计数据 \[([^\]]+)\] \(进度: (\d+)%\):\s*"
        r".*?平均帧率:\s*([\d.]+)\s*"
        r".*?最低帧率:\s*([\d.]+)\s*"
        r".*?帧时间波动:\s*([\d.]+)ms\s*"
        r".*?平均帧时间波动:\s*([\d.]+)ms\s*"
        r".*?平均内存占用:\s*([\d.]+)GB\s*"
        r".*?游戏速度:\s*([\d.]+)%\s*"
        r".*?战场规模:\s*(\d+)",
        re.S,
    )
    for m in block_re.finditer(log_text):
        entries.append({
            "time": m.group(1),
            "progressPct": int(m.group(2)),
            "glAvgFps": float(m.group(3)),
            "glMinFps": float(m.group(4)),
            "glStdevMs": float(m.group(5)),
            "glAvgStdevMs": float(m.group(6)),
            "glMemGb": float(m.group(7)),
            "glGameSpeedPct": float(m.group(8)),
            "glBattleSize": int(m.group(9)),
        })
    return entries


def load_prep_metrics(bench_dir: Path) -> dict[str, Any]:
    path = bench_dir / "prep_metrics.json"
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"[warn] 无法读取 {path}: {exc}", file=sys.stderr)
        return {}


def save_prep_metrics(bench_dir: Path, metrics: dict[str, Any]) -> None:
    (bench_dir / "prep_metrics.json").write_text(
        json.dumps(metrics, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


def apply_windows_gpu_preference(java_executables: list[Path], gpu_profile: str) -> list[str]:
    """在 Windows 上为指定 java.exe 写入 DirectX UserGpuPreferences（nvidia=2 / intel=1）。"""
    if not IS_WINDOWS or gpu_profile not in ("nvidia", "intel"):
        return []
    pref_val = "GpuPreference=2;" if gpu_profile == "nvidia" else "GpuPreference=1;"
    applied: list[str] = []
    try:
        import winreg  # type: ignore[import-not-found]
    except ImportError:
        print("[warn] 当前 Python 缺少 winreg 模块，无法自动设置 Windows 图形首选项", file=sys.stderr)
        return []

    key_path = r"Software\Microsoft\DirectX\UserGpuPreferences"
    seen: set[str] = set()
    try:
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, key_path) as key:
            for exe in java_executables:
                if not exe or not exe.is_file():
                    continue
                norm = str(exe.resolve())
                low = norm.lower()
                if low in seen:
                    continue
                seen.add(low)
                winreg.SetValueEx(key, norm, 0, winreg.REG_SZ, pref_val)
                applied.append(norm)
    except OSError as exc:
        print(f"[warn] 写入 Windows UserGpuPreferences 失败: {exc}", file=sys.stderr)
    return applied


def _collect_windows_hardware(gpu_profile: str = "auto") -> tuple[str, float, str, str, str, str]:
    cpu_model = platform.processor() or "unknown"
    try:
        import winreg

        with winreg.OpenKey(
            winreg.HKEY_LOCAL_MACHINE,
            r"HARDWARE\DESCRIPTION\System\CentralProcessor\0",
        ) as key:
            val, _ = winreg.QueryValueEx(key, "ProcessorNameString")
            if isinstance(val, str) and val.strip():
                cpu_model = val.strip()
    except OSError:
        pass

    mem_total_gb = 0.0
    if IS_WINDOWS:
        ms = _MEMORYSTATUSEX()
        ms.dwLength = ctypes.sizeof(_MEMORYSTATUSEX)
        if _kernel32.GlobalMemoryStatusEx(ctypes.byref(ms)):
            mem_total_gb = round(ms.ullTotalPhys / (1024.0 ** 3), 1)

    gpu_renderer = "unknown"
    gl_version = "unknown"
    if gpu_profile != "intel":
        smi = _find_nvidia_smi()
        if smi is not None:
            try:
                out = subprocess.check_output(
                    [smi, "--query-gpu=name,driver_version", "--format=csv,noheader"],
                    stderr=subprocess.DEVNULL,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    timeout=5,
                    creationflags=_win_no_window_flags(),
                ).strip()
                if out:
                    first = out.splitlines()[0]
                    parts = [p.strip() for p in first.split(",", 1)]
                    if parts and parts[0]:
                        gpu_renderer = parts[0]
                    if len(parts) > 1 and parts[1]:
                        gl_version = f"NVIDIA Driver {parts[1]}"
            except (OSError, subprocess.SubprocessError) as exc:
                global _WIN_GPU_WARNED
                if not _WIN_GPU_WARNED:
                    _WIN_GPU_WARNED = True
                    print(f"[warn] 通过 nvidia-smi 读取 Windows GPU 信息失败，尝试回退 PowerShell 查询: {exc}", file=sys.stderr)

    if gpu_renderer == "unknown":
        try:
            ps_cmd = [
                "powershell.exe",
                "-NoProfile",
                "-Command",
                "Get-CimInstance Win32_VideoController | Select-Object Name,DriverVersion | ConvertTo-Json -Compress",
            ]
            out = subprocess.check_output(
                ps_cmd,
                stderr=subprocess.DEVNULL,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=10,
                creationflags=_win_no_window_flags(),
            ).strip()
            if out:
                data = json.loads(out)
                items = data if isinstance(data, list) else [data]
                if gpu_profile == "intel":
                    chosen = next(
                        (it for it in items if isinstance(it, dict) and "intel" in str(it.get("Name", "")).lower()),
                        items[0] if items else None,
                    )
                else:
                    chosen = next(
                        (it for it in items if isinstance(it, dict) and any(k in str(it.get("Name", "")).lower() for k in ("nvidia", "radeon", "geforce", "rtx", "gtx", "arc"))),
                        items[0] if items else None,
                    )
                if isinstance(chosen, dict):
                    gpu_renderer = str(chosen.get("Name") or "unknown")
                    drv = str(chosen.get("DriverVersion") or "").strip()
                    if drv:
                        gl_version = f"Driver {drv}"
        except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
            print(f"[warn] 通过 PowerShell 查询 Win32_VideoController 失败，将在战斗报告阶段从 OpenGL 补全 GPU 信息: {exc}", file=sys.stderr)

    return cpu_model, mem_total_gb, gpu_renderer, gl_version, platform.platform(), "windows-desktop"


def collect_environment(
    java_bin: Path,
    bench_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    measure_sec: int,
    gc_overrides: dict[str, str] | None = None,
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
    gpu_profile: str = "auto",
    java_overrides: dict[str, str] | None = None,
) -> dict[str, Any]:
    def cmd_out(cmd: list[str], extra_env: dict[str, str] | None = None) -> str:
        try:
            return subprocess.check_output(
                cmd,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                env=extra_env,
                creationflags=_win_no_window_flags(),
            ).strip()
        except Exception:
            return "unknown"

    cpu_cores = os.cpu_count() or 1
    if IS_WINDOWS:
        cpu_model, mem_total_gb, gpu_renderer, gl_version, os_full, display_session = _collect_windows_hardware(gpu_profile)
    else:
        cpu_model = "unknown"
        lscpu = cmd_out(["lscpu"], extra_env={**os.environ, "LC_ALL": "C"})
        for line in lscpu.splitlines():
            if "Model name" in line or "型号名称" in line:
                parts = re.split(r"[:：]", line, maxsplit=1)
                if len(parts) == 2:
                    cpu_model = parts[1].strip()
                break

        mem_total_gb = 0.0
        try:
            for line in Path("/proc/meminfo").read_text(encoding="utf-8").splitlines():
                if line.startswith("MemTotal:"):
                    mem_total_gb = round(int(line.split()[1]) / (1024.0 * 1024.0), 1)
                    break
        except OSError:
            pass

        gpu_renderer = gl_version = "unknown"
        for line in cmd_out(["glxinfo", "-B"]).splitlines():
            stripped = line.strip()
            if stripped.startswith("OpenGL renderer string:"):
                gpu_renderer = stripped.split(":", 1)[1].strip()
            elif stripped.startswith("OpenGL core profile version string:"):
                gl_version = stripped.split(":", 1)[1].strip()

        os_name = "Linux"
        try:
            for line in Path("/etc/os-release").read_text(encoding="utf-8").splitlines():
                if line.startswith("PRETTY_NAME="):
                    os_name = line.split("=", 1)[1].strip().strip('"')
                    break
        except OSError:
            pass

        kernel = cmd_out(["uname", "-r"])
        os_full = f"{os_name} (Linux {kernel})"
        display_session = os.environ.get("XDG_SESSION_TYPE", "unknown")

    _, java_ver = probe_java_major_version(java_bin)

    enabled_mods: list[str] = []
    base_mods_path = bench_dir / "mods" / "enabled_mods.base.json"
    if not base_mods_path.exists():
        base_mods_path = bench_dir / "mods" / "enabled_mods.json"
    if base_mods_path.is_file():
        try:
            enabled_mods = list(json.loads(base_mods_path.read_text(encoding="utf-8")).get("enabledMods", []))
        except (OSError, json.JSONDecodeError):
            enabled_mods = []

    glib_version = "unknown"
    glib_info = bench_dir / "mods" / "GraphicsLib" / "mod_info.json"
    if glib_info.is_file():
        m_gl = re.search(r'"version"\s*:\s*"([^"]+)"', glib_info.read_text(encoding="utf-8", errors="ignore"))
        if m_gl:
            glib_version = m_gl.group(1)

    sso_mods_dir = bench_dir / "ssoptimizer" / "mods"
    sso_mods = sorted(p.name for p in sso_mods_dir.glob("*.jar")) if sso_mods_dir.is_dir() else []

    return {
        "timestamp": datetime.now().isoformat(timespec="seconds"),
        "cpu": f"{cpu_model} ({cpu_cores} logical threads)",
        "logicalThreads": cpu_cores,
        "memoryGiB": mem_total_gb,
        "gpu": gpu_renderer,
        "opengl": gl_version,
        "os": os_full,
        "displaySession": display_session,
        "gpuProfile": gpu_profile,
        "jre": java_ver,
        "javaOverrides": dict(java_overrides) if java_overrides else {},
        "jvmHeapGc": f"-Xms{heap_min} -Xmx{heap_max}, ZGC",
        "gcOverrides": gc_overrides or {},
        "gameVersion": "Starsector 0.98a-RC8",
        "modCount": len(enabled_mods),
        "graphicsLibVersion": glib_version,
        "ssoMods": sso_mods,
        "mission": mission,
        "resolution": f"{resolution}, 窗口化, vsync=false, fps上限=1000, sound=false",
        "combatWindow": f"预热 {warmup_sec}s + 采样 {measure_sec}s",
        "prepMetrics": load_prep_metrics(bench_dir),
    }


def nested_get(data: Any, *keys: str, default: Any = None) -> Any:
    cur = data
    for k in keys:
        if not isinstance(cur, dict):
            return default
        cur = cur.get(k)
    return default if cur is None else cur


def fmt_s(v: Any) -> str:
    return f"{v:.2f} s" if isinstance(v, (int, float)) else "N/A"


def fmt_fps(v: Any) -> str:
    return f"{v:.1f} FPS" if isinstance(v, (int, float)) else "N/A"


def fmt_ms(v: Any) -> str:
    return f"{v:.2f} ms" if isinstance(v, (int, float)) else "N/A"


def fmt_gib(v: Any) -> str:
    return f"{v / 1024.0:.2f} GiB" if isinstance(v, (int, float)) else "N/A"


def fmt_mib_or_gib(v: Any) -> str:
    if not isinstance(v, (int, float)):
        return "N/A"
    return f"{v / 1024.0:.2f} GiB" if v >= 1024.0 else f"{v:.0f} MiB"


def fmt_cpu(cores: Any, threads: int) -> str:
    if not isinstance(cores, (int, float)):
        return "N/A"
    return f"{cores:.2f} 核 ({(cores / max(1, threads)) * 100.0:.1f}%)"


def fmt_pair_ms(p95: Any, p99: Any) -> str:
    if isinstance(p95, (int, float)) and isinstance(p99, (int, float)):
        return f"{p95:.2f} / {p99:.2f} ms"
    return "N/A"


def format_env_section(title: str, env: dict[str, Any], jre_note: str, mod_prefix: str = "基础启用") -> list[str]:
    lines = [
        f"# {title}",
        "",
        "## 测试环境",
        "",
        f"- **测试时间**：{env['timestamp']}",
        f"- **CPU**：{env['cpu']}",
        f"- **内存**：{env['memoryGiB']} GiB",
        f"- **显卡 / 驱动**：{env['gpu']}（{env['opengl']}）",
        f"- **操作系统**：{env['os']}（{env['displaySession']}）",
        f"- **Java 运行时**：{env['jre']}（{jre_note}）",
        f"- **游戏与模组**：{env['gameVersion']}，{mod_prefix} **{env['modCount']}** 个模组（含 GraphicsLib {env.get('graphicsLibVersion', 'unknown')}）",
        f"- **场景与画面**：{env['mission']}，{env['resolution']}，{env['combatWindow']}",
    ]
    excluded = env.get("excludedMods") or []
    if excluded:
        reason = str(env.get("excludeReason") or "").strip()
        mods_text = ", ".join(f"`{m}`" for m in excluded)
        suffix = f"（{reason}）" if reason else ""
        lines.append(f"- **统一排除模组**：{mods_text}{suffix}")
    lines.append("")
    return lines


def format_metrics_table(
    headers: list[str],
    keys: list[str],
    rows: list[tuple[str, Callable[[str], str]]],
) -> list[str]:
    lines = [
        "## 核心指标对比",
        "",
        "| 指标 | " + " | ".join(headers) + " |",
        "| --- | " + " | ".join("---:" for _ in headers) + " |",
    ]
    for label, fn in rows:
        lines.append(f"| {label} | " + " | ".join(fn(k) for k in keys) + " |")
    return lines
