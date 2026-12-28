import { useEffect, useMemo, useRef, useState, type PointerEvent, type ReactNode } from 'react';
import {
  ChartLine,
  ChevronDown,
  Cpu,
  MemoryStick,
  Activity,
  Boxes,
  Terminal,
  Monitor,
} from 'lucide-react';
import { useProfile, useQuery, useText } from '../workspace';
import type {
  CpuInfoMetadata,
  SummaryResponse,
  SystemCpuPointDto,
  SystemMemoryPointDto,
  SystemStatsResponse,
} from '../types/protocol';
import { clock, formatBytes, formatPct } from '../utils/format';
import { MemoryBreakdown } from './MemoryBreakdown';
import { DeviceInfo, JvmInfo, ModList, Telemetry } from './EnvironmentPanels';
import { Hint } from './ui';
import '../styles/system.css';

interface LineSeries {
  key: string;
  label: string;
  hint: string;
  stat: string;
  tone: string;
  fill?: boolean;
  points: { t: number; v: number | null }[];
}

function formatCpuModel(info: CpuInfoMetadata | null | undefined, fallback?: string | null) {
  if (info?.model?.trim()) return info.model.trim();
  const candidates = [info?.description, fallback, info?.cpu];
  for (const raw of candidates) {
    const firstLine = raw?.trim().split(/\r?\n/)[0]?.trim();
    if (!firstLine) continue;
    const cleaned = firstLine
      .replace(/^Brand:\s*/i, '')
      .replace(/,\s*Vendor:.*$/i, '')
      .replace(/\s+/g, ' ')
      .trim();
    if (cleaned) return cleaned;
  }
  return null;
}

function SeriesCanvas({
  series,
  start,
  duration,
  yMax,
  hidden,
}: {
  series: LineSeries[];
  start: number;
  duration: number;
  yMax: number;
  hidden: string[];
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const el = canvas.current;
    if (!el) return;
    const ctx = el.getContext('2d');
    if (!ctx) return;
    const draw = () => {
      const css = getComputedStyle(el);
      const color = (tone: string) => css.getPropertyValue('--' + tone).trim() || '#ac99ff';
      const width = el.clientWidth;
      const height = el.clientHeight;
      if (!width || !height || duration <= 0 || yMax <= 0) return;
      const ratio = window.devicePixelRatio || 1;
      el.width = Math.round(width * ratio);
      el.height = Math.round(height * ratio);
      ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
      ctx.clearRect(0, 0, width, height);

      const mapX = (t: number) => ((t - start) * width) / duration;
      const mapY = (v: number) => height * (1 - Math.min(1, Math.max(0, v / yMax)));

      for (const s of series) {
        if (hidden.includes(s.key)) continue;
        const strokePath = new Path2D();
        const fillPath = new Path2D();
        let started = false;
        let segStartX = 0;
        let lastX = 0;
        let lastY = 0;
        let countInSeg = 0;

        const closeFill = () => {
          if (started) {
            if (countInSeg === 1) {
              ctx.fillStyle = color(s.tone);
              ctx.beginPath();
              ctx.arc(lastX, lastY, 2.5, 0, Math.PI * 2);
              ctx.fill();
            } else if (s.fill && countInSeg > 1) {
              fillPath.lineTo(lastX, height);
              fillPath.lineTo(segStartX, height);
              fillPath.closePath();
            }
          }
          started = false;
          countInSeg = 0;
        };

        for (const p of s.points) {
          if (p.v == null) {
            closeFill();
            continue;
          }
          const x = mapX(p.t);
          const y = mapY(p.v);
          if (!started) {
            strokePath.moveTo(x, y);
            if (s.fill) fillPath.moveTo(x, y);
            segStartX = x;
            started = true;
            countInSeg = 1;
          } else {
            strokePath.lineTo(x, y);
            if (s.fill) fillPath.lineTo(x, y);
            countInSeg++;
          }
          lastX = x;
          lastY = y;
        }
        closeFill();

        const strokeColor = color(s.tone);
        if (s.fill) {
          ctx.fillStyle = strokeColor;
          ctx.globalAlpha = 0.14;
          ctx.fill(fillPath);
          ctx.globalAlpha = 1;
        }
        ctx.strokeStyle = strokeColor;
        ctx.lineWidth = 1.5;
        ctx.lineJoin = 'round';
        ctx.lineCap = 'round';
        ctx.stroke(strokePath);
      }
    };
    draw();
    const observer = new ResizeObserver(draw);
    observer.observe(el);
    const theme = new MutationObserver(draw);
    theme.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    return () => {
      observer.disconnect();
      theme.disconnect();
    };
  }, [series, start, duration, yMax, hidden]);

  return <canvas ref={canvas} aria-hidden="true" />;
}

interface PlotProps<T> {
  points: T[];
  start: number;
  duration: number;
  decimals: number;
  yLabels: [string, string, string];
  series: LineSeries[];
  hidden: string[];
  yMax: number;
  select: (a: number, z: number) => void;
  readout: (point: T | undefined, a: number, z: number) => ReactNode;
}
interface Visibility {
  hidden: string[];
  toggle: (key: string) => void;
}

function ResourcePlot<T extends { timeNs: string }>({
  points,
  start,
  duration,
  decimals,
  yLabels,
  series,
  hidden,
  yMax,
  select,
  readout,
}: PlotProps<T>) {
  const [hover, setHover] = useState<number>();
  const [drag, setDrag] = useState<number>();
  const times = useMemo(() => points.map((p) => Number(p.timeNs)), [points]);

  function at(e: PointerEvent<HTMLDivElement>) {
    const rect = e.currentTarget.getBoundingClientRect();
    const frac = Math.min(1, Math.max(0, (e.clientX - rect.left) / Math.max(1, rect.width)));
    return start + Math.min(Math.max(0, duration - 1), Math.floor(duration * frac));
  }

  function nearest(t: number): T | undefined {
    if (!times.length) return undefined;
    let lo = 0;
    let hi = times.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (times[mid] < t) lo = mid + 1;
      else hi = mid;
    }
    const right = lo < times.length ? lo : -1;
    const left = lo > 0 ? lo - 1 : -1;
    if (left < 0) return points[right];
    if (right < 0) return points[left];
    return Math.abs(times[left] - t) <= Math.abs(times[right] - t) ? points[left] : points[right];
  }

  const pos = (v: number) => (duration > 0 ? (100 * (v - start)) / duration : 0);
  const a = Math.min(hover ?? start, drag ?? hover ?? start);
  const z = Math.max(hover ?? start, drag ?? hover ?? start);
  const ticks = 5;
  const sample = hover === undefined || drag !== undefined ? undefined : nearest(hover);
  const cursor = sample ? Number(sample.timeNs) : hover;

  return (
    <div className={'sys-graph' + (yLabels[0].endsWith('%') ? '' : ' sys-byte-axis')}>
      <div
        className="sys-plot"
        onPointerDown={(e) => {
          if (e.button !== 0 || !e.isPrimary) return;
          e.currentTarget.setPointerCapture(e.pointerId);
          const t = at(e);
          setDrag(t);
          setHover(t);
        }}
        onPointerMove={(e) => {
          if (e.isPrimary) setHover(at(e));
        }}
        onPointerLeave={() => {
          if (drag === undefined) setHover(undefined);
        }}
        onPointerCancel={() => {
          setDrag(undefined);
          setHover(undefined);
        }}
        onPointerUp={(e) => {
          if (!e.isPrimary || drag === undefined) return;
          const t = at(e);
          const lo = Math.min(drag, t);
          const hi = Math.max(drag, t);
          if ((hi - lo) * e.currentTarget.clientWidth >= 3 * duration) select(lo, hi);
          setDrag(undefined);
          setHover(undefined);
        }}
      >
        {[0, 0.5, 1].map((topFrac, i) => (
          <div className="sys-gridline" style={{ top: topFrac * 100 + '%' }} key={i}>
            <span className="axis-left">{yLabels[i]}</span>
          </div>
        ))}
        <SeriesCanvas series={series} start={start} duration={duration} yMax={yMax} hidden={hidden} />
        {Array.from({ length: ticks }, (_, i) => (
          <span
            key={i}
            className={i % 2 ? 'sys-tick minor' : 'sys-tick'}
            style={{ left: (i * 100) / (ticks - 1) + '%' }}
          >
            {clock(start + (duration * i) / (ticks - 1), decimals)}
          </span>
        ))}
        {hover !== undefined && cursor !== undefined && (
          <>
            <div className="sys-cursor" style={{ left: pos(cursor) + '%' }} />
            {drag !== undefined && z > a && (
              <div className="sys-brush" style={{ left: pos(a) + '%', width: pos(z) - pos(a) + '%' }} />
            )}
            <div
              className={'sys-readout' + (pos(cursor) > 50 ? ' flip' : '')}
              style={{ left: pos(cursor) + '%' }}
            >
              {drag === undefined ? readout(sample, hover, hover) : readout(undefined, a, z)}
            </div>
          </>
        )}
      </div>
    </div>
  );
}

function TrendCard<T extends { timeNs: string }>({
  title,
  series,
  toggle,
  hidden,
  ...plot
}: PlotProps<T> & Visibility & { title: ReactNode }) {
  return (
    <div className="sys-card">
      <div className="sys-card-head">
        <span className="sys-card-title">{title}</span>
        <div className="sys-legends">
          {series.map(({ key, label, hint, stat, tone }) => (
            <Hint key={key} label={hint}>
              <button
                className={'sys-legend ' + tone}
                aria-pressed={!hidden.includes(key)}
                onClick={() => toggle(key)}
              >
                <i />
                {label}
                <b>{stat}</b>
              </button>
            </Hint>
          ))}
        </div>
      </div>
      <ResourcePlot {...plot} series={series} hidden={hidden} />
    </div>
  );
}

function ResourceTrends({ data, hidden, toggle }: { data: SystemStatsResponse } & Visibility) {
  const { change } = useProfile();
  const { t, locale } = useText();
  const { cpuPoints, memoryPoints, summary, window: win } = data;
  const start = Number(win.startNs);
  const end = Number(win.endNs);
  const duration = Math.max(1, end - start);
  const plot = {
    hidden,
    toggle,
    start,
    duration,
    decimals: duration < 10e9 ? 2 : duration < 60e9 ? 1 : 0,
    select(a: number, z: number) {
      const startNs = String(Math.max(a, start));
      const endNs = String(Math.min(z, end));
      if (Number(startNs) < Number(endNs) && (startNs !== win.startNs || endNs !== win.endNs))
        change({ window: { startNs, endNs } });
    },
  };
  const cpuMax = Math.max(summary.maxMachineCpuPct ?? 0, summary.maxProcessCpuPct ?? 0);
  const cpuScale = Math.min(1, Math.max(1, Math.ceil(cpuMax * 10)) / 10);
  const cpuSeries = useMemo<LineSeries[]>(
    () => [
      {
        key: 'machine',
        label: t('系统', 'System'),
        hint: t('系统 CPU 平均使用率', 'Mean CPU utilization across all processes'),
        tone: 'teal',
        fill: true,
        stat: formatPct(summary.avgMachineCpuPct!, 1),
        points: cpuPoints.map((p) => ({ t: Number(p.timeNs), v: p.machinePct })),
      },
      {
        key: 'process',
        label: t('进程', 'Process'),
        hint: t(
          'JVM 进程平均 CPU 使用率，含用户态和内核态',
          'Mean JVM CPU utilization, user plus system',
        ),
        tone: 'violet',
        fill: true,
        stat: formatPct(summary.avgProcessCpuPct!, 1),
        points: cpuPoints.map((p) => ({ t: Number(p.timeNs), v: p.processPct })),
      },
    ],
    [data, locale],
  );

  const memory = useMemo(() => {
    // 任一曲线缺少占比分母时统一切换为容量轴，保留每条有实际读数的曲线。
    const bytes = memoryPoints.some(
      (p) =>
        (p.processRssBytes != null && p.processPct == null) ||
        (p.heapUsedBytes != null && p.heapPct == null) ||
        (p.systemUsedBytes != null && p.systemPct == null),
    );
    const series: LineSeries[] = [];
    let max = 0;
    function add(
      key: string,
      tone: string,
      label: string,
      hint: string,
      size: 'systemUsedBytes' | 'processRssBytes' | 'heapUsedBytes',
      pct: 'systemPct' | 'processPct' | 'heapPct',
    ) {
      let peak: number | null = null;
      const points = memoryPoints.map((p) => {
        const v = bytes ? (p[size] == null ? null : Number(p[size])) : p[pct];
        if (v != null) peak = Math.max(peak ?? 0, v);
        return { t: Number(p.timeNs), v };
      });
      if (peak == null) return;
      max = Math.max(max, peak);
      series.push({
        key,
        tone,
        label,
        hint,
        points,
        fill: key === 'system',
        stat: bytes ? formatBytes(peak) : formatPct(peak, 1),
      });
    }
    add(
      'system',
      'blue',
      t('系统', 'System'),
      t('系统物理内存用量峰值', 'Peak physical RAM usage'),
      'systemUsedBytes',
      'systemPct',
    );
    add(
      'rss',
      'pink',
      t('进程 RSS', 'Process RSS'),
      t('进程常驻内存峰值，占比按物理内存计算', 'Peak resident memory, relative to physical RAM'),
      'processRssBytes',
      'processPct',
    );
    add(
      'heap',
      'amber',
      t('JVM 堆', 'JVM heap'),
      t('JVM 堆已用量峰值，占比按堆上限计算', 'Peak JVM heap used, relative to heap max'),
      'heapUsedBytes',
      'heapPct',
    );
    return { series, bytes, scale: bytes ? Math.max(1, max * 1.1) : 1 };
  }, [memoryPoints, locale]);

  const header = (point: { timeNs: string } | undefined, a: number, z: number) => (
    <>
      <b>{point ? clock(point.timeNs, 2) : clock(a, 2) + (z > a ? ' – ' + clock(z, 2) : '')}</b>
      {!point && z > a && t('松开以缩放选区', 'Release to zoom')}
    </>
  );
  const sizeWithShare = (size: string, share: number | null) =>
    (share == null ? '' : formatPct(share, 1) + ' · ') + formatBytes(size);
  const fromGc = data.limitations.includes('HEAP_FROM_GC_SUMMARY');
  return (
    <div className={'sys-res-grid' + (cpuPoints.length && memory.series.length ? '' : ' single')}>
      {cpuPoints.length > 0 && (
        <TrendCard<SystemCpuPointDto>
          {...plot}
          title={
            <>
              <Cpu />
              {t('CPU 使用率', 'CPU utilization')}
              <small>{t('均值', 'Mean')}</small>
            </>
          }
          points={cpuPoints}
          series={cpuSeries}
          yMax={cpuScale}
          yLabels={[formatPct(cpuScale, 0), formatPct(cpuScale / 2, 0), '0%']}
          readout={(p, a, z) => (
            <>
              {header(p, a, z)}
              {p && (
                <>
                  <div className="teal">
                    {t('系统总 CPU', 'System CPU')}
                    <strong>{formatPct(p.machinePct, 1)}</strong>
                  </div>
                  <div className="violet">
                    {t('进程 CPU', 'Process CPU')}
                    <strong>{formatPct(p.processPct, 1)}</strong>
                  </div>
                  <div className="neutral">
                    {t('用户态 / 内核态', 'User / Sys')}
                    <strong>
                      {formatPct(p.jvmUserPct, 1)} / {formatPct(p.jvmSystemPct, 1)}
                    </strong>
                  </div>
                </>
              )}
            </>
          )}
        />
      )}
      {memory.series.length > 0 && (
        <TrendCard<SystemMemoryPointDto>
          {...plot}
          title={
            <>
              <MemoryStick />
              {t('内存与堆', 'RAM & heap')}
              <small>{t('峰值', 'Peak')}</small>
              {fromGc && <small>{t('堆仅在 GC 时记录', 'Heap at GC only')}</small>}
            </>
          }
          points={memoryPoints}
          series={memory.series}
          yMax={memory.scale}
          yLabels={
            memory.bytes
              ? [formatBytes(memory.scale), formatBytes(memory.scale / 2), '0 B']
              : ['100%', '50%', '0%']
          }
          readout={(p, a, z) => (
            <>
              {header(p, a, z)}
              {p?.systemUsedBytes != null && (
                <div className="blue">
                  {t('系统 RAM', 'System RAM')}
                  <strong>{sizeWithShare(p.systemUsedBytes, p.systemPct)}</strong>
                </div>
              )}
              {p?.processRssBytes != null && (
                <div className="pink">
                  {t('进程 RSS', 'Process RSS')}
                  <strong>{sizeWithShare(p.processRssBytes, p.processPct)}</strong>
                </div>
              )}
              {p?.heapUsedBytes != null && (
                <div className="amber">
                  {t('JVM 堆', 'JVM heap')}
                  <strong>{sizeWithShare(p.heapUsedBytes, p.heapPct)}</strong>
                </div>
              )}
              {p?.heapCommittedBytes != null && (
                <div className="neutral">
                  {t('堆已提交', 'Heap committed')}
                  <strong>{formatBytes(p.heapCommittedBytes)}</strong>
                </div>
              )}
            </>
          )}
        />
      )}
    </div>
  );
}

export function EnvironmentView({ selection }: { selection?: SummaryResponse | null }) {
  const { rec, range } = useProfile();
  const { t } = useText();
  const enabled = rec.capabilities.system_stats !== 'unavailable';
  const [fold, setFold] = useState(() => Boolean(rec.example) || !enabled);
  const [chosen, setMode] = useState<string>();
  const [hidden, setHidden] = useState<string[]>([]);
  const toggle = (key: string) =>
    setHidden((prev) => (prev.includes(key) ? prev.filter((k) => k !== key) : [...prev, key]));
  const result = useQuery<SystemStatsResponse>('get_system_stats', enabled ? range : null);
  // 查询期间保留图表高度，设备和模组清单不随时间选区变化。
  const previous = useRef<SystemStatsResponse | null>(null);
  useEffect(() => {
    if (result) previous.current = result;
  }, [result]);
  const pending = enabled && result === undefined;
  const data = pending ? previous.current : result;
  const { environment: env, cpuInfo } = rec.summary;
  const cpuModel = formatCpuModel(cpuInfo, env?.cpu_model);
  const hasTrends =
    data &&
    (data.cpuPoints.length > 0 ||
      data.memoryPoints.some(
        (p) => p.heapUsedBytes != null || p.systemUsedBytes != null || p.processRssBytes != null,
      ));
  const hasMemory =
    data &&
    (data.memorySnapshots.length > 0 ||
      data.memoryPoints.some((p) => p.systemUsedBytes != null || p.processRssBytes != null));
  const mode = chosen ?? (!enabled ? 'telemetry' : hasMemory && !hasTrends ? 'memory' : 'trends');
  const count = env?.mod_count ?? (rec.modSources.length || null);
  const modes = [
    ['trends', ChartLine, t('资源趋势', 'Trends'), enabled],
    ['memory', MemoryStick, t('内存明细', 'Memory'), enabled],
    ['hardware', Monitor, t('设备', 'Hardware'), !!(env || cpuInfo || enabled)],
    ['jvm', Terminal, t('JVM 参数', 'JVM'), true],
    ['telemetry', Activity, t('遥测', 'Telemetry'), true],
    ['mods', Boxes, t('模组', 'Mods'), count != null],
  ] as const;
  const querying = !fold && pending && (mode === 'trends' || mode === 'memory');
  return (
    <section className="sys-res" aria-busy={querying}>
      <div className="sys-res-head">
        <button className="heading" aria-expanded={!fold} onClick={() => setFold(!fold)}>
          <Cpu />
          {t('环境信息', 'Environment')}
          <ChevronDown className="chevron" />
        </button>
        <div className="sys-modes" role="group" aria-label={t('环境视图', 'Environment views')}>
          {modes.map(
            ([id, Icon, label, available]) =>
              available && (
                <button
                  key={id}
                  aria-pressed={!fold && mode === id}
                  onClick={() => {
                    setMode(id);
                    setFold(false);
                  }}
                >
                  <Icon />
                  {label}
                  {id === 'mods' && <small>{count}</small>}
                </button>
              ),
          )}
        </div>
        <div className="sys-res-meta">
          {cpuModel && (
            <span className="sys-model" title={cpuModel}>
              {cpuModel}
            </span>
          )}
          {data?.physicalTotalBytes && (
            <span>
              {t('物理内存 ', 'RAM ')}
              <b>{formatBytes(data.physicalTotalBytes)}</b>
            </span>
          )}
          {data?.heapMaxBytes && (
            <span>
              {t('堆上限 ', 'Heap max ')}
              <b>{formatBytes(data.heapMaxBytes)}</b>
            </span>
          )}
        </div>
      </div>
      {!fold && (
        <div className="sys-body" key={mode} inert={querying}>
          {mode === 'trends' && hasTrends && (
            <ResourceTrends data={data} hidden={hidden} toggle={toggle} />
          )}
          {mode === 'memory' && hasMemory && <MemoryBreakdown data={data} />}
          {((mode === 'trends' && !hasTrends) || (mode === 'memory' && !hasMemory)) && (
            <div className="sys-note">
              {result === null
                ? t('读取资源数据失败', 'Failed to load resources')
                : t(
                    '当前选区没有对应读数，请扩大时间范围。',
                    'No readings in this selection. Try a wider range.',
                  )}
            </div>
          )}
          {mode === 'hardware' && <DeviceInfo model={cpuModel} stats={data} />}
          {mode === 'jvm' && <JvmInfo stats={data} />}
          {mode === 'telemetry' && <Telemetry selection={selection} />}
          {mode === 'mods' && <ModList />}
        </div>
      )}
    </section>
  );
}
