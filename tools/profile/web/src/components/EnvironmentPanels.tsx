import { useState } from 'react';
import { Search } from 'lucide-react';
import { useProfile, useText } from '../workspace';
import type { SummaryResponse, SystemStatsResponse } from '../types/protocol';
import { formatBytes, formatInt, formatNsToMs } from '../utils/format';
import { sourceLabel } from '../utils/sampleSources';
import { Facts } from './ui';

export function DeviceInfo({
  model,
  stats,
}: {
  model: string | null;
  stats?: SystemStatsResponse | null;
}) {
  const { rec } = useProfile();
  const { t } = useText();
  const { environment: env, cpuInfo: cpu } = rec.summary;
  // 部分 JVM 报告的 cores 等于逻辑处理器数，不能以此确定物理核心数。
  const topology = [
    cpu?.sockets && cpu.sockets > 1 ? cpu.sockets + t(' 插槽', ' sockets') : null,
    cpu && cpu.cores > 0 && cpu.cores !== cpu.hwThreads ? cpu.cores + t(' 核', ' cores') : null,
    cpu && cpu.hwThreads > 0 ? cpu.hwThreads + t(' 硬件线程', ' hardware threads') : null,
    env && env.cpu_cores > 0 ? t('JVM 可用处理器 ', 'JVM processors ') + env.cpu_cores : null,
  ]
    .filter(Boolean)
    .join(' · ');
  return (
    <div className="sys-res-grid sys-device">
      <Facts
        items={[
          [
            t('操作系统', 'Operating system'),
            env && [env.os_name, env.os_arch].filter(Boolean).join(' · '),
          ],
          ['CPU', model],
          [t('处理器拓扑', 'Topology'), topology],
          [
            t('物理内存', 'Physical RAM'),
            stats?.physicalTotalBytes && formatBytes(stats.physicalTotalBytes),
          ],
          [t('游戏版本', 'Game build'), rec.summary.session?.game_build],
          ['SSO', rec.summary.session?.build],
        ]}
      />
      <Facts
        items={[
          ['GPU', env?.gl_renderer],
          ['OpenGL', env && [env.gl_vendor, env.gl_version].filter(Boolean).join(' · ')],
          ['Flare2D', env?.flare_tier],
          [
            t('分辨率', 'Resolution'),
            env && env.width_px > 0 && env.height_px > 0 ? env.width_px + ' × ' + env.height_px : null,
          ],
          [
            t('界面缩放', 'UI scale'),
            env && env.ui_scale > 0 ? Math.round(env.ui_scale * 100) + '%' : null,
          ],
          [
            t('帧率限制', 'Frame limit'),
            env && env.width_px > 0
              ? [
                  env.max_fps > 0 ? env.max_fps + ' FPS' : null,
                  'VSync ' + (env.vsync ? t('开', 'on') : t('关', 'off')),
                ]
                  .filter(Boolean)
                  .join(' · ')
              : null,
          ],
        ]}
      />
    </div>
  );
}

export function JvmInfo({ stats }: { stats?: SystemStatsResponse | null }) {
  const { rec } = useProfile();
  const { t } = useText();
  const env = rec.summary.environment;
  const args = env?.jvm_options;
  return (
    <div className="sys-jvm">
      <Facts
        items={[
          ['Java', env?.java_version],
          [t('堆上限', 'Heap max'), stats?.heapMaxBytes && formatBytes(stats.heapMaxBytes)],
          [t('录制中的 GC', 'Observed GC'), rec.gcNames.join(' · ')],
        ]}
      />
      <div className="sys-note">
        {args == null
          ? t('这份录制没有提供 JVM 启动参数。', 'JVM options were not recorded.')
          : args.length
            ? t(
                '按启动顺序展示 JVM 开关和数值参数。系统属性、代理和路径不会写入此字段。',
                'JVM switches and numeric options in launch order. This field excludes properties, agents and paths.',
              )
            : t('没有符合采集规则的 JVM 参数。', 'No matching JVM options.')}
      </div>
      {args && args.length > 0 && (
        <div className="sys-tokens">
          {args.map((arg, i) => (
            <code key={i}>{arg}</code>
          ))}
        </div>
      )}
    </div>
  );
}

export function Telemetry({ selection }: { selection?: SummaryResponse | null }) {
  const { rec, sel } = useProfile();
  const { t, d } = useText();
  const { session, sampleSources, eventTypeCounts } = rec.summary;
  const peaks = selection?.scenePeaks;
  const labels: Record<string, string> = {
    ships: t('舰船', 'Ships'),
    fighters: t('战机', 'Fighters'),
    projectiles: t('射弹', 'Projectiles'),
    missiles: t('导弹', 'Missiles'),
    particles: t('粒子', 'Particles'),
  };
  const timings: Record<string, [string, string]> = {
    intervalMs: [t('基础周期', 'Base interval'), 'ms'],
    wallIntervalMs: ['Wall', 'ms'],
    cpuIntervalUs: ['CPU', 'µs'],
    strideBatchThresholdUs: [t('Stride 批次阈值', 'Stride batch threshold'), 'µs'],
    allocationIntervalKb: [t('分配间隔', 'Allocation interval'), 'KiB'],
    hardwareEvent: [t('硬件事件', 'Hardware event'), ''],
    hardwarePeriod: [t('硬件周期', 'Hardware period'), ''],
  };
  const thresholds = session?.thresholds
    .split(',')
    .map((pair) => {
      const [key, value] = pair.split('=');
      return timings[key] && value
        ? [timings[key][0], value, timings[key][1]].filter(Boolean).join(' ')
        : pair;
    })
    .join(' · ');
  const events = Object.entries(eventTypeCounts).sort((a, b) => Number(b[1]) - Number(a[1]));
  return (
    <div className="sys-telemetry">
      {peaks && Object.keys(peaks).length > 0 && (
        <div className="sys-entity">
          <strong>
            {sel.window
              ? t('选区实体峰值', 'Peak counts in selection')
              : t('全时段实体峰值', 'Peak counts in recording')}
          </strong>
          {Object.entries(labels).map(
            ([key, label]) =>
              peaks[key] != null && (
                <span key={key}>
                  {label} <b>{formatInt(peaks[key])}</b>
                </span>
              ),
          )}
        </div>
      )}
      <div className="sys-res-grid">
        <div>
          {session && (
            <Facts
              items={[
                [
                  t('录制档位', 'Preset'),
                  [session.preset, session.profile_event].filter(Boolean).join(' · '),
                ],
                [t('命名空间', 'Namespace'), session.namespace],
                [t('事件组', 'Event groups'), session.enabled_groups.split(',').join(', ')],
                [t('周期与阈值', 'Timing'), thresholds || session.interval_ms + ' ms'],
              ]}
            />
          )}
          <div className="sys-tokens">
            {sampleSources.map((x) => (
              <span key={x.eventType}>
                {[
                  sourceLabel(x, t),
                  x.engine,
                  x.intervalNs &&
                    (Number(x.intervalNs) < 1e6
                      ? Number(x.intervalNs) / 1000 + ' µs'
                      : formatNsToMs(x.intervalNs)),
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </span>
            ))}
          </div>
          {!sampleSources.length && <div className="sys-note">{t('未录制调用栈', 'No stack data')}</div>}
        </div>
        <div className="sys-list">
          <table>
            <thead>
              <tr>
                <th>
                  {t('事件类型', 'Event type')} · {d.controls.fullWindow}
                </th>
                <th>{t('事件数', 'Events')}</th>
              </tr>
            </thead>
            <tbody>
              {events.map(([key, n]) => (
                <tr key={key}>
                  <td>
                    <code>{key}</code>
                  </td>
                  <td>{formatInt(n)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

export function ModList() {
  const { rec } = useProfile();
  const { t, locale } = useText();
  const [query, setQuery] = useState('');
  const env = rec.summary.environment;
  const full = rec.modSources.length > 0;
  const mods = full
    ? rec.modSources
    : (env?.mods_summary.split(',') ?? [])
        .filter((x) => x.includes('@'))
        .map((x) => {
          const i = x.indexOf('@');
          return {
            mod_id: x.slice(0, i),
            mod_version: x.slice(i + 1),
            mod_name: '',
            jar_name: '',
            package_prefixes: [],
          };
        });
  if (!mods.length)
    return (
      <div className="sys-note">
        {env?.mod_count === 0
          ? t('没有启用模组。', 'No enabled mods.')
          : t('录制未提供模组清单。', 'No mod list recorded.')}
      </div>
    );
  const search = query.trim().toLowerCase();
  const rows = mods.filter((m) =>
    [m.mod_id, m.mod_name, m.mod_version, m.jar_name, ...m.package_prefixes].some((v) =>
      v.toLowerCase().includes(search),
    ),
  );
  const order = new Intl.Collator(locale, { numeric: true, sensitivity: 'base' });
  rows.sort((a, b) => order.compare(a.mod_name || a.mod_id, b.mod_name || b.mod_id));
  const label = t('搜索模组、ID、版本、JAR 或包名', 'Search mods, IDs, versions, JARs or packages');
  return (
    <>
      <div className="sys-mod-tools">
        <label className="search">
          <Search />
          <input
            type="search"
            placeholder={label}
            aria-label={label}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </label>
        <span aria-live="polite">
          {rows.length} / {mods.length}
        </span>
        {!full && <span>{t('仅有录制摘要，可能不完整', 'Summary only, possibly incomplete')}</span>}
        {env && env.mod_count !== mods.length && (
          <span>
            {t('环境快照中启用 ', 'Enabled in snapshot ')}
            {env.mod_count}
          </span>
        )}
      </div>
      <div className="sys-list" key={search}>
        <table className="sys-mod-list">
          <thead>
            <tr>
              <th>{full ? t('模组', 'Mod') : 'ID'}</th>
              <th>{t('版本', 'Version')}</th>
              {full && (
                <>
                  <th>ID</th>
                  <th>JAR</th>
                  <th>{t('包前缀', 'Package prefixes')}</th>
                </>
              )}
            </tr>
          </thead>
          <tbody>
            {rows.map((m) => (
              <tr key={m.mod_id}>
                <td>{m.mod_name || m.mod_id}</td>
                <td>{m.mod_version || '—'}</td>
                {full && (
                  <>
                    <td>{m.mod_id}</td>
                    <td>{m.jar_name.split(',').join(', ') || '—'}</td>
                    <td>{m.package_prefixes.join(', ') || '—'}</td>
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
        {!rows.length && <div className="sys-note">{t('没有匹配的模组', 'No matching mods')}</div>}
      </div>
    </>
  );
}
