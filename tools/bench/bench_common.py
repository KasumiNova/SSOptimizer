#!/usr/bin/env python3
"""
SSOptimizer 基准测试工具链公共模块：
版本探测、JVM 参数生成、/proc 与 amdgpu fdinfo 进程树采样、日志与环境采集、Markdown 报告格式化。
"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path
from typing import Any, Callable

REPO_ROOT = Path(__file__).resolve().parents[2]
BENCH_TOOLS_DIR = Path(__file__).resolve().parent
DEFAULT_DEV_DIR = REPO_ROOT / ".dev"

ENV_BENCH_DIR = "SSO_BENCH_DIR"
ENV_SOURCE_GAME = "SSO_BENCH_SOURCE_GAME"
ENV_FR_BENCH = "SSO_BENCH_FR_DIR"
ENV_JAVA_BIN = "SSO_BENCH_JAVA"

CLK_TCK = os.sysconf(os.sysconf_names["SC_CLK_TCK"])

GC_FLAG_MAP = {
    "zgc": "-XX:+UseZGC",
    "shenandoah": "-XX:+UseShenandoahGC",
    "g1": "-XX:+UseG1GC",
}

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


def detect_sso_version() -> str:
    gradle_file = REPO_ROOT / "build.gradle.kts"
    if gradle_file.is_file():
        m = re.search(r'^\s*version\s*=\s*"([^"]+)"', gradle_file.read_text(encoding="utf-8"), re.M)
        if m:
            return m.group(1)
    return "0.4.1"


def env_path(var_name: str) -> Path | None:
    value = os.environ.get(var_name, "").strip()
    return Path(value) if value else None


def resolve_java_bin(explicit: Path | None, source_game: Path | None, bench_dir: Path) -> Path:
    if explicit is not None:
        return explicit
    candidates: list[Path] = []
    if source_game is not None:
        candidates.append(source_game / "zulu25_linux" / "bin" / "java")
    candidates.append(bench_dir / "zulu25_linux" / "bin" / "java")
    java_home = os.environ.get("JAVA_HOME", "").strip()
    if java_home:
        candidates.append(Path(java_home) / "bin" / "java")
    which_java = shutil.which("java")
    if which_java:
        candidates.append(Path(which_java))
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise SystemExit(
        f"未找到可用 Java 25 可执行文件，请通过 --java-bin 或环境变量 {ENV_JAVA_BIN} / JAVA_HOME 指定"
    )


def write_sso_jvm_args(
    work_dir: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    *,
    heap_min: str = "4g",
    heap_max: str = "12g",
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

    lines = [
        f"-Xms{heap_min}",
        f"-Xmx{heap_max}",
        "-Xss4096k",
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:+PrintCommandLineFlags",
        "-XX:+TieredCompilation",
        "-XX:+AlwaysPreTouch",
        "-XX:+ParallelRefProcEnabled",
        *gc_flags,
        *extra_jvm_flags,
        "-XX:ReservedCodeCacheSize=512m",
        "-XX:LiveNodeCountInliningCutoff=12000",
        "-XX:CompilerDirectivesFile=${compilerDirectives}",
        "-Djdk.xml.maxElementDepth=10000",
        "-Djava.util.Arrays.useLegacyMergeSort=true",
        "--enable-preview",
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
    best_path: Path | None = None
    best_total = 0
    for total_path in sorted(Path("/sys/class/drm").glob("card*/device/mem_info_vram_total")):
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


def read_sysfs_vram_mb() -> float | None:
    if PRIMARY_VRAM_USED_SYSFS is None:
        return None
    try:
        return int(PRIMARY_VRAM_USED_SYSFS.read_text(encoding="utf-8").strip()) / (1024.0 * 1024.0)
    except (OSError, ValueError):
        return None


def list_descendant_pids(root_pid: int) -> list[int]:
    children_map: dict[int, list[int]] = {}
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

    result: list[int] = []
    stack = [root_pid]
    seen: set[int] = set()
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
) -> tuple[float, float, float, float, dict[int, tuple[float, float, float, float]]]:
    pids = list_descendant_pids(root_pid)
    snapshot: dict[int, tuple[float, float, float, float]] = {}
    total_rss = total_vram = total_gtt = 0.0
    for pid in pids:
        m = read_pid_metrics(pid)
        if m is None:
            continue
        cpu_s, rss_mb, vram_mb, gtt_mb = m
        snapshot[pid] = m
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


def collect_environment(
    java_bin: Path,
    bench_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    measure_sec: int,
    gc_overrides: dict[str, str] | None = None,
) -> dict[str, Any]:
    def cmd_out(cmd: list[str], extra_env: dict[str, str] | None = None) -> str:
        try:
            return subprocess.check_output(cmd, stderr=subprocess.STDOUT, text=True, env=extra_env).strip()
        except Exception:
            return "unknown"

    cpu_model = "unknown"
    cpu_cores = os.cpu_count() or 1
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

    java_ver = (cmd_out([str(java_bin), "-version"]).splitlines() or ["unknown"])[0]
    os_name = "Linux"
    try:
        for line in Path("/etc/os-release").read_text(encoding="utf-8").splitlines():
            if line.startswith("PRETTY_NAME="):
                os_name = line.split("=", 1)[1].strip().strip('"')
                break
    except OSError:
        pass

    kernel = cmd_out(["uname", "-r"])
    base_mods_path = bench_dir / "mods" / "enabled_mods.base.json"
    if not base_mods_path.exists():
        base_mods_path = bench_dir / "mods" / "enabled_mods.json"
    enabled_mods = json.loads(base_mods_path.read_text(encoding="utf-8"))["enabledMods"]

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
        "os": f"{os_name} (Linux {kernel})",
        "displaySession": os.environ.get("XDG_SESSION_TYPE", "unknown"),
        "jre": java_ver,
        "jvmHeapGc": "-Xms4g -Xmx12g, ZGC",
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
    return [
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
        "",
    ]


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
