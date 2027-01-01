"""将多台设备的 SectorBench 报告投影为展示页所用的公开数据。"""

import argparse
import csv
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "bench"))
from render_benchmark_chart import read_multi_results

OUT = Path(__file__).parent / "src/data"
KINDS = ("笔记本核显", "笔记本独显", "台式工作站")
FIELDS = (
    "key",
    "name",
    "avg",
    "speed",
    "perMinute",
    "perf",
    "low",
    "tail",
    "ms",
    "p99",
    "mem",
    "vram",
    "vramSnapshot",
    "first",
    "warm",
    "pre",
    "actualGpu",
    "failed",
)


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def frame_excerpt(folder):
    """保留工作站最慢帧附近的连续 81 帧供读者操作，帧号取自测量窗口内的 CSV。"""
    with (folder / "sso_bc/warm/frametimes.csv").open(
        encoding="utf-8", newline=""
    ) as fh:
        rows = [
            (int(line["frame"]), float(line["dt_ms"])) for line in csv.DictReader(fh)
        ]
    peak = max(range(len(rows)), key=lambda i: rows[i][1])
    start = max(0, min(peak - 40, len(rows) - 81))
    frames = rows[start : start + 81]
    if len(frames) != 81:
        raise ValueError(f"{folder} 的测量窗口不足 81 帧")
    if any(frame != frames[0][0] + i for i, (frame, _) in enumerate(frames)):
        raise ValueError(f"{folder} 帧号不连续")
    return {"first": frames[0][0], "times": [dt for _, dt in frames]}


def extract(version, device_specs, before):
    sources = [folder for _, folder in device_specs]
    devices, dates, (game, resolution, mission, size), notes = read_multi_results(
        device_specs
    )
    if mission != "sb_modded_std":
        raise ValueError("本页展示的是固定规模的 SectorBench 模组混战")
    enabled = []
    conditions = set()
    for d, folder in zip(devices, sources):
        env = load(folder / "report.json")["environment"]
        if not any(r["key"] == "sso_bc" and "counts" in r for r in d["rows"]):
            raise ValueError(f"{folder} 缺少已完赛的 SSO BC7 数据")
        if not any(
            r["key"] not in ("sso_bc", "vanilla")
            and "counts" in r
            and not r.get("actualGpu")
            for r in d["rows"]
        ):
            raise ValueError(f"{folder} 没有同卡完赛的优化对照组")
        source = load(folder / "sso_bc/warm/sectorbench-report.json")["environment"]
        conditions.add(
            (
                d["seconds"],
                d["window"],
                d["warmup"],
                source["modListSha256"],
                tuple(env["excludedMods"]),
                env["resolution"],
            )
        )
        mods = source["enabledMods"]
        if d["mods"] != len(mods) or (enabled and enabled != mods):
            raise ValueError(f"{folder} 与其他平台的模组清单不一致")
        enabled = mods
    if len(conditions) != 1:
        raise ValueError("不同平台的测试条件不一致")
    seconds, window, warmup, fingerprint, excluded, _ = conditions.pop()
    initial = {m["id"]: m for m in load(before)["environment"]["enabledMods"]}
    disabled = [initial[key] for key in excluded]
    if {m["id"]: m for m in enabled + disabled} != initial or len(enabled) + len(
        disabled
    ) != len(initial):
        raise ValueError("初测模组与启用、停用清单不一致")
    bench = {
        "version": version,
        "date": " – ".join(sorted(set(dates))),
        "game": game.removeprefix("Starsector "),
        "resolution": resolution.replace("x", " × "),
        "size": size,
        "seconds": seconds,
        "window": window,
        "warmup": warmup,
        "mods": len(enabled),
        "sampling": notes["采样"],
        "config": notes["配置"],
        "versions": notes["版本"] + "。星核" + notes["星核"],
        "exceptions": notes["例外"],
        "devices": [
            {
                "kind": d["kind"],
                "gpu": d["gpu"].removesuffix(" Graphics"),
                "cpu": d["cpu"],
                "os": d["os"],
                "videoMemory": d["videoMemory"],
                "bake": d["bake"]["bakeWallSec"],
                "mesa": d["prep"]["mesaZinkVersion"],
                "rows": [{k: r[k] for k in FIELDS if k in r} for r in d["rows"]],
            }
            for d in devices
        ],
    }
    # 不导出本机路径、运行参数和日志。异卡实测只留在明细中。
    traces = [
        {
            r["key"]: r["counts"]
            for r in d["rows"]
            if "counts" in r and not r.get("actualGpu")
        }
        for d in devices
    ]

    def public_mod(mod):
        return {k: mod[k].strip() for k in ("name", "version", "id")}

    manifest = {
        "fingerprint": fingerprint,
        "excluded": [public_mod(m) for m in disabled],
        "enabled": [
            public_mod(m) for m in sorted(enabled, key=lambda m: m["name"].casefold())
        ],
    }
    return {
        "bench": bench,
        "traces": traces,
        "mods": manifest,
        "frames": frame_excerpt(sources[-1]),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True, help="当次测评的 SSO 版本号")
    parser.add_argument(
        "--before",
        type=Path,
        required=True,
        help="停用冲突模组前的 sectorbench-report.json",
    )
    parser.add_argument(
        "--device",
        action="append",
        default=[],
        metavar="标签=目录",
        help="按顺序传入 2 到 3 台设备（例如 --device 中端工作站=dir1 --device 旗舰工作站=dir2）",
    )
    parser.add_argument(
        "sources",
        type=Path,
        nargs="*",
        metavar="目录",
        help="兼容旧用法：依次传入 3 个设备报告目录（核显 笔记本独显 工作站）",
    )
    args = parser.parse_args()
    if args.device and args.sources:
        parser.error("不能同时传入 --device 和位置目录参数")
    if args.device:
        device_specs = []
        for item in args.device:
            if "=" not in item:
                parser.error(f"--device 参数格式应为 标签=目录，实际为: {item}")
            label, raw_path = item.split("=", 1)
            label = label.strip()
            if not label or not raw_path.strip():
                parser.error(f"--device 参数缺少标签或目录: {item}")
            device_specs.append((label, Path(raw_path.strip())))
        if not (2 <= len(device_specs) <= 3):
            parser.error(f"仅支持导入 2 到 3 台设备，实际传入 {len(device_specs)} 台")
    elif len(args.sources) == 3:
        device_specs = list(zip(KINDS, args.sources, strict=True))
    else:
        parser.error("请通过 2–3 个 --device 标签=目录 指定设备，或按旧格式传入 3 个目录")

    for name, data in extract(args.version, device_specs, args.before).items():
        text = json.dumps(
            data,
            ensure_ascii=False,
            indent=2 if name != "traces" else None,
            allow_nan=False,
        )
        (OUT / f"{name}.json").write_text(text + "\n", encoding="utf-8")
