import {
  Activity,
  ArrowRight,
  CirclePlay,
  FileQuestionMark,
  GitCompareArrows,
  Network,
  ShieldCheck,
} from 'lucide-react';
import type { ReactNode } from 'react';
import { useText } from '../workspace';

// A decorative stack of traces. No recording or analysis session is created on the home page.
function Signal() {
  const markers: { x: number; y: number; top: number }[] = [];
  const traces = Array.from({ length: 46 }, (_, i) => {
    const t = i / 45;
    const points = [];
    const marker = i === 12 ? 234 : i === 26 ? 420 : i === 18 ? 570 : null;
    for (let x = 0; x <= 720; x += 3) {
      const u = x - 114 * t;
      const peak = (center: number, width: number) => Math.exp(-(((u - center) / width) ** 2));
      const h =
        (125 - t * 72) * peak(210 + 20 * Math.sin(t * 4), 44 + t * 23) +
        (235 - t * 157) * peak(373 - 30 * t, 43 + t * 37) +
        (95 + 22 * Math.sin(t * 4)) * peak(507 + 24 * t, 41 + t * 8) +
        40 * peak(302, 110) +
        16 * Math.sin(u / 34 + t * 7) +
        7 * Math.cos(u / 14 - t * 4) +
        4 * Math.sin(u / 8 + t * 8);
      const y = 313 + t * 132 - x * 0.074 - h * Math.sin((Math.PI * x) / 720);
      if (x === marker) markers.push({ x, y, top: i === 26 ? 52 : 114 });
      points.push(x + ',' + y.toFixed(1));
    }
    return 'M' + points.join(' ') + 'V480H0Z';
  });
  return (
    <svg className="signal" viewBox="0 0 720 480" aria-hidden="true" fill="none">
      <defs>
        <linearGradient id="signal-ink">
          <stop stopColor="var(--blue)" />
          <stop offset=".55" stopColor="var(--accent)" />
          <stop offset=".84" stopColor="var(--solid)" />
          <stop offset="1" stopColor="var(--pink)" />
        </linearGradient>
        <pattern id="dots" width="24" height="24" patternUnits="userSpaceOnUse">
          <circle cx="12" cy="12" r="1" fill="var(--dim)" opacity=".34" />
        </pattern>
      </defs>
      <rect width="720" height="480" fill="url(#dots)" />
      <g stroke="url(#signal-ink)" strokeWidth="1.45" strokeLinejoin="round" fill="var(--bg)">
        {traces.map((d, i) => (
          <path key={i} d={d} strokeOpacity={1 - i * 0.011} />
        ))}
      </g>
      {markers.map(({ x, y, top }) => {
        return (
          <g key={x} stroke="currentColor" transform={`translate(${x} ${y})`}>
            <path d={`M0 0V${top - y}`} strokeDasharray="3 5" opacity=".6" />
            <circle r="12" fill="currentColor" fillOpacity=".1" strokeOpacity=".4" />
            <circle r="5" fill="currentColor" stroke="var(--bg)" strokeWidth="2" />
          </g>
        );
      })}
    </svg>
  );
}

const signal = <Signal />;

export function ProfilerHome({
  openButton,
  busy,
  resume,
  example,
  help,
}: {
  openButton: ReactNode;
  busy: boolean;
  resume?: () => void;
  example: () => void;
  help: () => void;
}) {
  const { t } = useText();
  return (
    <main className="home enter">
      <section className="intro">
        {signal}
        <div className="intro-copy">
          <h1>
            SSO <span>Profiler</span>
          </h1>
          <p>
            {t(
              '专为 Starsector 打造的 JFR 性能分析工具。沿时间轴定位慢帧，追踪调用路径，找出战斗卡顿的原因。',
              'A JFR performance analyzer for Starsector. Find slow frames on the timeline and trace the calls behind combat stutters.',
            )}
          </p>
          <div className="home-actions">
            {openButton}
            <button disabled={busy} onClick={resume ?? example}>
              {resume ? (
                <>
                  <ArrowRight />
                  {t('继续分析', 'Resume analysis')}
                </>
              ) : (
                <>
                  <CirclePlay />
                  {t('查看交互示例', 'Explore demo')}
                </>
              )}
            </button>
          </div>
          <p className="file-hint">
            {t(
              '支持直接拖入 .jfr.zst、.jfr 和 .ssojfr 文件',
              'Or drop .jfr.zst, .jfr or .ssojfr files here',
            )}
          </p>
        </div>
      </section>
      <section className="capabilities" aria-label={t('分析功能', 'Analysis features')}>
        <div>
          <h2>
            <Activity />
            {t('逐帧分析', 'Frame analysis')}
          </h2>
          <p>
            {t(
              '对照 FPS、帧耗时与战斗推进速度，查看慢帧中逻辑和渲染各用了多久。',
              'Compare FPS, frame times and combat speed. Inspect logic and rendering time for a single frame.',
            )}
          </p>
        </div>
        <div>
          <h2>
            <Network />
            {t('调用追踪', 'Call tracing')}
          </h2>
          <p>
            {t(
              '从热点方法向上追踪调用者，在调用树中查看线程开销和模组归属。',
              'Trace hot methods back to their callers and see costs by thread and mod in the call tree.',
            )}
          </p>
        </div>
        <div>
          <h2>
            <GitCompareArrows />
            {t('录制对比', 'Recording comparison')}
          </h2>
          <p>
            {t(
              '对比两份录制或不同时间段，查看方法和子系统的开销占比变化。',
              'Compare two recordings or time ranges to see how costs shift between methods and subsystems.',
            )}
          </p>
        </div>
      </section>
      <footer>
        <span>
          <ShieldCheck />
          {t('文件仅在浏览器内解析，不会上传。', 'Files stay in your browser and are never uploaded.')}
        </span>
        <button className="link" onClick={help}>
          <FileQuestionMark />
          {t('如何录制 JFR？', 'How do I record a JFR file?')}
        </button>
      </footer>
    </main>
  );
}
