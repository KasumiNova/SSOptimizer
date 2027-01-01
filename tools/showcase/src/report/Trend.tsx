import type { TargetedPointerEvent } from 'preact';
import { useMemo, useState } from 'preact/hooks';
import type { Result, Series } from './metrics';
import { fmt, scaleMax } from './metrics';
import bench from '../data/bench.json';

export const colors: Record<string, string> = {
  sso_bc: '#81bdff',
  fr: '#70dcbb',
  ct_fr_vopt_hn: '#efbb75',
  starcore_full_zink: '#c59af8',
  fr_vopt: '#f58fa7',
  vanilla: '#acb6c9',
};

export function Trend({ lines, rows }: { lines: Series; rows: Result[] }) {
  const [hidden, setHidden] = useState<string[]>([]);
  const [cursor, setCursor] = useState<number | null>(null);
  const [hover, setHover] = useState<number | null>(null);
  const [focus, setFocus] = useState<string | null>(null);
  const point = cursor ?? hover;
  const last = lines.sso_bc!.length - 1;
  const active = useMemo(() => rows.filter((row) => !hidden.includes(row.key)), [rows, hidden]);
  const max = useMemo(() => scaleMax(active.map((row) => lines[row.key]!)), [lines, active]);
  const y = (count: number) => 100 - (count * 100) / (bench.window * max);
  const paths = useMemo(
    () =>
      active
        .map((row) => ({
          key: row.key,
          d: 'M' + lines[row.key]!.map((count, i) => i + ',' + fmt(y(count), 2)).join(' '),
        }))
        .reverse(),
    [lines, active, max],
  );
  const time = point === null ? undefined : (point * bench.seconds) / last;
  const x = point === null ? 0 : (100 * point) / last;

  function indexAt(e: TargetedPointerEvent<HTMLInputElement>) {
    const rect = e.currentTarget.getBoundingClientRect();
    return Math.round(last * Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width)));
  }
  function toggle(key: string) {
    if (hidden.includes(key)) setHidden(hidden.filter((k) => k !== key));
    else if (active.length > 1) setHidden([...hidden, key]);
  }
  function describe(tick: number) {
    return (
      fmt((tick * bench.seconds) / last) +
      ' 秒，' +
      active.map((row) => row.name + ' ' + fmt(lines[row.key]![tick] / bench.window) + ' FPS').join('，')
    );
  }
  return (
    <section class="trend" aria-label="实测帧率变化">
      <div class="plot-title">
        <h3>
          帧率变化 <small>FPS</small>
        </h3>
        {cursor !== null ? (
          <button
            class="read-time"
            onClick={() => {
              setCursor(null);
              setHover(null);
            }}
          >
            {fmt((cursor * bench.seconds) / last)} 秒 · 回到均值
          </button>
        ) : (
          <span>{time !== undefined ? fmt(time) + ' 秒 · 单击固定' : bench.window + ' 秒滑动平均'}</span>
        )}
      </div>
      <div class="plot">
        {[0, 1, 2, 3, 4].map((i) => (
          <span key={i} class="grid-line" style={{ top: i * 25 + '%' }}>
            <span>{(max * (4 - i)) / 4}</span>
          </span>
        ))}
        {[0, 1, 2, 3, 4, 5].map((i) => (
          <span key={i} class="time-tick" style={{ left: i * 20 + '%' }}>
            {(bench.seconds * i) / 5}s
          </span>
        ))}
        <svg viewBox={'0 0 ' + last + ' 100'} preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient id="trace-light" x2="0" y2="1">
              <stop stop-color={colors.sso_bc} stop-opacity=".14" />
              <stop offset="1" stop-color={colors.sso_bc} stop-opacity="0" />
            </linearGradient>
          </defs>
          {paths.map(({ key, d }) => (
            <g key={key} opacity={focus && focus !== key && !hidden.includes(focus) ? 0.24 : 1}>
              {key === 'sso_bc' && <path d={d + 'V100H0Z'} fill="url(#trace-light)" />}
              <path
                d={d}
                fill="none"
                stroke={colors[key]}
                stroke-width={focus === key ? 2.6 : key === 'sso_bc' ? 2 : 1.45}
                vector-effect="non-scaling-stroke"
                stroke-linejoin="round"
              />
            </g>
          ))}
        </svg>
        {point !== null && (
          <div class="cursor" style={{ left: x + '%' }} aria-hidden="true">
            {active.map((row) => (
              <i
                key={row.key}
                style={{ top: y(lines[row.key]![point]) + '%', background: colors[row.key] }}
              />
            ))}
          </div>
        )}
        <input
          type="range"
          min={0}
          max={last}
          step={1}
          value={cursor ?? 0}
          aria-label="查看各方案在指定时刻的帧率"
          aria-valuetext={point === null ? '全程均值，按方向键选择时刻' : describe(point)}
          onPointerDown={(e) => {
            if (e.button === 0) {
              setCursor(indexAt(e));
              setHover(null);
            }
          }}
          onPointerMove={(e) => {
            if (e.pointerType === 'mouse' && e.buttons === 0 && cursor === null) setHover(indexAt(e));
          }}
          onPointerLeave={() => setHover(null)}
          onInput={(e) => {
            setHover(null);
            setCursor(e.currentTarget.valueAsNumber);
          }}
          onKeyDown={(e) => {
            if (e.key === 'Home' || (e.key === 'ArrowLeft' && cursor === null)) setCursor(0);
            setHover(null);
          }}
        />
      </div>
      <div class="series" role="group" aria-label="显示或隐藏曲线">
        {rows.map((row) => {
          const shown = !hidden.includes(row.key);
          return (
            <button
              key={row.key}
              aria-pressed={shown}
              aria-disabled={shown && active.length === 1}
              onClick={() => toggle(row.key)}
              onPointerEnter={() => setFocus(row.key)}
              onPointerLeave={() => setFocus(null)}
              onFocus={() => setFocus(row.key)}
              onBlur={() => setFocus(null)}
              style={{ '--series': colors[row.key] }}
            >
              <i />
              {row.name}
              <b>
                {!shown ? '—' : fmt(point === null ? row.avg : lines[row.key]![point] / bench.window)}
              </b>
            </button>
          );
        })}
      </div>
      <div class="instructions">
        <span>
          点选方案切换曲线，<span class="mouse-hint">移动指针或按方向键</span>
          <span class="touch-hint">拖动曲线图</span>查看各时刻的帧率。
        </span>
        <button
          onClick={() => {
            setHidden([]);
            setCursor(null);
            setHover(null);
            setFocus(null);
          }}
          disabled={hidden.length === 0 && cursor === null}
        >
          重置图表
        </button>
      </div>
    </section>
  );
}
