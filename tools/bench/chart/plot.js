"use strict";

// 各输出对原始十进制测量值采用一致的四舍五入规则。
const formats = [0, 1, 2].map(
  (digits) =>
    new Intl.NumberFormat("en-US", {
      useGrouping: false,
      minimumFractionDigits: digits,
      maximumFractionDigits: digits,
    }),
);
const fmt = (value, digits = 1) => (value == null ? "—" : formats[digits].format(value));

// 计数序列每半秒一个点，纵轴和交互游标共用同一套坐标变换。
function drawTrace(svg, series, seconds, span, active, highlight, dual = false) {
  const width = svg.clientWidth,
    height = svg.clientHeight;
  const compact = width < 550;
  const spark = svg.classList.contains("spark");
  const peak = Math.max(...series.map((r) => r.counts.reduce((a, b) => Math.max(a, b), 0))) / span;
  const unit = 10 ** Math.floor(Math.log10(Math.max(1, peak / 4)));
  const step = unit * [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10].find((x) => 4 * x * unit >= peak);
  const left = spark ? 1 : dual ? 60 : compact ? 33 : 42,
    right = width - (spark ? 1 : dual ? 30 : compact ? 18 : 20),
    top = spark ? 3 : dual ? 28 : 16,
    bottom = height - (spark ? 1 : dual ? 46 : 31);
  const X = (sec) => left + (sec / seconds) * (right - left);
  const Y = (count) => bottom - ((count / span) * (bottom - top)) / (spark ? peak : step * 4);
  const text = (x, y, align, t) => `<text x="${x}" y="${y}" text-anchor="${align}">${t}</text>`;
  let output = "";
  for (let i = 0; !spark && i <= 4; i++) {
    const y = Y(i * step * span);
    output +=
      `<path d="M${left} ${y}H${right}" stroke="${i ? "#303b51" : "#454a54"}" ${i ? 'stroke-dasharray="3 5"' : ""}/>` +
      text(left - (dual ? 18 : 10), y + (dual ? 7 : 4), "end", i * step);
  }
  const spacing = seconds / (dual || compact ? 5 : 9);
  const quantum = spacing < 5 ? 1 : spacing < 60 ? 5 : 10;
  const tick = Math.max(1, Math.round(spacing / quantum) * quantum);
  const labelY = height - (dual ? 12 : 5);
  if (!spark) {
    for (let s = 0; s < seconds - tick / 2; s += tick) output += text(X(s), labelY, "middle", s + "s");
    output += text(X(seconds), labelY, "middle", seconds + "s");
  }
  const order = series.filter((r) => r !== active).reverse();
  if (series.includes(active)) order.push(active);
  const focus = order.at(-1);
  const isSSO = (r) => r.key === "sso" || r.key === "sso_bc";
  for (const r of order) {
    const path = r.counts
      .map((count, j) => (j ? "L" : "M") + X(j / 2).toFixed(2) + " " + Y(count).toFixed(2))
      .join("");
    if (r === focus && isSSO(r)) {
      const gradient = svg.id + "-under";
      output += `<defs><linearGradient id="${gradient}" x2="0" y2="1"><stop stop-color="${r.color}" stop-opacity=".14"/><stop offset="1" stop-color="${r.color}" stop-opacity="0"/></linearGradient></defs><path d="${path}L${right} ${bottom}H${left}Z" fill="url(#${gradient})"/>`;
    }
    const weight = r === active ? 2.75 : isSSO(r) || !isSSO(focus) ? 2 : 1.55;
    const opacity = highlight && highlight !== r ? 0.15 : dual || r === active ? 1 : isSSO(r) ? 0.82 : 0.9;
    output += `<path fill="none" stroke-linejoin="round" stroke-linecap="round" stroke-width="${spark ? weight * 0.82 : dual ? weight * 1.2 : weight}" opacity="${opacity}" stroke="${r.color}" d="${path}"/>`;
  }
  svg.innerHTML = output + (dual ? "" : '<g id="cursor"></g>');
  return { X, Y, left, right, top, bottom, width };
}
