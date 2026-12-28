import { Cpu, MemoryStick, Timer, Activity } from 'lucide-react';
import { useProfile, useText } from '../workspace';

import type { SampleEventType, SampleSource } from '../types/protocol';
import { sourceLabel } from '../utils/sampleSources';
import { Choice } from './ui';

export function Sources({
  comparison,
}: {
  comparison?: {
    sources: SampleSource[];
    selected: SampleEventType;
    select: (value: SampleEventType) => void;
  };
}) {
  const { t, d } = useText();
  const { sel, change, rec } = useProfile();
  const sources = comparison?.sources ?? rec.summary.sampleSources;
  const event = comparison?.selected ?? sel.eventType;
  const source = sources.find((s) => s.eventType === event);
  if (!source)
    return (
      <button className="control" disabled aria-label={d.controls.event}>
        {t('无开销记录', 'No cost data')}
      </button>
    );
  return (
    <Choice
      label={d.controls.event}
      icon={
        event === 'cpu'
          ? Cpu
          : source.unit === 'bytes'
            ? MemoryStick
            : source.unit === 'ns'
              ? Timer
              : Activity
      }
      value={event}
      options={sources.map((source) => [source.eventType, sourceLabel(source, t)])}
      onChange={comparison?.select ?? ((eventType) => change({ eventType }))}
    />
  );
}
export function MetricChoice() {
  const { sel, change } = useProfile();
  const { d } = useText();
  return (
    <Choice
      label={d.controls.metric}
      value={sel.metric}
      options={
        [
          ['self', d.controls.metricSelf],
          ['inclusive', d.controls.metricInclusive],
        ] as const
      }
      onChange={(metric) => change({ metric })}
    />
  );
}
