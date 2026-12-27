import { Workspace, useProfile, useQuery, useText } from '../workspace';
import { useState } from 'react';
import { Focus, Network, Timer, ListTree } from 'lucide-react';
import { CallTreeView, type PinState } from './CallTreeView';
import type {
  SelectionState,
  InspectFrameResponse,
  SlowFramesResponse,
  SubmissionDetailDto,
} from '../types/protocol';
import { clock, formatNsToMs } from '../utils/format';
import { Choice, Empty, Pending } from './ui';

function Submissions({ rows, title }: { rows: SubmissionDetailDto[]; title: string }) {
  const { t } = useText();
  if (!rows.length) return null;
  return (
    <section>
      <h3>{title}</h3>
      <div className="scroll">
        <table>
          <thead>
            <tr>
              <th>ID</th>
              <th>{t('来源帧', 'Frame')}</th>
              <th>{t('类型', 'Kind')}</th>
              <th>{t('队列深度', 'Queue depth')}</th>
              <th>{t('状态', 'Status')}</th>
              <th>Replay / Present</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((s) => (
              <tr key={s.submissionId}>
                <td>#{s.submissionId}</td>
                <td>{s.frameId ? '#' + s.frameId : '—'}</td>
                <td>{s.kind}</td>
                <td>{s.depth}</td>
                <td>{s.status}</td>
                <td>
                  {s.replaySlices.map((r) => (
                    <div key={r.sliceIndex}>
                      #{r.sliceIndex} · {r.durationMs.toFixed(2)} ms · {r.outcome}
                    </div>
                  ))}
                  {s.present && (
                    <div>
                      {s.present.action} · {s.present.durationMs.toFixed(2)} ms · {s.present.outcome}
                    </div>
                  )}
                  {!s.present && !s.replaySlices.length && '—'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
function FrameDetail({
  id,
  select,
  budget,
}: {
  id: string;
  select: (id: string) => void;
  budget: number;
}) {
  const profile = useProfile();
  const { base, change } = profile;
  const hasStacks = profile.rec.summary.sampleSources.length > 0;
  const [inspectWaits, showDetails] = useState(false);
  const details = inspectWaits || !hasStacks;
  const [pins, pin] = useState<PinState[]>([]);
  const [filters, setFilters] = useState<SelectionState>(() => ({
    ...profile.sel,
    root: null,
    attribution: null,
    callers: false,
  }));
  const { d, t } = useText();
  const data = useQuery<InspectFrameResponse>('inspect_frame', { ...base, frameId: id, context: 2 });
  if (!data) return <Pending failed={data === null} />;
  const f = data.frame;
  if (!f) return <Empty>{d.frames.selectPrompt}</Empty>;
  const validWindow = Number(f.startNs) >= 0 && Number(f.endNs) > Number(f.startNs);
  const window = { startNs: f.startNs, endNs: f.endNs };
  return (
    <div className="frame-detail">
      <div className="frame-summary">
        <div className="line">
          <h3>
            <Timer />#{id} · {f.durationMs.toFixed(2)} ms
          </h3>
          <div className="row">
            <button disabled={!validWindow} onClick={() => change({ window })}>
              <Focus />
              {d.timeline.zoomAction}
            </button>
            <button disabled={!hasStacks} aria-pressed={!details} onClick={() => showDetails(false)}>
              <Network />
              {t('本帧调用树', 'Frame tree')}
            </button>
            <button aria-pressed={details} onClick={() => showDetails(true)}>
              <ListTree />
              {t('等待与提交', 'Waits & submissions')}
            </button>
          </div>
        </div>
        <p>
          {clock(f.startNs, 4)} – {clock(f.endNs, 4)} · {d.frames.colSim} {f.simDeltaMs.toFixed(2)} ms ·{' '}
          {f.paused ? t('暂停', 'Paused') : f.status}
        </p>
        <div className="neighbors" aria-label={d.frames.contextStrip}>
          {data.contextFrames.map((n) => (
            <button key={n.frameId} aria-pressed={n.frameId === id} onClick={() => select(n.frameId)}>
              <small>#{n.frameId}</small>
              <b className={n.durationMs > budget ? 'over' : ''}>{n.durationMs.toFixed(2)} ms</b>
            </button>
          ))}
        </div>
      </div>
      {!details ? (
        validWindow ? (
          <div className="frame-tree">
            <Workspace.Provider
              value={{
                ...profile,
                page: 'tree',
                sel: { ...filters, window },
                change: (patch) => setFilters((old) => ({ ...old, ...patch })),
              }}
            >
              <CallTreeView pins={pins} pin={pin} />
            </Workspace.Provider>
          </div>
        ) : (
          <Empty>{t('该帧没有有效时间区间。', 'No valid time range for this frame.')}</Empty>
        )
      ) : (
        <div className="stack frame-diagnostics">
          {!!data.works.length && (
            <section>
              <h3>{d.frames.works}</h3>
              {data.works.map((w, i) => (
                <div key={i} className="span-row">
                  <code title={w.kind} className="truncate">
                    {w.kind}
                    {w.batchId ? ' #' + w.batchId : ''}
                  </code>
                  <span className="track">
                    <i
                      className="violet"
                      style={{
                        left: (Number(w.startNs) - Number(f.startNs)) / 1e4 / f.durationMs + '%',
                        width: (w.durationMs / f.durationMs) * 100 + '%',
                      }}
                    />
                  </span>
                  {w.durationMs.toFixed(2)} ms
                </div>
              ))}
            </section>
          )}
          <section>
            <h3>{d.frames.waits}</h3>
            {data.waits.length ? (
              <div className="scroll">
                <table>
                  <thead>
                    <tr>
                      <th>{t('原因', 'Reason')}</th>
                      <th>
                        {t('耗时', 'Time')} <small>ms</small>
                      </th>
                      <th>{t('目标', 'Target')}</th>
                      <th>{t('回放与呈递重叠', 'Replay / present overlap')}</th>
                      <th>{d.frames.unexplained}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.waits.map((w, i) => (
                      <tr key={i}>
                        <td>{w.reason}</td>
                        <td>{w.durationMs.toFixed(2)}</td>
                        <td>
                          {w.targetKind}
                          {w.targetId ? ' #' + w.targetId : ''}
                          {w.targetSourceFrameId && (
                            <button className="link" onClick={() => select(w.targetSourceFrameId!)}>
                              {' '}
                              ← {t('帧', 'Frame')} #{w.targetSourceFrameId}
                            </button>
                          )}
                        </td>
                        <td>{formatNsToMs(w.targetOverlapNs)}</td>
                        <td>{formatNsToMs(w.unexplainedNs)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ) : (
              <p>{t('该帧没有记录 Flare2D 等待区间。', 'No Flare2D wait spans for this frame.')}</p>
            )}
          </section>
          <Submissions rows={data.submissions} title={d.frames.submissions} />
          <Submissions rows={data.referencedSubmissions} title={d.frames.referencedSubmissions} />
        </div>
      )}
    </div>
  );
}
export function FramesView() {
  const { range, rec } = useProfile();
  const { t, d } = useText();
  const [input, set] = useState('16.67');
  const [ratio, filter] = useState('all');
  const [id, select] = useState('');
  const budget = Number(input);
  const valid = Number.isFinite(budget) && budget >= 0.01;
  const result = useQuery<SlowFramesResponse>(
    'find_slow_frames',
    valid
      ? {
          ...range,
          budgetMs: budget,
          worstRatio: ratio === 'all' ? null : Number(ratio),
          limit: ratio === 'all' ? 40 : 200,
        }
      : null,
  );
  const current = id || result?.frames[0]?.frameId;
  if (rec.capabilities.frames === 'unavailable') return <Empty>{d.frames.unavailableDesc}</Empty>;
  return (
    <>
      <div className="toolbar">
        <Choice
          label={t('慢帧筛选', 'Slow frames')}
          value={ratio}
          options={[
            ['all', d.frames.filterAll],
            ['0.01', d.frames.filterWorst1],
            ['0.05', d.frames.filterWorst5],
          ]}
          onChange={(v) => {
            filter(v);
            select('');
          }}
        />
        <label>
          {d.frames.budgetLabel}{' '}
          <input
            type="number"
            min="0.01"
            step="any"
            value={input}
            aria-invalid={!valid}
            onChange={(e) => set(e.target.value)}
          />
        </label>
        {result?.metrics && (
          <small>
            P95 {result.metrics.p95_ms.toFixed(2)} ms · P99 {result.metrics.p99_ms.toFixed(2)} ms · 0.1%
            Low {result.metrics.low_0_1pct_fps.toFixed(1)} FPS
          </small>
        )}
      </div>
      {!valid ? (
        <Empty>{t('帧预算至少为 0.01 ms。', 'Budget must be at least 0.01 ms.')}</Empty>
      ) : !result ? (
        <Pending failed={result === null} />
      ) : !current || !result.frames.length ? (
        <Empty>
          {t(
            '选区内没有完整的非暂停帧，请扩大时间范围。',
            'No complete unpaused frames. Widen the range.',
          )}
        </Empty>
      ) : (
        <div className="frames">
          <div className="scroll">
            <table>
              <thead>
                <tr>
                  <th>{d.frames.colFrameId}</th>
                  <th>
                    {t('耗时', 'Time')} <small>ms</small>
                  </th>
                  <th>
                    {d.frames.colExcess} <small>ms</small>
                  </th>
                  <th>
                    {t('推进量', 'Sim')} <small>ms</small>
                  </th>
                </tr>
              </thead>
              <tbody>
                {result.frames.map((f) => (
                  <tr
                    key={f.frameId}
                    className={current === f.frameId ? 'selected' : ''}
                    onClick={() => select(f.frameId)}
                  >
                    <td>
                      <button className="link" aria-pressed={current === f.frameId}>
                        #{f.frameId}
                      </button>
                    </td>
                    <td>{f.durationMs.toFixed(2)}</td>
                    <td>
                      {f.budgetExcessMs > 0 ? (
                        <span className="over">+{f.budgetExcessMs.toFixed(2)}</span>
                      ) : (
                        '—'
                      )}
                    </td>
                    <td>{f.simDeltaMs.toFixed(2)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            {result.frames.length === 200 && <p>{t('最多显示 200 帧', 'Showing up to 200 frames')}</p>}
          </div>
          <FrameDetail key={current} id={current} select={select} budget={budget} />
        </div>
      )}
    </>
  );
}
