import { expect, test } from '@playwright/test';
import type { FramePoint } from '../src/types/frameChart';
import { frameTrends } from '../src/utils/frameTrends';

test('only measured spans extend frame trends, with independent simulation coverage', () => {
  const frame = (start: number, properties: Partial<FramePoint> = {}): FramePoint => ({
    frameId: String(start),
    startNs: String(start * 1e6),
    endNs: String((start + 40) * 1e6),
    paused: false,
    status: 'COMPLETE',
    simDeltaNs: 10e6,
    advanceNs: null,
    renderNs: null,
    ...properties,
  });
  const chart = {
    window: { startNs: '10000000', endNs: '270000000' },
    frames: [
      frame(0),
      frame(40),
      frame(80, { paused: true }),
      frame(120, { status: 'PARTIAL' }),
      frame(160, { simDeltaNs: 0 }),
      frame(240),
    ],
    pauses: [],
  };
  const missing = { avg_fps: null, low_fps: null, p99_frame_ms: null, sim_speed_pct: null };
  const measured = { avg_fps: 25, low_fps: 25, p99_frame_ms: 40, sim_speed_pct: 25 };
  const buckets = [20, 60, 100, 140, 180, 200, 220, 260].map((ms) => ({
    ...missing,
    frame_count: 0,
    start_ns: String(ms * 1e6),
  }));
  const trends = frameTrends(chart, buckets);
  expect(trends[1]).toEqual(measured);
  expect(trends[4]).toEqual({ ...measured, sim_speed_pct: null });
  for (const i of [0, 2, 3, 5, 6, 7]) expect(trends[i]).toMatchObject(missing);
  expect(buckets[1]).toMatchObject(missing);
});
