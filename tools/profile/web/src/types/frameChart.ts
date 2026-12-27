import type { WindowDto } from './protocol';

export interface FramePoint extends WindowDto {
  frameId: string;
  paused: boolean;
  status: string;
  advanceNs: number | null;
  renderNs: number | null;
}

export interface FrameChart {
  window: WindowDto;
  frames: FramePoint[];
  pauses: WindowDto[];
}
