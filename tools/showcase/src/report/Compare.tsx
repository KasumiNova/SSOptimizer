import { useState } from 'preact/hooks';
import bench from '../data/bench.json';
import { fmt, rivals, platforms, result, metricValue } from './metrics';

const combat = [
  ['avg', '平均帧率', 'FPS'],
  ['speed', '战斗推进速度', '%'],
  ['perMinute', '每分钟推进', '秒'],
  ['perf', '综合指数', '分'],
  ['low', '1% Low', 'FPS'],
  ['tail', '0.1% Low', 'FPS'],
] as const;
const costs = [
  ['warm', '二次启动', '秒'],
  ['first', '首次等待', '秒'],
  ['mem', '内存峰值', 'GiB'],
  ['ms', '平均帧耗时', 'ms'],
  ['p99', 'P99 帧耗时', 'ms'],
] as const;
const devices = platforms.map((i) => bench.devices[i]);
const schemes = new Map(devices.flatMap((d) => d.rows.map((row) => [row.key, row.name] as const)));

function Comparison({ mode }: { mode: 'combat' | 'costs' }) {
  const higher = mode === 'combat';
  const metrics = higher ? combat : costs;
  const [selected, setSelected] = useState(0);
  const [field, label, unit] = metrics[selected];
  const summaries = devices.map((device) => {
    const sso = result(device, 'sso_bc')!;
    const base = result(device, 'vanilla');
    const alternatives = rivals(device).map((row) => row[field]);
    const best = higher ? Math.max(...alternatives) : Math.min(...alternatives);
    const value = sso[field];
    const comparable = [value, ...alternatives];
    if (base && !base.actualGpu) comparable.push(base[field]);
    const scale = Math.max(...comparable);
    function compare(reference: number) {
      if (higher) return fmt(value / reference, 2) + '×';
      return (value > reference ? '+' : '') + fmt(value - reference, 2);
    }
    const winningValue = higher ? scale : Math.min(...comparable);
    return {
      scale,
      winningValue,
      versusRivals: compare(best),
      versusBase: base && !base.actualGpu ? compare(base[field]) : '—',
    };
  });
  const title = higher ? '战斗表现' : '启动与资源开销';
  return (
    <section class="comparison">
      <div class="comparison-head">
        <h3>
          {title}{' '}
          <small>
            {unit} · 越{higher ? '高' : '低'}越好
          </small>
        </h3>
        <select
          aria-label={title + '指标'}
          value={selected}
          onChange={(e) => setSelected(Number(e.currentTarget.value))}
        >
          {metrics.map(([, name], i) => (
            <option value={i} key={name}>
              {name}
            </option>
          ))}
        </select>
      </div>
      <table aria-label={'跨设备' + label}>
        <thead>
          <tr>
            <th scope="col">{label}</th>
            {devices.map((device) => (
              <th scope="col" key={device.gpu}>
                {device.gpu}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {Array.from(schemes, ([key, name]) => (
            <tr key={key} class={key === 'sso_bc' ? 'optimized' : undefined}>
              <th scope="row">{name}</th>
              {devices.map((device, i) => {
                const row = result(device, key);
                if (!row || row.actualGpu)
                  return (
                    <td class="mismatch" key={i}>
                      {row ? '显卡不符' : '未完赛'}
                    </td>
                  );
                const winner = row[field] === summaries[i].winningValue;
                return (
                  <td
                    key={i}
                    class={winner ? 'winning' : undefined}
                    title={winner ? '本机最佳' : undefined}
                  >
                    <div class="metric-value">
                      <span aria-hidden="true">
                        <i style={{ width: (100 * row[field]) / summaries[i].scale + '%' }} />
                      </span>
                      {metricValue(row, field)}
                    </div>
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
        <tfoot>
          <tr>
            <th scope="row">SSO {higher ? '÷' : '−'} 其他最优</th>
            {summaries.map((s, i) => (
              <td key={i}>{s.versusRivals}</td>
            ))}
          </tr>
          <tr>
            <th scope="row">SSO {higher ? '÷' : '−'} 无优化</th>
            {summaries.map((s, i) => (
              <td key={i}>{s.versusBase}</td>
            ))}
          </tr>
        </tfoot>
      </table>
      <p class="explanation">
        每列加粗显示本机最佳值。
        {higher
          ? '其他最优取各平台其余优化方案中的最高值。综合指数为平均帧率乘以战斗推进比例。'
          : '差值以当前指标的单位显示，负值代表 SSO 耗时或占用更少。首次等待包括离线预处理，SSO 的后台 BC7 压缩单独统计。'}
      </p>
    </section>
  );
}

export function Compare() {
  return (
    <div class="compare">
      <Comparison mode="combat" />
      <Comparison mode="costs" />
    </div>
  );
}
