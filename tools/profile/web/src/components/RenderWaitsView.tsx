import { useProfile, useQuery, useText } from '../workspace';
import { useState } from 'react';
import { Clock3, Layers3, MemoryStick } from 'lucide-react';
import type { MemoryStatsResponse, RenderStatsResponse, WaitsResponse } from '../types/protocol';
import { clock, formatBytes, formatInt, formatNsToMs, formatPct } from '../utils/format';
import { Bar, Choice, Empty, Facts, Pending } from './ui';

function WaitPanel({ initial }: { initial: string }) {
  const { range, rec } = useProfile();
  const { t, d } = useText();
  const [id, set] = useState(initial);
  const w = useQuery<WaitsResponse>('analyze_waits', id ? { ...range, threadIds: [id] } : null);
  if (!id) return <Empty>{d.render.noWaits}</Empty>;
  const denom = Number(w?.denominatorNs);
  const share = (ns: string) => (denom > 0 ? formatPct(Number(ns) / denom) : '—');
  return (
    <div className="wait">
      <Choice
        icon={Clock3}
        label={d.controls.thread}
        value={id}
        options={rec.summary.threads.map((th) => [th.threadId, th.name + ' · #' + th.javaThreadId])}
        onChange={set}
      />
      {!w ? (
        <Pending failed={w === null} />
      ) : w.coverage === 'unavailable' ? (
        <Empty>{d.render.noWaits}</Empty>
      ) : (
        <>
          <div className="line">
            <strong>{share(w.totalWaitNs)}</strong>
            <small>
              {w.source === 'jdk_threshold_lower_bound'
                ? t('JDK 阈值下限', 'JDK lower bound')
                : w.source}
            </small>
          </div>
          <p>
            {d.render.totalWait} {formatNsToMs(w.totalWaitNs)} · {d.render.unclassified}{' '}
            {formatNsToMs(w.unclassifiedNs)}
          </p>
          {Object.entries(w.byReasonNs)
            .sort((a, b) => Number(b[1]) - Number(a[1]))
            .map(([reason, ns]) => (
              <div className="reason" key={reason}>
                <div className="line">
                  <code>{reason}</code>
                  <span>
                    {formatNsToMs(ns)} · {share(ns)}
                  </span>
                </div>
                <Bar share={denom ? Number(ns) / denom : 0} colour="amber" />
              </div>
            ))}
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
  const a =
    sel.threadId ||
    threads.find((i) => i.role === (sel.threadRole || 'main'))?.threadId ||
    threads[0]?.threadId;
  const b =
    threads.find((i) => i.role === 'render' && i.threadId !== a) ??
    threads.find((i) => i.role === 'main' && i.threadId !== a);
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
          {b && <WaitPanel initial={b.threadId} />}
        </div>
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
