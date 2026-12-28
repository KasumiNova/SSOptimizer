import {
  useEffect,
  useMemo,
  useRef,
  useState,
  type Dispatch,
  type PointerEvent,
  type ReactNode,
  type SetStateAction,
} from 'react';
import { ChevronDown, Cpu, MemoryStick } from 'lucide-react';
import { useProfile, useQuery, useText } from '../workspace';
import type {
  CpuInfoMetadata,
  SystemCpuPointDto,
  SystemMemoryPointDto,
  SystemStatsResponse,
} from '../types/protocol';
import { clock, formatBytes, formatPct } from '../utils/format';
import { Hint } from './ui';
import '../styles/system.css';

interface LineSeries {
  key: string;
  tone: string;
  fill?: boolean;
  points: { t: number; v: number | null }[];
}

export function formatCpuModel(info: CpuInfoMetadata | null | undefined, fallback?: string | null) {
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
              strokePath.lineTo(lastX + 0.5, lastY);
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
}: {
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
}) {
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
  const ticks = 6;

  return (
    <div className="sys-graph">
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
          if (hi - lo > 0) select(lo, hi);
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
          <span key={i} className="sys-tick" style={{ left: (i * 100) / (ticks - 1) + '%' }}>
            {clock(start + (duration * i) / (ticks - 1), decimals)}
          </span>
        ))}
        {hover !== undefined && (
          <>
            <div className="sys-cursor" style={{ left: pos(hover) + '%' }} />
            {drag !== undefined && z > a && (
              <div className="sys-brush" style={{ left: pos(a) + '%', width: pos(z) - pos(a) + '%' }} />
            )}
            <div
              className={'sys-readout' + (pos(hover) > 50 ? ' flip' : '')}
              style={{ left: pos(hover) + '%' }}
            >
              {drag === undefined ? readout(nearest(hover), hover, hover) : readout(undefined, a, z)}
            </div>
          </>
        )}
      </div>
    </div>
  );
}

export function SystemResourcesView() {
  const { rec, range, change } = useProfile();
  const { t } = useText();
  const [fold, setFold] = useState(() => Boolean(rec.example));
  const [hiddenCpu, setHiddenCpu] = useState<string[]>([]);
  const [hiddenMem, setHiddenMem] = useState<string[]>([]);

  const enabled = rec.capabilities.system_stats !== 'unavailable';
  const latest = useQuery<SystemStatsResponse>('get_system_stats', enabled ? range : null);
  const lastRef = useRef<{ id: string; data: SystemStatsResponse } | undefined>(undefined);
  if (latest) lastRef.current = { id: rec.recordingId, data: latest };
  const cached = lastRef.current?.id === rec.recordingId ? lastRef.current.data : undefined;
  const data = latest === null ? null : (latest ?? cached);

  const cpuSeries = useMemo<LineSeries[]>(() => {
    if (!data?.cpuPoints.length) return [];
    return [
      {
        key: 'machine',
        tone: 'teal',
        fill: true,
        points: data.cpuPoints.map((p) => ({ t: Number(p.timeNs), v: p.machinePct })),
      },
      {
        key: 'process',
        tone: 'violet',
        fill: true,
        points: data.cpuPoints.map((p) => ({ t: Number(p.timeNs), v: p.processPct })),
      },
    ];
  }, [data?.cpuPoints]);

  const memState = useMemo(() => {
    const pts = data?.memoryPoints ?? [];
    const hasSysPct = pts.some((p) => p.systemPct != null);
    const hasProcPct = pts.some((p) => p.processPct != null);
    const hasHeapPct = pts.some((p) => p.heapPct != null);
    const anyPct = hasSysPct || hasProcPct || hasHeapPct;

    if (anyPct) {
      const lines: LineSeries[] = [];
      if (hasSysPct) {
        lines.push({
          key: 'sysRam',
          tone: 'blue',
          fill: true,
          points: pts.map((p) => ({ t: Number(p.timeNs), v: p.systemPct })),
        });
      }
      if (hasProcPct) {
        lines.push({
          key: 'procRam',
          tone: 'pink',
          points: pts.map((p) => ({ t: Number(p.timeNs), v: p.processPct })),
        });
      }
      if (hasHeapPct) {
        lines.push({
          key: 'heap',
          tone: 'amber',
          points: pts.map((p) => ({ t: Number(p.timeNs), v: p.heapPct })),
        });
      }
      return {
        lines,
        hasSys: hasSysPct,
        hasProc: hasProcPct,
        hasHeap: hasHeapPct,
        isBytesFallback: false,
        yMax: 1,
        yLabels: ['100%', '50%', '0%'] as [string, string, string],
      };
    }

    // 缺少物理内存总量或堆上限时按字节展示可用曲线，不伪造百分比。
    const hasProcBytes = pts.some((p) => p.processRssBytes != null);
    const hasHeapBytes = pts.some((p) => p.heapUsedBytes != null);
    let maxBytes = 0;
    for (const p of pts) {
      if (p.processRssBytes != null) maxBytes = Math.max(maxBytes, Number(p.processRssBytes));
      if (p.heapUsedBytes != null) maxBytes = Math.max(maxBytes, Number(p.heapUsedBytes));
    }
    const lines: LineSeries[] = [];
    if (hasProcBytes) {
      lines.push({
        key: 'procRam',
        tone: 'pink',
        points: pts.map((p) => ({
          t: Number(p.timeNs),
          v: p.processRssBytes != null ? Number(p.processRssBytes) : null,
        })),
      });
    }
    if (hasHeapBytes) {
      lines.push({
        key: 'heap',
        tone: 'amber',
        points: pts.map((p) => ({
          t: Number(p.timeNs),
          v: p.heapUsedBytes != null ? Number(p.heapUsedBytes) : null,
        })),
      });
    }
    const ceil = maxBytes > 0 ? maxBytes * 1.1 : 1;
    return {
      lines,
      hasSys: false,
      hasProc: hasProcBytes,
      hasHeap: hasHeapBytes,
      isBytesFallback: true,
      yMax: ceil,
      yLabels: [formatBytes(ceil), formatBytes(ceil / 2), '0 B'] as [string, string, string],
    };
  }, [data?.memoryPoints]);

  if (!enabled || !data || data.coverage === 'unavailable') return null;

  const hasCpu = data.cpuPoints.length > 0;
  const hasMem = memState.lines.length > 0;
  if (!hasCpu && !hasMem) return null;

  const win = data.window;
  const start = Number(win.startNs);
  const end = Number(win.endNs);
  const duration = Math.max(1, end - start);
  const decimals = duration < 10e9 ? 2 : duration < 60e9 ? 1 : 0;
  const cpuModel = formatCpuModel(data.cpuInfo ?? rec.summary.cpuInfo, rec.summary.environment?.cpu_model);

  function select(a: number, z: number) {
    const startNs = String(Math.max(a, start));
    const endNs = String(Math.min(z, end));
    if (Number(startNs) < Number(endNs) && (startNs !== win.startNs || endNs !== win.endNs)) {
      change({ window: { startNs, endNs } });
    }
  }

  const toggleKey = (setter: Dispatch<SetStateAction<string[]>>, key: string) =>
    setter((prev) => (prev.includes(key) ? prev.filter((k) => k !== key) : [...prev, key]));

  const summary = data.summary;
  const fromGcSummary = data.limitations.includes('HEAP_FROM_GC_SUMMARY');

  return (
    <section className="sys-res">
      <div className="line sys-res-head">
        <button className="heading" aria-expanded={!fold} onClick={() => setFold(!fold)}>
          <Cpu />
          {t('系统与进程资源', 'System & process resources')}
          <ChevronDown className="chevron" />
        </button>
        <div className="sys-res-meta truncate">
          {cpuModel && <span className="truncate" title={cpuModel}>{cpuModel}</span>}
          {data.physicalTotalBytes && (
            <span>
              {t('物理内存 ', 'RAM ')}
              {formatBytes(data.physicalTotalBytes)}
            </span>
          )}
          {data.heapMaxBytes && (
            <span>
              {t('堆上限 ', 'Heap max ')}
              {formatBytes(data.heapMaxBytes)}
            </span>
          )}
        </div>
      </div>

      {!fold && (
        <div className={'sys-res-grid' + (hasCpu && hasMem ? '' : ' single')}>
          {hasCpu && (
            <div className="sys-card">
              <div className="sys-card-head">
                <span className="sys-card-title">
                  <Cpu />
                  {t('CPU 使用率', 'CPU utilization')}
                </span>
                <div className="row sys-legends">
                  <Hint label={t('整机所有进程合计 CPU 使用率 (jdk.CPULoad.machineTotal)', 'Total machine CPU utilization across all processes (jdk.CPULoad.machineTotal)')}>
                    <button
                      className="sys-legend teal"
                      aria-pressed={!hiddenCpu.includes('machine')}
                      onClick={() => toggleKey(setHiddenCpu, 'machine')}
                    >
                      <i />
                      {t('系统', 'System')}
                      {summary.avgMachineCpuPct != null && <b>{formatPct(summary.avgMachineCpuPct, 1)}</b>}
                    </button>
                  </Hint>
                  <Hint label={t('当前 JVM 进程 CPU 使用率 (jvmUser + jvmSystem)', 'Current JVM process CPU utilization (jvmUser + jvmSystem)')}>
                    <button
                      className="sys-legend violet"
                      aria-pressed={!hiddenCpu.includes('process')}
                      onClick={() => toggleKey(setHiddenCpu, 'process')}
                    >
                      <i />
                      {t('进程', 'Process')}
                      {summary.avgProcessCpuPct != null && <b>{formatPct(summary.avgProcessCpuPct, 1)}</b>}
                    </button>
                  </Hint>
                </div>
              </div>
              <ResourcePlot<SystemCpuPointDto>
                points={data.cpuPoints}
                start={start}
                duration={duration}
                decimals={decimals}
                yLabels={['100%', '50%', '0%']}
                series={cpuSeries}
                hidden={hiddenCpu}
                yMax={1}
                select={select}
                readout={(p, a, z) => (
                  <>
                    <b>{p ? clock(p.timeNs, 2) : clock(a, 2) + (z > a ? ' – ' + clock(z, 2) : '')}</b>
                    {!p && z > a && t('松开以缩放选区', 'Release to zoom')}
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
            </div>
          )}

          {hasMem && (
            <div className="sys-card">
              <div className="sys-card-head">
                <span className="sys-card-title">
                  <MemoryStick />
                  {t('内存与堆使用率', 'RAM & JVM heap usage')}
                </span>
                <div className="row sys-legends">
                  {memState.hasSys && (
                    <Hint label={t('整机物理内存使用率 (jdk.PhysicalMemory)', 'System physical memory utilization (jdk.PhysicalMemory)')}>
                      <button
                        className="sys-legend blue"
                        aria-pressed={!hiddenMem.includes('sysRam')}
                        onClick={() => toggleKey(setHiddenMem, 'sysRam')}
                      >
                        <i />
                        {t('系统 RAM', 'System RAM')}
                        {summary.maxSystemRamPct != null && <b>{formatPct(summary.maxSystemRamPct, 1)}</b>}
                      </button>
                    </Hint>
                  )}
                  {memState.hasProc && (
                    <Hint label={t('当前进程常驻内存 RSS 占物理内存比例 (jdk.ResidentSetSize)', 'Process resident set size share of physical RAM (jdk.ResidentSetSize)')}>
                      <button
                        className="sys-legend pink"
                        aria-pressed={!hiddenMem.includes('procRam')}
                        onClick={() => toggleKey(setHiddenMem, 'procRam')}
                      >
                        <i />
                        {t('进程 RAM', 'Process RAM')}
                        {summary.maxProcessRamPct != null ? (
                          <b>{formatPct(summary.maxProcessRamPct, 1)}</b>
                        ) : (
                          summary.maxProcessRssBytes && <b>{formatBytes(summary.maxProcessRssBytes)}</b>
                        )}
                      </button>
                    </Hint>
                  )}
                  {memState.hasHeap && (
                    <Hint label={t('JVM 堆已用内存占堆上限比例 (jdk.GCHeapMemoryUsage)', 'JVM heap used divided by configured heap max (jdk.GCHeapMemoryUsage)')}>
                      <button
                        className="sys-legend amber"
                        aria-pressed={!hiddenMem.includes('heap')}
                        onClick={() => toggleKey(setHiddenMem, 'heap')}
                      >
                        <i />
                        {t('JVM 堆', 'JVM heap')}
                        {summary.maxHeapPct != null ? (
                          <b>{formatPct(summary.maxHeapPct, 1)}</b>
                        ) : (
                          summary.maxHeapUsedBytes && <b>{formatBytes(summary.maxHeapUsedBytes)}</b>
                        )}
                      </button>
                    </Hint>
                  )}
                </div>
              </div>
              <ResourcePlot<SystemMemoryPointDto>
                points={data.memoryPoints}
                start={start}
                duration={duration}
                decimals={decimals}
                yLabels={memState.yLabels}
                series={memState.lines}
                hidden={hiddenMem}
                yMax={memState.yMax}
                select={select}
                readout={(p, a, z) => (
                  <>
                    <b>{p ? clock(p.timeNs, 2) : clock(a, 2) + (z > a ? ' – ' + clock(z, 2) : '')}</b>
                    {!p && z > a && t('松开以缩放选区', 'Release to zoom')}
                    {p && (
                      <>
                        {p.systemPct != null && (
                          <div className="blue">
                            {t('系统 RAM', 'System RAM')}
                            <strong>
                              {formatPct(p.systemPct, 1)}
                              {p.systemUsedBytes && ' · ' + formatBytes(p.systemUsedBytes)}
                            </strong>
                          </div>
                        )}
                        {p.processRssBytes != null && (
                          <div className="pink">
                            {t('进程 RSS', 'Process RSS')}
                            <strong>
                              {p.processPct != null ? formatPct(p.processPct, 1) + ' · ' : ''}
                              {formatBytes(p.processRssBytes)}
                            </strong>
                          </div>
                        )}
                        {p.heapUsedBytes != null && (
                          <div className="amber">
                            {t('JVM 堆', 'JVM heap')}
                            <strong>
                              {p.heapPct != null ? formatPct(p.heapPct, 1) + ' · ' : ''}
                              {formatBytes(p.heapUsedBytes)}
                            </strong>
                          </div>
                        )}
                        {p.heapCommittedBytes != null && (
                          <div className="neutral">
                            {t('堆已提交', 'Heap committed')}
                            <strong>{formatBytes(p.heapCommittedBytes)}</strong>
                          </div>
                        )}
                      </>
                    )}
                  </>
                )}
              />
              {fromGcSummary && (
                <div className="sys-note">
                  {t(
                    '堆使用率来自 jdk.GCHeapSummary（仅在 GC 时采样）；新版录制提供每秒 jdk.GCHeapMemoryUsage。',
                    'Heap usage derived from jdk.GCHeapSummary (GC-boundary samples only); newer recordings include 1s jdk.GCHeapMemoryUsage.',
                  )}
                </div>
              )}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
