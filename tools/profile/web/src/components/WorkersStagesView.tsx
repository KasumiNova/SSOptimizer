import { useProfile, useQuery, useText } from '../workspace';
import { GitFork, ListTree } from 'lucide-react';
import type { StagesResponse, WorkerStatsResponse } from '../types/protocol';
import { clock, formatInt, formatNsToMs, formatPct } from '../utils/format';
import { Bar, Empty, Facts, Pending } from './ui';

function formatNsCompact(ns: number): string {
  if (!Number.isFinite(ns) || ns <= 0) return '0 µs';
  if (ns < 1_000) return `${Math.round(ns)} ns`;
  if (ns < 1_000_000) return `${(ns / 1_000).toFixed(1)} µs`;
  return `${(ns / 1_000_000).toFixed(2)} ms`;
}

export function WorkersStagesView() {
  const { range, rec, change } = useProfile();
  const { t, d } = useText();
  const w = useQuery<WorkerStatsResponse>('get_worker_stats', range);
  const s = useQuery<StagesResponse>('get_stages', range);
  const h = d.workers;
  const count = w ? w.workerSliceWork + w.callerSliceWork : 0;
  const totalSpanNum = w ? Number(w.totalBatchSpanNs) : 0;
  const slowLabel =
    w && w.slowBatchThresholdNs != null && w.slowBatchThresholdNs > 0
      ? `${h.slowBatches} (≥${formatNsCompact(w.slowBatchThresholdNs)})`
      : h.slowBatches;
  const win = range.window ?? rec.summary.window;
  const start = Number(win.startNs),
    duration = Number(win.endNs) - start;
  return (
    <div className="pad stack">
      <section>
        <h3>
          <GitFork />
          {h.strideTitle}
        </h3>
        {!w ? (
          <Pending failed={w === null} />
        ) : w.coverage === 'unavailable' ? (
          <Empty>{h.noStride}</Empty>
        ) : (
          <>
            <Facts
              items={[
                [h.batches, formatInt(w.batchCount)],
                [h.tasks, formatInt(w.totalTasks)],
                [h.totalSpan, formatNsToMs(w.totalBatchSpanNs)],
                [
                  h.smallBatches,
                  w.batchCount > 0
                    ? `${formatInt(w.smallBatchCount)} (${formatPct(w.smallBatchCount / w.batchCount)})`
                    : formatInt(w.smallBatchCount),
                ],
                [slowLabel, formatInt(w.slowBatchCount)],
                [h.slices, w.sliceCount ? formatInt(w.sliceCount) : '—'],
              ]}
            />
            {w.limitations.includes('THRESHOLD_FILTERED') && <p>{h.thresholdFilteredNote}</p>}
            {w.byTag.length > 0 && (
              <div className="scroll">
                <table>
                  <thead>
                    <tr>
                      <th>{h.colTag}</th>
                      <th className="num">{h.colBatches}</th>
                      <th className="num">{h.colTasks}</th>
                      <th className="num">{h.colTotalDur}</th>
                      <th className="num">{h.colAvgDur}</th>
                      <th className="num">{h.colMaxDur}</th>
                      <th className="num">{h.colSmall}</th>
                      <th className="num">{h.colSlow}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {w.byTag.map((row) => {
                      const rowDur = Number(row.totalDurationNs);
                      const share = totalSpanNum > 0 ? rowDur / totalSpanNum : 0;
                      return (
                        <tr key={row.tag}>
                          <td>
                            <code>{row.tag}</code>
                            <Bar share={share} colour="teal" />
                          </td>
                          <td className="num">{formatInt(row.batchCount)}</td>
                          <td className="num">{formatInt(row.totalTasks)}</td>
                          <td className="num">
                            {formatNsToMs(row.totalDurationNs)} ({formatPct(share)})
                          </td>
                          <td className="num">{formatNsCompact(row.avgDurationNs)}</td>
                          <td className="num">{formatNsCompact(row.maxDurationNs)}</td>
                          <td className="num">{formatInt(row.smallBatchCount)}</td>
                          <td className="num">{formatInt(row.slowBatchCount)}</td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
            {count > 0 ? (
              <div className="columns">
                {(
                  [
                    [h.callerWork, w.callerSliceWork],
                    [h.workerWork, w.workerSliceWork],
                  ] as const
                ).map(([label, n]) => (
                  <div className="reason" key={label}>
                    <div className="line">
                      {label}
                      <b>
                        {formatInt(n)} · {formatPct(n / count)}
                      </b>
                    </div>
                    <Bar share={n / count} colour="teal" />
                  </div>
                ))}
              </div>
            ) : (
              <p>
                {t(
                  '没有可用的 stride.Slice 工作量，无法计算线程分担比例。',
                  'No stride.Slice work measurements to calculate the split.',
                )}
              </p>
            )}
          </>
        )}
      </section>
      <section>
        <h3>
          <ListTree />
          {h.stagesTitle}
        </h3>
        {!s ? (
          <Pending failed={s === null} />
        ) : s.stages.length ? (
          <div className="scroll">
            {s.stages.map((stage, i) => (
              <button
                className="span-row"
                key={i}
                title={
                  stage.detail +
                  ' · ' +
                  clock(stage.startNs, 3) +
                  ' – ' +
                  clock(stage.endNs, 3) +
                  ' · ' +
                  stage.threadId
                }
                disabled={Number(stage.startNs) < 0 || Number(stage.startNs) >= Number(stage.endNs)}
                onClick={() =>
                  change(
                    {
                      root: null,
                      attribution: null,
                      callers: false,
                      window: { startNs: stage.startNs, endNs: stage.endNs },
                    },
                    'tree',
                  )
                }
              >
                <span className="truncate">
                  {stage.kind} · {stage.stage}
                </span>
                <span className="track">
                  <i
                    className={stage.kind === 'load' ? 'teal' : 'violet'}
                    style={{
                      left: ((Number(stage.startNs) - start) / duration) * 100 + '%',
                      width: (stage.durationMs * 1e8) / duration + '%',
                    }}
                  />
                </span>
                {stage.durationMs.toFixed(2)} ms
              </button>
            ))}
          </div>
        ) : (
          <Empty>{h.noStages}</Empty>
        )}
      </section>
      {s && s.phases.length > 0 && (
        <section>
          <h3>{h.phasesTitle}</h3>
          <div className="scroll">
            <table>
              <tbody>
                {s.phases.map((p, i) => (
                  <tr key={i}>
                    <td>{clock(p.timeNs, 3)}</td>
                    <td>#{p.phaseId}</td>
                    <td>{p.kind}</td>
                    <td>{p.boundary}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  );
}
