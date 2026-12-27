import type { FrameChart, FramePoint } from '../types/frameChart';
import type { TimelineBucket, WindowDto } from '../types/protocol';

export function activeFrame(frame: FramePoint, window: WindowDto) {
  return (
    frame.status === 'COMPLETE' &&
    !frame.paused &&
    Number(frame.startNs) >= Number(window.startNs) &&
    Number(frame.endNs) <= Number(window.endNs)
  );
}

type Trend = Pick<TimelineBucket, 'avg_fps' | 'low_fps' | 'p99_frame_ms' | 'sim_speed_pct'>;

// 帧只在起点所在桶计数。没有新帧起点时，沿用覆盖该时刻的实际帧绘图，不写回统计。
export function frameTrends(
  chart: FrameChart | null | undefined,
  buckets: (Trend & Pick<TimelineBucket, 'start_ns' | 'frame_count'>)[],
): Trend[] {
  if (!chart) return [];
  const { frames, window } = chart;
  let index = 0;
  return buckets.map((bucket) => {
    if (bucket.frame_count) return bucket;
    const time = Number(bucket.start_ns);
    while (index < frames.length && Number(frames[index].endNs) <= time) index++;
    const frame = frames[index];
    if (!frame || Number(frame.startNs) > time || !activeFrame(frame, window)) return bucket;

    const ns = Number(frame.endNs) - Number(frame.startNs);
    const ms = ns / 1e6;
    const fps = 1000 / ms;
    return {
      avg_fps: fps,
      low_fps: fps,
      p99_frame_ms: ms,
      sim_speed_pct: frame.simDeltaNs > 0 ? (100 * frame.simDeltaNs) / ns : null,
    };
  });
}
