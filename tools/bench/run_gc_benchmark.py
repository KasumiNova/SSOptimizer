#!/usr/bin/env python3
"""
SSOptimizer JVM 垃圾回收器（ZGC / ShenandoahGC / G1GC / ParallelGC）自动化基准对比脚本。

复用 bench_common 的隔离环境采样、JVM 参数写入与报告工具，采集 `-Xlog:gc*` 统计战斗期 GC 停顿分布。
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
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any

BENCH_TOOLS_DIR = Path(__file__).resolve().parent
if str(BENCH_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_TOOLS_DIR))

import bench_common as bc  # noqa: E402


@dataclass(frozen=True)
class GcProfile:
    key: str
    label: str
    flags: tuple[str, ...]


GC_PROFILES: dict[str, GcProfile] = {
    "zgc": GcProfile(
        key="zgc",
        label="ZGC (+CompactHeaders)",
        flags=("-XX:+UseZGC", "-XX:+UseCompactObjectHeaders", "-XX:+ExplicitGCInvokesConcurrent"),
    ),
    "zgc-no-coh": GcProfile(
        key="zgc-no-coh",
        label="ZGC (无紧凑对象头)",
        flags=("-XX:+UseZGC", "-XX:-UseCompactObjectHeaders", "-XX:+ExplicitGCInvokesConcurrent"),
    ),
    "shenandoah": GcProfile(
        key="shenandoah",
        label="ShenandoahGC (+CompactHeaders)",
        flags=("-XX:+UseShenandoahGC", "-XX:+UseCompactObjectHeaders", "-XX:+ExplicitGCInvokesConcurrent"),
    ),
    "g1": GcProfile(
        key="g1",
        label="G1GC (+CompactHeaders)",
        flags=("-XX:+UseG1GC", "-XX:+UseCompactObjectHeaders", "-XX:+ExplicitGCInvokesConcurrent"),
    ),
    "parallel": GcProfile(
        key="parallel",
        label="ParallelGC (+CompactHeaders)",
        flags=("-XX:+UseParallelGC", "-XX:+UseCompactObjectHeaders"),
    ),
}


def write_gc_jvm_args(
    work_dir: Path,
    run_out_dir: Path,
    profile: GcProfile,
    heap_min: str,
    heap_max: str,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
) -> Path:
    gc_log_path = run_out_dir / "gc.log"
    bc.write_sso_jvm_args(
        work_dir,
        run_out_dir,
        mission,
        resolution,
        warmup_sec,
        duration_sec,
        heap_min=heap_min,
        heap_max=heap_max,
        gc_flags=profile.flags,
        extra_jvm_flags=(
            f"-Xlog:gc,gc+phases=info:file={gc_log_path}:time,uptime,level,tags",
            "-XX:-BytecodeVerificationLocal",
            "-XX:-BytecodeVerificationRemote",
        ),
        startup_only=False,
        exit_when_done=True,
        reset_directives=True,
    )
    return gc_log_path


def parse_gc_log(gc_log_path: Path, combat_start_wall_ms: int | None, combat_end_wall_ms: int | None) -> dict[str, Any]:
    if not gc_log_path.exists():
        return {
            "combatCycles": 0,
            "combatPauseCount": 0,
            "combatTotalPauseMs": 0.0,
            "combatMaxPauseMs": 0.0,
            "combatP99PauseMs": 0.0,
            "allPauseCount": 0,
            "allTotalPauseMs": 0.0,
            "allMaxPauseMs": 0.0,
        }

    ts_re = re.compile(r"^\[(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{4})\]")
    ms_re = re.compile(r"\s(\d+(?:\.\d+)?)ms\s*$")
    gc_id_re = re.compile(r"GC\((\d+)\)")

    pauses_ms: list[float] = []
    cycles: set[int] = set()
    all_pauses_ms: list[float] = []

    for line in gc_log_path.read_text(encoding="utf-8", errors="replace").splitlines():
        m_ms = ms_re.search(line)
        if not m_ms or "Pause " not in line:
            continue
        dur_ms = float(m_ms.group(1))
        all_pauses_ms.append(dur_ms)

        in_window = True
        if combat_start_wall_ms is not None and combat_end_wall_ms is not None:
            m_ts = ts_re.match(line)
            if m_ts:
                try:
                    dt = datetime.strptime(m_ts.group(1), "%Y-%m-%dT%H:%M:%S.%f%z")
                    line_ms = int(dt.timestamp() * 1000)
                    in_window = combat_start_wall_ms <= line_ms <= combat_end_wall_ms
                except ValueError:
                    in_window = True
        if in_window:
            pauses_ms.append(dur_ms)
            m_id = gc_id_re.search(line)
            if m_id:
                cycles.add(int(m_id.group(1)))

    def summarize(vals: list[float]) -> tuple[int, float, float, float]:
        if not vals:
            return 0, 0.0, 0.0, 0.0
        sv = sorted(vals)
        p99_idx = min(len(sv) - 1, int(len(sv) * 0.99))
        return len(sv), round(sum(sv), 3), round(sv[-1], 3), round(sv[p99_idx], 3)

    cnt, tot, mx, p99 = summarize(pauses_ms)
    all_cnt, all_tot, all_mx, _ = summarize(all_pauses_ms)
    return {
        "combatCycles": len(cycles),
        "combatPauseCount": cnt,
        "combatTotalPauseMs": tot,
        "combatMaxPauseMs": mx,
        "combatP99PauseMs": p99,
        "allPauseCount": all_cnt,
        "allTotalPauseMs": all_tot,
        "allMaxPauseMs": all_mx,
    }


def run_gc_profile(
    profile: GcProfile,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    heap_min: str,
    heap_max: str,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    timeout_sec: int,
    isolated_desktop: bool = False,
) -> dict[str, Any]:
    run_out_dir.mkdir(parents=True, exist_ok=True)
    for stale_name in ("events.jsonl", "bench-summary.json", "frametimes.csv", "run-result.json", "starsector.log", "gc.log"):
        stale = run_out_dir / stale_name
        if stale.exists():
            stale.unlink()

    log_file = bench_dir / "logs" / "starsector.log"
    if log_file.exists():
        log_file.unlink()

    sso_home = bench_dir / "ssoptimizer"
    bc.patch_bench_settings_json(bench_dir / "starsector-core")
    gc_log_path = write_gc_jvm_args(
        sso_home / "work", run_out_dir, profile, heap_min, heap_max, mission, resolution, warmup_sec, duration_sec
    )

    env = os.environ.copy()
    env["JAVA_HOME"] = str(java_bin.parent.parent)
    if bc.IS_WINDOWS:
        bundled_java = sso_home / "runtime" / "bin" / "java.exe"
        sso_java = bundled_java if bundled_java.is_file() else java_bin
        cmd = [
            str(sso_java), "-cp", str(sso_home / "agent.jar"),
            "ssoptimizer.standalone.launch.Main", "launch",
            "--home", str(sso_home), "--game", str(bench_dir),
        ]
    else:
        cmd = [str(sso_home / "launch.sh"), "--game", str(bench_dir)]
    stdout_path = run_out_dir / "process.log"

    print(f"\n[gc-bench] profile={profile.key} ({profile.label}) heap=-Xms{heap_min} -Xmx{heap_max}")
    spawn_wall_ms = int(time.time() * 1000)
    spawn_mono = time.monotonic()
    samples: list[dict[str, Any]] = []
    per_pid_max_cpu: dict[int, float] = {}

    with open(stdout_path, "wb") as log_fh:
        proc = bc.spawn_process_group(cmd, bench_dir, env, log_fh, isolated_desktop=isolated_desktop)
        timed_out = False
        try:
            while True:
                now_ms = int(time.time() * 1000)
                tree_cpu, tree_rss, tree_vram, tree_gtt, snap = bc.sample_tree(proc.pid, per_pid_max_cpu)
                samples.append({
                    "wallMs": now_ms,
                    "treeCpuSec": tree_cpu,
                    "treeRssMb": tree_rss,
                    "treeVramMb": tree_vram,
                    "treeGttMb": tree_gtt,
                    "perPidRss": {pid: vals[1] for pid, vals in snap.items()},
                    "perPidVram": {pid: vals[2] for pid, vals in snap.items()},
                    "perPidGtt": {pid: vals[3] for pid, vals in snap.items()},
                })
                if proc.poll() is not None:
                    break
                if time.monotonic() - spawn_mono > timeout_sec:
                    timed_out = True
                    bc.terminate_process_tree(proc, force=False)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        bc.terminate_process_tree(proc, force=True)
                    break
                time.sleep(0.1)
        finally:
            if proc.poll() is None:
                bc.terminate_process_tree(proc, force=True)
                proc.wait()
            bc.close_process_resources(proc)

    exit_code = proc.returncode
    total_wall_s = time.monotonic() - spawn_mono

    game_log_src = bench_dir / "logs" / "starsector.log"
    game_log_text = ""
    if game_log_src.exists():
        shutil.copy2(game_log_src, run_out_dir / "starsector.log")
        game_log_text = (run_out_dir / "starsector.log").read_text(encoding="utf-8", errors="replace")

    events = bc.parse_events(run_out_dir / "events.jsonl")
    summary_path = run_out_dir / "bench-summary.json"
    summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}

    game_pid = summary.get("pid")
    if game_pid is None and "TITLE_READY" in events:
        game_pid = events["TITLE_READY"].get("pid")

    result: dict[str, Any] = {
        "profile": profile.key,
        "label": profile.label,
        "flags": list(profile.flags),
        "exitCode": exit_code,
        "timedOut": timed_out,
        "totalWallSec": round(total_wall_s, 3),
        "events": events,
        "summary": summary,
    }

    if "TITLE_READY" in events:
        result["startup"] = bc.slice_sys_metrics(samples, spawn_wall_ms, int(events["TITLE_READY"]["wallMs"]), game_pid)

    c_start = int(events["COMBAT_MEASURE_START"]["wallMs"]) if "COMBAT_MEASURE_START" in events else None
    c_end = int(events["COMBAT_END"]["wallMs"]) if "COMBAT_END" in events else None
    if c_start is not None and c_end is not None:
        result["combatSys"] = bc.slice_sys_metrics(samples, c_start, c_end, game_pid)
        result["graphicsLibStats"] = bc.parse_graphicslib_stats(game_log_text)
    result["gcStats"] = parse_gc_log(gc_log_path, c_start, c_end)

    (run_out_dir / "run-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    gc_s = result["gcStats"]
    print(
        f"[done] {profile.key}: rc={exit_code} startup={result.get('startup', {}).get('wallSec', 'N/A')}s "
        f"avgFps={summary.get('avgFps', 'N/A')} p1Low={summary.get('p1LowFps', 'N/A')} "
        f"p01Low={summary.get('p01LowFps', 'N/A')} maxFrame={summary.get('maxFrameMs', 'N/A')}ms "
        f"gcPauses={gc_s.get('combatPauseCount')} tot={gc_s.get('combatTotalPauseMs')}ms max={gc_s.get('combatMaxPauseMs')}ms"
    )
    return result


def format_report(
    env: dict[str, Any],
    heap_min: str,
    heap_max: str,
    profile_keys: list[str],
    results: dict[str, dict[str, Any]],
) -> str:
    threads = max(1, int(env["logicalThreads"]))
    headers = [GC_PROFILES[k].label for k in profile_keys]

    def g(k: str, *path: str) -> Any:
        return bc.nested_get(results.get(k, {}), *path)

    rows = [
        ("热启动耗时", lambda k: bc.fmt_s(g(k, "startup", "wallSec"))),
        ("战斗平均帧率", lambda k: bc.fmt_fps(g(k, "summary", "avgFps"))),
        ("战斗中位帧率 (P50)", lambda k: bc.fmt_fps(g(k, "summary", "medianFps"))),
        ("战斗 1% Low 帧率", lambda k: bc.fmt_fps(g(k, "summary", "p1LowFps"))),
        ("战斗 0.1% Low 帧率", lambda k: bc.fmt_fps(g(k, "summary", "p01LowFps"))),
        ("平均帧时间", lambda k: bc.fmt_ms(g(k, "summary", "avgFrameMs"))),
        ("P95 / P99 帧时间", lambda k: bc.fmt_pair_ms(g(k, "summary", "p95FrameMs"), g(k, "summary", "p99FrameMs"))),
        ("最大单帧耗时", lambda k: bc.fmt_ms(g(k, "summary", "maxFrameMs"))),
        ("战斗期 GC 停顿次数", lambda k: str(g(k, "gcStats", "combatPauseCount")) if g(k, "gcStats", "combatPauseCount") is not None else "N/A"),
        ("战斗期累计 STW 停顿", lambda k: bc.fmt_ms(g(k, "gcStats", "combatTotalPauseMs"))),
        ("战斗期最大单次 STW 停顿", lambda k: bc.fmt_ms(g(k, "gcStats", "combatMaxPauseMs"))),
        ("战斗期 CPU 占用（均核）", lambda k: bc.fmt_cpu(g(k, "combatSys", "avgCores"), threads)),
        ("战斗期累计 CPU 时间", lambda k: bc.fmt_s(g(k, "combatSys", "cpuSec"))),
        ("战斗期平均 / 峰值 RSS", lambda k: (
            f"{bc.fmt_gib(g(k, 'combatSys', 'avgRssMb'))} / {bc.fmt_gib(g(k, 'combatSys', 'peakRssMb'))}"
            if isinstance(g(k, "combatSys", "avgRssMb"), (int, float))
            else "N/A"
        )),
    ]

    lines = bc.format_env_section(
        "SSOptimizer JVM 垃圾回收器对比基准报告",
        env,
        f"统一 `-Xms{heap_min} -Xmx{heap_max}`",
        mod_prefix="共启用",
    )
    lines.extend(bc.format_metrics_table(headers, profile_keys, rows))
    lines.extend(["", "## GraphicsLib 统计交叉核对（末条记录）", ""])
    for k in profile_keys:
        gl_list = g(k, "graphicsLibStats") or []
        if gl_list:
            last = gl_list[-1]
            lines.append(
                f"- **{GC_PROFILES[k].label}**：平均帧率 {last['glAvgFps']:.1f}，最低帧率 {last['glMinFps']:.1f}，"
                f"帧时间波动 {last['glStdevMs']:.2f}ms，平均内存 {last['glMemGb']:.2f}GB，游戏速度 {last['glGameSpeedPct']:.1f}%"
            )
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description="Benchmark SSOptimizer across JVM Garbage Collectors")
    parser.add_argument("--bench-dir", type=Path, default=bc.env_path(bc.ENV_BENCH_DIR))
    parser.add_argument("--sso-staged", type=Path, default=None, help="可选：测试前将指定 staged ssoptimizer 目录同步至 bench-dir/ssoptimizer")
    parser.add_argument("--java-bin", type=Path, default=bc.env_path(bc.ENV_JAVA_BIN))
    parser.add_argument("--profiles", nargs="+", default=["zgc", "zgc-no-coh", "shenandoah", "g1", "parallel"], choices=list(GC_PROFILES.keys()))
    parser.add_argument("--heap-min", default="4g")
    parser.add_argument("--heap-max", default="12g")
    parser.add_argument("--mission", default="gl_benchmark")
    parser.add_argument("--res", default="1920x1080")
    parser.add_argument("--warmup-sec", type=int, default=20)
    parser.add_argument("--measure-sec", type=int, default=60)
    parser.add_argument("--timeout-sec", type=int, default=360)
    parser.add_argument("--out-dir", type=Path, default=None)
    parser.add_argument("--resume", action="store_true")
    parser.add_argument(
        "--isolated-desktop",
        action=argparse.BooleanOptionalAction,
        default=bc.IS_WINDOWS,
        help="Windows 下在隐藏独立桌面运行游戏；传 --no-isolated-desktop 可改为前台可见",
    )
    args = parser.parse_args()

    if args.bench_dir is None or not args.bench_dir.is_dir():
        parser.error(f"请通过 --bench-dir 或 {bc.ENV_BENCH_DIR} 指定已初始化的隔离基准目录")

    if args.sso_staged is not None:
        if not args.sso_staged.is_dir():
            raise SystemExit(f"staged SSO 目录不存在：{args.sso_staged}")
        sso_dst = args.bench_dir / "ssoptimizer"
        sso_dst.mkdir(exist_ok=True)
        subprocess.check_call([
            "rsync", "-a", "--delete", "--exclude=work/",
            f"{args.sso_staged}/", f"{sso_dst}/",
        ])
        print(f"[sync] updated {sso_dst} from {args.sso_staged}")

    java_bin = bc.resolve_java_bin(args.java_bin, None, args.bench_dir)
    run_stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    out_root = (args.out_dir or (bc.REPO_ROOT / ".dev" / "bench-results" / f"gc_{run_stamp}")).resolve()
    out_root.mkdir(parents=True, exist_ok=True)

    duration_sec = args.warmup_sec + args.measure_sec
    env_info = bc.collect_environment(java_bin, args.bench_dir, args.mission, args.res, args.warmup_sec, args.measure_sec)
    all_results: dict[str, dict[str, Any]] = {}
    report_json = out_root / "report.json"
    if report_json.exists() and args.resume:
        try:
            prev = json.loads(report_json.read_text(encoding="utf-8"))
            if isinstance(prev.get("results"), dict):
                all_results.update(prev["results"])
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[error] --resume 模式下无法解析已有报告 {report_json}: {exc}", file=sys.stderr)
            return 1

    for key in args.profiles:
        profile = GC_PROFILES[key]
        if args.resume and all_results.get(key, {}).get("exitCode") == 0:
            print(f"[skip] {key} already succeeded")
            continue
        all_results[key] = run_gc_profile(
            profile=profile,
            bench_dir=args.bench_dir,
            java_bin=java_bin,
            run_out_dir=out_root / key,
            heap_min=args.heap_min,
            heap_max=args.heap_max,
            mission=args.mission,
            resolution=args.res,
            warmup_sec=args.warmup_sec,
            duration_sec=duration_sec,
            timeout_sec=args.timeout_sec,
            isolated_desktop=args.isolated_desktop,
        )
        report = {"environment": env_info, "heap": {"min": args.heap_min, "max": args.heap_max}, "results": all_results}
        report_json.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        time.sleep(2)

    md = format_report(env_info, args.heap_min, args.heap_max, args.profiles, all_results)
    (out_root / "report.md").write_text(md, encoding="utf-8")
    print("\n" + "=" * 72)
    print(md)
    print("=" * 72)
    print(f"[report] saved to {out_root / 'report.md'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
