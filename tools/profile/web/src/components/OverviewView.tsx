import { useProfile, useQuery, useText } from '../workspace';
import { useId, useMemo } from 'react';
import {
  Activity,
  ChartNoAxesCombined,
  MemoryStick,
  Cpu,
  Database,
  Download,
  FastForward,
  Gauge,
  Hourglass,
  Layers,
  Monitor,
  Timer,
  TrendingDown,
  type LucideIcon,
} from 'lucide-react';
import type { SummaryResponse, TimelineResponse } from '../types/protocol';
import { clock, formatBytes, formatInt, formatNsToMs } from '../utils/format';
import { Facts, Hint, Sheet } from './ui';
import type { FrameChart } from '../types/frameChart';
import { frameTrends } from '../utils/frameTrends';
import { hasAmount, sourceHint, sourceLabel } from '../utils/sampleSources';
import { TimelineView } from './TimelineView';
import { SystemResourcesView, formatCpuModel } from './SystemResourcesView';

function Metric({
  icon: Icon,
  label,
  value,
  unit,
  note,
  colour,
  points = [],
}: {
  icon: LucideIcon;
  label: string;
  value?: string;
  unit?: string;
  note: string;
  colour: string;
  points?: (number | null)[];
}) {
  const id = useId();
  const values = points.filter((v) => v !== null);
  const lo = Math.min(...values),
    hi = Math.max(...values);
  let stroke = '',
    fill = '',
    segment = '',
    x0 = 0;
  points.forEach((p, i) => {
    if (p === null) return;
    const x = (100 * i) / Math.max(1, points.length - 1);
    const y = hi === lo ? 18 : 33 - (30 * (p - lo)) / (hi - lo);
    if (!segment) x0 = x;
    segment += (segment ? 'L' : 'M') + x + ' ' + y;
    if (points[i + 1] == null) {
      stroke += segment + (x0 === x ? 'h0.01' : '');
      fill += segment + 'V36H' + x0 + 'Z';
      segment = '';
    }
  });
  return (
    <Hint label={note}>
      <div className={'metric ' + colour} tabIndex={0}>
        <div>
          <Icon />
          {label}
        </div>
        <strong>
          {value ?? '—'}
          {value && unit && <small>{unit}</small>}
        </strong>
        {stroke && points.length > 1 && (
          <svg viewBox="0 0 100 36" preserveAspectRatio="none" aria-hidden="true">
            <defs>
              <linearGradient id={id} x2="0" y2="1">
                <stop stopColor="currentColor" stopOpacity=".25" />
                <stop offset="1" stopColor="currentColor" stopOpacity="0" />
              </linearGradient>
            </defs>
            <path d={fill} fill={'url(#' + id + ')'} />
            <path
              d={stroke}
              stroke="currentColor"
              strokeWidth="1.5"
              strokeLinecap="round"
              strokeLinejoin="round"
              vectorEffect="non-scaling-stroke"
              fill="none"
            />
          </svg>
        )}
      </div>
    </Hint>
  );
}

export function OverviewView() {
  const { rec, range, sel, threads } = useProfile();
  const { t, d } = useText();
  const sum = useQuery<SummaryResponse>('get_summary', sel.window ? range : null);
  const s = sel.window ? sum : rec.summary;
  const f = s?.frameMetrics;
  const win = sel.window ?? rec.summary.window;
  const duration = Number(win.endNs) - Number(win.startNs);
  const hasFrames = rec.capabilities.frames !== 'unavailable';
  const chart = useQuery<FrameChart>('get_frame_chart', hasFrames ? range : null);
  const history = useQuery<TimelineResponse>('get_timeline', {
    ...(hasFrames ? range : { ...threads, eventType: sel.eventType }),
    buckets: Math.max(1, Math.min(duration, hasFrames ? 46 : 360)),
  });
  const b = history?.buckets ?? [];
  const trends = useMemo(() => frameTrends(chart, history?.buckets ?? []), [chart, history]);
  const o = d.overview;
  const gc = Boolean(Number(rec.summary.eventTypeCounts['jdk.GCPhasePause']));
  const source = rec.summary.sampleSources.find(
    (item) => item.eventType === sel.eventType && hasAmount(item.unit),
  );
  const sourceTotal = source && history ? b.reduce((sum, p) => sum + p.weight, 0) : null;
  const seconds = sourceTotal != null && sourceTotal >= 1e10;
  const hasAllocations = rec.summary.sampleSources.some(
    (item) => item.eventType === 'jdk.ObjectAllocationSample' || item.eventType === 'tlab',
  );
  const note = t('曲线按时间分段统计', 'Trend calculated per time bucket');
  return (
    <>
      <div className="metrics" aria-busy={!s}>
        {hasFrames ? (
          <>
            <Metric
              icon={Gauge}
              label={o.avgFps}
              value={f?.avg_fps.toFixed(1)}
              note={
                f
                  ? formatInt(f.complete_frame_count) + t(' 个完整帧 · ', ' complete frames · ') + note
                  : t('选区内没有完整活动帧', 'No complete active frames in range')
              }
              points={trends.map((p) => p.avg_fps)}
              colour="teal"
            />
            <Metric
              icon={TrendingDown}
              label="1% Low"
              value={f?.low_1pct_fps.toFixed(1)}
              unit="FPS"
              note={
                t('最慢 1% 帧平均耗时的倒数 · ', 'Inverse mean duration of the slowest 1% · ') + note
              }
              points={trends.map((p) => p.low_fps)}
              colour="blue"
            />
            <Metric
              icon={Timer}
              label={o.avgFrameMs}
              value={f?.avg_frame_ms.toFixed(2)}
              unit="ms"
              note={
                f
                  ? 'P50 ' +
                    f.p50_ms.toFixed(2) +
                    ' · P95 ' +
                    f.p95_ms.toFixed(2) +
                    ' · P99 ' +
                    f.p99_ms.toFixed(2) +
                    ' ms'
                  : t('无完整活动帧', 'No complete active frames')
              }
              points={trends.map((p) => (p.avg_fps ? 1000 / p.avg_fps : null))}
              colour="amber"
            />
            <Metric
              icon={FastForward}
              label={o.simSpeed}
              value={f?.combat_sim_speed_pct?.toFixed(1)}
              unit="%"
              note={t('有效战斗帧的推进时间 ÷ 实际时间', 'Simulation time / elapsed combat time')}
              points={trends.map((p) => p.sim_speed_pct)}
              colour="pink"
            />
            <Metric
              icon={ChartNoAxesCombined}
              label={t('P99 帧时', 'P99 frame time')}
              value={f?.p99_ms.toFixed(2)}
              unit="ms"
              note={t(
                '99% 的完整活动帧耗时不超过此值',
                '99th percentile of complete active frame times',
              )}
              points={trends.map((p) => p.p99_frame_ms)}
              colour="violet"
            />
          </>
        ) : (
          <>
            <Metric
              icon={Hourglass}
              label={o.duration}
              value={clock(duration, 2)}
              note={d.controls.window}
              colour="blue"
            />
            <Metric
              icon={Database}
              label={o.fileSize}
              value={formatBytes(rec.example ? rec.summary.fileBytes : rec.sourceBytes)}
              note={rec.summary.source}
              colour="teal"
            />
            <Metric
              icon={Cpu}
              label={t('观测线程', 'Observed threads')}
              value={s ? formatInt(s.threads.filter((i) => Number(i.samples) > 0).length) : undefined}
              note={t(
                '选区内记录到开销的线程，包含等待中的线程',
                'Threads with recorded costs in this range, including waiting threads',
              )}
              colour="amber"
            />
            <Metric
              icon={Activity}
              label={o.capGc}
              value={gc && s ? formatNsToMs(s.gcPauseUnionNs) : undefined}
              note={gc ? o.gcUnion : t('未记录 GCPhasePause', 'No GCPhasePause events')}
              points={gc ? b.map((p) => Number(p.gc_pause_ns)) : []}
              colour="pink"
            />
            {source ? (
              <Metric
                icon={source.unit === 'ns' ? Timer : MemoryStick}
                label={sourceLabel(source, t)}
                value={
                  sourceTotal
                    ? source.unit === 'ns'
                      ? (sourceTotal / (seconds ? 1e9 : 1e6)).toFixed(2)
                      : formatBytes(sourceTotal)
                    : undefined
                }
                unit={source.unit === 'ns' ? (seconds ? 's' : 'ms') : undefined}
                note={sourceHint(source, t)}
                points={sourceTotal ? b.map((p) => p.weight) : []}
                colour="violet"
              />
            ) : (
              <Metric
                icon={MemoryStick}
                label={t('对象分配量', 'Allocated')}
                value={
                  hasAllocations && history
                    ? formatBytes(b.reduce((sum, p) => sum + p.allocation_bytes, 0))
                    : undefined
                }
                note={t(
                  '选区内按 JFR 分配权重估计的字节数',
                  'Estimated allocated bytes from JFR allocation weights',
                )}
                points={hasAllocations ? b.map((p) => p.allocation_bytes) : []}
                colour="violet"
              />
            )}
          </>
        )}
      </div>
      <TimelineView chart={chart} history={hasFrames ? undefined : history} />
      <SystemResourcesView />
    </>
  );
}
export function Metadata({
  onClose,
  exportJfr,
  busy,
}: {
  onClose: () => void;
  exportJfr: () => void;
  busy: boolean;
}) {
  const { rec, range, sel } = useProfile();
  const { t, d, locale } = useText();
  const s = rec.summary,
    e = s.environment,
    cpu = s.cpuInfo,
    v = s.session,
    c = s.capabilities,
    o = d.overview;
  const cpuText = (() => {
    const model = formatCpuModel(cpu, e?.cpu_model);
    const topology =
      cpu && cpu.cores > 0
        ? cpu.hwThreads > cpu.cores
          ? cpu.cores + t(' 核 / ', ' cores / ') + cpu.hwThreads + t(' 线程', ' threads')
          : cpu.cores + t(' 核', ' cores')
        : e?.cpu_cores
          ? e.cpu_cores + t(' 核', ' cores')
          : '';
    if (model && topology) return model + ' · ' + topology;
    return model || topology || null;
  })();
  const selected = useQuery<SummaryResponse>('get_summary', sel.window ? range : null);
  const stats = sel.window ? selected : rec.summary;
  const f = stats?.frameMetrics;
  return (
    <Sheet title={t('录制详情', 'Recording details')} onClose={onClose}>
      <h3>
        <Database />
        {rec.alias}
      </h3>
      {rec.example ? (
        <p>
          {t(
            '合成事件示例，用于体验分析流程。该示例没有关联的 JFR 文件或硬件快照。',
            'Synthetic events for exploring the profiler. No JFR file or hardware snapshot is attached.',
          )}
        </p>
      ) : (
        <>
          <button disabled={busy} onClick={exportJfr}>
            <Download />
            {t('导出原始 JFR', 'Export original JFR')}
          </button>
          <Facts
            items={[
              [
                t('录制起点', 'Origin'),
                new Date(Number(s.originEpochNanos) / 1e6).toLocaleString(locale),
              ],
              [
                t('录制格式', 'Format'),
                rec.format === 'zstd'
                  ? 'JFR · Zstandard'
                  : rec.format === 'ssojfr'
                    ? t('SSOJFR · 实验', 'SSOJFR · Experimental')
                    : 'JFR',
              ],
              [o.fileSize, formatBytes(rec.sourceBytes)],
              ...(rec.format !== 'jfr'
                ? [[t('原始 JFR', 'Original JFR'), formatBytes(s.fileBytes)] as [string, string]]
                : []),
              [o.chunksCount, s.chunkCount],
              ['SSO', v?.build],
              ['Starsector', v?.game_build],
              [t('录制档位', 'Preset'), v?.preset],
              [t('记录模式', 'Recording mode'), v?.profile_event],
              [t('命名空间', 'Namespace'), v?.namespace],
              [d.controls.symbols, rec.mappingLabel],
            ]}
          />
        </>
      )}
      {(e || cpuText) && (
        <>
          <h3>
            <Monitor />
            {t('运行环境', 'Environment')}
          </h3>
          <Facts
            items={[
              ...(e ? [[t('系统', 'OS'), e.os_name + ' · ' + e.os_arch] as [string, string]] : []),
              ...(cpuText ? [['CPU', cpuText] as [string, string]] : []),
              ...(e
                ? ([
                    ['Java', e.java_version],
                    ['GPU', e.gl_renderer],
                    ['OpenGL', e.gl_version],
                    ['Flare2D', e.flare_tier],
                    [
                      t('显示', 'Display'),
                      e.width_px +
                        ' × ' +
                        e.height_px +
                        ' · ' +
                        e.max_fps +
                        ' FPS · VSync ' +
                        (e.vsync ? 'On' : 'Off'),
                    ],
                  ] as [string, string][])
                : []),
            ]}
          />
          {e && (
            <details>
              <summary>Mods · {e.mod_count}</summary>
              <p>{e.mods_summary.split(',').join(', ')}</p>
            </details>
          )}
        </>
      )}
      <h3>
        <Layers />
        {o.capabilities}
      </h3>
      <Facts
        items={[
          [o.capHotspots, d.coverage[c.hotspots]],
          [
            d.controls.event,
            s.sampleSources
              .map((x) =>
                [
                  sourceLabel(x, t),
                  x.engine,
                  x.intervalNs &&
                    (Number(x.intervalNs) < 1e6
                      ? Number(x.intervalNs) / 1000 + ' µs'
                      : formatNsToMs(x.intervalNs)),
                ]
                  .filter(Boolean)
                  .join(' · '),
              )
              .join(' / ') || t('未录制调用栈', 'No stack data'),
          ],
          [
            t('录制内模组索引', 'Embedded mod index'),
            rec.hasModIndex
              ? t(
                  rec.modSourceCount + ' 个模组 · ' + rec.matchedClassCount + ' 个匹配类',
                  rec.modSourceCount + ' mods · ' + rec.matchedClassCount + ' classes matched',
                )
              : t('录制未提供', 'Not recorded'),
          ],
          [o.capFrames, d.coverage[c.frames]],
          [o.capWaits, d.coverage[c.waits]],
          [o.capRender, d.coverage[c.render_stats]],
          [o.capWorker, d.coverage[c.worker_stats]],
          [o.capGc, d.coverage[c.gc]],
          ...(c.system_stats ? [[o.capSystem, d.coverage[c.system_stats]] as [string, string]] : []),
        ]}
      />
      <h3>
        <Activity />
        {sel.window ? d.controls.window : d.controls.fullWindow}
      </h3>
      {f ? (
        <Facts
          items={[
            [t('完整帧', 'Complete frames'), formatInt(f.complete_frame_count)],
            [o.avgFps, f.avg_fps.toFixed(2)],
            ['1% / 0.1% Low', f.low_1pct_fps.toFixed(2) + ' / ' + f.low_0_1pct_fps.toFixed(2) + ' FPS'],
            [
              'P50 / P95 / P99',
              [f.p50_ms, f.p95_ms, f.p99_ms].map((n) => n.toFixed(2)).join(' / ') + ' ms',
            ],
            [o.simSpeed, f.combat_sim_speed_pct != null ? f.combat_sim_speed_pct.toFixed(2) + '%' : '—'],
          ]}
        />
      ) : (
        <p>{s.frameMetrics ? t('没有完整活动帧', 'No complete active frames') : o.noFramesHint}</p>
      )}
      <Facts
        items={[
          [
            o.gcUnion,
            Number(s.eventTypeCounts['jdk.GCPhasePause']) && stats
              ? formatNsToMs(stats.gcPauseUnionNs)
              : '—',
          ],
        ]}
      />
      <details>
        <summary>{o.limitations}</summary>
        <p>{stats?.limitations.join(' · ')}</p>
      </details>
      <details>
        <summary>
          {t('计时与诊断事件 · 整份录制', 'Timing and diagnostic events · full recording')}
        </summary>
        <Facts
          items={Object.entries(s.eventTypeCounts)
            .filter(
              ([name]) =>
                ![
                  'jdk.ExecutionSample',
                  'jdk.NativeMethodSample',
                  'jdk.ObjectAllocationSample',
                  'profiler.WallClockSample',
                ].includes(name),
            )
            .sort((a, b) => Number(b[1]) - Number(a[1]))
            .map(([k, n]) => [k, formatInt(n)])}
        />
      </details>
    </Sheet>
  );
}
