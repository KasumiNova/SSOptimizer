import type { FrameType, SampleSource, WeightUnit } from '../types/protocol';
import { formatBytes, formatNsToMs } from './format';

type Translate = (zh: string, en: string) => string;

export const frameLabels: Record<NonNullable<FrameType>, string> = {
  native: 'Native',
  cpp: 'C++',
  kernel: 'Kernel',
  stub: 'JVM Stub',
};

export function sourceLabel(source: SampleSource, t: Translate) {
  switch (source.eventType) {
    case 'activity':
      return t('执行与等待', 'Execution + waits');
    case 'cpu':
      return source.unit === 'ns' ? t('CPU 耗时', 'CPU time') : t('CPU 分布', 'CPU distribution');
    case 'execution':
      return t('执行分布', 'Execution distribution');
    case 'profiler.WallClockSample':
      return t('Wall · 线程时间', 'Wall time');
    case 'tlab':
      return t('TLAB 分配', 'TLAB allocations');
    case 'jdk.ObjectAllocationSample':
      return t('对象分配', 'Allocations');
    case 'profiler.LiveObject':
      return t('存活对象', 'Live objects');
    case 'profiler.Malloc':
      return t('原生分配', 'Native allocations');
    case 'profiler.Free':
      return t('原生释放', 'Native frees');
    case 'outstanding':
      return t('原生未释放', 'Outstanding native');
    case 'waits':
      return t('等待耗时', 'Wait time');
    case 'jdk.JavaMonitorEnter':
      return t('监视器竞争', 'Monitor contention');
    case 'jdk.JavaMonitorWait':
      return t('监视器等待', 'Monitor wait');
    case 'jdk.ThreadPark':
      return t('线程停放', 'Thread park');
    case 'jdk.ThreadSleep':
      return t('线程休眠', 'Thread sleep');
    case 'profiler.NativeLock':
      return t('原生锁竞争', 'Native lock contention');
    case 'jdk.MethodTrace':
      return t('方法追踪', 'Method tracing');
    case 'hardware':
      return source.counter ?? t('硬件事件', 'Hardware events');
  }
}

export function sourceHint(source: SampleSource, t: Translate) {
  if (source.unit === 'samples' && source.eventType !== 'execution')
    return t(
      '本次录制的采集周期无法确认，仅展示相对占比。',
      'The sampling period could not be verified. Only relative shares are available.',
    );
  switch (source.eventType) {
    case 'activity':
      return t(
        '合并执行采样（按采样周期换算估算时长）与 JVM 线程等待（实测时长），并自动过滤零 CPU 的空闲原生阻塞循环。紫色为执行，琥珀色为等待。',
        'Combines execution samples (estimated from sampling period) with measured JVM thread waits, filtering idle zero-CPU native blocking loops. Violet shows execution and amber shows waits.',
      );
    case 'cpu':
      return t(
        '估算各线程占用处理器的时间，含 Java 与原生栈。各线程可同时运行，累计 CPU 时间可能超过选区时长。',
        'Estimated processor time across Java and native stacks. Concurrent threads can accumulate more CPU time than the elapsed time.',
      );
    case 'execution':
      return t(
        'Java 与 Native 执行事件等权估算。等待中的原生方法也可能被记录，不能据此推算 CPU 利用率。',
        'Java and native execution events have equal weight. Blocked native calls may appear, so these shares cannot measure CPU utilization.',
      );
    case 'profiler.WallClockSample':
      return t(
        '按线程经过时间估算，包含执行、等待、休眠和调度延迟。各线程可重叠，减去 CPU 耗时无法得到精确等待时间。',
        'Estimated thread time includes work, waits, sleep and scheduling delays. Threads overlap. Subtracting CPU time cannot isolate exact waits.',
      );
    case 'tlab':
      return t(
        '按新 TLAB 容量与 TLAB 外分配字节估算，不能与对象分配重复累加。',
        'New TLAB capacity plus allocations outside TLABs. Do not add to allocation samples.',
      );
    case 'jdk.ObjectAllocationSample':
      return t('按录制的 Java 对象分配字节权重估算。', 'Weighted by estimated Java allocation bytes.');
    case 'profiler.LiveObject':
      return t(
        '录制结束时仍存活的对象分配权重。',
        'Allocation weights of objects still live at the end of the recording.',
      );
    case 'profiler.Malloc':
      return t('录制捕获的原生内存分配字节。', 'Recorded native allocation bytes.');
    case 'profiler.Free':
      return t(
        '只统计能配对到原生分配的释放字节。',
        'Freed bytes matched to recorded native allocations.',
      );
    case 'outstanding':
      return t(
        '整份录制结束时未匹配到释放的原生分配。存活不代表泄漏。',
        'Native allocations without a matching free at recording end. They may still be in use.',
      );
    case 'jdk.MethodTrace':
      return t(
        '耗时按选区裁剪。次数与分位数只统计完整落在选区内的目标调用。阈值以下的调用可能缺失，嵌套调用的时间可能重叠。',
        'Durations are clipped to the selection. Counts and percentiles use complete traced calls only. Short calls may be missing and nested calls may overlap.',
      );
    case 'hardware':
      return t(
        '按所选硬件事件的命中占比统计，无法换算为时间。',
        'Share of hits for the selected hardware event. It cannot be converted to time.',
      );
    default:
      return t(
        '按记录的等待时长统计。阈值可能排除较短的等待。线程等待占比及重叠区间请查「渲染与等待」。',
        'Weighted by recorded wait durations. Thresholds may exclude short waits. Inspect Render & waits for per-thread wait shares.',
      );
  }
}

export function hasAmount(unit: WeightUnit) {
  return unit === 'ns' || unit === 'bytes';
}

export function absoluteWeight(unit: WeightUnit, weight: string | number) {
  if (unit === 'bytes') return formatBytes(weight);
  if (unit === 'ns')
    return Number(weight) > 0 && Number(weight) < 5000 ? '<0.01 ms' : formatNsToMs(weight);
  return null;
}
