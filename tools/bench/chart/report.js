"use strict";
const $ = (id) => document.getElementById(id);
const { rows, seconds, window: span, mission, prep, bake } = JSON.parse($("data").textContent);
const poster = new URLSearchParams(location.search).has("poster");
document.body.classList.toggle("print", poster);

const esc = (s) =>
  String(s ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
const validRows = rows.filter((r) => !r.failed);
const failedRows = rows.filter((r) => r.failed);
const vramLabel = validRows.some((r) => r.vramSnapshot) ? "显存占用" : "显存峰值";
const baselineRow = rows.find((r) => r.key === "vanilla");
const baseline = baselineRow && !baselineRow.failed ? baselineRow : null;
const defaults = validRows.find((r) => r.key === "sso");
const bc7 = validRows.find((r) => r.key === "sso_bc");
const modes = [bc7, defaults].filter(Boolean);
const others = validRows.filter((r) => !modes.includes(r));
const highest = (items, key) => items.reduce((a, b) => (a[key] >= b[key] ? a : b));
const fastest = (items, key) => items.reduce((a, b) => (a[key] <= b[key] ? a : b));
const quickest = fastest(validRows, "warm");
const coldRuns = rows.filter((r) => r.cold != null);
const duration = (v) => fmt(v, 2) + " 秒";
// 海报以平均帧率最高的 SSO 配置为主，所有附属指标都来自这一组。
let active = highest(modes.length ? modes : validRows, "avg");
let tab = 0;
const compare = Boolean(baseline && active !== baseline);

function press(id, key, value) {
  $(id)
    .querySelectorAll("button")
    .forEach((btn) => btn.setAttribute("aria-pressed", String(btn.dataset[key] === String(value))));
}

if (modes.length === 2) {
  $("mode").innerHTML = modes
    .map((r, i) => `<button data-mode="${i}">${r === bc7 ? "BC7" : "默认"}</button>`)
    .join("");
} else {
  $("mode").hidden = true;
  $("comp").classList.add("fixed");
}
document.querySelector(".hero").classList.toggle("absolute", !compare);
$("comparison").hidden = !compare;

function metrics() {
  const a = active;
  $("headline").textContent = compare ? "战斗平均帧率达到基线的" : "战斗平均帧率";
  $("ratio").textContent = fmt(compare ? a.avg / baseline.avg : a.avg);
  $("unit").textContent = compare ? "×" : "FPS";
  $("comp").textContent = compare ? "无优化基线  /  " + a.name : a.name;
  if (compare) {
    $("from").textContent = fmt(baseline.avg);
    $("to").textContent = fmt(a.avg);
  }
  const gap = a.warm - quickest.warm;
  const hasVram = a.vram != null;
  const memory = hasVram ? "vram" : "mem";
  const difference = baseline?.[memory] - a[memory];
  const kpis = [
    [
      "1% Low 帧率",
      fmt(a.low),
      "FPS",
      compare && baseline.low > 0
        ? ["相当于基线的", fmt(a.low / baseline.low, 2) + " 倍"]
        : ["0.1% Low", fmt(a.tail) + " FPS"],
    ],
    a.perMinute != null
      ? ["战斗推进速度", fmt(a.speed), "%", ["每分钟推进 ", duration(a.perMinute)]]
      : [
          "战斗 CPU 平均占用",
          fmt(a.core, 2),
          "核",
          compare ? ["基线平均使用", fmt(baseline.core, 2) + " 核"] : ["平均帧时间", fmt(a.ms, 2) + " ms"],
        ],
    [
      hasVram ? "战斗" + vramLabel : "战斗物理内存峰值",
      fmt(a[memory], 2),
      "GiB",
      compare && Number.isFinite(difference)
        ? [difference >= 0 ? "较基线节省" : "较基线多用", fmt(Math.abs(difference), 2) + " GiB"]
        : [a.gpuSnapshot && hasVram ? "开局占用" : "启动峰值", fmt(hasVram ? a.gpu : a.rss, 2) + " GiB"],
    ],
    [
      "二次启动耗时",
      fmt(a.warm, 2),
      "秒",
      validRows.length === 1
        ? ["启动峰值内存", fmt(a.rss, 2) + " GiB"]
        : gap > 0
          ? ["比最快方案多", duration(gap)]
          : ["本轮最快", ""],
      gap > 0,
    ],
  ];
  $("kpis").innerHTML = kpis
    .map(
      ([title, value, unit, [caption, detail], warning]) =>
        `<dl class="kpi"><dt>${title}</dt><dd>${value}<small>${unit}</small></dd><p>${caption}<em class="${warning ? "warn" : ""}">${detail}</em></p></dl>`,
    )
    .join("");
  const other = others.length > 1 && modes.length ? highest(others, "avg") : null;
  const failNote = failedRows.length
    ? ` 未完赛（FAIL）：${failedRows.map((r) => `${r.name}（${r.failReason || "运行失败"}）`).join("；")}。`
    : "";
  $("verdict").textContent =
    `${a.name} 的 1% Low 为 ${fmt(a.low)} FPS。` +
    (other ? `非 SSO 组中，${other.name} 的平均帧率最高，达到 ${fmt(other.avg)} FPS。` : "") +
    failNote;
  const delta = baseline?.warm - a.warm;
  $("startline").textContent =
    a.name +
    " 热启动" +
    (compare
      ? `比基线${delta >= 0 ? "节省" : "多用"} ${duration(Math.abs(delta))}`
      : `用时 ${duration(a.warm)}`) +
    (gap > 0
      ? `，比本轮最快的${quickest.name}多用 ${duration(gap)}。`
      : validRows.length > 1
        ? "，为本轮最快。"
        : "。");
  press("mode", "mode", modes.indexOf(a));
}

function timing() {
  for (const key of ["warm", "first"]) {
    const measured = rows.filter((r) => r[key] != null);
    if (!measured.length) continue;
    const max = highest(measured, key)[key],
      min = fastest(measured, key)[key];
    const items = measured.map((r) => {
      const pre = key === "first" ? r.pre : 0,
        rest = r[key] - pre;
      const color =
        r === active ? r.color : modes.includes(r) ? "#737ab1" : r[key] === min ? "#e6be91" : "#99abc6";
      const title =
        r.name +
        " · " +
        (pre ? "离线 " + duration(pre) + " + " : "") +
        (key === "first" ? "冷启动 " : "热启动 ") +
        duration(rest);
      return `<div class="timing ${r === active ? "active" : ""} ${r[key] === min ? "fastest" : ""}" title="${esc(title)}">
      <span>${r.name}</span><div><i style="width:${(pre / max) * 100}%;background:#697184"></i><i style="width:${(rest / max) * 100}%;background:${color}"></i></div><span>${fmt(r[key], 2)}</span></div>`;
    });
    if (key === "warm") {
      for (const r of failedRows) {
        items.push(
          `<div class="timing failed" title="${esc(r.failReason || "运行失败")}"><span>${r.name}</span><div class="fail-track">${esc(r.failReason || "未完赛")}</div><span class="fail-badge">FAIL</span></div>`,
        );
      }
    }
    $(key).innerHTML = items.join("");
  }
  const first = rows.some((r) => r.first != null);
  $("first-block").hidden = !first;
  document.querySelector(".matrix").classList.toggle("solo", !first);
  if (coldRuns.length) {
    const best = fastest(coldRuns, "cold");
    $("startnote").innerHTML =
      `单看冷启动，<b>${best.name} ${coldRuns.length > 1 ? "最快，" : ""}用时 ${duration(best.cold)}</b>` +
      (active !== best && active.cold != null ? `，${active.name} 用时 ${duration(active.cold)}` : "") +
      "。" +
      (first ? "首次等待计入安装后必需的离线处理时间，后台烘焙不计入等待。" : "") +
      (rows.some((r) => r.first == null) ? "缺少冷启动或离线耗时的配置未计入首次等待。" : "");
  }
}

function compression() {
  const vopt = rows.some((r) => r.vopt);
  $("bc").hidden = !bake;
  if (!bake) return;
  const stages = [["SSO BC7", bake.bakeWallSec, "游戏内后台处理"]];
  if (vopt && prep.vramOptimizerBakeSec != null)
    stages.push(["VramOptimizer", prep.vramOptimizerBakeSec, "启动前离线处理"]);
  $("bake").innerHTML = stages
    .map(
      ([label, value, note]) =>
        `<div>${label}<strong>${fmt(value, 2)} <small>秒</small></strong><p>${note}</p></div>`,
    )
    .join("");
  const cache = (count, mb) =>
    new Intl.NumberFormat("en-US").format(count) +
    " 份 · " +
    (mb >= 1024 ? fmt(mb / 1024, 2) + " GiB" : fmt(mb) + " MiB");
  const details = [["SSO 缓存", cache(bake.bcFileCount, bake.bcTotalMb)]];
  if (vopt && prep.vramOptimizerCacheFiles != null && prep.vramOptimizerCacheMb != null)
    details.push(["VramOptimizer 缓存", cache(prep.vramOptimizerCacheFiles, prep.vramOptimizerCacheMb)]);
  if (defaults?.vram != null && bc7.vram != null)
    details.push([vramLabel + " · 默认 → BC7", fmt(defaults.vram, 2) + " → " + fmt(bc7.vram, 2) + " GiB"]);
  $("extra").innerHTML = details
    .map(([label, value]) => `<div><span>${label}</span><b>${value}</b></div>`)
    .join("");
}

const columns = {
  avg: ["平均帧率", "FPS ↑", 1],
  low: ["1% Low", "FPS ↑", 1],
  tail: ["0.1% Low", "FPS ↑", 1],
  ms: ["平均帧时间", "ms ↓", 2],
  vram: [vramLabel, "GiB ↓", 2],
  speed: [mission.startsWith("sb_") ? "战斗推进速度" : "游戏速度", "% ↑", 1],
  core: ["CPU 占用", "平均核数", 2],
  mem: ["物理内存", "GiB 峰值", 2],
  p95: ["P95", "ms ↓", 2],
  p99: ["P99", "ms ↓", 2],
  jitter: ["标准差", "ms ↓", 2],
  median: ["中位帧率", "FPS ↑", 1],
  gpu: ["启动显存", rows.some((r) => r.gpuSnapshot) ? "GiB" : "GiB 峰值", 2],
  rss: ["启动内存", "GiB 峰值", 2],
};
const groups = [
  ["avg", "speed", "low", "tail", "ms", "vram", "core"],
  ["avg", "median", "ms", "p95", "p99", "jitter"],
  ["vram", "mem", "gpu", "rss", "core", "speed"],
];
function matrix() {
  const selected = poster ? ["avg", "speed", "low", "tail", "ms", "p95", "p99", "vram", "core"] : groups[tab];
  const keys = selected.filter((k) => validRows.some((r) => r[k] != null));
  const best = {};
  const headings = keys
    .map((k) => {
      const [title, unit] = columns[k],
        values = validRows.map((r) => r[k]).filter((v) => v != null);
      if (unit.includes("↑")) best[k] = Math.max(...values);
      if (unit.includes("↓")) best[k] = Math.min(...values);
      return `<th class="${k === "avg" ? "bcol" : ""}">${title}<small>${unit}</small></th>`;
    })
    .join("");
  const body = rows
    .map((r) => {
      if (r.failed) {
        return `<tr class="failed"><td>${r.name}</td><td class="fail-cell" colspan="${keys.length}"><span class="fail-badge">FAIL</span><span class="fail-reason">${esc(r.failReason || "运行失败，未完赛")}</span></td></tr>`;
      }
      const cells = keys
        .map((k) => {
          const value = r[k],
            text = fmt(value, columns[k][2]);
          const style = value != null && value === best[k] ? "best" : modes.includes(r) ? "" : "other";
          const content =
            k === "avg"
              ? `<div class="baritem"><div class="bar" style="width:${(value / best.avg) * 100}%;--color:${modes.includes(r) ? r.color : "#818b9f"}"></div>${text}</div>`
              : text;
          return `<td class="${style}">${content}</td>`;
        })
        .join("");
      return `<tr class="${r === active ? "focus" : ""}"><td>${r.name}</td>${cells}</tr>`;
    })
    .join("");
  $("table").innerHTML =
    `<div class="scroll"><table aria-label="测试配置明细"><thead><tr><th>配置</th>${headings}</tr></thead><tbody>${body}</tbody></table></div>`;
  press("tabs", "tab", tab);
}

const svg = $("trace");
const shown = new Set(validRows);
let frame = -1,
  plot,
  highlight;
const filters = { all: validRows, others };
$("filter").hidden = !modes.length || validRows.length < 3;
document.querySelector("[data-show=pair]").hidden = !compare;
document.querySelector("[data-show=others]").hidden = !others.length;
const legend = document.querySelector(".legend-body");
legend.innerHTML = rows
  .map((r, i) =>
    r.failed
      ? `<button style="--color:${r.color}" class="legend-row failed" data-id="${i}" disabled title="${esc(r.failReason || "未完赛")}"><span class="key"><i></i>${r.name}</span><b class="fail-badge">FAIL</b></button>`
      : `<button style="--color:${r.color}" class="legend-row ${modes.includes(r) ? "primary" : ""}" data-id="${i}"><span class="key"><i></i>${r.name}</span><b>${fmt(r.avg)}</b></button>`,
  )
  .join("");

function updateLegend() {
  for (const btn of legend.children) {
    const r = rows[btn.dataset.id];
    btn.setAttribute("aria-pressed", String(!r.failed && shown.has(r)));
  }
  filters.pair = baseline ? [active, baseline] : [active];
  const selected = Object.keys(filters).find(
    (key) => filters[key].length === shown.size && filters[key].every((r) => shown.has(r)),
  );
  press("filter", "show", selected);
  $("toggle").textContent = `已显示 ${shown.size} / ${validRows.length} 组`;
}

function chart() {
  plot = drawTrace(
    svg,
    validRows.filter((r) => shown.has(r)),
    seconds,
    span,
    active,
    highlight,
  );
  if (frame >= 0) inspect(frame);
}

function inspect(n) {
  frame = Math.min(seconds * 2, Math.max(0, Math.round(n)));
  const x = plot.X(frame / 2);
  const visible = validRows.filter((r) => shown.has(r));
  $("cursor").innerHTML =
    `<path stroke="#afb6c6" opacity=".7" d="M${x} ${plot.top}V${plot.bottom}"/>` +
    visible
      .map(
        (r) =>
          `<circle r="4" fill="${r.color}" stroke="#080a10" stroke-width="1.4" cx="${x}" cy="${plot.Y(r.counts[frame])}"/>`,
      )
      .join("");
  const tip = $("tip");
  tip.hidden = false;
  tip.innerHTML =
    `<b>${fmt(frame / 2)} 秒　 FPS</b>` +
    visible
      .map(
        (r) =>
          `<div style="color:${r.color}"><span>${r.name}</span><b>${fmt(r.counts[frame] / span)}</b></div>`,
      )
      .join("");
  tip.style.top = "8px";
  tip.style.left =
    Math.max(
      0,
      Math.min(
        plot.width - tip.offsetWidth,
        x < (plot.width + plot.left) / 2 ? x + 12 : x - tip.offsetWidth - 12,
      ),
    ) + "px";
}
function hide() {
  frame = -1;
  $("tip").hidden = true;
  $("cursor").replaceChildren();
}
function refresh() {
  highlight = null;
  frame = -1;
  $("tip").hidden = true;
  updateLegend();
  chart();
}
$("mode").onclick = (e) => {
  const button = e.target.closest("button");
  if (!button) return;
  const next = modes[button.dataset.mode];
  if (shown.has(active) && !shown.has(next)) {
    shown.delete(active);
    shown.add(next);
  }
  active = next;
  metrics();
  timing();
  matrix();
  refresh();
};
$("tabs").onclick = (e) => {
  const button = e.target.closest("button");
  if (button) {
    tab = Number(button.dataset.tab);
    matrix();
  }
};
$("filter").onclick = (e) => {
  const button = e.target.closest("button");
  if (!button) return;
  shown.clear();
  filters[button.dataset.show].forEach((r) => shown.add(r));
  refresh();
};
for (const btn of legend.children) {
  const r = rows[btn.dataset.id];
  if (r.failed) continue;
  btn.onclick = () => {
    if (shown.has(r)) {
      if (shown.size === 1) return;
      shown.delete(r);
    } else shown.add(r);
    refresh();
  };
  btn.onpointerenter = (e) => {
    if (e.pointerType === "mouse" && shown.has(r)) {
      highlight = r;
      chart();
    }
  };
  btn.onpointerleave = () => {
    highlight = null;
    chart();
  };
}
function point(e) {
  const x = e.clientX - svg.getBoundingClientRect().left;
  inspect(((x - plot.left) / (plot.right - plot.left)) * seconds * 2);
}
svg.addEventListener("pointermove", point);
svg.addEventListener("pointerdown", point);
svg.addEventListener("pointerleave", (e) => {
  if (e.pointerType === "mouse") hide();
});
svg.addEventListener("blur", hide);
svg.addEventListener("keydown", (e) => {
  if (e.key === "Escape") hide();
  if (["ArrowLeft", "ArrowRight"].includes(e.key)) {
    e.preventDefault();
    inspect(frame < 0 ? 0 : frame + (e.key === "ArrowRight" ? 2 : -2));
  }
});
metrics();
timing();
compression();
matrix();
refresh();
new ResizeObserver(chart).observe(svg);
