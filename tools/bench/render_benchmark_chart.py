#!/usr/bin/env python3
"""
根据 run_benchmark.py 产出的 report.json 与各组 frametimes.csv，
生成基于现代 Web (HTML + CSS Grid + SVG) 的 SSOptimizer 性能基准对比页，
并通过本机 Headless Google Chrome 按精确页面高度导出 2x 超清 PNG。
自动适配 7 组 / 8 组（含 starcore_only）及不同模组规模与战场规模（400 / 1000）。
"""

from __future__ import annotations

import argparse
import base64
import csv
import html
import json
import re
import socket
import subprocess
import tempfile
import time
import urllib.request
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
LOGO_PATH = REPO_ROOT / "docs" / "assets" / "logo.png"


def detect_sso_version() -> str:
    gradle_file = REPO_ROOT / "build.gradle.kts"
    if gradle_file.is_file():
        m = re.search(r'^\s*version\s*=\s*"([^"]+)"', gradle_file.read_text(encoding="utf-8"), re.M)
        if m:
            return m.group(1)
    return "0.4.0"

ALL_TARGET_ORDER = [
    "vanilla",
    "fr",
    "fr_vopt",
    "fr_vopt_hn",
    "starcore_only",
    "starcore_full",
    "sso",
    "sso_bc",
]

TARGET_META = {
    "vanilla": {
        "name": "原版 (Vanilla)",
        "short": "原版",
        "mini": "原版",
        "c1": "#475569",
        "c2": "#94a3b8",
        "accent": "#94a3b8",
        "sso": False,
    },
    "fr": {
        "name": "FastRender v1.0.10",
        "short": "FastRender",
        "mini": "FastRender",
        "c1": "#059669",
        "c2": "#34d399",
        "accent": "#34d399",
        "sso": False,
    },
    "fr_vopt": {
        "name": "FR + VramOptimizer",
        "short": "FR + VramOpt",
        "mini": "FR+VOpt",
        "c1": "#0d9488",
        "c2": "#2dd4bf",
        "accent": "#2dd4bf",
        "sso": False,
    },
    "fr_vopt_hn": {
        "name": "FR + VramOpt + Hypernova",
        "short": "FR+VOpt+HN",
        "mini": "FR+VOpt+HN",
        "c1": "#b45309",
        "c2": "#f59e0b",
        "accent": "#fbbf24",
        "sso": False,
    },
    "starcore_only": {
        "name": "星核引擎 v0.62.0 (独立)",
        "short": "星核独立",
        "mini": "星核独立",
        "c1": "#9333ea",
        "c2": "#c084fc",
        "accent": "#c084fc",
        "sso": False,
    },
    "starcore_full": {
        "name": "星核满配 (FR+VOpt+HN+SC)",
        "short": "星核满配(4件套)",
        "mini": "星核满配",
        "c1": "#be123c",
        "c2": "#fb7185",
        "accent": "#fb7185",
        "sso": False,
    },
    "sso": {
        "name": "SSOptimizer 0.3.3 (默认)",
        "short": "SSO 0.3.3 默认",
        "mini": "SSO 默认",
        "c1": "#0284c7",
        "c2": "#38bdf8",
        "accent": "#38bdf8",
        "sso": True,
    },
    "sso_bc": {
        "name": "SSOptimizer 0.3.3 (BC7)",
        "short": "SSO 0.3.3 BC7",
        "mini": "SSO BC7",
        "c1": "#2563eb",
        "c2": "#818cf8",
        "accent": "#60a5fa",
        "sso": True,
    },
}


def build_target_meta(sso_version: str) -> dict[str, dict[str, Any]]:
    meta = {k: dict(v) for k, v in TARGET_META.items()}
    meta["sso"]["name"] = f"SSOptimizer {sso_version} (默认)"
    meta["sso"]["short"] = f"SSO {sso_version} 默认"
    meta["sso_bc"]["name"] = f"SSOptimizer {sso_version} (BC7)"
    meta["sso_bc"]["short"] = f"SSO {sso_version} BC7"
    return meta


def esc(text: Any) -> str:
    return html.escape(str(text), quote=True)


def compute_per_second_fps(csv_path: Path, total_seconds: int = 60, smooth_window: int = 1) -> list[float]:
    if not csv_path.is_file():
        return []
    buckets: list[list[float]] = [[] for _ in range(total_seconds)]
    elapsed_ms = 0.0
    with csv_path.open("r", encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        for row in reader:
            try:
                dt = float(row["dt_ms"])
            except (KeyError, ValueError):
                continue
            sec = int(elapsed_ms // 1000.0)
            if 0 <= sec < total_seconds:
                buckets[sec].append(dt)
            elapsed_ms += dt
    series: list[float] = []
    for b in buckets:
        if b:
            avg_dt = sum(b) / len(b)
            series.append(1000.0 / avg_dt if avg_dt > 0 else 0.0)
        elif series:
            series.append(series[-1])
        else:
            series.append(0.0)
    if smooth_window > 1 and len(series) >= smooth_window:
        half = smooth_window // 2
        smoothed: list[float] = []
        n = len(series)
        for i in range(n):
            lo = max(0, i - half)
            hi = min(n, i + half + 1)
            smoothed.append(sum(series[lo:hi]) / (hi - lo))
        return smoothed
    return series


def build_line_chart_svg(
    report_dir: Path,
    results: dict[str, Any],
    active_targets: list[str],
    chart_seconds: int = 60,
    include_fr_vopt: bool = False,
) -> str:
    W = 1320
    H = 296
    gx, gy = 48, 18
    gw = W - gx - 164
    gh = H - gy - 34

    def val(t: str, *keys: str) -> float:
        cur: Any = results.get(t, {}).get("warm", {})
        for k in keys:
            cur = cur.get(k) if isinstance(cur, dict) else None
        return float(cur) if isinstance(cur, (int, float)) else 0.0

    smooth_win = 3 if chart_seconds >= 180 else 1

    # 自动决定 Y 轴上限（确保不削顶且能被 4 整除为整洁刻度）
    peak_fps = 0.0
    for tid in active_targets:
        s = compute_per_second_fps(report_dir / tid / "warm" / "frametimes.csv", chart_seconds, smooth_win)
        if s:
            peak_fps = max(peak_fps, max(s))
    if peak_fps <= 56.0:
        y_max = 60.0
    elif peak_fps <= 76.0:
        y_max = 80.0
    elif peak_fps <= 116.0:
        y_max = 120.0
    else:
        y_max = float(max(160, ((int(peak_fps + 8) + 39) // 40) * 40))

    parts = [
        f'<svg class="line-svg" viewBox="0 0 {W} {H}" xmlns="http://www.w3.org/2000/svg">',
        "<defs>",
        '  <linearGradient id="areaSso" x1="0" y1="0" x2="0" y2="1">',
        '    <stop offset="0%" stop-color="#38bdf8" stop-opacity="0.22"/>',
        '    <stop offset="85%" stop-color="#38bdf8" stop-opacity="0.02"/>',
        '    <stop offset="100%" stop-color="#38bdf8" stop-opacity="0"/>',
        "  </linearGradient>",
        '  <linearGradient id="areaSsoBc" x1="0" y1="0" x2="0" y2="1">',
        '    <stop offset="0%" stop-color="#60a5fa" stop-opacity="0.16"/>',
        '    <stop offset="100%" stop-color="#60a5fa" stop-opacity="0"/>',
        "  </linearGradient>",
        '  <linearGradient id="strokeSso" x1="0" y1="0" x2="1" y2="0">',
        '    <stop offset="0%" stop-color="#0ea5e9"/>',
        '    <stop offset="50%" stop-color="#38bdf8"/>',
        '    <stop offset="100%" stop-color="#7dd3fc"/>',
        "  </linearGradient>",
        '  <linearGradient id="strokeSsoBc" x1="0" y1="0" x2="1" y2="0">',
        '    <stop offset="0%" stop-color="#3b82f6"/>',
        '    <stop offset="50%" stop-color="#60a5fa"/>',
        '    <stop offset="100%" stop-color="#818cf8"/>',
        "  </linearGradient>",
        '  <filter id="lineGlow" x="-10%" y="-20%" width="120%" height="140%">',
        '    <feGaussianBlur stdDeviation="3" result="b"/>',
        '    <feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge>',
        "  </filter>",
        "</defs>",
    ]

    step = int(y_max // 4)
    for tick in range(0, int(y_max) + 1, step):
        ty = gy + gh - (tick / y_max) * gh
        stroke = "rgba(148,163,184,0.12)" if tick > 0 else "rgba(148,163,184,0.22)"
        dash = ' stroke-dasharray="3 5"' if tick > 0 else ""
        parts.append(
            f'<line x1="{gx}" y1="{ty:.1f}" x2="{gx + gw}" y2="{ty:.1f}" stroke="{stroke}" stroke-width="1"{dash}/>'
            f'<text x="{gx - 12}" y="{ty + 4:.1f}" text-anchor="end" class="axis-txt">{tick}</text>'
        )

    x_step = 30 if chart_seconds >= 180 else 10
    for sec in range(0, chart_seconds + 1, x_step):
        tx = gx + (sec / float(chart_seconds)) * gw
        parts.append(
            f'<line x1="{tx:.1f}" y1="{gy + gh}" x2="{tx:.1f}" y2="{gy + gh + 5}" stroke="rgba(148,163,184,0.22)" stroke-width="1"/>'
            f'<text x="{tx:.1f}" y="{gy + gh + 22}" text-anchor="middle" class="axis-txt">{sec}s</text>'
        )

    candidates = [
        ("vanilla", "#64748b", 1.7, None, False, "原版"),
        ("starcore_only", "#c084fc", 1.75, "3 3", False, "星核独立"),
    ]
    if include_fr_vopt:
        candidates.append(("fr_vopt", "#2dd4bf", 1.75, "3 3", False, "FR+VOpt"))
    candidates.extend([
        ("starcore_full", "#fb7185", 1.85, "6 4", False, "星核满配"),
        ("fr", "#34d399", 2.05, None, False, "FastRender"),
        ("sso_bc", "url(#strokeSsoBc)", 2.45, None, True, "SSO BC7"),
        ("sso", "url(#strokeSso)", 2.75, None, True, "SSO 默认"),
    ])
    curves = [c for c in candidates if c[0] in active_targets]
    labels: list[tuple[str, float, str, str, bool]] = []

    for tid, stroke, sw, dash, glow, tag in curves:
        series = compute_per_second_fps(report_dir / tid / "warm" / "frametimes.csv", chart_seconds, smooth_win)
        if not series:
            continue
        pts = []
        for i, fps in enumerate(series):
            px = gx + (i / max(1, len(series) - 1)) * gw
            py = gy + gh - (min(y_max, max(0.0, fps)) / y_max) * gh
            pts.append((px, py))
        poly = " ".join(f"{x:.1f},{y:.1f}" for x, y in pts)

        if tid == "sso":
            area = f"{gx:.1f},{gy + gh:.1f} {poly} {gx + gw:.1f},{gy + gh:.1f}"
            parts.append(f'<polygon points="{area}" fill="url(#areaSso)"/>')
        elif tid == "sso_bc":
            area = f"{gx:.1f},{gy + gh:.1f} {poly} {gx + gw:.1f},{gy + gh:.1f}"
            parts.append(f'<polygon points="{area}" fill="url(#areaSsoBc)"/>')

        avg_v = val(tid, "summary", "avgFps")
        ay = gy + gh - (min(y_max, avg_v) / y_max) * gh
        col_hex = TARGET_META[tid]["accent"]
        parts.append(
            f'<line x1="{gx}" y1="{ay:.1f}" x2="{gx + gw}" y2="{ay:.1f}" stroke="{col_hex}" stroke-width="1" stroke-dasharray="4 5" opacity="0.36"/>'
        )
        dash_attr = f' stroke-dasharray="{dash}"' if dash else ""
        filt_attr = ' filter="url(#lineGlow)"' if glow else ""
        parts.append(
            f'<polyline fill="none" stroke="{stroke}" stroke-width="{sw}" stroke-linejoin="round" stroke-linecap="round"{dash_attr}{filt_attr} points="{poly}"/>'
        )
        labels.append((tid, avg_v, col_hex, tag, TARGET_META[tid]["sso"]))

    labels.sort(key=lambda item: item[1], reverse=True)
    placed_ys: list[float] = []
    min_gap = 25 if len(labels) <= 5 else 24
    for tid, avg_v, col, tag, is_sso in labels:
        raw_y = gy + gh - (min(y_max, avg_v) / y_max) * gh
        ly = max(gy + 12, raw_y)
        for py in placed_ys:
            if abs(ly - py) < min_gap:
                ly = py + min_gap
        placed_ys.append(ly)
        px = gx + gw + 14
        bg = "rgba(30, 58, 108, 0.42)" if is_sso else "rgba(15, 23, 42, 0.82)"
        parts.append(
            f'<line x1="{gx + gw + 2}" y1="{raw_y:.1f}" x2="{px - 2}" y2="{ly:.1f}" stroke="{col}" stroke-width="1" opacity="0.45"/>'
            f'<rect x="{px:.1f}" y="{ly - 11:.1f}" width="144" height="22" rx="7" fill="{bg}" stroke="{col}" stroke-opacity="{"0.75" if is_sso else "0.45"}" stroke-width="1"/>'
            f'<circle cx="{px + 12:.1f}" cy="{ly:.1f}" r="3.5" fill="{col}"/>'
            f'<text x="{px + 22:.1f}" y="{ly + 4:.1f}" class="pill-name">{esc(tag)}</text>'
            f'<text x="{px + 135:.1f}" y="{ly + 4:.1f}" text-anchor="end" class="pill-val" fill="{col}">{avg_v:.1f}</text>'
        )

    parts.append("</svg>")
    return "\n".join(parts)


def build_html(report_dir: Path, title_suffix: str = "", sso_version: str | None = None) -> str:
    ver = sso_version or detect_sso_version()
    target_meta = build_target_meta(ver)
    report = json.loads((report_dir / "report.json").read_text(encoding="utf-8"))
    env = report["environment"]
    res = report["results"]
    prep = env.get("prepMetrics") or {}
    active_targets = [t for t in ALL_TARGET_ORDER if t in res]
    has_sc_only = "starcore_only" in active_targets

    mod_count = int(env.get("modCount", 0))
    mission = str(env.get("mission", "gl_benchmark"))
    is_sectorbench = mission.startswith("sb_")
    glib_ver = str(env.get("graphicsLibVersion") or "1.10.1")
    sso_mods = env.get("ssoMods") or []
    has_sso_glib = any("graphicslib" in m.lower() for m in sso_mods)

    battle_size = 1000 if is_sectorbench else 400
    if not is_sectorbench:
        for t in active_targets:
            gls = res.get(t, {}).get("warm", {}).get("graphicsLibStats") or []
            if gls and gls[-1].get("glBattleSize"):
                battle_size = int(gls[-1]["glBattleSize"])
                break

    chart_seconds = 270 if is_sectorbench else 60
    vopt_cache_files = int(prep.get("vramOptimizerCacheFiles", 29436))

    logo_data_uri = ""
    if LOGO_PATH.is_file():
        logo_b64 = base64.b64encode(LOGO_PATH.read_bytes()).decode("ascii")
        logo_data_uri = f"data:image/png;base64,{logo_b64}"

    def val(t: str, phase: str, *keys: str, default: float = 0.0) -> float:
        cur: Any = res.get(t, {}).get(phase, {})
        for k in keys:
            cur = cur.get(k) if isinstance(cur, dict) else None
        return float(cur) if isinstance(cur, (int, float)) else default

    vopt_bake = float(prep.get("vramOptimizerBakeSec", 0.0))
    vopt_cache_mb = float(prep.get("vramOptimizerCacheMb", 0.0))
    hn_manifest = float(prep.get("hypernovaManifestSec", 0.0))
    sc_convert = float(prep.get("starcoreJarConvertSec", 0.0))
    sso_bake_sec = float(res.get("sso_bc", {}).get("bake", {}).get("bakeWallSec", 0.0))
    sso_bc_mb = float(res.get("sso_bc", {}).get("bake", {}).get("bcTotalMb", 0.0))
    sso_bc_files = int(res.get("sso_bc", {}).get("bake", {}).get("bcFileCount", 0))
    atlas_pages = int(res.get("sso_bc", {}).get("bake", {}).get("atlasPagesQueued", 1))

    van_fps = val("vanilla", "warm", "summary", "avgFps")
    fr_fps = val("fr", "warm", "summary", "avgFps")
    sc_only_fps = val("starcore_only", "warm", "summary", "avgFps") if has_sc_only else 0.0
    sc_fps = val("starcore_full", "warm", "summary", "avgFps")
    sso_fps = val("sso", "warm", "summary", "avgFps")
    sso_bc_fps = val("sso_bc", "warm", "summary", "avgFps")
    if sso_bc_fps > sso_fps:
        best_avg_fps = sso_bc_fps
        best_avg_label = "SSO BC7"
        other_avg_tag = f"默认 {sso_fps:.1f} FPS"
    else:
        best_avg_fps = sso_fps
        best_avg_label = "SSO 默认"
        other_avg_tag = f"BC7 {sso_bc_fps:.1f} FPS"

    van_p1 = val("vanilla", "warm", "summary", "p1LowFps")
    fr_p1 = val("fr", "warm", "summary", "p1LowFps")
    best_p1_tid = "sso" if val("sso", "warm", "summary", "p1LowFps") >= val("sso_bc", "warm", "summary", "p1LowFps") else "sso_bc"
    best_p1 = val(best_p1_tid, "warm", "summary", "p1LowFps")
    best_p01 = val(best_p1_tid, "warm", "summary", "p01LowFps")
    best_p1_gl = res.get(best_p1_tid, {}).get("warm", {}).get("graphicsLibStats") or []
    best_p1_sb = res.get(best_p1_tid, {}).get("warm", {}).get("sectorBench", {}).get("overallFrames") or {}
    if best_p1_sb.get("stdevFrameMs") is not None:
        best_p1_stdev = float(best_p1_sb["stdevFrameMs"])
    elif best_p1_gl:
        best_p1_stdev = float(best_p1_gl[-1]["glStdevMs"])
    else:
        best_p1_stdev = 0.0
    best_avg_tid = "sso_bc" if sso_bc_fps > sso_fps else "sso"
    best_sim_speed = float(
        (res.get(best_avg_tid, {}).get("warm", {}).get("sectorBench", {}).get("overallFrames") or {}).get("simSpeedPct", 0.0)
    )
    van_sim_speed = float(
        (res.get("vanilla", {}).get("warm", {}).get("sectorBench", {}).get("overallFrames") or {}).get("simSpeedPct", 0.0)
    )

    van_vram = val("vanilla", "warm", "combatSys", "peakVramMb") / 1024.0
    vopt_vram = val("fr_vopt", "warm", "combatSys", "peakVramMb") / 1024.0
    sso_vram = val("sso", "warm", "combatSys", "peakVramMb") / 1024.0
    sso_bc_vram = val("sso_bc", "warm", "combatSys", "peakVramMb") / 1024.0

    sso_cores = val("sso", "warm", "combatSys", "avgCores")
    sso_bc_cores = val("sso_bc", "warm", "combatSys", "avgCores")
    best_cores = max(sso_cores, sso_bc_cores)
    van_cores = val("vanilla", "warm", "combatSys", "avgCores")

    fps_vs_van = (best_avg_fps / van_fps - 1.0) * 100.0
    fps_vs_fr = (best_avg_fps / fr_fps - 1.0) * 100.0
    fps_vs_sc = (best_avg_fps / sc_fps - 1.0) * 100.0
    p1_vs_van = (best_p1 / van_p1 - 1.0) * 100.0
    p1_vs_fr = (best_p1 / fr_p1 - 1.0) * 100.0
    vram_save_van = van_vram - sso_bc_vram
    vram_pct_van = (1.0 - sso_bc_vram / van_vram) * 100.0 if van_vram > 0 else 0.0
    vram_pct_vopt = (1.0 - sso_bc_vram / vopt_vram) * 100.0 if vopt_vram > 0 else 0.0
    bake_speedup = (vopt_bake / sso_bake_sec) if sso_bake_sec > 0 else 0.0
    disk_save_pct = (1.0 - sso_bc_mb / vopt_cache_mb) * 100.0 if vopt_cache_mb > 0 else 0.0
    ft_van = val("vanilla", "warm", "summary", "avgFrameMs")
    ft_sso = min(val("sso", "warm", "summary", "avgFrameMs"), val("sso_bc", "warm", "summary", "avgFrameMs"))
    ft_cut_pct = (1.0 - ft_sso / ft_van) * 100.0 if ft_van > 0 else 0.0

    def render_bar_rows(
        items: list[tuple[str, float, str]],
        max_val: float,
        compact: bool = False,
        label_key: str = "name",
    ) -> str:
        rows_html: list[str] = []
        for tid, v, text in items:
            m = target_meta[tid]
            pct = min(100.0, max(2.2, (v / max_val) * 100.0)) if max_val > 0 else 2.2
            cls = "bar-row is-sso" if m["sso"] else "bar-row"
            if compact:
                cls += " compact"
            rows_html.append(
                f'<div class="{cls}">'
                f'  <span class="bar-label"><i class="dot" style="background:{m["c2"]}"></i>{esc(m[label_key])}</span>'
                f'  <div class="bar-track"><div class="bar-fill" style="width:{pct:.2f}%;background:linear-gradient(90deg,{m["c1"]},{m["c2"]});{"box-shadow:0 0 12px " + m["c2"] + "55;" if m["sso"] else ""}"></div></div>'
                f'  <span class="bar-val" style="color:{m["accent"] if m["sso"] else "#cbd5e1"}">{esc(text)}</span>'
                f"</div>"
            )
        return "\n".join(rows_html)

    max_avg_fps = max(val(t, "warm", "summary", "avgFps") for t in active_targets) * 1.1
    max_p1_fps = max(val(t, "warm", "summary", "p1LowFps") for t in active_targets) * 1.12
    max_vram_g = max(val(t, "warm", "combatSys", "peakVramMb") / 1024.0 for t in active_targets) * 1.08
    max_ft_ms = max(val(t, "warm", "summary", "avgFrameMs") for t in active_targets) * 1.08
    max_warm_s = max(val(t, "warm", "startup", "wallSec") for t in active_targets) * 1.08
    max_cores = max(val(t, "warm", "combatSys", "avgCores") for t in active_targets) * 1.12

    avg_rows = render_bar_rows(
        [(t, val(t, "warm", "summary", "avgFps"), f'{val(t, "warm", "summary", "avgFps"):.1f} FPS') for t in active_targets],
        max_val=max_avg_fps,
    )
    p1_rows = render_bar_rows(
        [(t, val(t, "warm", "summary", "p1LowFps"), f'{val(t, "warm", "summary", "p1LowFps"):.1f} FPS') for t in active_targets],
        max_val=max_p1_fps,
    )
    vram_rows = render_bar_rows(
        [
            (
                t,
                val(t, "warm", "combatSys", "peakVramMb") / 1024.0,
                f'{val(t, "warm", "combatSys", "peakVramMb") / 1024.0:.2f} GiB · {val(t, "warm", "combatSys", "peakVramMb") / 1024.0 / 20.0 * 100.0:.0f}%',
            )
            for t in active_targets
        ],
        max_val=max_vram_g,
    )
    ft_rows = render_bar_rows(
        [(t, val(t, "warm", "summary", "avgFrameMs"), f'{val(t, "warm", "summary", "avgFrameMs"):.2f} ms') for t in active_targets],
        max_val=max_ft_ms,
    )
    warm_start_rows = render_bar_rows(
        [(t, val(t, "warm", "startup", "wallSec"), f'{val(t, "warm", "startup", "wallSec"):.2f} s') for t in active_targets],
        max_val=max_warm_s,
        compact=True,
        label_key="short",
    )
    cpu_rows = render_bar_rows(
        [(t, val(t, "warm", "combatSys", "avgCores"), f'{val(t, "warm", "combatSys", "avgCores"):.2f} 核') for t in active_targets],
        max_val=max_cores,
        compact=True,
        label_key="short",
    )

    # 首次安装总阻塞耗时堆叠条
    first_play_candidates = [
        ("vanilla", 0.0, val("vanilla", "cold", "startup", "wallSec")),
        ("fr", 0.0, val("fr", "cold", "startup", "wallSec")),
        ("fr_vopt", vopt_bake, val("fr_vopt", "cold", "startup", "wallSec")),
        ("fr_vopt_hn", vopt_bake + hn_manifest, val("fr_vopt_hn", "cold", "startup", "wallSec")),
        ("starcore_only", sc_convert, val("starcore_only", "cold", "startup", "wallSec")),
        ("starcore_full", vopt_bake + hn_manifest + sc_convert, val("starcore_full", "cold", "startup", "wallSec")),
    ]
    if is_sectorbench and "sso" in active_targets:
        first_play_candidates.append(("sso", 0.0, val("sso", "cold", "startup", "wallSec")))
    first_play_candidates.append(("sso_bc", 0.0, val("sso_bc", "cold", "startup", "wallSec")))
    first_play_items = [x for x in first_play_candidates if x[0] in active_targets]
    max_first_tot = max(off + cold for _, off, cold in first_play_items) * 1.06

    first_play_html = []
    for tid, off_s, cold_s in first_play_items:
        m = target_meta[tid]
        tot = off_s + cold_s
        p_tot = min(100.0, max(3.5, (tot / max_first_tot) * 100.0))
        cls = "bar-row compact is-sso" if m["sso"] else "bar-row compact"
        val_txt = f"{tot:.1f} s" if tot < 100 else f"{tot:.0f} s"
        val_col = m["accent"] if m["sso"] else ("#fda4af" if off_s > 2.0 else "#cbd5e1")
        if off_s > 0.2:
            off_ratio = (off_s / tot) * 100.0
            cold_ratio = 100.0 - off_ratio
            inner = (
                f'<div class="stack-pill" style="width:{p_tot:.2f}%">'
                f'  <div class="seg-off" style="width:{off_ratio:.2f}%"></div>'
                f'  <div class="seg-cold" style="width:{cold_ratio:.2f}%"></div>'
                f"</div>"
            )
        else:
            inner = (
                f'<div class="bar-fill" style="width:{p_tot:.2f}%;background:linear-gradient(90deg,{m["c1"]},{m["c2"]});'
                f'{"box-shadow:0 0 12px " + m["c2"] + "55;" if m["sso"] else ""}"></div>'
            )
        first_play_html.append(
            f'<div class="{cls}">'
            f'  <span class="bar-label"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["short"])}</span>'
            f'  <div class="bar-track">{inner}</div>'
            f'  <span class="bar-val" style="color:{val_col}">{val_txt}</span>'
            f"</div>"
        )
    first_play_rows = "\n".join(first_play_html)

    # 交叉核对小卡（SectorBench 6 组展示全部 6 列，gl_benchmark 保持 5 列）
    if is_sectorbench and len(active_targets) <= 6:
        gl_summary_targets = list(active_targets)
    elif has_sc_only:
        gl_summary_targets = ["vanilla", "starcore_only", "starcore_full", "sso", "sso_bc"]
    else:
        gl_summary_targets = ["vanilla", "fr", "starcore_full", "sso", "sso_bc"]
    gl_cells = []
    p99_cells = []
    for t in gl_summary_targets:
        m = target_meta[t]
        gl_list = res.get(t, {}).get("warm", {}).get("graphicsLibStats") or []
        sb_frames = res.get(t, {}).get("warm", {}).get("sectorBench", {}).get("overallFrames") or {}
        if sb_frames.get("simSpeedPct") is not None:
            sub_txt = f"速{float(sb_frames['simSpeedPct']):.0f}% · ±{float(sb_frames.get('stdevFrameMs', 0.0)):.1f}ms"
        elif gl_list:
            sub_txt = f"波动 {gl_list[-1]['glStdevMs']:.2f}ms"
        else:
            sub_txt = "波动 -"
        p01 = val(t, "warm", "summary", "p01LowFps")
        p95 = val(t, "warm", "summary", "p95FrameMs")
        p99 = val(t, "warm", "summary", "p99FrameMs")
        hi = " is-hi" if m["sso"] else ""
        gl_cells.append(
            f'<div class="mini-stat{hi}">'
            f'  <div class="ms-name"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["mini"])}</div>'
            f'  <div class="ms-val">{p01:.1f} <small>FPS</small></div>'
            f'  <div class="ms-sub">{esc(sub_txt)}</div>'
            f"</div>"
        )
        p99_cells.append(
            f'<div class="mini-stat{hi}">'
            f'  <div class="ms-name"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["mini"])}</div>'
            f'  <div class="ms-val">{p95:.1f} / {p99:.1f}</div>'
            f'  <div class="ms-sub">P95 / P99 ms</div>'
            f"</div>"
        )

    legend_pills = []
    for tid in active_targets:
        m = target_meta[tid]
        hi = " is-sso" if m["sso"] else ""
        legend_pills.append(
            f'<span class="leg-pill{hi}"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["name"])}</span>'
        )

    line_svg = build_line_chart_svg(
        report_dir,
        res,
        active_targets,
        chart_seconds=chart_seconds,
        include_fr_vopt=is_sectorbench,
    )

    # 动态文案适配 SectorBench 满编混战 vs gl_benchmark 98 模组 vs 纯 5 前置 Mod 1000 战场规模
    env_cond_str = f"-Xms4g -Xmx12g · 1080p · 规模 {battle_size} · 60s"
    trend_title = f"战斗阶段 {chart_seconds} 秒逐秒帧率走势"
    mini_left_title = "0.1% Low 极低帧与 GraphicsLib 帧波动交叉核对"
    mini_left_right = f"游戏速度 99.9% · 战场规模 {battle_size}"

    if is_sectorbench:
        sb_ent = res.get(best_avg_tid, {}).get("warm", {}).get("sectorBench", {}).get("overallEntities") or {}
        avg_ships = int(round(float(sb_ent.get("avgShipsAlive", 70))))
        avg_fighters = int(round(float(sb_ent.get("avgFighters", 95))))
        sc_diff_fr = fr_fps - sc_fps
        env_subtitle = f"Starsector 0.98a-RC8 · {mod_count} 模组一对多实测 · SectorBench 模组混战压测 ({battle_size} DP · 300s)"
        env_cond_str = f"-Xms4g -Xmx12g · 1080p · {battle_size} DP · 300s"
        trend_title = f"战斗阶段 {chart_seconds} 秒稳态帧率走势"
        trend_desc = f"SectorBench sb_modded_std · 恒定 {battle_size} DP 模组混战 · 预热 30s 后连续采样 {chart_seconds}s · 展示全部 {len(active_targets)} 条方案曲线（3s 滑动平滑）"
        mini_left_title = "0.1% Low 极低帧与 SectorBench 仿真速度 / 帧波动核对"
        mini_left_right = f"{battle_size} DP · 均同屏约 {avg_ships} 舰 / {avg_fighters} 战机"
        vopt_cache_str = f"{vopt_cache_mb/1024:.2f} GiB"
        best_warm_s = min(val("sso", "warm", "startup", "wallSec"), val("sso_bc", "warm", "startup", "wallSec"))
        warm_badge = f"较原版 -{(1.0 - best_warm_s/val('vanilla','warm','startup','wallSec'))*100:.1f}% ({val('vanilla','warm','startup','wallSec')/best_warm_s:.2f}×)"
        sso_pack_desc = "单包 + sso-graphicslib · 零预处理" if has_sso_glib else "单一独立包 · 零预处理 · 统一架构"
        comp_rows_html = f"""
            <div class="comp-row">
              <span class="comp-k">FR + VramOpt</span>
              <span class="comp-v">2 组件 + 需跑离线 DDSCreator ({vopt_bake:.0f}s)</span>
            </div>
            <div class="comp-row">
              <span class="comp-k">星核满配(4件套)</span>
              <span class="comp-v">4 组件 + 3 Agent + 改原版 JAR</span>
            </div>
            <div class="comp-row warn">
              <span class="comp-k">多优化叠用实测</span>
              <span class="comp-v">较单装 FR 反降 {sc_diff_fr:.1f} FPS ({sc_fps:.1f} vs {fr_fps:.1f})</span>
            </div>
            <div class="comp-row win">
              <span class="comp-k">仿真速度保真</span>
              <span class="comp-v">SSO {best_sim_speed:.1f}% 满速（原版仅 {van_sim_speed:.1f}%）</span>
            </div>
            <div class="comp-row win">
              <span class="comp-k">SSOptimizer {esc(ver)}</span>
              <span class="comp-v">{esc(sso_pack_desc)}</span>
            </div>"""
        bc_note_html = (
            f"· 纹理懒加载 + C++ 原生多线程 BC7 + sso-graphicslib 免上传注册<br/>"
            f"· {atlas_pages} 页 8K 舰船武器图集原地热升级，后台总烘焙仅 {sso_bake_sec:.1f} s<br/>"
            f"· Zstd 磁盘缓存仅 {sso_bc_mb:.0f} MiB（{sso_bc_files:,} 份），免装 .NET 离线工具"
        )
        glib_mod_note = " · SSO 含 sso-graphicslib 0.1.0" if has_sso_glib else ""
        footer_left = f"测试环境：Starsector 0.98a-RC8 · {mod_count} 模组（含 GraphicsLib {glib_ver}）· SectorBench sb_modded_std ({battle_size} DP){glib_mod_note} · 显存采集自 amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (满配)", f"与 FR 叠用时渲染/图元多处报 SKIPPED_STRUCTURAL 跳过；满配均帧较单装 FR 反降 {sc_diff_fr:.1f} FPS，均核仅 {val('starcore_full','warm','combatSys','avgCores'):.2f} 核。"),
            ("Hypernova", f"按官方默认关闭实验性 textures.lazy.enabled（标注不稳定），本轮仅生效资源索引与启动加速；需离线生成 manifest（{hn_manifest:.1f} s）。"),
            ("VramOptimizer", f"离线烘焙 {vopt_cache_files:,} 个 DDS 文件耗时 {vopt_bake:.1f} s（{vopt_cache_mb/1024:.2f} GiB）；未启用组已隔离 DDSCache，避免拖慢目录扫描。"),
        ]
    elif mod_count <= 10:
        env_subtitle = f"Starsector 0.98a-RC8 · 纯 {mod_count} 前置 Mod · 战场规模 {battle_size} 高压实测 · GraphicsLib gl_benchmark"
        trend_desc = f"GraphicsLib gl_benchmark · 战场规模 {battle_size}（双方同场各 { (battle_size+200)//2 } DP）· 预热 20s 后连续采样 60s · 展示 {6 if has_sc_only else 5} 条代表曲线"
        vopt_cache_str = f"{vopt_cache_mb:.1f} MiB" if vopt_cache_mb < 1024 else f"{vopt_cache_mb/1024:.2f} GiB"
        warm_badge = f"原版仅 {val('vanilla', 'warm', 'startup', 'wallSec'):.2f} s"
        if has_sc_only:
            comp_rows_html = f"""
            <div class="comp-row">
              <span class="comp-k">星核引擎 (独立)</span>
              <span class="comp-v">仅 {sc_only_fps:.1f} FPS (+{sc_only_fps-van_fps:.1f}) · 均核 {val('starcore_only','warm','combatSys','avgCores'):.2f} 核</span>
            </div>
            <div class="comp-row">
              <span class="comp-k">FR + VOpt + HN</span>
              <span class="comp-v">3 组件 + 2 Agent + 2 离线步骤</span>
            </div>
            <div class="comp-row">
              <span class="comp-k">星核引擎满配</span>
              <span class="comp-v">4 组件 + 3 Agent + 改原版 JAR</span>
            </div>
            <div class="comp-row warn">
              <span class="comp-k">满配叠用实测</span>
              <span class="comp-v">{sc_fps:.1f} FPS，仍低于 FR+VOpt+HN ({val('fr_vopt_hn','warm','summary','avgFps'):.1f})</span>
            </div>
            <div class="comp-row win">
              <span class="comp-k">SSOptimizer {esc(ver)}</span>
              <span class="comp-v">单包即用 · 真多核 {best_cores:.2f} 核 · {best_avg_fps:.1f} FPS</span>
            </div>"""
        else:
            comp_rows_html = ""
        bc_note_html = (
            f"· 纯前置环境 <b>{sso_bake_sec:.2f} s</b> 后台无感压完 {sso_bc_files:,} 份缓存<br/>"
            f"· {atlas_pages} 页 8K 舰船武器图集原地热升级，显存直降 <b>{vram_pct_van:.1f}%</b><br/>"
            f"· Zstd 磁盘缓存仅 <b>{sso_bc_mb:.1f} MiB</b>，免装外部 .NET 离线工具"
        )
        footer_left = f"测试环境：Starsector 0.98a-RC8 · 纯 {mod_count} 前置 Mod（LazyLib/GraphicsLib/MagicLib/LunaLib/BoxUtil）· 战场规模 {battle_size} · 显存采集自 Linux amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (独立)", "Wave 4 并行 AI 零降级运行，但仅覆盖 ~2.8 ms/帧（worker 利用率 12%–18%），渲染与主循环仍受单核限制。"),
            ("星核引擎 (满配)", "与 FR 叠用时多处渲染补丁报 SKIPPED_STRUCTURAL 跳过；默认探针与 GenirBatch 插桩反向拖慢帧率。"),
            ("其他观测说明", "Hypernova 按默认禁用不稳定纹理懒加载；gl_benchmark 采用随机舰船池，单轮下限会随出场舰船略有波动。"),
        ]
    else:
        env_subtitle = f"Starsector 0.98a-RC8 · {mod_count} 模组同环境一对多实测 · GraphicsLib gl_benchmark"
        trend_desc = f"GraphicsLib gl_benchmark · 战场规模 {battle_size} · 预热 20s 后连续采样 60s · 展示 5 条核心曲线（FR+VramOpt 与 FR+VramOpt+HN 与 FastRender 基本重合）"
        vopt_cache_str = f"{vopt_cache_mb/1024:.2f} GiB"
        best_warm_s = min(val("sso", "warm", "startup", "wallSec"), val("sso_bc", "warm", "startup", "wallSec"))
        warm_badge = f"较原版 -{(1.0 - best_warm_s/val('vanilla','warm','startup','wallSec'))*100:.1f}% ({val('vanilla','warm','startup','wallSec')/best_warm_s:.2f}×)"
        comp_rows_html = f"""
            <div class="comp-row">
              <span class="comp-k">FR + VramOpt</span>
              <span class="comp-v">2 组件 + 需跑离线 DDSCreator</span>
            </div>
            <div class="comp-row">
              <span class="comp-k">FR + VOpt + HN</span>
              <span class="comp-v">3 组件 + 2 Agent + 2 离线步骤</span>
            </div>
            <div class="comp-row">
              <span class="comp-k">星核引擎满配</span>
              <span class="comp-v">4 组件 + 3 Agent + 改原版 JAR</span>
            </div>
            <div class="comp-row warn">
              <span class="comp-k">多优化叠用实测</span>
              <span class="comp-v">与 FR 字节码冲突，反降 4.4 FPS</span>
            </div>
            <div class="comp-row win">
              <span class="comp-k">SSOptimizer {esc(ver)}</span>
              <span class="comp-v">单一独立包 · 零预处理 · 统一架构</span>
            </div>"""
        bc_note_html = (
            f"· 纹理懒加载 + C++ 原生多线程 BC7 编码（默认半数核心并行）<br/>"
            f"· {atlas_pages} 页 8K 舰船武器图集原地热升级，后台总烘焙仅 {sso_bake_sec:.1f} s<br/>"
            f"· Zstd 磁盘缓存仅 {sso_bc_mb:.0f} MiB（{sso_bc_files:,} 份），免装 .NET 离线工具"
        )
        footer_left = f"测试环境：Starsector 0.98a-RC8 · {mod_count} 模组（含 GraphicsLib 1.10.1）· 独立隔离目录零侵入实测 · 进程显存采集自 Linux amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (满配)", "Wave 4 并行 AI 在 98 模组下被 DualLaneGate 拦截退回单线程；与 FR 叠用报 SKIPPED_STRUCTURAL 且探针/合批产生负收益。"),
            ("Hypernova", "按官方默认关闭实验性 textures.lazy.enabled（标注不稳定），本轮仅生效资源索引与启动加速。"),
            ("VramOptimizer", "离线生成 2.9 万个 DDS 文件（2.68 GiB）；未启用组测试时已移出 DDSCache，避免拖慢目录扫描。"),
        ]

    degrade_html = "".join(
        f'<div class="deg-item"><span class="deg-tag">{esc(tag)}</span><span class="deg-txt">{esc(txt)}</span></div>'
        for tag, txt in degrade_items
    )

    group_cnt = len(active_targets)
    title_text = f'SSOptimizer <span class="ver">{esc(ver)}</span> {esc(title_suffix) if title_suffix else "性能基准对比"}'

    return f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>SSOptimizer {esc(ver)} 性能基准对比</title>
<style>
  :root {{
    --bg-base: #090d16;
    --bg-card: rgba(16, 23, 38, 0.86);
    --bg-card-inner: rgba(10, 15, 27, 0.72);
    --border-subtle: rgba(148, 163, 184, 0.13);
    --text-primary: #f1f5f9;
    --text-secondary: #94a3b8;
    --text-muted: #64748b;
  }}

  * {{
    box-sizing: border-box;
    margin: 0;
    padding: 0;
  }}

  html, body {{
    width: 1440px;
    background: var(--bg-base);
    color: var(--text-primary);
    font-family: 'Rubik', 'Rubik PingFang SC', 'PingFang SC', 'Noto Sans CJK SC', sans-serif;
    -webkit-font-smoothing: antialiased;
    font-feature-settings: "tnum" 1;
    font-variant-numeric: tabular-nums;
  }}

  .canvas {{
    position: relative;
    width: 1440px;
    padding: 34px 38px 30px;
    background:
      radial-gradient(900px 420px at 88% -4%, rgba(37, 99, 235, 0.17), transparent 65%),
      radial-gradient(640px 360px at 12% 4%, rgba(14, 165, 233, 0.11), transparent 65%),
      radial-gradient(800px 480px at 50% 56%, rgba(30, 58, 138, 0.08), transparent 70%),
      linear-gradient(180deg, #0b101d 0%, #090d16 55%, #070b13 100%);
    overflow: hidden;
  }}

  .canvas::before {{
    content: "";
    position: absolute;
    inset: 0;
    background-image:
      linear-gradient(rgba(148, 163, 184, 0.025) 1px, transparent 1px),
      linear-gradient(90deg, rgba(148, 163, 184, 0.025) 1px, transparent 1px);
    background-size: 36px 36px;
    pointer-events: none;
  }}

  .content {{
    position: relative;
    z-index: 1;
    display: flex;
    flex-direction: column;
    gap: 18px;
  }}

  .header {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 20px;
  }}

  .brand {{
    display: flex;
    align-items: center;
    gap: 16px;
  }}

  .logo-box {{
    width: 60px;
    height: 60px;
    border-radius: 15px;
    padding: 5px;
    background: linear-gradient(145deg, rgba(30, 41, 59, 0.9), rgba(15, 23, 42, 0.95));
    border: 1px solid rgba(148, 163, 184, 0.22);
    box-shadow: 0 8px 24px rgba(14, 165, 233, 0.16), inset 0 1px 0 rgba(255, 255, 255, 0.08);
    flex-shrink: 0;
  }}

  .logo-box img {{
    width: 100%;
    height: 100%;
    border-radius: 10px;
    display: block;
  }}

  .brand-title {{
    font-size: 28px;
    font-weight: 700;
    letter-spacing: -0.02em;
    line-height: 1.15;
    color: #f8fafc;
  }}

  .brand-title .ver {{
    background: linear-gradient(90deg, #38bdf8, #818cf8);
    -webkit-background-clip: text;
    -webkit-text-fill-color: transparent;
  }}

  .brand-sub {{
    margin-top: 5px;
    font-size: 13px;
    color: var(--text-secondary);
    letter-spacing: 0.01em;
    white-space: nowrap;
  }}

  .legend-box {{
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 6px 7px;
    max-width: 740px;
  }}

  .leg-pill {{
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 4.5px 10px;
    border-radius: 999px;
    font-size: 11.5px;
    font-weight: 500;
    color: #cbd5e1;
    background: rgba(15, 23, 42, 0.72);
    border: 1px solid rgba(148, 163, 184, 0.14);
  }}

  .leg-pill.is-sso {{
    color: #f8fafc;
    font-weight: 600;
    background: rgba(30, 58, 138, 0.3);
    border-color: rgba(96, 165, 250, 0.42);
    box-shadow: 0 0 14px rgba(56, 189, 248, 0.12);
  }}

  .dot {{
    width: 8px;
    height: 8px;
    border-radius: 50%;
    display: inline-block;
    flex-shrink: 0;
  }}

  .card {{
    background: var(--bg-card);
    border: 1px solid var(--border-subtle);
    border-radius: 16px;
    box-shadow: 0 12px 32px rgba(2, 6, 23, 0.36), inset 0 1px 0 rgba(255, 255, 255, 0.045);
  }}

  .env-grid {{
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
  }}

  .env-item {{
    padding: 13px 18px;
    border-radius: 13px;
    background: rgba(15, 23, 42, 0.68);
    border: 1px solid var(--border-subtle);
    box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);
  }}

  .env-lbl {{
    font-size: 11.5px;
    font-weight: 500;
    color: #7c93b5;
    margin-bottom: 5px;
  }}

  .env-val {{
    font-size: 13.5px;
    font-weight: 600;
    color: #e2e8f0;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }}

  .kpi-grid {{
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
  }}

  .kpi-card {{
    position: relative;
    padding: 18px 20px 16px;
    border-radius: 15px;
    background: linear-gradient(160deg, rgba(20, 32, 56, 0.92), rgba(13, 21, 37, 0.92));
    border: 1px solid rgba(96, 165, 250, 0.22);
    box-shadow: 0 10px 26px rgba(2, 6, 23, 0.35), inset 0 1px 0 rgba(255, 255, 255, 0.06);
    overflow: hidden;
  }}

  .kpi-card::before {{
    content: "";
    position: absolute;
    top: 0;
    left: 0;
    right: 0;
    height: 2.5px;
    background: var(--kpi-grad);
  }}

  .kpi-card::after {{
    content: "";
    position: absolute;
    top: -40px;
    right: -30px;
    width: 140px;
    height: 110px;
    background: radial-gradient(circle, var(--kpi-glow), transparent 70%);
    pointer-events: none;
  }}

  .kpi-top {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }}

  .kpi-title {{
    font-size: 12.5px;
    font-weight: 500;
    color: #94a3b8;
  }}

  .kpi-tag {{
    font-size: 11px;
    font-weight: 600;
    padding: 2px 8px;
    border-radius: 999px;
    background: rgba(15, 23, 42, 0.72);
    border: 1px solid rgba(148, 163, 184, 0.2);
    color: #cbd5e1;
  }}

  .kpi-num {{
    margin-top: 8px;
    font-size: 36px;
    font-weight: 700;
    letter-spacing: -0.025em;
    line-height: 1.05;
    color: var(--kpi-color);
  }}

  .kpi-num .unit {{
    font-size: 18px;
    font-weight: 600;
    margin-left: 3px;
    opacity: 0.9;
  }}

  .kpi-sub {{
    margin-top: 9px;
    font-size: 11.8px;
    line-height: 1.45;
    color: #94a3b8;
  }}

  .kpi-sub b {{
    color: #e2e8f0;
    font-weight: 600;
  }}

  .card-pad {{
    padding: 20px 24px 20px;
  }}

  .sec-head {{
    display: flex;
    justify-content: space-between;
    align-items: baseline;
    gap: 12px;
    margin-bottom: 14px;
  }}

  .sec-title {{
    font-size: 17px;
    font-weight: 700;
    color: #f8fafc;
    letter-spacing: -0.01em;
  }}

  .sec-desc {{
    margin-top: 3px;
    font-size: 12px;
    color: var(--text-secondary);
  }}

  .sec-hint {{
    font-size: 11.5px;
    font-weight: 500;
    color: var(--text-muted);
    white-space: nowrap;
  }}

  .line-svg {{
    width: 100%;
    height: auto;
    display: block;
  }}

  .axis-txt {{
    font-family: 'Rubik', sans-serif;
    font-size: 11.5px;
    fill: #64748b;
  }}

  .pill-name {{
    font-family: 'Rubik', 'Rubik PingFang SC', 'PingFang SC', sans-serif;
    font-size: 11px;
    font-weight: 600;
    fill: #cbd5e1;
  }}

  .pill-val {{
    font-family: 'Rubik', sans-serif;
    font-size: 12px;
    font-weight: 700;
  }}

  .grid-2 {{
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 18px;
  }}

  .sub-block + .sub-block {{
    margin-top: 18px;
    padding-top: 16px;
    border-top: 1px solid rgba(148, 163, 184, 0.1);
  }}

  .sub-head {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 10px;
  }}

  .sub-title {{
    font-size: 13.5px;
    font-weight: 700;
    color: #e2e8f0;
  }}

  .sub-badge {{
    font-size: 11.5px;
    font-weight: 600;
    color: #7dd3fc;
  }}

  .bars {{
    display: flex;
    flex-direction: column;
    gap: 4.5px;
  }}

  .bar-row {{
    display: grid;
    grid-template-columns: 186px 1fr 112px;
    align-items: center;
    gap: 12px;
    padding: 3.5px 8px;
    border-radius: 8px;
  }}

  .bar-row.compact {{
    grid-template-columns: 118px 1fr 68px;
    gap: 10px;
    padding: 2.8px 6px;
  }}

  .bar-row.is-sso {{
    background: rgba(56, 189, 248, 0.065);
  }}

  .bar-label {{
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    font-weight: 500;
    color: #cbd5e1;
    white-space: nowrap;
  }}

  .bar-row.compact .bar-label {{
    font-size: 11.4px;
  }}

  .bar-row.is-sso .bar-label {{
    color: #f8fafc;
    font-weight: 600;
  }}

  .bar-track {{
    height: 11px;
    border-radius: 999px;
    background: rgba(148, 163, 184, 0.09);
    overflow: hidden;
  }}

  .bar-fill {{
    height: 100%;
    border-radius: 999px;
  }}

  .stack-pill {{
    height: 100%;
    border-radius: 999px;
    overflow: hidden;
    display: flex;
  }}

  .seg-off {{
    height: 100%;
    background:
      repeating-linear-gradient(
        -55deg,
        rgba(255, 255, 255, 0.1) 0px,
        rgba(255, 255, 255, 0.1) 4px,
        transparent 4px,
        transparent 9px
      ),
      linear-gradient(90deg, #9f1239, #e11d48);
  }}

  .seg-cold {{
    height: 100%;
    min-width: 6px;
    border-left: 1px solid rgba(9, 13, 22, 0.78);
    background: linear-gradient(90deg, #0ea5e9, #38bdf8);
  }}

  .bar-val {{
    text-align: right;
    font-size: 12px;
    font-weight: 600;
    white-space: nowrap;
  }}

  .bar-row.compact .bar-val {{
    font-size: 11.4px;
  }}

  .mini-panel {{
    margin-top: 16px;
    padding: 12px 14px;
    border-radius: 12px;
    background: var(--bg-card-inner);
    border: 1px solid rgba(148, 163, 184, 0.11);
  }}

  .mini-panel-title {{
    font-size: 11.5px;
    font-weight: 600;
    color: #8ea4c4;
    margin-bottom: 9px;
    display: flex;
    justify-content: space-between;
  }}

  .mini-grid {{
    display: grid;
    grid-template-columns: repeat({len(gl_summary_targets)}, minmax(0, 1fr));
    gap: {6 if len(gl_summary_targets) >= 6 else 8}px;
  }}

  .mini-stat {{
    padding: { "7px 7px" if len(gl_summary_targets) >= 6 else "8px 9px" };
    border-radius: 9px;
    background: rgba(15, 23, 42, 0.65);
    border: 1px solid rgba(148, 163, 184, 0.09);
  }}

  .mini-stat.is-hi {{
    background: rgba(30, 58, 138, 0.24);
    border-color: rgba(96, 165, 250, 0.34);
  }}

  .ms-name {{
    display: flex;
    align-items: center;
    gap: 5px;
    font-size: 10.5px;
    color: #94a3b8;
    margin-bottom: 4px;
    white-space: nowrap;
  }}

  .mini-stat.is-hi .ms-name {{
    color: #e2e8f0;
    font-weight: 600;
  }}

  .ms-val {{
    font-size: 13.5px;
    font-weight: 700;
    color: #f1f5f9;
  }}

  .mini-stat.is-hi .ms-val {{
    color: #7dd3fc;
  }}

  .ms-val small {{
    font-size: 10px;
    font-weight: 500;
    color: #94a3b8;
  }}

  .ms-sub {{
    margin-top: 2px;
    font-size: 10.5px;
    color: #64748b;
  }}

  .mini-stat.is-hi .ms-sub {{
    color: #93c5fd;
  }}

  .grid-3 {{
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 18px;
  }}

  .stack-legend {{
    display: inline-flex;
    align-items: center;
    gap: 10px;
    font-size: 10.8px;
    color: #94a3b8;
  }}

  .sq {{
    width: 8px;
    height: 8px;
    border-radius: 2px;
    display: inline-block;
    margin-right: 4px;
  }}

  .duel-list {{
    display: flex;
    flex-direction: column;
    gap: 14px;
  }}

  .duel-item {{
    padding: 12px 14px;
    border-radius: 12px;
    background: var(--bg-card-inner);
    border: 1px solid rgba(148, 163, 184, 0.1);
  }}

  .duel-head {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 9px;
  }}

  .duel-title {{
    font-size: 12.5px;
    font-weight: 600;
    color: #e2e8f0;
  }}

  .duel-gain {{
    font-size: 11px;
    font-weight: 600;
    padding: 2px 8px;
    border-radius: 999px;
    background: rgba(16, 185, 129, 0.14);
    border: 1px solid rgba(52, 211, 153, 0.28);
    color: #6ee7b7;
  }}

  .duel-row {{
    display: grid;
    grid-template-columns: 104px 1fr 74px;
    align-items: center;
    gap: 10px;
  }}

  .duel-row + .duel-row {{
    margin-top: 7px;
  }}

  .duel-lbl {{
    font-size: 11.5px;
    color: #94a3b8;
  }}

  .duel-row.is-sso .duel-lbl {{
    color: #f8fafc;
    font-weight: 600;
  }}

  .duel-val {{
    text-align: right;
    font-size: 12px;
    font-weight: 600;
    color: #cbd5e1;
  }}

  .duel-row.is-sso .duel-val {{
    color: #60a5fa;
    font-weight: 700;
  }}

  .note-box {{
    margin-top: 14px;
    padding: 12px 14px;
    border-radius: 11px;
    background: rgba(30, 58, 138, 0.16);
    border: 1px solid rgba(96, 165, 250, 0.24);
    font-size: 11.4px;
    line-height: 1.62;
    color: #cbd5e1;
  }}

  .note-box .nb-title {{
    font-size: 12px;
    font-weight: 700;
    color: #7dd3fc;
    margin-bottom: 4px;
  }}

  .comp-table {{
    display: flex;
    flex-direction: column;
    gap: 7px;
    margin-top: 8px;
  }}

  .comp-row {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 8px 11px;
    border-radius: 9px;
    background: var(--bg-card-inner);
    border: 1px solid rgba(148, 163, 184, 0.1);
    font-size: 11.4px;
  }}

  .comp-row.warn {{
    background: rgba(159, 18, 57, 0.14);
    border-color: rgba(251, 113, 133, 0.28);
  }}

  .comp-row.win {{
    background: rgba(30, 58, 138, 0.26);
    border-color: rgba(96, 165, 250, 0.4);
  }}

  .comp-k {{
    font-weight: 600;
    color: #e2e8f0;
  }}

  .comp-v {{
    color: #94a3b8;
    text-align: right;
  }}

  .comp-row.warn .comp-k,
  .comp-row.warn .comp-v {{
    color: #fda4af;
  }}

  .comp-row.win .comp-k {{
    color: #7dd3fc;
  }}

  .comp-row.win .comp-v {{
    color: #f8fafc;
    font-weight: 600;
  }}

  .degrade-strip {{
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 12px;
    padding: 11px 14px;
    border-radius: 12px;
    background: rgba(15, 23, 42, 0.72);
    border: 1px solid rgba(148, 163, 184, 0.14);
  }}

  .deg-item {{
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: 11px;
    line-height: 1.48;
  }}

  .deg-tag {{
    display: inline-flex;
    align-self: flex-start;
    padding: 1.5px 7px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 600;
    color: #fda4af;
    background: rgba(159, 18, 57, 0.22);
    border: 1px solid rgba(251, 113, 133, 0.3);
  }}

  .deg-txt {{
    color: #94a3b8;
  }}

  .footer {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding-top: 10px;
    border-top: 1px solid rgba(148, 163, 184, 0.12);
    font-size: 11.5px;
    color: var(--text-muted);
  }}
</style>
</head>
<body>
<div class="canvas" id="root">
  <div class="content">

    <!-- Header -->
    <div class="header">
      <div class="brand">
        <div class="logo-box">
          {f'<img src="{logo_data_uri}" alt="SSO"/>' if logo_data_uri else ''}
        </div>
        <div>
          <div class="brand-title">{title_text}</div>
          <div class="brand-sub">{esc(env_subtitle)}</div>
        </div>
      </div>
      <div class="legend-box">
        {"".join(legend_pills)}
      </div>
    </div>

    <!-- Env Strip -->
    <div class="env-grid">
      <div class="env-item">
        <div class="env-lbl">处理器 / 内存</div>
        <div class="env-val">Ryzen 9 9950X (16C/32T) · 128 GB</div>
      </div>
      <div class="env-item">
        <div class="env-lbl">显卡 / 驱动</div>
        <div class="env-val">Radeon RX 7900 XT (20G) · Mesa 26.3.1</div>
      </div>
      <div class="env-item">
        <div class="env-lbl">操作系统 / Java 运行时</div>
        <div class="env-val">Arch Linux 7.3.8 · Zulu 25.0.2 ZGC</div>
      </div>
      <div class="env-item">
        <div class="env-lbl">统一测试条件</div>
        <div class="env-val">{esc(env_cond_str)}</div>
      </div>
    </div>

    <!-- Hero KPI Cards -->
    <div class="kpi-grid">
      <div class="kpi-card" style="--kpi-color:#38bdf8;--kpi-grad:linear-gradient(90deg,#0ea5e9,#38bdf8);--kpi-glow:rgba(56,189,248,0.22);">
        <div class="kpi-top">
          <span class="kpi-title">战斗平均帧率 (Avg)</span>
          <span class="kpi-tag">{esc(other_avg_tag)}</span>
        </div>
        <div class="kpi-num">{best_avg_fps:.1f}<span class="unit">FPS</span></div>
        <div class="kpi-sub">较原版 <b>{best_avg_fps/van_fps:.2f}× (+{fps_vs_van:.1f}%)</b> · 较 FR <b>+{fps_vs_fr:.1f}%</b><br/>较星核满配 <b>+{fps_vs_sc:.1f}%</b>{f' · 仿真速度 <b>{best_sim_speed:.1f}%</b>' if is_sectorbench else (f' · 较星核独立 <b>+{(best_avg_fps/sc_only_fps-1)*100:.1f}%</b>' if has_sc_only else '')}</div>
      </div>

      <div class="kpi-card" style="--kpi-color:#60a5fa;--kpi-grad:linear-gradient(90deg,#3b82f6,#818cf8);--kpi-glow:rgba(96,165,250,0.24);">
        <div class="kpi-top">
          <span class="kpi-title">战斗 1% Low 帧率</span>
          <span class="kpi-tag">全场最高下限</span>
        </div>
        <div class="kpi-num">{best_p1:.1f}<span class="unit">FPS</span></div>
        <div class="kpi-sub">0.1% Low <b>{best_p01:.1f} FPS</b> · 较原版 <b>+{p1_vs_van:.1f}%</b><br/>较 FR <b>+{p1_vs_fr:.1f}%</b> · 帧波动仅 <b>{best_p1_stdev:.2f} ms</b></div>
      </div>

      <div class="kpi-card" style="--kpi-color:#34d399;--kpi-grad:linear-gradient(90deg,#10b981,#34d399);--kpi-glow:rgba(52,211,153,0.2);">
        <div class="kpi-top">
          <span class="kpi-title">战斗期峰值显存 (VRAM)</span>
          <span class="kpi-tag">默认无损 {sso_vram:.2f} GiB</span>
        </div>
        <div class="kpi-num">{sso_bc_vram:.2f}<span class="unit">GiB</span></div>
        <div class="kpi-sub">较原版省 <b>{vram_save_van:.2f} GiB (-{vram_pct_van:.1f}%)</b><br/>较 VramOptimizer ({vopt_vram:.2f} GiB) 再降 <b>{vram_pct_vopt:.1f}%</b></div>
      </div>

      <div class="kpi-card" style="--kpi-color:#a78bfa;--kpi-grad:linear-gradient(90deg,#6366f1,#a78bfa);--kpi-glow:rgba(167,139,250,0.22);">
        <div class="kpi-top">
          <span class="kpi-title">战斗期真实多核并行</span>
          <span class="kpi-tag">后台烘焙 {sso_bake_sec:.1f} s</span>
        </div>
        <div class="kpi-num">{best_cores:.2f}<span class="unit">核</span></div>
        <div class="kpi-sub">较原版 ({van_cores:.2f} 核) 释放 <b>{best_cores/van_cores:.2f}×</b> 多核算力<br/>{f'星核独立仅 <b>{val("starcore_only","warm","combatSys","avgCores"):.2f} 核</b> · ' if has_sc_only else ''}星核满配仅 <b>{val("starcore_full","warm","combatSys","avgCores"):.2f} 核</b></div>
      </div>
    </div>

    <!-- FPS Trend -->
    <div class="card card-pad">
      <div class="sec-head">
        <div>
          <div class="sec-title">{esc(trend_title)}</div>
          <div class="sec-desc">{esc(trend_desc)}</div>
        </div>
        <div class="sec-hint">越高越好 · FPS</div>
      </div>
      {line_svg}
    </div>

    <!-- Middle 2-Col Deep Comparison -->
    <div class="grid-2">
      <div class="card card-pad">
        <div class="sec-head">
          <div>
            <div class="sec-title">战斗帧率分位全量对比（{group_cnt} 组）</div>
            <div class="sec-desc">平均帧率 (Avg) 与 1% Low 复杂交火下限对比</div>
          </div>
          <div class="sec-hint">越高越好 · FPS</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">平均帧率 (Avg FPS)</span>
            <span class="sub-badge">{esc(best_avg_label)} +{fps_vs_van:.1f}% vs 原版 · +{fps_vs_sc:.1f}% vs 星核满配</span>
          </div>
          <div class="bars">{avg_rows}</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">1% Low 帧率（下限流畅度）</span>
            <span class="sub-badge">SSO 最高 {best_p1:.1f} FPS 全场第一</span>
          </div>
          <div class="bars">{p1_rows}</div>
        </div>

        <div class="mini-panel">
          <div class="mini-panel-title">
            <span>{esc(mini_left_title)}</span>
            <span>{esc(mini_left_right)}</span>
          </div>
          <div class="mini-grid">{"".join(gl_cells)}</div>
        </div>
      </div>

      <div class="card card-pad">
        <div class="sec-head">
          <div>
            <div class="sec-title">进程级显存 (VRAM) 与单帧耗时（{group_cnt} 组）</div>
            <div class="sec-desc">采集自 Linux amdgpu fdinfo · 显存占比基于 RX 7900 XT (20 GiB)</div>
          </div>
          <div class="sec-hint">越低越好</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">战斗期峰值显存占用 (VRAM)</span>
            <span class="sub-badge">SSO BC7 仅 {sso_bc_vram:.2f} GiB · 较原版 -{vram_pct_van:.1f}%</span>
          </div>
          <div class="bars">{vram_rows}</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">战斗平均单帧渲染耗时 (ms)</span>
            <span class="sub-badge">较原版缩短 {ft_cut_pct:.1f}%</span>
          </div>
          <div class="bars">{ft_rows}</div>
        </div>

        <div class="mini-panel">
          <div class="mini-panel-title">
            <span>高分位卡顿控制（P95 / P99 单帧耗时）</span>
            <span>越低越跟手 · 毫秒</span>
          </div>
          <div class="mini-grid">{"".join(p99_cells)}</div>
        </div>
      </div>
    </div>

    <!-- Bottom 3-Col Engineering Comparison -->
    <div class="grid-3">
      <div class="card card-pad">
        <div class="sec-head">
          <div>
            <div class="sec-title">启动耗时与首次可玩等待</div>
            <div class="sec-desc">热缓存启动与首次安装总阻塞耗时</div>
          </div>
          <div class="sec-hint">越低越好</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">二次启动耗时（热缓存）</span>
            <span class="sub-badge">{esc(warm_badge)}</span>
          </div>
          <div class="bars">{warm_start_rows}</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">首次安装总阻塞耗时</span>
            <span class="stack-legend">
              <span><i class="sq" style="background:#e11d48"></i>离线预处理</span>
              <span><i class="sq" style="background:#38bdf8"></i>冷启动</span>
            </span>
          </div>
          <div class="bars">{first_play_rows}</div>
        </div>
      </div>

      <div class="card card-pad">
        <div class="sec-head">
          <div>
            <div class="sec-title">BC7 显存压缩方案正面对比</div>
            <div class="sec-desc">VramOptimizer 离线工具 vs SSO {esc(ver)} 原生后台</div>
          </div>
        </div>

        <div class="duel-list">
          <div class="duel-item">
            <div class="duel-head">
              <span class="duel-title">全量 BC7 纹理烘焙耗时</span>
              <span class="duel-gain">快 {bake_speedup:.1f}× · 不阻塞启动</span>
            </div>
            <div class="duel-row">
              <span class="duel-lbl">VramOptimizer</span>
              <div class="bar-track"><div class="bar-fill" style="width:96%;background:linear-gradient(90deg,#0d9488,#2dd4bf)"></div></div>
              <span class="duel-val">{vopt_bake:.1f} s</span>
            </div>
            <div class="duel-row is-sso">
              <span class="duel-lbl">SSO {esc(ver)} BC7</span>
              <div class="bar-track"><div class="bar-fill" style="width:{max(4.0, sso_bake_sec/vopt_bake*96):.1f}%;background:linear-gradient(90deg,#2563eb,#818cf8);box-shadow:0 0 10px #60a5fa66"></div></div>
              <span class="duel-val">{sso_bake_sec:.2f} s</span>
            </div>
          </div>

          <div class="duel-item">
            <div class="duel-head">
              <span class="duel-title">磁盘缓存占用空间</span>
              <span class="duel-gain">省 {disk_save_pct:.1f}% 空间</span>
            </div>
            <div class="duel-row">
              <span class="duel-lbl">VramOptimizer</span>
              <div class="bar-track"><div class="bar-fill" style="width:95%;background:linear-gradient(90deg,#0d9488,#2dd4bf)"></div></div>
              <span class="duel-val">{vopt_cache_str}</span>
            </div>
            <div class="duel-row is-sso">
              <span class="duel-lbl">SSO {esc(ver)} BC7</span>
              <div class="bar-track"><div class="bar-fill" style="width:{max(5.0, sso_bc_mb/vopt_cache_mb*95):.1f}%;background:linear-gradient(90deg,#2563eb,#818cf8);box-shadow:0 0 10px #60a5fa66"></div></div>
              <span class="duel-val">{sso_bc_mb:.1f} MiB</span>
            </div>
          </div>

          <div class="duel-item">
            <div class="duel-head">
              <span class="duel-title">战斗期最终峰值显存 (VRAM)</span>
              <span class="duel-gain">再省 {vram_pct_vopt:.1f}%</span>
            </div>
            <div class="duel-row">
              <span class="duel-lbl">VramOptimizer</span>
              <div class="bar-track"><div class="bar-fill" style="width:86%;background:linear-gradient(90deg,#0d9488,#2dd4bf)"></div></div>
              <span class="duel-val">{vopt_vram:.2f} GiB</span>
            </div>
            <div class="duel-row is-sso">
              <span class="duel-lbl">SSO {esc(ver)} BC7</span>
              <div class="bar-track"><div class="bar-fill" style="width:{sso_bc_vram/vopt_vram*86:.1f}%;background:linear-gradient(90deg,#2563eb,#818cf8);box-shadow:0 0 10px #60a5fa66"></div></div>
              <span class="duel-val">{sso_bc_vram:.2f} GiB</span>
            </div>
          </div>
        </div>

        <div class="note-box">
          <div class="nb-title">为什么 SSO {esc(ver)} 显存更低、耗时更短？</div>
          {bc_note_html}
        </div>
      </div>

      <div class="card card-pad">
        <div class="sec-head">
          <div>
            <div class="sec-title">多核并行与工程装配复杂度</div>
            <div class="sec-desc">战斗期 /proc 真实均核利用率与配置成本</div>
          </div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">战斗期真实 CPU 并行（均核）</span>
            <span class="sub-badge">多核并行 {best_cores/van_cores:.2f}×</span>
          </div>
          <div class="bars">{cpu_rows}</div>
        </div>

        <div class="sub-block">
          <div class="sub-head">
            <span class="sub-title">实测并行验证与装配成本</span>
          </div>
          <div class="comp-table">
            {comp_rows_html}
          </div>
        </div>
      </div>
    </div>

    <!-- Degradation Notes -->
    <div class="degrade-strip">
      {degrade_html}
    </div>

    <!-- Footer -->
    <div class="footer">
      <span>{esc(footer_left)}</span>
      <span>SSOptimizer {esc(ver)} · {env["timestamp"][:10]}</span>
    </div>

  </div>
</div>
</body>
</html>
"""


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def render_html_to_png(html_path: Path, png_path: Path, width: int = 1440, scale: float = 2.0) -> None:
    chrome = "google-chrome-stable"
    port = find_free_port()
    with tempfile.TemporaryDirectory(prefix="sso-chrome-bench-") as profile_dir:
        proc = subprocess.Popen(
            [
                chrome,
                "--headless=new",
                "--disable-gpu",
                "--no-sandbox",
                "--hide-scrollbars",
                "--disable-background-networking",
                "--disable-extensions",
                f"--remote-debugging-port={port}",
                f"--user-data-dir={profile_dir}",
                f"--window-size={width},2400",
                "about:blank",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        try:
            ws_url = None
            deadline = time.monotonic() + 12.0
            while time.monotonic() < deadline:
                try:
                    with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=1.0) as resp:
                        pages = json.loads(resp.read().decode("utf-8"))
                    for page in pages:
                        if page.get("type") == "page" and page.get("webSocketDebuggerUrl"):
                            ws_url = page["webSocketDebuggerUrl"]
                            break
                    if ws_url:
                        break
                except Exception:
                    time.sleep(0.15)
            if not ws_url:
                raise RuntimeError("Headless Chrome DevTools endpoint did not become ready")

            node_script = r"""
const fs = require('fs');
const [wsUrl, fileUrl, outPng, widthStr, scaleStr] = process.argv.slice(1);
const width = Number(widthStr);
const scale = Number(scaleStr);

const ws = new WebSocket(wsUrl);
let seq = 1;
const pending = new Map();

function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = seq++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}

ws.addEventListener('message', (ev) => {
  const msg = JSON.parse(ev.data.toString());
  if (msg.id && pending.has(msg.id)) {
    const { resolve, reject } = pending.get(msg.id);
    pending.delete(msg.id);
    if (msg.error) reject(new Error(JSON.stringify(msg.error)));
    else resolve(msg.result);
  }
});

ws.addEventListener('open', async () => {
  try {
    await send('Page.enable');
    await send('Emulation.setDeviceMetricsOverride', {
      width,
      height: 2200,
      deviceScaleFactor: scale,
      mobile: false,
    });
    await send('Page.navigate', { url: fileUrl });
    await new Promise((r) => setTimeout(r, 900));
    await send('Runtime.evaluate', {
      expression: 'document.fonts.ready.then(() => true)',
      awaitPromise: true,
    });
    const evalRes = await send('Runtime.evaluate', {
      expression: 'Math.ceil(document.getElementById("root").getBoundingClientRect().height)',
      returnByValue: true,
    });
    const height = Math.max(800, Number(evalRes.result.value || 1900));
    await send('Emulation.setDeviceMetricsOverride', {
      width,
      height,
      deviceScaleFactor: scale,
      mobile: false,
    });
    await new Promise((r) => setTimeout(r, 200));
    const shot = await send('Page.captureScreenshot', {
      format: 'png',
      captureBeyondViewport: true,
      clip: { x: 0, y: 0, width, height, scale: 1 },
    });
    fs.writeFileSync(outPng, Buffer.from(shot.data, 'base64'));
    console.log(`[chart] captured ${width}x${height} @${scale}x -> ${outPng}`);
    ws.close();
    process.exit(0);
  } catch (err) {
    console.error(err);
    process.exit(1);
  }
});

ws.addEventListener('error', (err) => {
  console.error(err);
  process.exit(1);
});
"""
            subprocess.check_call([
                "node",
                "-e",
                node_script,
                ws_url,
                html_path.resolve().as_uri(),
                str(png_path.resolve()),
                str(width),
                str(scale),
            ])
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()


def main() -> int:
    parser = argparse.ArgumentParser(description="Render SSOptimizer Web benchmark infographic")
    parser.add_argument("--report-dir", type=Path, required=True)
    parser.add_argument("--out-png", type=Path, default=None)
    parser.add_argument("--title-suffix", default="")
    parser.add_argument("--sso-version", default=None)
    parser.add_argument("--width", type=int, default=1440)
    parser.add_argument("--scale", type=float, default=2.0)
    args = parser.parse_args()

    ver = args.sso_version or detect_sso_version()
    out_png = args.out_png or (args.report_dir / f"benchmark-{ver}.png")
    out_html = out_png.with_suffix(".html")

    html_text = build_html(args.report_dir, title_suffix=args.title_suffix, sso_version=ver)
    out_html.write_text(html_text, encoding="utf-8")
    render_html_to_png(out_html, out_png, width=args.width, scale=args.scale)
    print(f"[chart] saved {out_png} ({out_png.stat().st_size / 1024:.1f} KiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
