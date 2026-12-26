#!/usr/bin/env python3
"""用基准报告和逐帧记录生成单设备交互报告或双设备宣传长图。

在仓库根目录运行 python tools/bench/render_benchmark_chart.py --report-dir <测试目录>。
双设备传入 --laptop-dir <笔记本目录> --desktop-dir <台式机目录>。详见 tools/bench/README.md。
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
    "starcore_full": ("星核满配", "#d4a678"),
    "fr_vopt": ("FR + VramOpt", "#9a9fbb"),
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
        raise ValueError(f"{report_dir} 双设备海报需要 SectorBench 的 vanilla 和 sso_bc 两组数据")
    for key, (name, color) in TARGETS.items():
        if key not in results:
            continue
        run = results[key]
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
        for phase, ram, vram in ((combat, "mem", "vram"), (startup, "rss", "gpu")):
            if phase.get("peakRssMb") is not None:
                row[ram] = phase["peakRssMb"] / 1024
            if phase.get("peakVramMb") and phase["peakVramMb"] > 0:
                row[vram] = phase["peakVramMb"] / 1024
                if phase.get("vramSource") == "sectorbench":
                    row[vram + "Snapshot"] = True
        if "cold" in run:
            row["cold"] = run["cold"]["startup"]["wallSec"]
            costs = [PREP_TIMES[mod] for mod in TARGET_EXTRA_MODS[key]]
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
                        raise ValueError(f"{source} 双设备海报需要固定规模的战斗")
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
                if total and total > 0:
                    vram_totals.add(total)
        elif warm.get("graphicsLibStats"):
            stats = warm["graphicsLibStats"][-1]
            battle_sizes.add(stats["glBattleSize"])
            row.update(speed=stats.get("glGameSpeedPct"), jitter=stats.get("glStdevMs"))
        rows.append(row)
    if len(battle_sizes) > 1 or len(vram_totals) > 1:
        raise ValueError(f"测试环境不一致，战场规模 {battle_sizes}，显存容量 {vram_totals}")
    mission, warmup, seconds = samples.pop()
    return {
        "rows": rows,
        "mission": mission,
        "warmup": warmup,
        "seconds": seconds,
        "window": window,
        "size": next(iter(battle_sizes), None),
        "videoMemory": next(iter(vram_totals), None),
        "bake": results.get("sso_bc", {}).get("bake"),
        "prep": prep,
    }


def config_notes(report: dict[str, Any]) -> list[str]:
    env = report["environment"]
    prep = env.get("prepMetrics", {})
    mods = {mod for key in report["results"] for mod in TARGET_EXTRA_MODS[key]}
    config = []
    if any(k.startswith("fr") or k == "starcore_full" for k in report["results"]):
        config.append("FR 为 " + TARGET_LABELS["fr"])
    for mod, label, field in [
        ("VramOptimizer", "VramOpt 为 VramOptimizer", "vramOptimizerVersion"),
        ("hypernova_infinite_engine", "HN 为 Hypernova", "hypernovaVersion"),
        ("galaxy_kernel", "星核引擎", "starcoreVersion"),
    ]:
        if mod in mods:
            config.append(f"{label} {str(prep.get(field, '')).removeprefix('VOpt ').rstrip('.')}".strip())
    if "starcore_full" in report["results"]:
        config.append("星核满配含 FR、VramOpt、HN 与星核引擎")
    for key, gc in env.get("gcOverrides", {}).items():
        if key in report["results"]:
            config.append(f"{TARGETS[key][0]} 使用 {gc}")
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
    cpu = env["cpu"].split(" (")[0].removeprefix("AMD ")
    cpu = re.sub(r" (\d+)-Core Processor$", r" · \1C /", cpu) + f" {env['logicalThreads']}T"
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


def build_dual_html(laptop: Path, desktop: Path, title_suffix: str = "", sso_version: str | None = None) -> str:
    """按设备读取独立的基线和采样，只有两边一致的条件才合并展示。"""
    if laptop.resolve() == desktop.resolve():
        raise ValueError("笔记本和台式机必须使用不同的报告目录")
    devices, dates, conditions = [], [], []
    notes = {"采样": [], "显存": [], "配置": [], "方案": []}
    for kind, directory in (("笔记本", laptop), ("台式机", desktop)):
        report = json.loads((directory / "report.json").read_text(encoding="utf-8"))
        data = read_results(directory, report, dual=True)
        env = report["environment"]
        dates.append(env["timestamp"][:10].replace("-", "."))
        resolution, _, options = env["resolution"].partition(", ")
        conditions.append((env["gameVersion"], resolution, data["mission"], data["size"]))
        cpu = re.sub(r"^.*?Intel\(R\) Core\(TM\)\s*", "", env["cpu"]).split(" (")[0].removeprefix("AMD ")
        cpu = re.sub(r" \d+-Core Processor$", "", cpu)
        gpu = (
            env["gpu"]
            .split(" (")[0]
            .removeprefix("AMD Radeon ")
            .removeprefix("NVIDIA GeForce ")
            .removesuffix(" GPU")
        )
        system = re.sub(r"^Windows-(\d+)-.*", r"Windows \1", env["os"].split(" (Linux ")[0])
        data.update(kind=kind, cpu=escape(cpu), gpu=escape(gpu), os=escape(system), mods=int(env["modCount"]))
        devices.append(data)

        times = "、".join(map(str, sorted({r["internalSeconds"] for r in data["rows"]})))
        notes["采样"].append(
            f"预热 {data['warmup']} 秒，外部采集器记录 {data['seconds']} 秒的帧率和帧时间，"
            f"曲线为 {data['window']} 秒滑动平均。战斗推进速度取自 SectorBench 约 {times} 秒的稳态记录"
        )
        notes["显存"].append(
            vram_note(data["rows"]) if any("vram" in r for r in data["rows"]) else "未采集显存"
        )
        java = re.sub(r'^.*version "([^"]+)".*$', r"Java \1", env["jre"])
        heap = re.sub(r"-Xms(\d+)g -Xmx\1g, (.+)", r"\1 GiB 堆，\2", env["jvmHeapGc"])
        settings = f"{java}，{heap}。{display_options(options)}"
        if env.get("graphicsLibVersion"):
            settings += f"。启用 GraphicsLib {env['graphicsLibVersion']}"
        notes["配置"].append(settings)
        notes["方案"].append("，".join(config_notes(report)))

    if conditions[0] != conditions[1]:
        raise ValueError(f"双设备海报的游戏版本、分辨率、任务和战场规模必须一致，实际为 {conditions}")
    game, resolution, mission, size = conditions[0]
    scene = {"sb_modded_std": "模组混战", "sb_vanilla_std": "原版编队"}.get(mission, mission)
    fields = {
        "VERSION": escape(sso_version or detect_sso_version()),
        "DATE": " – ".join(sorted(set(map(escape, dates)))),
        "TITLE": escape(title_suffix or f"{size} DP {scene.removeprefix('模组')}实测"),
        "META": escape(f"{game}　 ·　 {resolution.replace('x', ' × ')}"),
        "SCENE": escape(
            f"SectorBench {scene}。两台设备分别与本机基线对比。基线保留本机基础模组，不启用参测优化方案。"
        ),
    }
    paragraphs = []
    for label, (a, b) in notes.items():
        if not a and not b:
            continue
        text = (
            a
            if a == b
            else "。".join(f"{kind}{value}" for kind, value in (("笔记本", a), ("台式机", b)) if value)
        )
        if label == "显存":
            text += "。显存数据仅供同机比较"
        paragraphs.append(f"<p><b>{label}</b><span>{escape(text)}。</span></p>")
    fields["NOTES"] = "".join(paragraphs)
    return render_page("dual", fields, devices)


def render_html_to_png(
    html_path: Path, png_path: Path, width: int = 1440, scale: float = 2.0, *, dual: bool = False
) -> None:
    secondary = png_path.with_suffix(".jpg") if dual else png_path.with_name(f"{png_path.stem}-overview.png")
    with tempfile.TemporaryDirectory(prefix="sso-chrome-bench-") as profile:
        subprocess.run(
            [
                "node",
                str(CHART / "capture.cjs"),
                profile,
                html_path.resolve().as_uri(),
                str(png_path),
                str(secondary),
                str(width),
                str(scale),
                "dual" if dual else "report",
            ],
            check=True,
        )


def main() -> int:
    parser = argparse.ArgumentParser(description="导出单设备交互报告或双设备 PNG / JPG 宣传长图")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--report-dir", type=Path, help="单设备基准目录，输出 HTML、PNG 和首屏 PNG")
    mode.add_argument("--laptop-dir", type=Path, help="双设备海报左栏的笔记本基准目录")
    parser.add_argument("--desktop-dir", type=Path, help="双设备海报右栏的台式机基准目录")
    parser.add_argument("--out-png", type=Path, help="完整长图路径，其他输出与它同目录、同名前缀")
    parser.add_argument("--title-suffix", default="", help="单设备报告副标题或双设备海报主标题")
    parser.add_argument("--sso-version", help="指定报告中的 SSO 版本，默认取当前仓库版本")
    parser.add_argument("--width", type=int, help="缩放前宽度，单设备默认 1440，双设备默认 1080")
    parser.add_argument("--scale", type=float, default=2.0, help="PNG 缩放倍数，默认 2")
    args = parser.parse_args()
    dual = args.laptop_dir is not None
    if dual != (args.desktop_dir is not None):
        parser.error("--laptop-dir 和 --desktop-dir 必须同时使用")
    width = args.width if args.width is not None else (1080 if dual else 1440)
    if width <= 0 or args.scale <= 0 or not math.isfinite(args.scale):
        parser.error("宽度和缩放倍数必须为正数")
    ver = args.sso_version or detect_sso_version()
    out_png = args.out_png or (
        args.desktop_dir / f"benchmark-{ver}-dual.png" if dual else args.report_dir / f"benchmark-{ver}.png"
    )
    if out_png.suffix.lower() != ".png":
        parser.error("--out-png 的扩展名必须是 .png")
    out_html = out_png.with_suffix(".html")
    try:
        if dual:
            page = build_dual_html(args.laptop_dir, args.desktop_dir, args.title_suffix, ver)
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
