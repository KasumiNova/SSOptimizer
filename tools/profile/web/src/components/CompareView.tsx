import { ModBadge } from './CallRows';
import { useProfile, useQuery, useText } from '../workspace';
import { useState } from 'react';
import { ArrowLeftRight, FolderOpen } from 'lucide-react';
import type { CompareResult, OpenRecordingInfo } from '../types/protocol';
import { formatPct } from '../utils/format';
import { absoluteWeight, hasAmount, sourceLabel } from '../utils/sampleSources';
import { Choice, Empty, IconButton, Pending } from './ui';
import { MetricChoice, Sources } from './SampleFilters';

export function CompareView({
  recordings,
  open,
}: {
  recordings: OpenRecordingInfo[];
  open: () => void;
}) {
  const { rec, sel } = useProfile();
  const { t, d } = useText();
  const [a, before] = useState(recordings.find((r) => r !== rec)?.recordingId ?? rec.recordingId);
  const [b, after] = useState(rec.recordingId);
  const [groupBy, group] = useState('method');
  const [swap, flip] = useState(false);
  const [role, choose] = useState(sel.threadRole);
  const [source, select] = useState(sel.eventType);
  const left = recordings.find((r) => r.recordingId === a)!.summary.sampleSources;
  const right = recordings.find((r) => r.recordingId === b)!.summary.sampleSources;
  const shared = left.filter((x) =>
    right.some((y) => y.eventType === x.eventType && x.counter === y.counter && x.unit === y.unit),
  );
  const selected = shared.find((x) => x.eventType === source) ?? shared[0];
  const same = a === b;
  const useWindow = same && !!sel.window && a === rec.recordingId;
  const ready = !same || useWindow;
  const c = d.compare;
  const result = useQuery<CompareResult>(
    'compare_profiles',
    ready && selected
      ? {
          beforeRecordingId: a,
          afterRecordingId: b,
          beforeThreadRole: role || undefined,
          afterThreadRole: role || undefined,
          beforeWindow: useWindow && swap ? sel.window : null,
          afterWindow: useWindow && !swap ? sel.window : null,
          groupBy,
          limit: 200,
          eventType: selected.eventType,
          metric: groupBy === 'method' ? sel.metric : 'self',
          symbolMode: sel.symbolMode,
        }
      : null,
  );
  const names = recordings.map((r) => [r.recordingId, r.alias + ' · ' + r.recordingId] as const);
  const status =
    result?.comparability === 'comparable'
      ? c.compComparable
      : result?.comparability === 'conditional'
        ? c.compConditional
        : c.compIncomparable;
  return (
    <>
      <div className="toolbar">
        <label>
          {c.beforeLabel}
          <Choice label={c.beforeLabel} value={a} onChange={before} options={names} />
        </label>
        <IconButton
          label={t('交换', 'Swap')}
          icon={ArrowLeftRight}
          onClick={() => {
            before(b);
            after(a);
            flip(!swap);
          }}
        />
        <label>
          {c.afterLabel}
          <Choice label={c.afterLabel} value={b} onChange={after} options={names} />
        </label>
        <button onClick={open}>
          <FolderOpen />
          {d.importJfr}
        </button>
      </div>
      {!ready ? (
        <Empty>
          {t(
            '打开另一份录制，或在时间轴框选一段，与当前完整录制比较。',
            'Open another recording or select a timeline range to compare with the full recording.',
          )}
        </Empty>
      ) : !selected ? (
        <Empty>
          {t(
            '两份录制没有相同类型和单位的开销数据。',
            'These recordings share no cost type with matching units.',
          )}
        </Empty>
      ) : (
        <>
          <div className="toolbar">
            <Choice
              label={t('分组', 'Group by')}
              value={groupBy}
              onChange={group}
              options={[
                ['method', c.groupMethod],
                ['subsystem', c.groupSubsystem],
              ]}
            />
            <Choice
              label={d.controls.thread}
              value={role}
              onChange={choose}
              options={
                [
                  ['', d.controls.allThreads],
                  ['main', d.controls.roleMain],
                  ['render', d.controls.roleRender],
                  ['shared_worker', d.controls.roleWorker],
                  ['jvm', d.controls.roleJvm],
                  ['other', t('其他', 'Other')],
                ] as const
              }
            />
            <Sources comparison={{ sources: shared, selected: selected.eventType, select }} />
            {groupBy === 'method' ? <MetricChoice /> : <small>{d.controls.metricSelf}</small>}
            <small>
              {useWindow
                ? swap
                  ? t('选区 → 整份', 'Selection → Full')
                  : t('整份 → 选区', 'Full → Selection')
                : t('整份 → 整份', 'Full → Full')}
            </small>
          </div>
          {!result ? (
            <Pending failed={result === null} />
          ) : (
            <div className="pad">
              <div className="row">
                <span className="badge">{status}</span>
                {sourceLabel(selected, t)}
                {hasAmount(result.unit) && (
                  <span>
                    {absoluteWeight(result.unit, result.before_denominator)} →{' '}
                    {absoluteWeight(result.unit, result.after_denominator)}
                  </span>
                )}
              </div>
              {result.environment_differences.length > 0 && (
                <details>
                  <summary>
                    {c.envDiffs} · {result.environment_differences.length}
                  </summary>
                  {result.environment_differences.map((x) => (
                    <p key={x}>{x}</p>
                  ))}
                </details>
              )}
              {result.before_denominator === '0' || result.after_denominator === '0' ? (
                <Empty>{d.calltree.empty}</Empty>
              ) : (
                <div className="scroll">
                  <table>
                    <thead>
                      <tr>
                        <th>{c.colKey}</th>
                        <th>{c.colBefore}</th>
                        <th>{c.colAfter}</th>
                        <th>{c.colDelta}</th>
                        <th>{c.colRel}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {result.rows.map((r) => (
                        <tr key={r.key}>
                          <td>
                            <code className="truncate" title={r.key}>
                              {r.key}
                            </code>
                          </td>
                          <td>
                            {formatPct(r.before_share)}
                            {r.before_mod_id && (
                              <ModBadge id={r.before_mod_id} name={r.before_mod_name} />
                            )}
                            {hasAmount(result.unit) &&
                              ' · ' + absoluteWeight(result.unit, r.before_weight)}
                          </td>
                          <td>
                            {formatPct(r.after_share)}
                            {r.after_mod_id && <ModBadge id={r.after_mod_id} name={r.after_mod_name} />}
                            {hasAmount(result.unit) &&
                              ' · ' + absoluteWeight(result.unit, r.after_weight)}
                          </td>
                          <td
                            className={
                              r.delta_pct_points > 0
                                ? 'pink'
                                : r.delta_pct_points < 0
                                  ? 'teal'
                                  : 'neutral'
                            }
                          >
                            {r.delta_pct_points > 0 ? '+' : ''}
                            {r.delta_pct_points.toFixed(2)} pp
                          </td>
                          <td>
                            {r.relative_change === null
                              ? t('新增', 'New')
                              : formatPct(r.relative_change, 1)}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          )}
        </>
      )}
    </>
  );
}
