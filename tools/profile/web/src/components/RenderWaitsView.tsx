import { useProfile, useQuery, useText } from '../workspace';
import { useState } from 'react';
import { Clock3, Layers3, MemoryStick, Network } from 'lucide-react';
import type {
  MemoryStatsResponse,
  RenderStatsResponse,
  SampleEventType,
  SummaryResponse,
  ThreadBranch,
  WaitsResponse,
} from '../types/protocol';
import { clock, formatBytes, formatInt, formatNsToMs, formatPct } from '../utils/format';
import { Bar, Empty, Facts, Pending } from './ui';
import { ThreadChoice, individual } from './ThreadChoice';
import { sourceLabel } from '../utils/sampleSources';

const wall: SampleEventType = 'profiler.WallClockSample';
const waitSources: Record<string, SampleEventType> = {
  JDK_PARK: 'jdk.ThreadPark',
  JDK_SLEEP: 'jdk.ThreadSleep',
  MONITOR_WAIT: 'jdk.JavaMonitorWait',
  LOCK_CONTENTION: 'jdk.JavaMonitorEnter',
  NATIVE_LOCK: 'profiler.NativeLock',
};

function ThreadLink({ thread, event }: { thread: ThreadBranch; event: SampleEventType }) {
  const { rec, change } = useProfile();
  const { t } = useText();
  const source = rec.summary.sampleSources.find((s) => s.eventType === event);
  if (!source) return null;
  return (
    <button
      className="link"
      onClick={() =>
        change(
          {
            thread,
            threadRole: '',
            eventType: event,
            callers: false,
            root: null,
            attribution: null,
          },
          'tree',
        )
      }
    >
      <Network />
      {sourceLabel(source, t)}
    </button>
  );
}

function Utilization() {
  const { rec, range, sel } = useProfile();
  const { t, d } = useText();
  const hasCpu = rec.summary.sampleSources.some((s) => s.eventType === 'cpu' && s.unit === 'ns');
  const hasWall = rec.summary.sampleSources.some((s) => s.eventType === wall && s.unit === 'ns');
  const selected = useQuery<SummaryResponse>(
    'get_summary',
    sel.window && (hasCpu || hasWall) ? range : null,
  );
  const [expanded, setExpanded] = useState(false);
  if (!hasCpu && !hasWall) return null;
  const summary = sel.window ? selected : rec.summary;
  if (!summary) return <Pending failed={summary === null} />;
  const duration = Number(summary.window.endNs) - Number(summary.window.startNs);
  const rows = summary.threads.filter((row) => Number(row.cpuNs) > 0 || Number(row.wallNs) > 0);
  rows.sort((a, b) => Number(b.cpuNs) - Number(a.cpuNs) || Number(b.wallNs) - Number(a.wallNs));
  if (!rows.length) return null;
  return (
    <details className="utilization" onToggle={(e) => setExpanded(e.currentTarget.open)}>
      <summary>
        {hasCpu
          ? t('全部线程利用率', 'Thread utilization')
          : t('各线程 Wall 时间', 'Wall time by thread')}{' '}
        · {formatInt(rows.length)}
      </summary>
      {hasCpu && (
        <p>
          {t(
            '单核利用率按线程 CPU 耗时除以选区时长估算。短选区可能超过 100%。未观测到的时间显示为「—」。Wall 包含等待和调度延迟，不能直接相减推算等待。',
            'Single-core utilization estimates thread CPU time divided by the selection duration. Short intervals can exceed 100%. A dash means no observation. Wall includes waits and scheduling delays. Subtracting CPU time does not isolate waits.',
          )}
        </p>
      )}
      {expanded && (
        <div className="scroll">
          <table>
            <thead>
              <tr>
                <th>{d.controls.thread}</th>
                {hasCpu && (
                  <>
                    <th>{t('单核利用率 · 估算', 'One core · est.')}</th>
                    <th>{t('CPU 耗时', 'CPU time')}</th>
                  </>
                )}
                {hasWall && <th>{t('Wall 时间', 'Wall time')}</th>}
                <th>{t('查看调用树', 'View tree')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => {
                const thread = individual(row, t('未命名线程', 'Unnamed thread'));
                const usage =
                  Number(row.cpuNs) > 0 && duration > 0 ? Number(row.cpuNs) / duration : null;
                return (
                  <tr key={row.threadId}>
                    <td>{thread.symbol}</td>
                    {hasCpu && (
                      <>
                        <td>
                          {usage != null ? (
                            <span className="usage">
                              <Bar share={usage} colour="teal" />
                              {formatPct(usage, 1)}
                            </span>
                          ) : (
                            '—'
                          )}
                        </td>
                        <td>
                          {row.cpuNs != null && Number(row.cpuNs) > 0 ? formatNsToMs(row.cpuNs) : '—'}
                        </td>
                      </>
                    )}
                    {hasWall && (
                      <td>
                        {row.wallNs != null && Number(row.wallNs) > 0 ? formatNsToMs(row.wallNs) : '—'}
                      </td>
                    )}
                    <td>
                      {Number(row.cpuNs) > 0 && <ThreadLink thread={thread} event="cpu" />}
                      {Number(row.wallNs) > 0 && <ThreadLink thread={thread} event={wall} />}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </details>
  );
}

function WaitPanel({ initial }: { initial: ThreadBranch | null }) {
  const { range } = useProfile();
  const { t, d } = useText();
  const [thread, set] = useState(initial);
  const w = useQuery<WaitsResponse>(
    'analyze_waits',
    thread ? { ...range, threadIds: thread.threadIds } : null,
  );
  if (!thread) return <Empty>{d.render.noWaits}</Empty>;
  const states = Object.entries(w?.wallStates ?? {}).sort((a, b) => Number(b[1]) - Number(a[1]));
  const observed = states.reduce((total, [, value]) => total + Number(value), 0);
  const denom = Number(w?.denominatorNs);
  const sourceNames: Record<string, string> = {
    jdk_threshold_lower_bound: t('阈值事件下限', 'Thresholded lower bound'),
    mixed: t('多种等待来源', 'Mixed wait sources'),
    measured_spans: t('等待区间并集', 'Union of wait intervals'),
    wait_totals: t('SSO 等待汇总', 'SSO wait totals'),
  };
  const share = (ns: string) => (denom > 0 ? formatPct(Number(ns) / denom) : '—');
  return (
    <div className="wait">
      <ThreadChoice wait={{ thread, select: set }} />
      {!w ? (
        <Pending failed={w === null} />
      ) : (
        <>
          {(Number(w.cpuNs) > 0 || Number(w.wallNs) > 0) && (
            <div className="thread-costs">
              {w.cpuNs != null && Number(w.cpuNs) > 0 && (
                <span>
                  <ThreadLink thread={thread} event="cpu" />
                  {formatNsToMs(w.cpuNs)}
                </span>
              )}
              {w.wallNs != null && Number(w.wallNs) > 0 && (
                <span>
                  <ThreadLink thread={thread} event={wall} />
                  {formatNsToMs(w.wallNs)}
                </span>
              )}
            </div>
          )}
          {observed > 0 && (
            <div className="states">
              <small>{t('Wall 线程状态', 'Wall thread state')}</small>
              {states.map(([state, value]) => (
                <span key={state}>
                  {state.replace(/^STATE_/, '')} {formatPct(Number(value) / observed, 1)}
                </span>
              ))}
            </div>
          )}
          {w.coverage === 'unavailable' ? (
            <p>{d.render.noWaits}</p>
          ) : (
            <>
              <div className="line">
                <strong>{share(w.totalWaitNs)}</strong>
                <small>{w.source && (sourceNames[w.source] ?? w.source)}</small>
              </div>
              <p>
                {d.render.totalWait} {formatNsToMs(w.totalWaitNs)} · {d.render.unclassified}{' '}
                {formatNsToMs(w.unclassifiedNs)}
              </p>
              {thread.threadIds.length > 1 && (
                <p>
                  {t('成员观测时长合计 ', 'Combined thread time ')}
                  {formatNsToMs(w.denominatorNs)}
                  {w.limitations.includes('MISSING_THREAD_WAITS') &&
                    t(' · 部分成员未记录等待', ' · Missing waits for some members')}
                  {w.source === 'mixed' &&
                    w.limitations.includes('THRESHOLD_FILTERED') &&
                    t(' · 含阈值过滤事件', ' · Includes thresholded events')}
                </p>
              )}
              {Object.entries(w.byReasonNs)
                .sort((a, b) => Number(b[1]) - Number(a[1]))
                .map(([reason, ns]) => (
                  <div className="reason" key={reason}>
                    <div className="line">
                      <span className="row">
                        <code>{reason}</code>
                        {waitSources[reason] && (
                          <ThreadLink thread={thread} event={waitSources[reason]} />
                        )}
                      </span>
                      <span>
                        {formatNsToMs(ns)} · {share(ns)}
                      </span>
                    </div>
                    <Bar share={denom ? Number(ns) / denom : 0} colour="amber" />
                  </div>
                ))}
            </>
          )}
        </>
      )}
    </div>
  );
}
function Ranking({ title, items }: { title: string; items: Record<string, number> }) {
  const rows = Object.entries(items).sort((a, b) => b[1] - a[1]);
  return (
    <div>
      <h3>{title}</h3>
      {rows.length
        ? rows.map(([key, value]) => (
            <div className="reason" key={key}>
              <div className="line">
                <code>{key}</code>
                {formatInt(value)}
              </div>
              <Bar share={value / Math.max(rows[0][1], 1)} />
            </div>
          ))
        : '—'}
    </div>
  );
}
export function RenderWaitsView() {
  const { rec, range, sel } = useProfile();
  const { t, d } = useText();
  const r = useQuery<RenderStatsResponse>('get_render_stats', range);
  const m = useQuery<MemoryStatsResponse>('get_memory_stats', range);
  const threads = rec.summary.threads;
  const unnamed = t('未命名线程', 'Unnamed thread');
  const primary = threads.find((i) => i.role === (sel.threadRole || 'main')) ?? threads[0];
  const a = sel.thread ?? (primary ? individual(primary, unnamed) : null);
  const b =
    threads.find((i) => i.role === 'render' && !a?.threadIds.includes(i.threadId)) ??
    threads.find((i) => i.role === 'main' && !a?.threadIds.includes(i.threadId));
  const h = d.render;
  return (
    <div className="pad stack">
      <section>
        <h3>
          <Clock3 />
          {h.waitsTitle}
        </h3>
        <div className="columns">
          <WaitPanel initial={a} />
          {b && <WaitPanel initial={individual(b, unnamed)} />}
        </div>
        <Utilization />
        <p>
          {t(
            '占比按单个线程的有效观测时长计算。未归类区间可能包含未记录的等待。',
            'Shares use each thread’s observed time. Unclassified intervals may include unrecorded waits.',
          )}
        </p>
      </section>
      <section>
        <h3>
          <Layers3 />
          {h.flareTitle}
        </h3>
        {!r ? (
          <Pending failed={r === null} />
        ) : r.coverage === 'unavailable' ? (
          <Empty>{h.noRender}</Empty>
        ) : (
          <>
            <Facts
              items={[
                [t('提交数', 'Submissions'), formatInt(r.submissions)],
                [h.draws, formatInt(r.draws)],
                [h.batches, formatInt(r.batches)],
                [h.batchRatio, r.batches ? (r.draws / r.batches).toFixed(2) : '—'],
                [h.uploaded, formatBytes(r.uploadedBytes)],
                [h.wraps, formatInt(r.wraps)],
                [h.fences, formatInt(r.fencesCreated)],
                [h.fenceWait, formatNsToMs(r.fenceWaitNs)],
                [h.stateChanges, formatInt(r.stateChanges)],
                [h.blockingCalls, formatInt(r.blockingCalls)],
              ]}
            />
            <div className="columns">
              <Ranking title={h.breaksByReason} items={r.breaksByReason} />
              <Ranking title={h.blockingSites} items={r.topBlockingSites} />
            </div>
          </>
        )}
      </section>
      <section>
        <h3>
          <MemoryStick />
          {h.memoryTitle}
        </h3>
        {!m ? (
          <Pending failed={m === null} />
        ) : m.coverage === 'unavailable' ? (
          <Empty>{h.noMemory}</Empty>
        ) : (
          <>
            <Facts
              items={[
                [
                  h.maxDirect,
                  m.points.some((p) => Number(p.directUsedBytes) >= 0)
                    ? formatBytes(m.maxDirectUsedBytes)
                    : '—',
                ],
                [
                  h.maxRing,
                  m.points.some((p) => Number(p.ringPeakBytes) >= 0)
                    ? formatBytes(m.maxRingPeakBytes)
                    : '—',
                ],
                [
                  h.maxTex,
                  m.points.some((p) => Number(p.texResidentBytes) >= 0)
                    ? formatBytes(m.maxTexResidentBytes)
                    : '—',
                ],
              ]}
            />
            <details>
              <summary>{t('内存使用明细', 'Memory usage')}</summary>
              <div className="scroll">
                <table>
                  <thead>
                    <tr>
                      <th>{d.tabs.timeline}</th>
                      <th>{d.frames.colFrameId}</th>
                      <th>Direct</th>
                      <th>Ring</th>
                      <th>{t('纹理', 'Textures')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {m.points.map((p, i) => (
                      <tr key={i}>
                        <td>{clock(p.timeNs, 3)}</td>
                        <td>#{p.frameId}</td>
                        <td>{formatBytes(p.directUsedBytes)}</td>
                        <td>{formatBytes(p.ringPeakBytes)}</td>
                        <td>{formatBytes(p.texResidentBytes)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </details>
          </>
        )}
      </section>
    </div>
  );
}
