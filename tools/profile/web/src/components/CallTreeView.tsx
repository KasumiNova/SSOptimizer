import { ThreadChoice } from './ThreadChoice';
import { MetricChoice, Sources } from './SampleFilters';
import { useProfile, useQuery, useText } from '../workspace';
import {
  useDeferredValue,
  useEffect,
  useMemo,
  useRef,
  useState,
  useLayoutEffect,
  Fragment,
  type Dispatch,
  type SetStateAction,
} from 'react';
import {
  ArrowDownLeft,
  ArrowUpRight,
  Check,
  Pin,
  House,
  Info,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Copy,
  Crosshair,
  GitBranch,
  ListFilter,
  Layers,
  Network,
  Search,
  SlidersHorizontal,
  X,
} from 'lucide-react';
import type {
  TreeRoot,
  SelectionState,
  MethodStep,
  CallTreeNode,
  CallTreeResponse,
  Resolution,
} from '../types/protocol';
import { absoluteWeight, hasAmount, frameLabels } from '../utils/sampleSources';
import { formatInt, formatPct, shortSymbol, tone } from '../utils/format';
import { Choice, Empty, Facts, IconButton, Pending, Sheet, Menu, Item } from './ui';

import * as Dropdown from '@radix-ui/react-dropdown-menu';
import {
  Tree,
  Hotspots,
  Attribution,
  matchesMethod,
  cost,
  type MenuRequest,
  type MethodSelection,
  type OpenMenu,
  type ExpansionOverrides,
} from './CallRows';

function Method({
  selection: { methodId, path, frameType, trace, traceTarget },
  onClose,
  focus,
}: {
  selection: MethodSelection;
  onClose: () => void;
  focus: (id: string, reverse: boolean) => void;
}) {
  const { base, sel, report } = useProfile();
  const { t, d } = useText();
  const [copied, copy] = useState(false);
  const data = useQuery<Resolution>('resolve_symbol', { ...base, methodId, symbolMode: sel.symbolMode });
  const s = data?.symbol;
  return (
    <Sheet title={t('方法详情', 'Method details')} onClose={onClose}>
      {s ? (
        <>
          <code className="method-name">{s.display}</code>
          <div className="row">
            <button className="primary" onClick={() => focus(methodId, false)}>
              <Network />
              {d.calltree.showSubtree}
            </button>
            <button onClick={() => focus(methodId, true)}>
              <GitBranch />
              {d.calltree.showCallers}
            </button>
            <button
              onClick={async () => {
                try {
                  await navigator.clipboard.writeText(s.display);
                  copy(true);
                } catch (err) {
                  report(err);
                }
              }}
            >
              {copied ? <Check /> : <Copy />}
              {copied ? t('已复制', 'Copied') : t('复制', 'Copy')}
            </button>
          </div>
          {path && (
            <>
              <h3>{t('当前调用路径', 'Selected path')}</h3>
              <Facts
                items={[
                  [d.controls.metricSelf, cost(path.node.self_weight, path.denominator, path.unit)],
                  [
                    d.controls.metricInclusive,
                    cost(path.node.inclusive_weight, path.denominator, path.unit),
                  ],
                  ...(hasAmount(path.unit)
                    ? [[d.calltree.colShare, formatPct(path.node.share)] as [string, string]]
                    : []),
                  ...(path.node.exec_weight != null && path.node.wait_weight != null
                    ? ([
                        [
                          t('执行 (估算)', 'Execution (est.)'),
                          cost(path.node.exec_weight, path.denominator, path.unit),
                        ],
                        [
                          t('等待 (实测)', 'Wait (measured)'),
                          cost(path.node.wait_weight, path.denominator, path.unit),
                        ],
                      ] as [string, string][])
                    : []),
                ]}
              />
            </>
          )}
          {trace && (
            <Facts
              items={[
                [t('调用次数', 'Calls'), formatInt(trace.calls)],
                ['P95', absoluteWeight('ns', trace.p95Ns)],
                ['P99', absoluteWeight('ns', trace.p99Ns)],
              ]}
            />
          )}
          <Facts
            items={[
              ...(frameType
                ? [[t('栈帧类型', 'Frame type'), frameLabels[frameType]] as [string, string]]
                : []),
              [d.calltree.colSubsystem, s.subsystem],
              [t('阶段', 'Phase'), s.phase_tag],
              [t('工作类型', 'Work type'), s.work_type],
              [d.calltree.colMod, s.mod_name ? s.mod_name + ' · ' + s.mod_id : s.mod_id],
              [t('匹配规则', 'Matching rule'), s.rule_id],
              [
                t('映射状态', 'Mapping'),
                s.ambiguous
                  ? t('有歧义', 'Ambiguous')
                  : s.mapped
                    ? t('已映射', 'Mapped')
                    : t('原始名', 'Raw'),
              ],
              ['ID', methodId],
            ]}
          />
          <h3>{d.controls.symRaw}</h3>
          <code className="method-name">
            {s.raw_owner && s.raw_owner + '.'}
            {s.raw_name}
            {s.raw_descriptor}
          </code>
          {traceTarget && (
            <>
              <h3>{t('追踪目标', 'Trace target')} · profiler.traceMethod</h3>
              <code className="method-name">{traceTarget}</code>
            </>
          )}
          <p>
            {t(
              '查子树与查调用者会合并包含此方法的路径。右键深入分析可保留当前分支。占比以选区内所选线程的总开销为分母。',
              'Subtree and callers merge paths through this method. Use Focus path to keep the current branch. Shares refer to the full selection.',
            )}
          </p>
        </>
      ) : (
        <Pending failed={data === null} />
      )}
    </Sheet>
  );
}

function PathBar({
  go,
  labels,
}: {
  labels: Record<string, string>;
  go: (root: TreeRoot | null, reverse: boolean, clear?: boolean) => void;
}) {
  const { sel } = useProfile();
  const { t, d } = useText();
  const { root, attribution, callers } = sel;
  const trail = useRef<HTMLDivElement>(null);
  const [overflow, setOverflow] = useState(false);
  useLayoutEffect(() => {
    const el = trail.current;
    if (!el) return;
    const watch = new ResizeObserver(() => {
      setOverflow(el.scrollWidth > el.clientWidth);
      el.scrollLeft = el.scrollWidth;
    });
    watch.observe(el);
    for (const button of el.querySelectorAll('button')) watch.observe(button);
    return () => watch.disconnect();
  }, [root]);

  if (!root && !attribution) return null;
  return (
    <div className="pathbar">
      <button
        className="icon"
        aria-label={t('全部路径', 'All paths')}
        onClick={() => go(null, callers, true)}
      >
        <House />
      </button>
      {attribution && (
        <button className="group-link" onClick={() => go(null, callers)}>
          <span className="truncate">
            {attribution.label} ·{' '}
            {attribution.metric === 'self' ? d.controls.metricSelf : d.controls.metricInclusive}
          </span>
        </button>
      )}
      {root?.thread && (
        <span className="thread-context truncate" title={root.thread.symbol}>
          <Layers /> {root.thread.symbol}
        </span>
      )}
      {root && root.path.length > 1 && overflow && (
        <Menu
          label={t('跳到上级方法', 'Jump to ancestor')}
          className="ancestors"
          trigger={t('上级', 'Ancestors')}
        >
          {root.path.slice(0, -1).map((step, i) => (
            <Item key={i} onSelect={() => go({ ...root, path: root.path.slice(0, i + 1) }, callers)}>
              {i + 1} · {shortSymbol(labels[step.id] ?? step.symbol)}
            </Item>
          ))}
        </Menu>
      )}
      {root && (
        <div className="trail" ref={trail} aria-label={t('方法路径', 'Method path')}>
          {root.path.map((step, i) => (
            <Fragment key={step.id + '-' + i}>
              <ChevronRight />
              <button
                title={labels[step.id] ?? step.symbol}
                aria-current={i === root.path.length - 1 ? 'location' : undefined}
                onClick={() => go({ ...root, path: root.path.slice(0, i + 1) }, callers)}
              >
                {shortSymbol(labels[step.id] ?? step.symbol)}
              </button>
            </Fragment>
          ))}
        </div>
      )}
      <IconButton icon={X} label={d.calltree.clearFocus} onClick={() => go(null, callers, true)} />
    </div>
  );
}

function Flame({
  data,
  q,
  menu,
  inspect,
  focus,
}: {
  data: CallTreeResponse;
  q: string;
  menu: OpenMenu;
  inspect: (s: MethodSelection) => void;
  focus: (root: TreeRoot) => void;
}) {
  const { t } = useText();
  const { sel } = useProfile();
  const container = useRef<HTMLDivElement>(null);
  const [width, resize] = useState(0);
  useLayoutEffect(() => {
    const observer = new ResizeObserver(([entry]) => resize(entry.contentRect.width));
    observer.observe(container.current!);
    return () => observer.disconnect();
  }, []);
  const blocks = useMemo(() => {
    const out: { node: CallTreeNode; x: number; w: number; level: number; path: MethodStep[] }[] = [];
    const base = sel.root
      ? data.roots.reduce((s, r) => s + r.inclusive_weight, 0)
      : Number(data.denominator);
    function layout(nodes: CallTreeNode[], level: number, x: number, previous: MethodStep[]) {
      for (const node of nodes) {
        const w = (node.inclusive_weight / base) * width;
        if (w >= 2) {
          const path = [...previous, { id: 'm' + node.method_id, symbol: node.symbol }];
          out.push({ node, x, w, level, path });
          layout(node.children, level + 1, x, path);
        }
        x += w;
      }
    }
    if (base) layout(data.roots, 0, 0, sel.root?.path.slice(0, -1) ?? []);
    return out;
  }, [width, data, sel.root]);
  const height = 22 * blocks.reduce((m, b) => Math.max(m, b.level + 1), 4);
  const viewport = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (viewport.current) viewport.current.scrollTop = height;
  }, [height]);
  return (
    <div className="pad">
      <p>
        {t(
          '点击沿当前路径深入，右键打开方法菜单，按 I 查看详情。',
          'Click to focus the path. Right-click for actions or press I for details.',
        )}
        {sel.root &&
          t(
            ' 宽度相对于当前根，占比相对于选区。',
            ' Widths use the current root. Shares use the selection.',
          )}
      </p>
      <div className="flame-viewport" ref={viewport}>
        <div className="flame" ref={container} style={{ height }}>
          {blocks.map(({ node: n, x, w, level, path }, i) => {
            const root = { path, exact: sel.root?.exact ?? true, thread: sel.root?.thread };
            const selection = {
              methodId: 'm' + n.method_id,
              symbol: n.symbol,
              frameType: n.frameType,
              traceTarget: n.traceTarget,
              reverse: sel.callers,
              root,
              path: { node: n, unit: data.unit, denominator: data.denominator },
            };
            const label =
              n.symbol +
              (n.frameType ? ' · ' + frameLabels[n.frameType] : '') +
              (n.mod_id ? ' · ' + n.mod_name + ' (' + n.mod_id + ')' : '') +
              ' · ' +
              formatPct(n.share) +
              ' · ' +
              t('自身 ', 'Self ') +
              cost(n.self_weight, data.denominator, data.unit) +
              (hasAmount(data.unit)
                ? ' · ' + cost(n.inclusive_weight, data.denominator, data.unit)
                : '') +
              (n.exec_weight != null && n.wait_weight != null
                ? ' · ' +
                  t('执行 ', 'Exec ') +
                  absoluteWeight(data.unit, n.exec_weight) +
                  ' / ' +
                  t('等待 ', 'Wait ') +
                  absoluteWeight(data.unit, n.wait_weight)
                : '');
            return (
              <button
                key={i}
                style={{ left: x, width: w - 1, bottom: level * 22 }}
                title={label}
                aria-label={label}
                className={tone(n.subsystem) + (q && !matchesMethod(n, q) ? ' dim' : '')}
                onClick={() => focus(root)}
                onKeyDown={(e) => {
                  if (e.key === 'i' && !e.altKey && !e.ctrlKey && !e.metaKey) inspect(selection);
                  if (e.key === 'ContextMenu' || (e.key === 'F10' && e.shiftKey)) {
                    e.preventDefault();
                    const r = e.currentTarget.getBoundingClientRect();
                    menu({ selection, anchor: e.currentTarget, x: r.left, y: r.bottom });
                  }
                }}
                onContextMenu={(e) => {
                  e.preventDefault();
                  menu({ selection, anchor: e.currentTarget, x: e.clientX, y: e.clientY });
                }}
              >
                {w > 44 &&
                  (w > 125 && n.frameType ? frameLabels[n.frameType] + ' · ' : '') +
                    shortSymbol(n.symbol)}
              </button>
            );
          })}
          {!data.roots.length && (
            <Empty>{t('当前选区没有调用路径', 'No paths in this selection')}</Empty>
          )}
        </div>
      </div>
    </div>
  );
}

export type PinState = Pick<
  SelectionState,
  'callers' | 'attribution' | 'threadRole' | 'thread' | 'eventType'
> & { root: TreeRoot; key: string };

export function CallTreeView({
  pins,
  pin,
}: {
  pins: PinState[];
  pin: Dispatch<SetStateAction<PinState[]>>;
}) {
  const { t, d } = useText();
  const { page, sel, rec, change, sample, report, client, trailing, setTrailing } = useProfile();
  const [search, write] = useState('');
  const q = useDeferredValue(search.trim().toLowerCase());
  const [inspect, detail] = useState<MethodSelection>();
  const reverse = sel.callers;
  const [full, names] = useState(false);
  const [treeState, expand] = useState<'auto' | 'all' | 'none'>('auto');
  const [reset, resetRows] = useState(0);
  // A different cost source changes weights, not path IDs. Reapply explicit choices
  // to matching branches, while pages fetched for the previous source stay discarded.
  const overrides = useState<ExpansionOverrides>({});
  const [, clearOverrides] = overrides;
  useLayoutEffect(() => {
    clearOverrides((old) => (Object.keys(old).length ? {} : old));
  }, [
    treeState,
    reset,
    sel.threadRole,
    sel.thread,
    sel.mergePools,
    sel.root,
    sel.callers,
    sel.attribution,
    sel.window,
  ]);
  const [settings, configure] = useState(false);
  const field = useRef<HTMLInputElement>(null);
  const results = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    const list = results.current?.querySelector('.tree-scroll');
    if (list) list.scrollTop = 0;
  }, [q, treeState, reset]);
  const tree = page === 'tree',
    graph = page === 'flame';

  const [menu, showMenu] = useState<MenuRequest>();
  const activeGroup = tree || graph ? sel.attribution : null;
  const { thread, threadRole, eventType } = sel;
  const filters = { thread, threadRole, eventType, attribution: activeGroup };
  const [resolved, setResolved] = useState<{
    mode: SelectionState['symbolMode'];
    labels: Record<string, string>;
  }>({ mode: sel.symbolMode, labels: {} });
  const labels = resolved.mode === sel.symbolMode ? resolved.labels : {};
  // Keep previously captured paths readable after switching mappings or symbol mode.
  const ids = JSON.stringify([
    ...new Set([...pins.flatMap((p) => p.root.path), ...(sel.root?.path ?? [])].map((step) => step.id)),
  ]);
  useEffect(() => {
    const methods = (JSON.parse(ids) as string[]).filter((id) => !(id in labels));
    if (!methods.length) return;
    let live = true;
    const resolve = async (methodId: string) => {
      const result = await client.query<Resolution>('resolve_symbol', {
        recordingId: rec.recordingId,
        revision: rec.revision,
        methodId,
        symbolMode: sel.symbolMode,
      });
      return [methodId, result.symbol.display] as const;
    };
    Promise.all(methods.map(resolve))
      .then((entries) => {
        if (live)
          setResolved({ mode: sel.symbolMode, labels: { ...labels, ...Object.fromEntries(entries) } });
      })
      .catch(report);
    return () => {
      live = false;
    };
  }, [ids, client, rec.recordingId, rec.revision, sel.symbolMode, report, resolved]);
  const groupThreads = useMemo(() => {
    if (!tree || sel.root?.thread) return false;
    if (thread) return thread.threadIds.length > 1;
    let count = 0;
    return rec.summary.threads.some(
      (thread) => (!threadRole || thread.role === threadRole) && ++count === 2,
    );
  }, [tree, sel.root?.thread, thread, threadRole, rec.summary.threads]);
  const args = {
    ...sample,
    threadGrouping: groupThreads ? (sel.mergePools ? 'pool' : 'thread') : undefined,
    branchThreadIds: sel.root?.thread?.threadIds,
    rootPath: sel.root?.path.map((step) => step.id),
    exactPath: sel.root?.exact,
    attribution: activeGroup
      ? { kind: activeGroup.kind, key: activeGroup.key, metric: activeGroup.metric }
      : undefined,
  };
  const data = useQuery<CallTreeResponse>(
    reverse ? 'get_callers' : 'get_call_tree',
    tree || graph ? args : null,
  );
  const scope = JSON.stringify(sample);
  const selected = menu?.selection;
  const traceTarget = selected?.traceTarget;
  async function copyToClipboard(value: string) {
    try {
      await navigator.clipboard.writeText(value);
    } catch (error) {
      report(error);
    }
  }
  const pathKey = (root: TreeRoot, rev: boolean) =>
    JSON.stringify([filters, rev, root.thread?.threadIds, root.exact, ...root.path.map((x) => x.id)]);
  const menuKey = selected ? pathKey(selected.root, selected.reverse) : '';
  const pinned = pins.some((p) => p.key === menuKey);
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (
        e.key === '/' &&
        !e.ctrlKey &&
        !e.metaKey &&
        !document.querySelector('[role=dialog],[role=menu]') &&
        document.activeElement !== field.current
      ) {
        e.preventDefault();
        field.current?.focus();
      }
    };
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, []);

  function clear() {
    write('');
    detail(undefined);
    expand('auto');
  }
  function go(
    root: TreeRoot | null,
    callers: boolean,
    clearGroup = false,
    view: 'tree' | 'flame' = 'tree',
  ) {
    clear();
    change({ root, callers, attribution: clearGroup ? null : activeGroup }, view);
  }
  function focus(id: string, callers: boolean) {
    const source = selected ?? inspect;
    if (source)
      go({ path: [{ id, symbol: source.symbol }], exact: false, thread: source.root.thread }, callers);
  }
  const currentView = graph ? 'flame' : 'tree';
  return (
    <>
      <div className="toolbar tree-tools">
        <ThreadChoice />
        <Sources />
        {(tree || graph) && (
          <Choice
            icon={reverse ? ArrowUpRight : ArrowDownLeft}
            label={t('调用方向', 'Direction')}
            value={reverse ? 'up' : 'down'}
            options={[
              ['down', t('正向调用', 'Top down')],
              ['up', t('反向调用', 'Callers')],
            ]}
            onChange={(v) =>
              change({
                callers: v === 'up',
                root: sel.root ? { ...sel.root, path: sel.root.path.slice(-1), exact: false } : null,
              })
            }
          />
        )}
        {!tree && !graph && <MetricChoice />}
        <label className="search">
          <Search />
          <input
            ref={field}
            aria-label={t('搜索', 'Search')}
            placeholder={
              page === 'hot'
                ? t('搜索已加载的方法、子系统或模组', 'Search loaded methods, subsystems or mods')
                : page === 'attribution'
                  ? t('搜索子系统、模组或方法…', 'Search subsystems, mods or methods…')
                  : groupThreads
                    ? t(
                        '搜索已加载的线程、方法、模组或子系统…',
                        'Search loaded threads, methods, mods or subsystems…',
                      )
                    : t('搜索已加载的方法、模组或子系统…', 'Search loaded methods, mods or subsystems…')
            }
            value={search}
            onChange={(e) => write(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape') {
                write('');
                field.current?.blur();
                e.stopPropagation();
              }
            }}
          />
          {search ? (
            <IconButton icon={X} label={t('清空', 'Clear')} onClick={() => write('')} />
          ) : (
            <kbd>/</kbd>
          )}
        </label>
        {tree && (
          <IconButton
            className="outlined"
            label={treeState === 'none' ? t('展开全部', 'Expand all') : t('折叠全部', 'Collapse all')}
            icon={treeState === 'none' ? ChevronsUpDown : ChevronsDownUp}
            onClick={() => expand(treeState === 'none' ? 'all' : 'none')}
          />
        )}
        <IconButton
          className="outlined"
          icon={SlidersHorizontal}
          label={t('显示设置', 'Display settings')}
          onClick={() => configure(!settings)}
          aria-expanded={settings}
        />
      </div>
      {settings && (
        <div className="toolbar options">
          <ListFilter />
          {d.controls.symbols}
          <Choice
            label={d.controls.symbols}
            value={sel.symbolMode}
            options={
              [
                ['named', d.controls.symNamed],
                ['raw', d.controls.symRaw],
                ['both', d.controls.symBoth],
              ] as const
            }
            onChange={(symbolMode) => change({ symbolMode })}
          />
          {(tree || page === 'hot') && (
            <label>
              <input
                type="checkbox"
                checked={full || sel.symbolMode === 'both'}
                disabled={sel.symbolMode === 'both'}
                onChange={(e) => names(e.target.checked)}
              />
              {t('显示完整方法签名', 'Show full method descriptors')}
            </label>
          )}
          {(tree || page === 'hot') && (
            <label>
              <input
                type="checkbox"
                checked={trailing}
                onChange={(e) => setTrailing(e.target.checked)}
              />
              {t('占比放在方法末尾', 'Show shares after methods')}
            </label>
          )}
          {tree && (
            <button
              onClick={() => {
                expand('auto');
                resetRows((n) => n + 1);
              }}
            >
              {t('自动展开主路径', 'Expand hot paths')}
            </button>
          )}
        </div>
      )}

      {!!pins.length && (tree || graph) && (
        <div className="pins">
          <Pin />
          {pins.map((p) => (
            <span key={p.key}>
              <button
                title={[p.root.thread?.symbol, ...p.root.path.map((v) => labels[v.id] ?? v.symbol)]
                  .filter(Boolean)
                  .join(' → ')}
                aria-pressed={!!sel.root && pathKey(sel.root, reverse) === p.key}
                onClick={() => {
                  const { root, callers, attribution, thread, threadRole, eventType } = p;
                  clear();
                  change({ root, callers, attribution, thread, threadRole, eventType }, currentView);
                }}
              >
                {p.callers ? <ArrowUpRight /> : <ArrowDownLeft />}
                {p.root.thread && <span className="pin-thread">{p.root.thread.symbol} · </span>}
                {shortSymbol(labels[p.root.path.at(-1)!.id] ?? p.root.path.at(-1)!.symbol)}
              </button>
              <button
                aria-label={t('取消固定 ', 'Unpin ') + p.root.path.at(-1)!.symbol}
                onClick={() => pin((old) => old.filter((i) => i.key !== p.key))}
              >
                <X />
              </button>
            </span>
          ))}
        </div>
      )}
      {(tree || graph) && (
        <PathBar
          labels={labels}
          go={(root, callers, clearGroup) => go(root, callers, clearGroup, currentView)}
        />
      )}
      <div className={trailing ? 'enter trailing-shares' : 'enter'} ref={results} key={page}>
        {page === 'hot' ? (
          <Hotspots
            key={scope + sel.metric}
            q={q}
            full={full || sel.symbolMode === 'both'}
            menu={showMenu}
          />
        ) : page === 'attribution' ? (
          <Attribution q={q} clear={clear} />
        ) : !data ? (
          <Pending failed={data === null} />
        ) : graph ? (
          <Flame
            data={data}
            q={q}
            menu={showMenu}
            inspect={detail}
            focus={(root) => go(root, reverse, false, 'flame')}
          />
        ) : (
          <Tree
            key={JSON.stringify(args) + reverse}
            reset={reset}
            overrides={overrides}
            data={data}
            q={q}
            menu={showMenu}
            treeState={treeState}
            full={full || sel.symbolMode === 'both'}
            args={args}
            root={sel.root}
            reverse={reverse}
          />
        )}
      </div>
      {menu && selected && (
        <Dropdown.Root
          open
          modal={false}
          onOpenChange={(v) => {
            if (!v) showMenu(undefined);
          }}
        >
          <Dropdown.Trigger asChild>
            <span className="menu-anchor" style={{ left: menu.x, top: menu.y }} />
          </Dropdown.Trigger>
          <Dropdown.Portal>
            <Dropdown.Content
              className="menu method-menu"
              align="start"
              collisionPadding={8}
              onCloseAutoFocus={(e) => {
                e.preventDefault();
                if (!document.querySelector('[role=dialog]')) menu.anchor.focus({ preventScroll: true });
              }}
            >
              <Dropdown.Label className="truncate">{shortSymbol(selected.symbol)}</Dropdown.Label>
              <Dropdown.Item onSelect={() => go(selected.root, selected.reverse, false, currentView)}>
                <Crosshair />
                {t('深入分析', 'Focus path')}
              </Dropdown.Item>
              <Dropdown.Item
                onSelect={() => {
                  pin((old) =>
                    pinned
                      ? old.filter((p) => p.key !== menuKey)
                      : [
                          ...old,
                          { ...filters, root: selected.root, callers: selected.reverse, key: menuKey },
                        ],
                  );
                  if (!pinned) go(selected.root, selected.reverse, false, currentView);
                }}
              >
                <Pin />
                {pinned ? t('取消固定', 'Unpin root') : t('固定为分析根', 'Pin as root')}
              </Dropdown.Item>
              <Dropdown.Separator />
              <Dropdown.Item onSelect={() => focus(selected.methodId, true)}>
                <GitBranch />
                {d.calltree.showCallers}
              </Dropdown.Item>
              <Dropdown.Item onSelect={() => focus(selected.methodId, false)}>
                <Network />
                {d.calltree.showSubtree}
              </Dropdown.Item>
              <Dropdown.Item
                onSelect={() => {
                  menu.anchor.focus({ preventScroll: true });
                  detail(selected);
                }}
              >
                <Info />
                {t('方法详情', 'Method details')}
              </Dropdown.Item>
              <Dropdown.Item onSelect={() => void copyToClipboard(selected.symbol)}>
                <Copy />
                {t('复制完整符号', 'Copy full symbol')}
              </Dropdown.Item>
              {traceTarget && (
                <Dropdown.Item
                  title={'profiler.traceMethod = ' + traceTarget}
                  onSelect={() => void copyToClipboard(traceTarget)}
                >
                  <Copy />
                  {t('复制追踪目标', 'Copy trace target')}
                </Dropdown.Item>
              )}
            </Dropdown.Content>
          </Dropdown.Portal>
        </Dropdown.Root>
      )}
      {inspect && <Method selection={inspect} onClose={() => detail(undefined)} focus={focus} />}
    </>
  );
}
