import { Language, Workspace, useProfile, useText, type Page } from './workspace';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { Provider } from '@radix-ui/react-tooltip';
import {
  ArrowUpRight,
  AlertTriangle,
  ArrowLeftRight,
  BookOpen,
  Check,
  CircleHelp,
  Clock3,
  FileChartColumn,
  FileInput,
  Download,
  Flame,
  FolderOpen,
  Gauge,
  GitFork,
  Layers3,
  Languages,
  ListOrdered,
  LoaderCircle,
  Moon,
  Network,
  PanelsTopLeft,
  Plus,
  ScanLine,
  Info,
  Sun,
  SlidersHorizontal,
  X,
} from 'lucide-react';
import { detectDefaultLocale, type Locale } from './i18n';
import { ProfilerWorkerClient } from './worker/profilerClient';
import type { FileProgress, OpenRecordingInfo, SelectionState } from './types/protocol';
import { clock, formatBytes } from './utils/format';
import { IconButton, Menu, Item, Group, Divider, Sheet } from './components/ui';
import { ProfilerHome } from './components/ProfilerHome';
import { OverviewView, Metadata } from './components/OverviewView';
import { CallTreeView, type PinState } from './components/CallTreeView';
import { FramesView } from './components/FramesView';
import { RenderWaitsView } from './components/RenderWaitsView';
import { WorkersStagesView } from './components/WorkersStagesView';
import { CompareView } from './components/CompareView';
import license from '../../../bench/chart/Rubik-OFL.txt?raw';

import { mappings } from './mappings';

const initial: SelectionState = {
  window: null,
  threadRole: '',
  mergePools: true,
  thread: null,
  eventType: 'execution',
  metric: 'self',
  symbolMode: 'named',
  root: null,
  attribution: null,
  callers: false,
};
const recordingSuffix = /\.(?:jfr(?:\.zst)?|ssojfr)$/i;
const isMap = (file: File) => /\.tiny(\.gz)?$/i.test(file.name);
function preference(key: string, value?: string) {
  try {
    if (value === undefined) return localStorage.getItem(key);
    localStorage.setItem(key, value);
  } catch (error) {
    console.warn('[Profiler] Browser preferences inaccessible', key, error);
  }
}

export function App() {
  const [locale, language] = useState<Locale>(() => {
    const saved = preference('sso.locale');
    return saved === 'en' || saved === 'zh-CN' ? saved : detectDefaultLocale();
  });
  const [light, theme] = useState(() => preference('sso.theme') === 'light');
  useEffect(() => {
    document.documentElement.lang = locale;
    preference('sso.locale', locale);
  }, [locale]);
  useEffect(() => {
    document.documentElement.dataset.theme = light ? 'light' : 'dark';
    preference('sso.theme', light ? 'light' : 'dark');
  }, [light]);
  return (
    <Language.Provider value={locale}>
      <Provider delayDuration={350}>
        <Viewer
          light={light}
          toggleTheme={() => theme(!light)}
          toggleLanguage={() => language(locale === 'en' ? 'zh-CN' : 'en')}
        />
      </Provider>
    </Language.Provider>
  );
}
function Viewer({
  light,
  toggleTheme,
  toggleLanguage,
}: {
  light: boolean;
  toggleTheme: () => void;
  toggleLanguage: () => void;
}) {
  const { t, d, locale } = useText();
  const [client, setClient] = useState<ProfilerWorkerClient>();
  const [viewing, setViewing] = useState(false);
  function enterAnalysis() {
    if (location.hash !== '#analysis') window.history.pushState(null, '', '#analysis');
    warn(undefined);
    setViewing(true);
  }
  function analyzer() {
    if (client) return client;
    const instance = new ProfilerWorkerClient();
    setClient(instance);
    return instance;
  }
  const [files, setFiles] = useState<OpenRecordingInfo[]>([]);
  const [active, setActive] = useState('');
  const rec = files.find((f) => f.recordingId === active);
  const [sel, set] = useState(initial);
  const [pins, pin] = useState<PinState[]>([]);
  const [page, tab] = useState<Page>('tree');
  const [history, remember] = useState<{ sel: SelectionState; page: Page }[]>([]);
  const [dialog, show] = useState<'help' | 'meta' | null>(null);
  const [busy, status] = useState(false);
  const [progress, update] = useState<FileProgress>();
  const [error, warn] = useState<string>();
  const [drag, drop] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const [trailing, setTrailing] = useState(() => preference('sso.shares') === 'tail');
  useEffect(() => {
    preference('sso.shares', trailing ? 'tail' : 'prefix');
  }, [trailing]);
  const map = useRef<HTMLInputElement>(null);
  const report = useCallback((err: unknown) => {
    if (err && typeof err === 'object' && 'code' in err && err.code === 'CANCELLED') return;
    console.error('[Profiler]', err);
    warn(
      err && typeof err === 'object' && 'message' in err
        ? ('code' in err ? err.code + ' · ' : '') + String(err.message)
        : String(err),
    );
  }, []);
  function activate(next?: OpenRecordingInfo, keepCompare = false) {
    setActive(next?.recordingId ?? '');
    if (next) enterAnalysis();
    else if (location.hash === '#analysis') window.history.back();
    const sources = next?.summary.sampleSources ?? [];
    const firstSource = sources[0]?.eventType;
    const preferredEvent =
      !next?.example && firstSource === 'execution' && sources.some((s) => s.eventType === 'activity')
        ? 'activity'
        : (firstSource ?? initial.eventType);
    set({ ...initial, eventType: preferredEvent });
    remember([]);
    pin([]);
    const eventsOnly = next && !next.summary.sampleSources.length;
    tab(
      keepCompare ? 'compare' : eventsOnly ? (next.summary.frameMetrics ? 'frames' : 'workers') : 'tree',
    );
    show(null);
  }
  useEffect(() => {
    return () => client?.dispose();
  }, [client]);
  useEffect(() => {
    function syncLocation() {
      // The URL identifies the view only. Files and the example never survive a reload.
      if (!active && location.hash === '#analysis')
        window.history.replaceState(null, '', location.pathname + location.search);
      setViewing(location.hash === '#analysis');
      show(null);
    }
    syncLocation();
    window.addEventListener('popstate', syncLocation);
    return () => window.removeEventListener('popstate', syncLocation);
  }, [active]);
  const analyzing = !!rec && viewing;
  const open = useCallback(() => {
    if (!busy) input.current?.click();
  }, [busy]);
  useEffect(() => {
    function key(e: KeyboardEvent) {
      if (dialog || e.defaultPrevented || document.querySelector('[role=dialog]')) return;
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'o') {
        e.preventDefault();
        open();
      }
    }
    window.addEventListener('keydown', key, true);
    return () => window.removeEventListener('keydown', key, true);
  }, [open, dialog]);
  function change(patch: Partial<SelectionState>, nextPage = page) {
    const next = { ...sel, ...patch };
    if (JSON.stringify(next) === JSON.stringify(sel) && nextPage === page) return;
    remember((h) => [...h.slice(-19), { sel, page }]);
    set(next);
    tab(nextPage);
  }
  function back() {
    const prev = history.at(-1);
    if (prev) {
      set(prev.sel);
      tab(prev.page);
      remember(history.slice(0, -1));
    }
  }
  async function apply(source?: File | string, label?: string) {
    if (!client || !rec || busy) return;
    status(true);
    warn(undefined);
    try {
      let bytes: Uint8Array | undefined;
      if (source) {
        const blob = typeof source === 'string' ? await fetch('./mappings/' + source) : source;
        if (blob instanceof Response && !blob.ok) throw new Error('HTTP ' + blob.status);
        bytes = new Uint8Array(await blob.arrayBuffer());
        if (!bytes.length) throw new Error(t('映射文件为空', 'Empty mapping file'));
      }
      const info = await client.applyMapping(rec.recordingId, bytes);
      setFiles((old) =>
        old.map((item) => (item === rec ? { ...item, ...info, mappingLabel: label } : item)),
      );
    } catch (err) {
      report(err);
    } finally {
      status(false);
    }
  }
  async function importFiles(list: File[]) {
    if (busy || !list.length) return;
    const maps = list.filter(isMap);
    const jfr = list.filter((f) => recordingSuffix.test(f.name));
    if (jfr.length + maps.length !== list.length || maps.length > 1 || (!jfr.length && !analyzing)) {
      warn(
        t(
          '请选择 .jfr.zst、.jfr 或 .ssojfr 录制，可附带一份 Tiny 映射。',
          'Choose .jfr.zst, .jfr or .ssojfr recordings and at most one Tiny mapping.',
        ),
      );
      return;
    }
    if (!jfr.length) {
      await apply(maps[0], maps[0].name);
      return;
    }
    status(true);
    warn(undefined);
    try {
      const bytes = maps.length ? new Uint8Array(await maps[0].arrayBuffer()) : undefined;
      if (bytes?.length === 0) throw new Error(t('映射文件为空', 'Empty mapping file'));
      const worker = analyzer();
      let example = files.find((f) => f.example);
      for (const file of jfr) {
        const info = await worker.importFile(file, bytes, update);
        if (example) {
          await worker.closeRecording(example.recordingId);
          example = undefined;
        }
        const item = { ...info, mappingLabel: maps[0]?.name };
        setFiles((old) => [...old.filter((f) => !f.example), item]);
        activate(item, analyzing && page === 'compare' && !rec.example);
      }
    } catch (err) {
      report(err);
    } finally {
      update(undefined);
      status(false);
    }
  }
  async function exportJfr() {
    if (!rec || rec.example || !client || busy) return;
    show(null);
    status(true);
    warn(undefined);
    try {
      const blob = await client.exportFile(rec.recordingId, update);
      const link = document.createElement('a');
      link.href = URL.createObjectURL(blob);
      link.download = rec.alias.replace(recordingSuffix, '.jfr');
      // Browsers start fetching the object URL asynchronously after the click.
      setTimeout(() => URL.revokeObjectURL(link.href), 30_000);
      link.click();
    } catch (err) {
      report(err);
    } finally {
      update(undefined);
      status(false);
    }
  }
  async function close() {
    if (!rec || !client || busy) return;
    try {
      status(true);
      await client.closeRecording(active);
      const rest = files.filter((f) => f !== rec);
      setFiles(rest);
      activate(rest.at(-1));
      warn(undefined);
    } catch (err) {
      report(err);
    } finally {
      status(false);
    }
  }
  async function example() {
    if (busy || rec) return;
    status(true);
    warn(undefined);
    try {
      const item = await analyzer().example();
      setFiles([item]);
      activate(item);
    } catch (err) {
      report(err);
    } finally {
      status(false);
    }
  }
  const win = sel.window ?? rec?.summary.window;
  const openButton = (
    <button className="primary" disabled={busy} onClick={open}>
      <FolderOpen />
      {t('打开 JFR', 'Open JFR')}
    </button>
  );
  return (
    <div
      className={analyzing ? 'app' : 'app landing'}
      onDragOver={(e) => {
        if (e.dataTransfer.types.includes('Files')) {
          e.preventDefault();
          drop(!busy);
        }
      }}
      onDragLeave={(e) => {
        if (!(e.relatedTarget instanceof Node) || !e.currentTarget.contains(e.relatedTarget))
          drop(false);
      }}
      onDrop={(e) => {
        e.preventDefault();
        drop(false);
        void importFiles(Array.from(e.dataTransfer.files));
      }}
    >
      <input
        hidden
        ref={input}
        type="file"
        multiple
        accept=".jfr.zst,.jfr,.ssojfr,.tiny,.gz"
        onChange={(e) => {
          void importFiles(Array.from(e.target.files ?? []));
          e.target.value = '';
        }}
      />
      <input
        hidden
        ref={map}
        type="file"
        accept=".tiny,.gz"
        onChange={(e) => {
          void importFiles(Array.from(e.target.files ?? []));
          e.target.value = '';
        }}
      />
      <header>
        <div className="top">
          <div className="brand">
            <svg viewBox="0 0 36 36" fill="none" aria-hidden="true">
              <path d="M2 22 12 4h8L10 22z" fill="#ac97ff" />
              <path d="M9 32 24.5 4h8L17 32z" fill="#8970ff" />
              <path d="M21.5 32 29 18h7l-7.5 14z" fill="#b7a7ff" />
            </svg>
            {analyzing ? (
              <button
                className="home-link"
                aria-label={t('返回首页', 'Back to home')}
                disabled={busy}
                onClick={() => window.history.back()}
              >
                SSO <span>Profiler</span>
              </button>
            ) : (
              'SSOptimizer'
            )}
          </div>
          {analyzing && (
            <>
              <span className="vr" />
              <Menu
                className="recording"
                label={d.controls.recording}
                disabled={busy}
                trigger={
                  <>
                    <FileChartColumn />
                    <span className="truncate">
                      {rec.example ? t('战斗模拟', 'Combat simulation') : rec.alias}
                    </span>
                    {rec.example && <span className="demo">{t('示例', 'Demo')}</span>}
                  </>
                }
              >
                <Group>{d.controls.recording}</Group>
                {files.map((f) => (
                  <Item
                    key={f.recordingId}
                    onSelect={() => {
                      if (f !== rec) activate(f);
                    }}
                  >
                    {f.alias} · {f.recordingId}
                    {rec === f && <Check />}
                  </Item>
                ))}
                <Divider />
                <Item onSelect={open}>
                  <Plus />
                  {d.importJfr}
                </Item>
                {!rec.example && (
                  <Item onSelect={() => void exportJfr()}>
                    <Download />
                    {t('导出原始 JFR', 'Export original JFR')}
                  </Item>
                )}
                <Item onSelect={() => void close()}>
                  <X />
                  {d.closeRecording}
                </Item>
              </Menu>
              <span className="duration">
                <Clock3 />
                {clock(Number(rec.summary.window.endNs) - Number(rec.summary.window.startNs), 1)}
              </span>
              <button
                className="ghost recording-detail"
                aria-label={t('录制详情', 'Recording details')}
                onClick={() => show('meta')}
              >
                <Info />
                <span>{t('录制详情', 'Recording details')}</span>
              </button>
            </>
          )}
          <div className="actions">
            {!analyzing && (
              <a
                className="project-link"
                href="https://github.com/KasumiNova/SSOptimizer"
                target="_blank"
                rel="noreferrer"
              >
                GitHub <ArrowUpRight />
              </a>
            )}
            <IconButton
              icon={Languages}
              label={locale === 'en' ? '简体中文' : 'English'}
              onClick={toggleLanguage}
            />
            <IconButton
              icon={light ? Moon : Sun}
              label={light ? t('深色模式', 'Dark mode') : t('浅色模式', 'Light mode')}
              onClick={toggleTheme}
            />
            <IconButton icon={CircleHelp} label={t('帮助', 'Help')} onClick={() => show('help')} />
            {analyzing && openButton}
          </div>
        </div>
      </header>
      {drag && (
        <div className="drop">
          <FileInput />
          {t(
            '松开以导入 .jfr.zst、.jfr、.ssojfr 或映射',
            'Drop .jfr.zst, .jfr, .ssojfr or a mapping here',
          )}
        </div>
      )}
      {error && (
        <div className="alert" role="alert">
          <AlertTriangle />
          <span>
            {error.startsWith('CORRUPT_INPUT') &&
              t(
                '文件损坏或格式无效，请确认录制和传输已完成。',
                'Invalid or damaged file. Check that recording and transfer have finished. ',
              )}
            {error}
          </span>
          <IconButton label={t('关闭', 'Dismiss')} icon={X} onClick={() => warn(undefined)} />
        </div>
      )}
      {busy && (
        <div className="loading" role="status">
          <LoaderCircle className="spin" />
          {progress ? (
            <>
              <span className="truncate">
                {progress.operation === 'export'
                  ? t('正在导出', 'Exporting')
                  : t('正在导入', 'Importing')}{' '}
                {progress.fileName}
              </span>
              <progress value={progress.bytesRead} max={progress.totalBytes} />
              {formatBytes(progress.bytesRead)} / {formatBytes(progress.totalBytes)}
              <button onClick={() => client?.cancelTransfer(progress.reqId)}>
                {progress.operation === 'export' ? t('取消导出', 'Cancel export') : d.cancelImport}
              </button>
            </>
          ) : (
            t('正在准备分析环境…', 'Preparing workspace…')
          )}
        </div>
      )}
      {dialog === 'help' && (
        <Sheet title={t('使用帮助', 'Profiler guide')} onClose={() => show(null)}>
          <h3>{t('如何录制 JFR？', 'How do I record a JFR file?')}</h3>
          <p>
            {t(
              '在 SSOptimizer 设置的「性能分析」中点击「开始录制」。复现卡顿后点击「停止并导出」，再点「打开目录」找到默认的 .jfr.zst 录制。默认录制已包含完整帧边界、渲染回放与阻塞等待事件；排查并行切片内部细节时，可在高级设置中临时开启「记录并行切片明细」。',
              'In SSOptimizer settings under Profiling, click Start Recording. Reproduce the stutter, click Stop & Export, then open the output folder to find the default .jfr.zst recording. Default recordings already include frame boundaries, render replay, and blocking waits; enable Stride slice detail in Advanced settings only when debugging per-slice scheduling.',
            )}
          </p>
          <h3>{t('开始分析', 'Start profiling')}</h3>
          <p>
            {t(
              '拖放 .jfr.zst、.jfr 或实验格式 .ssojfr，或用 Ctrl / ⌘ + O 打开。支持混合对比。在「录制详情」中可导出完整的原始 JFR。所有分析都在浏览器内完成，刷新将清空录制。示例用合成事件演示交互，不代表实测性能。',
              'Drop .jfr.zst, .jfr or experimental .ssojfr files or press Ctrl / ⌘ + O. Compare across formats or export the full original JFR from Recording details. Analysis stays in this browser. Reloading clears the session. Demo events are synthetic and do not represent measured performance.',
            )}
          </p>
          <h3>{t('定位瓶颈', 'Investigate a bottleneck')}</h3>
          <p>
            {t(
              '时间轴拖选区间，或在明细表中选择。点击整行展开或收起，右键、Shift + F10 或行末菜单可查看详情、沿路径深入和查调用者。点击路径中的任意一级可返回。热点行展开上游调用者，开销归属行打开该组的完整调用路径。',
              'Drag on the timeline or choose a range in the table. Click a row to expand. Use right-click, Shift + F10 or the row menu for details, path focus and callers. Select any breadcrumb to go back. Expand a hotspot for callers or open an attribution group to trace its paths.',
            )}
          </p>
          <p>
            {t(
              '多线程调用树按线程分支，默认合并能从名称识别的同一池工作线程。取消表头的「合并线程池」可逐条对比。深入分析和固定方法会保留所在分支，比例始终按完整选区计算。',
              'The tree separates threads and groups workers with recognized pool names. Uncheck Merge thread pools to compare workers. Focusing or pinning a method keeps its thread scope. Shares still use the entire selection.',
            )}
          </p>
          <p>
            {t(
              '悬停高亮整段子树。蓝色标出同级前三项及并列项中不足 1% 的非零开销。向下滚动收起概览，上滚回到概览。点击置顶行可定位到原节点。连续单分支合并成一行，点击可逐层查看。',
              'Hover to highlight a branch. Blue marks nonzero shares below 1% among the top three siblings, including ties. Scroll down to focus and back up for the overview. Click a sticky row to jump to its origin or a chain to reveal each method.',
            )}
          </p>
          <h3>{t('如何阅读时间占比', 'Reading time shares')}</h3>
          <p>
            {t(
              '开销类型只列出录制中可用的视角。CPU 估计线程实际使用的处理器时间，Wall 包含等待。普通 JDK 执行事件可能包含挂起的原生方法。多线程的开销可以重叠，单帧耗时请看帧分析。自身只统计方法本身，含子调用包括下游工作。',
              'Cost type lists the sources in this recording. CPU estimates processor time. Wall includes waits. JDK execution events can include blocked native methods. Concurrent threads may overlap. Use frame analysis for elapsed times. Self excludes callees.',
            )}
          </p>
          <h3>{t('符号映射', 'Mapping')}</h3>
          <p>
            {t(
              '按游戏版本选择公开子集或导入 .tiny / .tiny.gz。与多份录制同时拖入时，同一份映射应用于本次全部文件。',
              'Select a matching public subset or load a .tiny / .tiny.gz file. A mapping dropped together with recordings applies to that entire batch.',
            )}
          </p>
          <h3>{t('模组归属', 'Mod attribution')}</h3>
          <p>
            {t(
              'SSO 录制会自动携带类来源。打开 JFR 即可在方法旁查看模组名称，在录制详情中查看匹配数量。来源冲突、动态生成或录制中缺少来源的类保持未归属。',
              'SSO includes class origins in the JFR. Mod names appear beside methods and recording details show match counts. Ambiguous, generated or unrecorded classes remain unattributed.',
            )}
          </p>
          <details>
            <summary>Rubik · SIL Open Font License</summary>
            <pre>{license}</pre>
          </details>
        </Sheet>
      )}

      {!analyzing && (
        <ProfilerHome
          openButton={openButton}
          busy={busy}
          example={example}
          resume={rec ? enterAnalysis : undefined}
          help={() => show('help')}
        />
      )}
      {client && analyzing && win && (
        <Workspace.Provider
          value={{
            client,
            rec,
            sel,
            change,
            page,
            report,
            trailing,
            setTrailing,
            back: history.length ? back : undefined,
          }}
        >
          {dialog === 'meta' && (
            <Metadata onClose={() => show(null)} exportJfr={exportJfr} busy={busy} />
          )}
          <AnalysisLayout
            key={active}
            choose={tab}
            controls={
              <>
                <span className="rule" />
                <Menu
                  label={d.controls.symbols}
                  className="mapping"
                  disabled={busy}
                  align="end"
                  trigger={
                    <>
                      <BookOpen />
                      <span className="truncate">{rec.mappingLabel ?? t('符号映射', 'Mappings')}</span>
                    </>
                  }
                >
                  <Group>{d.publicMappings}</Group>
                  {mappings.map(([label, file]) => (
                    <Item key={file} onSelect={() => void apply(file, label)}>
                      {label}
                      {rec.mappingLabel === label && <Check />}
                    </Item>
                  ))}
                  <Divider />
                  <Item onSelect={() => map.current?.click()}>{d.importMapping}</Item>
                  {rec.hasMapping && <Item onSelect={() => void apply()}>{d.clearMapping}</Item>}
                </Menu>
              </>
            }
          >
            <div
              className="content"
              key={
                active +
                rec.revision +
                (['tree', 'flame', 'hot', 'attribution'].includes(page) ? 'sample' : page)
              }
            >
              {page === 'frames' ? (
                <FramesView key={JSON.stringify(sel.window)} />
              ) : page === 'render' ? (
                <RenderWaitsView />
              ) : page === 'workers' ? (
                <WorkersStagesView />
              ) : page === 'compare' ? (
                <CompareView recordings={files} open={open} />
              ) : (
                <CallTreeView pins={pins} pin={pin} />
              )}
            </div>
          </AnalysisLayout>
        </Workspace.Provider>
      )}
    </div>
  );
}

function AnalysisLayout({
  controls,
  children,
  choose,
}: {
  controls: ReactNode;
  children: ReactNode;
  choose: (page: Page) => void;
}) {
  const { page } = useProfile();
  const { t } = useText();
  const workspace = useRef<HTMLElement>(null);

  useLayoutEffect(() => {
    const main = workspace.current!;
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)');
    let animation = 0;
    let target = 0;
    let position = 0;
    let previous = 0;
    let limit = 0;
    let result: HTMLElement | null = null;
    function cancel() {
      cancelAnimationFrame(animation);
      animation = 0;
      result = null;
    }
    function move(now: number) {
      // Keep the fractional position between ticks. A burst of wheel events changes the
      // destination without restarting the animation or dropping the current frame.
      const elapsed = Math.max(0, now - previous);
      previous = now;
      position += (target - position) * (1 - Math.exp(-elapsed / 35));
      if (reduced.matches || Math.abs(target - position) < 0.5) position = target;
      main.scrollTop = Math.min(limit, position);
      if (result) result.scrollTop = Math.max(0, position - limit);
      if (position === target) cancel();
      else animation = requestAnimationFrame(move);
    }
    function wheel(e: WheelEvent) {
      if (
        e.ctrlKey ||
        e.shiftKey ||
        e.defaultPrevented ||
        Math.abs(e.deltaX) >= Math.abs(e.deltaY) ||
        !(e.target instanceof Element)
      )
        return;
      if (e.target.closest('.sys-list')) {
        cancel();
        return;
      }
      const delta = e.deltaY * (e.deltaMode === 1 ? 16 : e.deltaMode === 2 ? main.clientHeight : 1);
      limit = main.scrollHeight - main.clientHeight;
      let list = e.target.closest<HTMLElement>(
        '.tree-scroll,.scroll,.flame-viewport,.frame-detail,.content',
      );
      while (list && list.scrollHeight <= list.clientHeight)
        list = list.parentElement!.closest('.frame-detail,.content');
      if (animation && result !== list) cancel();
      if (!animation) {
        // Inside the list the browser handles native scrolling and inertia.
        if (delta > 0 ? main.scrollTop >= limit : main.scrollTop <= 0 || list?.scrollTop) return;
        result = list;
        position = target = main.scrollTop + (list?.scrollTop ?? 0);
        previous = performance.now();
      }
      e.preventDefault();
      const max = limit + (list ? list.scrollHeight - list.clientHeight : 0);
      target = Math.min(max, Math.max(0, target + delta));
      if (!animation) move(previous);
    }
    // On touch devices let the browser pan the outer view first, including momentum.
    function align() {
      main.toggleAttribute('data-overview', main.scrollTop + main.clientHeight < main.scrollHeight - 1);
    }
    const observer = new ResizeObserver(align);
    observer.observe(main);
    observer.observe(main.querySelector('.overview')!);
    main.addEventListener('scroll', align, { passive: true });
    main.addEventListener('pointerdown', cancel);
    main.addEventListener('keydown', cancel);
    main.addEventListener('wheel', wheel, { passive: false });
    align();
    return () => {
      observer.disconnect();
      main.removeEventListener('scroll', align);
      cancel();
      main.removeEventListener('pointerdown', cancel);
      main.removeEventListener('keydown', cancel);
      main.removeEventListener('wheel', wheel);
    };
  }, []);
  return (
    <main ref={workspace} className="workspace">
      <div className="section-title">
        <h2 className="heading">
          <Gauge />
          {t('性能概览', 'Performance overview')}
        </h2>
        {controls}
      </div>
      <div className="overview">
        <OverviewView />
      </div>
      <section className="analysis">
        <div className="navline">
          <Navigation page={page} choose={choose} />
        </div>
        {children}
      </section>
    </main>
  );
}

function Navigation({ page, choose }: { page: Page; choose: (page: Page) => void }) {
  const { t, d, locale } = useText();
  const nav = useRef<HTMLElement>(null);
  const tabs = [
    ['tree', Network, t('调用树', 'Call tree')],
    ['hot', ListOrdered, t('热点方法', 'Hotspots')],
    ['frames', ScanLine, t('帧分析', 'Frames')],
  ] as const;
  const advanced = [
    ['flame', Flame, d.calltree.modeFlame],
    ['render', Layers3, t('渲染与等待', 'Render & waits')],
    ['workers', GitFork, t('并行与加载', 'Workers & stages')],
    ['attribution', PanelsTopLeft, t('开销归属', 'Attribution')],
    ['compare', ArrowLeftRight, t('录制对比', 'Compare')],
  ] as const;

  const selected = advanced.find(([id]) => id === page);
  const AdvancedIcon = selected?.[1] ?? SlidersHorizontal;
  const advancedLabel = t('高级选项', 'Advanced');
  useLayoutEffect(() => {
    const list = nav.current!;
    const active = list.querySelector<HTMLButtonElement>(
      'button[aria-pressed=true], button[aria-current=page]',
    )!;
    const align = () => {
      list.style.setProperty('--offset', active.offsetLeft + 'px');
      list.style.setProperty('--width', active.offsetWidth + 'px');
      if (
        active.offsetLeft < list.scrollLeft ||
        active.offsetLeft + active.offsetWidth > list.scrollLeft + list.clientWidth
      ) {
        list.scrollLeft = active.offsetLeft + (active.offsetWidth - list.clientWidth) / 2;
      }
    };
    align();
    const watch = new ResizeObserver(align);
    watch.observe(list);
    for (const button of list.querySelectorAll('button')) watch.observe(button);
    return () => watch.disconnect();
  }, [page, locale]);
  return (
    <nav
      ref={nav}
      aria-label={t('分析视图', 'Analysis views')}
      onKeyDown={(event) => {
        const list = event.currentTarget;
        if (!list.contains(event.target as Node)) return;
        const buttons = [...list.querySelectorAll('button')];
        const current = buttons.indexOf(event.target as HTMLButtonElement);
        const next =
          event.key === 'ArrowLeft'
            ? current - 1
            : event.key === 'ArrowRight'
              ? current + 1
              : event.key === 'Home'
                ? 0
                : event.key === 'End'
                  ? buttons.length - 1
                  : null;
        if (next !== null) {
          event.preventDefault();
          buttons[(next + buttons.length) % buttons.length].focus();
        }
      }}
    >
      {tabs.map(([id, Icon, name]) => (
        <button key={id} aria-pressed={page === id} onClick={() => choose(id)}>
          <Icon />
          {name}
        </button>
      ))}
      <Menu
        label={advancedLabel}
        className="advanced-tools"
        current={selected?.[2]}
        trigger={
          <>
            <AdvancedIcon />
            {selected?.[2] ?? advancedLabel}
          </>
        }
      >
        <Group>{advancedLabel}</Group>
        {advanced.map(([id, Icon, name]) => (
          <Item key={id} onSelect={() => choose(id)}>
            <Icon />
            {name}
            {page === id && <Check />}
          </Item>
        ))}
      </Menu>
    </nav>
  );
}
