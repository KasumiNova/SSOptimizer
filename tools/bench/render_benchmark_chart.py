#!/usr/bin/env python3
"""用基准报告和逐帧记录生成单设备交互报告或多设备宣传长图。

在仓库根目录运行 python tools/bench/render_benchmark_chart.py --report-dir <测试目录>。
多设备重复传入 --device 标签=目录。详见 tools/bench/README.md。
"""

from __future__ import annotations

import argparse
import base64
import csv
import json
import math
import re
import subprocess
import sys
import tempfile
from bisect import bisect_right
from html import escape
from pathlib import Path
from typing import Any

BENCH_TOOLS_DIR = Path(__file__).resolve().parent
if str(BENCH_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_TOOLS_DIR))

from bench_common import REPO_ROOT, detect_sso_version
from run_benchmark import TARGET_EXTRA_MODS, TARGET_LABELS, is_phase_success

CHART = BENCH_TOOLS_DIR / "chart"
TARGETS = {
    "sso_bc": ("SSO BC7", "#87c7ff"),
    "sso": ("SSO 默认", "#988dff"),
    "fr": ("FastRender", "#72bdae"),
    "ct_fr_vopt_hn": ("CT+FR+VOpt+HN", "#e08b9d"),
    "starcore_full_zink": ("星核满配+Zink", "#e8b468"),
    "starcore_full": ("星核满配", "#d4a678"),
    "fr_vopt": ("FR + VOpt", "#9a9fbb"),
    "fr_vopt_hn": ("FR+VOpt+HN", "#cc95bc"),
    "starcore_only": ("星核独立", "#a2bc83"),
    "vanilla": ("无优化基线", "#bfc8d7"),
}
PREP_TIMES = {
    "VramOptimizer": "vramOptimizerBakeSec",
    "hypernova_infinite_engine": "hypernovaManifestSec",
    "galaxy_kernel": "starcoreJarConvertSec",
}


def frame_counts(path: Path, frames: int, seconds: int, window: int) -> list[int]:
    """每半秒统计一次窗口内完成的帧数，首尾平移窗口，避免用不足一窗的数据估算。"""
    ends = []
    elapsed = 0.0
    with path.open(encoding="utf-8", newline="") as fh:
        for line, row in enumerate(csv.DictReader(fh), 2):
            try:
                dt = float(row["dt_ms"])
            except (KeyError, TypeError, ValueError) as exc:
                raise ValueError(f"{path}:{line} 无效的 dt_ms") from exc
            if not math.isfinite(dt) or dt <= 0:
                raise ValueError(f"{path}:{line} 帧时间异常 {dt}")
            elapsed += dt
            ends.append(elapsed)
    if len(ends) != frames or not ends:
        raise ValueError(f"{path} 实际记录 {len(ends)} 帧，报告记录 {frames} 帧")
    if round(elapsed / 1000) != seconds:
        raise ValueError(f"{path} 帧时间合计 {elapsed / 1000:.3f} 秒，与采样时长 {seconds} 秒不符")
    counts = []
    for tick in range(seconds * 2 + 1):
        left = max(0, min((tick - window) * 500, (seconds - window) * 1000))
        counts.append(bisect_right(ends, left + window * 1000) - bisect_right(ends, left))
    return counts


def battle_seconds_per_minute(stats: dict[str, Any]) -> float:
    """先用未折算为百分比的两个时长计算，避免百分比的一位小数舍入误差。"""
    sim, wall, speed = stats["simSeconds"], stats["wallSeconds"], stats["simSpeedPct"]
    if (
        not all(isinstance(x, (int, float)) and math.isfinite(x) for x in (sim, wall, speed))
        or wall <= 0
        or sim < 0
        or speed < 0
    ):
        raise ValueError(f"SectorBench 战斗时间无效，游戏 {sim} 秒，现实 {wall} 秒，速度 {speed}%")
    # 两个时长各保留两位小数，速度保留一位小数。
    if abs(sim - wall * speed / 100) > 0.005 + 0.005 * abs(speed) / 100 + 0.0005 * wall:
        raise ValueError(f"SectorBench 战斗时间与速度不符，游戏 {sim} 秒，现实 {wall} 秒，速度 {speed}%")
    return 60 * sim / wall


def effective_combat_perf(avg_fps: float, stats: dict[str, Any]) -> float:
    """按「战斗平均帧率 × 战斗推进比例」折算满速等效战斗性能，优先使用未舍入的时长比值。"""
    if not isinstance(avg_fps, (int, float)) or not math.isfinite(avg_fps) or avg_fps < 0:
        raise ValueError(f"无效的平均帧率: {avg_fps}")
    if "simSeconds" in stats and "wallSeconds" in stats:
        ratio = battle_seconds_per_minute(stats) / 60.0
        return avg_fps * ratio
    speed = stats.get("simSpeedPct")
    if not isinstance(speed, (int, float)) or not math.isfinite(speed) or speed < 0:
        raise ValueError(f"无效的战斗推进速度: {speed}")
    return avg_fps * (speed / 100.0)


def _is_marked_fail_run(run: Any) -> bool:
    return isinstance(run, dict) and (run.get("status") == "FAIL" or bool(run.get("markedFail")))


def read_results(report_dir: Path, report: dict[str, Any], *, dual: bool = False) -> dict[str, Any]:
    env, results = report["environment"], report["results"]
    unknown = results.keys() - TARGETS.keys()
    if unknown or not results:
        raise ValueError(f"无法识别的基准测试组 {list(unknown)}，请使用 run_benchmark.py 的报告")
    prep = env.get("prepMetrics", {})
    rows, battle_sizes, samples = [], set(), set()
    sector = env["mission"].startswith("sb_")
    vram_totals = set()
    if dual and (not sector or not {"vanilla", "sso_bc"}.issubset(results)):
        raise ValueError(f"{report_dir} 多设备海报需要 SectorBench 的 vanilla 和 sso_bc 两组数据")
    for key, (name, color) in TARGETS.items():
        if key not in results:
            continue
        run = results[key]
        if _is_marked_fail_run(run):
            if dual and key == "sso_bc":
                raise ValueError(f"{report_dir} 多设备海报的 sso_bc 必须完赛")
            fail_row: dict[str, Any] = {
                "key": key,
                "name": name,
                "color": color,
                "vopt": "VramOptimizer" in TARGET_EXTRA_MODS[key],
                "failed": True,
                "markedFail": bool(run.get("markedFail")),
                "failPhase": str(run.get("failPhase") or "warm"),
                "failReason": str(run.get("failReason") or "运行失败，未完赛"),
            }
            if is_phase_success("cold", run.get("cold")):
                fail_row["cold"] = run["cold"]["startup"]["wallSec"]
                costs = [PREP_TIMES[mod] for mod in TARGET_EXTRA_MODS[key] if mod in PREP_TIMES]
                if not [cost for cost in costs if prep.get(cost) is None]:
                    fail_row["pre"] = sum(prep[cost] for cost in costs)
                    fail_row["first"] = fail_row["cold"] + fail_row["pre"]
            rows.append(fail_row)
            continue
        for phase in ("warm", "cold", "bake"):
            if phase != "warm" and phase not in run:
                continue
            if not is_phase_success(phase, run.get(phase)):
                raise ValueError(f"{key}/{phase} 缺失或运行失败，请检查 {report_dir}/report.json")
        warm = run["warm"]
        s, combat, startup = warm["summary"], warm["combatSys"], warm["startup"]
        duration = round(s["measuredSec"])
        samples.add((s["mission"], s["warmupSec"], duration))
        if duration <= 0 or len(samples) != 1 or (dual and s["mission"] != env["mission"]):
            raise ValueError(f"无效或不一致的任务、预热时间和采样时长 {samples}")
        window = 3 if duration >= 180 else 1
        warm_dir = report_dir / key / "warm"
        row = {
            "key": key,
            "name": name,
            "color": color,
            "vopt": "VramOptimizer" in TARGET_EXTRA_MODS[key],
            "avg": s["avgFps"],
            "low": s["p1LowFps"],
            "tail": s["p01LowFps"],
            "median": s["medianFps"],
            "ms": s["avgFrameMs"],
            "p95": s["p95FrameMs"],
            "p99": s["p99FrameMs"],
            "warm": startup["wallSec"],
            "core": combat["avgCores"],
            "counts": frame_counts(warm_dir / "frametimes.csv", s["frames"], duration, window),
        }
        if warm.get("gpuMismatch"):
            row["gpuMismatch"] = str(warm["gpuMismatch"])
            if dual and key == "sso_bc":
                raise ValueError(f"{report_dir} 的 sso_bc 实际运行显卡与指定平台不符，无法生成平台对比")
            actual = row["gpuMismatch"].split("actual=")[-1].strip()
            zink = re.fullmatch(r"zink Vulkan [\d.]+\((.+?)(?: \([^)]+\))?\)", actual)
            row["actualGpu"] = zink[1] if zink else actual
        sb_vram = ((warm.get("sectorBench") or {}).get("environment") or {}).get("vram") or {}
        sb_vram_kind = str(sb_vram.get("metricKind") or "").upper()
        sb_vram_total = sb_vram.get("totalMb")
        sb_vram_invalid_free = sb_vram_kind == "UNAVAILABLE" or (
            sb_vram_kind == "FREE" and not (isinstance(sb_vram_total, (int, float)) and sb_vram_total > 0)
        )
        for phase, ram, vram in ((combat, "mem", "vram"), (startup, "rss", "gpu")):
            if phase.get("peakRssMb") is not None:
                row[ram] = phase["peakRssMb"] / 1024
            if phase.get("peakVramMb") and phase["peakVramMb"] > 0:
                if phase.get("vramSource") == "sectorbench" and sb_vram_invalid_free:
                    continue
                if warm.get("gpuMismatch"):
                    continue
                row[vram] = phase["peakVramMb"] / 1024
                if phase.get("vramSource") == "sectorbench":
                    row[vram + "Snapshot"] = True
        if "cold" in run:
            row["cold"] = run["cold"]["startup"]["wallSec"]
            costs = [PREP_TIMES[mod] for mod in TARGET_EXTRA_MODS[key] if mod in PREP_TIMES]
            missing = [cost for cost in costs if prep.get(cost) is None]
            if missing:
                print(f"[chart] {key} 缺少预处理耗时 {missing}，不计算首次等待", file=sys.stderr)
            else:
                row["pre"] = sum(prep[cost] for cost in costs)
                row["first"] = row["cold"] + row["pre"]
        if sector:
            sector_report = warm.get("sectorBench")
            if sector_report:
                stats = sector_report["overallFrames"]
                if "simSeconds" in stats:
                    row["perMinute"] = battle_seconds_per_minute(stats)
                row.update(
                    speed=stats["simSpeedPct"],
                    perf=effective_combat_perf(s["avgFps"], stats),
                    jitter=stats["stdevFrameMs"],
                    internalSeconds=round(stats["wallSeconds"]),
                )
            # 总报告只收录统计值，实际战场设置与显存容量在原始场景报告里。
            source = warm_dir / "sectorbench-report.json"
            if dual and "perMinute" not in row:
                raise ValueError(f"{warm_dir} 缺少 SectorBench 的战斗时间统计")
            if dual or source.is_file():
                raw = json.loads(source.read_text(encoding="utf-8"))
                if raw["missionId"] != s["mission"]:
                    raise ValueError(f"{source} 与采集器任务不一致")
                if dual:
                    if raw["steppedLoad"]:
                        raise ValueError(f"{source} 多设备海报需要固定规模的战斗")
                    if (
                        raw["overallFrames"] != sector_report["overallFrames"]
                        or raw["reportId"] != sector_report["reportId"]
                    ):
                        raise ValueError(f"{source} 与 report.json 中的 SectorBench 记录不一致")
                    issues = {k: v for k, v in raw["validity"].items() if v}
                    if issues:
                        raise ValueError(f"{source} 未通过 SectorBench 有效性检查 {issues}")
                if not raw["steppedLoad"]:
                    battle_sizes.add(raw["config"]["standardBattleSize"])
                total = raw["environment"].get("vram", {}).get("totalMb")
                if total and total > 0 and not warm.get("gpuMismatch"):
                    vram_totals.add(total)
        elif warm.get("graphicsLibStats"):
            stats = warm["graphicsLibStats"][-1]
            battle_sizes.add(stats["glBattleSize"])
            gl_speed = stats.get("glGameSpeedPct")
            row.update(speed=gl_speed, jitter=stats.get("glStdevMs"))
            if isinstance(gl_speed, (int, float)):
                row["perf"] = effective_combat_perf(s["avgFps"], {"simSpeedPct": gl_speed})
        rows.append(row)
    vram_mismatch = (
        len(vram_totals) > 1
        and (max(vram_totals) - min(vram_totals)) > max(256, 0.05 * max(vram_totals))
    )
    if len(battle_sizes) > 1 or vram_mismatch:
        raise ValueError(f"测试环境不一致，战场规模 {battle_sizes}，显存容量 {vram_totals}")
    if not samples:
        raise ValueError(f"{report_dir} 没有任何完赛的基准测试组")
    mission, warmup, seconds = samples.pop()
    return {
        "rows": rows,
        "mission": mission,
        "warmup": warmup,
        "seconds": seconds,
        "window": window,
        "size": next(iter(battle_sizes), None),
        "videoMemory": max(vram_totals) if vram_totals else None,
        "bake": results.get("sso_bc", {}).get("bake"),
        "prep": prep,
    }


def scheme_notes(report: dict[str, Any]) -> list[str]:
    env = report["environment"]
    prep = env.get("prepMetrics", {})
    mods = {mod for key in report["results"] for mod in TARGET_EXTRA_MODS[key]}
    config = []
    if any(k.startswith("fr") or k in ("ct_fr_vopt_hn", "starcore_full", "starcore_full_zink") for k in report["results"]):
        config.append("FR 为 " + TARGET_LABELS["fr"])
    for mod, label, field in [
        ("VramOptimizer", "VOpt 为 VramOptimizer", "vramOptimizerVersion"),
        ("hypernova_infinite_engine", "HN 为 Hypernova", "hypernovaVersion"),
        ("starsector_combat_turbo", "CT 为 Combat Turbo", "combatTurboVersion"),
        ("galaxy_kernel", "星核引擎", "starcoreVersion"),
    ]:
        if mod in mods:
            config.append(f"{label} {str(prep.get(field, '')).removeprefix('VOpt ').rstrip('.')}".strip())
    return config


def _format_java_short(jre: str) -> str:
    m = re.search(r'version\s+"([^"]+)"', jre or "")
    if m:
        return f"Java {m.group(1)}"
    return str(jre or "").strip()


def _extract_java_major(jre: str) -> int | None:
    m = re.search(r'version\s+"(\d+)(?:\.(\d+))?', jre or "")
    if m:
        first = int(m.group(1))
        return int(m.group(2)) if (first == 1 and m.group(2)) else first
    m_alt = re.search(r"\bJava\s+(\d+)\b", jre or "")
    return int(m_alt.group(1)) if m_alt else None


def java_override_notes(report: dict[str, Any]) -> list[str]:
    env = report.get("environment") or {}
    results = report.get("results") or {}
    overrides = env.get("javaOverrides") or {}
    notes: list[str] = []
    for key, raw_ver in overrides.items():
        if key not in results or key not in TARGETS:
            continue
        ver_label = _format_java_short(str(raw_ver))
        major = _extract_java_major(str(raw_ver))
        if key == "ct_fr_vopt_hn":
            if major in (21, 22):
                notes.append(
                    f"{TARGETS[key][0]} 使用 {ver_label}（分代 ZGC；按作者说明受 Java 24/25+ 限制需在 Java 21 下满血启用多核 AI）"
                )
            else:
                notes.append(f"{TARGETS[key][0]} 使用 {ver_label}")
        else:
            notes.append(f"{TARGETS[key][0]} 使用 {ver_label}")

    if "ct_fr_vopt_hn" in results and "ct_fr_vopt_hn" not in overrides:
        base_major = _extract_java_major(str(env.get("jre") or ""))
        if base_major is not None and base_major >= 24:
            notes.append(
                f"{TARGETS['ct_fr_vopt_hn'][0]} 运行于 Java {base_major}（按作者说明 CT 需在 Java 21 下满血运行，Java 24/25+ 下核心多核 AI 未启用）"
            )
    return notes


def config_notes(report: dict[str, Any]) -> list[str]:
    env = report["environment"]
    prep = env.get("prepMetrics", {})
    config = scheme_notes(report)
    if "starcore_full_zink" in report["results"]:
        zink_ver = str(prep.get("mesaZinkVersion", "")).strip()
        zink_suffix = f" (Mesa {zink_ver})" if zink_ver else ""
        config.append(f"星核满配+Zink 含 FR、VOpt、HN、星核引擎与 Vulkan Zink{zink_suffix}")
    if "starcore_full" in report["results"]:
        config.append("星核满配含 FR、VOpt、HN 与星核引擎")
    for key, gc in env.get("gcOverrides", {}).items():
        if key in report["results"]:
            config.append(f"{TARGETS[key][0]} 使用 {gc}")
    config.extend(java_override_notes(report))
    excluded = env.get("excludedMods") or []
    if excluded:
        reason = str(env.get("excludeReason") or "").strip()
        mods_text = "、".join(str(m) for m in excluded)
        if reason:
            config.append(f"统一关闭模组 {mods_text}：{reason}")
        else:
            config.append(f"统一关闭模组 {mods_text}")
    for key, (name, _) in TARGETS.items():
        run = report["results"].get(key)
        if _is_marked_fail_run(run):
            reason = str(run.get("failReason") or "运行失败，未完赛").strip()
            config.append(f"{name} 未完赛 (FAIL)：{reason}")
        elif isinstance(run, dict):
            mismatch = str((run.get("warm") or {}).get("gpuMismatch") or "").strip()
            if mismatch:
                actual = mismatch.split("actual=", 1)[1].strip() if "actual=" in mismatch else mismatch
                config.append(f"{name}* 经 Vulkan 实际运行于 {actual}")
    return config


def vram_note(rows: list[dict[str, Any]]) -> str:
    snapshots = [r["name"] for r in rows if r.get("vramSnapshot")]
    if not snapshots:
        return "取战斗期间的进程显存峰值"
    note = "取战斗开局和结束时驱动读数中的较大值"
    if len(snapshots) == sum("vram" in r for r in rows):
        return note
    return "中，" + "、".join(snapshots) + note + "，其他组取进程显存峰值"


def render_page(template: str, fields: dict[str, str], data: Any) -> str:
    def asset(name: str) -> str:
        return (CHART / name).read_text(encoding="utf-8")

    def uri(path: Path, mime: str) -> str:
        return f"data:{mime};base64," + base64.b64encode(path.read_bytes()).decode("ascii")

    style = asset(template + ".css").replace("@@FONT@@", uri(CHART / "rubik.woff2", "font/woff2"))
    style = style.replace("@@BANNER@@", uri(CHART / "silk.webp", "image/webp"))
    fields = {
        **fields,
        "LOGO": uri(REPO_ROOT / "docs/assets/logo-128.png", "image/png"),
        "STYLE": style,
        "LICENSE": asset("Rubik-OFL.txt"),
        "SCRIPT": asset("plot.js") + "\n" + asset(template + ".js"),
        "DATA": json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(",", ":")).replace(
            "<", r"\u003c"
        ),
    }
    return re.sub(r"@@([A-Z]+)@@", lambda m: fields[m[1]], asset(template + ".html"))


def display_options(options: str) -> str:
    options = options.replace("vsync=false", "关闭垂直同步").replace("sound=false", "关闭声音")
    options = re.sub(r"fps上限=(\d+)", r"帧率上限 \1 FPS", options)
    return options.replace(", ", "，")


def build_html(report_dir: Path, title_suffix: str = "", sso_version: str | None = None) -> str:
    report = json.loads((report_dir / "report.json").read_text(encoding="utf-8"))
    data = read_results(report_dir, report)
    env = report["environment"]
    mission = data["mission"]
    sector = mission.startswith("sb_")
    suite = "SectorBench" if sector else "GraphicsLib" if mission == "gl_benchmark" else mission
    cpu = re.sub(r"\s*\(\d+\s+logical threads\)$", "", env["cpu"]).removeprefix("AMD ")
    cpu = re.sub(r"^Intel\(R\) Core\(TM\)\s*", "Intel Core ", cpu)
    cpu = re.sub(r" (\d+)-Core Processor$", r" · \1C /", cpu)
    cpu = f"{cpu} {env['logicalThreads']}T" if cpu.endswith("/") else f"{cpu} · {env['logicalThreads']}T"
    gpu = env["gpu"].split(" (")[0].removeprefix("AMD Radeon ")
    if data["videoMemory"]:
        gpu += f" · {data['videoMemory'] / 1024:g} GiB"
    system = env["os"].split(" (Linux ")[0]
    mesa = re.search(r"Mesa [\d.]+", env["opengl"])
    if mesa:
        system += " · " + mesa.group()
    java = re.sub(r'^.*version "([^"]+)".*$', r"Java \1", env["jre"])
    heap = re.sub(r"-Xms(\d+)g -Xmx(\d+)g, (.+)", r"\3 · \1–\2 GiB", env["jvmHeapGc"])
    meta = [env["gameVersion"], f"{env['modCount']} 个模组"]
    if data["size"]:
        meta.append(f"{data['size']} DP 混战" if sector else f"战场规模 {data['size']}")
    resolution, _, options = env["resolution"].partition(", ")
    meta.append(resolution.replace("x", " × "))
    conditions = f"{suite} · {mission}，{display_options(options)}。"
    if "vanilla" in report["results"]:
        conditions += f"无优化基线保留相同的 {env['modCount']} 个基础模组。"

    config = config_notes(report)
    if env.get("graphicsLibVersion"):
        config.append(f"GraphicsLib {env['graphicsLibVersion']}")
    method = f"帧率及帧时间来自外部采集器的 {data['seconds']} 秒记录。"
    if sector:
        internal = {r["internalSeconds"] for r in data["rows"] if "internalSeconds" in r}
        if internal:
            times = "、".join(map(str, sorted(internal)))
            method += f"战斗推进速度及帧时间标准差来自 SectorBench 的 {times} 秒记录。正常速度为 100%。"
    elif any(r.get("jitter") is not None for r in data["rows"]):
        method += "游戏速度及帧时间标准差取自 GraphicsLib 末次采样。"
    if any("vram" in r for r in data["rows"]):
        method += "战斗显存" + vram_note(data["rows"]) + "。"

    fields = {
        "VERSION": escape(sso_version or detect_sso_version()),
        "TITLE": escape(title_suffix or "性能基准报告"),
        "SUITE": escape(suite),
        "DATE": escape(env["timestamp"][:10].replace("-", ".")),
        "META": "<i></i>".join(f"<span>{escape(item)}</span>" for item in meta),
        "CPU": escape(cpu),
        "GPU": escape(gpu),
        "SYSTEM": escape(system),
        "JAVA": escape(f"{java} · {heap}"),
        "TREND": f"预热 {data['warmup']} 秒，采样 {data['seconds']} 秒。曲线为 {data['window']} 秒滑动平均帧率。",
        "CONDITIONS": escape(conditions),
        "METHOD": escape(method),
        "CONFIG": "<p><b>配置说明</b>" + escape("。".join(config)) + "。</p>" if config else "",
    }
    return render_page("report", fields, data)


def _merge_device_notes(kinds: list[str], values: list[str]) -> str:
    non_empty = [(k, v) for k, v in zip(kinds, values) if v]
    if not non_empty:
        return ""
    unique_vals = list(dict.fromkeys(v for _, v in non_empty))
    if len(unique_vals) == 1 and len(non_empty) == len(kinds):
        return unique_vals[0]
    grouped: list[str] = []
    for val in unique_vals:
        group_kinds = [k for k, v in non_empty if v == val]
        grouped.append(f"{'、'.join(group_kinds)}　{val}")
    return "。".join(grouped)


def read_multi_results(
    device_specs: list[tuple[str, Path]],
) -> tuple[list[dict[str, Any]], list[str], tuple, dict[str, str]]:
    """为多机海报和展示页共用设备校验、帧率序列与测试说明。"""
    if len(device_specs) not in (2, 3):
        raise ValueError("多设备海报需要 2 或 3 份基准报告")
    resolved = [p.resolve() for _, p in device_specs]
    if len(set(resolved)) != len(resolved):
        raise ValueError("多设备海报不能重复使用同一份报告目录")

    devices, dates, conditions, kinds = [], [], [], []
    notes: dict[str, list[str]] = {k: [] for k in ("采样", "配置", "版本", "星核", "Zink", "例外", "排除")}
    for kind, directory in device_specs:
        kinds.append(kind)
        report = json.loads((directory / "report.json").read_text(encoding="utf-8"))
        data = read_results(directory, report, dual=True)
        env = report["environment"]
        dates.append(env["timestamp"][:10].replace("-", "."))
        resolution, _, options = env["resolution"].partition(", ")
        conditions.append((env["gameVersion"], resolution, data["mission"], data["size"]))
        cpu = re.sub(r"^.*?Intel\(R\) Core\(TM\)\s*", "", env["cpu"])
        cpu = re.sub(r"\s*\(\d+\s+logical threads\)$", "", cpu).removeprefix("AMD ")
        cpu = re.sub(r" \d+-Core Processor$", "", cpu)
        gpu = re.sub(r"/PCIe/SSE\d*$", "", env["gpu"].split(" (")[0])
        gpu = (
            gpu.removeprefix("AMD Radeon ")
            .removeprefix("NVIDIA GeForce ")
            .removeprefix("Intel(R) ")
            .replace("(R)", "")
            .removesuffix(" GPU")
            .strip()
        )
        system = re.sub(r"^Windows-(\d+)-.*", r"Windows \1", env["os"].split(" (Linux ")[0])
        has_vram = any("vram" in r for r in data["rows"] if not r.get("failed"))
        data.update(
            kind=escape(kind),
            cpu=escape(cpu),
            gpu=escape(gpu),
            os=escape(system),
            mods=int(env["modCount"]),
            hasVram=has_vram,
            memoryNote=escape("显存" + vram_note(data["rows"]) + "。")
            if any(r.get("vramSnapshot") for r in data["rows"]) else "",
        )
        devices.append(data)

        times = "、".join(map(str, sorted({r["internalSeconds"] for r in data["rows"] if "internalSeconds" in r})))
        notes["采样"].append(
            f"预热 {data['warmup']} 秒，帧率采样 {data['seconds']} 秒，曲线取 {data['window']} 秒滑动平均。"
            f"推进速度由 SectorBench 统计约 {times} 秒"
        )
        java = re.sub(r'^.*version "([^"]+)".*$', r"Java \1", env["jre"])
        heap = re.sub(r"-Xms(\d+)g -Xmx\1g, (.+)", r"\1 GiB 堆，\2", env["jvmHeapGc"])
        settings = f"{java}，{heap}。{display_options(options)}"
        if env.get("graphicsLibVersion"):
            settings += f"。启用 GraphicsLib {env['graphicsLibVersion']}"
        notes["配置"].append(settings)
        notes["版本"].append("，".join(scheme_notes(report)))
        results = report["results"]
        starcore = ""
        if "starcore_full_zink" in results or "starcore_full" in results:
            starcore = "满配包含星核引擎、FR、VOpt 与 HN"
        notes["星核"].append(starcore)
        mesa = env.get("prepMetrics", {}).get("mesaZinkVersion")
        notes["Zink"].append(f"Mesa {mesa}" if "starcore_full_zink" in results and mesa else "")
        exception_items = [
            f"{TARGETS[k][0]} 使用 {gc}" for k, gc in env.get("gcOverrides", {}).items() if k in results
        ]
        exception_items.extend(java_override_notes(report))
        notes["例外"].append("；".join(exception_items))
        notes["排除"].append("、".join(env.get("excludedMods") or []))

    if len(set(conditions)) != 1:
        raise ValueError(f"多设备海报的游戏版本、分辨率、任务和战场规模必须一致，实际为 {conditions}")
    merged = {label: _merge_device_notes(kinds, values) for label, values in notes.items()}
    return devices, dates, conditions[0], merged


def build_multi_html(
    device_specs: list[tuple[str, Path]],
    title_suffix: str = "",
    sso_version: str | None = None,
) -> str:
    """按相同场景生成双设备或三设备宣传海报。"""
    devices, dates, (game, resolution, mission, size), notes = read_multi_results(device_specs)
    scene = {"sb_modded_std": "模组混战", "sb_vanilla_std": "原版编队"}.get(mission, mission)
    viewport_width = 1200 if len(devices) == 3 else 1080
    meta = [game, resolution.replace("x", " × ")]
    if len({d["mods"] for d in devices}) == 1:
        meta.append(f"{devices[0]['mods']} 个基础模组")
    fields = {
        "VERSION": escape(sso_version or detect_sso_version()),
        "DATE": " – ".join(sorted(set(map(escape, dates)))),
        "TITLE": escape(title_suffix or f"{size} DP {scene.removeprefix('模组')}实测"),
        "META": "".join(f"<span>{escape(item)}</span>" for item in meta),
        "SCENE": escape(
            f"SectorBench {scene}。无优化基线保留基础模组，关闭全部参测优化方案。倍率按舍入前的数值计算。"
        ),
        "WIDTH": str(viewport_width),
    }
    paragraphs = []
    for label, text in notes.items():
        if not text:
            continue
        paragraphs.append(f"<p><b>{label}</b><span>{escape(text)}。</span></p>")
    fields["NOTES"] = "".join(paragraphs)
    return render_page("dual", fields, devices)


def build_dual_html(laptop: Path, desktop: Path, title_suffix: str = "", sso_version: str | None = None) -> str:
    """双设备海报兼容入口。"""
    return build_multi_html([("笔记本", laptop), ("台式机", desktop)], title_suffix, sso_version)


def render_html_to_png(
    html_path: Path, png_path: Path, width: int = 1440, scale: float = 2.0, *, dual: bool = False
) -> None:
    overview = png_path.with_name(f"{png_path.stem}-overview.png")
    with tempfile.TemporaryDirectory(prefix="sso-chrome-bench-") as profile:
        subprocess.run(
            [
                "node",
                str(CHART / "capture.cjs"),
                profile,
                html_path.resolve().as_uri(),
                str(png_path),
                str(overview),
                str(width),
                str(scale),
                "dual" if dual else "report",
            ],
            check=True,
        )


def main() -> int:
    parser = argparse.ArgumentParser(description="导出单设备交互报告或双/三设备 PNG / JPG 宣传长图")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--report-dir", type=Path, help="单设备基准目录，输出 HTML、PNG 和首屏 PNG")
    mode.add_argument("--laptop-dir", type=Path, help="双设备海报左栏的笔记本基准目录")
    mode.add_argument(
        "--device",
        action="append",
        metavar="LABEL=DIR",
        help="多设备宣传长图（可重复传入 2~3 次），格式如 --device 笔记本核显=path --device 笔记本独显=path --device 台式工作站=path",
    )
    parser.add_argument("--desktop-dir", type=Path, help="双设备海报右栏的台式机基准目录")
    parser.add_argument("--out-png", type=Path, help="完整长图路径，其他输出与它同目录、同名前缀")
    parser.add_argument("--title-suffix", default="", help="单设备报告副标题或海报主标题")
    parser.add_argument("--sso-version", help="指定报告中的 SSO 版本，默认取当前仓库版本")
    parser.add_argument("--width", type=int, help="缩放前宽度，单设备默认 1440，双设备默认 1080，三设备默认 1200")
    parser.add_argument("--scale", type=float, default=2.0, help="PNG 缩放倍数，默认 2")
    args = parser.parse_args()
    multi_specs: list[tuple[str, Path]] | None = None
    if args.device:
        if args.desktop_dir is not None:
            parser.error("--device 不能与 --desktop-dir 同时使用")
        multi_specs = []
        for raw_item in args.device:
            if "=" not in raw_item:
                parser.error(f"--device 格式必须为 LABEL=DIR，收到: {raw_item}")
            label, raw_path = raw_item.split("=", 1)
            label = label.strip()
            if not label:
                parser.error(f"--device 标签不能为空: {raw_item}")
            multi_specs.append((label, Path(raw_path.strip())))
        if len(multi_specs) < 2:
            parser.error("--device 至少需要传入 2 份基准报告")
    elif args.laptop_dir is not None:
        if args.desktop_dir is None:
            parser.error("--laptop-dir 和 --desktop-dir 必须同时使用")
        multi_specs = [("笔记本", args.laptop_dir), ("台式机", args.desktop_dir)]
    elif args.desktop_dir is not None:
        parser.error("--laptop-dir 和 --desktop-dir 必须同时使用")

    dual = multi_specs is not None
    default_width = 1200 if (multi_specs and len(multi_specs) >= 3) else (1080 if dual else 1440)
    width = args.width if args.width is not None else default_width
    if width <= 0 or args.scale <= 0 or not math.isfinite(args.scale):
        parser.error("宽度和缩放倍数必须为正数")
    ver = args.sso_version or detect_sso_version()
    if args.out_png:
        out_png = args.out_png
    elif multi_specs:
        tag = f"multi{len(multi_specs)}" if len(multi_specs) >= 3 else "dual"
        out_png = multi_specs[-1][1] / f"benchmark-{ver}-{tag}.png"
    else:
        out_png = args.report_dir / f"benchmark-{ver}.png"
    if out_png.suffix.lower() != ".png":
        parser.error("--out-png 的扩展名必须是 .png")
    out_html = out_png.with_suffix(".html")
    try:
        if multi_specs:
            page = build_multi_html(multi_specs, args.title_suffix, ver)
        else:
            page = build_html(args.report_dir, args.title_suffix, ver)
    except (OSError, ValueError, KeyError) as exc:
        parser.error(f"读取基准数据失败，{exc}")
    out_html.parent.mkdir(parents=True, exist_ok=True)
    out_html.write_text(page, encoding="utf-8")
    print(f"[chart] saved {out_html}", flush=True)
    render_html_to_png(out_html, out_png, width=width, scale=args.scale, dual=dual)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
