import { useMemo, useState } from 'preact/hooks';
import bench from '../data/bench.json';
import traces from '../data/traces.json';
import { fmt, isResult, metricValue, platforms } from './metrics';
import type { Result, Row } from './metrics';
import { Trend, colors } from './Trend';

type Metric = [keyof Result, string, string];
const panels: { name: string; columns: Metric[]; help: string }[] = [
  {
    name: '战斗表现',
    columns: [
      ['avg', '平均帧率', 'FPS'],
      ['speed', '战斗推进速度', '%'],
      ['perMinute', '每分钟推进', '秒'],
      ['perf', '综合指数', ''],
    ],
    help: '战斗推进速度为 100% 时，现实中每过 1 分钟，游戏内也推进 1 分钟。综合指数为平均帧率乘以实际推进时间与现实时间之比。',
  },
  {
    name: '慢帧与帧耗时',
    columns: [
      ['low', '1% Low', 'FPS'],
      ['tail', '0.1% Low', 'FPS'],
      ['ms', '平均帧耗时', 'ms'],
      ['p99', 'P99 帧耗时', 'ms'],
    ],
    help: 'Low 帧率越高，慢帧越流畅。P99 帧耗时表示 99% 的帧在这个时间内完成，越低越好。',
  },
  {
    name: '内存与启动',
    columns: [
      ['mem', '内存峰值', 'GiB'],
      ['vram', '显存峰值', 'GiB'],
      ['first', '首次等待', '秒'],
      ['pre', '其中预处理', '秒'],
      ['warm', '二次启动', '秒'],
    ],
    help: '内存取战斗期间的 RSS 峰值。首次等待包含离线预处理，二次启动使用已有缓存。',
  },
];
const byFPS = (a: Result, b: Result) => b.avg - a.avg;

export function Results({ device, onDevice }: { device: number; onDevice: (index: number) => void }) {
  const [view, setView] = useState(0);
  const hardware = bench.devices[device];
  const rows: Row[] = hardware.rows;
  const comparisons = useMemo(
    () =>
      rows
        .filter(isResult)
        .filter((r) => !r.actualGpu)
        .sort(byFPS),
    [rows],
  );
  const mismatched = rows.filter(isResult).filter((r) => r.actualGpu);
  const failed = rows.filter((r) => !isResult(r));
  const panel = panels[view];
  const snapshot = comparisons.some((r) => r.vramSnapshot);
  const columns = panel.columns.filter(([key]) => key !== 'vram' || hardware.videoMemory);
  return (
    <>
      <div class="device-picker">
        <div class="choose" role="group" aria-label="选择设备">
          {platforms.map((i) => (
            <button key={i} aria-pressed={device === i} onClick={() => onDevice(i)}>
              {bench.devices[i].gpu}
            </button>
          ))}
        </div>
        <p>
          {hardware.cpu}　·　{hardware.os}
          {hardware.videoMemory && '　·　' + hardware.videoMemory / 1024 + ' GiB 显存'}
        </p>
      </div>
      <Trend key={device} rows={comparisons} lines={traces[device]} />
      <section class="metrics">
        <div class="measures" role="group" aria-label="选择指标">
          {panels.map(({ name }, i) => (
            <button key={i} aria-pressed={view === i} onClick={() => setView(i)}>
              {name}
            </button>
          ))}
        </div>
        <div class="matrix" tabindex={0} role="region" aria-label="各方案指标明细">
          <table aria-label={hardware.gpu + ' ' + panel.name}>
            <thead>
              <tr>
                <th scope="col">测试方案</th>
                {columns.map(([key, label, unit]) => (
                  <th scope="col" key={key}>
                    {key === 'vram' && snapshot ? '显存读数' : label}
                    <small>{unit}</small>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {[...comparisons, ...mismatched].map((row) => (
                <tr
                  key={row.key}
                  class={row.actualGpu ? 'mismatch' : row.key === 'sso_bc' ? 'optimized' : undefined}
                >
                  <th scope="row">
                    {!row.actualGpu && <i style={{ background: colors[row.key] }} />}
                    {row.name}
                    {row.actualGpu && <sup>异卡</sup>}
                  </th>
                  {columns.map(([key, label, unit]) => (
                    <td key={key}>
                      <span aria-hidden="true">
                        {key === 'vram' && snapshot ? '显存读数' : label}
                        {unit && unit !== '%' ? ' ' + unit : ''}
                      </span>
                      {metricValue(row, key)}
                    </td>
                  ))}
                </tr>
              ))}
              {failed.map((row) => (
                <tr key={row.key} class="mismatch">
                  <th scope="row">{row.name}</th>
                  <td colspan={columns.length}>未完赛</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div class="explanation">
          {mismatched.map((row) => (
            <p key={row.key} class="exception">
              {row.name} 实际使用 {row.actualGpu}，只列实测值，不计入本机对比。
            </p>
          ))}
          {failed.length > 0 && (
            <p class="exception">
              据测试者记录，无优化组进入战斗时因 6 GiB 显存不足崩溃，未获得有效数据。
            </p>
          )}
          <p>{panel.help}</p>
          {view === 2 && (
            <>
              {snapshot && <p>显存取战斗开局和结束时驱动读数中的较大值。</p>}
              {!hardware.videoMemory && <p>核显与系统共用内存，未单列显存读数。</p>}
              <p>SSO 的 BC7 纹理压缩在后台执行，耗时 {fmt(hardware.bake, 2)} 秒，单独统计。</p>
            </>
          )}
        </div>
      </section>
    </>
  );
}
