"use strict";

const devices = JSON.parse(document.getElementById("data").textContent);
const arrow =
  '<svg width="42" height="26" viewBox="0 0 42 26" fill="none" stroke="currentColor" stroke-width="2.4"><path d="M1 13H39M28 2L39 13L28 24"/></svg>';
const icons = ["M4 4h24v16H4z M2 24h28", "M2 3h28v18H2z M16 21v5 M9 26h14"];
const start = document.querySelector(".start");
const targets = new Map();

function speedBar(row) {
  return `<div class="bar ${row.key}"><span>${row.name}</span>
    <div class="track"><div style="width:${row.speed}%"></div></div><strong>${fmt(row.speed)}%</strong></div>`;
}

for (const [i, d] of devices.entries()) {
  d.byKey = new Map(d.rows.map((r) => [r.key, r]));
  for (const r of d.rows) targets.set(r.key, r.name);
  const base = d.byKey.get("vanilla"),
    bc = d.byKey.get("sso_bc");
  d.fastest = d.rows.reduce((a, b) => (a.warm <= b.warm ? a : b));
  d.longest = Math.max(...d.rows.map((r) => r.warm));
  d.gap = bc.warm - d.fastest.warm;
  document.querySelector(".hero .pair").insertAdjacentHTML(
    "beforeend",
    `
    <article>
      <div class="equipment">
        <svg width="31" height="29" viewBox="0 0 32 29" fill="none" stroke="currentColor" stroke-linejoin="round" stroke-linecap="round" stroke-width="2.1"><path d="${icons[i]}"/></svg>
        ${d.kind}<span>${d.mods} 个模组</span>
      </div>
      <div class="machine">${d.cpu} <i>·</i> ${d.gpu}</div>
      <div class="ratio">${fmt(bc.avg / base.avg)}<em>×</em></div>
      <div class="rate">${fmt(base.avg)} ${arrow} <b>${fmt(bc.avg)}</b> <small>FPS</small></div>
    </article>`,
  );
  document.querySelector(".speed .pair").insertAdjacentHTML(
    "beforeend",
    `
    <article><h4>${d.kind}</h4>
      <div class="rate timer">${fmt(base.perMinute, 2)} ${arrow} <b>${fmt(bc.perMinute, 2)}</b><small>秒</small></div>
      ${speedBar(base)}${speedBar(bc)}
    </article>`,
  );

  const section = document.getElementById("battle").content.firstElementChild.cloneNode(true);
  section.querySelector("h2").innerHTML = `${d.kind}<i> / </i>${d.cpu}`;
  section.querySelector(".heading span").innerHTML = `${d.os}　·　${d.mods} 个模组`;
  section.querySelector(".specs p").innerHTML =
    d.gpu + (d.videoMemory ? `　·　${d.videoMemory / 1024} GiB 显存` : "");
  section.querySelector("tbody").innerHTML = d.rows
    .map(
      (r) => `<tr class="${r.key}">
    <td><i style="background:${r.color}"></i>${r.name}</td>
    <td>${fmt(r.avg)}</td><td>${fmt(r.speed)}%</td><td>${fmt(r.low)}</td><td>${fmt(r.tail)}</td>
    <td>${fmt(r.p99, 2)}</td><td>${fmt(r.vram, 2)}</td></tr>`,
    )
    .join("");
  start.before(section);
  const svg = section.querySelector("svg");
  svg.id = "trace-" + i;
  svg.setAttribute("aria-label", d.kind + "战斗帧率曲线");
  drawTrace(svg, d.rows, d.seconds, d.window, bc, null, true);
}

// 两份报告可以包含不同的参测方案，按测试组标识对齐，缺失的测量不视为零。
function timings(d, key) {
  const r = d.byKey.get(key);
  const first = `<td class="split">${fmt(r?.first, 2)}</td>`;
  if (!r) return first + "<td>—</td>";
  const best = r.warm === d.fastest.warm;
  return (
    first +
    `<td class="warm ${best ? "best" : ""}"><div><span style="width:${(100 * r.warm) / d.longest}%"></span></div>${fmt(r.warm, 2)}</td>`
  );
}
start.querySelector("tbody").innerHTML = Array.from(
  targets,
  ([key, name]) => `<tr class="${key}"><td>${name}</td>${devices.map((d) => timings(d, key)).join("")}</tr>`,
).join("");

const [a, b] = devices;
const gap = (d) => `<b>${fmt(d.gap, 2)} 秒</b>`;
document.getElementById("summary").innerHTML =
  a.fastest.key === b.fastest.key && a.gap && b.gap
    ? `两台设备上，${a.fastest.name}的二次启动都最快。SSO BC7 分别多用 ${gap(a)} 和 ${gap(b)}。`
    : devices
        .map((d) =>
          d.gap
            ? `${d.kind}上，SSO BC7 比最快的${d.fastest.name}多用 ${gap(d)}。`
            : `${d.kind}上，SSO BC7 二次启动最快。`,
        )
        .join("");
const bake = devices.filter((d) => d.bake).map((d) => `${d.kind}用时 ${fmt(d.bake.bakeWallSec)} 秒`);
start.querySelector(".fine").innerHTML =
  "首次等待含离线预处理和冷启动。二次启动使用已有缓存，条形长度按各设备最长耗时缩放。" +
  (bake.length ? `<br>SSO BC7 在后台压缩纹理，${bake.join("，")}，不计入等待时间。` : "");
