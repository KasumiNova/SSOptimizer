import { useEffect, useMemo, useRef, useState, type PointerEvent, type ReactNode } from 'react';
import { Activity, ChevronDown, MousePointer2, Timer, Undo2, X, Table2 } from 'lucide-react';
import { useProfile, useText } from '../workspace';
import type { TimelineResponse, WindowDto } from '../types/protocol';
import type { FrameChart, FramePoint } from '../types/frameChart';
import { absoluteWeight, sourceLabel } from '../utils/sampleSources';
import { activeFrame } from '../utils/frameTrends';
import { clock, formatNsToMs, formatPct } from '../utils/format';
import { Choice, Empty, Hint, IconButton, Pending, Sheet } from './ui';
import '../styles/timeline.css';

interface Row {
  start: number;
  end: number;
  frame?: FramePoint;
  value: number | null;
  amount?: string | null;
  gcNs?: number;
  active?: boolean;
  fps?: number;
  advance?: number;
  render?: number;
}
type Mode = 'duration' | 'fps';
type Smoothing = 'auto' | '100' | '500' | '1000';
interface Props {
  chart: FrameChart | null | undefined;
  history: TimelineResponse | null | undefined;
}

// Each trailing window ends at a recorded frame. A frame contributes its
// entire duration when its end is in the window, so FPS = count / total time.
// Paused / partial frames never become FPS points. Missing phases leave a gap.
function series(chart: Props['chart'], history: Props['history'], mode: Mode, smoothing: Smoothing) {
  const rows: Row[] = [];
  let max = 0,
    peakFps = 0;
  const spanMs = chart ? (Number(chart.window.endNs) - Number(chart.window.startNs)) / 1e6 : 0;
  const windowMs =
    smoothing === 'auto' ? (spanMs >= 10000 ? 500 : spanMs >= 2000 ? 100 : 0) : Number(smoothing);
  let advance = 0,
    render = 0,
    advanceBase = 0,
    renderBase = 0;
  if (chart) {
    let first = 0,
      frames = 0,
      elapsed = 0;
    let logicNs = 0,
      renderNs = 0,
      logicTime = 0,
      renderTime = 0;
    function accumulate(row: Row, sign: 1 | -1) {
      const duration = sign * (row.end - row.start);
      if (row.active) {
        elapsed += duration;
        frames += sign;
      }
      if (row.frame?.advanceNs != null) {
        logicNs += sign * row.frame.advanceNs;
        logicTime += duration;
      }
      if (row.frame?.renderNs != null) {
        renderNs += sign * row.frame.renderNs;
        renderTime += duration;
      }
    }
    for (const frame of chart.frames) {
      const start = Number(frame.startNs),
        end = Number(frame.endNs);
      const duration = end - start;
      const value = mode === 'fps' ? 1e9 / duration : duration / 1e6;
      max = Math.max(max, value);
      const row: Row = { start, end, frame, value, active: activeFrame(frame, chart.window) };
      while (first < rows.length && rows[first].end <= end - windowMs * 1e6) {
        accumulate(rows[first++], -1);
      }
      accumulate(row, 1);
      if (row.active) {
        row.fps = (frames * 1e9) / elapsed;
        peakFps = Math.max(peakFps, row.fps);
      }
      if (frame.advanceNs != null) {
        advance += frame.advanceNs;
        advanceBase += duration;
        row.advance = logicNs / logicTime;
      }
      if (frame.renderNs != null) {
        render += frame.renderNs;
        renderBase += duration;
        row.render = renderNs / renderTime;
      }
      rows.push(row);
    }
  } else if (history) {
    const total = history.buckets.reduce((n, p) => n + p.weight, 0);
    for (const b of history.buckets) {
      const value = total ? (100 * b.weight) / total : null;
      max = Math.max(max, value ?? 0);
      rows.push({
        start: Number(b.start_ns),
        end: Number(b.end_ns),
        value,
        amount: absoluteWeight(history.unit, b.weight),
        gcNs: Number(b.gc_pause_ns),
      });
    }
  }
  // Use two significant digits for the ceiling so a single slow frame does
  // not waste up to half the plot on empty space.
  const axisMax = (peak: number) => {
    const unit = peak > 0 ? 10 ** (Math.floor(Math.log10(peak)) - 1) : 1;
    return Math.max(1, Math.ceil(peak / unit)) * unit;
  };
  return {
    rows,
    windowMs,
    max: axisMax(mode === 'fps' ? Math.max(max, peakFps) : max),
    fpsMax: peakFps ? axisMax(peakFps) : 0,
    measured: max > 0,
    advance: advanceBase ? advance / advanceBase : null,
    render: renderBase ? render / renderBase : null,
  };
}

function phase(ns: number | null, duration: number) {
  return ns === null ? '—' : formatNsToMs(ns) + ' · ' + formatPct(ns / duration, 1);
}

export function TimelineView({ chart, history }: Props) {
  const { t, d } = useText();
  const { rec, sel, change, back } = useProfile();
  const [mode, setMode] = useState<Mode>('duration');
  const [smoothing, smooth] = useState<Smoothing>('auto');
  const [hidden, toggle] = useState<string[]>([]);
  const [table, show] = useState(false);
  const [fold, hide] = useState(false);
  const framed = rec.capabilities.frames !== 'unavailable';
  const data = framed ? chart : history;
  const source = rec.summary.sampleSources.find((s) => s.eventType === sel.eventType);
  const line = useMemo(() => series(chart, history, mode, smoothing), [chart, history, mode, smoothing]);
  const reset = () => change({ window: null });
  const selection = (
    <>
      {back && <IconButton label={d.controls.backSelection} icon={Undo2} onClick={back} />}
      {sel.window && (
        <Hint label={t('重置时间范围 · 也可右键时间轴', 'Reset range · or right-click the timeline')}>
          <button className="selection" aria-label={d.controls.resetWindow} onClick={reset}>
            <Timer />
            {clock(sel.window.startNs, 3)} – {clock(sel.window.endNs, 3)}
            <X />
          </button>
        </Hint>
      )}
    </>
  );
  if (!data)
    return (
      <div className={'timeline timeline-loading' + (fold ? ' folded' : '')}>
        {data === null && <div className="row">{selection}</div>}
        <Pending failed={data === null} />
      </div>
    );
  const { rows, advance, render, measured } = line;
  const win = data.window;
  const start = Number(win.startNs),
    end = Number(win.endNs),
    duration = end - start;
  const decimals =
    duration < 1e4
      ? 9
      : duration < 1e7
        ? 6
        : duration < 1e9
          ? 4
          : duration < 10e9
            ? 2
            : duration < 60e9
              ? 1
              : 0;
  const detail = (v: number) => clock(v, Math.max(decimals, 3));
  const time = (r: Row) => detail(r.start) + ' – ' + detail(r.end);
  const gc = chart ? chart.pauses.length > 0 : rows.some((r) => r.gcNs);
  const phases = advance !== null || render !== null;
  const stages =
    (advance !== null && !hidden.includes('advance')) || (render !== null && !hidden.includes('render'));
  const fps = line.fpsMax > 0 && !hidden.includes('fps');
  const secondAxis = fps && mode === 'duration';
  const trend = t('FPS 趋势', 'FPS trend');
  const interval = line.windowMs ? line.windowMs + ' ms' : t('逐帧', 'Per frame');
  const trendInfo = t(
    '趋势按帧结束时间向前滚动。FPS 为窗口内完整活动帧数 ÷ 这些帧的总耗时。自动窗口随选区从 500 ms 缩至 100 ms 和逐帧。',
    'Trends look back from each frame end. FPS is complete active frames divided by their total duration. Auto scales from 500 ms to 100 ms to individual frames as you zoom.',
  );
  const gcName = t('GC 停顿', 'GC pauses');
  const logic = t('逻辑', 'Logic'),
    paint = t('渲染', 'Render');
  const label = t('逐帧耗时', 'Frame time'),
    profile = (source ? sourceLabel(source, t) : d.controls.event) + t('占比', ' share');
  const unit = framed ? (mode === 'duration' ? ' ms' : ' FPS') : '%';
  const labelRatio = t(
    '主线程阶段时长 ÷ 有该阶段记录的帧总耗时。图例为选区占比，下方两条线按趋势窗口计算，色带表示差距。',
    'Main-thread phase time / total duration of frames recording that phase. The legend covers the selection. The lower lines use the trend window, with the gap shaded.',
  );
  const column = (key: string, title: string, tone: string, share?: number | null) => (
    <Hint label={key === 'fps' ? trendInfo : share != null ? labelRatio : gcName}>
      <button
        className={'legend ' + tone}
        aria-pressed={!hidden.includes(key)}
        onClick={() => toggle((h) => (h.includes(key) ? h.filter((k) => k !== key) : [...h, key]))}
      >
        <i />
        {title}
        {share != null && <b>{formatPct(share, 1)}</b>}
      </button>
    </Hint>
  );
  function select(a: number, z: number) {
    const startNs = String(Math.max(a, start)),
      endNs = String(Math.min(z, end));
    if (Number(startNs) < Number(endNs) && (startNs !== win.startNs || endNs !== win.endNs)) {
      change({ window: { startNs, endNs } });
    }
    show(false);
  }
  return (
    <section
      className="timeline"
      onContextMenu={(event) => {
        if (!sel.window || event.defaultPrevented || !event.currentTarget.contains(event.target as Node))
          return;
        event.preventDefault();
        reset();
      }}
    >
      <div className="line timeline-title">
        <button className="heading" aria-expanded={!fold} onClick={() => hide(!fold)}>
          <Activity />
          {d.tabs.timeline}
          <ChevronDown className="chevron" />
        </button>
        <div className="row legends">
          {framed ? (
            <Choice
              className="frame-mode"
              label={t('帧指标', 'Frame metric')}
              value={mode}
              options={
                [
                  ['duration', label],
                  ['fps', t('逐帧 FPS', 'Frame FPS')],
                ] as const
              }
              onChange={setMode}
            />
          ) : (
            measured && (
              <span className="legend violet">
                <i />
                {profile}
              </span>
            )
          )}
          {line.fpsMax > 0 && column('fps', trend, 'pink')}
          {advance !== null && column('advance', logic, 'teal', advance)}
          {render !== null && column('render', paint, 'blue', render)}
          {framed && !phases && <small>{t('无逻辑与渲染阶段记录', 'No recorded frame phases')}</small>}
          {gc && column('gc', gcName, 'amber')}
          {(fps || stages) && (
            <Choice
              className="trend-window"
              label={t('趋势窗口', 'Trend window')}
              value={smoothing}
              options={
                [
                  [
                    'auto',
                    t('自动', 'Auto') +
                      (smoothing === 'auto'
                        ? ' · ' + (line.windowMs ? interval : t('逐帧', 'Frame'))
                        : ''),
                  ],
                  ['100', '100 ms'],
                  ['500', '500 ms'],
                  ['1000', '1000 ms'],
                ] as const
              }
              onChange={smooth}
            />
          )}
        </div>
        <div className="row grow-end timeline-actions">
          {!sel.window && (
            <span className="instruction">
              <MousePointer2 />
              {t('拖动框选时间范围', 'Drag to select a range')}
            </span>
          )}
          {selection}
          <IconButton
            label={d.timeline.bucketTable}
            icon={Table2}
            onClick={() => show(true)}
            disabled={!rows.length}
          />
        </div>
      </div>
      {!fold &&
        (measured || gc ? (
          <div
            className={[
              'graph',
              decimals >= 6 ? 'precise' : '',
              stages ? 'compare-phases' : '',
              secondAxis ? 'fps-axis' : '',
            ].join(' ')}
          >
            <Plot
              key={win.startNs + '-' + win.endNs}
              rows={rows}
              start={start}
              duration={duration}
              select={select}
              readout={(r, a, z) => (
                <>
                  <b>
                    {r?.frame ? '#' + r.frame.frameId + ' · ' : ''}
                    {r ? time(r) : detail(a) + (z > a ? ' – ' + detail(z) : '')}
                  </b>
                  {!r && z > a && t('松开以放大', 'Release to zoom')}
                  {r?.frame ? (
                    <>
                      <div className="violet">
                        {label}
                        <strong>{formatNsToMs(r.end - r.start)}</strong>
                      </div>
                      <div className="trend-readout" data-rolling={line.windowMs > 0 && (fps || stages)}>
                        <span></span>
                        <span>{t('当前帧', 'Frame')}</span>
                        <span>{interval}</span>
                        <span className="pink">FPS</span>
                        <strong>{(1e9 / (r.end - r.start)).toFixed(1)}</strong>
                        <strong>{fps && r.fps != null ? r.fps.toFixed(1) : '—'}</strong>
                        <span className="teal">{logic}</span>
                        <strong>{phase(r.frame.advanceNs, r.end - r.start)}</strong>
                        <strong>
                          {r.advance != null && !hidden.includes('advance')
                            ? formatPct(r.advance, 1)
                            : '—'}
                        </strong>
                        <span className="blue">{paint}</span>
                        <strong>{phase(r.frame.renderNs, r.end - r.start)}</strong>
                        <strong>
                          {r.render != null && !hidden.includes('render') ? formatPct(r.render, 1) : '—'}
                        </strong>
                      </div>
                      {r.advance != null &&
                        r.render != null &&
                        !hidden.includes('advance') &&
                        !hidden.includes('render') && (
                          <div className="trend-delta">
                            <span>
                              {logic} − {paint} · {interval}
                            </span>
                            <strong>
                              {((r.advance - r.render) * 100).toFixed(1)}
                              {t(' 个百分点', ' pp')}
                            </strong>
                          </div>
                        )}
                      {r.frame.paused
                        ? t('暂停', 'Paused')
                        : r.frame.status !== 'COMPLETE'
                          ? r.frame.status
                          : null}
                    </>
                  ) : (
                    r && (
                      <>
                        {r.value != null && (
                          <div className="violet">
                            {profile}
                            <strong>
                              {r.amount && r.amount + ' · '}
                              {r.value.toFixed(3)}%
                            </strong>
                          </div>
                        )}
                        {gc && r.gcNs != null && (
                          <div className="amber">
                            {gcName}
                            <strong>{formatNsToMs(r.gcNs)}</strong>
                          </div>
                        )}
                      </>
                    )
                  )}
                  {!r && z === a && framed && (
                    <small>{t('此时刻没有帧记录', 'No frame recorded here')}</small>
                  )}
                </>
              )}
            >
              <div className="frame-axis">
                {[1, 0.5, 0].map((scale) => (
                  <div className="gridline" style={{ top: 100 * (1 - scale) + '%' }} key={scale}>
                    {measured && (
                      <span className="axis-left">
                        {+(line.max * scale).toPrecision(3)}
                        {unit}
                      </span>
                    )}
                    {secondAxis && (
                      <span className="axis-right">{+(line.fpsMax * scale).toPrecision(3)} FPS</span>
                    )}
                  </div>
                ))}
              </div>
              {stages && (
                <div className="phase-axis">
                  {[100, 50, 0].map((v) => (
                    <div key={v} className="gridline" style={{ top: 100 - v + '%' }}>
                      <span className="axis-left">{v}%</span>
                    </div>
                  ))}
                </div>
              )}
              <FrameLines
                series={line}
                secondAxis={secondAxis}
                stages={stages}
                pauses={chart?.pauses}
                start={start}
                duration={duration}
                hidden={hidden}
              />
              {Array.from({ length: 11 }, (_, i) => (
                <span key={i} className="tick" style={{ left: i * 10 + '%' }}>
                  {clock(start + (duration * i) / 10, decimals)}
                </span>
              ))}
            </Plot>
          </div>
        ) : (
          <Empty>
            {t('选区内没有对应的时间轴数据。', 'No timeline data for this range and metric.')}
          </Empty>
        ))}
      {table && (
        <Sheet title={d.timeline.bucketTable} onClose={() => show(false)}>
          <p>
            {framed
              ? labelRatio + ' ' + trendInfo
              : t(
                  '每段显示该区间在选区内所选开销类型中的占比。',
                  'Each segment shows its share of the selected cost across this range.',
                )}
          </p>
          <FrameTable rows={rows} framed={framed} metric={profile} gc={gc} time={time} select={select} />
        </Sheet>
      )}
    </section>
  );
}

function FrameTable({
  rows,
  framed,
  metric,
  gc,
  time,
  select,
}: {
  rows: Row[];
  framed: boolean;
  metric: string;
  gc: boolean;
  time: (r: Row) => string;
  select: (a: number, z: number) => void;
}) {
  const { d, t } = useText();
  const [page, setPage] = useState(1);
  const pages = Math.ceil(rows.length / 100);
  return (
    <>
      {pages > 1 && (
        <div className="line chart-pages">
          <button disabled={page === 1} onClick={() => setPage(page - 1)}>
            {t('上一页', 'Previous')}
          </button>
          <label>
            <input
              type="number"
              aria-label={t('页码', 'Page')}
              key={page}
              defaultValue={page}
              min={1}
              max={pages}
              onKeyDown={(e) => {
                if (e.key === 'Enter') e.currentTarget.blur();
              }}
              onBlur={(e) => {
                const n = e.currentTarget.valueAsNumber;
                if (Number.isInteger(n) && n > 0 && n <= pages) setPage(n);
                else e.currentTarget.value = String(page);
              }}
            />{' '}
            / {pages}
          </label>
          <button disabled={page >= pages} onClick={() => setPage(page + 1)}>
            {t('下一页', 'Next')}
          </button>
        </div>
      )}
      <div className="scroll" key={page}>
        <table className="chart-table">
          <thead>
            <tr>
              <th>{framed ? d.frames.colFrameId : d.timeline.colRange}</th>
              <th>{framed ? d.frames.colDur : metric}</th>
              {framed ? (
                <>
                  <th>{t('逻辑', 'Logic')}</th>
                  <th>{t('渲染', 'Render')}</th>
                </>
              ) : (
                gc && <th>GC</th>
              )}
            </tr>
          </thead>
          <tbody>
            {rows.slice((page - 1) * 100, page * 100).map((r, i) => (
              <tr key={i}>
                <td>
                  <button
                    className="link"
                    title={d.timeline.zoomAction + ' · ' + time(r)}
                    onClick={() => select(r.start, r.end)}
                  >
                    {r.frame ? '#' + r.frame.frameId : time(r)}
                  </button>
                  {r.frame && <small>{clock(r.start, 4)}</small>}
                </td>
                {r.frame ? (
                  <>
                    <td>
                      {formatNsToMs(r.end - r.start)}
                      <small>{(1e9 / (r.end - r.start)).toFixed(1)} FPS</small>
                      {r.frame.paused && <small>{t('暂停', 'Paused')}</small>}
                    </td>
                    {[r.frame.advanceNs, r.frame.renderNs].map((n, j) => (
                      <td key={j}>
                        {n == null ? (
                          '—'
                        ) : (
                          <>
                            {formatNsToMs(n)}
                            <small>{formatPct(n / (r.end - r.start), 1)}</small>
                          </>
                        )}
                      </td>
                    ))}
                  </>
                ) : (
                  <>
                    <td>
                      {r.value == null ? '—' : r.value.toFixed(3) + '%'}
                      {r.amount && r.value != null && <small>{r.amount}</small>}
                    </td>
                    {gc && <td>{r.gcNs == null ? '—' : formatNsToMs(r.gcNs)}</td>}
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

// One path per visible series. The chart keeps every measured frame, including
// subpixel spikes, without creating a React element for each point.
function FrameLines({
  series: line,
  secondAxis,
  stages,
  start,
  duration,
  pauses,
  hidden,
}: {
  series: ReturnType<typeof series>;
  secondAxis: boolean;
  stages: boolean;
  start: number;
  duration: number;
  pauses?: WindowDto[];
  hidden: string[];
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const el = canvas.current!;
    const ctx = el.getContext('2d');
    if (!ctx) throw new Error('Frame timeline requires a 2D canvas');
    const draw = () => {
      const css = getComputedStyle(el);
      const color = (key: string) => css.getPropertyValue('--' + key);
      const width = el.clientWidth,
        height = el.clientHeight;
      if (!width || !height) return;
      const ratio = window.devicePixelRatio;
      el.width = Math.round(width * ratio);
      el.height = Math.round(height * ratio);
      ctx.scale(ratio, ratio);
      const x = (v: number) => ((v - start) * width) / duration;
      const band = stages ? parseFloat(css.getPropertyValue('--phase-height')) : 0;
      const plot = stages ? height - band - parseFloat(css.getPropertyValue('--phase-gap')) : height;
      const yPhase = (ratio: number) => height - band * ratio;
      const curve = new Path2D(),
        under = new Path2D(),
        gc = new Path2D();
      const fps = new Path2D(),
        logic = new Path2D(),
        render = new Path2D();
      const logicLead = new Path2D(),
        renderLead = new Path2D();
      const drawLogic = !hidden.includes('advance'),
        drawRender = !hidden.includes('render');
      const pause = (a: number, z: number) => gc.rect(x(a), plot - 7, Math.max(2, x(z) - x(a)), 7);
      let prev: Row | undefined;
      for (const r of line.rows) {
        if (r.gcNs) pause(r.start, r.end);
        if (r.value == null) continue;
        const a = x(r.start),
          z = x(r.end);
        const linked = prev && a - x(prev.end) <= 1;
        const y = plot * (1 - r.value / line.max);
        if (linked) curve.lineTo(a, y);
        else curve.moveTo(a, y);
        curve.lineTo(z, y);
        under.rect(a, y, z - a, plot - y);
        if (r.fps != null && !hidden.includes('fps')) {
          const trendY = plot * (1 - r.fps / (secondAxis ? line.fpsMax : line.max));
          if (linked && prev?.fps != null) fps.lineTo(a, trendY);
          else fps.moveTo(a, trendY);
          fps.lineTo(z, trendY);
        }
        if (stages) {
          if (drawLogic && r.advance != null) {
            if (linked && prev?.advance != null) logic.lineTo(a, yPhase(r.advance));
            else logic.moveTo(a, yPhase(r.advance));
            logic.lineTo(z, yPhase(r.advance));
          }
          if (drawRender && r.render != null) {
            if (linked && prev?.render != null) render.lineTo(a, yPhase(r.render));
            else render.moveTo(a, yPhase(r.render));
            render.lineTo(z, yPhase(r.render));
          }
          if (drawLogic && drawRender && r.advance != null && r.render != null) {
            const gap = r.advance >= r.render ? logicLead : renderLead;
            gap.rect(a, yPhase(r.advance), z - a, (r.advance - r.render) * band);
          }
        }
        prev = r;
      }
      for (const p of pauses ?? []) pause(Number(p.startNs), Number(p.endNs));
      const stroke = (path: Path2D, tone: string) => {
        ctx.strokeStyle = color(tone);
        ctx.stroke(path);
      };
      ctx.fillStyle = color('violet');
      ctx.globalAlpha = 0.18;
      ctx.fill(under);
      ctx.fillStyle = color('teal');
      ctx.fill(logicLead);
      ctx.fillStyle = color('blue');
      ctx.fill(renderLead);
      ctx.globalAlpha = 1;
      ctx.lineJoin = 'round';
      ctx.lineWidth = 1.25;
      stroke(curve, 'violet');
      ctx.lineWidth = 1.6;
      stroke(fps, 'pink');
      stroke(logic, 'teal');
      stroke(render, 'blue');
      if (!hidden.includes('gc')) {
        ctx.fillStyle = color('amber');
        ctx.fill(gc);
      }
    };
    const observer = new ResizeObserver(draw);
    observer.observe(el);
    const theme = new MutationObserver(draw);
    theme.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    return () => {
      observer.disconnect();
      theme.disconnect();
    };
  }, [line, start, duration, pauses, hidden, stages, secondAxis]);
  return <canvas ref={canvas} aria-hidden="true" />;
}

function Plot({
  rows,
  start,
  duration,
  select,
  readout,
  children,
}: {
  rows: Row[];
  start: number;
  duration: number;
  select: (a: number, z: number) => void;
  readout: (r: Row | undefined, a: number, z: number) => ReactNode;
  children: ReactNode;
}) {
  const [hover, point] = useState<number>();
  const [drag, press] = useState<number>();
  function at(e: PointerEvent<HTMLDivElement>) {
    const rect = e.currentTarget.getBoundingClientRect();
    const fraction = Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width));
    return start + Math.min(duration - 1, Math.floor(duration * fraction));
  }
  function find(t: number) {
    let lo = 0,
      hi = rows.length;
    while (lo < hi) {
      const i = Math.floor((lo + hi) / 2);
      if (rows[i].start <= t) lo = i + 1;
      else hi = i;
    }
    const row = rows[lo - 1];
    return row?.end > t ? row : undefined;
  }
  function range(t: number) {
    const a = Math.min(t, drag ?? t),
      z = Math.max(t, drag ?? t);
    return [
      Math.max(start, find(a)?.start ?? a),
      Math.min(start + duration, find(z)?.end ?? z + 1),
    ] as const;
  }
  const pos = (v: number) => (100 * (v - start)) / duration;
  const [a, z] = range(hover ?? start);
  return (
    <div
      className="plot"
      onPointerDown={(e) => {
        if (e.button !== 0 || !e.isPrimary) return;
        e.currentTarget.setPointerCapture(e.pointerId);
        press(at(e));
        point(at(e));
      }}
      onPointerMove={(e) => {
        if (e.isPrimary) point(at(e));
      }}
      onPointerLeave={() => {
        if (drag === undefined) point(undefined);
      }}
      onPointerCancel={() => {
        press(undefined);
        point(undefined);
      }}
      onPointerUp={(e) => {
        if (!e.isPrimary || drag === undefined) return;
        const t = at(e);
        if (t !== drag || find(t)) select(...range(t));
        press(undefined);
        point(undefined);
      }}
    >
      {children}
      {hover !== undefined && (
        <>
          <div className="cursor" style={{ left: pos(hover) + '%' }} />
          {drag !== undefined && (
            <div className="brush" style={{ left: pos(a) + '%', width: pos(z) - pos(a) + '%' }} />
          )}
          <div
            className={'readout' + (pos(hover) > 50 ? ' flip' : '')}
            style={{ left: pos(hover) + '%' }}
          >
            {drag === undefined ? readout(find(hover), hover, hover) : readout(undefined, a, z)}
          </div>
        </>
      )}
    </div>
  );
}
