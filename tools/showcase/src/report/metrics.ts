import bench from '../data/bench.json';

export type Device = (typeof bench.devices)[number];
export type Row = Device['rows'][number];
export type Result = Extract<Row, { avg: number }> & {
  actualGpu?: string;
  vram?: number;
  vramSnapshot?: boolean;
};
export type Series = Record<string, number[] | undefined>;

// 海报与页面统一按十进制四舍五入，倍率始终从原始平均值算起。
const formats = [0, 1, 2].map(
  (digits) =>
    new Intl.NumberFormat('en-US', {
      minimumFractionDigits: digits,
      maximumFractionDigits: digits,
      useGrouping: false,
    }),
);
export const fmt = (value: number, digits = 1) => formats[digits].format(value);
export const percent = (speed: number) => fmt(speed, speed === 100 ? 0 : 1) + '%';
export const platforms = bench.devices.map((_, i) => i).reverse();

export function isResult(row: Row): row is Result {
  return 'avg' in row && row.avg !== undefined;
}
export function result(device: Device, key: string) {
  return device.rows.find((row): row is Result => row.key === key && isResult(row));
}

// 概览与跨平台比较必须从同一批完赛且用对显卡的其他优化方案中选择对照。
export function rivals(device: Device) {
  return device.rows
    .filter(isResult)
    .filter((row) => !row.actualGpu && row.key !== 'sso_bc' && row.key !== 'vanilla');
}

export function scaleMax(lines: number[][]) {
  const max = Math.max(...lines.map((counts) => Math.max(...counts))) / bench.window;
  const step = max > 40 ? 20 : max > 12 ? 4 : 2;
  return Math.ceil(max / step) * step;
}

export function reportHash(index: number) {
  return index === platforms[0]
    ? '#full'
    : '#full-' + bench.devices[index].gpu.toLowerCase().replaceAll(' ', '-');
}

export function metricValue(row: Result, key: keyof Result) {
  if (key === 'speed') return percent(row.speed);
  const number = row[key];
  if (typeof number !== 'number') return '—';
  return fmt(number, key === 'avg' ? 1 : 2);
}
