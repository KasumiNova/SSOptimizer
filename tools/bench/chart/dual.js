"use strict";

const devices = JSON.parse(document.getElementById("data").textContent);
const start = document.querySelector(".start");
const perf = document.querySelector(".perf");
const targets = new Map();
const esc = (text) =>
  text.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;");
const comparable = (r) => r && !r.failed && !r.gpuMismatch;
const ratio = (value, ref) => (ref > 0 ? fmt(value / ref, 2) + "×" : "—");
const missing = (r) => (!r ? "—" : r.failed ? "未完赛" : "显卡不符");
const maxBy = (rows, key) => rows.reduce((a, b) => (!a || b[key] > a[key] ? b : a), null);
const swatch = (row) => `<i style="background:${row.color}"></i>`;

function icon(kind) {
  const shape = /核显|集显|igpu|iris/i.test(kind)
    ? "M8 7h16v14H8z M12 11h8v6h-8z M12 3v4 M20 3v4 M12 21v4 M20 21v4 M4 11h4 M4 17h4 M24 11h4 M24 17h4"
    : /笔记|laptop/i.test(kind)
      ? "M4 4h24v16H4z M2 24h28"
      : "M2 3h28v18H2z M16 21v5 M9 26h14";
  return `<svg width="32" height="29" viewBox="0 0 32 29" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true"><path d="${shape}"/></svg>`;
}

function overview(d, i) {
  const { bc, base, rival } = d;
  // 首屏颜色区分对照类型。明细按具体方案配色，原始曲线数据共用。
  const compare = rival ? [{ ...rival, color: "var(--rival)" }, base] : [base];
  const fps = compare.map(
    (r) =>
      `<div class="ref"><span>${comparable(r) ? swatch(r) : '<i class="blank"></i>'}${r.name}</span>${
        comparable(r)
          ? `<span>${fmt(r.avg)}</span><b>${ratio(bc.avg, r.avg)}</b>`
          : `<span class="missing">${missing(r)}</span>`
      }</div>`,
  );
  document.querySelector(".hero .columns").insertAdjacentHTML(
    "beforeend",
    `
    <article>
      <h3>${icon(d.kind)}${d.kind}</h3>
      <p class="machine">${d.cpu} · ${d.gpu}</p>
      <div class="fps">${fmt(bc.avg)}<small>FPS</small></div>
      <svg class="spark" id="trend-${i}" role="img" aria-label="${d.kind}对照帧率趋势"></svg>
      ${fps.join("")}
    </article>`,
  );
  drawTrace(
    document.getElementById("trend-" + i),
    [bc, ...compare.filter(comparable)],
    d.seconds,
    d.window,
    bc,
    null,
    true,
  );

  const timers = compare.map(
    (r) =>
      `<div class="ref"><span>${r.name}</span>${
        comparable(r)
          ? `<span>${fmt(r.perMinute, 2)} 秒</span><span>${fmt(r.speed)}%</span>`
          : `<span class="missing">${missing(r)}</span>`
      }</div>`,
  );
  document.querySelector(".speed .columns").insertAdjacentHTML(
    "beforeend",
    `
    <article>
      <h3>${d.kind}</h3>
      <div class="timer">${fmt(bc.perMinute, 2)}<small>秒</small><b>${fmt(bc.speed)}%</b></div>
      <div class="track"><span style="width:${(100 * bc.perMinute) / 60}%"></span></div>
      ${timers.join("")}
    </article>`,
  );
}

function battle(d, i) {
  const section = document.getElementById("battle").content.firstElementChild.cloneNode(true);
  section.querySelector("h2").innerHTML = `<em>0${i + 1}</em>${d.kind} <span>${d.gpu}</span>`;
  section.querySelector(".heading p").innerHTML = `${d.os}　·　${d.mods} 个基础模组`;
  const vram = d.videoMemory ? `　·　${d.videoMemory / 1024} GiB 显存` : "";
  section.querySelector(".specs p").innerHTML = d.cpu + vram;
  const mem = !d.hasVram ? "内存峰值" : d.memoryNote ? "显存读数" : "显存峰值";
  section.querySelector(".mem-col").innerHTML = `${mem}<small>${d.hasVram ? "" : "RSS "}GiB ↓</small>`;
  const notes = [];
  if (d.memoryNote) notes.push(d.memoryNote);
  // 异卡实测单独保留，不能把它画成该平台的一条曲线。
  const rows = [...d.valid, ...d.rows.filter((r) => !comparable(r))];
  section.querySelector("tbody").innerHTML = rows
    .map((r) => {
      if (r.failed) {
        const reason = r.markedFail ? `测试者标注「${esc(r.failReason)}」` : esc(r.failReason);
        return `<tr class="failed"><td>${r.name}</td><td colspan="6">未完赛　${reason}</td></tr>`;
      }
      if (r.gpuMismatch) {
        notes.push(`* ${r.name} 实际使用 ${esc(r.actualGpu)}，仅列实测值，不参与该平台对比。`);
      }
      return `<tr class="${r.key}${r.gpuMismatch ? " mismatch" : ""}" ${comparable(r) ? "data-plotted" : ""}>
      <td>${comparable(r) ? swatch(r) : ""}${r.name}${r.gpuMismatch ? " *" : ""}</td>
      <td>${fmt(r.avg)}</td><td>${fmt(r.speed)}%</td><td>${fmt(r.low)}</td><td>${fmt(r.tail)}</td>
      <td>${fmt(r.p99, 2)}</td><td>${fmt(d.hasVram ? r.vram : r.mem, 2)}</td></tr>`;
    })
    .join("");
  section.querySelector(".notes").innerHTML = notes.map((note) => `<p>${note}</p>`).join("");
  start.before(section);
  const svg = section.querySelector(".chart");
  svg.id = "trace-" + i;
  svg.setAttribute("aria-label", d.kind + "战斗帧率曲线");
  drawTrace(svg, d.valid, d.seconds, d.window, d.bc, null, true);
}

for (const [i, d] of devices.entries()) {
  for (const row of d.rows) targets.set(row.key, row.name);
  d.byKey = new Map(d.rows.map((r) => [r.key, r]));
  d.bc = d.byKey.get("sso_bc");
  d.base = d.byKey.get("vanilla");
  if (devices.length === 3 && fmt(d.bc.avg).length > 4)
    document.querySelector(".hero").classList.add("wide-fps");
  d.valid = d.rows.filter(comparable);
  const alternatives = d.valid.filter((r) => !["sso_bc", "sso", "vanilla"].includes(r.key));
  d.rival = maxBy(alternatives, "avg");
  d.topScore = maxBy(alternatives, "perf");
  d.peak = maxBy(d.valid, "perf").perf;
  d.fastest = Math.min(...d.valid.map((r) => r.warm));
  d.first = Math.min(...d.valid.filter((r) => r.first != null).map((r) => r.first));
  overview(d, i);
  battle(d, i);
}

document.querySelector(".legend .rival").hidden = !devices.some((d) => d.rival);
document.querySelector(".legend .base").hidden = !devices.some((d) => comparable(d.base));
const each = (fn) => devices.map(fn).join("");
const matrix = (cells) =>
  Array.from(
    targets,
    ([key, name]) => `<tr class="${key}"><td>${name}</td>${each((d) => cells(d, d.byKey.get(key)))}</tr>`,
  ).join("");
const group = (span) => each((d) => `<th class="split" colspan="${span}">${d.kind}</th>`);
perf.querySelector("colgroup").innerHTML = '<col class="name">' + each(() => "<col>");
perf.querySelector("thead").innerHTML = `<tr><th>测试方案</th>${group(1)}</tr>`;
perf.querySelector("tbody").innerHTML = matrix((d, r) =>
  comparable(r)
    ? `<td class="split"><div class="score"><span style="width:${d.peak ? (100 * r.perf) / d.peak : 0}%"></span></div>${fmt(r.perf)}</td>`
    : `<td class="split missing">${missing(r)}</td>`,
);
const scoreRatio = (name, key) =>
  `<tr><td>${name}</td>${each(
    (d) => `<td class="split">${comparable(d[key]) ? ratio(d.bc.perf, d[key].perf) : "—"}</td>`,
  )}</tr>`;
perf.querySelector("tfoot").innerHTML =
  (devices.some((d) => d.topScore) ? scoreRatio("SSO / 其他最高分", "topScore") : "") +
  scoreRatio("SSO / 无优化基线", "base");
perf.querySelector(".caption").textContent =
  "每列最长的条形代表该平台最高分。指数倍率仅用于比较综合得分，实际帧率见下表。";

start.querySelector("colgroup").innerHTML = '<col class="name">' + each(() => "<col><col>");
start.querySelector("thead").innerHTML =
  `<tr><th rowspan="2">测试方案</th>${group(2)}</tr>` +
  `<tr>${each(() => '<th class="split">首次等待</th><th>二次启动</th>')} </tr>`;
start.querySelector("tbody").innerHTML = matrix((d, r) => {
  if (!r || r.gpuMismatch || (r.failed && r.first == null))
    return `<td class="split missing" colspan="2">${missing(r)}</td>`;
  return `<td class="split ${comparable(r) && r.first === d.first ? "best" : ""}">${fmt(r.first, 2)}</td>
    <td class="${r.warm === d.fastest ? "best" : ""}">${r.failed ? "未完赛" : fmt(r.warm, 2)}</td>`;
});
start.querySelector("tfoot").innerHTML = `<tr><td>SSO 二次启动</td>${each((d) => {
  const delta = d.bc.warm - d.fastest;
  return `<td class="split" colspan="2">${delta < 0.005 ? "本组最快" : "比最快多 " + fmt(delta, 2) + " 秒"}</td>`;
})}</tr>`;
const bake = devices.filter((d) => d.bake).map((d) => `${d.kind} ${fmt(d.bake.bakeWallSec)} 秒`);
start.querySelector(".caption").innerHTML =
  (bake.length ? `SSO BC7 的后台纹理压缩不计入首次等待。${bake.join("，")}。` : "") +
  (devices.some((d) => d.valid.some((r) => r.first == null))
    ? "未记录冷启动或离线预处理耗时的方案以 — 表示。"
    : "");
