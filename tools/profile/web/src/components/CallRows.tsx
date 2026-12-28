import {
  memo,
  useMemo,
  useRef,
  useLayoutEffect,
  useState,
  type CSSProperties,
  type MouseEvent,
  type KeyboardEvent,
  type ReactNode,
  type Dispatch,
  type SetStateAction,
} from 'react';
import {
  ChevronRight,
  Ellipsis,
  LoaderCircle,
  CornerLeftUp,
  Info,
  Layers,
  Cpu,
  UnfoldVertical,
} from 'lucide-react';
import { createPortal } from 'react-dom';
import { useProfile, useQuery, useText } from '../workspace';
import { formatPct, formatInt, shortSymbol, tone } from '../utils/format';
import { absoluteWeight, hasAmount, frameLabels, sourceHint, sourceLabel } from '../utils/sampleSources';
import type {
  WeightUnit,
  FrameType,
  MethodTrace,
  CallTreeNode,
  CallTreeResponse,
  MethodStep,
  TreeRoot,
  ThreadRoot,
  ThreadBranch,
  HotspotsResponse,
  HotspotRowDto,
  AttributionResponse,
} from '../types/protocol';
import { threadLabel } from './ThreadChoice';
import { Bar, Empty, Pending, Hint } from './ui';

export interface MethodSelection {
  methodId: string;
  symbol: string;
  root: TreeRoot;
  reverse: boolean;
  frameType: FrameType;
  traceTarget: string | null;
  trace?: MethodTrace | null;
  path?: { node: CallTreeNode; unit: WeightUnit; denominator: string };
}
export interface MenuRequest {
  selection: MethodSelection;
  anchor: HTMLElement;
  x: number;
  y: number;
}
export type OpenMenu = (request: MenuRequest) => void;
type Expansion = 'all' | 'auto' | 'none';

export function cost(weight: number | string, denominator: number | string, unit: WeightUnit) {
  const absolute = absoluteWeight(unit, weight);
  if (absolute !== null) return absolute;
  if (!Number(denominator)) return '—';
  return shareLabel(Number(weight) / Number(denominator));
}
function shareLabel(share: number) {
  return share > 0 && share < 0.00005 ? '<0.01%' : formatPct(share);
}

function SymbolName({ name, query, full }: { name: string; query: string; full: boolean }) {
  const paren = name.indexOf('(');
  const head = paren < 0 ? name : name.slice(0, paren);
  const cut = head.lastIndexOf('.', head.lastIndexOf('.') - 1) + 1;
  const visible = full || paren < 0 ? name : head + '()';
  const match = query ? name.toLowerCase().indexOf(query) : -1;
  const highlighted = match + query.length <= head.length ? visible : name;
  return (
    <span className={full ? 'symbol descriptor' : 'symbol'} title={name}>
      <bdi dir="ltr">
        {match >= 0 ? (
          <>
            {highlighted.slice(0, match)}
            <mark>{highlighted.slice(match, match + query.length)}</mark>
            {highlighted.slice(match + query.length)}
          </>
        ) : (
          <>
            <span className="package">{head.slice(0, cut)}</span>
            {head.slice(cut)}
            {full && <span>{name.slice(head.length)}</span>}
            {!full && paren >= 0 && <span>()</span>}
          </>
        )}
      </bdi>
    </span>
  );
}

function FrameBadge({ type }: { type: FrameType }) {
  return type && <span className={'frame-tag ' + type}>{frameLabels[type]}</span>;
}

export function matchesMethod(node: CallTreeNode, q: string) {
  return [
    node.symbol,
    node.subsystem,
    node.mod_name,
    node.mod_id,
    node.frameType && frameLabels[node.frameType],
  ].some((value) => value?.toLowerCase().includes(q));
}

export function ModBadge({ id, name }: { id: string; name: string | null }) {
  return (
    <span className="mod-tag truncate" title={name ? name + ' · ' + id : id}>
      {name || id}
    </span>
  );
}

interface RowProps {
  expanded?: boolean;
  toggle?: () => void;
  children: ReactNode;
  className: string;
}

function RowButton({ expanded, toggle, children, className }: RowProps) {
  return (
    <button
      className={className}
      aria-expanded={expanded}
      onClick={(event) => {
        const line = event.currentTarget.parentElement!;
        if (line.hasAttribute('data-dock')) {
          // A pinned row is a breadcrumb. Only its in-flow counterpart toggles.
          const list = line.closest<HTMLElement>('.tree-scroll')!;
          list.scrollTop =
            line.parentElement!.offsetTop - parseFloat(getComputedStyle(list).scrollPaddingTop);
          event.currentTarget.focus({ preventScroll: true });
          return;
        }
        toggle?.();
      }}
      onKeyDown={(e) => {
        if ((e.key === 'ArrowLeft' && expanded) || (e.key === 'ArrowRight' && expanded === false)) {
          e.preventDefault();
          e.currentTarget.click();
        }
      }}
    >
      {children}
    </button>
  );
}

function Row({
  selection,
  menu,
  className,
  ...button
}: RowProps & {
  selection: MethodSelection;
  menu: OpenMenu;
}) {
  const { t } = useText();
  const name = shortSymbol(selection.symbol);
  function open(e: MouseEvent<HTMLElement> | KeyboardEvent<HTMLElement>) {
    e.preventDefault();
    e.stopPropagation();
    const anchor =
      e.currentTarget instanceof HTMLButtonElement
        ? e.currentTarget
        : e.currentTarget.querySelector('button')!;
    anchor.focus({ preventScroll: true });
    const box = anchor.getBoundingClientRect();
    const pointer = 'clientX' in e && (e.clientX || e.clientY);
    menu({
      selection,
      anchor,
      x: pointer ? e.clientX : Math.min(box.left + 110, box.right - 4),
      y: pointer ? e.clientY : box.bottom,
    });
  }
  return (
    <div
      className={'call-line ' + className}
      onContextMenu={open}
      onKeyDown={(e) => {
        if (e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10')) open(e);
      }}
    >
      <RowButton className="method" {...button} />
      <button
        className="row-options"
        aria-haspopup="menu"
        aria-label={t('方法操作 ', 'Method actions ') + name}
        onClick={open}
      >
        <Ellipsis />
      </button>
    </div>
  );
}
// Both queries return descending weight. Keep ties at the cutoff, including
// after filtering. Local emphasis never changes the printed percentage.
function highlights(rows: { share: number }[]) {
  return rows[Math.min(2, rows.length - 1)]?.share;
}
function Share({
  share,
  cutoff,
  self,
}: {
  share: number;
  cutoff: number;
  self?: { fraction: number; description: string };
}) {
  const level =
    share >= 0.2
      ? 'heavy'
      : share >= 0.05
        ? 'warm'
        : share >= 0.01
          ? 'medium'
          : share > 0 && share >= cutoff
            ? 'local'
            : '';
  return (
    <span
      className={'cost ' + level}
      data-self={self?.description}
      aria-label={self ? shareLabel(share) + ' · ' + self.description : undefined}
    >
      <span>{shareLabel(share)}</span>
      {self && self.fraction > 0 && <i style={{ width: formatPct(self.fraction) }} aria-hidden="true" />}
    </span>
  );
}

interface ListOptions {
  unit: WeightUnit;
  hot?: boolean;
  groupedThreads?: boolean;
}
function CostHeading({ unit, hot, groupedThreads }: ListOptions) {
  const { t, d } = useText();
  const { sel, change, rec } = useProfile();
  const source = rec.summary.sampleSources.find((item) => item.eventType === sel.eventType);
  const trace = hot && sel.eventType === 'jdk.MethodTrace';
  return (
    <div className={'tree-head ' + (hot ? 'hot-head' : '')}>
      <span>
        {hot ? t('方法 · 点击展开调用者', 'Method · expand for callers') : t('调用路径', 'Call path')}
      </span>
      {groupedThreads && (
        <label className="pool-toggle">
          <input
            type="checkbox"
            checked={sel.mergePools}
            onChange={(e) => change({ mergePools: e.target.checked })}
          />
          {t('合并线程池', 'Merge thread pools')}
        </label>
      )}
      {source && (
        <Hint label={sourceHint(source, t)}>
          <span className="estimate" tabIndex={0}>
            <span className="truncate">
              {source.eventType === 'activity'
                ? t('执行(估算) + 等待(实测)', 'Exec (est.) + Wait (measured)')
                : source.eventType === 'execution'
                  ? t('执行分布 · 估算', 'Execution distribution')
                  : sourceLabel(source, t) +
                    t('占比', ' share') +
                    (source.eventType === 'cpu' || source.eventType === 'profiler.WallClockSample'
                      ? t(' · 估算', ' · est.')
                      : '')}
            </span>
            <Info />
          </span>
        </Hint>
      )}
      {source?.eventType === 'activity' && (
        <span className="activity-legend">
          <span>
            <i className="dot-exec" />
            {t('执行', 'Exec')}
          </span>
          <span>
            <i className="dot-wait" />
            {t('等待', 'Wait')}
          </span>
        </span>
      )}
      {!hot && (
        <span className="row-help">
          <span className="self-key" />
          {t(
            '自身 / 累计 · 点击展开 · 右键深入分析',
            'Self / total · Click to expand · Right-click for actions',
          )}
        </span>
      )}
      {trace ? (
        <span className="trace-stats">
          <span>{t('调用次数', 'Calls')}</span>
          <span>P95</span>
          <span>P99</span>
        </span>
      ) : hot ? (
        <span className="hot-group">{d.calltree.colSubsystem}</span>
      ) : (
        <span className="self">{t('自身', 'Self')}</span>
      )}
      {hasAmount(unit) && <span className="total">{hot ? t('开销', 'Cost') : t('累计', 'Total')}</span>}
      <span className="gauge-label">
        {hot
          ? t('占比', 'Share')
          : sel.callers
            ? t('经此调用者', 'Via caller')
            : t('含子调用', 'Inclusive')}
      </span>
    </div>
  );
}

// The scope boxes stay in normal flow even when their method buttons stick.
// Find the scopes enclosing the first unobscured row, reserving the first slot for the enclosing thread.
function CallList({
  children,
  bodyRef,
  ...options
}: ListOptions & { children: ReactNode; bodyRef?: React.RefObject<HTMLDivElement | null> }) {
  const viewport = useRef<HTMLDivElement>(null);
  const hint = useRef<HTMLDivElement>(null);
  function hideSelf() {
    if (hint.current) hint.current.hidden = true;
  }
  function showSelf(event: MouseEvent<HTMLDivElement>) {
    const badge = (event.target as HTMLElement).closest<HTMLElement>('.cost[data-self]');
    const tip = hint.current;
    if (!badge || !tip) return;
    tip.textContent = badge.dataset.self!;
    tip.hidden = false;
    const rect = badge.getBoundingClientRect();
    tip.style.left = Math.max(6, Math.min(rect.left, window.innerWidth - tip.offsetWidth - 6)) + 'px';
    tip.style.top =
      (rect.top > tip.offsetHeight + 6 ? rect.top - tip.offsetHeight - 5 : rect.bottom + 5) + 'px';
  }
  const syncDock = useRef<() => void>(null);
  useLayoutEffect(() => {
    const list = viewport.current!;
    window.addEventListener('scroll', hideSelf, true);
    window.addEventListener('resize', hideSelf);
    const body = list.lastElementChild as HTMLElement;
    const scopes = body.getElementsByClassName('call-scope') as HTMLCollectionOf<HTMLElement>;
    let docked: HTMLElement[] = [];
    function sync() {
      const top = list.scrollTop + body.offsetTop;
      const height = scopes[0]?.firstElementChild?.clientHeight;
      let next: HTMLElement[] = [];
      if (height && list.scrollTop > 0) {
        const slots = Math.min(
          options.groupedThreads ? 3 : 2,
          Math.floor((list.clientHeight - body.offsetTop) / (height * 4)),
        );
        for (let count = slots; count > 0; count--) {
          const y = top + count * height;
          let lo = 0,
            hi = scopes.length;
          while (lo < hi) {
            const mid = (lo + hi) >>> 1;
            if (scopes[mid].offsetTop <= y) lo = mid + 1;
            else hi = mid;
          }
          let scope: HTMLElement | null = scopes[lo - 1];
          const parents: HTMLElement[] = [];
          while (scope) {
            if (scope.offsetTop + scope.offsetHeight > y && scope.offsetTop <= y - height)
              parents.unshift(scope.firstElementChild as HTMLElement);
            scope = scope.parentElement!.closest('.call-scope');
          }
          if (parents.length >= count) {
            next = parents.slice(-count);
            if (parents[0].classList.contains('thread-row')) next[0] = parents[0];
            break;
          }
        }
      }
      for (const row of docked) if (!next.includes(row)) row.removeAttribute('data-dock');
      next.forEach((row, index) => {
        if (row !== docked[index]) row.dataset.dock = String(index);
      });
      docked = next;
    }
    syncDock.current = sync;
    // Inline callers can change their window without re-rendering the enclosing hotspot list.
    const inlineObserver = options.hot ? new MutationObserver(sync) : null;
    inlineObserver?.observe(body, { childList: true, subtree: true });
    const observer = new ResizeObserver(sync);
    observer.observe(list);
    observer.observe(body);
    list.addEventListener('scroll', sync);
    return () => {
      observer.disconnect();
      inlineObserver?.disconnect();
      window.removeEventListener('scroll', hideSelf, true);
      window.removeEventListener('resize', hideSelf);
      list.removeEventListener('scroll', sync);
      for (const row of docked) row.removeAttribute('data-dock');
    };
  }, [options.groupedThreads, options.hot]);
  useLayoutEffect(() => {
    hideSelf();
    syncDock.current!();
  }, [children]);
  return (
    <div
      className={options.hot ? 'tree-scroll hotspots' : 'tree-scroll'}
      data-unit={options.unit}
      ref={viewport}
      onMouseOver={showSelf}
      onMouseOut={hideSelf}
      onContextMenuCapture={hideSelf}
    >
      {createPortal(<div className="self-hint" aria-hidden="true" ref={hint} hidden />, document.body)}
      <CostHeading {...options} />
      <div className="tree-body" ref={bodyRef}>
        {children}
      </div>
    </div>
  );
}

const PAGE_ROWS = 350;
const THREAD_ROWS = 100;
type TreeNode = CallTreeNode | ThreadRoot;
function nodeKey(node: ThreadBranch | CallTreeNode) {
  // Each thread belongs to exactly one root. Don't prefix every descendant with the full pool roster.
  return 'threadIds' in node ? '/@' + node.threadIds[0] : '/' + node.method_id;
}

interface Branch {
  node: TreeNode;
  key: string;
  overrideKey: string;
  parent?: Branch;
  thread?: ThreadBranch;
  children: Branch[];
  matches: boolean;
}
// end is exclusive, including any pagination row in the subtree.
type TreeRow = { branch: Branch; end: number } & (
  | { expanded: boolean; cutoff: number; chainEnd?: Branch }
  | { offset: number }
  | { shown: number; total: number }
);

// The parent links include compacted methods, even though those methods do not own a DOM row.
function methodPath(branch: Branch, root: TreeRoot | null) {
  const path: MethodStep[] = [];
  for (let b: Branch | undefined = branch; b; b = b.parent) {
    if (!('threadIds' in b.node)) path.push({ id: 'm' + b.node.method_id, symbol: b.node.symbol });
  }
  path.reverse();
  return root ? root.path.slice(0, -1).concat(path) : path;
}

const TreeLine = memo(function TreeLine({
  branch,
  expanded,
  cutoff,
  chainEnd,
  threads,
  data,
  full,
  inline,
  q,
  root,
  reverse,
  menu,
  pending,
  toggle,
  load,
}: {
  branch: Branch;
  expanded: boolean;
  cutoff: number;
  chainEnd?: Branch;
  threads: Map<string, ReturnType<typeof threadLabel>>;
  data: CallTreeResponse;
  full: boolean;
  inline: boolean;
  q: string;
  root: TreeRoot | null;
  reverse: boolean;
  menu: OpenMenu;
  pending: boolean;
  toggle: Dispatch<SetStateAction<ExpansionOverrides>>;
  load?: () => void;
}) {
  const { node, key, thread, children } = branch;
  const hasChildren = !!children.length || node.has_more;
  const path = methodPath(branch, root);
  const chain = chainEnd && methodPath(chainEnd, root).slice(path.length - 1);
  const { t } = useText();
  const showAmount = hasAmount(data.unit);
  const disclosure = chain
    ? {
        expanded: false,
        toggle: () =>
          toggle((old) => {
            const opened = { ...old };
            let prefix = key;
            for (const [i, step] of chain.entries()) {
              if (i) prefix += '/' + step.id.slice(1);
              opened['|' + prefix] = true;
            }
            return opened;
          }),
      }
    : {
        expanded: hasChildren ? expanded : undefined,
        toggle: hasChildren
          ? () => {
              if (load) load();
              else toggle((old) => ({ ...old, [q + '|' + key]: !expanded }));
            }
          : undefined,
      };
  const arrow = chain ? (
    <UnfoldVertical className="unfold" />
  ) : pending ? (
    <LoaderCircle className="spin" />
  ) : hasChildren ? (
    <ChevronRight className="twist" />
  ) : (
    <span className="leaf" />
  );
  const denomNum = Number(data.denominator);
  const fraction =
    'self_weight' in node && node.inclusive_weight ? node.self_weight / node.inclusive_weight : 0;
  const share = (
    <Share
      share={node.share}
      cutoff={cutoff}
      self={
        'self_weight' in node
          ? {
              fraction,
              description: [
                t('累计 ', 'Total ') + cost(node.inclusive_weight, data.denominator, data.unit),
                t('自身 ', 'Self ') + cost(node.self_weight, data.denominator, data.unit),
                t('占本节点 ', 'Of node ') + shareLabel(fraction),
              ].join(' · '),
            }
          : undefined
      }
    />
  );
  const hasSplit = node.exec_weight != null && node.wait_weight != null && denomNum > 0;
  const splitTitle = hasSplit
    ? t('执行(估算) ', 'Exec (est.) ') +
      absoluteWeight(data.unit, node.exec_weight!) +
      ' · ' +
      t('等待(实测) ', 'Wait (measured) ') +
      absoluteWeight(data.unit, node.wait_weight!)
    : undefined;
  const totals = (
    <>
      {showAmount && (
        <span className="total" title={splitTitle}>
          {absoluteWeight(data.unit, node.inclusive_weight)}
        </span>
      )}
      <Bar
        share={node.share}
        execShare={hasSplit ? node.exec_weight! / denomNum : undefined}
        waitShare={hasSplit ? node.wait_weight! / denomNum : undefined}
        title={splitTitle}
      />
    </>
  );
  let line: ReactNode;
  if ('threadIds' in node) {
    const members = node.threadIds.map((id) => threads.get(id)!);
    const pool = members.length > 1;
    line = (
      <div className="call-line thread-row" title={members.map((member) => member.label).join('\n')}>
        <RowButton className="thread-button" {...disclosure}>
          <span className="branch">
            <CornerLeftUp className="jump" />
            {arrow}
            {share}
            {pool ? <Layers /> : <Cpu />}
            <span className="symbol">
              <bdi>{pool ? node.symbol : members[0].name}</bdi>
            </span>
            <span className="thread-info">
              {pool ? members.length + t(' 个线程命中', ' matching threads') : members[0].id}
            </span>
            {!hasChildren && <span className="thread-info">{t('无调用栈', 'No stack')}</span>}
          </span>
          <span className="self" />
          {totals}
        </RowButton>
      </div>
    );
  } else {
    line = (
      <Row
        className={'tree-row ' + tone(node.subsystem)}
        {...disclosure}
        menu={menu}
        selection={{
          methodId: 'm' + node.method_id,
          symbol: node.symbol,
          frameType: node.frameType,
          traceTarget: node.traceTarget,
          reverse,
          root: { path, exact: root?.exact ?? true, thread },
          path: { node, unit: data.unit, denominator: data.denominator },
        }}
      >
        <span className="branch">
          <CornerLeftUp className="jump" />
          {arrow}
          {share}
          <SymbolName name={node.symbol} query={q} full={full} />
          {chain && (
            <>
              <span className="chain" title={chain.map((step) => step.symbol).join('\n')}>
                {chain.length}
                {t(' 层', ' levels')}
                <span className="chain-action">{t(' · 展开', ' · expand')}</span>
              </span>
              <span className="symbol" title={chain.at(-1)!.symbol}>
                <bdi dir="ltr">
                  {shortSymbol(chain.at(-1)!.symbol)}
                  {chain.at(-1)!.symbol.includes('(') && '()'}
                </bdi>
              </span>
            </>
          )}
          <FrameBadge type={node.frameType} />
          {node.mod_id && <ModBadge id={node.mod_id} name={node.mod_name} />}
        </span>
        {inline ? (
          <span className="hot-group truncate">{node.subsystem}</span>
        ) : (
          <span className={node.self_weight ? 'self' : 'self zero'}>
            {cost(node.self_weight, data.denominator, data.unit)}
          </span>
        )}
        {totals}
      </Row>
    );
  }

  return line;
});

// Keep the surrounding scopes in normal flow for sticky breadcrumbs and CSS subtree hover.
// Jump a block at a time so wheel scrolling doesn't reconcile the list on every pixel.
function useTreeWindow(length: number) {
  const body = useRef<HTMLDivElement>(null);
  const [range, setRange] = useState({ start: 0, end: 48, focus: -1 });
  useLayoutEffect(() => {
    const el = body.current;
    if (!el || length <= 48) return;
    const list = el.closest<HTMLElement>('.tree-scroll')!;
    const header = list.firstElementChild!;
    const block = 6;
    function sync() {
      const height = parseFloat(getComputedStyle(list).getPropertyValue('--row'));
      const top = Math.floor((list.scrollTop + header.clientHeight - el!.offsetTop) / height);
      const page = Math.ceil(list.clientHeight / height);
      const start = Math.max(0, (Math.floor(top / block) - 1) * block);
      const end = Math.min(length, Math.max(0, (Math.floor(top / block) + 2) * block + page));
      const focused = document.activeElement?.closest<HTMLElement>('[data-row]');
      const focus = focused && el!.contains(focused) ? Number(focused.dataset.row) : -1;
      setRange((old) =>
        old.start === start && old.end === end && old.focus === focus ? old : { start, end, focus },
      );
    }
    sync();
    const observer = new ResizeObserver(sync);
    observer.observe(list);
    observer.observe(list.lastElementChild!);
    list.addEventListener('scroll', sync);
    return () => {
      list.removeEventListener('scroll', sync);
      observer.disconnect();
    };
  }, [length]);
  return { body, ...(length <= 48 ? { start: 0, end: length, focus: -1 } : range) };
}

export type ExpansionOverrides = Record<string, boolean>;
interface TreeProps {
  overrides?: [ExpansionOverrides, Dispatch<SetStateAction<ExpansionOverrides>>];
  data: CallTreeResponse;
  q: string;
  menu: OpenMenu;
  full: boolean;
  treeState: Expansion;
  reset?: number;
  args: Record<string, unknown>;
  root: TreeRoot | null;
  reverse: boolean;
  inline?: boolean;
}
export function Tree({
  data,
  q,
  menu,
  full,
  treeState,
  reset,
  args,
  root,
  reverse,
  overrides,
  inline = false,
}: TreeProps) {
  const { client, report, rec } = useProfile();
  const { d, t, locale } = useText();
  const inlineOverrides = useState<ExpansionOverrides>({});
  const [changes, toggle] = overrides ?? inlineOverrides;
  const [extra, extend] = useState<Record<string, { nodes: TreeNode[]; nextOffset: number | null }>>({});
  const threads = useMemo(() => {
    const unknown = t('未知线程', 'Unknown thread');
    const labels = new Map([['t0', { name: unknown, id: '', label: unknown }]]);
    if (data.threadRoots) {
      const unnamed = t('未命名线程', 'Unnamed thread');
      for (const th of rec.summary.threads) labels.set(th.threadId, threadLabel(th, unnamed));
    }
    return labels;
  }, [rec.summary.threads, locale, data.threadRoots]);
  const topNodes = data.threadRoots ?? data.roots;
  const topKey = root && data.roots.length ? '/' + data.roots[0].method_id : '';
  const topPath = topKey ? root!.path : [];

  const [pending, busy] = useState<Record<string, boolean>>({});
  const [limit, more] = useState(PAGE_ROWS);
  const [threadLimits, setThreadLimits] = useState<Record<string, number>>({});
  // Keep fetched branches when changing the presentation of the same query.
  useLayoutEffect(() => {
    more(PAGE_ROWS);
    setThreadLimits((old) => (Object.keys(old).length ? {} : old));
  }, [treeState, reset]);

  // Index the loaded paths once per query or search. Expansion only projects this index.
  const branches = useMemo(() => {
    function index(node: TreeNode, parent?: Branch): Branch {
      const key = (parent?.key ?? '') + nodeKey(node);
      const thread =
        'threadIds' in node
          ? {
              threadIds: node.threadIds,
              symbol: node.threadIds.length === 1 ? threads.get(node.threadIds[0])!.label : node.symbol,
            }
          : (parent?.thread ?? root?.thread);
      const branch: Branch = {
        node,
        key,
        parent,
        thread,
        overrideKey: q + '|' + key,
        children: [],
        matches: false,
      };
      branch.children = (extra[key]?.nodes ?? node.children).map((child) => index(child, branch));
      if (q)
        branch.matches =
          branch.children.some((b) => b.matches) ||
          ('threadIds' in node
            ? node.symbol.toLowerCase().includes(q) ||
              node.threadIds.some((id) => id === q || threads.get(id)!.label.toLowerCase().includes(q))
            : matchesMethod(node, q));
      return branch;
    }
    return (extra['']?.nodes ?? topNodes).map((node) => index(node));
  }, [topNodes, extra, root, threads, q]);

  const { rows, totalRows } = useMemo(() => {
    const output: TreeRow[] = [];
    // Count beyond the paging limits without constructing paths, rows or React elements.
    let count = 0;
    function walk(
      nodes: Branch[],
      depth: number,
      filter: boolean,
      budget: number,
      parentWeight: number,
    ) {
      const visible = filter ? nodes.filter((b) => b.matches) : nodes;
      const cutoff = visible[Math.min(2, visible.length - 1)]?.node.share;
      for (const branch of visible) {
        const { node, children, key } = branch;
        const isThread = 'threadIds' in node;
        const changed = changes[branch.overrideKey];
        const descend = filter && children.some((b) => b.matches);
        const dominant =
          branch === nodes[0] && (isThread || node.inclusive_weight >= parentWeight * 0.9);
        const hidden = inline && depth === 0;
        const expanded =
          hidden ||
          (changed ??
            (filter
              ? isThread || descend
              : treeState === 'all' || (treeState === 'auto' && (dominant || (!depth && !!root)))));
        const row: TreeRow | undefined =
          !hidden && count < budget
            ? {
                branch,
                cutoff,
                expanded: !!children.length && expanded,
                end: output.length + 1,
              }
            : undefined;
        if (!hidden) count++;
        if (row) output.push(row);
        if (!expanded || !children.length) continue;
        let tail = branch;
        if (!q && !isThread && treeState !== 'all' && changed === undefined && !hidden) {
          while (tail.children.length === 1 && !extra[tail.key]) {
            const child = tail.children[0];
            const c = child.node;
            if (
              'threadIds' in c ||
              c.children.length !== 1 ||
              c.mod_id !== node.mod_id ||
              c.frameType !== node.frameType ||
              c.self_weight ||
              c.inclusive_weight !== node.inclusive_weight ||
              changes[child.overrideKey] !== undefined
            )
              break;
            tail = child;
          }
          if (tail.parent === branch) tail = branch;
          if (row && tail !== branch) row.chainEnd = tail;
        }
        const start = count;
        const shown = isThread && visible.length > 1 ? (threadLimits[key] ?? THREAD_ROWS) : Infinity;
        const childBudget = Math.min(budget, start + shown);
        walk(tail.children, depth + 1, descend, childBudget, tail.node.inclusive_weight);
        const offset = extra[key]?.nextOffset;
        if (offset != null && key !== topKey) {
          if (count < childBudget) output.push({ branch, offset, end: output.length + 1 });
          count++;
        }
        const total = count - start;
        if (total > shown) {
          count = start + shown;
          if (count <= budget) output.push({ branch, shown, total, end: output.length + 1 });
        }
        if (row) row.end = output.length;
      }
    }
    walk(
      branches,
      0,
      !!q,
      limit,
      branches.reduce((sum, b) => sum + b.node.inclusive_weight, 0),
    );
    return { rows: output, totalRows: count };
  }, [branches, root, q, treeState, changes, extra, inline, topKey, threadLimits, limit]);
  const { body, start, end, focus } = useTreeWindow(rows.length);
  async function loadPage(
    key: string,
    path: MethodStep[],
    offset: number,
    prior: TreeNode[],
    thread?: ThreadBranch,
  ) {
    if (pending[key]) return;
    busy((old) => ({ ...old, [key]: true }));
    try {
      const response = await client.query<CallTreeResponse>(reverse ? 'get_callers' : 'get_call_tree', {
        ...args,
        offset,
        methodId: undefined,
        threadGrouping: thread ? undefined : args.threadGrouping,
        branchThreadIds: thread?.threadIds,
        rootPath: path.length ? path.map((x) => x.id) : args.rootPath,
        exactPath: root?.exact ?? true,
      });
      const nodes = response.threadRoots ?? (path.length ? response.roots[0]?.children : response.roots);
      if (!nodes?.length)
        throw new Error(t('未能加载所选路径的子节点', 'Could not load the selected branch'));
      extend((old) => ({
        ...old,
        [key]: { nodes: prior.concat(nodes), nextOffset: response.nextOffset },
      }));
      if (offset > 0) {
        more((size) => size + PAGE_ROWS);
        if (thread)
          setThreadLimits((old) => ({
            ...old,
            [nodeKey(thread)]: (old[nodeKey(thread)] ?? THREAD_ROWS) + PAGE_ROWS,
          }));
      }
      toggle((old) => ({ ...old, [q + '|' + key]: true }));
    } catch (error) {
      report(error);
    } finally {
      busy((old) => ({ ...old, [key]: false }));
    }
  }
  const offset = extra[topKey] ? extra[topKey].nextOffset : data.nextOffset;
  const nextPage = (key: string, path: MethodStep[], start: number, thread?: ThreadBranch) => (
    <button
      key={'more' + key}
      className="more"
      disabled={pending[key]}
      onClick={() =>
        void loadPage(
          key,
          path,
          start,
          extra[key]?.nodes ?? (topKey ? data.roots[0].children : topNodes),
          thread,
        )
      }
    >
      {t('继续加载', 'Load more')} ·{' '}
      {path.length
        ? shortSymbol(path.at(-1)!.symbol)
        : (thread?.symbol ?? (data.threadRoots ? t('线程', 'Threads') : t('根方法', 'Root methods')))}
    </button>
  );

  if (inline && !rows.length && offset == null)
    return (
      <div className="no-callers">
        {t('该方法已在栈底，未记录更上层调用者。', 'No upstream caller was recorded.')}
      </div>
    );
  function outside(pos: number) {
    const after = rows[pos].end;
    return (after <= start || pos >= end) && !(pos <= focus && focus < after);
  }
  let index = 0;
  function renderLevel(depth: number, stop: number) {
    const items: ReactNode[] = [];
    while (index < stop) {
      const pos = index;
      const row = rows[index];
      const { branch } = row;
      const { key, thread, node } = branch;
      if (outside(pos)) {
        index = row.end;
        while (index < stop && outside(index)) index = rows[index].end;
        items.push(
          <div
            key={'gap' + pos}
            aria-hidden="true"
            style={{ height: 'calc(var(--row) * ' + (index - pos) + ')' }}
          />,
        );
        continue;
      }
      index++;
      if ('offset' in row) {
        items.push(
          nextPage(key, 'threadIds' in node ? [] : methodPath(branch, root), row.offset, thread),
        );
        continue;
      }
      if ('shown' in row) {
        items.push(
          <button
            key={'thread' + key}
            className="more more-thread"
            onClick={() => {
              setThreadLimits((old) => ({ ...old, [key]: row.shown + PAGE_ROWS }));
              more((size) => size + PAGE_ROWS);
            }}
          >
            {t('继续查看', 'Show more')} · {thread!.symbol} · {row.shown} / {formatInt(row.total)}
          </button>,
        );
        continue;
      }
      items.push(
        <div
          className="call-scope"
          data-row={pos}
          key={key}
          style={{ '--depth': depth } as CSSProperties}
        >
          <TreeLine
            branch={branch}
            cutoff={row.cutoff}
            expanded={row.expanded}
            chainEnd={row.chainEnd}
            threads={threads}
            data={data}
            full={full}
            inline={inline}
            q={q}
            root={root}
            reverse={reverse}
            menu={menu}
            pending={!!pending[key]}
            toggle={toggle}
            load={
              node.has_more && !extra[key]
                ? () =>
                    void loadPage(
                      key,
                      'threadIds' in node ? [] : methodPath(branch, root),
                      0,
                      [],
                      thread,
                    )
                : undefined
            }
          />
          {index < row.end && <div className="descendants">{renderLevel(depth + 1, row.end)}</div>}
        </div>,
      );
    }
    return items;
  }
  const content = (
    <>
      {!rows.length && offset == null && (
        <Empty>
          {d.calltree.empty}
          {q && t(' 搜索仅覆盖已载入的路径。', ' Search covers loaded paths.')}
        </Empty>
      )}
      {renderLevel(inline ? 1 : 0, rows.length)}
      {totalRows > limit ? (
        <button className="more" onClick={() => more(limit + PAGE_ROWS)}>
          {d.calltree.loadMore} · {limit} / {formatInt(totalRows)}
        </button>
      ) : (
        offset != null && nextPage(topKey, topPath, offset, root?.thread)
      )}
    </>
  );
  return inline ? (
    <div className="upstream" ref={body}>
      {content}
    </div>
  ) : (
    <CallList bodyRef={body} unit={data.unit} groupedThreads={!!data.threadRoots}>
      {content}
    </CallList>
  );
}

function Callers({ row, menu, full }: { row: HotspotRowDto; menu: OpenMenu; full: boolean }) {
  const { sample, sel } = useProfile();
  const args = { ...sample, methodId: row.methodId, selfOnly: sel.metric === 'self' };
  const data = useQuery<CallTreeResponse>('get_callers', args);
  if (!data) return <Pending failed={data === null} />;
  return (
    <Tree
      inline
      args={args}
      reverse
      root={{ path: [{ id: row.methodId, symbol: row.symbol }], exact: args.selfOnly }}
      data={data}
      q=""
      menu={menu}
      full={full}
      treeState="auto"
    />
  );
}

export function Hotspots({ q, menu, full }: { q: string; menu: OpenMenu; full: boolean }) {
  const { sample, sel, client, report } = useProfile();
  const { t, d } = useText();
  const args = { ...sample, metric: sel.metric, limit: 100 };
  const first = useQuery<HotspotsResponse>('get_hotspots', args);
  const [extra, append] = useState<HotspotRowDto[]>([]);
  const [cursor, next] = useState<string | null>();
  const [busy, setBusy] = useState(false);
  const [expanded, set] = useState<Record<string, boolean>>({});
  const token = cursor === undefined ? first?.nextCursor : cursor;
  async function more() {
    setBusy(true);
    try {
      const page = await client.query<HotspotsResponse>('get_hotspots', { ...args, cursor: token });
      append((prev) => prev.concat(page.rows));
      next(page.nextCursor);
    } catch (err) {
      report(err);
    } finally {
      setBusy(false);
    }
  }
  if (!first) return <Pending failed={first === null} />;
  const rows = [...first.rows, ...extra].filter((r) =>
    [r.symbol, r.subsystem, r.modId, r.modName, r.frameType && frameLabels[r.frameType]].some((x) =>
      x?.toLowerCase().includes(q),
    ),
  );
  const cutoff = highlights(rows);
  return (
    <CallList unit={first.unit} hot>
      {rows.map((r) => (
        <div className="hot-entry call-scope" key={r.methodId}>
          <Row
            className={'hot-row ' + tone(r.subsystem)}
            menu={menu}
            expanded={!!expanded[r.methodId]}
            toggle={() => set((old) => ({ ...old, [r.methodId]: !old[r.methodId] }))}
            selection={{
              methodId: r.methodId,
              symbol: r.symbol,
              frameType: r.frameType,
              traceTarget: r.traceTarget,
              trace: r.trace,
              reverse: true,
              root: { path: [{ id: r.methodId, symbol: r.symbol }], exact: sel.metric === 'self' },
            }}
          >
            <span className="branch">
              <CornerLeftUp className="jump" />
              <ChevronRight className="twist" />
              <Share share={r.share} cutoff={cutoff} />
              <SymbolName name={r.symbol} query={q} full={full} />
              <FrameBadge type={r.frameType} />
              {r.modId && <ModBadge id={r.modId} name={r.modName} />}
            </span>
            {sel.eventType === 'jdk.MethodTrace' ? (
              <span className="trace-stats">
                <span>{r.trace ? formatInt(r.trace.calls) : '—'}</span>
                <span>{r.trace ? absoluteWeight('ns', r.trace.p95Ns) : '—'}</span>
                <span>{r.trace ? absoluteWeight('ns', r.trace.p99Ns) : '—'}</span>
              </span>
            ) : (
              <span className="hot-group truncate" title={r.subsystem}>
                {r.subsystem}
              </span>
            )}
            {hasAmount(first.unit) && (
              <span
                className="total"
                title={
                  r.execWeight != null && r.waitWeight != null
                    ? t('执行(估算) ', 'Exec (est.) ') +
                      absoluteWeight(first.unit, r.execWeight) +
                      ' · ' +
                      t('等待(实测) ', 'Wait (measured) ') +
                      absoluteWeight(first.unit, r.waitWeight)
                    : undefined
                }
              >
                {absoluteWeight(first.unit, r.weight)}
              </span>
            )}
            <Bar
              share={r.share}
              execShare={
                r.execWeight != null && r.waitWeight != null && Number(first.denominator) > 0
                  ? Number(r.execWeight) / Number(first.denominator)
                  : undefined
              }
              waitShare={
                r.execWeight != null && r.waitWeight != null && Number(first.denominator) > 0
                  ? Number(r.waitWeight) / Number(first.denominator)
                  : undefined
              }
              title={
                r.execWeight != null && r.waitWeight != null
                  ? t('执行(估算) ', 'Exec (est.) ') +
                    absoluteWeight(first.unit, r.execWeight) +
                    ' · ' +
                    t('等待(实测) ', 'Wait (measured) ') +
                    absoluteWeight(first.unit, r.waitWeight)
                  : undefined
              }
            />
          </Row>
          {expanded[r.methodId] && <Callers row={r} menu={menu} full={full} />}
        </div>
      ))}
      {!rows.length && <Empty>{d.calltree.empty}</Empty>}
      {token && (
        <button className="more" disabled={busy} onClick={more}>
          {d.calltree.loadMore} · {first.rows.length + extra.length} {t('项已加载', 'loaded')}
        </button>
      )}
      {Number(first.stacklessWeight) > 0 && (
        <p className="pad">
          {t('无调用栈', 'No call stack')} · {cost(first.stacklessWeight, first.denominator, first.unit)}
        </p>
      )}
    </CallList>
  );
}

export function Attribution({ q, clear }: { q: string; clear: () => void }) {
  const { sample, sel, change } = useProfile();
  const { d, t } = useText();
  const data = useQuery<AttributionResponse>('get_attribution', { ...sample, metric: sel.metric });
  if (!data) return <Pending failed={data === null} />;
  return (
    <div className="pad stack">
      {sel.metric === 'inclusive' && (
        <p>
          {t(
            '同一条路径可经过多个子系统或模组，各行占比不能相加。',
            'A path may pass through multiple subsystems or mods. Shares are not additive.',
          )}
        </p>
      )}
      <div className="columns">
        {(['subsystems', 'mods'] as const).map((kind) => {
          const items = data[kind]
            .map((b) =>
              kind === 'mods' && b.label === 'unattributed'
                ? { ...b, label: t('未归属', 'Unattributed') }
                : b,
            )
            .filter((b) => (b.key + ' ' + b.label + ' ' + b.topMethod).toLowerCase().includes(q));
          return (
            <section key={kind}>
              <h3>{d.overview[kind]}</h3>
              {kind === 'mods' && !data.modSourceCount ? (
                <Empty>{d.overview.noModSourceHint}</Empty>
              ) : !items.length ? (
                <Empty>{d.calltree.empty}</Empty>
              ) : (
                items.map((b) => (
                  <button
                    className="attribution"
                    key={b.key}
                    onClick={() => {
                      clear();
                      change(
                        {
                          attribution: { kind, key: b.key, label: b.label, metric: sel.metric },
                          root: null,
                          callers: false,
                        },
                        'tree',
                      );
                    }}
                  >
                    <span className="line">
                      <b>{b.label}</b>
                      <span>
                        {hasAmount(data.unit) && absoluteWeight(data.unit, b.weight) + ' · '}
                        {shareLabel(b.share)}
                      </span>
                    </span>
                    <Bar share={b.share} colour={tone(b.key)} />
                    <span className="line">
                      <code title={b.topMethod} className="truncate">
                        {b.topMethod}
                      </code>
                      <span className="trace">
                        <CornerLeftUp />
                        {t('查看调用树', 'View tree')}
                      </span>
                    </span>
                  </button>
                ))
              )}
            </section>
          );
        })}
      </div>
    </div>
  );
}
