import { useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { keepMovedFocus } from './ui';
import * as Popover from '@radix-ui/react-popover';
import { Check, ChevronDown, Clock3, Layers, Search } from 'lucide-react';
import { useProfile, useText } from '../workspace';
import type { ThreadBranch, ThreadRole, ThreadSummaryDto } from '../types/protocol';
import { formatInt, formatPct } from '../utils/format';

export function threadLabel(thread: ThreadSummaryDto, unnamed: string) {
  const name = thread.name || unnamed;
  const id = thread.javaThreadId === '0' ? thread.threadId : '#' + thread.javaThreadId;
  return { name, id, label: name + ' · ' + id };
}

const rowHeight = 30;
const maxRows = 10;

export function individual(th: ThreadSummaryDto, unnamed: string): ThreadBranch {
  return { threadIds: [th.threadId], symbol: threadLabel(th, unnamed).label };
}

type Pool = ThreadBranch & { avgCpuPct: number | null; idleNative: boolean };
type Entry = ThreadSummaryDto | Pool;

// Use the same role and pool names as the call tree. Preserve the order of first appearance.
function mergeThreads(items: ThreadSummaryDto[]) {
  const first = new Map<string, number>();
  const entries: Entry[] = [];
  for (const th of items) {
    if (!th.poolName) {
      entries.push(th);
      continue;
    }
    const key = th.role + '/' + th.poolName;
    const index = first.get(key);
    if (index === undefined) {
      first.set(key, entries.length);
      entries.push(th);
      continue;
    }
    const previous = entries[index];
    const pool: Pool =
      'threadIds' in previous
        ? previous
        : {
            symbol: th.poolName,
            threadIds: [previous.threadId],
            avgCpuPct: previous.avgCpuPct ?? null,
            idleNative: !!previous.idleNative,
          };
    pool.threadIds.push(th.threadId);
    pool.avgCpuPct =
      pool.avgCpuPct == null || th.avgCpuPct == null ? null : pool.avgCpuPct + th.avgCpuPct;
    pool.idleNative &&= !!th.idleNative;
    entries[index] = pool;
  }
  return entries.length === items.length ? items : entries;
}

export function ThreadChoice({
  wait,
}: {
  wait?: { thread: ThreadBranch; select: (value: ThreadBranch) => void };
}) {
  const { rec, sel, change } = useProfile();
  const { t, d } = useText();
  const [open, setOpen] = useState(false);
  const items = rec.summary.threads;
  const current = wait?.thread ?? sel.thread;
  const names: Record<ThreadRole | '', string> = {
    '': d.controls.allThreads,
    main: t('主线程', 'Main'),
    render: t('渲染线程', 'Render'),
    shared_worker: t('工作线程', 'Workers'),
    jvm: 'JVM',
    other: t('其他线程', 'Other'),
  };
  const title = current
    ? current.symbol +
      (current.threadIds.length > 1 ? ' · ' + current.threadIds.length + t(' 个线程', ' threads') : '')
    : names[sel.threadRole];
  const merged = useMemo(() => mergeThreads(items), [items]);
  const roles = useMemo(() => {
    const available = new Set(items.map((i) => i.role));
    return (['', 'main', 'render', 'shared_worker', 'jvm', 'other'] as const).filter(
      (role) => !role || available.has(role),
    );
  }, [items]);
  const input = useRef<HTMLInputElement>(null);
  function choose(thread: ThreadBranch | null, threadRole: ThreadRole | '' = '') {
    setOpen(false);
    if (wait && thread) wait.select(thread);
    else change({ thread, threadRole, root: null, attribution: null });
  }
  return (
    <Popover.Root open={open} onOpenChange={setOpen}>
      <Popover.Trigger
        className="control threads"
        aria-label={d.controls.thread}
        aria-description={title}
        title={title}
        onKeyDown={(e) => {
          if (e.key === 'ArrowDown') {
            e.preventDefault();
            setOpen(true);
          }
        }}
      >
        {wait ? <Clock3 /> : <Layers />}
        <span className="truncate">{title}</span>
        <ChevronDown className="chevron" />
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Content
          className="thread-picker"
          align="start"
          sideOffset={6}
          collisionPadding={8}
          aria-label={d.controls.thread}
          onOpenAutoFocus={(e) => {
            e.preventDefault();
            if (window.matchMedia('(pointer: coarse)').matches) {
              input.current!.closest<HTMLElement>('.thread-picker')!.focus({ preventScroll: true });
            } else input.current!.focus({ preventScroll: true });
          }}
          onCloseAutoFocus={keepMovedFocus}
        >
          {!wait && (
            <div className="thread-roles">
              {roles.map((role) => (
                <button
                  key={role}
                  aria-pressed={!current && sel.threadRole === role}
                  onClick={() => choose(null, role)}
                >
                  {names[role]}
                  {!current && sel.threadRole === role && <Check />}
                </button>
              ))}
            </div>
          )}
          <ThreadList items={items} merged={merged} current={current} choose={choose} input={input} />
        </Popover.Content>
      </Popover.Portal>
    </Popover.Root>
  );
}

function ThreadList({
  items,
  merged,
  current,
  choose,
  input,
}: {
  items: ThreadSummaryDto[];
  merged: Entry[];
  current: ThreadBranch | null;
  choose: (thread: ThreadBranch) => void;
  input: React.RefObject<HTMLInputElement | null>;
}) {
  const { t, d } = useText();
  const list = useRef<HTMLDivElement>(null);
  const listId = useId();
  const [query, setQuery] = useState('');
  const { sel, change } = useProfile();
  const entries = useMemo(() => {
    if (!sel.mergePools) return items;
    if (current?.threadIds.length !== 1) return merged;
    const id = current.threadIds[0];
    const pool = merged.findIndex((row) => 'threadIds' in row && row.threadIds.includes(id));
    if (pool < 0) return merged;
    const rows = merged.slice();
    rows.splice(
      pool + 1,
      0,
      items.find((th) => th.threadId === id)!,
    );
    return rows;
  }, [sel.mergePools, items, merged, current]);
  const [first, setFirst] = useState(0);
  const [keyboard, setKeyboard] = useState(false);
  const unnamed = t('未命名线程', 'Unnamed thread');
  const q = query.trim().toLowerCase();
  // A member name or ID remains directly selectable even with grouping enabled.
  const results = useMemo(() => {
    if (!q) return entries;
    const rows: Entry[] = items.filter(
      (th) =>
        (th.name || unnamed).toLowerCase().includes(q) ||
        th.threadId.toLowerCase().includes(q) ||
        (th.javaThreadId !== '0' && ('#' + th.javaThreadId).includes(q)),
    );
    if (!sel.mergePools) return rows;
    return entries.filter((e) => 'threadIds' in e && e.symbol.toLowerCase().includes(q)).concat(rows);
  }, [items, entries, sel.mergePools, q, unnamed]);
  function isSelected(entry: Entry) {
    if (!current) return false;
    return 'threadIds' in entry
      ? current.threadIds.length > 1 && current.threadIds[0] === entry.threadIds[0]
      : current.threadIds.length === 1 && current.threadIds[0] === entry.threadId;
  }
  function select(entry: Entry) {
    choose(
      'threadIds' in entry
        ? { symbol: entry.symbol, threadIds: entry.threadIds }
        : individual(entry, unnamed),
    );
  }
  const [highlight, setActive] = useState<number | null>(null);
  const selected = useMemo(() => (current ? results.findIndex(isSelected) : -1), [results, current]);
  const active = Math.min(Math.max(0, results.length - 1), highlight ?? Math.max(0, selected));
  const start = Math.max(0, Math.min(first, results.length - 1) - 4);
  const end = Math.min(results.length, first + maxRows + 4);
  useLayoutEffect(() => {
    const el = list.current!;
    const y = active * rowHeight;
    if (y < el.scrollTop) el.scrollTop = y;
    else if (y + rowHeight > el.scrollTop + el.clientHeight)
      el.scrollTop = y + rowHeight - el.clientHeight;
    setFirst(Math.floor(el.scrollTop / rowHeight));
  }, [active, results]);
  return (
    <>
      <label className="search">
        <Search />
        <input
          ref={input}
          role="combobox"
          aria-label={t('搜索线程', 'Search threads')}
          aria-expanded={true}
          aria-controls={listId}
          aria-autocomplete="list"
          aria-activedescendant={active >= start && active < end ? listId + '-' + active : undefined}
          autoComplete="off"
          placeholder={t('输入线程名或 ID', 'Thread name or ID')}
          value={query}
          onChange={(e) => {
            setQuery(e.target.value);
            setKeyboard(true);
            setActive(0);
          }}
          onKeyDown={(e) => {
            if (e.nativeEvent.isComposing || !results.length) return;
            const page = Math.max(1, Math.floor(list.current!.clientHeight / rowHeight));
            const last = results.length - 1;
            const keys: Record<string, number> = {
              ArrowDown: active + 1,
              ArrowUp: active - 1,
              PageDown: active + page,
              PageUp: active - page,
              Home: 0,
              End: last,
            };
            if (e.key === 'Enter') {
              e.preventDefault();
              select(results[active]);
            } else if (
              Object.hasOwn(keys, e.key) &&
              !(query && (e.key === 'Home' || e.key === 'End') && !e.ctrlKey)
            ) {
              e.preventDefault();
              setKeyboard(true);
              setActive(Math.max(0, Math.min(last, keys[e.key])));
            }
          }}
        />
        <small role="status">{formatInt(results.length)}</small>
      </label>
      <div className="thread-columns thread-labels">
        {merged.length < items.length ? (
          <label className="pool-toggle">
            <input
              type="checkbox"
              checked={sel.mergePools}
              onChange={(e) => {
                setActive(null);
                change({ mergePools: e.target.checked });
              }}
            />
            {t('合并线程池', 'Merge thread pools')}
          </label>
        ) : (
          <span>{d.controls.thread}</span>
        )}
        <span>
          {merged.length < items.length && sel.mergePools ? t('ID / 数量', 'ID / size') : 'ID'}
        </span>
        <span
          title={t(
            '全录制平均 CPU 负载。线程池显示成员之和，缺少读数时显示 —。',
            'Average CPU load over the recording. Pools sum member loads. A dash means incomplete data.',
          )}
        >
          CPU
        </span>
      </div>
      <div
        ref={list}
        id={listId}
        role="listbox"
        data-keyboard={keyboard || undefined}
        onPointerMove={() => setKeyboard(false)}
        style={{ maxHeight: rowHeight * maxRows }}
        aria-label={t('按线程选择', 'Individual threads')}
        onScroll={(e) => {
          const el = e.currentTarget;
          const top = Math.floor(el.scrollTop / rowHeight);
          setFirst(top);
          if (active < top || active >= top + Math.ceil(el.clientHeight / rowHeight)) {
            setActive(Math.ceil(el.scrollTop / rowHeight));
            setKeyboard(false);
          }
        }}
      >
        <div style={{ height: results.length * rowHeight, paddingTop: start * rowHeight }}>
          {results.slice(start, end).map((th, i) => {
            const index = start + i;
            const pool = 'threadIds' in th;
            const { name, id, label } = pool
              ? {
                  name: th.symbol,
                  id: '× ' + th.threadIds.length,
                  label: th.symbol + ' · ' + th.threadIds.length + t(' 个线程', ' threads'),
                }
              : threadLabel(th, unnamed);
            const current = index === selected;
            return (
              <div
                className="thread-columns"
                id={listId + '-' + index}
                role="option"
                key={pool ? 'pool-' + th.threadIds[0] : th.threadId}
                aria-selected={current}
                aria-posinset={index + 1}
                aria-setsize={results.length}
                data-active={active === index || undefined}
                title={label + (pool || id === th.threadId ? '' : ' · ' + th.threadId)}
                style={{ height: rowHeight }}
                onMouseDown={(e) => e.preventDefault()}
                onClick={() => select(th)}
              >
                <span className="truncate">
                  {pool && <Layers />}
                  <bdi>{name}</bdi>
                </span>
                <span className="truncate">{id}</span>
                <span>
                  {th.idleNative
                    ? t('空闲原生阻塞', 'Idle native')
                    : th.avgCpuPct != null
                      ? formatPct(th.avgCpuPct, 1)
                      : '—'}
                </span>
                {current && <Check />}
              </div>
            );
          })}
        </div>
      </div>
      {!results.length && <p>{t('没有匹配的线程', 'No matching threads')}</p>}
    </>
  );
}
