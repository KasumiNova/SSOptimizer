import { Check, Layers, Cpu, MemoryStick, Timer, Activity } from 'lucide-react';
import { useProfile, useText } from '../workspace';

import type { SampleEventType, SampleSource, ThreadRole, ThreadSummaryDto } from '../types/protocol';
import { sourceLabel } from '../utils/sampleSources';
import { Choice, Divider, Group, Item, Menu } from './ui';

export function threadLabel(thread: ThreadSummaryDto, unnamed: string) {
  const name = thread.name || unnamed;
  const id = thread.javaThreadId === '0' ? thread.threadId : '#' + thread.javaThreadId;
  return { name, id, label: name + ' · ' + id };
}

export function ThreadChoice({ items }: { items: ThreadSummaryDto[] }) {
  const { sel, change } = useProfile();
  const { t, d } = useText();
  const names: Record<ThreadRole, string> = {
    main: t('主线程', 'Main'),
    render: t('渲染线程', 'Render'),
    shared_worker: t('工作线程', 'Workers'),
    jvm: 'JVM',
    other: t('其他线程', 'Other'),
  };
  const roles = [...new Set(items.map((th) => th.role))];
  const selected = items.find((i) => i.threadId === sel.threadId);
  const unnamed = t('未命名线程', 'Unnamed thread');
  const title = selected
    ? threadLabel(selected, unnamed).label
    : sel.threadRole
      ? names[sel.threadRole]
      : d.controls.allThreads;
  return (
    <Menu
      label={d.controls.thread}
      className="threads"
      trigger={
        <>
          <Layers />
          <span className="truncate">{title}</span>
        </>
      }
    >
      <Item onSelect={() => change({ threadId: '', threadRole: '', root: null, attribution: null })}>
        {d.controls.allThreads}
        {!selected && !sel.threadRole && <Check />}
      </Item>
      {roles.map((role) => (
        <Item
          key={role}
          onSelect={() => change({ threadId: '', threadRole: role, root: null, attribution: null })}
        >
          {names[role]}
          {sel.threadRole === role && <Check />}
        </Item>
      ))}
      <Divider />
      <Group>{t('按线程选择', 'Individual threads')}</Group>
      {items.map((th) => (
        <Item
          key={th.threadId}
          onSelect={() =>
            change({ threadId: th.threadId, threadRole: '', root: null, attribution: null })
          }
        >
          <span>
            {threadLabel(th, unnamed).label}
            {th.idleNative
              ? ' · ' + t('空闲原生阻塞', 'Idle native')
              : th.avgCpuPct != null
                ? ' · CPU ' + (th.avgCpuPct * 100).toFixed(1) + '%'
                : ''}
          </span>
          {selected === th && <Check />}
        </Item>
      ))}
    </Menu>
  );
}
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
