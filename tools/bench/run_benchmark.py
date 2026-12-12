#!/usr/bin/env python3
"""
SSOptimizer / FastRender / Vanilla 自动化基准测试编排脚本。

在独立隔离的游戏基准目录中以完全一致的 104 模组、JVM 堆/GC 参数、分辨率与
GraphicsLib 基准测试战役（gl_benchmark）分别录制：
  1. 首次启动时间（清缓存冷启）与启动期 CPU / 内存占用
  2. 二次启动时间（热缓存）与启动期 CPU / 内存占用
  3. 战斗阶段预热后帧率（平均 FPS、中位 FPS、1% Low、0.1% Low、P95/P99 帧时间）与战斗期 CPU / 内存占用
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
BENCH_TOOLS_DIR = Path(__file__).resolve().parent
AGENT_JAR = BENCH_TOOLS_DIR / "build" / "bench-agent.jar"
SSO_STAGED_DIR = REPO_ROOT / "build" / "standalone" / "linux" / "obf" / "ssoptimizer"

ENV_BENCH_DIR = "SSO_BENCH_DIR"
ENV_SOURCE_GAME = "SSO_BENCH_SOURCE_GAME"
ENV_FR_BENCH = "SSO_BENCH_FR_DIR"
ENV_JAVA_BIN = "SSO_BENCH_JAVA"

CLK_TCK = os.sysconf(os.sysconf_names["SC_CLK_TCK"])

COMMON_JVM_FLAGS = [
    "-Xms4g",
    "-Xmx12g",
    "-Xss4096k",
    "-XX:+UnlockDiagnosticVMOptions",
    "-XX:+UnlockExperimentalVMOptions",
    "-XX:+TieredCompilation",
    "-XX:+AlwaysPreTouch",
    "-XX:+ParallelRefProcEnabled",
    "-XX:+UseZGC",
    "-XX:ReservedCodeCacheSize=512m",
    "-XX:CompilerDirectivesFile=compiler_directives.txt",
    "-XX:-BytecodeVerificationLocal",
    "-XX:-BytecodeVerificationRemote",
    "-Djdk.xml.maxElementDepth=10000",
    "-Djava.library.path=native/linux",
    "-Djava.util.Arrays.useLegacyMergeSort=true",
    "--enable-preview",
    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
    "--add-opens=java.base/java.util=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
    "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
    "--add-opens=java.base/java.text=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
    "--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED",
    "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
    "-Dcom.fs.starfarer.settings.paths.saves=../saves",
    "-Dcom.fs.starfarer.settings.paths.screenshots=../screenshots",
    "-Dcom.fs.starfarer.settings.paths.mods=../mods",
    "-Dcom.fs.starfarer.settings.paths.logs=../logs",
]

VANILLA_CLASSPATH = [
    "janino.jar",
    "commons-compiler.jar",
    "commons-compiler-jdk.jar",
    "starfarer.api.jar",
    "starfarer_obf.jar",
    "jogg-0.0.7.jar",
    "jorbis-0.0.15.jar",
    "json.jar",
    "lwjgl.jar",
    "jinput.jar",
    "log4j-1.2.9.jar",
    "lwjgl_util.jar",
    "fs.sound_obf.jar",
    "fs.common_obf.jar",
    "xstream-1.4.21_miko.jar",
    "mxparser-1.2.2.jar",
    "xmlpull-1.1.3.1.jar",
    "txw2-3.0.2.jar",
    "jaxb-api-2.4.0-b180830.0359.jar",
    "webp-imageio-0.1.6.jar",
]


def ensure_symlink(dst: Path, src: Path) -> None:
    if dst.is_symlink():
        if os.readlink(dst) == str(src):
            return
        dst.unlink()
    elif dst.exists():
        if dst.is_dir():
            shutil.rmtree(dst)
        else:
            dst.unlink()
    dst.symlink_to(src)


def reflink_copy_dir(src: Path, dst: Path) -> None:
    if dst.is_symlink():
        dst.unlink()
    elif dst.exists():
        shutil.rmtree(dst)
    subprocess.check_call(["cp", "-aL", "--reflink=auto", str(src), str(dst)])


def fix_linux_case_aliases(bench_dir: Path) -> int:
    """扫描 bench mods 中的资源引用，为 Linux 大小写失配的贴图/音频自动建立零拷贝别名。"""
    mods_dir = bench_dir / "mods"
    core_dir = bench_dir / "starsector-core"
    # 构建每个 mod 内小写相对路径 -> 真实 Path 映射
    mod_files: dict[str, list[tuple[Path, Path]]] = {}
    all_exact: set[str] = set()
    for base in (core_dir, *sorted(p for p in mods_dir.iterdir() if p.is_dir())):
        for sub in ("graphics", "sounds", "data"):
            sub_dir = base / sub
            if not sub_dir.is_dir():
                continue
            for root, _dirs, files in os.walk(sub_dir):
                for fn in files:
                    full = Path(root) / fn
                    rel = full.relative_to(base).as_posix()
                    all_exact.add(rel)
                    if base != core_dir:
                        mod_files.setdefault(rel.lower(), []).append((base, full))

    path_re = re.compile(r'"((?:graphics|sounds)/[^"\r\n\\]+\.(?:png|jpg|jpeg|ogg|wav|fnt))"')
    csv_re = re.compile(r'(?:^|[,;\s])((?:graphics|sounds)/[^\s,;"\r\n\\]+\.(?:png|jpg|jpeg|ogg|wav|fnt))')
    bs_path_re = re.compile(r'((?:graphics|sounds)(?:\\\\|\\)[^"\r\n,;\s]+\.(?:png|jpg|jpeg|ogg|wav|fnt))')
    referenced: set[str] = set()
    scan_exts = {".json", ".ship", ".wpn", ".skin", ".csv", ".variant", ".faction", ".skill", ".system", ".proj"}

    for mod_dir in sorted(p for p in mods_dir.iterdir() if p.is_dir()):
        for root, _dirs, files in os.walk(mod_dir):
            for fn in files:
                if Path(fn).suffix.lower() not in scan_exts:
                    continue
                fp = Path(root) / fn
                try:
                    text = fp.read_text(encoding="utf-8", errors="ignore")
                except OSError:
                    continue
                if "\\" in text and bs_path_re.search(text):
                    fixed_text = bs_path_re.sub(
                        lambda m: m.group(1).replace("\\\\", "/").replace("\\", "/"),
                        text,
                    )
                    if fixed_text != text:
                        fp.write_text(fixed_text, encoding="utf-8")
                        text = fixed_text
                for m in path_re.finditer(text):
                    referenced.add(m.group(1))
                if fn.lower().endswith(".csv"):
                    for m in csv_re.finditer(text):
                        referenced.add(m.group(1))

    created = 0
    # 展开武器序列帧（*_00.png -> *_01..31.png）
    expanded: set[str] = set(referenced)
    frame_re = re.compile(r"^(.*?)00(\.[A-Za-z0-9]+)$")
    for req in referenced:
        fm = frame_re.match(req)
        if fm:
            prefix, ext = fm.group(1), fm.group(2)
            for idx in range(1, 32):
                cand = f"{prefix}{idx:02d}{ext}"
                if cand.lower() in mod_files:
                    expanded.add(cand)

    for req in sorted(expanded):
        if req in all_exact:
            continue
        hits = mod_files.get(req.lower())
        if not hits:
            continue
        mod_root, real_file = hits[0]
        alias_path = mod_root / req
        if alias_path.exists():
            continue
        alias_path.parent.mkdir(parents=True, exist_ok=True)
        subprocess.check_call(["cp", "--reflink=auto", str(real_file), str(alias_path)])
        all_exact.add(req)
        created += 1
    return created


def setup_bench_env(
    bench_dir: Path,
    source_game: Path,
    fr_bench: Path,
    sso_staged: Path,
) -> None:
    print(f"[setup] preparing isolated benchmark dir: {bench_dir}")
    core_dir = bench_dir / "starsector-core"
    mods_dir = bench_dir / "mods"
    logs_dir = bench_dir / "logs"
    screenshots_dir = bench_dir / "screenshots"
    for d in (bench_dir, core_dir, mods_dir, logs_dir, screenshots_dir):
        d.mkdir(parents=True, exist_ok=True)

    # 1. Core jars & config files
    fr_core = fr_bench / "starsector-core"
    core_files = [
        "commons-compiler.jar",
        "commons-compiler-jdk.jar",
        "compiler_directives.txt",
        "fs.common_obf.jar",
        "fs.sound_obf.jar",
        "janino.jar",
        "jaxb-api-2.4.0-b180830.0359.jar",
        "jinput.jar",
        "jogg-0.0.7.jar",
        "jorbis-0.0.15.jar",
        "json.jar",
        "log4j-1.2.9.jar",
        "log4j.properties",
        "lwjgl.jar",
        "lwjgl_util.jar",
        "mxparser-1.2.2.jar",
        "native",
        "starfarer.api.jar",
        "starfarer_obf.jar",
        "txw2-3.0.2.jar",
        "webp-imageio-0.1.6.jar",
        "xmlpull-1.1.3.1.jar",
        "xstream-1.4.21_miko.jar",
    ]
    for name in core_files:
        candidate = fr_core / name
        target = candidate.resolve() if candidate.exists() else (source_game / name)
        if not target.exists():
            raise FileNotFoundError(f"Missing required core asset: {name} (checked {candidate} and {source_game / name})")
        ensure_symlink(core_dir / name, target)

    # Copy fr.jar
    fr_jar_src = fr_core / "fr.jar"
    if not fr_jar_src.exists():
        raise FileNotFoundError(f"Missing fr.jar at {fr_jar_src}")
    shutil.copy2(fr_jar_src, core_dir / "fr.jar")

    # 2. Real btrfs-reflink copies of data/, graphics/, sounds/ so ResourceIndex walkFileTree sees every file
    for res_dir_name in ("data", "graphics", "sounds"):
        reflink_copy_dir(source_game / res_dir_name, core_dir / res_dir_name)

    settings_path = core_dir / "data" / "config" / "settings.json"
    settings_text = settings_path.read_text(encoding="utf-8")
    settings_text = re.sub(r'"vsync"\s*:\s*(true|false)', '"vsync":false', settings_text, count=1)
    settings_text = re.sub(r'"fps"\s*:\s*\d+', '"fps":1000', settings_text, count=1)
    settings_path.write_text(settings_text, encoding="utf-8")

    # 3. Mods: real btrfs-reflink copy of enabled mods from fr_bench/mods
    src_mods = fr_bench / "mods"
    if not src_mods.is_dir():
        raise FileNotFoundError(f"Missing source mods dir: {src_mods}")
    reflink_copy_dir(src_mods, mods_dir)
    alias_count = fix_linux_case_aliases(bench_dir)
    print(f"[setup] created {alias_count} Linux case-compatibility file aliases in bench mods")

    # 4. Saves symlink
    ensure_symlink(bench_dir / "saves", source_game / "saves")

    # 5. Stage latest SSOptimizer 0.2.0 obf into bench_dir/ssoptimizer/
    if not sso_staged.is_dir():
        raise FileNotFoundError(f"Missing staged SSO dir: {sso_staged}. Run stageStandaloneLinuxObf first.")
    sso_dst = bench_dir / "ssoptimizer"
    sso_dst.mkdir(exist_ok=True)
    subprocess.check_call([
        "rsync", "-a", "--delete", "--exclude=work/",
        f"{sso_staged}/", f"{sso_dst}/",
    ])
    print("[setup] benchmark environment ready")


def list_descendant_pids(root_pid: int) -> list[int]:
    """Return [root_pid] + all live descendant PIDs by scanning /proc."""
    children_map: dict[int, list[int]] = {}
    for entry in os.listdir("/proc"):
        if not entry.isdigit():
            continue
        pid = int(entry)
        try:
            with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as f:
                stat_text = f.read()
            rparen = stat_text.rfind(")")
            if rparen < 0:
                continue
            fields = stat_text[rparen + 2 :].split()
            ppid = int(fields[1])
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


def read_pid_metrics(pid: int) -> tuple[float, float] | None:
    """Return (cpu_seconds, rss_mb) for a single PID, or None if exited."""
    try:
        with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as f:
            stat_text = f.read()
        rparen = stat_text.rfind(")")
        if rparen < 0:
            return None
        fields = stat_text[rparen + 2 :].split()
        utime = int(fields[11])
        stime = int(fields[12])
        cpu_s = (utime + stime) / CLK_TCK

        rss_kb = 0
        with open(f"/proc/{pid}/status", "r", encoding="utf-8") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    rss_kb = int(line.split()[1])
                    break
        return cpu_s, rss_kb / 1024.0
    except (OSError, IndexError, ValueError):
        return None


def sample_tree(root_pid: int, per_pid_max_cpu: dict[int, float]) -> tuple[float, float, dict[int, tuple[float, float]]]:
    """Sample all live processes in root_pid's tree.
    Tracks monotonic per-PID CPU max so exited short-lived helper processes don't lose CPU time."""
    pids = list_descendant_pids(root_pid)
    snapshot: dict[int, tuple[float, float]] = {}
    total_rss = 0.0
    for pid in pids:
        m = read_pid_metrics(pid)
        if m is None:
            continue
        cpu_s, rss_mb = m
        snapshot[pid] = (cpu_s, rss_mb)
        if cpu_s > per_pid_max_cpu.get(pid, 0.0):
            per_pid_max_cpu[pid] = cpu_s
        total_rss += rss_mb
    total_cpu = sum(per_pid_max_cpu.values())
    return total_cpu, total_rss, snapshot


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
    """Extract GraphicsLib gl_benchmark periodic stats from log as cross-check."""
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


def slice_cpu_rss(
    samples: list[dict[str, Any]],
    start_ms: int,
    end_ms: int,
    game_pid: int | None,
) -> dict[str, float]:
    """Compute CPU seconds, avg CPU cores, and peak/avg RSS across [start_ms, end_ms]."""
    if not samples or end_ms <= start_ms:
        return {"wallSec": 0.0, "cpuSec": 0.0, "avgCores": 0.0, "avgRssMb": 0.0, "peakRssMb": 0.0}

    def interp_cpu(target_ms: int) -> float:
        if target_ms <= samples[0]["wallMs"]:
            return samples[0]["treeCpuSec"]
        if target_ms >= samples[-1]["wallMs"]:
            return samples[-1]["treeCpuSec"]
        for i in range(1, len(samples)):
            if samples[i]["wallMs"] >= target_ms:
                a, b = samples[i - 1], samples[i]
                span = max(1, b["wallMs"] - a["wallMs"])
                frac = (target_ms - a["wallMs"]) / span
                return a["treeCpuSec"] + (b["treeCpuSec"] - a["treeCpuSec"]) * frac
        return samples[-1]["treeCpuSec"]

    cpu_start = interp_cpu(start_ms)
    cpu_end = interp_cpu(end_ms)
    cpu_sec = max(0.0, cpu_end - cpu_start)
    wall_sec = (end_ms - start_ms) / 1000.0

    rss_vals: list[float] = []
    for s in samples:
        if start_ms <= s["wallMs"] <= end_ms:
            if game_pid is not None and game_pid in s["perPidRss"]:
                rss_vals.append(s["perPidRss"][game_pid])
            else:
                rss_vals.append(s["treeRssMb"])
    if not rss_vals:
        rss_vals = [samples[-1]["treeRssMb"]]

    return {
        "wallSec": round(wall_sec, 3),
        "cpuSec": round(cpu_sec, 3),
        "avgCores": round(cpu_sec / wall_sec, 3) if wall_sec > 0 else 0.0,
        "avgRssMb": round(sum(rss_vals) / len(rss_vals), 1),
        "peakRssMb": round(max(rss_vals), 1),
    }


def write_sso_jvm_args(
    work_dir: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
) -> None:
    work_dir.mkdir(parents=True, exist_ok=True)
    directives_path = work_dir / "compiler-directives.json"
    if not directives_path.exists():
        directives_path.write_text(
            json.dumps(
                [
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
                ],
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )

    lines = [
        "-Xms4g",
        "-Xmx12g",
        "-Xss4096k",
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:+PrintCommandLineFlags",
        "-XX:+TieredCompilation",
        "-XX:+AlwaysPreTouch",
        "-XX:+ParallelRefProcEnabled",
        "-XX:+UseZGC",
        "-XX:+ExplicitGCInvokesConcurrent",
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
        "-Dssoptimizer.bench.exit=true",
        f"-Dssoptimizer.bench.startupOnly={'true' if startup_only else 'false'}",
        "--",
    ]
    (work_dir / "jvm.args").write_text("\n".join(lines) + "\n", encoding="utf-8")


def clear_target_cache(target: str, bench_dir: Path) -> None:
    if target == "sso":
        cache_dir = bench_dir / "ssoptimizer" / "work" / "cache"
        if cache_dir.exists():
            shutil.rmtree(cache_dir)
    # Clear old starsector.log so each run's GraphicsLib output is isolated
    log_file = bench_dir / "logs" / "starsector.log"
    if log_file.exists():
        log_file.unlink()


def build_command(
    target: str,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
) -> tuple[list[str], Path, dict[str, str]]:
    env = os.environ.copy()
    env["JAVA_HOME"] = str(java_bin.parent.parent)
    core_dir = bench_dir / "starsector-core"

    if target in ("vanilla", "fr"):
        cmd = [str(java_bin), *COMMON_JVM_FLAGS]
        if target == "fr":
            cmd.append("-Dcom.genir.renderer.watchdog=0")
            cmd.append(f"-javaagent:{core_dir / 'fr.jar'}")
            cp = ["fr.jar", *VANILLA_CLASSPATH]
            sanitize_illegal = "false"
        else:
            cp = list(VANILLA_CLASSPATH)
            sanitize_illegal = "true"

        cmd.extend([
            f"-javaagent:{AGENT_JAR}",
            "-Dbench.enabled=true",
            f"-Dbench.sanitizeIllegalNames={sanitize_illegal}",
            f"-Dbench.mission={mission}",
            f"-Dbench.warmupSec={warmup_sec}",
            f"-Dbench.durationSec={duration_sec}",
            f"-Dbench.startupOnly={'true' if startup_only else 'false'}",
            "-Dbench.exit=true",
            f"-Dbench.res={resolution}",
            "-Dbench.fullscreen=false",
            "-Dbench.sound=false",
            f"-Dbench.outputDir={run_out_dir}",
            "-classpath",
            ":".join(cp),
            "com.fs.starfarer.StarfarerLauncher",
        ])
        return cmd, core_dir, env

    if target == "sso":
        sso_home = bench_dir / "ssoptimizer"
        write_sso_jvm_args(
            sso_home / "work", run_out_dir, mission, resolution, warmup_sec, duration_sec, startup_only
        )
        cmd = [str(sso_home / "launch.sh"), "--game", str(bench_dir)]
        return cmd, bench_dir, env

    raise ValueError(f"Unknown target: {target}")


def run_single(
    target: str,
    phase_name: str,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
    timeout_sec: int,
    clear_cache: bool,
) -> dict[str, Any]:
    run_out_dir.mkdir(parents=True, exist_ok=True)
    # 清理同目录复测残留产物，避免 APPEND 混入旧事件或误读旧摘要
    for stale_name in ("events.jsonl", "bench-summary.json", "frametimes.csv", "run-result.json", "starsector.log"):
        stale = run_out_dir / stale_name
        if stale.exists():
            stale.unlink()
    if clear_cache:
        clear_target_cache(target, bench_dir)
    else:
        log_file = bench_dir / "logs" / "starsector.log"
        if log_file.exists():
            log_file.unlink()

    cmd, cwd, env = build_command(
        target, bench_dir, java_bin, run_out_dir, mission, resolution, warmup_sec, duration_sec, startup_only
    )
    stdout_path = run_out_dir / "process.log"
    print(f"\n[run] target={target} phase={phase_name} startupOnly={startup_only} clearCache={clear_cache}")

    spawn_wall_ms = int(time.time() * 1000)
    spawn_mono = time.monotonic()
    samples: list[dict[str, Any]] = []
    per_pid_max_cpu: dict[int, float] = {}

    with open(stdout_path, "wb") as log_fh:
        proc = subprocess.Popen(
            cmd,
            cwd=str(cwd),
            env=env,
            stdout=log_fh,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        timed_out = False
        try:
            while True:
                now_ms = int(time.time() * 1000)
                tree_cpu, tree_rss, snap = sample_tree(proc.pid, per_pid_max_cpu)
                samples.append({
                    "wallMs": now_ms,
                    "treeCpuSec": tree_cpu,
                    "treeRssMb": tree_rss,
                    "perPidRss": {pid: vals[1] for pid, vals in snap.items()},
                })
                rc = proc.poll()
                if rc is not None:
                    break
                if time.monotonic() - spawn_mono > timeout_sec:
                    timed_out = True
                    os.killpg(proc.pid, signal.SIGTERM)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        os.killpg(proc.pid, signal.SIGKILL)
                    break
                time.sleep(0.1)
        finally:
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGKILL)
                proc.wait()

    exit_code = proc.returncode
    total_wall_s = time.monotonic() - spawn_mono

    # Archive starsector.log for this run
    game_log_src = bench_dir / "logs" / "starsector.log"
    game_log_text = ""
    if game_log_src.exists():
        shutil.copy2(game_log_src, run_out_dir / "starsector.log")
        game_log_text = (run_out_dir / "starsector.log").read_text(encoding="utf-8", errors="replace")

    events = parse_events(run_out_dir / "events.jsonl")
    summary_path = run_out_dir / "bench-summary.json"
    summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}

    game_pid = summary.get("pid")
    if game_pid is None and "TITLE_READY" in events:
        game_pid = events["TITLE_READY"].get("pid")

    result: dict[str, Any] = {
        "target": target,
        "phase": phase_name,
        "exitCode": exit_code,
        "timedOut": timed_out,
        "spawnWallMs": spawn_wall_ms,
        "totalWallSec": round(total_wall_s, 3),
        "events": events,
        "summary": summary,
    }

    if "TITLE_READY" in events:
        title_ms = int(events["TITLE_READY"]["wallMs"])
        startup_stats = slice_cpu_rss(samples, spawn_wall_ms, title_ms, game_pid)
        result["startup"] = startup_stats

    if not startup_only and "COMBAT_MEASURE_START" in events and "COMBAT_END" in events:
        c_start = int(events["COMBAT_MEASURE_START"]["wallMs"])
        c_end = int(events["COMBAT_END"]["wallMs"])
        combat_sys = slice_cpu_rss(samples, c_start, c_end, game_pid)
        result["combatSys"] = combat_sys
        result["graphicsLibStats"] = parse_graphicslib_stats(game_log_text)

    (run_out_dir / "run-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(
        f"[done] target={target} phase={phase_name} rc={exit_code} timedOut={timed_out} "
        f"startup={result.get('startup', {}).get('wallSec', 'N/A')}s "
        f"avgFps={summary.get('avgFps', 'N/A')} p1Low={summary.get('p1LowFps', 'N/A')}"
    )
    return result


def collect_environment(java_bin: Path, bench_dir: Path, resolution: str, warmup_sec: int, measure_sec: int) -> dict[str, Any]:
    def cmd_out(cmd: list[str]) -> str:
        try:
            return subprocess.check_output(cmd, stderr=subprocess.STDOUT, text=True).strip()
        except Exception:
            return "unknown"

    cpu_model = "unknown"
    cpu_cores = os.cpu_count() or 1
    lscpu_env = {**os.environ, "LC_ALL": "C"}
    try:
        lscpu = subprocess.check_output(["lscpu"], stderr=subprocess.STDOUT, text=True, env=lscpu_env).strip()
    except Exception:
        lscpu = ""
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

    gpu_renderer = "unknown"
    gl_version = "unknown"
    glx = cmd_out(["glxinfo", "-B"])
    for line in glx.splitlines():
        if line.strip().startswith("OpenGL renderer string:"):
            gpu_renderer = line.split(":", 1)[1].strip()
        elif line.strip().startswith("OpenGL core profile version string:"):
            gl_version = line.split(":", 1)[1].strip()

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
    enabled_mods = json.loads((bench_dir / "mods" / "enabled_mods.json").read_text(encoding="utf-8"))["enabledMods"]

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
        "gameVersion": "Starsector 0.98a-RC8",
        "modCount": len(enabled_mods),
        "mission": "GraphicsLib gl_benchmark (基准测试)",
        "resolution": f"{resolution}, 窗口化, vsync=false, fps上限=1000, sound=false",
        "combatWindow": f"预热 {warmup_sec}s + 采样 {measure_sec}s",
    }


def format_markdown_report(env: dict[str, Any], results: dict[str, dict[str, Any]]) -> str:
    threads = max(1, int(env["logicalThreads"]))
    lines = [
        "# Starsector 0.98a-RC8 基准测试报告（原版 vs FastRender vs SSOptimizer）",
        "",
        "## 测试环境",
        "",
        f"- **测试时间**：{env['timestamp']}",
        f"- **CPU**：{env['cpu']}",
        f"- **内存**：{env['memoryGiB']} GiB",
        f"- **显卡 / 驱动**：{env['gpu']}（{env['opengl']}）",
        f"- **操作系统**：{env['os']}（{env['displaySession']}）",
        f"- **Java 运行时**：{env['jre']}（统一 `{env['jvmHeapGc']}`）",
        f"- **游戏与模组**：{env['gameVersion']}，共启用 **{env['modCount']}** 个模组（含 GraphicsLib 1.10.1）",
        f"- **场景与画面**：{env['mission']}，{env['resolution']}，{env['combatWindow']}",
        "",
        "## 核心指标对比",
        "",
        "| 指标 | 原版（Vanilla） | FastRender v1.0.10 | SSOptimizer 0.2.0 |",
        "| --- | ---: | ---: | ---: |",
    ]

    def g(target: str, phase: str, *keys: str, default: Any = None) -> Any:
        cur: Any = results.get(target, {}).get(phase, {})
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

    def fmt_cpu(cores: Any) -> str:
        if not isinstance(cores, (int, float)):
            return "N/A"
        sys_pct = (cores / threads) * 100.0
        return f"{cores:.2f} 核（总占用 {sys_pct:.1f}%）"

    def fmt_rss(v: Any) -> str:
        return f"{v / 1024.0:.2f} GiB" if isinstance(v, (int, float)) else "N/A"

    rows = [
        ("首次启动耗时（冷缓存）", lambda t: fmt_s(g(t, "cold", "startup", "wallSec"))),
        ("二次启动耗时（热缓存）", lambda t: fmt_s(g(t, "warm", "startup", "wallSec"))),
        ("首次启动 CPU 占用（均核）", lambda t: fmt_cpu(g(t, "cold", "startup", "avgCores"))),
        ("首次启动累计 CPU 时间", lambda t: fmt_s(g(t, "cold", "startup", "cpuSec"))),
        ("二次启动 CPU 占用（均核）", lambda t: fmt_cpu(g(t, "warm", "startup", "avgCores"))),
        ("二次启动累计 CPU 时间", lambda t: fmt_s(g(t, "warm", "startup", "cpuSec"))),
        ("启动期峰值物理内存（二次启动）", lambda t: fmt_rss(g(t, "warm", "startup", "peakRssMb"))),
        ("战斗平均帧率（预热后）", lambda t: fmt_fps(g(t, "warm", "summary", "avgFps"))),
        ("战斗中位帧率（P50）", lambda t: fmt_fps(g(t, "warm", "summary", "medianFps"))),
        ("战斗 1% Low 帧率", lambda t: fmt_fps(g(t, "warm", "summary", "p1LowFps"))),
        ("战斗 0.1% Low 帧率", lambda t: fmt_fps(g(t, "warm", "summary", "p01LowFps"))),
        ("战斗平均帧时间", lambda t: fmt_ms(g(t, "warm", "summary", "avgFrameMs"))),
        ("战斗 P95 / P99 帧时间", lambda t: (
            f"{g(t, 'warm', 'summary', 'p95FrameMs'):.2f} / {g(t, 'warm', 'summary', 'p99FrameMs'):.2f} ms"
            if isinstance(g(t, "warm", "summary", "p95FrameMs"), (int, float))
            and isinstance(g(t, "warm", "summary", "p99FrameMs"), (int, float))
            else "N/A"
        )),
        ("战斗期 CPU 占用（均核）", lambda t: fmt_cpu(g(t, "warm", "combatSys", "avgCores"))),
        ("战斗期累计 CPU 时间", lambda t: fmt_s(g(t, "warm", "combatSys", "cpuSec"))),
        ("战斗期峰值物理内存（RSS）", lambda t: fmt_rss(g(t, "warm", "combatSys", "peakRssMb"))),
    ]

    for label, fn in rows:
        lines.append(f"| {label} | {fn('vanilla')} | {fn('fr')} | {fn('sso')} |")

    lines.append("")
    lines.append("## GraphicsLib 内置统计交叉核对（末条记录）")
    lines.append("")
    for t in ("vanilla", "fr", "sso"):
        gl_list = g(t, "warm", "graphicsLibStats", default=[])
        if gl_list:
            last = gl_list[-1]
            lines.append(
                f"- **{t}**：平均帧率 {last['glAvgFps']:.1f}，最低帧率 {last['glMinFps']:.1f}，"
                f"帧时间波动 {last['glStdevMs']:.2f}ms，游戏速度 {last['glGameSpeedPct']:.1f}%，战场规模 {last['glBattleSize']}"
            )
        else:
            lines.append(f"- **{t}**：未捕获到 GraphicsLib 周期统计行")

    lines.append("")
    return "\n".join(lines)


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
    raise SystemExit(f"未找到可用 Java 25 可执行文件，请通过 --java-bin 或环境变量 {ENV_JAVA_BIN} / JAVA_HOME 指定")


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Starsector Vanilla / FR / SSO automated benchmark")
    parser.add_argument("--bench-dir", type=Path, default=env_path(ENV_BENCH_DIR),
                        help=f"隔离基准游戏目录（也可用环境变量 {ENV_BENCH_DIR} 指定）")
    parser.add_argument("--source-game", type=Path, default=env_path(ENV_SOURCE_GAME),
                        help=f"原始 Starsector 游戏目录（未指定 --skip-setup 时必填，也可用 {ENV_SOURCE_GAME}）")
    parser.add_argument("--fr-bench", type=Path, default=env_path(ENV_FR_BENCH),
                        help=f"含 FastRender 与模组集的基准源目录（未指定 --skip-setup 时必填，也可用 {ENV_FR_BENCH}）")
    parser.add_argument("--sso-staged", type=Path, default=SSO_STAGED_DIR)
    parser.add_argument("--java-bin", type=Path, default=env_path(ENV_JAVA_BIN),
                        help=f"Java 25 可执行文件路径（默认自动探测，也可用 {ENV_JAVA_BIN} 指定）")
    parser.add_argument("--targets", nargs="+", default=["vanilla", "fr", "sso"], choices=["vanilla", "fr", "sso"])
    parser.add_argument("--mission", default="gl_benchmark")
    parser.add_argument("--res", default="1920x1080")
    parser.add_argument("--warmup-sec", type=int, default=20)
    parser.add_argument("--measure-sec", type=int, default=60)
    parser.add_argument("--timeout-sec", type=int, default=420)
    parser.add_argument("--out-dir", type=Path, default=None)
    parser.add_argument("--skip-setup", action="store_true")
    parser.add_argument("--setup-only", action="store_true")
    parser.add_argument("--fix-case", action="store_true", help="在 --skip-setup 时仅补充 Linux 大小写别名")
    parser.add_argument("--resume", action="store_true", help="合并已有 report.json 并跳过已成功（rc==0）的目标")
    args = parser.parse_args()

    if args.bench_dir is None:
        parser.error(f"必须通过 --bench-dir 或环境变量 {ENV_BENCH_DIR} 指定基准游戏目录")
    if not args.skip_setup:
        if args.source_game is None:
            parser.error(f"未启用 --skip-setup 时必须通过 --source-game 或 {ENV_SOURCE_GAME} 指定原始游戏目录")
        if args.fr_bench is None:
            parser.error(f"未启用 --skip-setup 时必须通过 --fr-bench 或 {ENV_FR_BENCH} 指定 FastRender 基准源目录")
    java_bin = resolve_java_bin(args.java_bin, args.source_game, args.bench_dir)

    if not AGENT_JAR.exists():
        subprocess.check_call([str(BENCH_TOOLS_DIR / "build_agent.sh")])

    if not args.skip_setup:
        setup_bench_env(args.bench_dir, args.source_game, args.fr_bench, args.sso_staged)
    elif args.fix_case:
        alias_count = fix_linux_case_aliases(args.bench_dir)
        print(f"[setup] created {alias_count} additional Linux case-compatibility aliases")
    if args.setup_only:
        return 0

    run_stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    out_root = (args.out_dir or (REPO_ROOT / ".dev" / "bench-results" / run_stamp)).resolve()
    out_root.mkdir(parents=True, exist_ok=True)

    duration_sec = args.warmup_sec + args.measure_sec
    env_info = collect_environment(java_bin, args.bench_dir, args.res, args.warmup_sec, args.measure_sec)
    all_results: dict[str, dict[str, Any]] = {}
    existing_report_path = out_root / "report.json"
    if existing_report_path.exists():
        try:
            existing_report = json.loads(existing_report_path.read_text(encoding="utf-8"))
            if isinstance(existing_report.get("results"), dict):
                all_results.update(existing_report["results"])
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 无法解析已有报告 {existing_report_path}: {exc}", file=sys.stderr)
            if args.resume:
                print("[error] --resume 模式下拒绝覆盖损坏的 report.json，请检查后重试", file=sys.stderr)
                return 1

    for target in args.targets:
        prev = all_results.get(target, {})
        if (
            args.resume
            and prev.get("cold", {}).get("exitCode") == 0
            and prev.get("warm", {}).get("exitCode") == 0
        ):
            print(f"[skip] target={target} already succeeded in {out_root}")
            continue
        target_res: dict[str, Any] = {}
        # Phase 1: Cold startup (cache cleared, exit at TITLE_READY)
        target_res["cold"] = run_single(
            target=target,
            phase_name="cold",
            bench_dir=args.bench_dir,
            java_bin=java_bin,
            run_out_dir=out_root / target / "cold",
            mission=args.mission,
            resolution=args.res,
            warmup_sec=args.warmup_sec,
            duration_sec=duration_sec,
            startup_only=True,
            timeout_sec=args.timeout_sec,
            clear_cache=True,
        )
        time.sleep(2)
        # Phase 2: Warm startup + Combat benchmark
        target_res["warm"] = run_single(
            target=target,
            phase_name="warm",
            bench_dir=args.bench_dir,
            java_bin=java_bin,
            run_out_dir=out_root / target / "warm",
            mission=args.mission,
            resolution=args.res,
            warmup_sec=args.warmup_sec,
            duration_sec=duration_sec,
            startup_only=False,
            timeout_sec=args.timeout_sec,
            clear_cache=False,
        )
        all_results[target] = target_res
        # 每个目标完成后立即写入磁盘，避免中断丢失已跑完的数据
        report = {"environment": env_info, "results": all_results}
        (out_root / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        time.sleep(2)

    report = {"environment": env_info, "results": all_results}
    (out_root / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    md = format_markdown_report(env_info, all_results)
    (out_root / "report.md").write_text(md, encoding="utf-8")

    print("\n" + "=" * 72)
    print(md)
    print("=" * 72)
    print(f"[report] saved to {out_root / 'report.md'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
