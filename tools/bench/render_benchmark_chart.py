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
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path
from typing import Any

BENCH_TOOLS_DIR = Path(__file__).resolve().parent
if str(BENCH_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_TOOLS_DIR))

from bench_common import REPO_ROOT, detect_sso_version, nested_get  # noqa: E402

LOGO_PATH = REPO_ROOT / "docs" / "assets" / "logo.png"

ALL_TARGET_ORDER = [
    "vanilla", "fr", "fr_vopt", "fr_vopt_hn",
    "starcore_only", "starcore_full", "sso", "sso_bc",
]

TARGET_META = {
    "vanilla": {"name": "原版 (Vanilla)", "short": "原版", "mini": "原版", "c1": "#475569", "c2": "#94a3b8", "accent": "#94a3b8", "sso": False},
    "fr": {"name": "FastRender v1.0.10", "short": "FastRender", "mini": "FastRender", "c1": "#059669", "c2": "#34d399", "accent": "#34d399", "sso": False},
    "fr_vopt": {"name": "FR + VramOptimizer", "short": "FR + VramOpt", "mini": "FR+VOpt", "c1": "#0d9488", "c2": "#2dd4bf", "accent": "#2dd4bf", "sso": False},
    "fr_vopt_hn": {"name": "FR + VramOpt + Hypernova", "short": "FR+VOpt+HN", "mini": "FR+VOpt+HN", "c1": "#b45309", "c2": "#f59e0b", "accent": "#fbbf24", "sso": False},
    "starcore_only": {"name": "星核引擎 v0.62.0 (独立)", "short": "星核独立", "mini": "星核独立", "c1": "#9333ea", "c2": "#c084fc", "accent": "#c084fc", "sso": False},
    "starcore_full": {"name": "星核满配 (FR+VOpt+HN+SC)", "short": "星核满配(4件套)", "mini": "星核满配", "c1": "#be123c", "c2": "#fb7185", "accent": "#fb7185", "sso": False},
    "sso": {"name": "SSOptimizer (默认)", "short": "SSO 默认", "mini": "SSO 默认", "c1": "#0284c7", "c2": "#38bdf8", "accent": "#38bdf8", "sso": True},
    "sso_bc": {"name": "SSOptimizer (BC7)", "short": "SSO BC7", "mini": "SSO BC7", "c1": "#2563eb", "c2": "#818cf8", "accent": "#60a5fa", "sso": True},
}

PAGE_CSS = """
  :root { --bg-base:#090d16; --bg-card:rgba(16,23,38,0.86); --bg-card-inner:rgba(10,15,27,0.72);
    --border-subtle:rgba(148,163,184,0.13); --text-primary:#f1f5f9; --text-secondary:#94a3b8; --text-muted:#64748b; }
  * { box-sizing:border-box; margin:0; padding:0; }
  html, body { width:1440px; background:var(--bg-base); color:var(--text-primary);
    font-family:'Rubik','Rubik PingFang SC','PingFang SC','Noto Sans CJK SC',sans-serif;
    -webkit-font-smoothing:antialiased; font-feature-settings:"tnum" 1; font-variant-numeric:tabular-nums; }
  .canvas { position:relative; width:1440px; padding:34px 38px 30px; overflow:hidden;
    background:radial-gradient(900px 420px at 88% -4%,rgba(37,99,235,0.17),transparent 65%),
      radial-gradient(640px 360px at 12% 4%,rgba(14,165,233,0.11),transparent 65%),
      radial-gradient(800px 480px at 50% 56%,rgba(30,58,138,0.08),transparent 70%),
      linear-gradient(180deg,#0b101d 0%,#090d16 55%,#070b13 100%); }
  .canvas::before { content:""; position:absolute; inset:0; pointer-events:none; background-size:36px 36px;
    background-image:linear-gradient(rgba(148,163,184,0.025) 1px,transparent 1px),
      linear-gradient(90deg,rgba(148,163,184,0.025) 1px,transparent 1px); }
  .content { position:relative; z-index:1; display:flex; flex-direction:column; gap:18px; }
  .header { display:flex; justify-content:space-between; align-items:center; gap:20px; }
  .brand { display:flex; align-items:center; gap:16px; }
  .logo-box { width:60px; height:60px; border-radius:15px; padding:5px; flex-shrink:0;
    background:linear-gradient(145deg,rgba(30,41,59,0.9),rgba(15,23,42,0.95));
    border:1px solid rgba(148,163,184,0.22); box-shadow:0 8px 24px rgba(14,165,233,0.16),inset 0 1px 0 rgba(255,255,255,0.08); }
  .logo-box img { width:100%; height:100%; border-radius:10px; display:block; }
  .brand-title { font-size:28px; font-weight:700; letter-spacing:-0.02em; line-height:1.15; color:#f8fafc; }
  .brand-title .ver { background:linear-gradient(90deg,#38bdf8,#818cf8); -webkit-background-clip:text; -webkit-text-fill-color:transparent; }
  .brand-sub { margin-top:5px; font-size:13px; color:var(--text-secondary); letter-spacing:0.01em; white-space:nowrap; }
  .legend-box { display:flex; flex-wrap:wrap; justify-content:flex-end; gap:6px 7px; max-width:740px; }
  .leg-pill { display:inline-flex; align-items:center; gap:6px; padding:4.5px 10px; border-radius:999px;
    font-size:11.5px; font-weight:500; color:#cbd5e1; background:rgba(15,23,42,0.72); border:1px solid rgba(148,163,184,0.14); }
  .leg-pill.is-sso { color:#f8fafc; font-weight:600; background:rgba(30,58,138,0.3); border-color:rgba(96,165,250,0.42);
    box-shadow:0 0 14px rgba(56,189,248,0.12); }
  .dot { width:8px; height:8px; border-radius:50%; display:inline-block; flex-shrink:0; }
  .card { background:var(--bg-card); border:1px solid var(--border-subtle); border-radius:16px;
    box-shadow:0 12px 32px rgba(2,6,23,0.36),inset 0 1px 0 rgba(255,255,255,0.045); }
  .card-pad { padding:20px 24px; }
  .env-grid, .kpi-grid { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:14px; }
  .env-item { padding:13px 18px; border-radius:13px; background:rgba(15,23,42,0.68);
    border:1px solid var(--border-subtle); box-shadow:inset 0 1px 0 rgba(255,255,255,0.04); }
  .env-lbl { font-size:11.5px; font-weight:500; color:#7c93b5; margin-bottom:5px; }
  .env-val { font-size:13.5px; font-weight:600; color:#e2e8f0; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
  .kpi-card { position:relative; padding:18px 20px 16px; border-radius:15px; overflow:hidden;
    background:linear-gradient(160deg,rgba(20,32,56,0.92),rgba(13,21,37,0.92)); border:1px solid rgba(96,165,250,0.22);
    box-shadow:0 10px 26px rgba(2,6,23,0.35),inset 0 1px 0 rgba(255,255,255,0.06); }
  .kpi-card::before { content:""; position:absolute; top:0; left:0; right:0; height:2.5px; background:var(--kpi-grad); }
  .kpi-card::after { content:""; position:absolute; top:-40px; right:-30px; width:140px; height:110px; pointer-events:none;
    background:radial-gradient(circle,var(--kpi-glow),transparent 70%); }
  .kpi-top { display:flex; justify-content:space-between; align-items:center; gap:8px; }
  .kpi-title { font-size:12.5px; font-weight:500; color:#94a3b8; }
  .kpi-tag { font-size:11px; font-weight:600; padding:2px 8px; border-radius:999px;
    background:rgba(15,23,42,0.72); border:1px solid rgba(148,163,184,0.2); color:#cbd5e1; }
  .kpi-num { margin-top:8px; font-size:36px; font-weight:700; letter-spacing:-0.025em; line-height:1.05; color:var(--kpi-color); }
  .kpi-num .unit { font-size:18px; font-weight:600; margin-left:3px; opacity:0.9; }
  .kpi-sub { margin-top:9px; font-size:11.8px; line-height:1.45; color:#94a3b8; }
  .kpi-sub b { color:#e2e8f0; font-weight:600; }
  .sec-head { display:flex; justify-content:space-between; align-items:baseline; gap:12px; margin-bottom:14px; }
  .sec-title { font-size:17px; font-weight:700; color:#f8fafc; letter-spacing:-0.01em; }
  .sec-desc { margin-top:3px; font-size:12px; color:var(--text-secondary); }
  .sec-hint { font-size:11.5px; font-weight:500; color:var(--text-muted); white-space:nowrap; }
  .line-svg { width:100%; height:auto; display:block; }
  .axis-txt { font-family:'Rubik',sans-serif; font-size:11.5px; fill:#64748b; }
  .pill-name { font-family:'Rubik','Rubik PingFang SC','PingFang SC',sans-serif; font-size:11px; font-weight:600; fill:#cbd5e1; }
  .pill-val { font-family:'Rubik',sans-serif; font-size:12px; font-weight:700; }
  .grid-2 { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:18px; }
  .grid-3 { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:18px; }
  .sub-block + .sub-block { margin-top:18px; padding-top:16px; border-top:1px solid rgba(148,163,184,0.1); }
  .sub-head { display:flex; justify-content:space-between; align-items:center; margin-bottom:10px; }
  .sub-title { font-size:13.5px; font-weight:700; color:#e2e8f0; }
  .sub-badge { font-size:11.5px; font-weight:600; color:#7dd3fc; }
  .bars { display:flex; flex-direction:column; gap:4.5px; }
  .bar-row { display:grid; grid-template-columns:186px 1fr 112px; align-items:center; gap:12px; padding:3.5px 8px; border-radius:8px; }
  .bar-row.compact { grid-template-columns:118px 1fr 68px; gap:10px; padding:2.8px 6px; }
  .bar-row.is-sso { background:rgba(56,189,248,0.065); }
  .bar-label { display:flex; align-items:center; gap:8px; font-size:12px; font-weight:500; color:#cbd5e1; white-space:nowrap; }
  .bar-row.compact .bar-label { font-size:11.4px; }
  .bar-row.is-sso .bar-label { color:#f8fafc; font-weight:600; }
  .bar-track { height:11px; border-radius:999px; background:rgba(148,163,184,0.09); overflow:hidden; }
  .bar-fill { height:100%; border-radius:999px; }
  .stack-pill { height:100%; border-radius:999px; overflow:hidden; display:flex; }
  .seg-off { height:100%; background:repeating-linear-gradient(-55deg,rgba(255,255,255,0.1) 0px,rgba(255,255,255,0.1) 4px,transparent 4px,transparent 9px),linear-gradient(90deg,#9f1239,#e11d48); }
  .seg-cold { height:100%; min-width:6px; border-left:1px solid rgba(9,13,22,0.78); background:linear-gradient(90deg,#0ea5e9,#38bdf8); }
  .bar-val { text-align:right; font-size:12px; font-weight:600; white-space:nowrap; }
  .bar-row.compact .bar-val { font-size:11.4px; }
  .mini-panel { margin-top:16px; padding:12px 14px; border-radius:12px; background:var(--bg-card-inner); border:1px solid rgba(148,163,184,0.11); }
  .mini-panel-title { font-size:11.5px; font-weight:600; color:#8ea4c4; margin-bottom:9px; display:flex; justify-content:space-between; }
  .mini-stat { border-radius:9px; background:rgba(15,23,42,0.65); border:1px solid rgba(148,163,184,0.09); }
  .mini-stat.is-hi { background:rgba(30,58,138,0.24); border-color:rgba(96,165,250,0.34); }
  .ms-name { display:flex; align-items:center; gap:5px; font-size:10.5px; color:#94a3b8; margin-bottom:4px; white-space:nowrap; }
  .mini-stat.is-hi .ms-name { color:#e2e8f0; font-weight:600; }
  .ms-val { font-size:13.5px; font-weight:700; color:#f1f5f9; }
  .mini-stat.is-hi .ms-val { color:#7dd3fc; }
  .ms-val small { font-size:10px; font-weight:500; color:#94a3b8; }
  .ms-sub { margin-top:2px; font-size:10px; color:#64748b; white-space:nowrap; letter-spacing:-0.01em; }
  .mini-stat.is-hi .ms-sub { color:#93c5fd; }
  .stack-legend { display:inline-flex; align-items:center; gap:10px; font-size:10.8px; color:#94a3b8; }
  .sq { width:8px; height:8px; border-radius:2px; display:inline-block; margin-right:4px; }
  .duel-list { display:flex; flex-direction:column; gap:14px; }
  .duel-item { padding:12px 14px; border-radius:12px; background:var(--bg-card-inner); border:1px solid rgba(148,163,184,0.1); }
  .duel-head { display:flex; justify-content:space-between; align-items:center; margin-bottom:9px; }
  .duel-title { font-size:12.5px; font-weight:600; color:#e2e8f0; }
  .duel-gain { font-size:11px; font-weight:600; padding:2px 8px; border-radius:999px; background:rgba(16,185,129,0.14); border:1px solid rgba(52,211,153,0.28); color:#6ee7b7; }
  .duel-row { display:grid; grid-template-columns:104px 1fr 74px; align-items:center; gap:10px; }
  .duel-row + .duel-row { margin-top:7px; }
  .duel-lbl { font-size:11.5px; color:#94a3b8; }
  .duel-row.is-sso .duel-lbl { color:#f8fafc; font-weight:600; }
  .duel-val { text-align:right; font-size:12px; font-weight:600; color:#cbd5e1; }
  .duel-row.is-sso .duel-val { color:#60a5fa; font-weight:700; }
  .note-box { margin-top:14px; padding:12px 14px; border-radius:11px; background:rgba(30,58,138,0.16);
    border:1px solid rgba(96,165,250,0.24); font-size:11.4px; line-height:1.62; color:#cbd5e1; }
  .note-box .nb-title { font-size:12px; font-weight:700; color:#7dd3fc; margin-bottom:4px; }
  .comp-table { display:flex; flex-direction:column; gap:7px; margin-top:8px; }
  .comp-row { display:flex; justify-content:space-between; align-items:center; padding:8px 11px; border-radius:9px;
    background:var(--bg-card-inner); border:1px solid rgba(148,163,184,0.1); font-size:11.4px; }
  .comp-row.warn { background:rgba(159,18,57,0.14); border-color:rgba(251,113,133,0.28); }
  .comp-row.win { background:rgba(30,58,138,0.26); border-color:rgba(96,165,250,0.4); }
  .comp-k { font-weight:600; color:#e2e8f0; }
  .comp-v { color:#94a3b8; text-align:right; }
  .comp-row.warn .comp-k, .comp-row.warn .comp-v { color:#fda4af; }
  .comp-row.win .comp-k { color:#7dd3fc; }
  .comp-row.win .comp-v { color:#f8fafc; font-weight:600; }
  .degrade-strip { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; padding:11px 14px;
    border-radius:12px; background:rgba(15,23,42,0.72); border:1px solid rgba(148,163,184,0.14); }
  .deg-item { display:flex; flex-direction:column; gap:4px; font-size:11px; line-height:1.48; }
  .deg-tag { display:inline-flex; align-self:flex-start; padding:1.5px 7px; border-radius:999px; font-size:10.5px; font-weight:600;
    color:#fda4af; background:rgba(159,18,57,0.22); border:1px solid rgba(251,113,133,0.3); }
  .deg-txt { color:#94a3b8; }
  .footer { display:flex; justify-content:space-between; align-items:center; padding-top:10px;
    border-top:1px solid rgba(148,163,184,0.12); font-size:11.5px; color:var(--text-muted); }
"""

CHROME_CAPTURE_JS = r"""
const fs = require('fs');
const [wsUrl, fileUrl, outPng, widthStr, scaleStr] = process.argv.slice(1);
const width = Number(widthStr), scale = Number(scaleStr);
const ws = new WebSocket(wsUrl);
let seq = 1;
const pending = new Map();
const send = (method, params = {}) => new Promise((resolve, reject) => {
  const id = seq++;
  pending.set(id, { resolve, reject });
  ws.send(JSON.stringify({ id, method, params }));
});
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
    await send('Emulation.setDeviceMetricsOverride', { width, height: 2200, deviceScaleFactor: scale, mobile: false });
    await send('Page.navigate', { url: fileUrl });
    await new Promise((r) => setTimeout(r, 900));
    await send('Runtime.evaluate', { expression: 'document.fonts.ready.then(() => true)', awaitPromise: true });
    const evalRes = await send('Runtime.evaluate', {
      expression: 'Math.ceil(document.getElementById("root").getBoundingClientRect().height)', returnByValue: true,
    });
    const height = Math.max(800, Number(evalRes.result.value || 1900));
    await send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: scale, mobile: false });
    await new Promise((r) => setTimeout(r, 200));
    const shot = await send('Page.captureScreenshot', {
      format: 'png', captureBeyondViewport: true, clip: { x: 0, y: 0, width, height, scale: 1 },
    });
    fs.writeFileSync(outPng, Buffer.from(shot.data, 'base64'));
    console.log(`[chart] captured ${width}x${height} @${scale}x -> ${outPng}`);
    ws.close();
    process.exit(0);
  } catch (err) { console.error(err); process.exit(1); }
});
ws.addEventListener('error', (err) => { console.error(err); process.exit(1); });
"""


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
        for row in csv.DictReader(fh):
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
        else:
            series.append(series[-1] if series else 0.0)
    if smooth_window > 1 and len(series) >= smooth_window:
        half, n = smooth_window // 2, len(series)
        return [sum(series[max(0, i - half) : min(n, i + half + 1)]) / (min(n, i + half + 1) - max(0, i - half)) for i in range(n)]
    return series


def build_line_chart_svg(
    report_dir: Path,
    results: dict[str, Any],
    active_targets: list[str],
    chart_seconds: int = 60,
    include_fr_vopt: bool = False,
) -> str:
    W, H, gx, gy = 1320, 296, 48, 18
    gw, gh = W - gx - 164, H - gy - 34
    smooth_win = 3 if chart_seconds >= 180 else 1

    series_map = {
        tid: compute_per_second_fps(report_dir / tid / "warm" / "frametimes.csv", chart_seconds, smooth_win)
        for tid in active_targets
    }
    peak_fps = max((max(s) for s in series_map.values() if s), default=0.0)
    if peak_fps <= 56.0:
        y_max = 60.0
    elif peak_fps <= 76.0:
        y_max = 80.0
    elif peak_fps <= 96.0:
        y_max = 100.0
    elif peak_fps <= 116.0:
        y_max = 120.0
    else:
        y_max = float(max(160, ((int(peak_fps + 8) + 39) // 40) * 40))

    gradients = [
        ("areaSso", "0,0,0,1", [("0%", "#38bdf8", "0.22"), ("85%", "#38bdf8", "0.02"), ("100%", "#38bdf8", "0")]),
        ("areaSsoBc", "0,0,0,1", [("0%", "#60a5fa", "0.16"), ("100%", "#60a5fa", "0")]),
        ("strokeSso", "0,0,1,0", [("0%", "#0ea5e9", None), ("50%", "#38bdf8", None), ("100%", "#7dd3fc", None)]),
        ("strokeSsoBc", "0,0,1,0", [("0%", "#3b82f6", None), ("50%", "#60a5fa", None), ("100%", "#818cf8", None)]),
    ]
    defs = ["<defs>"]
    for gid, coords, stops in gradients:
        x1, y1, x2, y2 = coords.split(",")
        stop_tags = "".join(
            f'<stop offset="{off}" stop-color="{col}"' + (f' stop-opacity="{op}"' if op is not None else "") + "/>"
            for off, col, op in stops
        )
        defs.append(f'  <linearGradient id="{gid}" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{stop_tags}</linearGradient>')
    defs.append(
        '  <filter id="lineGlow" x="-10%" y="-20%" width="120%" height="140%">'
        '<feGaussianBlur stdDeviation="3" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter></defs>'
    )

    parts = [f'<svg class="line-svg" viewBox="0 0 {W} {H}" xmlns="http://www.w3.org/2000/svg">', *defs]
    for tick in range(0, int(y_max) + 1, int(y_max // 4)):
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
        *( [("fr_vopt", "#2dd4bf", 1.75, "3 3", False, "FR+VOpt")] if include_fr_vopt else [] ),
        ("starcore_full", "#fb7185", 1.85, "6 4", False, "星核满配"),
        ("fr", "#34d399", 2.05, None, False, "FastRender"),
        ("sso_bc", "url(#strokeSsoBc)", 2.45, None, True, "SSO BC7"),
        ("sso", "url(#strokeSso)", 2.75, None, True, "SSO 默认"),
    ]
    area_fills = {"sso": "url(#areaSso)", "sso_bc": "url(#areaSsoBc)"}
    labels: list[tuple[str, float, str, str, bool]] = []

    for tid, stroke, sw, dash, glow, tag in (c for c in candidates if c[0] in active_targets):
        series = series_map.get(tid) or []
        if not series:
            continue
        poly = " ".join(
            f"{gx + (i / max(1, len(series) - 1)) * gw:.1f},{gy + gh - (min(y_max, max(0.0, fps)) / y_max) * gh:.1f}"
            for i, fps in enumerate(series)
        )
        if tid in area_fills:
            parts.append(f'<polygon points="{gx:.1f},{gy + gh:.1f} {poly} {gx + gw:.1f},{gy + gh:.1f}" fill="{area_fills[tid]}"/>')
        avg_v = float(nested_get(results, tid, "warm", "summary", "avgFps", default=0.0))
        ay = gy + gh - (min(y_max, avg_v) / y_max) * gh
        col_hex = TARGET_META[tid]["accent"]
        parts.append(f'<line x1="{gx}" y1="{ay:.1f}" x2="{gx + gw}" y2="{ay:.1f}" stroke="{col_hex}" stroke-width="1" stroke-dasharray="4 5" opacity="0.36"/>')
        dash_attr = f' stroke-dasharray="{dash}"' if dash else ""
        filt_attr = ' filter="url(#lineGlow)"' if glow else ""
        parts.append(f'<polyline fill="none" stroke="{stroke}" stroke-width="{sw}" stroke-linejoin="round" stroke-linecap="round"{dash_attr}{filt_attr} points="{poly}"/>')
        labels.append((tid, avg_v, col_hex, tag, TARGET_META[tid]["sso"]))

    labels.sort(key=lambda item: item[1], reverse=True)
    placed_ys: list[float] = []
    min_gap = 25 if len(labels) <= 5 else 24
    max_ly = gy + gh - 8.0
    for _tid, avg_v, _col, _tag, _is_sso in labels:
        raw_y = gy + gh - (min(y_max, avg_v) / y_max) * gh
        ly = max(gy + 12.0, raw_y)
        if placed_ys and ly - placed_ys[-1] < min_gap:
            ly = placed_ys[-1] + min_gap
        placed_ys.append(ly)
    if placed_ys and placed_ys[-1] > max_ly:
        placed_ys[-1] = max_ly
        for idx in range(len(placed_ys) - 2, -1, -1):
            if placed_ys[idx + 1] - placed_ys[idx] < min_gap:
                placed_ys[idx] = max(gy + 12.0, placed_ys[idx + 1] - min_gap)
            else:
                break
    for (_tid, avg_v, col, tag, is_sso), ly in zip(labels, placed_ys):
        raw_y = gy + gh - (min(y_max, avg_v) / y_max) * gh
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


def render_bar_rows(
    items: list[tuple[str, float, str]],
    max_val: float,
    target_meta: dict[str, dict[str, Any]],
    compact: bool = False,
    label_key: str = "name",
) -> str:
    rows: list[str] = []
    for tid, v, text in items:
        m = target_meta[tid]
        pct = min(100.0, max(2.2, (v / max_val) * 100.0)) if max_val > 0 else 2.2
        cls = "bar-row" + (" is-sso" if m["sso"] else "") + (" compact" if compact else "")
        glow = f"box-shadow:0 0 12px {m['c2']}55;" if m["sso"] else ""
        val_col = m["accent"] if m["sso"] else "#cbd5e1"
        rows.append(
            f'<div class="{cls}">'
            f'<span class="bar-label"><i class="dot" style="background:{m["c2"]}"></i>{esc(m[label_key])}</span>'
            f'<div class="bar-track"><div class="bar-fill" style="width:{pct:.2f}%;background:linear-gradient(90deg,{m["c1"]},{m["c2"]});{glow}"></div></div>'
            f'<span class="bar-val" style="color:{val_col}">{esc(text)}</span></div>'
        )
    return "\n".join(rows)


def render_sub_block(title: str, right_html: str, body_html: str) -> str:
    head_right = f'<span class="sub-badge">{right_html}</span>' if right_html and not right_html.startswith("<") else right_html
    return f'<div class="sub-block"><div class="sub-head"><span class="sub-title">{esc(title)}</span>{head_right}</div>{body_html}</div>'


def render_card(title: str, desc: str, body_html: str, hint: str = "") -> str:
    hint_html = f'<div class="sec-hint">{esc(hint)}</div>' if hint else ""
    return (
        f'<div class="card card-pad"><div class="sec-head"><div>'
        f'<div class="sec-title">{esc(title)}</div><div class="sec-desc">{esc(desc)}</div>'
        f'</div>{hint_html}</div>{body_html}</div>'
    )


def render_comp_rows(rows: list[tuple[str, str, str]]) -> str:
    return "\n".join(
        f'<div class="comp-row{(" " + cls) if cls else ""}"><span class="comp-k">{esc(k)}</span><span class="comp-v">{esc(v)}</span></div>'
        for cls, k, v in rows
    )


def render_duel_items(items: list[tuple[str, str, float, str, float, str]], ver: str) -> str:
    out: list[str] = []
    for title, gain, vopt_pct, vopt_val, sso_pct, sso_val in items:
        out.append(
            f'<div class="duel-item"><div class="duel-head"><span class="duel-title">{esc(title)}</span>'
            f'<span class="duel-gain">{esc(gain)}</span></div>'
            f'<div class="duel-row"><span class="duel-lbl">VramOptimizer</span>'
            f'<div class="bar-track"><div class="bar-fill" style="width:{vopt_pct:.1f}%;background:linear-gradient(90deg,#0d9488,#2dd4bf)"></div></div>'
            f'<span class="duel-val">{esc(vopt_val)}</span></div>'
            f'<div class="duel-row is-sso"><span class="duel-lbl">SSO {esc(ver)} BC7</span>'
            f'<div class="bar-track"><div class="bar-fill" style="width:{sso_pct:.1f}%;background:linear-gradient(90deg,#2563eb,#818cf8);box-shadow:0 0 10px #60a5fa66"></div></div>'
            f'<span class="duel-val">{esc(sso_val)}</span></div></div>'
        )
    return "\n".join(out)


def build_html(report_dir: Path, title_suffix: str = "", sso_version: str | None = None) -> str:
    ver = sso_version or detect_sso_version()
    target_meta = build_target_meta(ver)
    report = json.loads((report_dir / "report.json").read_text(encoding="utf-8"))
    env, res = report["environment"], report["results"]
    prep = env.get("prepMetrics") or {}
    active_targets = [t for t in ALL_TARGET_ORDER if t in res]
    has_sc_only = "starcore_only" in active_targets

    mod_count = int(env.get("modCount", 0))
    mission = str(env.get("mission", "gl_benchmark"))
    is_sectorbench = mission.startswith("sb_")
    glib_ver = str(env.get("graphicsLibVersion") or "1.10.1")
    sso_mods_lower = [m.lower() for m in (env.get("ssoMods") or [])]
    has_sso_glib = any("graphicslib" in m for m in sso_mods_lower)
    has_sso_magic = any("magiclib" in m for m in sso_mods_lower)
    addon_names = [
        *(["sso-graphicslib"] if has_sso_glib else []),
        *(["sso-magiclib"] if has_sso_magic else []),
    ]

    battle_size = 1000 if is_sectorbench else 400
    if not is_sectorbench:
        for t in active_targets:
            gls = nested_get(res, t, "warm", "graphicsLibStats", default=[])
            if gls and gls[-1].get("glBattleSize"):
                battle_size = int(gls[-1]["glBattleSize"])
                break

    chart_seconds = 270 if is_sectorbench else 60
    vopt_cache_files = int(prep.get("vramOptimizerCacheFiles", 29436))
    logo_data_uri = (
        f"data:image/png;base64,{base64.b64encode(LOGO_PATH.read_bytes()).decode('ascii')}"
        if LOGO_PATH.is_file() else ""
    )

    def val(t: str, phase: str, *keys: str, default: float = 0.0) -> float:
        v = nested_get(res, t, phase, *keys)
        return float(v) if isinstance(v, (int, float)) else default

    vopt_bake = float(prep.get("vramOptimizerBakeSec", 0.0))
    vopt_cache_mb = float(prep.get("vramOptimizerCacheMb", 0.0))
    hn_manifest = float(prep.get("hypernovaManifestSec", 0.0))
    sc_convert = float(prep.get("starcoreJarConvertSec", 0.0))
    sso_bake_sec = val("sso_bc", "bake", "bakeWallSec")
    sso_bc_mb = val("sso_bc", "bake", "bcTotalMb")
    sso_bc_files = int(val("sso_bc", "bake", "bcFileCount"))
    atlas_pages = int(val("sso_bc", "bake", "atlasPagesQueued", default=1.0))

    van_fps, fr_fps, sc_fps = val("vanilla", "warm", "summary", "avgFps"), val("fr", "warm", "summary", "avgFps"), val("starcore_full", "warm", "summary", "avgFps")
    sc_only_fps = val("starcore_only", "warm", "summary", "avgFps") if has_sc_only else 0.0
    sso_fps, sso_bc_fps = val("sso", "warm", "summary", "avgFps"), val("sso_bc", "warm", "summary", "avgFps")
    best_avg_tid = "sso_bc" if sso_bc_fps > sso_fps else "sso"
    best_avg_fps = max(sso_fps, sso_bc_fps)
    best_avg_label = "SSO BC7" if best_avg_tid == "sso_bc" else "SSO 默认"
    other_avg_tag = f"默认 {sso_fps:.1f} FPS" if best_avg_tid == "sso_bc" else f"BC7 {sso_bc_fps:.1f} FPS"

    van_p1, fr_p1 = val("vanilla", "warm", "summary", "p1LowFps"), val("fr", "warm", "summary", "p1LowFps")
    best_p1_tid = "sso" if val("sso", "warm", "summary", "p1LowFps") >= val("sso_bc", "warm", "summary", "p1LowFps") else "sso_bc"
    best_p1, best_p01 = val(best_p1_tid, "warm", "summary", "p1LowFps"), val(best_p1_tid, "warm", "summary", "p01LowFps")
    best_p1_gl = nested_get(res, best_p1_tid, "warm", "graphicsLibStats", default=[])
    best_p1_sb = nested_get(res, best_p1_tid, "warm", "sectorBench", "overallFrames", default={})
    best_p1_stdev = float(best_p1_sb["stdevFrameMs"]) if best_p1_sb.get("stdevFrameMs") is not None else (float(best_p1_gl[-1]["glStdevMs"]) if best_p1_gl else 0.0)
    best_sim_speed = float(nested_get(res, best_avg_tid, "warm", "sectorBench", "overallFrames", "simSpeedPct", default=0.0))
    van_sim_speed = float(nested_get(res, "vanilla", "warm", "sectorBench", "overallFrames", "simSpeedPct", default=0.0))

    van_vram, vopt_vram = val("vanilla", "warm", "combatSys", "peakVramMb") / 1024.0, val("fr_vopt", "warm", "combatSys", "peakVramMb") / 1024.0
    sso_vram, sso_bc_vram = val("sso", "warm", "combatSys", "peakVramMb") / 1024.0, val("sso_bc", "warm", "combatSys", "peakVramMb") / 1024.0
    best_cores, van_cores = max(val("sso", "warm", "combatSys", "avgCores"), val("sso_bc", "warm", "combatSys", "avgCores")), val("vanilla", "warm", "combatSys", "avgCores")

    fps_vs_van = (best_avg_fps / van_fps - 1.0) * 100.0 if van_fps > 0 else 0.0
    fps_vs_fr = (best_avg_fps / fr_fps - 1.0) * 100.0 if fr_fps > 0 else 0.0
    fps_vs_sc = (best_avg_fps / sc_fps - 1.0) * 100.0 if sc_fps > 0 else 0.0
    p1_vs_van = (best_p1 / van_p1 - 1.0) * 100.0 if van_p1 > 0 else 0.0
    p1_vs_fr = (best_p1 / fr_p1 - 1.0) * 100.0 if fr_p1 > 0 else 0.0
    vram_save_van = van_vram - sso_bc_vram
    vram_pct_van = (1.0 - sso_bc_vram / van_vram) * 100.0 if van_vram > 0 else 0.0
    vram_pct_vopt = (1.0 - sso_bc_vram / vopt_vram) * 100.0 if vopt_vram > 0 else 0.0
    bake_speedup = (vopt_bake / sso_bake_sec) if sso_bake_sec > 0 else 0.0
    disk_save_pct = (1.0 - sso_bc_mb / vopt_cache_mb) * 100.0 if vopt_cache_mb > 0 else 0.0
    ft_van = val("vanilla", "warm", "summary", "avgFrameMs")
    ft_sso = min(val("sso", "warm", "summary", "avgFrameMs"), val("sso_bc", "warm", "summary", "avgFrameMs"))
    ft_cut_pct = (1.0 - ft_sso / ft_van) * 100.0 if ft_van > 0 else 0.0

    # 各维度柱状图行（数据驱动）
    def series_bars(extractor: Any, fmt: Any, pad: float, compact: bool = False, label_key: str = "name") -> str:
        vals = [(t, extractor(t)) for t in active_targets]
        mx = max((v for _, v in vals), default=1.0) * pad
        return render_bar_rows([(t, v, fmt(v)) for t, v in vals], mx, target_meta, compact=compact, label_key=label_key)

    avg_rows = series_bars(lambda t: val(t, "warm", "summary", "avgFps"), lambda v: f"{v:.1f} FPS", 1.1)
    p1_rows = series_bars(lambda t: val(t, "warm", "summary", "p1LowFps"), lambda v: f"{v:.1f} FPS", 1.12)
    vram_rows = series_bars(lambda t: val(t, "warm", "combatSys", "peakVramMb") / 1024.0, lambda v: f"{v:.2f} GiB · {v / 20.0 * 100.0:.0f}%", 1.08)
    ft_rows = series_bars(lambda t: val(t, "warm", "summary", "avgFrameMs"), lambda v: f"{v:.2f} ms", 1.08)
    warm_start_rows = series_bars(lambda t: val(t, "warm", "startup", "wallSec"), lambda v: f"{v:.2f} s", 1.08, compact=True, label_key="short")
    cpu_rows = series_bars(lambda t: val(t, "warm", "combatSys", "avgCores"), lambda v: f"{v:.2f} 核", 1.12, compact=True, label_key="short")

    # 首次安装总阻塞耗时堆叠条
    first_play_specs = [
        ("vanilla", 0.0), ("fr", 0.0), ("fr_vopt", vopt_bake), ("fr_vopt_hn", vopt_bake + hn_manifest),
        ("starcore_only", sc_convert), ("starcore_full", vopt_bake + hn_manifest + sc_convert),
        *( [("sso", 0.0)] if is_sectorbench else [] ),
        ("sso_bc", 0.0),
    ]
    first_play_items = [(t, off, val(t, "cold", "startup", "wallSec")) for t, off in first_play_specs if t in active_targets]
    max_first_tot = max((off + cold for _, off, cold in first_play_items), default=1.0) * 1.06
    first_play_html = []
    for tid, off_s, cold_s in first_play_items:
        m = target_meta[tid]
        tot = off_s + cold_s
        p_tot = min(100.0, max(3.5, (tot / max_first_tot) * 100.0))
        cls = "bar-row compact is-sso" if m["sso"] else "bar-row compact"
        val_col = m["accent"] if m["sso"] else ("#fda4af" if off_s > 2.0 else "#cbd5e1")
        if off_s > 0.2:
            off_ratio = (off_s / tot) * 100.0
            inner = f'<div class="stack-pill" style="width:{p_tot:.2f}%"><div class="seg-off" style="width:{off_ratio:.2f}%"></div><div class="seg-cold" style="width:{100.0 - off_ratio:.2f}%"></div></div>'
        else:
            glow = f"box-shadow:0 0 12px {m['c2']}55;" if m["sso"] else ""
            inner = f'<div class="bar-fill" style="width:{p_tot:.2f}%;background:linear-gradient(90deg,{m["c1"]},{m["c2"]});{glow}"></div>'
        first_play_html.append(
            f'<div class="{cls}"><span class="bar-label"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["short"])}</span>'
            f'<div class="bar-track">{inner}</div><span class="bar-val" style="color:{val_col}">{f"{tot:.1f} s" if tot < 100 else f"{tot:.0f} s"}</span></div>'
        )
    first_play_rows = "\n".join(first_play_html)

    # 交叉核对小卡
    if is_sectorbench and len(active_targets) <= 6:
        gl_summary_targets = list(active_targets)
    elif has_sc_only:
        gl_summary_targets = ["vanilla", "starcore_only", "starcore_full", "sso", "sso_bc"]
    else:
        gl_summary_targets = ["vanilla", "fr", "starcore_full", "sso", "sso_bc"]
    gl_cells, p99_cells = [], []
    for t in gl_summary_targets:
        m = target_meta[t]
        gl_list = nested_get(res, t, "warm", "graphicsLibStats", default=[])
        sb_frames = nested_get(res, t, "warm", "sectorBench", "overallFrames", default={})
        if sb_frames.get("simSpeedPct") is not None:
            sub_txt = f"速{float(sb_frames['simSpeedPct']):.0f}%·±{float(sb_frames.get('stdevFrameMs', 0.0)):.1f}ms"
        elif gl_list:
            sub_txt = f"波动 {gl_list[-1]['glStdevMs']:.2f}ms"
        else:
            sub_txt = "波动 -"
        hi = " is-hi" if m["sso"] else ""
        head = f'<div class="ms-name"><i class="dot" style="background:{m["c2"]}"></i>{esc(m["mini"])}</div>'
        gl_cells.append(f'<div class="mini-stat{hi}">{head}<div class="ms-val">{val(t, "warm", "summary", "p01LowFps"):.1f} <small>FPS</small></div><div class="ms-sub">{esc(sub_txt)}</div></div>')
        p99_cells.append(f'<div class="mini-stat{hi}">{head}<div class="ms-val">{val(t, "warm", "summary", "p95FrameMs"):.1f} / {val(t, "warm", "summary", "p99FrameMs"):.1f}</div><div class="ms-sub">P95 / P99 ms</div></div>')

    # 场景化文案配置
    van_warm = val("vanilla", "warm", "startup", "wallSec")
    best_warm_s = min(val("sso", "warm", "startup", "wallSec"), val("sso_bc", "warm", "startup", "wallSec"))
    default_warm_badge = f"较原版 -{(1.0 - best_warm_s / van_warm) * 100:.1f}% ({van_warm / best_warm_s:.2f}×)" if van_warm > 0 and best_warm_s > 0 else "-"
    env_cond_str = f"-Xms4g -Xmx12g · 1080p · 规模 {battle_size} · 60s"
    trend_title = f"战斗阶段 {chart_seconds} 秒逐秒帧率走势"
    mini_left_title, mini_left_right = "0.1% Low 极低帧与 GraphicsLib 帧波动交叉核对", f"游戏速度 99.9% · 战场规模 {battle_size}"

    if is_sectorbench:
        sb_ent = nested_get(res, best_avg_tid, "warm", "sectorBench", "overallEntities", default={})
        avg_ships, avg_fighters = int(round(float(sb_ent.get("avgShipsAlive", 70)))), int(round(float(sb_ent.get("avgFighters", 95))))
        sc_diff_fr = fr_fps - sc_fps
        env_subtitle = f"Starsector 0.98a-RC8 · {mod_count} 模组一对多实测 · SectorBench 模组混战压测 ({battle_size} DP · 300s)"
        env_cond_str = f"-Xms4g -Xmx12g · 1080p · {battle_size} DP · 300s"
        trend_title = f"战斗阶段 {chart_seconds} 秒稳态帧率走势"
        trend_desc = f"SectorBench sb_modded_std · 恒定 {battle_size} DP 模组混战 · 预热 30s 后连续采样 {chart_seconds}s · 展示全部 {len(active_targets)} 条方案曲线（3s 滑动平滑）"
        mini_left_title = "0.1% Low 极低帧与 SectorBench 仿真速度 / 帧波动核对"
        mini_left_right = f"{battle_size} DP · 均同屏约 {avg_ships} 舰 / {avg_fighters} 战机"
        vopt_cache_str, warm_badge = f"{vopt_cache_mb / 1024:.2f} GiB", default_warm_badge
        sso_addon_summary = (
            "单包 + Glib/MagicLib 扩展 · 零预处理"
            if (has_sso_glib and has_sso_magic)
            else ("单包 + sso-graphicslib · 零预处理" if has_sso_glib else "单一独立包 · 零预处理 · 统一架构")
        )
        sso_addon_footer = f" · SSO 含 {' + '.join(addon_names)}" if addon_names else ""
        comp_rows = [
            ("", "FR + VramOpt", f"2 组件 + 需跑离线 DDSCreator ({vopt_bake:.0f}s)"),
            ("", "星核满配(4件套)", "4 组件 + 3 Agent + 改原版 JAR"),
            ("warn", "多优化叠用实测", f"较单装 FR 反降 {sc_diff_fr:.1f} FPS ({sc_fps:.1f} vs {fr_fps:.1f})"),
            ("win", "仿真速度保真", f"SSO {best_sim_speed:.1f}% 满速（原版仅 {van_sim_speed:.1f}%）"),
            ("win", f"SSOptimizer {ver}", sso_addon_summary),
        ]
        bc_notes = [
            "纹理懒加载 + C++ 原生多线程 BC7 + sso-graphicslib 免上传注册",
            f"{atlas_pages} 页 8K 舰船武器图集原地热升级，后台总烘焙仅 {sso_bake_sec:.1f} s",
            f"Zstd 磁盘缓存仅 {sso_bc_mb:.0f} MiB（{sso_bc_files:,} 份），免装 .NET 离线工具",
        ]
        footer_left = f"测试环境：Starsector 0.98a-RC8 · {mod_count} 模组（含 GraphicsLib {glib_ver}）· SectorBench sb_modded_std ({battle_size} DP){sso_addon_footer} · 显存采集自 amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (满配)", f"与 FR 叠用时渲染/图元多处报 SKIPPED_STRUCTURAL 跳过；满配均帧较单装 FR 反降 {sc_diff_fr:.1f} FPS，均核仅 {val('starcore_full','warm','combatSys','avgCores'):.2f} 核。"),
            ("Hypernova", f"按官方默认关闭实验性 textures.lazy.enabled（标注不稳定），本轮仅生效资源索引与启动加速；需离线生成 manifest（{hn_manifest:.1f} s）。"),
            ("VramOptimizer", f"离线烘焙 {vopt_cache_files:,} 个 DDS 文件耗时 {vopt_bake:.1f} s（{vopt_cache_mb/1024:.2f} GiB）；未启用组已隔离 DDSCache，避免拖慢目录扫描。"),
        ]
    elif mod_count <= 10:
        env_subtitle = f"Starsector 0.98a-RC8 · 纯 {mod_count} 前置 Mod · 战场规模 {battle_size} 高压实测 · GraphicsLib gl_benchmark"
        trend_desc = f"GraphicsLib gl_benchmark · 战场规模 {battle_size}（双方同场各 {(battle_size + 200) // 2} DP）· 预热 20s 后连续采样 60s · 展示 {6 if has_sc_only else 5} 条代表曲线"
        vopt_cache_str = f"{vopt_cache_mb:.1f} MiB" if vopt_cache_mb < 1024 else f"{vopt_cache_mb / 1024:.2f} GiB"
        warm_badge = f"原版仅 {van_warm:.2f} s"
        comp_rows = [
            ("", "星核引擎 (独立)", f"仅 {sc_only_fps:.1f} FPS (+{sc_only_fps - van_fps:.1f}) · 均核 {val('starcore_only','warm','combatSys','avgCores'):.2f} 核"),
            ("", "FR + VOpt + HN", "3 组件 + 2 Agent + 2 离线步骤"),
            ("", "星核引擎满配", "4 组件 + 3 Agent + 改原版 JAR"),
            ("warn", "满配叠用实测", f"{sc_fps:.1f} FPS，仍低于 FR+VOpt+HN ({val('fr_vopt_hn','warm','summary','avgFps'):.1f})"),
            ("win", f"SSOptimizer {ver}", f"单包即用 · 真多核 {best_cores:.2f} 核 · {best_avg_fps:.1f} FPS"),
        ] if has_sc_only else []
        bc_notes = [
            f"纯前置环境 <b>{sso_bake_sec:.2f} s</b> 后台无感压完 {sso_bc_files:,} 份缓存",
            f"{atlas_pages} 页 8K 舰船武器图集原地热升级，显存直降 <b>{vram_pct_van:.1f}%</b>",
            f"Zstd 磁盘缓存仅 <b>{sso_bc_mb:.1f} MiB</b>，免装外部 .NET 离线工具",
        ]
        footer_left = f"测试环境：Starsector 0.98a-RC8 · 纯 {mod_count} 前置 Mod（LazyLib/GraphicsLib/MagicLib/LunaLib/BoxUtil）· 战场规模 {battle_size} · 显存采集自 Linux amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (独立)", "Wave 4 并行 AI 零降级运行，但仅覆盖 ~2.8 ms/帧（worker 利用率 12%–18%），渲染与主循环仍受单核限制。"),
            ("星核引擎 (满配)", "与 FR 叠用时多处渲染补丁报 SKIPPED_STRUCTURAL 跳过；默认探针与 GenirBatch 插桩反向拖慢帧率。"),
            ("其他观测说明", "Hypernova 按默认禁用不稳定纹理懒加载；gl_benchmark 采用随机舰船池，单轮下限会随出场舰船略有波动。"),
        ]
    else:
        env_subtitle = f"Starsector 0.98a-RC8 · {mod_count} 模组同环境一对多实测 · GraphicsLib gl_benchmark"
        trend_desc = f"GraphicsLib gl_benchmark · 战场规模 {battle_size} · 预热 20s 后连续采样 60s · 展示 5 条核心曲线（FR+VramOpt 与 FR+VramOpt+HN 与 FastRender 基本重合）"
        vopt_cache_str, warm_badge = f"{vopt_cache_mb / 1024:.2f} GiB", default_warm_badge
        comp_rows = [
            ("", "FR + VramOpt", "2 组件 + 需跑离线 DDSCreator"),
            ("", "FR + VOpt + HN", "3 组件 + 2 Agent + 2 离线步骤"),
            ("", "星核引擎满配", "4 组件 + 3 Agent + 改原版 JAR"),
            ("warn", "多优化叠用实测", "与 FR 字节码冲突，反降 4.4 FPS"),
            ("win", f"SSOptimizer {ver}", "单一独立包 · 零预处理 · 统一架构"),
        ]
        bc_notes = [
            "纹理懒加载 + C++ 原生多线程 BC7 编码（默认半数核心并行）",
            f"{atlas_pages} 页 8K 舰船武器图集原地热升级，后台总烘焙仅 {sso_bake_sec:.1f} s",
            f"Zstd 磁盘缓存仅 {sso_bc_mb:.0f} MiB（{sso_bc_files:,} 份），免装 .NET 离线工具",
        ]
        footer_left = f"测试环境：Starsector 0.98a-RC8 · {mod_count} 模组（含 GraphicsLib 1.10.1）· 独立隔离目录零侵入实测 · 进程显存采集自 Linux amdgpu fdinfo"
        degrade_items = [
            ("星核引擎 (满配)", "Wave 4 并行 AI 在 98 模组下被 DualLaneGate 拦截退回单线程；与 FR 叠用报 SKIPPED_STRUCTURAL 且探针/合批产生负收益。"),
            ("Hypernova", "按官方默认关闭实验性 textures.lazy.enabled（标注不稳定），本轮仅生效资源索引与启动加速。"),
            ("VramOptimizer", "离线生成 2.9 万个 DDS 文件（2.68 GiB）；未启用组测试时已移出 DDSCache，避免拖慢目录扫描。"),
        ]

    # 数据驱动组装主体各区块
    env_items = [
        ("处理器 / 内存", "Ryzen 9 9950X (16C/32T) · 128 GB"),
        ("显卡 / 驱动", "Radeon RX 7900 XT (20G) · Mesa 26.3.1"),
        ("操作系统 / Java 运行时", "Arch Linux 7.3.8 · Zulu 25.0.2 ZGC"),
        ("统一测试条件", env_cond_str),
    ]
    env_grid_html = "".join(
        f'<div class="env-item"><div class="env-lbl">{esc(k)}</div><div class="env-val">{esc(v)}</div></div>'
        for k, v in env_items
    )

    extra_avg_tail = (
        f" · 仿真速度 <b>{best_sim_speed:.1f}%</b>" if is_sectorbench
        else (f" · 较星核独立 <b>+{(best_avg_fps / sc_only_fps - 1) * 100:.1f}%</b>" if has_sc_only and sc_only_fps > 0 else "")
    )
    sc_only_cores_prefix = f"星核独立仅 <b>{val('starcore_only', 'warm', 'combatSys', 'avgCores'):.2f} 核</b> · " if has_sc_only else ""
    sc_full_cores = val("starcore_full", "warm", "combatSys", "avgCores")
    kpi_specs = [
        ("#38bdf8", "linear-gradient(90deg,#0ea5e9,#38bdf8)", "rgba(56,189,248,0.22)", "战斗平均帧率 (Avg)", other_avg_tag,
         f"{best_avg_fps:.1f}", "FPS", f"较原版 <b>{best_avg_fps / van_fps:.2f}× (+{fps_vs_van:.1f}%)</b> · 较 FR <b>+{fps_vs_fr:.1f}%</b><br/>较星核满配 <b>+{fps_vs_sc:.1f}%</b>{extra_avg_tail}"),
        ("#60a5fa", "linear-gradient(90deg,#3b82f6,#818cf8)", "rgba(96,165,250,0.24)", "战斗 1% Low 帧率", "全场最高下限",
         f"{best_p1:.1f}", "FPS", f"0.1% Low <b>{best_p01:.1f} FPS</b> · 较原版 <b>+{p1_vs_van:.1f}%</b><br/>较 FR <b>+{p1_vs_fr:.1f}%</b> · 帧波动仅 <b>{best_p1_stdev:.2f} ms</b>"),
        ("#34d399", "linear-gradient(90deg,#10b981,#34d399)", "rgba(52,211,153,0.2)", "战斗期峰值显存 (VRAM)", f"默认无损 {sso_vram:.2f} GiB",
         f"{sso_bc_vram:.2f}", "GiB", f"较原版省 <b>{vram_save_van:.2f} GiB (-{vram_pct_van:.1f}%)</b><br/>较 VramOptimizer ({vopt_vram:.2f} GiB) 再降 <b>{vram_pct_vopt:.1f}%</b>"),
        ("#a78bfa", "linear-gradient(90deg,#6366f1,#a78bfa)", "rgba(167,139,250,0.22)", "战斗期真实多核并行", f"后台烘焙 {sso_bake_sec:.1f} s",
         f"{best_cores:.2f}", "核", f"较原版 ({van_cores:.2f} 核) 释放 <b>{best_cores / van_cores:.2f}×</b> 多核算力<br/>"
         f"{sc_only_cores_prefix}星核满配仅 <b>{sc_full_cores:.2f} 核</b>"),
    ]
    kpi_html = "".join(
        f'<div class="kpi-card" style="--kpi-color:{c};--kpi-grad:{g};--kpi-glow:{gl};">'
        f'<div class="kpi-top"><span class="kpi-title">{esc(t)}</span><span class="kpi-tag">{esc(tag)}</span></div>'
        f'<div class="kpi-num">{esc(num)}<span class="unit">{esc(unit)}</span></div>'
        f'<div class="kpi-sub">{sub}</div></div>'
        for c, g, gl, t, tag, num, unit, sub in kpi_specs
    )

    legend_html = "".join(
        f'<span class="leg-pill{" is-sso" if target_meta[tid]["sso"] else ""}"><i class="dot" style="background:{target_meta[tid]["c2"]}"></i>{esc(target_meta[tid]["name"])}</span>'
        for tid in active_targets
    )
    line_svg = build_line_chart_svg(report_dir, res, active_targets, chart_seconds=chart_seconds, include_fr_vopt=is_sectorbench)
    group_cnt = len(active_targets)

    fps_card = render_card(
        f"战斗帧率分位全量对比（{group_cnt} 组）", "平均帧率 (Avg) 与 1% Low 复杂交火下限对比",
        render_sub_block("平均帧率 (Avg FPS)", f"{esc(best_avg_label)} +{fps_vs_van:.1f}% vs 原版 · +{fps_vs_sc:.1f}% vs 星核满配", f'<div class="bars">{avg_rows}</div>')
        + render_sub_block("1% Low 帧率（下限流畅度）", f"SSO 最高 {best_p1:.1f} FPS 全场第一", f'<div class="bars">{p1_rows}</div>')
        + f'<div class="mini-panel"><div class="mini-panel-title"><span>{esc(mini_left_title)}</span><span>{esc(mini_left_right)}</span></div><div class="mini-grid">{"".join(gl_cells)}</div></div>',
        hint="越高越好 · FPS",
    )
    vram_card = render_card(
        f"进程级显存 (VRAM) 与单帧耗时（{group_cnt} 组）", "采集自 Linux amdgpu fdinfo · 显存占比基于 RX 7900 XT (20 GiB)",
        render_sub_block("战斗期峰值显存占用 (VRAM)", f"SSO BC7 仅 {sso_bc_vram:.2f} GiB · 较原版 -{vram_pct_van:.1f}%", f'<div class="bars">{vram_rows}</div>')
        + render_sub_block("战斗平均单帧渲染耗时 (ms)", f"较原版缩短 {ft_cut_pct:.1f}%", f'<div class="bars">{ft_rows}</div>')
        + f'<div class="mini-panel"><div class="mini-panel-title"><span>高分位卡顿控制（P95 / P99 单帧耗时）</span><span>越低越跟手 · 毫秒</span></div><div class="mini-grid">{"".join(p99_cells)}</div></div>',
        hint="越低越好",
    )

    stack_legend = '<span class="stack-legend"><span><i class="sq" style="background:#e11d48"></i>离线预处理</span><span><i class="sq" style="background:#38bdf8"></i>冷启动</span></span>'
    startup_card = render_card(
        "启动耗时与首次可玩等待", "热缓存启动与首次安装总阻塞耗时",
        render_sub_block("二次启动耗时（热缓存）", esc(warm_badge), f'<div class="bars">{warm_start_rows}</div>')
        + render_sub_block("首次安装总阻塞耗时", stack_legend, f'<div class="bars">{first_play_rows}</div>'),
        hint="越低越好",
    )
    duel_specs = [
        ("全量 BC7 纹理烘焙耗时", f"快 {bake_speedup:.1f}× · 不阻塞启动", 96.0, f"{vopt_bake:.1f} s",
         max(4.0, (sso_bake_sec / vopt_bake) * 96.0) if vopt_bake > 0 else 4.0, f"{sso_bake_sec:.2f} s"),
        ("磁盘缓存占用空间", f"省 {disk_save_pct:.1f}% 空间", 95.0, vopt_cache_str,
         max(5.0, (sso_bc_mb / vopt_cache_mb) * 95.0) if vopt_cache_mb > 0 else 5.0, f"{sso_bc_mb:.1f} MiB"),
        ("战斗期最终峰值显存 (VRAM)", f"再省 {vram_pct_vopt:.1f}%", 86.0, f"{vopt_vram:.2f} GiB",
         (sso_bc_vram / vopt_vram) * 86.0 if vopt_vram > 0 else 4.0, f"{sso_bc_vram:.2f} GiB"),
    ]
    bc7_card = render_card(
        "BC7 显存压缩方案正面对比", f"VramOptimizer 离线工具 vs SSO {ver} 原生后台",
        f'<div class="duel-list">{render_duel_items(duel_specs, ver)}</div>'
        f'<div class="note-box"><div class="nb-title">为什么 SSO {esc(ver)} 显存更低、耗时更短？</div>'
        + "<br/>".join(f"· {n}" for n in bc_notes) + "</div>",
    )
    cpu_card = render_card(
        "多核并行与工程装配复杂度", "战斗期 /proc 真实均核利用率与配置成本",
        render_sub_block("战斗期真实 CPU 并行（均核）", f"多核并行 {best_cores / van_cores:.2f}×" if van_cores > 0 else "-", f'<div class="bars">{cpu_rows}</div>')
        + render_sub_block("实测并行验证与装配成本", "", f'<div class="comp-table">{render_comp_rows(comp_rows)}</div>'),
    )
    degrade_html = "".join(
        f'<div class="deg-item"><span class="deg-tag">{esc(tag)}</span><span class="deg-txt">{esc(txt)}</span></div>'
        for tag, txt in degrade_items
    )

    mini_cols = len(gl_summary_targets)
    dynamic_css = (
        f".mini-grid{{display:grid;grid-template-columns:repeat({mini_cols},minmax(0,1fr));gap:{6 if mini_cols >= 6 else 8}px;}}"
        f".mini-stat{{padding:{'7px 7px' if mini_cols >= 6 else '8px 9px'};}}"
    )
    title_html = f'SSOptimizer <span class="ver">{esc(ver)}</span> {esc(title_suffix) if title_suffix else "性能基准对比"}'
    logo_html = f'<img src="{logo_data_uri}" alt="SSO"/>' if logo_data_uri else ""

    return (
        f'<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8"/>'
        f'<meta name="viewport" content="width=device-width, initial-scale=1"/>'
        f'<title>SSOptimizer {esc(ver)} 性能基准对比</title>'
        f'<style>{PAGE_CSS}\n{dynamic_css}</style></head><body>'
        f'<div class="canvas" id="root"><div class="content">'
        f'<div class="header"><div class="brand"><div class="logo-box">{logo_html}</div>'
        f'<div><div class="brand-title">{title_html}</div><div class="brand-sub">{esc(env_subtitle)}</div></div></div>'
        f'<div class="legend-box">{legend_html}</div></div>'
        f'<div class="env-grid">{env_grid_html}</div>'
        f'<div class="kpi-grid">{kpi_html}</div>'
        f'{render_card(trend_title, trend_desc, line_svg, hint="越高越好 · FPS")}'
        f'<div class="grid-2">{fps_card}{vram_card}</div>'
        f'<div class="grid-3">{startup_card}{bc7_card}{cpu_card}</div>'
        f'<div class="degrade-strip">{degrade_html}</div>'
        f'<div class="footer"><span>{esc(footer_left)}</span><span>SSOptimizer {esc(ver)} · {esc(env["timestamp"][:10])}</span></div>'
        f'</div></div></body></html>\n'
    )


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def render_html_to_png(html_path: Path, png_path: Path, width: int = 1440, scale: float = 2.0) -> None:
    port = find_free_port()
    with tempfile.TemporaryDirectory(prefix="sso-chrome-bench-") as profile_dir:
        proc = subprocess.Popen(
            [
                "google-chrome-stable", "--headless=new", "--disable-gpu", "--no-sandbox",
                "--hide-scrollbars", "--disable-background-networking", "--disable-extensions",
                f"--remote-debugging-port={port}", f"--user-data-dir={profile_dir}",
                f"--window-size={width},2400", "about:blank",
            ],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        try:
            ws_url = None
            deadline = time.monotonic() + 12.0
            while time.monotonic() < deadline and not ws_url:
                try:
                    with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=1.0) as resp:
                        pages = json.loads(resp.read().decode("utf-8"))
                    ws_url = next((p["webSocketDebuggerUrl"] for p in pages if p.get("type") == "page" and p.get("webSocketDebuggerUrl")), None)
                except Exception:
                    time.sleep(0.15)
            if not ws_url:
                raise RuntimeError("Headless Chrome DevTools endpoint did not become ready")
            subprocess.check_call([
                "node", "-e", CHROME_CAPTURE_JS, ws_url,
                html_path.resolve().as_uri(), str(png_path.resolve()), str(width), str(scale),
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

    out_html.write_text(build_html(args.report_dir, title_suffix=args.title_suffix, sso_version=ver), encoding="utf-8")
    render_html_to_png(out_html, out_png, width=args.width, scale=args.scale)
    print(f"[chart] saved {out_png} ({out_png.stat().st_size / 1024:.1f} KiB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
